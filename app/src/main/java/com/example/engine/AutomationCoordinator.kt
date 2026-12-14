package com.example.engine

import android.content.Context
import com.example.data.model.BrowserProfile
import com.example.data.model.CsvDatasetEntity
import com.example.data.model.CsvRowEntity
import com.example.data.repository.MultiProfileRowMode
import com.example.data.repository.SettingsStore
import com.example.data.repository.VeloRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class RunPhase { IDLE, RUNNING, SUCCESS, ERROR }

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
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val photoCompressor by lazy {
        PhotoCompressor(
            okhttp3.OkHttpClient.Builder()
                .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .build()
        )
    }
    val formEngine by lazy { GoogleFormApiEngine(repository, photoCompressor) }

    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val _isOverlayRunning = MutableStateFlow(false)
    val isOverlayRunning: StateFlow<Boolean> = _isOverlayRunning.asStateFlow()

    private val _isWaListenerConnected = MutableStateFlow(false)
    val isWaListenerConnected: StateFlow<Boolean> = _isWaListenerConnected.asStateFlow()

    private val _isWaAccessibilityConnected = MutableStateFlow(false)
    val isWaAccessibilityConnected: StateFlow<Boolean> = _isWaAccessibilityConnected.asStateFlow()

    private val _isBurstRunning = MutableStateFlow(false)
    val isBurstRunning: StateFlow<Boolean> = _isBurstRunning.asStateFlow()

    private val _profileStates = MutableStateFlow<Map<Long, ProfileRunState>>(emptyMap())
    val profileStates: StateFlow<Map<Long, ProfileRunState>> = _profileStates.asStateFlow()

    private val _consoleLines = MutableStateFlow<List<ConsoleLine>>(emptyList())
    val consoleLines: StateFlow<List<ConsoleLine>> = _consoleLines.asStateFlow()

    private val _lastCaughtLink = MutableStateFlow<CaughtLinkEvent?>(null)
    val lastCaughtLink: StateFlow<CaughtLinkEvent?> = _lastCaughtLink.asStateFlow()

    private val recentLinkTimestamps = ConcurrentHashMap<String, Long>()
    private var activeBurstJob: Job? = null
    private var logSequence = 0L

    init {
        appendLog(
            "INFO",
            "GForm Bot v2.2.0 siap. Multi-profile WebKit: ${ProfileWebViewHelper.isMultiProfileSupported()}"
        )
    }

    fun setOverlayRunning(running: Boolean) {
        _isOverlayRunning.value = running
    }

    fun setWaListenerConnected(connected: Boolean) {
        _isWaListenerConnected.value = connected
        appendLog(
            if (connected) "OK" else "WARN",
            if (connected) "WhatsApp Notification Listener aktif." else "WhatsApp Notification Listener terputus."
        )
    }

    fun setWaAccessibilityConnected(connected: Boolean) {
        _isWaAccessibilityConnected.value = connected
        appendLog(
            if (connected) "OK" else "WARN",
            if (connected) "Deteksi Layar Chat WA (Aksesibilitas) aktif." else "Deteksi Layar Chat WA terputus."
        )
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
            settingsStore.setWatcherArmed(true)

            val summary = assignments.joinToString(", ") {
                "${it.profile.name}→${it.dataset.name}#${it.row.rowIndex + 1}"
            }
            appendLog(
                "OK",
                "Watcher AKTIF (${assignments.size} profile serentak | ${if (settings.spamMode) "MODE NGENGKEL" else "NORMAL 20x"}): $summary. Menunggu link forms.gle/ dari WA..."
            )
            // Prewarm photos for all assigned profile rows concurrently
            assignments.forEach { item ->
                if (item.profile.hasSapisidAuth()) {
                    prewarmPhotoForRow(item.row, item.profile)
                }
            }
        }
    }

    fun stopWatcher() {
        activeBurstJob?.cancel()
        activeBurstJob = null
        _isBurstRunning.value = false
        scope.launch(Dispatchers.IO) {
            settingsStore.setWatcherArmed(false)
            appendLog("WARN", "Watcher & tembakan dihentikan oleh user.")
        }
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
            val now = System.currentTimeMillis()
            val cooldownMs = settings.linkCooldownSeconds * 1000L
            val lastSeen = recentLinkTimestamps[url]
            if (lastSeen != null && now - lastSeen < cooldownMs) {
                return@launch
            }
            recentLinkTimestamps[url] = now

            _lastCaughtLink.value = CaughtLinkEvent(url, sender, source, now)
            appendLog("WA", "[$source${if (sender.isNotBlank()) " • $sender" else ""}] Link terdeteksi: $url")

            if (!settings.isWatcherArmed) {
                appendLog("WARN", "Watcher masih STANDBY. Link dicatat tanpa menembak.")
                return@launch
            }

            if (url == settings.lastHrefMatched && _isBurstRunning.value) {
                return@launch
            }

            settingsStore.updateLastMatchedLink(url)
            launchParallelFormBurst(url)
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
            launchParallelFormBurst(cleanUrl)
        }
    }

    private fun launchParallelFormBurst(formUrl: String) {
        if (_isBurstRunning.value) {
            appendLog("WARN", "Tembakan sedang berjalan, tunggu selesai atau tekan Stop.")
            return
        }

        activeBurstJob = scope.launch(Dispatchers.IO) {
            val assignments = resolveAssignments()
            if (assignments.isEmpty()) {
                appendLog("ERR", "Data CSV atau profile Google aktif kosong! Periksa tab Akun & CSV.")
                return@launch
            }
            val settings = settingsStore.settingsFlow.first()

            _isBurstRunning.value = true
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

            try {
                val results = coroutineScope {
                    assignments.map { a ->
                        async(Dispatchers.IO) {
                            val outcome = formEngine.executeForProfile(
                                formUrl = formUrl,
                                profile = a.profile,
                                row = a.row,
                                totalRows = a.totalRowsInDataset,
                                settings = settings,
                                shouldContinue = { _isBurstRunning.value },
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

                var anySuccess = false
                var globalMaxCompleted = -1
                var globalTotalRows = 0

                results.forEach { (assignment, res) ->
                    val ok = res.outcome == "success"
                    if (ok) {
                        anySuccess = true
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
                    } else if (res.outcome == "failed" || res.outcome == "closed") {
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

                if (anySuccess) {
                    if (globalMaxCompleted >= 0 && globalTotalRows > 0) {
                        val nextGlobal = if (globalMaxCompleted + 1 < globalTotalRows) globalMaxCompleted + 1 else 0
                        settingsStore.setCurrentCsvIndex(nextGlobal)
                    }
                    appendLog("OK", "✅ Multi-API burst selesai! Siap lanjut untuk link forms.gle/ berikutnya.")
                    // Prewarm next rows for all enabled profiles
                    resolveAssignments().forEach { nextA ->
                        if (nextA.profile.hasSapisidAuth()) {
                            prewarmPhotoForRow(nextA.row, nextA.profile)
                        }
                    }
                } else {
                    appendLog("ERR", "❌ Semua profile gagal pada link ini.")
                }
            } finally {
                _isBurstRunning.value = false
            }
        }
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
