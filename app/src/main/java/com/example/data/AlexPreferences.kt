package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.alexDataStore: DataStore<Preferences> by preferencesDataStore(name = "alex_prefs")

const val DEFAULT_ELEVENLABS_JESSICA_VOICE_ID = "cgSgspJ2msm6clMCkdW9"

data class AlexSettings(
    val speakReplies: Boolean = true,
    val autoSendAccessibility: Boolean = false,
    val voiceLanguageTag: String = "en-IN",
    val darkThemeEnabled: Boolean = true,
    val elevenLabsApiKey: String = "",
    val elevenLabsVoiceId: String = DEFAULT_ELEVENLABS_JESSICA_VOICE_ID
)

class AlexPreferences(private val context: Context) {
    private object Keys {
        val SPEAK_REPLIES = booleanPreferencesKey("speak_replies")
        val AUTO_SEND = booleanPreferencesKey("auto_send_accessibility")
        val VOICE_LOCALE = stringPreferencesKey("voice_locale")
        val DARK_THEME = booleanPreferencesKey("dark_theme")
        val ELEVENLABS_API_KEY = stringPreferencesKey("elevenlabs_api_key")
        val ELEVENLABS_VOICE_ID = stringPreferencesKey("elevenlabs_voice_id")
    }

    val settingsFlow: Flow<AlexSettings> = context.alexDataStore.data.map { prefs ->
        AlexSettings(
            speakReplies = prefs[Keys.SPEAK_REPLIES] ?: true,
            autoSendAccessibility = prefs[Keys.AUTO_SEND] ?: false,
            voiceLanguageTag = prefs[Keys.VOICE_LOCALE] ?: "en-IN",
            darkThemeEnabled = prefs[Keys.DARK_THEME] ?: true,
            elevenLabsApiKey = prefs[Keys.ELEVENLABS_API_KEY] ?: "",
            elevenLabsVoiceId = prefs[Keys.ELEVENLABS_VOICE_ID]
                ?.takeIf { it.isNotBlank() }
                ?: DEFAULT_ELEVENLABS_JESSICA_VOICE_ID
        )
    }

    suspend fun setSpeakReplies(enabled: Boolean) {
        context.alexDataStore.edit { it[Keys.SPEAK_REPLIES] = enabled }
    }

    suspend fun setAutoSendAccessibility(enabled: Boolean) {
        context.alexDataStore.edit { it[Keys.AUTO_SEND] = enabled }
    }

    suspend fun setVoiceLanguageTag(tag: String) {
        context.alexDataStore.edit { it[Keys.VOICE_LOCALE] = tag }
    }

    suspend fun setDarkThemeEnabled(enabled: Boolean) {
        context.alexDataStore.edit { it[Keys.DARK_THEME] = enabled }
    }

    suspend fun setElevenLabsConfig(apiKey: String, voiceId: String) {
        context.alexDataStore.edit {
            it[Keys.ELEVENLABS_API_KEY] = apiKey.trim()
            it[Keys.ELEVENLABS_VOICE_ID] = voiceId.trim().ifBlank { DEFAULT_ELEVENLABS_JESSICA_VOICE_ID }
        }
    }
}
