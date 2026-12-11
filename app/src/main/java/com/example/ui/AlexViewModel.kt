package com.example.ui

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.AlexBrain
import com.example.automation.AlexAccessibilityService
import com.example.automation.AlexDeviceExecutor
import com.example.automation.AutomationCoordinator
import com.example.automation.AutomationLiveStatus
import com.example.data.AlexDatabase
import com.example.data.AlexPreferences
import com.example.data.AlexRepository
import com.example.data.AlexSettings
import com.example.model.AssistantAction
import com.example.model.ChatMessage
import com.example.model.QuickRoutine
import com.example.voice.VoiceController
import com.example.voice.VoiceUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "AlexViewModel"

data class AlexSystemStatus(
    val isAccessibilityEnabled: Boolean = false,
    val hasMicPermission: Boolean = false,
    val hasContactsPermission: Boolean = false,
    val installedAppsCount: Int = 0
)

data class AlexUiState(
    val messages: List<ChatMessage> = emptyList(),
    val routines: List<QuickRoutine> = emptyList(),
    val settings: AlexSettings = AlexSettings(),
    val voiceState: VoiceUiState = VoiceUiState(),
    val automationStatus: AutomationLiveStatus = AutomationLiveStatus(),
    val systemStatus: AlexSystemStatus = AlexSystemStatus(),
    val isProcessing: Boolean = false,
    val processingLabel: String = "",
    val inputDraft: String = "",
    val snackbarMessage: String? = null
)

private data class InternalTransientState(
    val isProcessing: Boolean = false,
    val processingLabel: String = "",
    val inputDraft: String = "",
    val snackbarMessage: String? = null
)

class AlexViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val repository = AlexRepository(AlexDatabase.getInstance(appContext))
    private val preferences = AlexPreferences(appContext)
    private val executor = AlexDeviceExecutor(appContext)
    private val voiceController = VoiceController(appContext)
    private val alexBrain by lazy { AlexBrain() }

    private val _transient = MutableStateFlow(InternalTransientState())
    private val _systemStatus = MutableStateFlow(AlexSystemStatus())

    private val installedAppNames = MutableStateFlow<List<String>>(emptyList())

    val uiState: StateFlow<AlexUiState> = combine(
        repository.messagesFlow,
        repository.routinesFlow,
        preferences.settingsFlow,
        voiceController.state,
        AutomationCoordinator.liveStatus,
        _systemStatus,
        _transient
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val messages = values[0] as List<ChatMessage>
        @Suppress("UNCHECKED_CAST")
        val routines = values[1] as List<QuickRoutine>
        val settings = values[2] as AlexSettings
        val voiceState = values[3] as VoiceUiState
        val automationStatus = values[4] as AutomationLiveStatus
        val systemStatus = values[5] as AlexSystemStatus
        val transient = values[6] as InternalTransientState

        AlexUiState(
            messages = messages,
            routines = routines,
            settings = settings,
            voiceState = voiceState,
            automationStatus = automationStatus,
            systemStatus = systemStatus,
            isProcessing = transient.isProcessing,
            processingLabel = transient.processingLabel,
            inputDraft = transient.inputDraft,
            snackbarMessage = transient.snackbarMessage
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AlexUiState()
    )

    init {
        viewModelScope.launch(Dispatchers.IO) {
            repository.ensureStarterRoutines()
            val apps = executor.getInstalledLauncherApps().map { it.label }
            installedAppNames.value = apps
            val initialSettings = preferences.settingsFlow.first()
            withContext(Dispatchers.Main) {
                refreshSystemStatus()
                if (initialSettings.speakReplies) {
                    voiceController.playIntroVoice()
                }
            }
        }
    }

    fun refreshSystemStatus() {
        val micGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val contactsGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        val accessibilityOn = AlexAccessibilityService.isServiceEnabled(appContext)

        _systemStatus.value = AlexSystemStatus(
            isAccessibilityEnabled = accessibilityOn,
            hasMicPermission = micGranted,
            hasContactsPermission = contactsGranted,
            installedAppsCount = installedAppNames.value.size
        )
    }

    fun updateInputDraft(text: String) {
        _transient.value = _transient.value.copy(inputDraft = text)
    }

    fun sendCommand(
        rawCommand: String = _transient.value.inputDraft,
        fromVoice: Boolean = false
    ) {
        val command = rawCommand.trim()
        if (command.isEmpty() || _transient.value.isProcessing) return

        _transient.value = _transient.value.copy(
            inputDraft = "",
            isProcessing = true,
            processingLabel = "Alex is analyzing your request…"
        )

        viewModelScope.launch {
            try {
                val recentHistory = withContext(Dispatchers.IO) {
                    repository.getRecentConversation(limit = 10)
                }

                withContext(Dispatchers.IO) {
                    repository.saveMessage(
                        ChatMessage(
                            isFromUser = true,
                            text = command
                        )
                    )
                }

                val response = alexBrain.processCommand(
                    userInput = command,
                    recentHistory = recentHistory,
                    installedAppNames = installedAppNames.value,
                    onStreamingStatus = { status ->
                        _transient.value = _transient.value.copy(processingLabel = status)
                    }
                )

                val currentSettings = uiState.value.settings
                val executedLogs = if (response.actions.isNotEmpty()) {
                    _transient.value = _transient.value.copy(
                        processingLabel = "Executing ${response.actions.size} task(s)…"
                    )
                    executor.executeActions(
                        actions = response.actions,
                        autoSendAccessibility = currentSettings.autoSendAccessibility
                    )
                } else {
                    emptyList()
                }

                withContext(Dispatchers.IO) {
                    repository.saveMessage(
                        ChatMessage(
                            isFromUser = false,
                            text = response.reply,
                            intentSummary = response.intentSummary,
                            speechText = response.speechText,
                            actions = executedLogs
                        )
                    )
                }

                if (currentSettings.speakReplies || fromVoice) {
                    voiceController.speak(
                        text = response.speechText,
                        languageTag = currentSettings.voiceLanguageTag,
                        elevenLabsApiKey = currentSettings.elevenLabsApiKey,
                        elevenLabsVoiceId = currentSettings.elevenLabsVoiceId
                    )
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Alex request timed out", e)
                saveErrorMessage("Request timed out while contacting Alex. Please try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Alex failed to process command", e)
                saveErrorMessage(
                    e.localizedMessage ?: "Unable to reach Alex AI right now. Check connection and try again."
                )
            } finally {
                _transient.value = _transient.value.copy(
                    isProcessing = false,
                    processingLabel = ""
                )
            }
        }
    }

    private suspend fun saveErrorMessage(message: String) {
        withContext(Dispatchers.IO) {
            repository.saveMessage(
                ChatMessage(
                    isFromUser = false,
                    text = message,
                    intentSummary = "Connection / AI Error",
                    isError = true
                )
            )
        }
    }

    fun reRunAction(action: AssistantAction) {
        val result = executor.executeSingle(
            action = action,
            autoSendAccessibility = uiState.value.settings.autoSendAccessibility
        )
        val settings = uiState.value.settings
        if (settings.speakReplies) {
            voiceController.speak(
                text = "Ho gaya boss, ${action.displayTitle()}",
                languageTag = settings.voiceLanguageTag,
                elevenLabsApiKey = settings.elevenLabsApiKey,
                elevenLabsVoiceId = settings.elevenLabsVoiceId
            )
        }
        showSnackbar(result.statusDetail)
    }

    fun startVoiceListening() {
        val localeTag = uiState.value.settings.voiceLanguageTag
        voiceController.startListening(localeTag) { spokenText ->
            if (spokenText.isNotBlank()) {
                sendCommand(rawCommand = spokenText, fromVoice = true)
            }
        }
    }

    fun stopVoiceListening() {
        voiceController.stopListening()
    }

    fun speakMessage(text: String) {
        val settings = uiState.value.settings
        voiceController.speak(
            text = text,
            languageTag = settings.voiceLanguageTag,
            elevenLabsApiKey = settings.elevenLabsApiKey,
            elevenLabsVoiceId = settings.elevenLabsVoiceId
        )
    }

    fun playIntroGreeting() {
        voiceController.playIntroVoice()
    }

    fun stopSpeaking() {
        voiceController.stopSpeaking()
    }

    fun copyText(text: String) {
        executor.copyToClipboard("Alex Copy", text)
        showSnackbar("Copied to clipboard")
    }

    fun clearChat() {
        viewModelScope.launch(Dispatchers.IO) {
            repository.clearConversation()
        }
        showSnackbar("Conversation cleared")
    }

    fun addRoutine(title: String, command: String, category: String) {
        if (title.isBlank() || command.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            repository.addRoutine(title, command, category, isPinned = true)
        }
        showSnackbar("Routine '$title' saved")
    }

    fun deleteRoutine(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteRoutine(id)
        }
    }

    fun setSpeakReplies(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setSpeakReplies(enabled)
            if (!enabled) voiceController.stopSpeaking()
        }
    }

    fun setAutoSendAccessibility(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setAutoSendAccessibility(enabled)
        }
    }

    fun setVoiceLanguageTag(tag: String) {
        viewModelScope.launch {
            preferences.setVoiceLanguageTag(tag)
        }
    }

    fun setDarkThemeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setDarkThemeEnabled(enabled)
        }
    }

    fun saveElevenLabsConfig(apiKey: String, voiceId: String) {
        viewModelScope.launch {
            preferences.setElevenLabsConfig(apiKey, voiceId)
            val resolvedVoice = voiceId.trim().ifBlank { com.example.data.DEFAULT_ELEVENLABS_JESSICA_VOICE_ID }
            if (apiKey.isNotBlank()) {
                voiceController.speak(
                    text = "Hello boss, I am Alex. Ab main bilkul isi voice mein baat karungi.",
                    languageTag = uiState.value.settings.voiceLanguageTag,
                    elevenLabsApiKey = apiKey.trim(),
                    elevenLabsVoiceId = resolvedVoice
                )
                showSnackbar("ElevenLabs Jessica voice saved & active")
            } else {
                showSnackbar("Using Neural Female AI Voice (Leda)")
            }
        }
    }

    fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            appContext.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Could not open accessibility settings", e)
            showSnackbar("Open Android Settings -> Accessibility -> Alex Hands-Free Assistant")
        }
    }

    fun dismissVoiceError() {
        voiceController.clearVoiceError()
    }

    fun showSnackbar(message: String) {
        _transient.value = _transient.value.copy(snackbarMessage = message)
    }

    fun clearSnackbar() {
        _transient.value = _transient.value.copy(snackbarMessage = null)
    }

    override fun onCleared() {
        voiceController.release()
        super.onCleared()
    }
}
