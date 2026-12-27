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

enum class WaLinkSourceMode(
    val label: String,
    val shortLabel: String,
    val description: String
) {
    WA_ANDROID(
        label = "WA Android",
        shortLabel = "WA HP",
        description = "Tangkap link dari notifikasi & layar chat aplikasi WhatsApp / WA Business di HP."
    ),
    WA_WEB(
        label = "WA Web",
        shortLabel = "WA Web",
        description = "Tangkap link real-time langsung dari menu WA Web di dalam aplikasi (tanpa izin notif/aksesibilitas)."
    ),
    BOTH(
        label = "Keduanya",
        shortLabel = "Semua",
        description = "Aktifkan penangkap link dari WA Android maupun WA Web sekaligus."
    )
}

enum class WaReportSendFormat(val label: String, val shortLabel: String) {
    TEXT(label = "Teks Langsung", shortLabel = "Teks"),
    FILE(label = "File .txt", shortLabel = "File .txt"),
    BOTH(label = "Keduanya (Teks + .txt)", shortLabel = "Keduanya")
}

data class AppSettings(
    val isWatcherArmed: Boolean = false,
    val spamMode: Boolean = false, // Mode Ngengkel (20x/300ms -> 50x retry)
    val activeCsvDatasetId: Long = 0L,
    val currentCsvIndex: Int = 0,
    val multiProfileRowMode: String = MultiProfileRowMode.SAME_ROW_ALL_PROFILES.name,
    val waLinkSourceMode: String = WaLinkSourceMode.WA_ANDROID.name,
    val waWebWasLoggedIn: Boolean = false,
    val listenWhatsApp: Boolean = true,
    val listenWhatsAppBusiness: Boolean = true,
    val onlyFormsGleLinks: Boolean = true,
    val linkCooldownSeconds: Int = 3,
    val apiMaxAttempts: Int = 20,
    val spamMaxShots: Int = 20,
    val spamIntervalMinMs: Int = 100,
    val spamIntervalMaxMs: Int = 300,
    val spamNormalRetryMax: Int = 50,
    val compressPhotoEnabled: Boolean = true,
    val isDarkTheme: Boolean = true,
    val autoSendWaReport: Boolean = false,
    val autoSendWaGroupName: String = "simulasi",
    val autoSendWaFormat: String = WaReportSendFormat.TEXT.name,
    val githubBetaEnabled: Boolean = false,
    val githubOwner: String = "",
    val githubRepo: String = "",
    val githubBranch: String = "main",
    val githubWorkflowFile: String = "gform-beta-runner.yml",
    val githubToken: String = "",
    val githubMaxMinutes: Int = 120,
    val githubRelayUrl: String = "",
    val githubRelaySecret: String = "",
    val lastFormUrl: String = "",
    val lastHrefMatched: String = "",
    val lastCsvFileName: String = "",
    val lastCsvImportUrl: String = "",
    val lastAccountImportUrl: String = ""
) {
    val spamIntervalLabel: String
        get() = if (spamIntervalMinMs == spamIntervalMaxMs) {
            "${spamIntervalMinMs}ms"
        } else {
            "${spamIntervalMinMs}-${spamIntervalMaxMs}ms"
        }

    val resolvedLinkSource: WaLinkSourceMode
        get() = WaLinkSourceMode.entries.firstOrNull { it.name == waLinkSourceMode }
            ?: WaLinkSourceMode.WA_ANDROID

    val usesWaAndroidSource: Boolean
        get() = resolvedLinkSource == WaLinkSourceMode.WA_ANDROID || resolvedLinkSource == WaLinkSourceMode.BOTH

    val usesWaWebSource: Boolean
        get() = resolvedLinkSource == WaLinkSourceMode.WA_WEB || resolvedLinkSource == WaLinkSourceMode.BOTH

    val resolvedWaReportFormat: WaReportSendFormat
        get() = WaReportSendFormat.entries.firstOrNull { it.name == autoSendWaFormat }
            ?: WaReportSendFormat.TEXT
}

class SettingsStore(private val context: Context) {

    private object Keys {
        val WATCHER_ARMED = booleanPreferencesKey("watcher_armed")
        val SPAM_MODE = booleanPreferencesKey("spam_mode")
        val ACTIVE_CSV_DATASET_ID = longPreferencesKey("active_csv_dataset_id")
        val CURRENT_CSV_INDEX = intPreferencesKey("current_csv_index")
        val ROW_MODE = stringPreferencesKey("multi_profile_row_mode")
        val WA_LINK_SOURCE_MODE = stringPreferencesKey("wa_link_source_mode")
        val WA_WEB_WAS_LOGGED_IN = booleanPreferencesKey("wa_web_was_logged_in")
        val LISTEN_WA = booleanPreferencesKey("listen_wa")
        val LISTEN_WA_BIZ = booleanPreferencesKey("listen_wa_biz")
        val ONLY_FORMS_GLE = booleanPreferencesKey("only_forms_gle")
        val COOLDOWN_SEC = intPreferencesKey("cooldown_sec")
        val API_MAX_ATTEMPTS = intPreferencesKey("api_max_attempts")
        val SPAM_MAX_SHOTS = intPreferencesKey("spam_max_shots")
        val SPAM_INTERVAL_MS = intPreferencesKey("spam_interval_ms")
        val SPAM_INTERVAL_MIN_MS = intPreferencesKey("spam_interval_min_ms")
        val SPAM_INTERVAL_MAX_MS = intPreferencesKey("spam_interval_max_ms")
        val SPAM_RETRY_MAX = intPreferencesKey("spam_retry_max")
        val COMPRESS_PHOTO = booleanPreferencesKey("compress_photo")
        val DARK_THEME = booleanPreferencesKey("dark_theme")
        val AUTO_SEND_WA_REPORT = booleanPreferencesKey("auto_send_wa_report")
        val AUTO_SEND_WA_GROUP_NAME = stringPreferencesKey("auto_send_wa_group_name")
        val AUTO_SEND_WA_FORMAT = stringPreferencesKey("auto_send_wa_format")
        val GITHUB_BETA_ENABLED = booleanPreferencesKey("github_beta_enabled")
        val GITHUB_OWNER = stringPreferencesKey("github_owner")
        val GITHUB_REPO = stringPreferencesKey("github_repo")
        val GITHUB_BRANCH = stringPreferencesKey("github_branch")
        val GITHUB_WORKFLOW_FILE = stringPreferencesKey("github_workflow_file")
        val GITHUB_TOKEN = stringPreferencesKey("github_token")
        val GITHUB_MAX_MINUTES = intPreferencesKey("github_max_minutes")
        val GITHUB_RELAY_URL = stringPreferencesKey("github_relay_url")
        val GITHUB_RELAY_SECRET = stringPreferencesKey("github_relay_secret")
        val LAST_FORM_URL = stringPreferencesKey("last_form_url")
        val LAST_HREF_MATCHED = stringPreferencesKey("last_href_matched")
        val LAST_CSV_FILENAME = stringPreferencesKey("last_csv_filename")
        val LAST_CSV_IMPORT_URL = stringPreferencesKey("last_csv_import_url")
        val LAST_ACCOUNT_IMPORT_URL = stringPreferencesKey("last_account_import_url")
    }

    val settingsFlow: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        val legacyInterval = prefs[Keys.SPAM_INTERVAL_MS]
        val rawMin = prefs[Keys.SPAM_INTERVAL_MIN_MS] ?: legacyInterval ?: 100
        val rawMax = prefs[Keys.SPAM_INTERVAL_MAX_MS] ?: legacyInterval ?: 300
        val safeMin = minOf(rawMin.coerceAtLeast(0), rawMax.coerceAtLeast(0))
        val safeMax = maxOf(rawMin.coerceAtLeast(0), rawMax.coerceAtLeast(0))
        AppSettings(
            isWatcherArmed = prefs[Keys.WATCHER_ARMED] ?: false,
            spamMode = prefs[Keys.SPAM_MODE] ?: false,
            activeCsvDatasetId = prefs[Keys.ACTIVE_CSV_DATASET_ID] ?: 0L,
            currentCsvIndex = prefs[Keys.CURRENT_CSV_INDEX] ?: 0,
            multiProfileRowMode = prefs[Keys.ROW_MODE] ?: MultiProfileRowMode.SAME_ROW_ALL_PROFILES.name,
            waLinkSourceMode = prefs[Keys.WA_LINK_SOURCE_MODE] ?: WaLinkSourceMode.WA_ANDROID.name,
            waWebWasLoggedIn = prefs[Keys.WA_WEB_WAS_LOGGED_IN] ?: false,
            listenWhatsApp = prefs[Keys.LISTEN_WA] ?: true,
            listenWhatsAppBusiness = prefs[Keys.LISTEN_WA_BIZ] ?: true,
            onlyFormsGleLinks = prefs[Keys.ONLY_FORMS_GLE] ?: true,
            linkCooldownSeconds = prefs[Keys.COOLDOWN_SEC] ?: 3,
            apiMaxAttempts = (prefs[Keys.API_MAX_ATTEMPTS] ?: 20).coerceAtLeast(1),
            spamMaxShots = (prefs[Keys.SPAM_MAX_SHOTS] ?: 20).coerceAtLeast(1),
            spamIntervalMinMs = safeMin,
            spamIntervalMaxMs = safeMax,
            spamNormalRetryMax = (prefs[Keys.SPAM_RETRY_MAX] ?: 50).coerceAtLeast(1),
            compressPhotoEnabled = prefs[Keys.COMPRESS_PHOTO] ?: true,
            isDarkTheme = prefs[Keys.DARK_THEME] ?: true,
            autoSendWaReport = prefs[Keys.AUTO_SEND_WA_REPORT] ?: false,
            autoSendWaGroupName = prefs[Keys.AUTO_SEND_WA_GROUP_NAME]?.takeIf { it.isNotBlank() } ?: "simulasi",
            autoSendWaFormat = prefs[Keys.AUTO_SEND_WA_FORMAT] ?: WaReportSendFormat.TEXT.name,
            githubBetaEnabled = prefs[Keys.GITHUB_BETA_ENABLED] ?: false,
            githubOwner = prefs[Keys.GITHUB_OWNER] ?: "",
            githubRepo = prefs[Keys.GITHUB_REPO] ?: "",
            githubBranch = prefs[Keys.GITHUB_BRANCH]?.takeIf { it.isNotBlank() } ?: "main",
            githubWorkflowFile = prefs[Keys.GITHUB_WORKFLOW_FILE]?.takeIf { it.isNotBlank() } ?: "gform-beta-runner.yml",
            githubToken = prefs[Keys.GITHUB_TOKEN] ?: "",
            githubMaxMinutes = (prefs[Keys.GITHUB_MAX_MINUTES] ?: 120).coerceIn(5, 350),
            githubRelayUrl = prefs[Keys.GITHUB_RELAY_URL] ?: "",
            githubRelaySecret = prefs[Keys.GITHUB_RELAY_SECRET] ?: "",
            lastFormUrl = prefs[Keys.LAST_FORM_URL] ?: "",
            lastHrefMatched = prefs[Keys.LAST_HREF_MATCHED] ?: "",
            lastCsvFileName = prefs[Keys.LAST_CSV_FILENAME] ?: "",
            lastCsvImportUrl = prefs[Keys.LAST_CSV_IMPORT_URL] ?: "",
            lastAccountImportUrl = prefs[Keys.LAST_ACCOUNT_IMPORT_URL] ?: ""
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

    suspend fun setWaLinkSourceMode(mode: WaLinkSourceMode) {
        context.dataStore.edit { it[Keys.WA_LINK_SOURCE_MODE] = mode.name }
    }

    suspend fun setWaWebWasLoggedIn(loggedIn: Boolean) {
        context.dataStore.edit { it[Keys.WA_WEB_WAS_LOGGED_IN] = loggedIn }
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

    suspend fun setApiConfig(
        apiMaxAttempts: Int,
        spamShots: Int,
        spamIntervalMinMs: Int,
        spamIntervalMaxMs: Int
    ) {
        val rawMin = spamIntervalMinMs.coerceAtLeast(0)
        val rawMax = spamIntervalMaxMs.coerceAtLeast(0)
        val safeMin = minOf(rawMin, rawMax)
        val safeMax = maxOf(rawMin, rawMax)
        context.dataStore.edit {
            it[Keys.API_MAX_ATTEMPTS] = apiMaxAttempts.coerceAtLeast(1)
            it[Keys.SPAM_MAX_SHOTS] = spamShots.coerceAtLeast(1)
            it[Keys.SPAM_INTERVAL_MIN_MS] = safeMin
            it[Keys.SPAM_INTERVAL_MAX_MS] = safeMax
            it[Keys.SPAM_INTERVAL_MS] = safeMax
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

    suspend fun setLastCsvImportUrl(url: String) {
        context.dataStore.edit { it[Keys.LAST_CSV_IMPORT_URL] = url.trim() }
    }

    suspend fun setLastAccountImportUrl(url: String) {
        context.dataStore.edit { it[Keys.LAST_ACCOUNT_IMPORT_URL] = url.trim() }
    }

    suspend fun setAutoSendWaReport(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_SEND_WA_REPORT] = enabled }
    }

    suspend fun setAutoSendWaGroupName(groupName: String) {
        val clean = groupName.trim().ifBlank { "simulasi" }
        context.dataStore.edit { it[Keys.AUTO_SEND_WA_GROUP_NAME] = clean }
    }

    suspend fun setAutoSendWaFormat(format: WaReportSendFormat) {
        context.dataStore.edit { it[Keys.AUTO_SEND_WA_FORMAT] = format.name }
    }

    suspend fun setAutoSendWaConfig(groupName: String, format: WaReportSendFormat) {
        val clean = groupName.trim().ifBlank { "simulasi" }
        context.dataStore.edit {
            it[Keys.AUTO_SEND_WA_GROUP_NAME] = clean
            it[Keys.AUTO_SEND_WA_FORMAT] = format.name
        }
    }

    suspend fun setGithubBetaEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.GITHUB_BETA_ENABLED] = enabled }
    }

    suspend fun setGithubRunnerConfig(
        owner: String,
        repo: String,
        branch: String,
        workflowFile: String,
        token: String,
        maxMinutes: Int,
        relayUrl: String = "",
        relaySecret: String = ""
    ) {
        context.dataStore.edit {
            it[Keys.GITHUB_OWNER] = owner.trim()
            it[Keys.GITHUB_REPO] = repo.trim()
            it[Keys.GITHUB_BRANCH] = branch.trim().ifBlank { "main" }
            it[Keys.GITHUB_WORKFLOW_FILE] = workflowFile.trim().ifBlank { "gform-beta-runner.yml" }
            it[Keys.GITHUB_TOKEN] = token.trim()
            it[Keys.GITHUB_MAX_MINUTES] = maxMinutes.coerceIn(5, 350)
            it[Keys.GITHUB_RELAY_URL] = relayUrl.trim().trimEnd('/')
            it[Keys.GITHUB_RELAY_SECRET] = relaySecret.trim()
        }
    }
}
