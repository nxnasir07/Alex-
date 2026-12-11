package com.example.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice as AndroidTtsVoice
import android.util.Log
import com.example.R
import com.example.data.DEFAULT_ELEVENLABS_JESSICA_VOICE_ID
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

private const val TAG = "VoiceController"
private const val CLOUD_TTS_TIMEOUT_MS = 18_000L

data class VoiceUiState(
    val isListening: Boolean = false,
    val partialTranscript: String = "",
    val isSpeaking: Boolean = false,
    val activeVoiceLabel: String = "Neural Female Voice",
    val voiceError: String? = null
)

class VoiceController(private val context: Context) {

    private val _state = MutableStateFlow(VoiceUiState())
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var speechJob: Job? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var activeMediaPlayer: MediaPlayer? = null
    private var activeAudioTrack: AudioTrack? = null
    private var ttsReady = false

    @OptIn(PublicPreviewAPI::class)
    private fun createNeuralTtsModel(modelName: String): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                responseModalities = listOf(ResponseModality.AUDIO)
                speechConfig = SpeechConfig(
                    voice = Voice("Leda")
                )
            }
        )

    private val primaryNeuralTtsModel by lazy {
        createNeuralTtsModel("gemini-3.8-flash-tts")
    }

    private val fallbackNeuralTtsModel by lazy {
        createNeuralTtsModel("gemini-3.1-flash-tts-preview")
    }

    init {
        textToSpeech = TextToSpeech(context.applicationContext) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                textToSpeech?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        _state.value = _state.value.copy(isSpeaking = true)
                    }

                    override fun onDone(utteranceId: String?) {
                        _state.value = _state.value.copy(isSpeaking = false)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        _state.value = _state.value.copy(isSpeaking = false)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        _state.value = _state.value.copy(isSpeaking = false)
                    }
                })
                applyWarmFemaleAndroidFallback("en-IN")
            }
        }
    }

    fun playIntroVoice(onComplete: (() -> Unit)? = null) {
        stopSpeaking()
        try {
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                val afd = context.resources.openRawResourceFd(R.raw.alex_intro_voice)
                setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
                setOnPreparedListener { mp ->
                    _state.value = _state.value.copy(
                        isSpeaking = true,
                        activeVoiceLabel = "Alex (Jessica Clip)"
                    )
                    mp.start()
                }
                setOnCompletionListener { mp ->
                    _state.value = _state.value.copy(isSpeaking = false)
                    mp.release()
                    if (activeMediaPlayer === mp) activeMediaPlayer = null
                    onComplete?.invoke()
                }
                setOnErrorListener { mp, _, _ ->
                    _state.value = _state.value.copy(isSpeaking = false)
                    mp.release()
                    if (activeMediaPlayer === mp) activeMediaPlayer = null
                    true
                }
                prepareAsync()
            }
            activeMediaPlayer = player
        } catch (e: Exception) {
            Log.e(TAG, "Failed to play alex_intro_voice.mp3", e)
            _state.value = _state.value.copy(isSpeaking = false)
        }
    }

    fun speak(
        text: String,
        languageTag: String = "en-IN",
        elevenLabsApiKey: String = "",
        elevenLabsVoiceId: String = DEFAULT_ELEVENLABS_JESSICA_VOICE_ID
    ) {
        val cleanText = text
            .replace(Regex("[*_`#]+"), "")
            .trim()
        if (cleanText.isBlank()) return

        stopSpeaking()

        speechJob = scope.launch {
            try {
                // 1. Exact ElevenLabs Jessica Voice when API key is configured
                if (elevenLabsApiKey.isNotBlank()) {
                    val elevenBytes = synthesizeWithElevenLabs(
                        text = cleanText,
                        apiKey = elevenLabsApiKey,
                        voiceId = elevenLabsVoiceId.ifBlank { DEFAULT_ELEVENLABS_JESSICA_VOICE_ID }
                    )
                    if (elevenBytes != null && elevenBytes.isNotEmpty()) {
                        _state.value = _state.value.copy(
                            isSpeaking = true,
                            activeVoiceLabel = "Alex (ElevenLabs Jessica)"
                        )
                        playEncodedAudioBytes(elevenBytes, "mp3")
                        return@launch
                    }
                }

                // 2. Neural AI Female Voice via Firebase AI Logic (no API key needed)
                val neuralPart = synthesizeWithFirebaseNeuralTts(cleanText)
                if (neuralPart != null && neuralPart.bytes.isNotEmpty()) {
                    _state.value = _state.value.copy(
                        isSpeaking = true,
                        activeVoiceLabel = "Alex (Neural Female)"
                    )
                    playGeminiAudioBytes(neuralPart.bytes, neuralPart.mimeType)
                    return@launch
                }

                // 3. Offline emergency fallback only when cloud synthesis is unreachable
                withContext(Dispatchers.Main) {
                    speakOfflineFallback(cleanText, languageTag)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Cloud TTS failed, falling back to offline TTS", e)
                withContext(Dispatchers.Main) {
                    speakOfflineFallback(cleanText, languageTag)
                }
            }
        }
    }

    private fun synthesizeWithElevenLabs(
        text: String,
        apiKey: String,
        voiceId: String
    ): ByteArray? {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL("https://api.elevenlabs.io/v1/text-to-speech/$voiceId")
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 15_000
                doOutput = true
                setRequestProperty("xi-api-key", apiKey.trim())
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "audio/mpeg")
            }

            val payload = JSONObject().apply {
                put("text", text)
                put("model_id", "eleven_multilingual_v2")
                put(
                    "voice_settings",
                    JSONObject().apply {
                        put("stability", 0.45)
                        put("similarity_boost", 0.80)
                        put("style", 0.35)
                        put("use_speaker_boost", true)
                    }
                )
            }.toString()

            connection.outputStream.use { os ->
                os.write(payload.toByteArray(Charsets.UTF_8))
            }

            if (connection.responseCode in 200..299) {
                connection.inputStream.use { it.readBytes() }
            } else {
                val errBody = connection.errorStream?.bufferedReader()?.readText().orEmpty()
                Log.w(TAG, "ElevenLabs returned HTTP ${connection.responseCode}: $errBody")
                _state.value = _state.value.copy(
                    voiceError = "ElevenLabs voice error (${connection.responseCode}). Falling back to Neural AI voice."
                )
                null
            }
        } catch (e: Exception) {
            Log.w(TAG, "ElevenLabs request failed", e)
            null
        } finally {
            connection?.disconnect()
        }
    }

    private data class NeuralAudioPayload(val bytes: ByteArray, val mimeType: String)

    private suspend fun synthesizeWithFirebaseNeuralTts(text: String): NeuralAudioPayload? {
        val ttsPrompt = "Read this aloud in a bright, warm, playful female assistant voice exactly as written: $text"
        val models = listOf(primaryNeuralTtsModel, fallbackNeuralTtsModel)
        for (model in models) {
            try {
                val response = withTimeout(CLOUD_TTS_TIMEOUT_MS) {
                    model.generateContent(ttsPrompt)
                }
                val part = response.inlineDataParts.firstOrNull()
                if (part != null && part.inlineData.isNotEmpty()) {
                    return NeuralAudioPayload(part.inlineData, part.mimeType)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Firebase Neural TTS attempt failed: ${e.message}")
            }
        }
        return null
    }

    private suspend fun playGeminiAudioBytes(bytes: ByteArray, mimeType: String) {
        val lower = mimeType.lowercase()
        if (lower.contains("l16") || lower.contains("pcm")) {
            val rateMatch = Regex("rate=(\\d+)").find(lower)
            val sampleRate = rateMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 24_000
            playPcm16Mono(bytes, sampleRate)
        } else {
            val ext = when {
                lower.contains("wav") -> "wav"
                lower.contains("ogg") -> "ogg"
                else -> "mp3"
            }
            playEncodedAudioBytes(bytes, ext)
        }
    }

    private suspend fun playEncodedAudioBytes(bytes: ByteArray, ext: String) {
        withContext(Dispatchers.Main) {
            val tempFile = File(context.cacheDir, "alex_tts_${System.currentTimeMillis()}.$ext")
            tempFile.writeBytes(bytes)
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(tempFile.absolutePath)
                setOnPreparedListener { mp ->
                    _state.value = _state.value.copy(isSpeaking = true)
                    mp.start()
                }
                setOnCompletionListener { mp ->
                    _state.value = _state.value.copy(isSpeaking = false)
                    mp.release()
                    if (activeMediaPlayer === mp) activeMediaPlayer = null
                    tempFile.delete()
                }
                setOnErrorListener { mp, _, _ ->
                    _state.value = _state.value.copy(isSpeaking = false)
                    mp.release()
                    if (activeMediaPlayer === mp) activeMediaPlayer = null
                    tempFile.delete()
                    true
                }
                prepareAsync()
            }
            activeMediaPlayer = player
        }
    }

    private fun playPcm16Mono(pcmBytes: ByteArray, sampleRateHz: Int) {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(pcmBytes.size)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRateHz)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()

        activeAudioTrack = track
        try {
            val written = track.write(pcmBytes, 0, pcmBytes.size)
            if (written > 0) {
                track.play()
                val durationMs = ((pcmBytes.size / 2.0) / sampleRateHz * 1000.0).toLong() + 120L
                Thread.sleep(durationMs.coerceAtLeast(250L))
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: Exception) {
            Log.w(TAG, "AudioTrack PCM playback failed", e)
        } finally {
            try {
                track.stop()
                track.release()
            } catch (_: Exception) {
            }
            if (activeAudioTrack === track) activeAudioTrack = null
            _state.value = _state.value.copy(isSpeaking = false)
        }
    }

    private fun applyWarmFemaleAndroidFallback(languageTag: String) {
        val tts = textToSpeech ?: return
        val preferred = Locale.forLanguageTag(languageTag)
        val targetLocale = when {
            tts.isLanguageAvailable(preferred) >= TextToSpeech.LANG_AVAILABLE -> preferred
            tts.isLanguageAvailable(Locale.forLanguageTag("en-IN")) >= TextToSpeech.LANG_AVAILABLE -> Locale.forLanguageTag("en-IN")
            else -> Locale.US
        }
        tts.language = targetLocale
        try {
            val voices = tts.voices.orEmpty()
            val bestFemaleVoice = selectBrightFemaleVoice(voices, targetLocale)
            if (bestFemaleVoice != null) {
                tts.voice = bestFemaleVoice
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to inspect TTS voices", e)
        }
        tts.setPitch(1.08f)
        tts.setSpeechRate(1.02f)
    }

    private fun selectBrightFemaleVoice(voices: Set<AndroidTtsVoice>, targetLocale: Locale): AndroidTtsVoice? {
        val langVoices = voices.filter { voice ->
            !voice.isNetworkConnectionRequired &&
                voice.locale.language.equals(targetLocale.language, ignoreCase = true)
        }.ifEmpty {
            voices.filter { it.locale.language.equals("en", ignoreCase = true) }
        }
        if (langVoices.isEmpty()) return null

        val femaleHints = listOf("female", "sfg", "tpf", "iob", "kpf", "iol", "neural", "wavenet")
        val maleHints = listOf("male", "iom", "tpd", "sfb", "bgm")

        return langVoices.firstOrNull { v ->
            val name = v.name.lowercase()
            femaleHints.any { it in name } && maleHints.none { it in name }
        } ?: langVoices.firstOrNull { v ->
            val name = v.name.lowercase()
            maleHints.none { it in name }
        } ?: langVoices.firstOrNull()
    }

    private fun speakOfflineFallback(text: String, languageTag: String) {
        if (!ttsReady) return
        try {
            applyWarmFemaleAndroidFallback(languageTag)
            _state.value = _state.value.copy(
                isSpeaking = true,
                activeVoiceLabel = "Alex (Offline Voice)"
            )
            textToSpeech?.speak(
                text,
                TextToSpeech.QUEUE_FLUSH,
                null,
                "alex_utterance_${System.currentTimeMillis()}"
            )
        } catch (e: Exception) {
            Log.w(TAG, "Offline TTS fallback failed", e)
            _state.value = _state.value.copy(isSpeaking = false)
        }
    }

    fun startListening(languageTag: String, onFinalResult: (String) -> Unit) {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            _state.value = _state.value.copy(
                isListening = false,
                voiceError = "Speech recognition service is not available on this device."
            )
            return
        }

        stopSpeaking()
        stopListening()

        try {
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            speechRecognizer = recognizer
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    _state.value = _state.value.copy(
                        isListening = true,
                        partialTranscript = "",
                        voiceError = null
                    )
                }

                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() {
                    _state.value = _state.value.copy(isListening = false)
                }

                override fun onError(error: Int) {
                    val message = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that. Try speaking again."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected."
                        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required."
                        else -> "Voice input stopped (code $error)."
                    }
                    _state.value = _state.value.copy(
                        isListening = false,
                        partialTranscript = "",
                        voiceError = message
                    )
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val spoken = matches?.firstOrNull()?.trim().orEmpty()
                    _state.value = _state.value.copy(
                        isListening = false,
                        partialTranscript = ""
                    )
                    if (spoken.isNotEmpty()) {
                        onFinalResult(spoken)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val partial = matches?.firstOrNull().orEmpty()
                    if (partial.isNotBlank()) {
                        _state.value = _state.value.copy(partialTranscript = partial)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            recognizer.startListening(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start SpeechRecognizer", e)
            _state.value = _state.value.copy(
                isListening = false,
                voiceError = e.localizedMessage ?: "Failed to start microphone."
            )
        }
    }

    fun stopListening() {
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        } finally {
            speechRecognizer = null
            _state.value = _state.value.copy(isListening = false)
        }
    }

    fun stopSpeaking() {
        speechJob?.cancel()
        speechJob = null
        try {
            activeMediaPlayer?.let { mp ->
                if (mp.isPlaying) mp.stop()
                mp.release()
            }
        } catch (_: Exception) {
        } finally {
            activeMediaPlayer = null
        }

        try {
            activeAudioTrack?.let { track ->
                track.stop()
                track.release()
            }
        } catch (_: Exception) {
        } finally {
            activeAudioTrack = null
        }

        try {
            textToSpeech?.stop()
        } catch (_: Exception) {
        }
        _state.value = _state.value.copy(isSpeaking = false)
    }

    fun clearVoiceError() {
        _state.value = _state.value.copy(voiceError = null)
    }

    fun release() {
        stopListening()
        stopSpeaking()
        scope.cancel()
        try {
            textToSpeech?.stop()
            textToSpeech?.shutdown()
        } catch (_: Exception) {
        }
        textToSpeech = null
    }
}
