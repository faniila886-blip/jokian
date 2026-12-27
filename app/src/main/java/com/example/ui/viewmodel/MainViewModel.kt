package com.example.ui.viewmodel

import android.app.Activity
import android.app.AppOpsManager
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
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
import com.example.data.repository.WaReportSendFormat
import com.example.engine.AccountBackupHelper
import com.example.engine.AccountImportMode
import com.example.engine.AccountImportParseResult
import com.example.engine.BotMoodState
import com.example.engine.CaughtLinkEvent
import com.example.engine.ConsoleLine
import com.example.engine.CsvLinkAuthMode
import com.example.engine.CsvLinkImporter
import com.example.engine.CsvParser
import com.example.engine.GithubRunnerState
import com.example.engine.LinkExtractor
import com.example.engine.ProfileRunState
import com.example.engine.ProfileWebViewHelper
import com.example.engine.RemoteCsvInspectResult
import com.example.engine.RemoteCsvItem
import com.example.engine.ReportExportMode
import com.example.engine.ReportExportResult
import com.example.engine.ReportExporter
import com.example.service.ImGuiOverlayService
import com.example.service.PermissionHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PermissionStatus(
    val canDrawOverlays: Boolean = false,
    val isWaNotificationAccessEnabled: Boolean = false,
    val isWaAccessibilityEnabled: Boolean = false,
    val hasPostNotifications: Boolean = true
)

data class CsvLinkImportFailure(
    val fileName: String,
    val error: String
)

data class CsvLinkImportSummary(
    val createdCount: Int,
    val updatedCount: Int,
    val firstDatasetId: Long,
    val singleFileName: String? = null,
    val singleRowCount: Int = 0,
    val failed: List<CsvLinkImportFailure> = emptyList()
)

data class CsvLinkImportUiState(
    val isBusy: Boolean = false,
    val statusMessage: String = "",
    val errorMessage: String? = null,
    val inspected: RemoteCsvInspectResult? = null,
    val summary: CsvLinkImportSummary? = null
)

data class AccountLinkImportUiState(
    val isBusy: Boolean = false,
    val statusMessage: String = "",
    val errorMessage: String? = null,
    val inspected: RemoteCsvInspectResult? = null,
    val parsedPreview: AccountImportParseResult? = null,
    val parsedSourceLabel: String = "",
    val failedFiles: List<CsvLinkImportFailure> = emptyList()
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
    val waWebHost = coordinator.waWebHost
    val isBurstRunning: StateFlow<Boolean> = coordinator.isBurstRunning
    val botMoodState: StateFlow<BotMoodState> = coordinator.botMoodState
    val lastMissionSummary: StateFlow<String> = coordinator.lastMissionSummary
    val profileStates: StateFlow<Map<Long, ProfileRunState>> = coordinator.profileStates
    val consoleLines: StateFlow<List<ConsoleLine>> = coordinator.consoleLines
    val lastCaughtLink: StateFlow<CaughtLinkEvent?> = coordinator.lastCaughtLink
    val githubRunnerState: StateFlow<GithubRunnerState> = coordinator.githubRunnerState
    val githubStatusDetail: StateFlow<String> = coordinator.githubStatusDetail

    private val _permissions = MutableStateFlow(PermissionStatus())
    val permissions: StateFlow<PermissionStatus> = _permissions.asStateFlow()

    private val _csvLinkImportState = MutableStateFlow(CsvLinkImportUiState())
    val csvLinkImportState: StateFlow<CsvLinkImportUiState> = _csvLinkImportState.asStateFlow()

    private val _accountLinkImportState = MutableStateFlow(AccountLinkImportUiState())
    val accountLinkImportState: StateFlow<AccountLinkImportUiState> = _accountLinkImportState.asStateFlow()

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
        coordinator.waWebHost.destroy()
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
        coordinator.onWaWebLinkCaptured(rawUrl, sender)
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

    fun resetCsvLinkImportState() {
        if (!_csvLinkImportState.value.isBusy) {
            _csvLinkImportState.value = CsvLinkImportUiState()
        }
    }

    fun clearCsvLinkInspected() {
        if (!_csvLinkImportState.value.isBusy) {
            _csvLinkImportState.value = CsvLinkImportUiState()
        }
    }

    private suspend fun resolveCsvLinkAuth(authOption: String): Pair<String, CsvLinkAuthMode> {
        val raw = authOption.trim()
        if (raw == "public") return "" to CsvLinkAuthMode.PUBLIC
        if (raw.isNotEmpty() && raw != "auto") {
            val id = raw.toLongOrNull()
            val prof = id?.let { repository.getProfileById(it) }
            val ck = prof?.let {
                ProfileWebViewHelper.extractGoogleCookies(it, readLiveCookieStore = false).fullCookieHeader
            }.orEmpty()
            return ck to CsvLinkAuthMode.PROFILE
        }
        val all = repository.getAllProfilesOnce()
        val candidate = all.firstOrNull { it.isEnabledForBurst && it.hasSapisidAuth() }
            ?: all.firstOrNull { it.hasSapisidAuth() }
            ?: all.firstOrNull { it.capturedCookies.isNotBlank() }
        val ck = candidate?.let {
            ProfileWebViewHelper.extractGoogleCookies(it, readLiveCookieStore = false).fullCookieHeader
        }.orEmpty()
        return ck to CsvLinkAuthMode.AUTO
    }

    private fun hasRecognizedCsvValues(rows: List<CsvRowEntity>): Boolean {
        return rows.any {
            it.email.isNotBlank() || it.nama.isNotBlank() || it.nomor.isNotBlank() || it.fotoKendaraan.isNotBlank()
        }
    }

    fun inspectCsvLink(rawUrl: String, authOption: String, overwriteExisting: Boolean) {
        if (_csvLinkImportState.value.isBusy) return
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            _csvLinkImportState.value = CsvLinkImportUiState(
                errorMessage = "Masukkan link folder/file Google Drive atau URL CSV terlebih dahulu."
            )
            return
        }
        viewModelScope.launch {
            _csvLinkImportState.value = CsvLinkImportUiState(
                isBusy = true,
                statusMessage = if (CsvLinkImporter.looksLikeFolderUrl(trimmed)) {
                    "Memindai isi folder Google Drive..."
                } else {
                    "Memeriksa link & mengunduh CSV..."
                }
            )
            coordinator.appendLog("INFO", "Memeriksa link CSV / Google Drive: $trimmed")
            val (cookieHeader, authMode) = resolveCsvLinkAuth(authOption)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    CsvLinkImporter.inspectSource(trimmed, cookieHeader, authMode)
                }
            }
            result.onFailure { err ->
                val msg = err.message ?: "Gagal memeriksa link CSV."
                coordinator.appendLog("ERR", "Impor CSV via link gagal: $msg")
                _csvLinkImportState.value = CsvLinkImportUiState(errorMessage = msg)
            }.onSuccess { inspected ->
                if (inspected.normalizedUrl.isNotBlank()) {
                    settingsStore.setLastCsvImportUrl(inspected.normalizedUrl)
                }
                if (inspected.isFolder) {
                    val skippedNote = if (inspected.skippedCount > 0) {
                        " (${inspected.skippedCount} file non-CSV dilewati)"
                    } else ""
                    coordinator.appendLog(
                        "OK",
                        "Folder '${inspected.folderName}': ditemukan ${inspected.files.size} file CSV/Sheet$skippedNote."
                    )
                    _csvLinkImportState.value = CsvLinkImportUiState(
                        isBusy = false,
                        inspected = inspected
                    )
                } else {
                    performImportRemoteCsvItems(
                        items = inspected.files,
                        sourceUrl = inspected.normalizedUrl.ifBlank { trimmed },
                        cookieHeader = cookieHeader,
                        authMode = authMode,
                        overwriteExisting = overwriteExisting,
                        keepInspected = null
                    )
                }
            }
        }
    }

    fun importRemoteCsvItems(
        items: List<RemoteCsvItem>,
        sourceUrl: String,
        authOption: String,
        overwriteExisting: Boolean
    ) {
        if (_csvLinkImportState.value.isBusy) return
        if (items.isEmpty()) {
            _csvLinkImportState.value = _csvLinkImportState.value.copy(
                errorMessage = "Pilih minimal 1 file CSV terlebih dahulu."
            )
            return
        }
        val currentInspected = _csvLinkImportState.value.inspected
        viewModelScope.launch {
            val (cookieHeader, authMode) = resolveCsvLinkAuth(authOption)
            performImportRemoteCsvItems(
                items = items,
                sourceUrl = sourceUrl.trim(),
                cookieHeader = cookieHeader,
                authMode = authMode,
                overwriteExisting = overwriteExisting,
                keepInspected = currentInspected
            )
        }
    }

    private suspend fun performImportRemoteCsvItems(
        items: List<RemoteCsvItem>,
        sourceUrl: String,
        cookieHeader: String,
        authMode: CsvLinkAuthMode,
        overwriteExisting: Boolean,
        keepInspected: RemoteCsvInspectResult?
    ) {
        if (sourceUrl.isNotBlank()) {
            settingsStore.setLastCsvImportUrl(sourceUrl)
        }
        var createdCount = 0
        var updatedCount = 0
        var firstDatasetId = 0L
        var singleFileName: String? = null
        var singleRowCount = 0
        val failed = mutableListOf<CsvLinkImportFailure>()
        val authProfile = repository.getEnabledProfiles().firstOrNull { it.hasSapisidAuth() }

        for ((idx, item) in items.withIndex()) {
            val label = item.displayName.ifBlank { item.name }.ifBlank { "File #${idx + 1}" }
            _csvLinkImportState.value = CsvLinkImportUiState(
                isBusy = true,
                statusMessage = if (items.size == 1) {
                    "Mengunduh $label..."
                } else {
                    "Mengunduh (${idx + 1}/${items.size}): $label..."
                },
                inspected = keepInspected
            )
            val downloadRes = runCatching {
                withContext(Dispatchers.IO) {
                    CsvLinkImporter.downloadCsvItem(item, cookieHeader, authMode)
                }
            }
            val downloaded = downloadRes.getOrNull()
            if (downloaded == null) {
                val msg = downloadRes.exceptionOrNull()?.message ?: "Gagal mengunduh file."
                coordinator.appendLog("ERR", "Gagal impor '$label': $msg")
                failed.add(CsvLinkImportFailure(label, msg))
                continue
            }

            val parsed = CsvParser.parse(downloaded.text)
            if (parsed.isEmpty()) {
                val msg = "CSV kosong atau kurang dari 2 baris (butuh header + minimal 1 baris data)."
                coordinator.appendLog("ERR", "CSV '${downloaded.fileName}': $msg")
                failed.add(CsvLinkImportFailure(downloaded.fileName, msg))
                continue
            }
            if (!hasRecognizedCsvValues(parsed)) {
                val msg = "Header kolom tidak dikenali (butuh minimal salah satu: EMAIL, NAMA, NOMOR / PLAT, FOTO KENDARAAN)."
                coordinator.appendLog("ERR", "CSV '${downloaded.fileName}' ditolak: $msg")
                failed.add(CsvLinkImportFailure(downloaded.fileName, msg))
                continue
            }

            val (datasetId, wasUpdated) = repository.upsertCsvDataset(
                name = downloaded.fileName,
                parsedRows = parsed,
                overwriteExisting = overwriteExisting
            )
            if (wasUpdated) {
                updatedCount++
                coordinator.appendLog("OK", "CSV diperbarui (${downloaded.fileName}): ${parsed.size} baris (assignment profile tetap aman).")
                if (settings.value.activeCsvDatasetId == datasetId &&
                    settings.value.currentCsvIndex >= parsed.size
                ) {
                    settingsStore.setCurrentCsvIndex((parsed.size - 1).coerceAtLeast(0))
                }
            } else {
                createdCount++
                val totalDs = repository.getCsvDatasetsOnce().size
                coordinator.appendLog("OK", "CSV ditambahkan (${downloaded.fileName}): ${parsed.size} baris siap (Total CSV: $totalDs).")
                if (settings.value.activeCsvDatasetId == 0L || totalDs == 1) {
                    settingsStore.setActiveCsvDatasetId(datasetId)
                    settingsStore.setCurrentCsvIndex(0)
                }
            }
            settingsStore.setLastCsvFileName(downloaded.fileName)
            if (firstDatasetId == 0L) firstDatasetId = datasetId
            if (items.size == 1) {
                singleFileName = downloaded.fileName
                singleRowCount = parsed.size
            }
            if (items.size <= 3) {
                coordinator.prewarmPhotoForRow(parsed.first(), authProfile)
            }
        }

        val totalOk = createdCount + updatedCount
        if (items.size > 3 && totalOk > 0) {
            val activeDsId = settings.value.activeCsvDatasetId.takeIf { it > 0L } ?: firstDatasetId
            val rows = repository.getCsvRowsForDataset(activeDsId)
            rows.getOrNull(settings.value.currentCsvIndex)?.let { coordinator.prewarmPhotoForRow(it, authProfile) }
        }
        if (totalOk > 0) {
            val failNote = if (failed.isNotEmpty()) ", ${failed.size} gagal" else ""
            coordinator.appendLog(
                "OK",
                "Selesai impor via link: $totalOk berhasil ($createdCount baru, $updatedCount diperbarui)$failNote."
            )
        }

        val errorText = when {
            totalOk == 0 && failed.size == 1 -> failed.first().error
            totalOk == 0 && failed.isNotEmpty() -> failed.joinToString("\n") { "• ${it.fileName}: ${it.error}" }
            totalOk > 0 && failed.isNotEmpty() -> buildString {
                append("$totalOk berhasil ($createdCount baru, $updatedCount diperbarui), ${failed.size} gagal:\n")
                append(failed.joinToString("\n") { "• ${it.fileName}: ${it.error}" })
            }
            else -> null
        }

        _csvLinkImportState.value = CsvLinkImportUiState(
            isBusy = false,
            errorMessage = errorText,
            inspected = keepInspected,
            summary = if (totalOk > 0) {
                CsvLinkImportSummary(
                    createdCount = createdCount,
                    updatedCount = updatedCount,
                    firstDatasetId = firstDatasetId,
                    singleFileName = singleFileName,
                    singleRowCount = singleRowCount,
                    failed = failed
                )
            } else null
        )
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

    fun copyProfileCookies(profile: BrowserProfile, context: Context) {
        val appContext = context.applicationContext
        viewModelScope.launch {
            var cookies = profile.capturedCookies.trim()
            var hasAuth = profile.hasSapisidAuth()
            var count = ProfileWebViewHelper.parseCookieInput(cookies).cookieMap.size

            if (cookies.isBlank()) {
                val extracted = withContext(Dispatchers.IO) {
                    ProfileWebViewHelper.extractGoogleCookies(
                        profile = profile,
                        readLiveCookieStore = true
                    )
                }
                if (extracted.fullCookieHeader.isNotBlank()) {
                    cookies = extracted.fullCookieHeader
                    hasAuth = extracted.hasAuthCookies()
                    count = extracted.cookieMap.size
                    repository.updateGoogleSession(
                        id = profile.id,
                        cookies = cookies,
                        email = profile.googleEmail,
                        isLoggedIn = hasAuth || profile.isLoggedIn,
                        sapisid = extracted.sapisid,
                        sapisid1p = extracted.sapisid1p,
                        sapisid3p = extracted.sapisid3p,
                        ouid = profile.ouid,
                        authUser = profile.authUser
                    )
                }
            }

            if (cookies.isBlank()) {
                Toast.makeText(
                    appContext,
                    "Cookies kosong. Login Google atau tempel cookies dulu.",
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }

            val clipboardText = ProfileWebViewHelper.formatCookieWithEmail(profile.googleEmail, cookies)
            val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("Google Cookies", clipboardText))
            val emailPrefix = if (profile.googleEmail.isNotBlank()) "${profile.googleEmail.trim()} • " else ""
            val suffix = if (hasAuth) " • SAPISID OK" else ""
            Toast.makeText(
                appContext,
                "Cookies disalin ($emailPrefix$count item$suffix)",
                Toast.LENGTH_SHORT
            ).show()
            coordinator.appendLog(
                "INFO",
                "Cookies '${profile.name}'${if (profile.googleEmail.isNotBlank()) " (${profile.googleEmail})" else ""} disalin ke clipboard ($count item)."
            )
        }
    }

    fun pasteGoogleCookies(
        profile: BrowserProfile,
        rawCookies: String,
        email: String,
        context: Context
    ): Boolean {
        val appContext = context.applicationContext
        val bundle = ProfileWebViewHelper.parseCookieBundle(rawCookies)
        val extracted = bundle.cookies
        if (extracted.cookieMap.isEmpty()) {
            coordinator.appendLog("WARN", "Tempel cookies '${profile.name}' gagal: format kosong atau tidak valid.")
            Toast.makeText(
                appContext,
                "Format cookies kosong atau tidak valid.",
                Toast.LENGTH_SHORT
            ).show()
            return false
        }

        val cleanEmail = email.trim()
            .ifBlank { bundle.email }
            .ifBlank { profile.googleEmail }
        val accountChanged = (profile.sapisid.isNotBlank() && extracted.sapisid.isNotBlank() && profile.sapisid != extracted.sapisid) ||
            (profile.googleEmail.isNotBlank() && cleanEmail.isNotBlank() && !profile.googleEmail.equals(cleanEmail, ignoreCase = true))
        val hasAuth = extracted.hasAuthCookies()
        val count = extracted.cookieMap.size
        val emailNote = if (cleanEmail.isNotBlank()) " • $cleanEmail" else ""

        viewModelScope.launch {
            repository.updateGoogleSession(
                id = profile.id,
                cookies = extracted.fullCookieHeader,
                email = cleanEmail,
                isLoggedIn = hasAuth || cleanEmail.isNotBlank(),
                sapisid = extracted.sapisid,
                sapisid1p = extracted.sapisid1p,
                sapisid3p = extracted.sapisid3p,
                ouid = if (accountChanged) "" else profile.ouid,
                authUser = profile.authUser
            )
            withContext(Dispatchers.IO) {
                ProfileWebViewHelper.replaceProfileCookies(profile, extracted.cookieMap)
            }
            coordinator.appendLog(
                if (hasAuth) "OK" else "WARN",
                if (hasAuth) {
                    "Cookies manual tersimpan untuk '${profile.name}'$emailNote ($count item • SAPISID=${extracted.sapisid.isNotBlank()}, 1P=${extracted.sapisid1p.isNotBlank()}, 3P=${extracted.sapisid3p.isNotBlank()})."
                } else {
                    "Cookies manual disimpan untuk '${profile.name}'$emailNote ($count item), tetapi SAPISID belum terdeteksi."
                }
            )
            Toast.makeText(
                appContext,
                if (hasAuth) {
                    "Cookies tersimpan ($count item • SAPISID OK$emailNote)"
                } else {
                    "Cookies disimpan ($count item$emailNote), SAPISID belum terdeteksi."
                },
                Toast.LENGTH_LONG
            ).show()
        }
        return true
    }

    fun exportAccountsToUri(uri: Uri, context: Context) {
        val appContext = context.applicationContext
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val profiles = repository.getAllProfilesOnce()
                    if (profiles.isEmpty()) {
                        return@runCatching 0
                    }
                    // Backfill blank capturedCookies from live WebView cookie store before writing
                    val enriched = profiles.map { p ->
                        if (p.capturedCookies.isNotBlank()) {
                            p
                        } else {
                            val live = ProfileWebViewHelper.extractGoogleCookies(
                                profile = p,
                                readLiveCookieStore = true
                            )
                            if (live.fullCookieHeader.isNotBlank()) {
                                repository.updateGoogleSession(
                                    id = p.id,
                                    cookies = live.fullCookieHeader,
                                    email = p.googleEmail,
                                    isLoggedIn = live.hasAuthCookies() || p.isLoggedIn,
                                    sapisid = live.sapisid,
                                    sapisid1p = live.sapisid1p,
                                    sapisid3p = live.sapisid3p,
                                    ouid = p.ouid,
                                    authUser = p.authUser
                                )
                                p.copy(
                                    capturedCookies = live.fullCookieHeader,
                                    sapisid = live.sapisid,
                                    sapisid1p = live.sapisid1p,
                                    sapisid3p = live.sapisid3p,
                                    isLoggedIn = live.hasAuthCookies() || p.isLoggedIn
                                )
                            } else {
                                p
                            }
                        }
                    }
                    val jsonText = AccountBackupHelper.buildExportJson(enriched)
                    appContext.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(jsonText.toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: error("Tidak dapat membuka file tujuan.")
                    enriched.size
                }
            }

            result.fold(
                onSuccess = { count ->
                    if (count == 0) {
                        Toast.makeText(appContext, "Belum ada akun untuk di-export.", Toast.LENGTH_SHORT).show()
                    } else {
                        coordinator.appendLog("OK", "Export $count akun ke file JSON berhasil.")
                        Toast.makeText(appContext, "Berhasil export $count akun!", Toast.LENGTH_LONG).show()
                    }
                },
                onFailure = { err ->
                    coordinator.appendLog("ERR", "Gagal export akun: ${err.message}")
                    Toast.makeText(appContext, "Gagal export akun: ${err.message}", Toast.LENGTH_LONG).show()
                }
            )
        }
    }

    fun inspectAccountsImportUri(
        uri: Uri,
        context: Context,
        onResult: (AccountImportParseResult) -> Unit
    ) {
        val appContext = context.applicationContext
        viewModelScope.launch {
            val parsed = withContext(Dispatchers.IO) {
                runCatching {
                    val raw = appContext.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                        it.readText()
                    } ?: error("Tidak dapat membaca file yang dipilih.")
                    AccountBackupHelper.parseImportJson(raw)
                }.getOrElse { err ->
                    AccountImportParseResult(ok = false, error = "Gagal membaca file: ${err.message}")
                }
            }
            if (!parsed.ok) {
                Toast.makeText(appContext, parsed.error ?: "File export akun tidak valid.", Toast.LENGTH_LONG).show()
            }
            onResult(parsed)
        }
    }

    fun resetAccountLinkImportState() {
        if (!_accountLinkImportState.value.isBusy) {
            _accountLinkImportState.value = AccountLinkImportUiState()
        }
    }

    fun clearAccountLinkInspected() {
        if (!_accountLinkImportState.value.isBusy) {
            _accountLinkImportState.value = AccountLinkImportUiState()
        }
    }

    fun consumeAccountLinkPreview() {
        _accountLinkImportState.value = _accountLinkImportState.value.copy(
            parsedPreview = null,
            parsedSourceLabel = "",
            failedFiles = emptyList()
        )
    }

    fun inspectAccountLink(rawUrl: String, authOption: String) {
        if (_accountLinkImportState.value.isBusy) return
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            _accountLinkImportState.value = AccountLinkImportUiState(
                errorMessage = "Masukkan link folder/file Google Drive atau URL JSON backup akun terlebih dahulu."
            )
            return
        }
        viewModelScope.launch {
            _accountLinkImportState.value = AccountLinkImportUiState(
                isBusy = true,
                statusMessage = if (CsvLinkImporter.looksLikeFolderUrl(trimmed)) {
                    "Memindai isi folder Google Drive..."
                } else {
                    "Memeriksa link & mengunduh backup akun..."
                }
            )
            coordinator.appendLog("INFO", "Memeriksa link backup akun / Google Drive.")
            val (cookieHeader, authMode) = resolveCsvLinkAuth(authOption)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    CsvLinkImporter.inspectAccountSource(trimmed, cookieHeader, authMode)
                }
            }
            result.onFailure { err ->
                val msg = err.message ?: "Gagal memeriksa link backup akun."
                coordinator.appendLog("ERR", "Impor akun via link gagal: $msg")
                _accountLinkImportState.value = AccountLinkImportUiState(errorMessage = msg)
            }.onSuccess { inspected ->
                if (inspected.normalizedUrl.isNotBlank()) {
                    settingsStore.setLastAccountImportUrl(inspected.normalizedUrl)
                }
                if (inspected.isFolder) {
                    val skippedNote = if (inspected.skippedCount > 0) {
                        " (${inspected.skippedCount} file non-JSON dilewati)"
                    } else ""
                    coordinator.appendLog(
                        "OK",
                        "Folder '${inspected.folderName}': ditemukan ${inspected.files.size} file backup akun$skippedNote."
                    )
                    _accountLinkImportState.value = AccountLinkImportUiState(
                        isBusy = false,
                        inspected = inspected
                    )
                } else {
                    performDownloadAccountLinkItems(
                        items = inspected.files,
                        sourceUrl = inspected.normalizedUrl.ifBlank { trimmed },
                        cookieHeader = cookieHeader,
                        authMode = authMode,
                        keepInspected = null
                    )
                }
            }
        }
    }

    fun downloadAccountLinkItems(
        items: List<RemoteCsvItem>,
        sourceUrl: String,
        authOption: String
    ) {
        if (_accountLinkImportState.value.isBusy) return
        if (items.isEmpty()) {
            _accountLinkImportState.value = _accountLinkImportState.value.copy(
                errorMessage = "Pilih minimal 1 file backup akun terlebih dahulu."
            )
            return
        }
        val currentInspected = _accountLinkImportState.value.inspected
        viewModelScope.launch {
            val (cookieHeader, authMode) = resolveCsvLinkAuth(authOption)
            performDownloadAccountLinkItems(
                items = items,
                sourceUrl = sourceUrl.trim(),
                cookieHeader = cookieHeader,
                authMode = authMode,
                keepInspected = currentInspected
            )
        }
    }

    private suspend fun performDownloadAccountLinkItems(
        items: List<RemoteCsvItem>,
        sourceUrl: String,
        cookieHeader: String,
        authMode: CsvLinkAuthMode,
        keepInspected: RemoteCsvInspectResult?
    ) {
        if (sourceUrl.isNotBlank()) {
            settingsStore.setLastAccountImportUrl(sourceUrl)
        }
        val combinedAccounts = mutableListOf<com.example.engine.ImportedAccountRecord>()
        val platforms = linkedSetOf<String>()
        val loadedFileNames = mutableListOf<String>()
        val failed = mutableListOf<CsvLinkImportFailure>()

        for ((idx, item) in items.withIndex()) {
            val label = item.displayName.ifBlank { item.name }.ifBlank { "File #${idx + 1}" }
            _accountLinkImportState.value = AccountLinkImportUiState(
                isBusy = true,
                statusMessage = if (items.size == 1) {
                    "Mengunduh $label..."
                } else {
                    "Mengunduh (${idx + 1}/${items.size}): $label..."
                },
                inspected = keepInspected
            )
            val downloadRes = runCatching {
                withContext(Dispatchers.IO) {
                    CsvLinkImporter.downloadAccountItem(item, cookieHeader, authMode)
                }
            }
            val downloaded = downloadRes.getOrNull()
            if (downloaded == null) {
                val msg = downloadRes.exceptionOrNull()?.message ?: "Gagal mengunduh file."
                coordinator.appendLog("ERR", "Gagal mengunduh backup akun '$label': $msg")
                failed.add(CsvLinkImportFailure(label, msg))
                continue
            }

            val parsed = withContext(Dispatchers.Default) {
                AccountBackupHelper.parseImportJson(downloaded.text)
            }
            if (!parsed.ok) {
                val msg = parsed.error ?: "Format backup akun tidak valid."
                coordinator.appendLog("ERR", "File akun '${downloaded.fileName}' ditolak: $msg")
                failed.add(CsvLinkImportFailure(downloaded.fileName, msg))
                continue
            }
            if (parsed.platform.isNotBlank()) {
                platforms.add(parsed.platform)
            }
            combinedAccounts.addAll(parsed.accounts)
            loadedFileNames.add(downloaded.fileName)
            coordinator.appendLog(
                "OK",
                "Backup akun '${downloaded.fileName}' dimuat (${parsed.accounts.size} akun siap dipilih Gabung/Ganti)."
            )
        }

        if (combinedAccounts.isEmpty()) {
            val errorText = when {
                failed.size == 1 -> failed.first().error
                failed.isNotEmpty() -> failed.joinToString("\n") { "• ${it.fileName}: ${it.error}" }
                else -> "Tidak ada data akun valid yang ditemukan."
            }
            _accountLinkImportState.value = AccountLinkImportUiState(
                isBusy = false,
                errorMessage = errorText,
                inspected = keepInspected,
                failedFiles = failed
            )
            return
        }

        val platformLabel = when {
            platforms.size == 1 -> platforms.first()
            platforms.size > 1 -> platforms.joinToString(", ")
            else -> ""
        }
        val sourceLabel = if (loadedFileNames.size == 1) {
            loadedFileNames.first()
        } else {
            "${loadedFileNames.size} file backup"
        }
        _accountLinkImportState.value = AccountLinkImportUiState(
            isBusy = false,
            inspected = keepInspected,
            parsedPreview = AccountImportParseResult(
                ok = true,
                platform = platformLabel,
                accounts = combinedAccounts
            ),
            parsedSourceLabel = sourceLabel,
            failedFiles = failed
        )
    }

    fun applyAccountsImport(
        parsed: AccountImportParseResult,
        mode: AccountImportMode,
        context: Context
    ) {
        val appContext = context.applicationContext
        if (!parsed.ok || parsed.accounts.isEmpty()) return

        viewModelScope.launch {
            var createdCount = 0
            var updatedCount = 0

            withContext(Dispatchers.IO) {
                if (mode == AccountImportMode.REPLACE) {
                    val existingAll = repository.getAllProfilesOnce()
                    existingAll.forEach { old ->
                        ProfileWebViewHelper.clearProfileData(old)
                        repository.deleteProfile(old)
                    }
                }

                val currentProfiles = repository.getAllProfilesOnce().toMutableList()
                for (acc in parsed.accounts) {
                    val existing = if (mode == AccountImportMode.MERGE) {
                        currentProfiles.firstOrNull { p ->
                            if (acc.googleEmail.isNotBlank() && p.googleEmail.isNotBlank()) {
                                p.googleEmail.trim().equals(acc.googleEmail, ignoreCase = true)
                            } else if (acc.googleEmail.isBlank() && p.googleEmail.isBlank()) {
                                p.name.trim().equals(acc.name, ignoreCase = true)
                            } else {
                                false
                            }
                        }
                    } else {
                        null
                    }

                    if (existing != null) {
                        val updated = existing.copy(
                            name = acc.name.ifBlank { existing.name },
                            googleEmail = acc.googleEmail.ifBlank { existing.googleEmail },
                            isEnabledForBurst = acc.isEnabledForBurst,
                            userAgentMode = acc.userAgentMode,
                            customUserAgent = acc.customUserAgent,
                            capturedCookies = acc.capturedCookies.ifBlank { existing.capturedCookies },
                            sapisid = if (acc.capturedCookies.isNotBlank()) acc.sapisid else existing.sapisid,
                            sapisid1p = if (acc.capturedCookies.isNotBlank()) acc.sapisid1p else existing.sapisid1p,
                            sapisid3p = if (acc.capturedCookies.isNotBlank()) acc.sapisid3p else existing.sapisid3p,
                            ouid = acc.ouid.ifBlank {
                                if (acc.capturedCookies.isNotBlank() && acc.sapisid != existing.sapisid) "" else existing.ouid
                            },
                            authUser = acc.authUser.ifBlank { existing.authUser },
                            colorHex = acc.colorHex,
                            isLoggedIn = acc.isLoggedIn || existing.isLoggedIn,
                            lastLoginAt = acc.lastLoginAt
                        )
                        repository.updateProfile(updated)
                        if (acc.capturedCookies.isNotBlank()) {
                            ProfileWebViewHelper.replaceProfileCookies(
                                updated,
                                ProfileWebViewHelper.parseCookieInput(acc.capturedCookies).cookieMap
                            )
                        }
                        val idx = currentProfiles.indexOfFirst { it.id == existing.id }
                        if (idx >= 0) currentProfiles[idx] = updated
                        updatedCount++
                    } else {
                        val newId = repository.createProfile(
                            name = acc.name,
                            userAgentMode = acc.userAgentMode,
                            customUserAgent = acc.customUserAgent,
                            colorHex = acc.colorHex
                        )
                        val inserted = repository.getProfileById(newId)
                        if (inserted != null) {
                            val filled = inserted.copy(
                                googleEmail = acc.googleEmail,
                                isEnabledForBurst = acc.isEnabledForBurst,
                                capturedCookies = acc.capturedCookies,
                                sapisid = acc.sapisid,
                                sapisid1p = acc.sapisid1p,
                                sapisid3p = acc.sapisid3p,
                                ouid = acc.ouid,
                                authUser = acc.authUser,
                                isLoggedIn = acc.isLoggedIn,
                                lastLoginAt = acc.lastLoginAt
                            )
                            repository.updateProfile(filled)
                            if (acc.capturedCookies.isNotBlank()) {
                                ProfileWebViewHelper.replaceProfileCookies(
                                    filled,
                                    ProfileWebViewHelper.parseCookieInput(acc.capturedCookies).cookieMap
                                )
                            }
                            currentProfiles.add(filled)
                        }
                        createdCount++
                    }
                }
            }

            val msg = if (mode == AccountImportMode.REPLACE) {
                "Import selesai (ganti semua): $createdCount akun dimuat."
            } else {
                "Import selesai (gabung): $createdCount baru, $updatedCount diperbarui."
            }
            coordinator.appendLog("OK", msg)
            Toast.makeText(appContext, msg, Toast.LENGTH_LONG).show()
        }
    }

    // Reports & Logs
    fun exportTwoReportFiles(
        context: Context,
        mode: ReportExportMode = ReportExportMode.ALL
    ) {
        val appContext = context.applicationContext
        viewModelScope.launch {
            val message = try {
                when (val result = ReportExporter.exportAndShareReports(context, repository, settings.value, mode)) {
                    ReportExportResult.Busy -> "Sedang menyiapkan file laporan..."
                    ReportExportResult.Empty -> when (mode) {
                        ReportExportMode.STATUS_ONLY ->
                            "Belum ada data berstatus SUKSES atau GAGAL."
                        ReportExportMode.LOGS_AND_REPORTS ->
                            "Belum ada laporan respon server maupun log kegiatan."
                        ReportExportMode.ALL ->
                            "Belum ada laporan status data, respon server, maupun log kegiatan yang tercatat."
                    }
                    is ReportExportResult.Success -> {
                        if (result.savedToDownloadsCount > 0 && result.savedLocation != null) {
                            "${result.savedToDownloadsCount} file disimpan ke ${result.savedLocation}"
                        } else {
                            "Menyiapkan ${result.fileCount} file laporan untuk dibagikan."
                        }
                    }
                    is ReportExportResult.Error -> "Gagal unduh laporan: ${result.message}"
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                "Gagal unduh laporan: ${t.message ?: "terjadi kesalahan"}"
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun clearAllReportsAndLogs(context: Context? = null) {
        val appContext = context?.applicationContext
        viewModelScope.launch {
            repository.clearAllReportsAndLogs()
            coordinator.clearConsoleDisplayOnly()
            if (appContext != null) {
                Toast.makeText(
                    appContext,
                    "Status data, respon server & log dibersihkan",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private val _isSendingWaTestReport = MutableStateFlow(false)
    val isSendingWaTestReport: StateFlow<Boolean> = _isSendingWaTestReport.asStateFlow()

    fun setAutoSendWaReport(enabled: Boolean, context: Context? = null) {
        val appContext = context?.applicationContext
        viewModelScope.launch {
            settingsStore.setAutoSendWaReport(enabled)
            if (appContext != null) {
                Toast.makeText(
                    appContext,
                    if (enabled) "Auto-kirim laporan WA Web: AKTIF" else "Auto-kirim laporan WA Web: NONAKTIF",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun setAutoSendWaFormat(format: WaReportSendFormat) {
        viewModelScope.launch { settingsStore.setAutoSendWaFormat(format) }
    }

    fun saveAutoSendWaConfig(
        groupName: String,
        format: WaReportSendFormat,
        context: Context? = null
    ) {
        val clean = groupName.trim().ifBlank { "simulasi" }
        val appContext = context?.applicationContext
        viewModelScope.launch {
            settingsStore.setAutoSendWaConfig(clean, format)
            if (appContext != null) {
                Toast.makeText(
                    appContext,
                    "Pengaturan WA Web disimpan (grup: \"$clean\")",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun testSendWaStatusReport(
        groupName: String,
        format: WaReportSendFormat,
        context: Context
    ) {
        if (_isSendingWaTestReport.value) return
        val clean = groupName.trim().ifBlank { "simulasi" }
        val appContext = context.applicationContext
        _isSendingWaTestReport.value = true
        viewModelScope.launch {
            try {
                settingsStore.setAutoSendWaConfig(clean, format)
                val result = coordinator.sendStatusReportToWaWeb(isManualTest = true)
                Toast.makeText(appContext, result.message, Toast.LENGTH_LONG).show()
            } finally {
                _isSendingWaTestReport.value = false
            }
        }
    }

    private val _isTestingGithubRunner = MutableStateFlow(false)
    val isTestingGithubRunner: StateFlow<Boolean> = _isTestingGithubRunner.asStateFlow()

    fun setGithubBetaEnabled(
        enabled: Boolean,
        owner: String,
        repo: String,
        branch: String,
        workflowFile: String,
        token: String,
        maxMinutes: Int,
        relayUrl: String = "",
        relaySecret: String = "",
        context: Context? = null
    ) {
        val appContext = context?.applicationContext
        viewModelScope.launch {
            settingsStore.setGithubRunnerConfig(owner, repo, branch, workflowFile, token, maxMinutes, relayUrl, relaySecret)
            settingsStore.setGithubBetaEnabled(enabled)
            if (appContext != null) {
                Toast.makeText(
                    appContext,
                    if (enabled) "Mode BETA GitHub Runner: AKTIF" else "Kembali ke Mode Stabil (Lokal)",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun saveGithubRunnerConfig(
        owner: String,
        repo: String,
        branch: String,
        workflowFile: String,
        token: String,
        maxMinutes: Int,
        relayUrl: String = "",
        relaySecret: String = "",
        context: Context? = null
    ) {
        val appContext = context?.applicationContext
        viewModelScope.launch {
            settingsStore.setGithubRunnerConfig(owner, repo, branch, workflowFile, token, maxMinutes, relayUrl, relaySecret)
            if (appContext != null) {
                Toast.makeText(appContext, "Pengaturan GitHub Runner disimpan", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun testGithubRunnerConnection(
        owner: String,
        repo: String,
        branch: String,
        workflowFile: String,
        token: String,
        maxMinutes: Int,
        relayUrl: String = "",
        relaySecret: String = "",
        context: Context
    ) {
        if (_isTestingGithubRunner.value) return
        val appContext = context.applicationContext
        _isTestingGithubRunner.value = true
        viewModelScope.launch {
            try {
                settingsStore.setGithubRunnerConfig(owner, repo, branch, workflowFile, token, maxMinutes, relayUrl, relaySecret)
                val res = coordinator.testGithubConnection()
                Toast.makeText(appContext, res.message, Toast.LENGTH_LONG).show()
            } finally {
                _isTestingGithubRunner.value = false
            }
        }
    }
}
