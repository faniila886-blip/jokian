package com.example.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "velorunner_gform_prefs")

enum class MultiProfileRowMode(val label: String, val description: String) {
    SAME_ROW_ALL_PROFILES(
        label = "Baris Pilihan / Aktif",
        description = "Tiap profile pakai CSV & baris pilihannya sendiri (atau baris global jika ikut Default)."
    ),
    ROUND_ROBIN_PER_PROFILE(
        label = "Bagi Baris Otomatis",
        description = "Profile yang memakai CSV yang sama otomatis mendapat baris berurutan berbeda."
    )
}

data class AppSettings(
    val isWatcherArmed: Boolean = false,
    val spamMode: Boolean = false, // Mode Ngengkel (20x/300ms -> 50x retry)
    val activeCsvDatasetId: Long = 0L,
    val currentCsvIndex: Int = 0,
    val multiProfileRowMode: String = MultiProfileRowMode.SAME_ROW_ALL_PROFILES.name,
    val listenWhatsApp: Boolean = true,
    val listenWhatsAppBusiness: Boolean = true,
    val onlyFormsGleLinks: Boolean = true,
    val linkCooldownSeconds: Int = 3,
    val apiMaxAttempts: Int = 20,
    val spamMaxShots: Int = 20,
    val spamIntervalMs: Int = 300,
    val spamNormalRetryMax: Int = 50,
    val compressPhotoEnabled: Boolean = true,
    val isDarkTheme: Boolean = true,
    val lastFormUrl: String = "",
    val lastHrefMatched: String = "",
    val lastCsvFileName: String = ""
)

class SettingsStore(private val context: Context) {

    private object Keys {
        val WATCHER_ARMED = booleanPreferencesKey("watcher_armed")
        val SPAM_MODE = booleanPreferencesKey("spam_mode")
        val ACTIVE_CSV_DATASET_ID = longPreferencesKey("active_csv_dataset_id")
        val CURRENT_CSV_INDEX = intPreferencesKey("current_csv_index")
        val ROW_MODE = stringPreferencesKey("multi_profile_row_mode")
        val LISTEN_WA = booleanPreferencesKey("listen_wa")
        val LISTEN_WA_BIZ = booleanPreferencesKey("listen_wa_biz")
        val ONLY_FORMS_GLE = booleanPreferencesKey("only_forms_gle")
        val COOLDOWN_SEC = intPreferencesKey("cooldown_sec")
        val API_MAX_ATTEMPTS = intPreferencesKey("api_max_attempts")
        val SPAM_MAX_SHOTS = intPreferencesKey("spam_max_shots")
        val SPAM_INTERVAL_MS = intPreferencesKey("spam_interval_ms")
        val SPAM_RETRY_MAX = intPreferencesKey("spam_retry_max")
        val COMPRESS_PHOTO = booleanPreferencesKey("compress_photo")
        val DARK_THEME = booleanPreferencesKey("dark_theme")
        val LAST_FORM_URL = stringPreferencesKey("last_form_url")
        val LAST_HREF_MATCHED = stringPreferencesKey("last_href_matched")
        val LAST_CSV_FILENAME = stringPreferencesKey("last_csv_filename")
    }

    val settingsFlow: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        AppSettings(
            isWatcherArmed = prefs[Keys.WATCHER_ARMED] ?: false,
            spamMode = prefs[Keys.SPAM_MODE] ?: false,
            activeCsvDatasetId = prefs[Keys.ACTIVE_CSV_DATASET_ID] ?: 0L,
            currentCsvIndex = prefs[Keys.CURRENT_CSV_INDEX] ?: 0,
            multiProfileRowMode = prefs[Keys.ROW_MODE] ?: MultiProfileRowMode.SAME_ROW_ALL_PROFILES.name,
            listenWhatsApp = prefs[Keys.LISTEN_WA] ?: true,
            listenWhatsAppBusiness = prefs[Keys.LISTEN_WA_BIZ] ?: true,
            onlyFormsGleLinks = prefs[Keys.ONLY_FORMS_GLE] ?: true,
            linkCooldownSeconds = prefs[Keys.COOLDOWN_SEC] ?: 3,
            apiMaxAttempts = prefs[Keys.API_MAX_ATTEMPTS] ?: 20,
            spamMaxShots = prefs[Keys.SPAM_MAX_SHOTS] ?: 20,
            spamIntervalMs = prefs[Keys.SPAM_INTERVAL_MS] ?: 300,
            spamNormalRetryMax = prefs[Keys.SPAM_RETRY_MAX] ?: 50,
            compressPhotoEnabled = prefs[Keys.COMPRESS_PHOTO] ?: true,
            isDarkTheme = prefs[Keys.DARK_THEME] ?: true,
            lastFormUrl = prefs[Keys.LAST_FORM_URL] ?: "",
            lastHrefMatched = prefs[Keys.LAST_HREF_MATCHED] ?: "",
            lastCsvFileName = prefs[Keys.LAST_CSV_FILENAME] ?: ""
        )
    }

    suspend fun setWatcherArmed(armed: Boolean) {
        context.dataStore.edit { it[Keys.WATCHER_ARMED] = armed }
    }

    suspend fun setSpamMode(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SPAM_MODE] = enabled }
    }

    suspend fun setActiveCsvDatasetId(datasetId: Long) {
        context.dataStore.edit { it[Keys.ACTIVE_CSV_DATASET_ID] = datasetId.coerceAtLeast(0L) }
    }

    suspend fun setCurrentCsvIndex(index: Int) {
        context.dataStore.edit { it[Keys.CURRENT_CSV_INDEX] = index.coerceAtLeast(0) }
    }

    suspend fun setMultiProfileRowMode(mode: String) {
        context.dataStore.edit { it[Keys.ROW_MODE] = mode }
    }

    suspend fun setListenWhatsApp(enabled: Boolean) {
        context.dataStore.edit { it[Keys.LISTEN_WA] = enabled }
    }

    suspend fun setListenWhatsAppBusiness(enabled: Boolean) {
        context.dataStore.edit { it[Keys.LISTEN_WA_BIZ] = enabled }
    }

    suspend fun setOnlyFormsGleLinks(onlyFormsGle: Boolean) {
        context.dataStore.edit { it[Keys.ONLY_FORMS_GLE] = onlyFormsGle }
    }

    suspend fun setCompressPhotoEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.COMPRESS_PHOTO] = enabled }
    }

    suspend fun setApiConfig(apiMaxAttempts: Int, spamShots: Int, spamIntervalMs: Int) {
        context.dataStore.edit {
            it[Keys.API_MAX_ATTEMPTS] = apiMaxAttempts.coerceIn(1, 50)
            it[Keys.SPAM_MAX_SHOTS] = spamShots.coerceIn(1, 40)
            it[Keys.SPAM_INTERVAL_MS] = spamIntervalMs.coerceIn(50, 3000)
        }
    }

    suspend fun setDarkTheme(dark: Boolean) {
        context.dataStore.edit { it[Keys.DARK_THEME] = dark }
    }

    suspend fun updateLastMatchedLink(url: String) {
        context.dataStore.edit {
            it[Keys.LAST_FORM_URL] = url
            it[Keys.LAST_HREF_MATCHED] = url
        }
    }

    suspend fun clearLastHrefMatched() {
        context.dataStore.edit {
            it[Keys.LAST_HREF_MATCHED] = ""
        }
    }

    suspend fun setLastCsvFileName(name: String) {
        context.dataStore.edit { it[Keys.LAST_CSV_FILENAME] = name }
    }
}
