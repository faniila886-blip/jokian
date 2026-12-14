package com.example.ui.viewmodel

import android.app.Application
import android.content.Context
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.VeloRunnerApp
import com.example.data.model.ActivityLogEntity
import com.example.data.model.ApiReportEntity
import com.example.data.model.BrowserProfile
import com.example.data.model.CsvRowEntity
import com.example.data.repository.AppSettings
import com.example.engine.CaughtLinkEvent
import com.example.engine.ConsoleLine
import com.example.engine.CsvParser
import com.example.engine.LinkExtractor
import com.example.engine.ProfileRunState
import com.example.engine.ProfileWebViewHelper
import com.example.engine.ReportExporter
import com.example.service.ImGuiOverlayService
import com.example.service.PermissionHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class PermissionStatus(
    val canDrawOverlays: Boolean = false,
    val isWaNotificationAccessEnabled: Boolean = false,
    val hasPostNotifications: Boolean = true
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as VeloRunnerApp
    val repository = app.repository
    val settingsStore = app.settingsStore
    val coordinator = app.coordinator

    val profiles: StateFlow<List<BrowserProfile>> = repository.profilesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val csvRows: StateFlow<List<CsvRowEntity>> = repository.csvRowsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentReports: StateFlow<List<ApiReportEntity>> = repository.recentReportsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentActivityLogs: StateFlow<List<ActivityLogEntity>> = repository.recentActivityLogsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val settings: StateFlow<AppSettings> = settingsStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())

    val isOverlayRunning: StateFlow<Boolean> = coordinator.isOverlayRunning
    val isWaListenerConnected: StateFlow<Boolean> = coordinator.isWaListenerConnected
    val isBurstRunning: StateFlow<Boolean> = coordinator.isBurstRunning
    val profileStates: StateFlow<Map<Long, ProfileRunState>> = coordinator.profileStates
    val consoleLines: StateFlow<List<ConsoleLine>> = coordinator.consoleLines
    val lastCaughtLink: StateFlow<CaughtLinkEvent?> = coordinator.lastCaughtLink

    private val _permissions = MutableStateFlow(PermissionStatus())
    val permissions: StateFlow<PermissionStatus> = _permissions.asStateFlow()

    init {
        refreshPermissions()
    }

    fun refreshPermissions() {
        val ctx = getApplication<Application>()
        _permissions.value = PermissionStatus(
            canDrawOverlays = PermissionHelper.canDrawOverlays(ctx),
            isWaNotificationAccessEnabled = PermissionHelper.isNotificationListenerEnabled(ctx),
            hasPostNotifications = PermissionHelper.hasPostNotificationsPermission(ctx)
        )
    }

    fun toggleOverlayService() {
        val ctx = getApplication<Application>()
        if (isOverlayRunning.value) {
            ImGuiOverlayService.stop(ctx)
        } else if (PermissionHelper.canDrawOverlays(ctx)) {
            ImGuiOverlayService.start(ctx)
        }
    }

    fun startWatcher() = coordinator.startWatcher()
    fun stopWatcher() = coordinator.stopWatcher()

    fun setSpamMode(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.setSpamMode(enabled)
            coordinator.appendLog(
                if (enabled) "WA" else "INFO",
                if (enabled) "🔥 Mode Ngengkel: AKTIF Siap Ratakan Lawan" else "Mode Ngengkel: NONAKTIF Main Alus"
            )
        }
    }

    fun setMultiProfileRowMode(mode: String) {
        viewModelScope.launch { settingsStore.setMultiProfileRowMode(mode) }
    }

    fun setCurrentCsvIndex(index: Int) {
        viewModelScope.launch {
            settingsStore.setCurrentCsvIndex(index)
            val rows = repository.getCsvRowsOnce()
            val prof = repository.getEnabledProfiles().firstOrNull { it.hasSapisidAuth() }
            rows.getOrNull(index)?.let { coordinator.prewarmPhotoForRow(it, prof) }
        }
    }

    fun setListenWhatsApp(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setListenWhatsApp(enabled) }
    }

    fun setListenWhatsAppBusiness(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setListenWhatsAppBusiness(enabled) }
    }

    fun setOnlyFormsGleLinks(onlyFormsGle: Boolean) {
        viewModelScope.launch { settingsStore.setOnlyFormsGleLinks(onlyFormsGle) }
    }

    fun setCompressPhotoEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setCompressPhotoEnabled(enabled) }
    }

    fun setApiConfig(apiMaxAttempts: Int, spamShots: Int, spamIntervalMs: Int) {
        viewModelScope.launch { settingsStore.setApiConfig(apiMaxAttempts, spamShots, spamIntervalMs) }
    }

    fun setDarkTheme(dark: Boolean) {
        viewModelScope.launch { settingsStore.setDarkTheme(dark) }
    }

    fun fireManualLink(url: String) = coordinator.fireManualLink(url, "MANUAL")

    fun simulateWhatsAppNotification(rawMessage: String, sender: String) {
        val urls = LinkExtractor.extractGoogleFormLinks(rawMessage)
            .ifEmpty { LinkExtractor.extractUrls(rawMessage) }
        if (urls.isEmpty()) {
            coordinator.appendLog("WARN", "Pesan WA simulasi tidak mengandung link forms.gle/ atau URL valid.")
            return
        }
        urls.forEach { url ->
            coordinator.onWhatsAppLinkCaptured(
                url = url,
                sender = sender.ifBlank { "WA Test" },
                source = "TEST_WA"
            )
        }
    }

    fun handleIncomingSharedText(sharedText: String) {
        val urls = LinkExtractor.extractGoogleFormLinks(sharedText)
            .ifEmpty { LinkExtractor.extractUrls(sharedText) }
        urls.forEach { url ->
            coordinator.onWhatsAppLinkCaptured(url = url, sender = "Share Sheet", source = "SHARE")
        }
    }

    fun clearConsoleDisplayOnly() = coordinator.clearConsoleDisplayOnly()

    // CSV
    fun importCsvText(fileName: String, text: String, onResult: (Int) -> Unit = {}) {
        viewModelScope.launch {
            val parsed = CsvParser.parse(text)
            if (parsed.isEmpty()) {
                coordinator.appendLog("ERR", "CSV '$fileName' kosong atau format kolom tidak valid.")
                onResult(0)
                return@launch
            }
            coordinator.formEngine.photoCompressor.clearCache()
            repository.clearAllReportsAndLogs()
            repository.replaceCsvRows(parsed)
            settingsStore.setCurrentCsvIndex(0)
            settingsStore.setLastCsvFileName(fileName)
            coordinator.appendLog("OK", "CSV dimuat ($fileName): ${parsed.size} baris siap (Full API | kompres 3-5KB).")
            val prof = repository.getEnabledProfiles().firstOrNull { it.hasSapisidAuth() }
            coordinator.prewarmPhotoForRow(parsed.first(), prof)
            onResult(parsed.size)
        }
    }

    fun clearCsvRows() {
        viewModelScope.launch {
            repository.clearCsvRows()
            settingsStore.setCurrentCsvIndex(0)
            settingsStore.setLastCsvFileName("")
        }
    }

    // Profiles
    fun createProfile(
        name: String,
        userAgentMode: String,
        customUserAgent: String,
        colorHex: Long
    ) {
        viewModelScope.launch {
            repository.createProfile(name, userAgentMode, customUserAgent, colorHex)
            coordinator.appendLog("INFO", "Profile '$name' dibuat.")
        }
    }

    fun updateProfile(profile: BrowserProfile) {
        viewModelScope.launch { repository.updateProfile(profile) }
    }

    fun deleteProfile(profile: BrowserProfile) {
        viewModelScope.launch {
            ProfileWebViewHelper.clearProfileData(profile)
            repository.deleteProfile(profile)
            coordinator.appendLog("WARN", "Profile '${profile.name}' dihapus.")
        }
    }

    fun setProfileEnabled(id: Long, enabled: Boolean) {
        viewModelScope.launch { repository.setProfileEnabled(id, enabled) }
    }

    fun saveGoogleSession(
        profile: BrowserProfile,
        cookies: String,
        email: String,
        isLoggedIn: Boolean,
        sapisid: String,
        sapisid1p: String,
        sapisid3p: String,
        ouid: String,
        authUser: String
    ) {
        viewModelScope.launch {
            repository.updateGoogleSession(
                id = profile.id,
                cookies = cookies,
                email = email.ifBlank { profile.googleEmail },
                isLoggedIn = isLoggedIn,
                sapisid = sapisid,
                sapisid1p = sapisid1p,
                sapisid3p = sapisid3p,
                ouid = ouid.ifBlank { profile.ouid },
                authUser = authUser.ifBlank { profile.authUser }
            )
            coordinator.appendLog(
                "OK",
                "Cookies Google tersimpan untuk '${profile.name}' (SAPISID=${sapisid.isNotBlank()}, 1P=${sapisid1p.isNotBlank()}, 3P=${sapisid3p.isNotBlank()})"
            )
        }
    }

    // Reports & Logs
    fun exportTwoReportFiles(context: Context) {
        viewModelScope.launch {
            val reports = repository.getAllReportsOnce()
            val logs = repository.getAllActivityLogsOnce()
            val rowsCount = repository.getCsvRowsOnce().size
            val ok = ReportExporter.exportAndShareBothFiles(
                context = context,
                reports = reports,
                activityLogs = logs,
                settings = settings.value,
                totalRows = rowsCount
            )
            if (!ok) {
                Toast.makeText(
                    context,
                    "Belum ada laporan respon maupun log kegiatan yang tercatat.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun clearAllReportsAndLogs() {
        viewModelScope.launch {
            repository.clearAllReportsAndLogs()
            coordinator.clearConsoleDisplayOnly()
        }
    }
}
