package com.example.ui.viewmodel

import android.app.Activity
import android.app.AppOpsManager
import android.app.Application
import android.content.Context
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.VeloRunnerApp
import com.example.data.model.ActivityLogEntity
import com.example.data.model.ApiReportEntity
import com.example.data.model.BrowserProfile
import com.example.data.model.CsvDatasetEntity
import com.example.data.model.CsvRowEntity
import com.example.data.repository.AppSettings
import com.example.data.repository.WaLinkSourceMode
import com.example.engine.BotMoodState
import com.example.engine.CaughtLinkEvent
import com.example.engine.ConsoleLine
import com.example.engine.CsvParser
import com.example.engine.LinkExtractor
import com.example.engine.ProfileRunState
import com.example.engine.ProfileWebViewHelper
import com.example.engine.ReportExporter
import com.example.service.ImGuiOverlayService
import com.example.service.PermissionHelper
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class PermissionStatus(
    val canDrawOverlays: Boolean = false,
    val isWaNotificationAccessEnabled: Boolean = false,
    val isWaAccessibilityEnabled: Boolean = false,
    val hasPostNotifications: Boolean = true
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as VeloRunnerApp
    val repository = app.repository
    val settingsStore = app.settingsStore
    val coordinator = app.coordinator

    val profiles: StateFlow<List<BrowserProfile>> = repository.profilesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val csvDatasets: StateFlow<List<CsvDatasetEntity>> = repository.csvDatasetsFlow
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
    val isWaAccessibilityConnected: StateFlow<Boolean> = coordinator.isWaAccessibilityConnected
    val isWaWebConnected: StateFlow<Boolean> = coordinator.isWaWebConnected
    val waWebStatusDetail: StateFlow<String> = coordinator.waWebStatusDetail
    val waWebScanResetSignal: StateFlow<Long> = coordinator.waWebScanResetSignal
    val isBurstRunning: StateFlow<Boolean> = coordinator.isBurstRunning
    val botMoodState: StateFlow<BotMoodState> = coordinator.botMoodState
    val lastMissionSummary: StateFlow<String> = coordinator.lastMissionSummary
    val profileStates: StateFlow<Map<Long, ProfileRunState>> = coordinator.profileStates
    val consoleLines: StateFlow<List<ConsoleLine>> = coordinator.consoleLines
    val lastCaughtLink: StateFlow<CaughtLinkEvent?> = coordinator.lastCaughtLink

    private val _permissions = MutableStateFlow(PermissionStatus())
    val permissions: StateFlow<PermissionStatus> = _permissions.asStateFlow()

    private var retryRefreshJob: Job? = null
    private var appOpsManager: AppOpsManager? = null
    private var opChangedListener: AppOpsManager.OnOpChangedListener? = null

    init {
        refreshPermissions()
        registerOverlayOpWatcher()
    }

    private fun registerOverlayOpWatcher() {
        runCatching {
            val ctx = getApplication<Application>()
            val mgr = ctx.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return
            val listener = AppOpsManager.OnOpChangedListener { _, packageName ->
                if (packageName == ctx.packageName) {
                    viewModelScope.launch { refreshPermissions() }
                }
            }
            mgr.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, ctx.packageName, listener)
            appOpsManager = mgr
            opChangedListener = listener
        }
    }

    override fun onCleared() {
        super.onCleared()
        runCatching {
            val listener = opChangedListener
            if (listener != null) {
                appOpsManager?.stopWatchingMode(listener)
            }
        }
    }

    fun refreshPermissions(allowOverlayProbe: Boolean = false): Boolean {
        val ctx = getApplication<Application>()
        val overlayGranted = coordinator.isOverlayRunning.value ||
            PermissionHelper.canDrawOverlays(ctx) ||
            (allowOverlayProbe && PermissionHelper.probeOverlayWindow(ctx))
        _permissions.value = PermissionStatus(
            canDrawOverlays = overlayGranted,
            isWaNotificationAccessEnabled = PermissionHelper.isNotificationListenerEnabled(ctx),
            isWaAccessibilityEnabled = PermissionHelper.isAccessibilityServiceEnabled(ctx),
            hasPostNotifications = PermissionHelper.hasPostNotificationsPermission(ctx)
        )
        return overlayGranted
    }

    fun refreshPermissionsWithRetry() {
        refreshPermissions()
        retryRefreshJob?.cancel()
        retryRefreshJob = viewModelScope.launch {
            delay(250)
            refreshPermissions()
            delay(500)
            refreshPermissions()
            delay(900)
            refreshPermissions()
        }
    }

    fun toggleOverlayService(forceAttemptStart: Boolean = false) {
        val ctx = getApplication<Application>()
        if (isOverlayRunning.value) {
            ImGuiOverlayService.stop(ctx)
            return
        }
        val overlayReady = refreshPermissions(allowOverlayProbe = forceAttemptStart)
        if (overlayReady || forceAttemptStart) {
            runCatching {
                ImGuiOverlayService.start(ctx)
            }.onFailure { err ->
                coordinator.appendLog("ERR", "Gagal membuka Popup ImGui: ${err.message ?: err.javaClass.simpleName}")
                Toast.makeText(ctx, "Gagal membuka Popup ImGui: ${err.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun startWatcher() = coordinator.startWatcher()
    fun stopWatcher() = coordinator.stopWatcher()

    fun exitApp(activity: Activity) {
        coordinator.stopWatcher()
        ImGuiOverlayService.stop(activity)
        activity.finishAndRemoveTask()
    }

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

    fun selectGlobalCsvDataset(datasetId: Long) {
        viewModelScope.launch {
            settingsStore.setActiveCsvDatasetId(datasetId)
            settingsStore.setCurrentCsvIndex(0)
            val rows = repository.getCsvRowsForDataset(datasetId)
            val prof = repository.getEnabledProfiles().firstOrNull { it.hasSapisidAuth() }
            rows.firstOrNull()?.let { coordinator.prewarmPhotoForRow(it, prof) }
        }
    }

    fun setCurrentCsvIndex(index: Int, datasetId: Long? = null) {
        viewModelScope.launch {
            if (datasetId != null) {
                settingsStore.setActiveCsvDatasetId(datasetId)
            }
            settingsStore.setCurrentCsvIndex(index)
            val targetDs = datasetId ?: settings.value.activeCsvDatasetId
            val rows = if (targetDs > 0L) repository.getCsvRowsForDataset(targetDs) else repository.getCsvRowsOnce()
            val prof = repository.getEnabledProfiles().firstOrNull { it.hasSapisidAuth() }
            rows.getOrNull(index)?.let { coordinator.prewarmPhotoForRow(it, prof) }
        }
    }

    fun assignProfileCsv(profileId: Long, datasetId: Long, rowIndex: Int = 0) {
        viewModelScope.launch {
            repository.setProfileCsvDataset(profileId, datasetId, rowIndex)
            val prof = repository.getProfileById(profileId)
            val effectiveDs = if (datasetId > 0L) datasetId else {
                settings.value.activeCsvDatasetId.takeIf { it > 0L }
                    ?: repository.getCsvDatasetsOnce().firstOrNull()?.id ?: 0L
            }
            val rows = if (effectiveDs > 0L) repository.getCsvRowsForDataset(effectiveDs) else emptyList()
            rows.getOrNull(rowIndex)?.let { row ->
                if (prof?.hasSapisidAuth() == true) {
                    coordinator.prewarmPhotoForRow(row, prof)
                }
            }
            val dsName = if (datasetId == 0L) "Default Global"
            else repository.getCsvDatasetsOnce().firstOrNull { it.id == datasetId }?.name ?: "CSV #$datasetId"
            coordinator.appendLog("INFO", "Profile '${prof?.name ?: profileId}' diarahkan ke $dsName (baris #${rowIndex + 1}).")
        }
    }

    fun setProfileCsvRowIndex(profileId: Long, rowIndex: Int) {
        viewModelScope.launch {
            repository.setProfileCsvRowIndex(profileId, rowIndex)
            val prof = repository.getProfileById(profileId) ?: return@launch
            val effectiveDs = if (prof.selectedCsvDatasetId > 0L) prof.selectedCsvDatasetId else {
                settings.value.activeCsvDatasetId.takeIf { it > 0L }
                    ?: repository.getCsvDatasetsOnce().firstOrNull()?.id ?: 0L
            }
            val rows = if (effectiveDs > 0L) repository.getCsvRowsForDataset(effectiveDs) else emptyList()
            rows.getOrNull(rowIndex)?.let { row ->
                if (prof.hasSapisidAuth()) coordinator.prewarmPhotoForRow(row, prof)
            }
        }
    }

    fun setWaLinkSourceMode(mode: WaLinkSourceMode) {
        viewModelScope.launch {
            settingsStore.setWaLinkSourceMode(mode)
            coordinator.appendLog("INFO", "Sumber tangkap link WA diubah ke: ${mode.label}.")
            if (mode == WaLinkSourceMode.WA_WEB || mode == WaLinkSourceMode.BOTH) {
                coordinator.requestWaWebImmediateScan()
            }
        }
    }

    fun updateWaWebStatus(connected: Boolean, detail: String) {
        coordinator.updateWaWebStatus(connected, detail)
    }

    fun onWaWebLinkCaptured(rawUrl: String, sender: String) {
        val currentSettings = settings.value
        val urls = if (currentSettings.onlyFormsGleLinks) {
            LinkExtractor.extractGoogleFormLinks(rawUrl)
        } else {
            LinkExtractor.extractUrls(rawUrl)
        }
        urls.forEach { cleanUrl ->
            coordinator.onWhatsAppLinkCaptured(
                url = cleanUrl,
                sender = sender.ifBlank { "WA Web" },
                source = "WA_WEB"
            )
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

    fun setApiConfig(
        apiMaxAttempts: Int,
        spamShots: Int,
        spamIntervalMinMs: Int,
        spamIntervalMaxMs: Int
    ) {
        viewModelScope.launch {
            settingsStore.setApiConfig(apiMaxAttempts, spamShots, spamIntervalMinMs, spamIntervalMaxMs)
        }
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

    // Multi-CSV (Appends new CSV without deleting existing CSVs)
    fun importCsvText(fileName: String, text: String, onResult: (Int, Long) -> Unit = { _, _ -> }) {
        viewModelScope.launch {
            val result = runCatching {
                val parsed = CsvParser.parse(text)
                if (parsed.isEmpty()) {
                    coordinator.appendLog("ERR", "CSV '$fileName' kosong atau format kolom tidak valid.")
                    0 to 0L
                } else {
                    val newDatasetId = repository.addCsvDataset(fileName, parsed)
                    val existingDatasets = repository.getCsvDatasetsOnce()
                    if (settings.value.activeCsvDatasetId == 0L || existingDatasets.size == 1) {
                        settingsStore.setActiveCsvDatasetId(newDatasetId)
                        settingsStore.setCurrentCsvIndex(0)
                    }
                    settingsStore.setLastCsvFileName(fileName)
                    coordinator.appendLog(
                        "OK",
                        "CSV ditambahkan ($fileName): ${parsed.size} baris siap (Total CSV tersimpan: ${existingDatasets.size})."
                    )
                    val prof = repository.getEnabledProfiles().firstOrNull { it.hasSapisidAuth() }
                    coordinator.prewarmPhotoForRow(parsed.first(), prof)
                    parsed.size to newDatasetId
                }
            }.getOrElse { err ->
                coordinator.appendLog("ERR", "Gagal impor CSV '$fileName': ${err.message ?: err.javaClass.simpleName}")
                0 to 0L
            }
            onResult(result.first, result.second)
        }
    }

    fun updateCsvRow(row: CsvRowEntity) {
        viewModelScope.launch {
            repository.updateCsvRow(row)
            val prof = repository.getEnabledProfiles().firstOrNull { it.hasSapisidAuth() }
            if (row.fotoKendaraan.isNotBlank()) {
                coordinator.prewarmPhotoForRow(row, prof)
            }
            coordinator.appendLog("OK", "Baris CSV #${row.rowIndex + 1} (${row.nama.ifBlank { row.email }}) diperbarui.")
        }
    }

    fun addCsvRow(
        datasetId: Long,
        email: String,
        nama: String,
        nomor: String,
        fotoKendaraan: String,
        status: String = "PENDING"
    ) {
        viewModelScope.launch {
            repository.addCsvRow(
                datasetId = datasetId,
                email = email,
                nama = nama,
                nomor = nomor,
                fotoKendaraan = fotoKendaraan,
                status = status
            )
            val prof = repository.getEnabledProfiles().firstOrNull { it.hasSapisidAuth() }
            if (fotoKendaraan.isNotBlank()) {
                coordinator.prewarmPhotoForRow(
                    CsvRowEntity(
                        datasetId = datasetId,
                        rowIndex = 0,
                        email = email.trim(),
                        nama = nama.trim(),
                        nomor = nomor.trim(),
                        fotoKendaraan = fotoKendaraan.trim(),
                        status = status
                    ),
                    prof
                )
            }
            coordinator.appendLog("OK", "Baris baru '${nama.ifBlank { email }}' ditambahkan ke CSV.")
        }
    }

    fun deleteCsvRow(row: CsvRowEntity) {
        viewModelScope.launch {
            repository.deleteCsvRow(row)
            val remainingCount = repository.getCsvRowsForDataset(row.datasetId).size
            if (settings.value.activeCsvDatasetId == row.datasetId &&
                settings.value.currentCsvIndex >= remainingCount
            ) {
                settingsStore.setCurrentCsvIndex((remainingCount - 1).coerceAtLeast(0))
            }
            coordinator.appendLog("WARN", "Baris CSV '${row.nama.ifBlank { "#${row.rowIndex + 1}" }}' dihapus.")
        }
    }

    fun updateCsvDatasetFromText(
        dataset: CsvDatasetEntity,
        newName: String,
        rawText: String,
        onResult: (Int) -> Unit = {}
    ) {
        viewModelScope.launch {
            val count = runCatching {
                val parsed = CsvParser.parse(rawText, datasetId = dataset.id)
                if (parsed.isEmpty()) {
                    coordinator.appendLog("ERR", "Edit CSV '${dataset.name}' gagal: format kosong atau tidak valid.")
                    0
                } else {
                    repository.updateCsvDatasetRaw(dataset.id, newName, parsed)
                    if (settings.value.activeCsvDatasetId == dataset.id &&
                        settings.value.currentCsvIndex >= parsed.size
                    ) {
                        settingsStore.setCurrentCsvIndex((parsed.size - 1).coerceAtLeast(0))
                    }
                    val prof = repository.getEnabledProfiles().firstOrNull { it.hasSapisidAuth() }
                    coordinator.prewarmPhotoForRow(parsed.first(), prof)
                    coordinator.appendLog("OK", "CSV '${newName.trim().ifBlank { dataset.name }}' diperbarui (${parsed.size} baris).")
                    parsed.size
                }
            }.getOrElse { err ->
                coordinator.appendLog("ERR", "Gagal edit CSV '${dataset.name}': ${err.message ?: err.javaClass.simpleName}")
                0
            }
            onResult(count)
        }
    }

    fun deleteCsvDataset(dataset: CsvDatasetEntity) {
        viewModelScope.launch {
            repository.deleteCsvDataset(dataset.id)
            val remaining = repository.getCsvDatasetsOnce()
            if (settings.value.activeCsvDatasetId == dataset.id) {
                val nextId = remaining.firstOrNull()?.id ?: 0L
                settingsStore.setActiveCsvDatasetId(nextId)
                settingsStore.setCurrentCsvIndex(0)
            }
            coordinator.appendLog("WARN", "CSV '${dataset.name}' dihapus.")
        }
    }

    fun clearAllCsvDatasets() {
        viewModelScope.launch {
            repository.clearAllCsvDatasets()
            settingsStore.setActiveCsvDatasetId(0L)
            settingsStore.setCurrentCsvIndex(0)
            settingsStore.setLastCsvFileName("")
            coordinator.appendLog("WARN", "Semua daftar CSV dihapus.")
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
