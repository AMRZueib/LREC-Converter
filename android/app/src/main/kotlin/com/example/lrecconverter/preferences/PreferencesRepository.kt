package com.example.lrecconverter.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

enum class AppearanceMode(val wireValue: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark");

    companion object {
        fun fromWireOrDefault(value: String?): AppearanceMode =
            entries.firstOrNull { it.wireValue == value?.lowercase() } ?: SYSTEM
    }
}

enum class AppLanguage(val wireValue: String) {
    SYSTEM("system"),
    EN("en"),
    AR("ar");

    companion object {
        fun fromWireOrDefault(value: String?): AppLanguage =
            entries.firstOrNull { it.wireValue == value?.lowercase() } ?: SYSTEM
    }
}

data class AppPreferencesSnapshot(
    val appearance: AppearanceMode = AppearanceMode.SYSTEM,
    val language: AppLanguage = AppLanguage.SYSTEM,
    val setupComplete: Boolean = false,
    val setupSkipped: Boolean = false,
    val automaticGithubUpdates: Boolean = false,
    val lastGithubCheckMs: Long = 0,
) {
    fun toWireMap(): Map<String, Any> = mapOf(
        "appearance" to appearance.wireValue,
        "language" to language.wireValue,
        "setupComplete" to setupComplete,
        "setupSkipped" to setupSkipped,
        "automaticGithubUpdates" to automaticGithubUpdates,
        "lastGithubCheckMs" to lastGithubCheckMs,
    )
}

val Context.lrecPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "lrec_converter_preferences",
)

class PreferencesRepository(
    private val dataStore: DataStore<Preferences>,
) {
    private object Keys {
        val APPEARANCE = stringPreferencesKey("appearance")
        val LANGUAGE = stringPreferencesKey("language")
        val SETUP_COMPLETE = booleanPreferencesKey("setup_complete")
        val SETUP_SKIPPED = booleanPreferencesKey("setup_skipped")
        val AUTOMATIC_GITHUB_UPDATES = booleanPreferencesKey("automatic_github_updates")
        val LAST_GITHUB_CHECK = longPreferencesKey("last_github_check")
    }

    /**
     * Observes normalized preferences without writing/overriding stored values during load.
     */
    val preferencesFlow: Flow<AppPreferencesSnapshot> = dataStore.data.map { prefs ->
        AppPreferencesSnapshot(
            appearance = AppearanceMode.fromWireOrDefault(prefs[Keys.APPEARANCE]),
            language = AppLanguage.fromWireOrDefault(prefs[Keys.LANGUAGE]),
            setupComplete = prefs[Keys.SETUP_COMPLETE] ?: false,
            setupSkipped = prefs[Keys.SETUP_SKIPPED] ?: false,
            automaticGithubUpdates = prefs[Keys.AUTOMATIC_GITHUB_UPDATES] ?: false,
            lastGithubCheckMs = prefs[Keys.LAST_GITHUB_CHECK] ?: 0,
        )
    }

    suspend fun loadSnapshot(): AppPreferencesSnapshot = preferencesFlow.first()

    suspend fun updatePreferences(
        appearance: AppearanceMode? = null,
        language: AppLanguage? = null,
        setupComplete: Boolean? = null,
        setupSkipped: Boolean? = null,
        automaticGithubUpdates: Boolean? = null,
        lastGithubCheckMs: Long? = null,
    ) {
        dataStore.edit { prefs ->
            appearance?.let { prefs[Keys.APPEARANCE] = it.wireValue }
            language?.let { prefs[Keys.LANGUAGE] = it.wireValue }
            setupComplete?.let { prefs[Keys.SETUP_COMPLETE] = it }
            setupSkipped?.let { prefs[Keys.SETUP_SKIPPED] = it }
            automaticGithubUpdates?.let { prefs[Keys.AUTOMATIC_GITHUB_UPDATES] = it }
            lastGithubCheckMs?.let { prefs[Keys.LAST_GITHUB_CHECK] = it }
        }
    }

    suspend fun setAppearance(mode: AppearanceMode) = updatePreferences(appearance = mode)

    suspend fun setLanguage(language: AppLanguage) = updatePreferences(language = language)

    suspend fun setSetupStatus(complete: Boolean, skipped: Boolean) =
        updatePreferences(setupComplete = complete, setupSkipped = skipped)
}
