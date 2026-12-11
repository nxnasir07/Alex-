package com.example.model

import org.json.JSONArray
import org.json.JSONObject

enum class ActionType {
    OPEN_APP,
    SEND_INSTAGRAM_DM,
    SEND_WHATSAPP,
    SEND_SMS,
    MAKE_CALL,
    SEND_EMAIL,
    SET_ALARM,
    SET_TIMER,
    WEB_SEARCH,
    OPEN_URL,
    PLAY_MEDIA,
    OPEN_CAMERA,
    OPEN_SETTINGS,
    COPY_TEXT,
    NONE;

    companion object {
        fun fromString(raw: String?): ActionType {
            if (raw.isNullOrBlank()) return NONE
            return entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: NONE
        }
    }
}

data class AssistantAction(
    val type: ActionType,
    val appName: String = "",
    val packageName: String = "",
    val recipient: String = "",
    val messageText: String = "",
    val subject: String = "",
    val queryOrUrl: String = "",
    val hour: Int = -1,
    val minute: Int = -1,
    val durationSeconds: Int = -1
) {
    fun displayTitle(): String = when (type) {
        ActionType.OPEN_APP -> "Open ${appName.ifBlank { "App" }}"
        ActionType.SEND_INSTAGRAM_DM -> "Instagram DM -> ${recipient.ifBlank { "Direct" }}"
        ActionType.SEND_WHATSAPP -> "WhatsApp -> ${recipient.ifBlank { "Message" }}"
        ActionType.SEND_SMS -> "SMS -> ${recipient.ifBlank { "Draft" }}"
        ActionType.MAKE_CALL -> "Call ${recipient.ifBlank { "Dialer" }}"
        ActionType.SEND_EMAIL -> "Email -> ${recipient.ifBlank { "Draft" }}"
        ActionType.SET_ALARM -> {
            val formatted = if (hour in 0..23 && minute in 0..59) {
                String.format("%02d:%02d", hour, minute)
            } else {
                "Clock"
            }
            "Set Alarm ($formatted)"
        }
        ActionType.SET_TIMER -> "Set Timer (${if (durationSeconds > 0) "${durationSeconds}s" else "Clock"})"
        ActionType.WEB_SEARCH -> "Search: $queryOrUrl"
        ActionType.OPEN_URL -> "Open Link"
        ActionType.PLAY_MEDIA -> "Play: ${queryOrUrl.ifBlank { appName }}"
        ActionType.OPEN_CAMERA -> "Open Camera"
        ActionType.OPEN_SETTINGS -> "Open ${queryOrUrl.ifBlank { "Settings" }}"
        ActionType.COPY_TEXT -> "Copied Text"
        ActionType.NONE -> "Reply"
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type.name)
        put("appName", appName)
        put("packageName", packageName)
        put("recipient", recipient)
        put("messageText", messageText)
        put("subject", subject)
        put("queryOrUrl", queryOrUrl)
        put("hour", hour)
        put("minute", minute)
        put("durationSeconds", durationSeconds)
    }

    companion object {
        fun fromJson(obj: JSONObject): AssistantAction = AssistantAction(
            type = ActionType.fromString(obj.optString("type")),
            appName = obj.optString("appName", ""),
            packageName = obj.optString("packageName", ""),
            recipient = obj.optString("recipient", ""),
            messageText = obj.optString("messageText", ""),
            subject = obj.optString("subject", ""),
            queryOrUrl = obj.optString("queryOrUrl", ""),
            hour = obj.optInt("hour", -1),
            minute = obj.optInt("minute", -1),
            durationSeconds = obj.optInt("durationSeconds", -1)
        )
    }
}

enum class ExecutionStatus {
    PENDING,
    EXECUTED,
    PARTIAL_INTENT,
    NEEDS_SETUP,
    FAILED;

    companion object {
        fun fromString(raw: String?): ExecutionStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: PENDING
    }
}

data class ExecutedActionLog(
    val action: AssistantAction,
    val status: ExecutionStatus,
    val statusDetail: String,
    val needsAccessibilityHint: Boolean = false,
    val needsContactsHint: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("action", action.toJson())
        put("status", status.name)
        put("statusDetail", statusDetail)
        put("needsAccessibilityHint", needsAccessibilityHint)
        put("needsContactsHint", needsContactsHint)
    }

    companion object {
        fun listToJsonString(logs: List<ExecutedActionLog>): String {
            val array = JSONArray()
            logs.forEach { array.put(it.toJson()) }
            return array.toString()
        }

        fun listFromJsonString(raw: String): List<ExecutedActionLog> {
            if (raw.isBlank()) return emptyList()
            return try {
                val array = JSONArray(raw)
                (0 until array.length()).map { index ->
                    val obj = array.getJSONObject(index)
                    ExecutedActionLog(
                        action = AssistantAction.fromJson(obj.getJSONObject("action")),
                        status = ExecutionStatus.fromString(obj.optString("status")),
                        statusDetail = obj.optString("statusDetail", ""),
                        needsAccessibilityHint = obj.optBoolean("needsAccessibilityHint", false),
                        needsContactsHint = obj.optBoolean("needsContactsHint", false)
                    )
                }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}

data class ChatMessage(
    val id: Long = 0L,
    val isFromUser: Boolean,
    val text: String,
    val intentSummary: String = "",
    val speechText: String = "",
    val actions: List<ExecutedActionLog> = emptyList(),
    val timestampMillis: Long = System.currentTimeMillis(),
    val isError: Boolean = false
)

data class QuickRoutine(
    val id: Long = 0L,
    val title: String,
    val command: String,
    val category: String,
    val isPinned: Boolean = false
)
