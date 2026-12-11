package com.example.ai

import android.util.Log
import com.example.model.ActionType
import com.example.model.AssistantAction
import com.example.model.ChatMessage
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "AlexBrain"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded"
)

data class AlexResponse(
    val reply: String,
    val speechText: String,
    val intentSummary: String,
    val actions: List<AssistantAction>
)

class AlexBrain {

    private val actionItemSchema = Schema.obj(
        properties = mapOf(
            "type" to Schema.enumeration(
                values = listOf(
                    "OPEN_APP",
                    "SEND_INSTAGRAM_DM",
                    "SEND_WHATSAPP",
                    "SEND_SMS",
                    "MAKE_CALL",
                    "SEND_EMAIL",
                    "SET_ALARM",
                    "SET_TIMER",
                    "WEB_SEARCH",
                    "OPEN_URL",
                    "PLAY_MEDIA",
                    "OPEN_CAMERA",
                    "OPEN_SETTINGS",
                    "COPY_TEXT",
                    "NONE"
                ),
                description = "The Android device action to perform."
            ),
            "appName" to Schema.string(description = "Human-readable app name such as Instagram, WhatsApp, YouTube, Spotify, Settings."),
            "packageName" to Schema.string(description = "Optional exact Android package name if clearly known, e.g. com.instagram.android."),
            "recipient" to Schema.string(description = "Person name, username, phone number, or email address."),
            "messageText" to Schema.string(description = "Exact message or text content requested by the user."),
            "subject" to Schema.string(description = "Email subject or alarm/timer label."),
            "queryOrUrl" to Schema.string(description = "Search query, URL, or settings screen (wifi, bluetooth, display, sound, battery, accessibility)."),
            "hour" to Schema.integer(description = "24-hour clock hour (0-23) for SET_ALARM."),
            "minute" to Schema.integer(description = "Minute (0-59) for SET_ALARM."),
            "durationSeconds" to Schema.integer(description = "Duration in seconds for SET_TIMER.")
        ),
        optionalProperties = listOf(
            "appName",
            "packageName",
            "recipient",
            "messageText",
            "subject",
            "queryOrUrl",
            "hour",
            "minute",
            "durationSeconds"
        )
    )

    private val responseSchema = Schema.obj(
        properties = mapOf(
            "reply" to Schema.string(
                description = "Helpful, concise response to the user in the same language/style they used (English, Roman Urdu, or Hinglish)."
            ),
            "speechText" to Schema.string(
                description = "Short 1-sentence natural spoken confirmation for Text-to-Speech."
            ),
            "intentSummary" to Schema.string(
                description = "Short 2-5 word summary of the task, e.g. 'Instagram DM to Tahir'."
            ),
            "actions" to Schema.array(
                items = actionItemSchema,
                description = "Ordered list of device actions to execute. Return empty array if pure conversation/Q&A."
            )
        ),
        optionalProperties = listOf("speechText")
    )

    private val systemPrompt = content {
        text(
            """
            You are Alex, a sharp, warm, and highly capable personal AI assistant on the user's Android smartphone.
            You understand English, Hindi, Roman Urdu, and Hinglish effortlessly (e.g., "open Instagram and send Tahir hi", "mara sara kam kara", "इंस्टाग्राम खोलो और ताहिर को hi भेजो", "WhatsApp pe Ali ko salam bhejo", "subah 7 baje ka alarm lagao", "YouTube pe lo-fi music chalao").

            Rules for responding and planning device actions:
            1. Always address the user as "boss" and respond in the same language/script style as the user. When completing any task in Hindi/Roman Urdu/Hinglish, start naturally with "Ho gaya boss!" (or "हो गया बॉस!" when written in Devanagari Hindi); when in English, start with "Done boss!".
            2. Always fill `speechText` with a short, natural, easy-to-pronounce voice reply starting with "Ho gaya boss" (or "Done boss" in English), with no emojis or symbols—for example: "Ho gaya boss, Instagram open kar diya aur Tahir ke liye hi message ready hai." or "Done boss, I have set your 7 AM alarm."
            3. Whenever the user asks to perform a phone task, map it accurately into `actions`:
               - Opening Instagram and sending someone a DM (e.g. "open Instagram and send Tahir hi"): emit ONE `SEND_INSTAGRAM_DM` action with `appName="Instagram"`, `packageName="com.instagram.android"`, `recipient="Tahir"`, `messageText="hi"`. Do NOT emit a separate `OPEN_APP` before `SEND_INSTAGRAM_DM` because `SEND_INSTAGRAM_DM` already launches Instagram.
               - Opening WhatsApp and messaging someone: emit `SEND_WHATSAPP` with `recipient` and `messageText`.
               - Sending SMS/text: emit `SEND_SMS` with `recipient` and `messageText`.
               - Calling someone: emit `MAKE_CALL` with `recipient`.
               - Opening any other app (YouTube, Spotify, Chrome, Calculator, Gallery, Camera, Maps, etc.): emit `OPEN_APP` (or `OPEN_CAMERA` for camera).
               - Playing a song or video on YouTube/music: emit `PLAY_MEDIA` with `queryOrUrl` and `appName`.
               - Setting an alarm: emit `SET_ALARM` with 24h `hour` and `minute`, and optional `subject` label.
               - Setting a timer: emit `SET_TIMER` with `durationSeconds` and optional `subject`.
               - Searching Google/web: emit `WEB_SEARCH` with `queryOrUrl`.
               - Opening a website: emit `OPEN_URL` with `queryOrUrl` (include https://).
               - Opening device settings (Wi-Fi, Bluetooth, Display, Sound, Battery, Accessibility): emit `OPEN_SETTINGS` with `queryOrUrl`.
               - Writing text for the user to copy when they say "copy": emit `COPY_TEXT` with `messageText`.
            3. Preserve the user's exact intended message text (for example "hi" stays "hi").
            4. If the user asks a general question, wants advice, translation, captions, code, or conversation with no phone action, keep `actions` as an empty array `[]` and give a clear, genuinely useful answer in `reply`.
            5. Keep `reply` concise, crisp, and actionable (avoid robotic disclaimers).
            """.trimIndent()
        )
    }

    private fun buildConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = this@AlexBrain.responseSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = buildConfig(ThinkingLevel.LOW),
            systemInstruction = systemPrompt
        )
    }

    private val fallbackModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = buildConfig(ThinkingLevel.MINIMAL),
            systemInstruction = systemPrompt
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primaryModel) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallbackModel) }
    }

    suspend fun processCommand(
        userInput: String,
        recentHistory: List<ChatMessage>,
        installedAppNames: List<String>,
        onStreamingStatus: (String) -> Unit
    ): AlexResponse {
        val chatHistory: List<Content> = recentHistory
            .filter { !it.isError && it.text.isNotBlank() }
            .takeLast(8)
            .map { msg ->
                val role = if (msg.isFromUser) "user" else "model"
                val contentText = if (msg.isFromUser) {
                    msg.text
                } else {
                    JSONObject().apply {
                        put("reply", msg.text)
                        put("intentSummary", msg.intentSummary)
                    }.toString()
                }
                content(role) { text(contentText) }
            }

        val appsContext = if (installedAppNames.isNotEmpty()) {
            "\n\n[Installed launcher apps detected on this phone: ${installedAppNames.take(40).joinToString(", ")}]"
        } else {
            ""
        }

        val enrichedPrompt = "$userInput$appsContext"

        onStreamingStatus("Alex is thinking…")

        val rawJson = runWithFallback { model ->
            val chat = model.startChat(history = chatHistory)
            val buffer = StringBuilder()
            chat.sendMessageStream(enrichedPrompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                    onStreamingStatus("Preparing response & actions…")
                }
            }
            buffer.toString()
        }

        if (rawJson.isBlank()) {
            throw IllegalStateException("Alex received an empty response from Gemini.")
        }

        val json = JSONObject(rawJson)
        val reply = json.optString("reply").ifBlank { "Done!" }
        val speechText = json.optString("speechText").ifBlank { reply }
        val intentSummary = json.optString("intentSummary").ifBlank { "Assistant Reply" }
        val actionsArray = json.optJSONArray("actions")
        val actions = mutableListOf<AssistantAction>()
        if (actionsArray != null) {
            for (i in 0 until actionsArray.length()) {
                val obj = actionsArray.optJSONObject(i) ?: continue
                val action = AssistantAction.fromJson(obj)
                if (action.type != ActionType.NONE) {
                    actions.add(action)
                }
            }
        }

        return AlexResponse(
            reply = reply,
            speechText = speechText,
            intentSummary = intentSummary,
            actions = actions
        )
    }
}
