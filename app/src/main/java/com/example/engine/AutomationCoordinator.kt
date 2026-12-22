package com.example.engine

import android.content.Context
import com.example.data.model.ApiReportEntity
import com.example.data.model.BrowserProfile
import com.example.data.model.CsvDatasetEntity
import com.example.data.model.CsvRowEntity
import com.example.data.repository.AppSettings
import com.example.data.repository.MultiProfileRowMode
import com.example.data.repository.SettingsStore
import com.example.data.repository.VeloRepository
import com.example.data.repository.WaLinkSourceMode
import com.example.data.repository.WaReportSendFormat
import com.example.service.PermissionHelper
import com.example.service.WhatsAppScreenWatcherService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

enum class RunPhase { IDLE, RUNNING, SUCCESS, ERROR }

enum class BotMoodState { IDLE, WATCHING, RUNNING, HAPPY, SAD }

data class ProfileRunState(
    val profileId: Long,
    val profileName: String,
    val profileEmail: String,
    val phase: RunPhase = RunPhase.IDLE,
    val stepLabel: String = "READY",
    val lastDurationMs: Long? = null,
    val lastMessage: String = ""
)

data class ConsoleLine(
    val id: Long,
    val timeLabel: String,
    val level: String,
    val message: String
)

data class CaughtLinkEvent(
    val url: String,
    val sender: String,
    val source: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class ProfileRowAssignment(
    val profile: BrowserProfile,
    val dataset: CsvDatasetEntity,
    val row: CsvRowEntity,
    val totalRowsInDataset: Int,
    val usesGlobalDefault: Boolean
)

class AutomationCoordinator(
    private val context: Context,
    val repository: VeloRepository,
    val settingsStore: SettingsStore
) {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable !is CancellationException) {
            appendLog("ERR", "Coordinator error: ${throwable.message ?: throwable.javaClass.simpleName}")
        }
    }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + exceptionHandler)

    private val photoCompressor by lazy {
        PhotoCompressor(
            okhttp3.OkHttpClient.Builder()
                .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .build()
        )
    }
    val formEngine by lazy { GoogleFormApiEngine(repository, photoCompressor) }
    val githubRunnerClient by lazy { GithubRunnerClient() }

    private val _githubRunnerState = MutableStateFlow(GithubRunnerState.IDLE)
    val githubRunnerState: StateFlow<GithubRunnerState> = _githubRunnerState.asStateFlow()

    private val _githubStatusDetail = MutableStateFlow("Mode Stabil (Lokal)")
    val githubStatusDetail: StateFlow<String> = _githubStatusDetail.asStateFlow()

    @Volatile private var githubSessionId: String = ""
    @Volatile private var githubRunId: String = ""
    @Volatile private var githubStatusEtag: String = ""
    private var githubStatusJob: Job? = null
    private var githubArmJob: Job? = null

    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val _isOverlayRunning = MutableStateFlow(false)
    val isOverlayRunning: StateFlow<Boolean> = _isOverlayRunning.asStateFlow()

    private val _isWaListenerConnected = MutableStateFlow(false)
    val isWaListenerConnected: StateFlow<Boolean> = _isWaListenerConnected.asStateFlow()

    private val _isWaAccessibilityConnected = MutableStateFlow(false)
    val isWaAccessibilityConnected: StateFlow<Boolean> = _isWaAccessibilityConnected.asStateFlow()

    private val _isWaWebConnected = MutableStateFlow(false)
    val isWaWebConnected: StateFlow<Boolean> = _isWaWebConnected.asStateFlow()

    private val _waWebStatusDetail = MutableStateFlow("Belum dibuka")
    val waWebStatusDetail: StateFlow<String> = _waWebStatusDetail.asStateFlow()

    private val _waWebScanResetSignal = MutableStateFlow(0L)
    val waWebScanResetSignal: StateFlow<Long> = _waWebScanResetSignal.asStateFlow()

    val waWebHost: WaWebHostManager by lazy {
        WaWebHostManager(
            appContext = context.applicationContext,
            onStatusChanged = { connected, detail ->
                updateWaWebStatus(connected, detail)
            },
            onRawLinkCaptured = { rawUrl, sender ->
                onWaWebLinkCaptured(rawUrl, sender)
            }
        )
    }

    private val _isBurstRunning = MutableStateFlow(false)
    val isBurstRunning: StateFlow<Boolean> = _isBurstRunning.asStateFlow()

    private val _botMoodState = MutableStateFlow(BotMoodState.IDLE)
    val botMoodState: StateFlow<BotMoodState> = _botMoodState.asStateFlow()

    private val _lastMissionSummary = MutableStateFlow("")
    val lastMissionSummary: StateFlow<String> = _lastMissionSummary.asStateFlow()

    private val _profileStates = MutableStateFlow<Map<Long, ProfileRunState>>(emptyMap())
    val profileStates: StateFlow<Map<Long, ProfileRunState>> = _profileStates.asStateFlow()

    private val _consoleLines = MutableStateFlow<List<ConsoleLine>>(emptyList())
    val consoleLines: StateFlow<List<ConsoleLine>> = _consoleLines.asStateFlow()

    private val _lastCaughtLink = MutableStateFlow<CaughtLinkEvent?>(null)
    val lastCaughtLink: StateFlow<CaughtLinkEvent?> = _lastCaughtLink.asStateFlow()

    @Volatile
    var isWatcherArmedFast: Boolean = false
        private set

    private val stoppedByUser = AtomicBoolean(false)
    private val armTriggerLock = Any()
    private val recentLinkTimestamps = ConcurrentHashMap<String, Long>()
    private var activeBurstJob: Job? = null
    private var logSequence = 0L

    init {
        val ver = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        }.getOrDefault("")
        val verTag = if (ver.isNotBlank()) " v$ver" else ""
        appendLog(
            "INFO",
            "GForm Joki by Rich (WA: 085155369470) Android$verTag siap (Single-Run • Multi-Profile API)."
        )
    }

    fun resetArmedOnColdStart() {
        isWatcherArmedFast = false
        stoppedByUser.set(false)
        _isBurstRunning.value = false
        _botMoodState.value = BotMoodState.IDLE
        _lastMissionSummary.value = ""
        scope.launch(Dispatchers.IO) {
            settingsStore.setWatcherArmed(false)
            settingsStore.clearLastHrefMatched()
        }
    }

    fun setOverlayRunning(running: Boolean) {
        _isOverlayRunning.value = running
    }

    fun setWaListenerConnected(connected: Boolean) {
        val changed = _isWaListenerConnected.value != connected
        _isWaListenerConnected.value = connected
        if (changed) {
            appendLog(
                if (connected) "OK" else "WARN",
                if (connected) "WhatsApp Notification Listener aktif." else "WhatsApp Notification Listener terputus."
            )
        }
    }

    fun setWaAccessibilityConnected(connected: Boolean) {
        val changed = _isWaAccessibilityConnected.value != connected
        _isWaAccessibilityConnected.value = connected
        if (changed) {
            appendLog(
                if (connected) "OK" else "WARN",
                if (connected) "Deteksi Layar Chat WA (Aksesibilitas) aktif." else "Deteksi Layar Chat WA terputus."
            )
        }
    }

    fun updateWaWebStatus(connected: Boolean, detail: String) {
        val changed = _isWaWebConnected.value != connected
        _isWaWebConnected.value = connected
        _waWebStatusDetail.value = detail
        if (changed) {
            appendLog(
                if (connected) "OK" else "INFO",
                if (connected) "WA Web terhubung & memantau link chat." else "WA Web menunggu login ($detail)."
            )
        }
        if (connected) {
            scope.launch(Dispatchers.IO) {
                settingsStore.setWaWebWasLoggedIn(true)
            }
        }
    }

    fun requestWaWebImmediateScan() {
        _waWebScanResetSignal.value = System.currentTimeMillis()
        waWebHost.triggerImmediateScan()
    }

    fun onWaWebLinkCaptured(rawUrl: String, sender: String) {
        scope.launch(Dispatchers.IO) {
            val currentSettings = settingsStore.settingsFlow.first()
            val urls = if (currentSettings.onlyFormsGleLinks) {
                LinkExtractor.extractGoogleFormLinks(rawUrl)
            } else {
                LinkExtractor.extractUrls(rawUrl)
            }
            urls.forEach { cleanUrl ->
                onWhatsAppLinkCaptured(
                    url = cleanUrl,
                    sender = sender.ifBlank { "WA Web" },
                    source = "WA_WEB"
                )
            }
        }
    }

    fun appendLog(level: String, message: String) {
        val line = ConsoleLine(
            id = ++logSequence,
            timeLabel = timeFormat.format(Date()),
            level = level,
            message = message
        )
        _consoleLines.update { existing -> (existing + line).takeLast(250) }
        scope.launch(Dispatchers.IO) {
            repository.insertActivityLog(level, message)
        }
    }

    fun clearConsoleDisplayOnly() {
        _consoleLines.value = emptyList()
    }

    private suspend fun resolveAssignments(): List<ProfileRowAssignment> {
        val datasets = repository.getCsvDatasetsOnce()
        if (datasets.isEmpty()) return emptyList()

        val allRows = repository.getCsvRowsOnce()
        val enabledProfiles = repository.getEnabledProfiles()
        if (enabledProfiles.isEmpty()) return emptyList()

        val settings = settingsStore.settingsFlow.first()
        val globalDataset = datasets.firstOrNull { it.id == settings.activeCsvDatasetId }
            ?: datasets.first()

        // Group profiles by target dataset so round-robin offsets cleanly per shared dataset
        val datasetGroupIndexMap = mutableMapOf<Long, Int>()
        val result = mutableListOf<ProfileRowAssignment>()

        for (profile in enabledProfiles) {
            val usesGlobal = profile.selectedCsvDatasetId <= 0L ||
                datasets.none { it.id == profile.selectedCsvDatasetId }
            val targetDataset = if (usesGlobal) {
                globalDataset
            } else {
                datasets.first { it.id == profile.selectedCsvDatasetId }
            }
            val dsRows = allRows.filter { it.datasetId == targetDataset.id }.sortedBy { it.rowIndex }
            if (dsRows.isEmpty()) continue

            val groupIdx = datasetGroupIndexMap.getOrPut(targetDataset.id) { 0 }
            datasetGroupIndexMap[targetDataset.id] = groupIdx + 1

            val baseRowIdx = if (usesGlobal) {
                settings.currentCsvIndex.coerceIn(0, dsRows.lastIndex)
            } else {
                profile.selectedCsvRowIndex.coerceIn(0, dsRows.lastIndex)
            }

            val finalRowIdx = if (
                settings.multiProfileRowMode == MultiProfileRowMode.ROUND_ROBIN_PER_PROFILE.name &&
                groupIdx > 0
            ) {
                (baseRowIdx + groupIdx) % dsRows.size
            } else {
                baseRowIdx
            }

            result.add(
                ProfileRowAssignment(
                    profile = profile,
                    dataset = targetDataset,
                    row = dsRows[finalRowIdx],
                    totalRowsInDataset = dsRows.size,
                    usesGlobalDefault = usesGlobal
                )
            )
        }
        return result
    }

    fun startWatcher() {
        if (_isBurstRunning.value) {
            appendLog("WARN", "Tembakan sedang berjalan. Tunggu selesai atau tekan STOP.")
            return
        }
        PermissionHelper.requestNotificationListenerRebind(context)
        scope.launch(Dispatchers.IO) {
            val datasets = repository.getCsvDatasetsOnce()
            val allRows = repository.getCsvRowsOnce()
            if (datasets.isEmpty() || allRows.isEmpty()) {
                appendLog("ERR", "Upload minimal 1 file CSV (EMAIL, NAMA, NOMOR, FOTO KENDARAAN) dulu!")
                return@launch
            }
            val profiles = repository.getEnabledProfiles()
            if (profiles.isEmpty()) {
                appendLog("ERR", "Belum ada profile Google aktif! Buat & centang minimal 1 profile.")
                return@launch
            }
            val missingAuth = profiles.filter { !it.hasSapisidAuth() }
            if (missingAuth.size == profiles.size) {
                appendLog("ERR", "Semua profile aktif belum punya cookies Google (SAPISID). Login Google dulu di tab Akun!")
                return@launch
            }

            val assignments = resolveAssignments()
            if (assignments.isEmpty()) {
                appendLog("ERR", "Tidak ada baris CSV yang valid untuk profile aktif.")
                return@launch
            }

            val settings = settingsStore.settingsFlow.first()
            val useCloudBeta = settings.githubBetaEnabled
            if (useCloudBeta) {
                val cfg = githubRunnerClient.normalizeConfig(settings)
                if (!cfg.ok) {
                    _githubRunnerState.value = GithubRunnerState.ERROR
                    _githubStatusDetail.value = cfg.error
                    appendLog("ERR", "[BETA GitHub] ${cfg.error}")
                    return@launch
                }
            }

            // Clear dedup caches on every fresh Single-Run start so even an already-open link works cleanly
            recentLinkTimestamps.clear()
            WhatsAppScreenWatcherService.clearArmedCache()
            requestWaWebImmediateScan()
            settingsStore.clearLastHrefMatched()

            stoppedByUser.set(false)
            isWatcherArmedFast = true
            _botMoodState.value = BotMoodState.WATCHING
            _lastMissionSummary.value = ""
            settingsStore.setWatcherArmed(true)

            val notifReady = _isWaListenerConnected.value || PermissionHelper.isNotificationListenerEnabled(context)
            val screenReady = _isWaAccessibilityConnected.value || PermissionHelper.isAccessibilityServiceEnabled(context)
            val webReady = _isWaWebConnected.value
            val sourceMode = settings.resolvedLinkSource
            val sourceDesc = when (sourceMode) {
                WaLinkSourceMode.WA_WEB -> "Sumber=WA Web (${if (webReady) "ONLINE" else "BELUM LOGIN"})"
                WaLinkSourceMode.WA_ANDROID -> "Sumber=WA HP (Notif=${if (notifReady) "ON" else "OFF"}, Layar=${if (screenReady) "ON" else "OFF"})"
                WaLinkSourceMode.BOTH -> "Sumber=Keduanya (Web=${if (webReady) "ON" else "OFF"}, HP=${if (notifReady || screenReady) "ON" else "OFF"})"
            }
            val engineLabel = if (useCloudBeta) "BETA GITHUB" else "STABIL LOKAL"
            val summary = assignments.joinToString(", ") {
                "${it.profile.name}→${it.dataset.name}#${it.row.rowIndex + 1}"
            }
            appendLog(
                "OK",
                "Watcher AKTIF [$engineLabel] (${assignments.size} profile serentak | ${if (settings.spamMode) "MODE NGENGKEL" else "NORMAL ${settings.apiMaxAttempts}x"} | $sourceDesc): $summary. Menunggu link forms.gle/..."
            )
            when (sourceMode) {
                WaLinkSourceMode.WA_WEB -> if (!webReady) {
                    appendLog("WARN", "Mode WA Web dipilih, tetapi WA Web belum login/dibuka. Buka tab WA Web untuk login dulu.")
                }
                WaLinkSourceMode.WA_ANDROID -> if (!notifReady && !screenReady) {
                    appendLog("WARN", "Izin Pantau Notif WA & Layar Chat WA belum aktif! Aktifkan salah satu agar link tertangkap.")
                }
                WaLinkSourceMode.BOTH -> if (!webReady && !notifReady && !screenReady) {
                    appendLog("WARN", "WA Web & izin WA Android belum aktif! Aktifkan minimal salah satunya.")
                }
            }

            if (useCloudBeta) {
                val sessionId = "gf_${System.currentTimeMillis()}_${(1000..9999).random()}"
                githubSessionId = sessionId
                githubRunId = ""
                githubStatusEtag = ""
                _githubRunnerState.value = GithubRunnerState.DISPATCHING
                _githubStatusDetail.value = "Mengirim sesi & menyalakan runner GitHub..."
                githubArmJob = scope.launch(Dispatchers.IO) {
                    armCloudRunner(sessionId, assignments, settings)
                }
            } else {
                _githubRunnerState.value = GithubRunnerState.IDLE
                _githubStatusDetail.value = "Mode Stabil (Lokal)"
                // Prewarm photos for all assigned profile rows concurrently
                assignments.forEach { item ->
                    if (item.profile.hasSapisidAuth()) {
                        prewarmPhotoForRow(item.row, item.profile)
                    }
                }
            }

            // If WA chat screen is already open behind the floating ImGui HUD, catch it immediately
            if (settings.usesWaAndroidSource) {
                WhatsAppScreenWatcherService.triggerImmediateScan()
            }
        }
    }

    fun stopWatcher() {
        stoppedByUser.set(true)
        isWatcherArmedFast = false
        activeBurstJob?.cancel()
        activeBurstJob = null
        _isBurstRunning.value = false
        _botMoodState.value = BotMoodState.IDLE
        _lastMissionSummary.value = "Dihentikan oleh user"
        stopCloudRunnerAsync("stopped_by_user")
        scope.launch(Dispatchers.IO) {
            withContext(NonCancellable) {
                settingsStore.setWatcherArmed(false)
            }
            appendLog("WARN", "Watcher & tembakan dihentikan oleh user.")
        }
    }

    private fun stopCloudStatusPoller() {
        githubStatusJob?.cancel()
        githubStatusJob = null
    }

    private fun startCloudStatusPoller(sessionId: String) {
        stopCloudStatusPoller()
        githubStatusJob = scope.launch(Dispatchers.IO) {
            var tick = 0
            var loggedStandby = false
            while (githubSessionId == sessionId && !_isBurstRunning.value && !stoppedByUser.get()) {
                delay(2500L)
                if (githubSessionId != sessionId || _isBurstRunning.value || stoppedByUser.get()) break
                tick++
                runCatching {
                    val settings = settingsStore.settingsFlow.first()
                    val cfg = githubRunnerClient.normalizeConfig(settings)
                    var statusJson: org.json.JSONObject? = null
                    var viaRelay = false

                    if (cfg.hasRelay) {
                        val rStatus = githubRunnerClient.getRelayStatus(settings, sessionId)
                        if (rStatus != null && rStatus.optString("sessionId", "") == sessionId) {
                            statusJson = rStatus
                            viaRelay = true
                        }
                    }

                    if (statusJson == null && (!cfg.hasRelay || tick % 3 == 0)) {
                        val poll = githubRunnerClient.pollStatus(settings, githubStatusEtag)
                        if (!poll.notModified && poll.data != null && poll.data.optString("sessionId", "") == sessionId) {
                            if (poll.etag.isNotBlank()) githubStatusEtag = poll.etag
                            statusJson = poll.data
                        }
                    }

                    val data = statusJson ?: return@runCatching
                    val rid = data.optString("runId", "")
                    if (rid.isNotBlank()) githubRunId = rid
                    when (data.optString("state", "")) {
                        "STANDBY" -> {
                            _githubRunnerState.value = GithubRunnerState.STANDBY
                            val pCount = data.optInt("profileCount", 0)
                            val wCount = data.optInt("prewarmedPhotos", 0)
                            val modeTag = if (viaRelay) " • REAL-TIME" else ""
                            _githubStatusDetail.value = "Siap di GitHub$modeTag ($pCount profile, $wCount foto pre-warmed)"
                            if (!loggedStandby) {
                                loggedStandby = true
                                appendLog(
                                    "OK",
                                    "[BETA ${if (viaRelay) "Relay" else "GitHub"}] Runner SIAP$modeTag ($pCount profile, $wCount foto pre-warmed). Menunggu link untuk tembak instan!"
                                )
                            }
                        }
                        "ERROR" -> {
                            _githubRunnerState.value = GithubRunnerState.ERROR
                            _githubStatusDetail.value = data.optString("detail", "Runner GitHub error")
                            stopCloudStatusPoller()
                        }
                        "TIMEOUT", "STOPPED" -> {
                            val st = data.optString("state", "")
                            _githubRunnerState.value = GithubRunnerState.IDLE
                            _githubStatusDetail.value = if (st == "TIMEOUT") "Timeout batas menit tercapai" else "Runner dihentikan"
                            githubSessionId = ""
                            githubRunId = ""
                            stopCloudStatusPoller()
                        }
                    }
                }
            }
        }
    }

    private suspend fun armCloudRunner(
        sessionId: String,
        assignments: List<ProfileRowAssignment>,
        settings: AppSettings
    ) {
        try {
            appendLog("INFO", "[BETA GitHub] Menyalakan cloud runner (batas ${settings.githubMaxMinutes} menit)...")
            val dispatched = githubRunnerClient.uploadSessionAndDispatch(settings, sessionId, assignments)
            if (githubSessionId != sessionId || stoppedByUser.get()) {
                githubRunnerClient.cancelRunAndCleanup(settings, sessionId, dispatched.runId, "cancelled_during_arm")
                return
            }
            githubRunId = dispatched.runId
            _githubRunnerState.value = GithubRunnerState.DISPATCHING
            _githubStatusDetail.value = if (dispatched.runId.isNotBlank()) {
                "Runner booting (#${dispatched.runId.takeLast(6)}) • menunggu pre-warm & koneksi (max ${dispatched.maxMinutes}m)"
            } else {
                "Runner booting • menunggu pre-warm & koneksi (max ${dispatched.maxMinutes}m)"
            }
            appendLog(
                "OK",
                "[BETA GitHub] Cloud runner dipicu${if (dispatched.runId.isNotBlank()) " (Run ID: ${dispatched.runId})" else ""}. Menunggu status SIAP dari server..."
            )
            startCloudStatusPoller(sessionId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (githubSessionId != sessionId) return
            val msg = t.message ?: "Gagal menyalakan runner GitHub."
            _githubRunnerState.value = GithubRunnerState.ERROR
            _githubStatusDetail.value = msg
            githubSessionId = ""
            githubRunId = ""
            isWatcherArmedFast = false
            withContext(NonCancellable) { settingsStore.setWatcherArmed(false) }
            _botMoodState.value = BotMoodState.SAD
            _lastMissionSummary.value = "BETA GitHub gagal • ${msg.take(38)}"
            appendLog("ERR", "[BETA GitHub] $msg")
        }
    }

    private fun stopCloudRunnerAsync(reason: String) {
        stopCloudStatusPoller()
        githubArmJob?.cancel()
        githubArmJob = null
        val sid = githubSessionId
        val rid = githubRunId
        val wasActive = sid.isNotBlank() || rid.isNotBlank() ||
            _githubRunnerState.value == GithubRunnerState.DISPATCHING ||
            _githubRunnerState.value == GithubRunnerState.STANDBY ||
            _githubRunnerState.value == GithubRunnerState.FIRING
        githubSessionId = ""
        githubRunId = ""
        if (!wasActive) return

        _githubRunnerState.value = GithubRunnerState.IDLE
        _githubStatusDetail.value = "Membatalkan GitHub Action & menghapus sesi..."
        scope.launch(Dispatchers.IO) {
            withContext(NonCancellable) {
                val settings = settingsStore.settingsFlow.first()
                githubRunnerClient.cancelRunAndCleanup(settings, sid, rid, reason)
                if (_githubRunnerState.value == GithubRunnerState.IDLE) {
                    _githubStatusDetail.value = "Runner dibatalkan & sesi dibersihkan (kuota aman)"
                    appendLog("INFO", "[BETA GitHub] Action dibatalkan & runner/session.json telah dibersihkan.")
                }
            }
        }
    }

    suspend fun testGithubConnection(): GithubTestResult {
        val settings = settingsStore.settingsFlow.first()
        val res = githubRunnerClient.testConnection(settings)
        _githubStatusDetail.value = res.message
        appendLog(if (res.ok) "OK" else "ERR", "[BETA GitHub] ${res.message}")
        return res
    }

    fun prewarmPhotoForRow(row: CsvRowEntity, profile: BrowserProfile?) {
        if (row.fotoKendaraan.isBlank()) return
        scope.launch(Dispatchers.IO) {
            val settings = settingsStore.settingsFlow.first()
            val cookieHeader = profile?.let {
                ProfileWebViewHelper.extractGoogleCookies(it, readLiveCookieStore = false).fullCookieHeader
            }.orEmpty()
            photoCompressor.prewarmForSource(
                rawSource = row.fotoKendaraan,
                cookieHeader = cookieHeader,
                compressEnabled = settings.compressPhotoEnabled,
                onLog = { msg -> appendLog("INFO", msg) }
            )
        }
    }

    fun onWhatsAppLinkCaptured(url: String, sender: String, source: String) {
        scope.launch(Dispatchers.IO) {
            val settings = settingsStore.settingsFlow.first()
            val isWebSource = source == "WA_WEB"
            val isAndroidSource = source == "WHATSAPP" ||
                source == "WA_BIZ" ||
                source == "WA_LAYAR" ||
                source == "WA_LAYAR_BIZ"
            if (isWebSource && !settings.usesWaWebSource) return@launch
            if (isAndroidSource && !settings.usesWaAndroidSource) return@launch

            val now = System.currentTimeMillis()
            val cooldownMs = settings.linkCooldownSeconds * 1000L

            var shouldLogCatch = false
            var shouldFireBurst = false

            synchronized(armTriggerLock) {
                val lastSeen = recentLinkTimestamps[url]
                if (lastSeen != null && now - lastSeen < cooldownMs) {
                    return@launch
                }
                recentLinkTimestamps[url] = now
                shouldLogCatch = true

                val armedNow = isWatcherArmedFast || settings.isWatcherArmed
                if (armedNow && !_isBurstRunning.value) {
                    // Single-Run lock: immediately disarm so parallel WA events can't double-fire
                    isWatcherArmedFast = false
                    shouldFireBurst = true
                }
            }

            if (shouldLogCatch) {
                _lastCaughtLink.value = CaughtLinkEvent(url, sender, source, now)
                appendLog("WA", "[$source${if (sender.isNotBlank()) " • $sender" else ""}] Link terdeteksi: $url")
            }

            if (!shouldFireBurst) {
                if (!_isBurstRunning.value) {
                    appendLog("WARN", "Watcher masih STANDBY. Link dicatat tanpa menembak.")
                }
                return@launch
            }

            settingsStore.setWatcherArmed(false)
            settingsStore.updateLastMatchedLink(url)
            launchParallelFormBurst(url, source)
        }
    }

    fun fireManualLink(url: String, source: String = "MANUAL") {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) {
            appendLog("ERR", "URL form kosong.")
            return
        }
        scope.launch(Dispatchers.IO) {
            _lastCaughtLink.value = CaughtLinkEvent(cleanUrl, source, source)
            settingsStore.updateLastMatchedLink(cleanUrl)
            launchParallelFormBurst(cleanUrl, source)
        }
    }

    private fun launchParallelFormBurst(formUrl: String, source: String = "WA") {
        if (!_isBurstRunning.compareAndSet(false, true)) {
            appendLog("WARN", "Tembakan sedang berjalan, tunggu selesai atau tekan Stop.")
            return
        }

        stoppedByUser.set(false)
        isWatcherArmedFast = false
        _botMoodState.value = BotMoodState.RUNNING
        _lastMissionSummary.value = ""

        activeBurstJob = scope.launch(Dispatchers.IO) {
            try {
                settingsStore.setWatcherArmed(false)

                val assignments = resolveAssignments()
                if (assignments.isEmpty()) {
                    _botMoodState.value = BotMoodState.SAD
                    _lastMissionSummary.value = "GAGAL • CSV / Profile aktif kosong"
                    appendLog("ERR", "Data CSV atau profile Google aktif kosong! Periksa tab Akun & CSV.")
                    return@launch
                }
                val settings = settingsStore.settingsFlow.first()
                if (settings.githubBetaEnabled) {
                    launchCloudFormBurst(formUrl, source, assignments, settings)
                    return@launch
                }

                appendLog(
                    "INFO",
                    "🚀 MULTI-API SERENTAK (${assignments.size} profile) menembak $formUrl | ${if (settings.spamMode) "SPAM NGENGKEL" else "NORMAL ${settings.apiMaxAttempts}x"}"
                )
                assignments.forEach { a ->
                    appendLog(
                        "INFO",
                        "  ↳ [${a.profile.name}] CSV '${a.dataset.name}' #${a.row.rowIndex + 1} (${a.row.nama} | ${a.row.nomor})"
                    )
                }

                _profileStates.value = assignments.associate { a ->
                    a.profile.id to ProfileRunState(
                        profileId = a.profile.id,
                        profileName = a.profile.name,
                        profileEmail = a.profile.googleEmail,
                        phase = RunPhase.RUNNING,
                        stepLabel = "${a.dataset.name.take(8)} #${a.row.rowIndex + 1}",
                        lastMessage = "${a.row.nama} (${a.row.nomor})"
                    )
                }

                val results = coroutineScope {
                    assignments.map { a ->
                        async(Dispatchers.IO) {
                            val outcome = formEngine.executeForProfile(
                                formUrl = formUrl,
                                profile = a.profile,
                                row = a.row,
                                totalRows = a.totalRowsInDataset,
                                settings = settings,
                                shouldContinue = { _isBurstRunning.value && !stoppedByUser.get() },
                                onStatusUpdate = { step, detail ->
                                    updateProfileState(a.profile) {
                                        it.copy(phase = RunPhase.RUNNING, stepLabel = step, lastMessage = detail)
                                    }
                                },
                                onLog = { lvl, msg -> appendLog(lvl, msg) }
                            )
                            a to outcome
                        }
                    }.awaitAll()
                }

                var successCount = 0
                var globalMaxCompleted = -1
                var globalTotalRows = 0
                val succeededRowIds = results
                    .filter { (_, res) -> res.outcome == "success" }
                    .map { (_, res) -> res.row.id }
                    .toSet()

                results.forEach { (assignment, res) ->
                    val ok = res.outcome == "success"
                    if (ok) {
                        successCount++
                        repository.updateCsvRowStatus(res.row.id, "SUCCESS")
                        val nextRow = if (res.row.rowIndex + 1 < assignment.totalRowsInDataset) {
                            res.row.rowIndex + 1
                        } else {
                            0
                        }
                        if (assignment.usesGlobalDefault) {
                            if (res.row.rowIndex > globalMaxCompleted) {
                                globalMaxCompleted = res.row.rowIndex
                                globalTotalRows = assignment.totalRowsInDataset
                            }
                        } else {
                            repository.setProfileCsvRowIndex(assignment.profile.id, nextRow)
                        }
                    } else if ((res.outcome == "failed" || res.outcome == "closed") && res.row.id !in succeededRowIds) {
                        repository.updateCsvRowStatus(res.row.id, "FAILED")
                    }

                    updateProfileState(res.profile) {
                        it.copy(
                            phase = if (ok) RunPhase.SUCCESS else RunPhase.ERROR,
                            stepLabel = when (res.outcome) {
                                "success" -> "SUKSES"
                                "closed" -> "DITUTUP"
                                "stopped" -> "STOPPED"
                                else -> "GAGAL"
                            },
                            lastDurationMs = res.durationMs,
                            lastMessage = res.detail.take(80)
                        )
                    }
                }

                val anySuccess = successCount > 0
                if (stoppedByUser.get() && !anySuccess) {
                    _botMoodState.value = BotMoodState.IDLE
                    _lastMissionSummary.value = "Dihentikan oleh user"
                } else if (anySuccess) {
                    if (globalMaxCompleted >= 0 && globalTotalRows > 0) {
                        val nextGlobal = if (globalMaxCompleted + 1 < globalTotalRows) globalMaxCompleted + 1 else 0
                        settingsStore.setCurrentCsvIndex(nextGlobal)
                    }
                    _botMoodState.value = BotMoodState.HAPPY
                    _lastMissionSummary.value = "SUKSES ($successCount/${results.size} profile) • Bot berhenti"
                    appendLog(
                        "OK",
                        "😄 MISI SUKSES ($successCount/${results.size} profile)! Single-Run selesai, bot berhenti otomatis."
                    )
                    // Prewarm next rows for the user's next Single-Run session
                    resolveAssignments().forEach { nextA ->
                        if (nextA.profile.hasSapisidAuth()) {
                            prewarmPhotoForRow(nextA.row, nextA.profile)
                        }
                    }
                } else {
                    _botMoodState.value = BotMoodState.SAD
                    _lastMissionSummary.value = "GAGAL (0/${results.size} sukses) • Bot berhenti"
                    appendLog(
                        "ERR",
                        "😢 MISI GAGAL (semua profile gagal/form tutup)! Single-Run selesai, bot berhenti otomatis."
                    )
                }

                val currentSettings = settingsStore.settingsFlow.first()
                if (currentSettings.autoSendWaReport && results.isNotEmpty() && !(stoppedByUser.get() && !anySuccess)) {
                    scope.launch {
                        delay(450L)
                        sendStatusReportToWaWeb(isManualTest = false)
                    }
                }
            } catch (ce: CancellationException) {
                _botMoodState.value = BotMoodState.IDLE
                throw ce
            } catch (t: Throwable) {
                _botMoodState.value = BotMoodState.SAD
                _lastMissionSummary.value = "ERROR • ${t.message?.take(40) ?: "Gagal"}"
                appendLog("ERR", "😢 Error eksekusi misi: ${t.message ?: t.javaClass.simpleName}")
            } finally {
                isWatcherArmedFast = false
                _isBurstRunning.value = false
                activeBurstJob = null
                runCatching {
                    withContext(NonCancellable) {
                        settingsStore.setWatcherArmed(false)
                    }
                }
            }
        }
    }

    private suspend fun launchCloudFormBurst(
        formUrl: String,
        source: String,
        assignments: List<ProfileRowAssignment>,
        settings: AppSettings
    ) {
        stopCloudStatusPoller()
        var sessionId = githubSessionId
        var runId = githubRunId

        _profileStates.value = assignments.associate { a ->
            a.profile.id to ProfileRunState(
                profileId = a.profile.id,
                profileName = a.profile.name,
                profileEmail = a.profile.googleEmail,
                phase = RunPhase.RUNNING,
                stepLabel = "CLOUD RUN",
                lastMessage = "Menunggu hasil GitHub Actions..."
            )
        }
        _githubRunnerState.value = GithubRunnerState.FIRING
        _githubStatusDetail.value = "Mengirim sinyal FIRE ke GitHub Actions..."

        try {
            githubArmJob?.join()
            githubArmJob = null
            sessionId = githubSessionId
            runId = githubRunId

            if (sessionId.isBlank()) {
                sessionId = "gf_${System.currentTimeMillis()}_${(1000..9999).random()}"
                githubSessionId = sessionId
                appendLog("INFO", "[BETA GitHub] Menyalakan runner on-demand untuk tembakan ini...")
                val dispatched = githubRunnerClient.uploadSessionAndDispatch(settings, sessionId, assignments)
                runId = dispatched.runId
                githubRunId = runId
            }

            if (stoppedByUser.get()) return

            val cfg = githubRunnerClient.normalizeConfig(settings)
            appendLog("WA", "[BETA GitHub] Mengirim sinyal FIRE ke cloud runner (${assignments.size} profile)...")
            val fireRes = githubRunnerClient.sendFireCommand(settings, sessionId, formUrl, source)
            if (fireRes.via == "RELAY") {
                appendLog("OK", "[BETA Relay] Sinyal FIRE terkirim real-time (runner terhubung: ${fireRes.delivered}).")
                _githubStatusDetail.value = "Menembak real-time via Relay, menunggu hasil..."
            } else {
                _githubStatusDetail.value = "Menembak di server GitHub, menunggu hasil..."
            }

            val deadline = System.currentTimeMillis() + 5L * 60L * 1000L
            var etag = ""
            var statusEtag = ""
            var pollTick = 0
            var cloudResult: org.json.JSONObject? = null
            while (System.currentTimeMillis() < deadline && !stoppedByUser.get()) {
                if (cfg.hasRelay) {
                    val waitRes = githubRunnerClient.waitRelayResult(settings, sessionId, 8000L)
                    if (stoppedByUser.get()) break
                    if (waitRes != null) {
                        cloudResult = waitRes
                        break
                    }
                    pollTick++

                    var failDetail = ""
                    val rSt = githubRunnerClient.getRelayStatus(settings, sessionId)
                    if (rSt != null && rSt.optString("sessionId", "") == sessionId) {
                        val rid = rSt.optString("runId", "")
                        if (rid.isNotBlank() && runId.isBlank()) {
                            runId = rid
                            githubRunId = rid
                        }
                        val stVal = rSt.optString("state", "")
                        if (stVal == "ERROR" || stVal == "TIMEOUT" || stVal == "STOPPED") {
                            failDetail = rSt.optString("detail", stVal).ifBlank { stVal }
                        }
                    }
                    if (failDetail.isNotBlank()) {
                        throw IllegalStateException("Runner GitHub berhenti: $failDetail")
                    }

                    if (pollTick % 2 == 0 || rSt == null) {
                        runCatching {
                            val fallbackPoll = githubRunnerClient.pollResult(settings, sessionId, etag)
                            if (fallbackPoll.etag.isNotBlank()) etag = fallbackPoll.etag
                            if (!fallbackPoll.notModified && !fallbackPoll.notFound && fallbackPoll.data != null) {
                                cloudResult = fallbackPoll.data
                            }
                        }
                        if (cloudResult != null) break
                    }

                    if (runId.isNotBlank()) {
                        val runInfo = githubRunnerClient.getRunStatus(settings, runId)
                        if (runInfo != null && runInfo.first == "completed") {
                            val finalRelay = githubRunnerClient.waitRelayResult(settings, sessionId, 0L)
                            if (finalRelay != null) {
                                cloudResult = finalRelay
                                break
                            }
                            runCatching {
                                val finalPoll = githubRunnerClient.pollResult(settings, sessionId, "")
                                if (!finalPoll.notModified && !finalPoll.notFound && finalPoll.data != null) {
                                    cloudResult = finalPoll.data
                                }
                            }
                            if (cloudResult != null) break
                            val reason = runInfo.second.ifBlank { "completed" }
                            throw IllegalStateException(
                                "GitHub Actions selesai lebih awal ($reason) tanpa hasil. Cek log Actions di GitHub (Run ID: $runId)."
                            )
                        }
                    }
                    continue
                }

                delay(1500L)
                if (stoppedByUser.get()) break
                pollTick++
                runCatching {
                    val poll = githubRunnerClient.pollResult(settings, sessionId, etag)
                    if (poll.etag.isNotBlank()) etag = poll.etag
                    if (!poll.notModified && !poll.notFound && poll.data != null) {
                        cloudResult = poll.data
                    }
                }
                if (cloudResult != null) break

                if (pollTick % 2 == 0 && !stoppedByUser.get()) {
                    var failDetail = ""
                    runCatching {
                        val st = githubRunnerClient.pollStatus(settings, statusEtag)
                        if (!st.notModified && st.data != null) {
                            if (st.etag.isNotBlank()) statusEtag = st.etag
                            if (st.data.optString("sessionId", "") == sessionId) {
                                val rid = st.data.optString("runId", "")
                                if (rid.isNotBlank() && runId.isBlank()) {
                                    runId = rid
                                    githubRunId = rid
                                }
                                val stVal = st.data.optString("state", "")
                                if (stVal == "ERROR" || stVal == "TIMEOUT" || stVal == "STOPPED") {
                                    failDetail = st.data.optString("detail", stVal).ifBlank { stVal }
                                }
                            }
                        }
                    }
                    if (failDetail.isNotBlank()) {
                        throw IllegalStateException("Runner GitHub berhenti: $failDetail")
                    }

                    if (runId.isNotBlank()) {
                        val runInfo = githubRunnerClient.getRunStatus(settings, runId)
                        if (runInfo != null && runInfo.first == "completed") {
                            runCatching {
                                val finalPoll = githubRunnerClient.pollResult(settings, sessionId, "")
                                if (!finalPoll.notModified && !finalPoll.notFound && finalPoll.data != null) {
                                    cloudResult = finalPoll.data
                                }
                            }
                            if (cloudResult != null) break
                            val reason = runInfo.second.ifBlank { "completed" }
                            throw IllegalStateException(
                                "GitHub Actions selesai lebih awal ($reason) tanpa hasil. Cek log Actions di GitHub (Run ID: $runId)."
                            )
                        }
                    }
                }
            }

            if (stoppedByUser.get()) {
                _botMoodState.value = BotMoodState.IDLE
                _lastMissionSummary.value = "Dihentikan oleh user"
                return
            }
            val resultJson = cloudResult ?: throw IllegalStateException("Timeout menunggu hasil dari GitHub Actions (5 menit).")

            val reportsArr = resultJson.optJSONArray("reports") ?: org.json.JSONArray()
            for (i in 0 until reportsArr.length()) {
                val rep = reportsArr.optJSONObject(i) ?: continue
                val pid = rep.optLong("profileId", 0L)
                val matchA = assignments.firstOrNull { it.profile.id == pid }
                repository.insertReport(
                    ApiReportEntity(
                        profileId = pid,
                        profileName = rep.optString("profileName", matchA?.profile?.name ?: "Cloud"),
                        rowNumber = rep.optInt("rowNumber", 1),
                        totalRows = rep.optInt("totalRows", 1),
                        email = matchA?.row?.email.orEmpty(),
                        nama = matchA?.row?.nama.orEmpty(),
                        nomor = matchA?.row?.nomor.orEmpty(),
                        phase = rep.optString("phase", "cloud_api"),
                        attempt = rep.optInt("attempt", 1),
                        maxAttempts = rep.optInt("maxAttempts", 1),
                        durationMs = rep.optLong("durationMs", 0L),
                        requestUrl = formUrl,
                        finalUrl = rep.optString("finalUrl", formUrl),
                        statusCode = rep.optInt("statusCode", 0),
                        statusText = "",
                        outcome = if (rep.optString("outcome") == "SUKSES") "SUKSES" else "GAGAL",
                        kind = rep.optString("kind", "cloud"),
                        detail = rep.optString("detail", ""),
                        hasTok = true,
                        hasTag = false,
                        sentKeys = "",
                        responseHeaders = "",
                        responseBody = ""
                    )
                )
            }

            val logsArr = resultJson.optJSONArray("logs") ?: org.json.JSONArray()
            for (i in 0 until logsArr.length()) {
                val l = logsArr.optJSONObject(i) ?: continue
                appendLog(l.optString("level", "INFO"), l.optString("message", ""))
            }

            val resultsArr = resultJson.optJSONArray("results") ?: org.json.JSONArray()
            val succeededRowIds = mutableSetOf<Long>()
            for (i in 0 until resultsArr.length()) {
                val r = resultsArr.optJSONObject(i) ?: continue
                if (r.optString("outcome") == "success") {
                    val rid = r.optLong("rowId", 0L)
                    if (rid > 0L) succeededRowIds.add(rid)
                }
            }

            var successCount = 0
            var globalMaxCompleted = -1
            var globalTotalRows = 0
            for (i in 0 until resultsArr.length()) {
                val r = resultsArr.optJSONObject(i) ?: continue
                val pid = r.optLong("profileId", 0L)
                val rowId = r.optLong("rowId", 0L)
                val outcome = r.optString("outcome", "failed")
                val ok = outcome == "success"
                val assignment = assignments.firstOrNull { it.profile.id == pid }

                if (ok) {
                    successCount++
                    if (rowId > 0L) repository.updateCsvRowStatus(rowId, "SUCCESS")
                    if (assignment != null) {
                        val nextRow = if (assignment.row.rowIndex + 1 < assignment.totalRowsInDataset) {
                            assignment.row.rowIndex + 1
                        } else {
                            0
                        }
                        if (assignment.usesGlobalDefault) {
                            if (assignment.row.rowIndex > globalMaxCompleted) {
                                globalMaxCompleted = assignment.row.rowIndex
                                globalTotalRows = assignment.totalRowsInDataset
                            }
                        } else {
                            repository.setProfileCsvRowIndex(assignment.profile.id, nextRow)
                        }
                    }
                } else if ((outcome == "failed" || outcome == "closed") && rowId > 0L && rowId !in succeededRowIds) {
                    repository.updateCsvRowStatus(rowId, "FAILED")
                }

                if (assignment != null) {
                    val stepLabel = when (outcome) {
                        "success" -> "CLOUD SUKSES"
                        "closed" -> "CLOUD DITUTUP"
                        else -> "CLOUD GAGAL"
                    }
                    updateProfileState(assignment.profile) {
                        it.copy(
                            phase = if (ok) RunPhase.SUCCESS else RunPhase.ERROR,
                            stepLabel = stepLabel,
                            lastDurationMs = r.optLong("durationMs", 0L),
                            lastMessage = r.optString("detail", "").take(80)
                        )
                    }
                }
            }

            val totalCount = resultsArr.length()
            if (successCount > 0) {
                if (globalMaxCompleted >= 0 && globalTotalRows > 0) {
                    val nextGlobal = if (globalMaxCompleted + 1 < globalTotalRows) globalMaxCompleted + 1 else 0
                    settingsStore.setCurrentCsvIndex(nextGlobal)
                }
                _botMoodState.value = BotMoodState.HAPPY
                _lastMissionSummary.value = "CLOUD SUKSES ($successCount/$totalCount) • Runner dimatikan"
                _githubRunnerState.value = GithubRunnerState.DONE
                _githubStatusDetail.value = "Selesai $successCount/$totalCount sukses • Action dihentikan"
                appendLog(
                    "OK",
                    "[BETA GitHub] 😄 CLOUD SUKSES ($successCount/$totalCount profile, ${resultJson.optLong("durationMs", 0L)}ms)!"
                )
            } else {
                _botMoodState.value = BotMoodState.SAD
                _lastMissionSummary.value = "CLOUD GAGAL (0/$totalCount) • Runner dimatikan"
                _githubRunnerState.value = GithubRunnerState.DONE
                _githubStatusDetail.value = "Selesai 0/$totalCount sukses • Action dihentikan"
                appendLog("ERR", "[BETA GitHub] 😢 Semua profile gagal / form ditutup.")
            }

            if (settings.autoSendWaReport && totalCount > 0) {
                scope.launch {
                    delay(450L)
                    sendStatusReportToWaWeb(isManualTest = false)
                }
            }
        } catch (ce: CancellationException) {
            _botMoodState.value = BotMoodState.IDLE
            throw ce
        } catch (t: Throwable) {
            val msg = t.message ?: "Gagal menjalankan cloud runner."
            _githubRunnerState.value = GithubRunnerState.ERROR
            _githubStatusDetail.value = msg
            _botMoodState.value = BotMoodState.SAD
            _lastMissionSummary.value = "CLOUD ERROR • ${msg.take(36)}"
            assignments.forEach { a ->
                updateProfileState(a.profile) {
                    it.copy(
                        phase = RunPhase.ERROR,
                        stepLabel = "CLOUD GAGAL",
                        lastMessage = msg.take(80)
                    )
                }
            }
            appendLog("ERR", "[BETA GitHub] $msg")
        } finally {
            githubSessionId = ""
            githubRunId = ""
            githubArmJob = null
            withContext(NonCancellable) {
                githubRunnerClient.cancelRunAndCleanup(settings, sessionId, runId, "mission_finished")
            }
        }
    }

    suspend fun sendStatusReportToWaWeb(isManualTest: Boolean = false): WaReportSendResult {
        val currentSettings = settingsStore.settingsFlow.first()
        val groupName = currentSettings.autoSendWaGroupName.trim().ifBlank { "simulasi" }
        val format = currentSettings.resolvedWaReportFormat

        if (!_isWaWebConnected.value) {
            val msg = "WA Web belum login/terhubung. Laporan tidak terkirim ke grup \"$groupName\"."
            appendLog("WARN", "[Auto-WA] $msg")
            return WaReportSendResult(ok = false, message = msg)
        }

        val datasets = repository.getCsvDatasetsOnce()
        val rows = repository.getCsvRowsOnce()
        val entries = ReportExporter.buildStatusEntries(datasets, rows)
        if (entries.isEmpty()) {
            val msg = "Belum ada data berstatus SUKSES/GAGAL untuk dikirim ke WA Web."
            if (isManualTest) appendLog("WARN", "[Auto-WA] $msg")
            return WaReportSendResult(ok = false, message = msg)
        }

        val textContent = ReportExporter.buildStatusDataText(entries)
        val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH-mm-ss", Locale.US).format(Date())
        val fileName = "laporan_status_data_$stamp.txt"

        appendLog(
            "INFO",
            "[Auto-WA] ${if (isManualTest) "Tes kirim" else "Mengirim otomatis"} laporan status (${format.shortLabel}, ${entries.size} data) ke grup \"$groupName\"..."
        )

        val result = waWebHost.sendStatusReportToGroup(
            groupName = groupName,
            format = format.name,
            textContent = textContent,
            fileName = fileName
        )

        appendLog(
            if (result.ok) "OK" else "WARN",
            "[Auto-WA] ${result.message}"
        )
        return result
    }

    private fun updateProfileState(profile: BrowserProfile, transform: (ProfileRunState) -> ProfileRunState) {
        _profileStates.update { map ->
            val current = map[profile.id] ?: ProfileRunState(
                profileId = profile.id,
                profileName = profile.name,
                profileEmail = profile.googleEmail
            )
            map + (profile.id to transform(current))
        }
    }
}
