package com.example.engine

import android.content.Context
import com.example.data.model.BrowserProfile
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

    fun startWatcher() {
        scope.launch(Dispatchers.IO) {
            val rows = repository.getCsvRowsOnce()
            if (rows.isEmpty()) {
                appendLog("ERR", "Upload file CSV (EMAIL, NAMA, NOMOR, FOTO KENDARAAN) dulu!")
                return@launch
            }
            val profiles = repository.getEnabledProfiles()
            if (profiles.isEmpty()) {
                appendLog("ERR", "Belum ada profile Google aktif! Buat & login minimal 1 profile.")
                return@launch
            }
            val missingAuth = profiles.filter { !it.hasSapisidAuth() }
            if (missingAuth.size == profiles.size) {
                appendLog("ERR", "Semua profile aktif belum punya cookies Google (SAPISID). Login Google dulu di tab Profiles!")
                return@launch
            }

            val settings = settingsStore.settingsFlow.first()
            val idx = if (settings.currentCsvIndex >= rows.size) 0 else settings.currentCsvIndex
            settingsStore.setCurrentCsvIndex(idx)
            settingsStore.setWatcherArmed(true)
            appendLog(
                "OK",
                "Watcher AKTIF (${profiles.size} profile siap, baris ${idx + 1}/${rows.size}, ${if (settings.spamMode) "MODE NGENGKEL" else "NORMAL 20x"}). Menunggu link forms.gle/ dari WA..."
            )
            prewarmPhotoForRow(rows[idx], profiles.firstOrNull { it.hasSapisidAuth() })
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
                ProfileWebViewHelper.extractGoogleCookies(it).fullCookieHeader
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
            val rows = repository.getCsvRowsOnce()
            if (rows.isEmpty()) {
                appendLog("ERR", "Data CSV kosong! Upload file CSV terlebih dahulu.")
                return@launch
            }
            val enabledProfiles = repository.getEnabledProfiles()
            if (enabledProfiles.isEmpty()) {
                appendLog("ERR", "Tidak ada profile Google aktif!")
                return@launch
            }
            val settings = settingsStore.settingsFlow.first()
            val startIndex = settings.currentCsvIndex.coerceIn(0, rows.lastIndex)

            _isBurstRunning.value = true
            appendLog(
                "INFO",
                "🚀 Memulai Multi-Profile Burst (${enabledProfiles.size} akun Google) untuk $formUrl | ${if (settings.spamMode) "SPAM NGENGKEL" else "NORMAL 20x"}"
            )

            // Assign rows to profiles based on MultiProfileRowMode
            val assignments = enabledProfiles.mapIndexedNotNull { pIdx, profile ->
                val targetRowIdx = if (settings.multiProfileRowMode == MultiProfileRowMode.ROUND_ROBIN_PER_PROFILE.name) {
                    startIndex + pIdx
                } else {
                    startIndex
                }
                if (targetRowIdx < rows.size) profile to rows[targetRowIdx] else null
            }

            if (assignments.isEmpty()) {
                appendLog("WARN", "Semua baris CSV sudah selesai diproses.")
                settingsStore.setWatcherArmed(false)
                _isBurstRunning.value = false
                return@launch
            }

            _profileStates.value = assignments.associate { (p, r) ->
                p.id to ProfileRunState(
                    profileId = p.id,
                    profileName = p.name,
                    profileEmail = p.googleEmail,
                    phase = RunPhase.RUNNING,
                    stepLabel = "BARIS #${r.rowIndex + 1}",
                    lastMessage = "${r.nama} (${r.nomor})"
                )
            }

            try {
                val outcomes = coroutineScope {
                    assignments.map { (profile, row) ->
                        async(Dispatchers.IO) {
                            formEngine.executeForProfile(
                                formUrl = formUrl,
                                profile = profile,
                                row = row,
                                totalRows = rows.size,
                                settings = settings,
                                shouldContinue = { _isBurstRunning.value },
                                onStatusUpdate = { step, detail ->
                                    updateProfileState(profile) {
                                        it.copy(phase = RunPhase.RUNNING, stepLabel = step, lastMessage = detail)
                                    }
                                },
                                onLog = { lvl, msg -> appendLog(lvl, msg) }
                            )
                        }
                    }.awaitAll()
                }

                var anySuccess = false
                var maxRowCompleted = startIndex - 1

                outcomes.forEach { res ->
                    val ok = res.outcome == "success"
                    if (ok) {
                        anySuccess = true
                        repository.updateCsvRowStatus(res.row.id, "SUCCESS")
                        if (res.row.rowIndex > maxRowCompleted) maxRowCompleted = res.row.rowIndex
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
                    val nextIndex = (maxRowCompleted + 1).coerceAtLeast(startIndex + 1)
                    settingsStore.setCurrentCsvIndex(nextIndex)
                    if (nextIndex >= rows.size) {
                        settingsStore.setWatcherArmed(false)
                        appendLog("OK", "🎉 MISI SUKSES! Semua ${rows.size} baris CSV selesai terkirim!")
                    } else {
                        appendLog("OK", "✅ Baris berhasil! Lanjut menunggu link forms.gle/ untuk baris ${nextIndex + 1}/${rows.size}...")
                        prewarmPhotoForRow(rows[nextIndex], enabledProfiles.firstOrNull { it.hasSapisidAuth() })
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
