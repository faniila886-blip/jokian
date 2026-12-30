package com.example.engine

import android.util.Base64
import com.example.data.repository.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

enum class GithubRunnerState(val label: String) {
    IDLE("BETA SIAP"),
    DISPATCHING("MEMICU RUNNER"),
    STANDBY("STANDBY CLOUD"),
    FIRING("MENEMBAK CLOUD"),
    DONE("SELESAI (MATI)"),
    ERROR("ERROR")
}

data class GithubRunnerConfig(
    val ok: Boolean,
    val owner: String,
    val repo: String,
    val branch: String,
    val workflowFile: String,
    val token: String,
    val maxMinutes: Int,
    val relayUrl: String = "",
    val relaySecret: String = "",
    val hasRelay: Boolean = false,
    val error: String = ""
)

data class GithubTestResult(
    val ok: Boolean,
    val isPrivate: Boolean,
    val message: String
)

data class GithubPollResult(
    val notModified: Boolean,
    val notFound: Boolean,
    val etag: String,
    val data: JSONObject?
)

data class GithubDispatchResult(
    val runId: String,
    val maxMinutes: Int
)

data class GithubFireResult(
    val via: String,
    val delivered: Int
)

class GithubRunnerClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()
) {
    private val relayLongPollClient: OkHttpClient by lazy {
        client.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(32, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val emptyJsonBody = "{}".toRequestBody(jsonMediaType)
    private val repoSafeRegex = Regex("^[a-zA-Z0-9._-]+$")

    fun normalizeConfig(settings: AppSettings): GithubRunnerConfig {
        val owner = settings.githubOwner.trim()
        val repo = settings.githubRepo.trim()
        val branch = settings.githubBranch.trim().ifBlank { "main" }
        val workflowFile = settings.githubWorkflowFile.trim().ifBlank { "gform-beta-runner.yml" }
        val token = settings.githubToken.trim()
        val relayUrl = settings.githubRelayUrl.trim().trimEnd('/')
        val relaySecret = settings.githubRelaySecret.trim()
        val hasRelay = relayUrl.isNotBlank() && relaySecret.isNotBlank()
        val maxMinutes = settings.githubMaxMinutes.coerceIn(5, 350)

        if (owner.isBlank() || repo.isBlank() || token.isBlank()) {
            return GithubRunnerConfig(
                ok = false,
                owner = owner,
                repo = repo,
                branch = branch,
                workflowFile = workflowFile,
                token = token,
                maxMinutes = maxMinutes,
                relayUrl = relayUrl,
                relaySecret = relaySecret,
                hasRelay = hasRelay,
                error = "Lengkapi Owner, Nama Repo, dan Token (PAT) GitHub terlebih dahulu."
            )
        }
        if (!repoSafeRegex.matches(owner) || !repoSafeRegex.matches(repo)) {
            return GithubRunnerConfig(
                ok = false,
                owner = owner,
                repo = repo,
                branch = branch,
                workflowFile = workflowFile,
                token = token,
                maxMinutes = maxMinutes,
                relayUrl = relayUrl,
                relaySecret = relaySecret,
                hasRelay = hasRelay,
                error = "Format Owner atau Nama Repo GitHub tidak valid."
            )
        }
        return GithubRunnerConfig(
            ok = true,
            owner = owner,
            repo = repo,
            branch = branch,
            workflowFile = workflowFile,
            token = token,
            maxMinutes = maxMinutes,
            relayUrl = relayUrl,
            relaySecret = relaySecret,
            hasRelay = hasRelay
        )
    }

    private fun Request.Builder.withGithubHeaders(token: String, etag: String = ""): Request.Builder {
        header("Authorization", "Bearer $token")
        header("Accept", "application/vnd.github+json")
        header("X-GitHub-Api-Version", "2022-11-28")
        header("User-Agent", "gform-joki-android")
        if (etag.isNotBlank()) header("If-None-Match", etag)
        return this
    }

    private fun encodePath(filePath: String): String {
        return filePath.split("/").joinToString("/") { seg ->
            URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
        }
    }

    private fun contentUrl(cfg: GithubRunnerConfig, filePath: String): String {
        return "https://api.github.com/repos/${cfg.owner}/${cfg.repo}/contents/${encodePath(filePath)}"
    }

    private fun encodeRef(branch: String): String {
        return URLEncoder.encode(branch, "UTF-8").replace("+", "%20")
    }

    private fun fetchRepoInfo(cfg: GithubRunnerConfig): JSONObject {
        val req = Request.Builder()
            .url("https://api.github.com/repos/${cfg.owner}/${cfg.repo}")
            .withGithubHeaders(cfg.token)
            .get()
            .build()
        client.newCall(req).execute().use { res ->
            return when (res.code) {
                401 -> throw IllegalStateException("Token GitHub (PAT) tidak valid atau kedaluwarsa (HTTP 401).")
                403 -> throw IllegalStateException("Akses ditolak oleh GitHub (HTTP 403). Periksa izin Token PAT.")
                404 -> throw IllegalStateException("Repo ${cfg.owner}/${cfg.repo} tidak ditemukan (HTTP 404).")
                in 200..299 -> JSONObject(res.body?.string().orEmpty().ifBlank { "{}" })
                else -> throw IllegalStateException("Gagal membaca info repo GitHub (HTTP ${res.code}).")
            }
        }
    }

    @Volatile
    private var lastRepoIsPublic: Boolean = false

    private fun ensureRepoAccess(cfg: GithubRunnerConfig): Pair<JSONObject, Boolean> {
        val info = fetchRepoInfo(cfg)
        val isPrivate = info.optBoolean("private", false)
        lastRepoIsPublic = !isPrivate
        if (!isPrivate && !cfg.hasRelay) {
            throw IllegalStateException("DITOLAK: Repo PUBLIC wajib mengaktifkan Real-Time Relay (Relay URL & Relay Secret) agar cookie Google & data CSV tidak pernah masuk ke GitHub.")
        }
        return info to isPrivate
    }

    private fun getJsonFileInternal(cfg: GithubRunnerConfig, filePath: String, etag: String = ""): GithubPollResult {
        val req = Request.Builder()
            .url("${contentUrl(cfg, filePath)}?ref=${encodeRef(cfg.branch)}")
            .withGithubHeaders(cfg.token, etag)
            .get()
            .build()
        client.newCall(req).execute().use { res ->
            if (res.code == 304) {
                return GithubPollResult(notModified = true, notFound = false, etag = etag, data = null)
            }
            if (res.code == 404) {
                return GithubPollResult(notModified = false, notFound = true, etag = "", data = null)
            }
            if (!res.isSuccessful) {
                throw IllegalStateException("GitHub GET $filePath gagal (HTTP ${res.code}).")
            }
            val nextEtag = res.header("ETag").orEmpty()
            val meta = JSONObject(res.body?.string().orEmpty().ifBlank { "{}" })
            val b64 = meta.optString("content", "").replace("\n", "").replace("\r", "")
            val parsed = if (b64.isNotBlank()) {
                runCatching {
                    val decoded = String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
                    JSONObject(decoded)
                }.getOrNull()
            } else {
                null
            }
            return GithubPollResult(notModified = false, notFound = false, etag = nextEtag, data = parsed)
        }
    }

    private suspend fun putJsonFileInternal(
        cfg: GithubRunnerConfig,
        filePath: String,
        payload: JSONObject,
        message: String
    ) {
        val contentB64 = Base64.encodeToString(payload.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val url = contentUrl(cfg, filePath)

        for (attempt in 1..4) {
            var sha = ""
            runCatching {
                val getReq = Request.Builder()
                    .url("$url?ref=${encodeRef(cfg.branch)}")
                    .withGithubHeaders(cfg.token)
                    .get()
                    .build()
                client.newCall(getReq).execute().use { g ->
                    if (g.isSuccessful) {
                        val meta = JSONObject(g.body?.string().orEmpty().ifBlank { "{}" })
                        sha = meta.optString("sha", "")
                    }
                }
            }

            val bodyJson = JSONObject().apply {
                put("message", message)
                put("content", contentB64)
                put("branch", cfg.branch)
                if (sha.isNotBlank()) put("sha", sha)
            }
            val putReq = Request.Builder()
                .url(url)
                .withGithubHeaders(cfg.token)
                .put(bodyJson.toString().toRequestBody(jsonMediaType))
                .build()

            client.newCall(putReq).execute().use { res ->
                if (res.isSuccessful) return
                if ((res.code == 409 || res.code == 422) && attempt < 4) {
                    delay(250L * attempt)
                } else if (res.code == 403 || res.code == 404) {
                    throw IllegalStateException("Gagal menulis $filePath (HTTP ${res.code}). Pastikan PAT punya izin Contents: Read & Write.")
                } else {
                    throw IllegalStateException("GitHub PUT $filePath gagal (HTTP ${res.code}).")
                }
            }
        }
    }

    suspend fun testConnection(settings: AppSettings): GithubTestResult = withContext(Dispatchers.IO) {
        val cfg = normalizeConfig(settings)
        if (!cfg.ok) {
            return@withContext GithubTestResult(ok = false, isPrivate = false, message = cfg.error)
        }
        try {
            val (repoInfo, isPrivate) = ensureRepoAccess(cfg)
            val repoTag = if (isPrivate) "PRIVATE" else "PUBLIC • Relay-Only"
            val wfPath = ".github/workflows/${cfg.workflowFile}"
            val wfReq = Request.Builder()
                .url("${contentUrl(cfg, wfPath)}?ref=${encodeRef(cfg.branch)}")
                .withGithubHeaders(cfg.token)
                .get()
                .build()
            val wfOk = client.newCall(wfReq).execute().use { it.isSuccessful }
            if (!wfOk) {
                return@withContext GithubTestResult(
                    ok = false,
                    isPrivate = isPrivate,
                    message = "Repo $repoTag terhubung, tetapi workflow \"$wfPath\" tidak ditemukan di branch \"${cfg.branch}\"."
                )
            }
            val scriptReq = Request.Builder()
                .url("${contentUrl(cfg, "runner/cloudRunner.js")}?ref=${encodeRef(cfg.branch)}")
                .withGithubHeaders(cfg.token)
                .get()
                .build()
            val scriptOk = client.newCall(scriptReq).execute().use { it.isSuccessful }
            if (!scriptOk) {
                return@withContext GithubTestResult(
                    ok = false,
                    isPrivate = isPrivate,
                    message = "Workflow ditemukan, tetapi file \"runner/cloudRunner.js\" belum diupload ke branch \"${cfg.branch}\"."
                )
            }
            var relayNote = "Mode GitHub polling"
            if (cfg.hasRelay) {
                val health = testRelayHealth(cfg)
                if (!health.first) {
                    return@withContext GithubTestResult(
                        ok = false,
                        isPrivate = isPrivate,
                        message = "Repo $repoTag OK, tetapi Real-Time Relay gagal: ${health.second}"
                    )
                }
                if (!isPrivate && !health.third) {
                    return@withContext GithubTestResult(
                        ok = false,
                        isPrivate = false,
                        message = "Repo PUBLIC butuh Cloudflare Worker terbaru (deploy ulang cloudflare-relay/worker.js agar sesi tidak ditulis ke GitHub)."
                    )
                }
                relayNote = if (health.third) "Real-Time Relay OK (Sesi Aman)" else "Real-Time Relay OK"
            }
            val fullName = repoInfo.optString("full_name", "${cfg.owner}/${cfg.repo}")
            GithubTestResult(
                ok = true,
                isPrivate = isPrivate,
                message = "Terhubung! Repo $fullName ($repoTag) & workflow siap ($relayNote)."
            )
        } catch (t: Throwable) {
            GithubTestResult(
                ok = false,
                isPrivate = false,
                message = t.message ?: "Gagal terhubung ke GitHub."
            )
        }
    }

    private fun Request.Builder.withRelayHeaders(cfg: GithubRunnerConfig): Request.Builder {
        header("Authorization", "Bearer ${cfg.relaySecret}")
        header("User-Agent", "gform-joki-android")
        return this
    }

    private fun encodeQuery(value: String): String {
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }

    private fun testRelayHealth(cfg: GithubRunnerConfig): Triple<Boolean, String, Boolean> {
        return runCatching {
            val req = Request.Builder()
                .url("${cfg.relayUrl}/health")
                .withRelayHeaders(cfg)
                .get()
                .build()
            client.newCall(req).execute().use { res ->
                when (res.code) {
                    401 -> Triple(false, "RELAY_SECRET tidak cocok (HTTP 401).", false)
                    in 200..299 -> {
                        val json = runCatching { JSONObject(res.body?.string().orEmpty().ifBlank { "{}" }) }.getOrNull()
                        val supportsSession = json?.optBoolean("sessionRelay", false) == true
                        Triple(true, "Relay aktif", supportsSession)
                    }
                    else -> Triple(false, "HTTP ${res.code}", false)
                }
            }
        }.getOrElse { err ->
            Triple(false, err.message ?: "Relay tidak terjangkau", false)
        }
    }

    private suspend fun sendRelaySignal(
        settings: AppSettings,
        sessionId: String,
        action: String,
        url: String = "",
        source: String = "WA",
        reason: String = ""
    ): Pair<Boolean, Int> = withContext(Dispatchers.IO) {
        val cfg = normalizeConfig(settings)
        if (!cfg.hasRelay) return@withContext false to 0
        runCatching {
            val payload = JSONObject().apply {
                put("sessionId", sessionId)
                put("action", action)
                put("url", url.trim())
                put("source", source)
                put("reason", reason)
                put("firedAt", System.currentTimeMillis())
            }
            val req = Request.Builder()
                .url("${cfg.relayUrl}/signal?sessionId=${encodeQuery(sessionId)}")
                .withRelayHeaders(cfg)
                .post(payload.toString().toRequestBody(jsonMediaType))
                .build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@use false to 0
                val json = JSONObject(res.body?.string().orEmpty().ifBlank { "{}" })
                true to json.optInt("delivered", 0)
            }
        }.getOrDefault(false to 0)
    }

    suspend fun getRelayStatus(settings: AppSettings, sessionId: String): JSONObject? = withContext(Dispatchers.IO) {
        val cfg = normalizeConfig(settings)
        if (!cfg.hasRelay || sessionId.isBlank()) return@withContext null
        runCatching {
            val req = Request.Builder()
                .url("${cfg.relayUrl}/status?sessionId=${encodeQuery(sessionId)}")
                .withRelayHeaders(cfg)
                .get()
                .build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@use null
                val json = JSONObject(res.body?.string().orEmpty().ifBlank { "{}" })
                json.optJSONObject("status")
            }
        }.getOrNull()
    }

    suspend fun waitRelayResult(
        settings: AppSettings,
        sessionId: String,
        waitMs: Long = 8000L
    ): JSONObject? = withContext(Dispatchers.IO) {
        val cfg = normalizeConfig(settings)
        if (!cfg.hasRelay || sessionId.isBlank()) return@withContext null
        val safeWait = waitMs.coerceIn(0L, 25000L)
        runCatching {
            val req = Request.Builder()
                .url("${cfg.relayUrl}/result?sessionId=${encodeQuery(sessionId)}&waitMs=$safeWait")
                .withRelayHeaders(cfg)
                .get()
                .build()
            relayLongPollClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@use null
                val json = JSONObject(res.body?.string().orEmpty().ifBlank { "{}" })
                if (!json.optBoolean("ready", false)) return@use null
                val data = json.optJSONObject("data") ?: return@use null
                if (data.optString("sessionId", "") == sessionId) data else null
            }
        }.getOrNull()
    }

    private fun uploadRelaySession(cfg: GithubRunnerConfig, sessionId: String, sessionObj: JSONObject) {
        val req = Request.Builder()
            .url("${cfg.relayUrl}/session?sessionId=${encodeQuery(sessionId)}")
            .withRelayHeaders(cfg)
            .post(sessionObj.toString().toRequestBody(jsonMediaType))
            .build()
        client.newCall(req).execute().use { res ->
            if (res.isSuccessful) return
            when (res.code) {
                401 -> throw IllegalStateException("RELAY_SECRET tidak cocok dengan Cloudflare Worker (HTTP 401).")
                404 -> throw IllegalStateException("Endpoint /session belum ada di Cloudflare Worker. Deploy ulang cloudflare-relay/worker.js terbaru.")
                413 -> throw IllegalStateException("Ukuran data sesi melebihi batas 2 MB di Relay.")
                else -> throw IllegalStateException("Gagal mengirim data sesi ke Relay (HTTP ${res.code}).")
            }
        }
    }

    private fun clearRelaySession(cfg: GithubRunnerConfig, sessionId: String) {
        if (!cfg.hasRelay || sessionId.isBlank()) return
        runCatching {
            val req = Request.Builder()
                .url("${cfg.relayUrl}/session?sessionId=${encodeQuery(sessionId)}")
                .withRelayHeaders(cfg)
                .delete()
                .build()
            client.newCall(req).execute().use { /* ignore */ }
        }
    }

    private fun parseIsoTimeMs(raw: String): Long {
        if (raw.isBlank()) return 0L
        return runCatching {
            val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            fmt.timeZone = TimeZone.getTimeZone("UTC")
            fmt.parse(raw)?.time ?: 0L
        }.getOrDefault(0L)
    }

    private suspend fun findLatestDispatchRunId(cfg: GithubRunnerConfig, sinceMs: Long): String {
        val url = "https://api.github.com/repos/${cfg.owner}/${cfg.repo}/actions/workflows/${encodeRef(cfg.workflowFile)}/runs?event=workflow_dispatch&per_page=10"
        repeat(6) {
            runCatching {
                val req = Request.Builder().url(url).withGithubHeaders(cfg.token).get().build()
                client.newCall(req).execute().use { res ->
                    if (res.isSuccessful) {
                        val json = JSONObject(res.body?.string().orEmpty().ifBlank { "{}" })
                        val runs = json.optJSONArray("workflow_runs") ?: JSONArray()
                        for (i in 0 until runs.length()) {
                            val r = runs.optJSONObject(i) ?: continue
                            val created = parseIsoTimeMs(r.optString("created_at", ""))
                            if (created >= sinceMs - 10_000L) {
                                val id = r.optLong("id", 0L)
                                if (id > 0L) return id.toString()
                            }
                        }
                    }
                }
            }
            delay(900L)
        }
        return ""
    }

    suspend fun uploadSessionAndDispatch(
        settings: AppSettings,
        sessionId: String,
        assignments: List<ProfileRowAssignment>
    ): GithubDispatchResult = withContext(Dispatchers.IO) {
        val cfg = normalizeConfig(settings)
        if (!cfg.ok) throw IllegalStateException(cfg.error)
        val (_, isPrivate) = ensureRepoAccess(cfg)

        val assignmentsArr = JSONArray()
        for (a in assignments) {
            val profObj = JSONObject().apply {
                put("id", a.profile.id)
                put("name", a.profile.name)
                put("googleEmail", a.profile.googleEmail)
                put("userAgentMode", a.profile.userAgentMode)
                put("customUserAgent", a.profile.customUserAgent)
                put("capturedCookies", a.profile.capturedCookies)
                put("sapisid", a.profile.sapisid)
                put("sapisid1p", a.profile.sapisid1p)
                put("sapisid3p", a.profile.sapisid3p)
                put("ouid", a.profile.ouid)
                put("authUser", a.profile.authUser)
            }
            val rowObj = JSONObject().apply {
                put("id", a.row.id)
                put("rowIndex", a.row.rowIndex)
                put("email", a.row.email)
                put("nama", a.row.nama)
                put("nomor", a.row.nomor)
                put("fotoKendaraan", a.row.fotoKendaraan)
            }
            assignmentsArr.put(
                JSONObject().apply {
                    put("profile", profObj)
                    put("row", rowObj)
                    put("totalRows", a.totalRowsInDataset)
                }
            )
        }

        val sessionObj = JSONObject().apply {
            put("sessionId", sessionId)
            put("cleared", false)
            put("createdAt", System.currentTimeMillis())
            put("relayUrl", if (cfg.hasRelay) cfg.relayUrl else "")
            put(
                "settings",
                JSONObject().apply {
                    put("spamMode", settings.spamMode)
                    put("apiMaxAttempts", settings.apiMaxAttempts.coerceAtLeast(1))
                    put("spamMaxShots", settings.spamMaxShots.coerceAtLeast(1))
                    put("spamIntervalMinMs", settings.spamIntervalMinMs.coerceAtLeast(0))
                    put("spamIntervalMaxMs", settings.spamIntervalMaxMs.coerceAtLeast(0))
                    put("spamNormalRetryMax", settings.spamNormalRetryMax.coerceAtLeast(1))
                    put("compressPhotoEnabled", settings.compressPhotoEnabled)
                }
            )
            put("assignments", assignmentsArr)
        }

        var uploadedToGitHub = false
        if (cfg.hasRelay) {
            uploadRelaySession(cfg, sessionId, sessionObj)
        } else {
            putJsonFileInternal(
                cfg,
                "runner/command.json",
                JSONObject().apply {
                    put("sessionId", sessionId)
                    put("action", "WAIT")
                    put("url", "")
                    put("updatedAt", System.currentTimeMillis())
                },
                "chore: arm runner command"
            )
            putJsonFileInternal(cfg, "runner/session.json", sessionObj, "chore: upload runner session")
            uploadedToGitHub = true
        }

        val dispatchTime = System.currentTimeMillis()
        val dispatchUrl = "https://api.github.com/repos/${cfg.owner}/${cfg.repo}/actions/workflows/${encodeRef(cfg.workflowFile)}/dispatches"
        val dispatchBody = JSONObject().apply {
            put("ref", cfg.branch)
            put(
                "inputs",
                JSONObject().apply {
                    put("session_id", sessionId)
                    put("max_minutes", cfg.maxMinutes.toString())
                }
            )
        }
        val req = Request.Builder()
            .url(dispatchUrl)
            .withGithubHeaders(cfg.token)
            .post(dispatchBody.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                if (cfg.hasRelay) clearRelaySession(cfg, sessionId)
                if (uploadedToGitHub && isPrivate) wipeSessionSafe(cfg, sessionId, "dispatch_failed")
                if (res.code == 403 || res.code == 404) {
                    throw IllegalStateException("Gagal memicu workflow (HTTP ${res.code}). Pastikan PAT punya izin Actions: Read & Write.")
                }
                throw IllegalStateException("Gagal memicu GitHub Actions (HTTP ${res.code}).")
            }
        }

        val runId = findLatestDispatchRunId(cfg, dispatchTime)
        GithubDispatchResult(runId = runId, maxMinutes = cfg.maxMinutes)
    }

    suspend fun sendFireCommand(
        settings: AppSettings,
        sessionId: String,
        url: String,
        source: String
    ): GithubFireResult = withContext(Dispatchers.IO) {
        val cfg = normalizeConfig(settings)
        if (!cfg.ok) throw IllegalStateException(cfg.error)
        if (cfg.hasRelay) {
            repeat(3) { attempt ->
                val relayRes = sendRelaySignal(
                    settings = settings,
                    sessionId = sessionId,
                    action = "FIRE",
                    url = url,
                    source = source
                )
                if (relayRes.first) {
                    return@withContext GithubFireResult(via = "RELAY", delivered = relayRes.second)
                }
                if (attempt < 2) delay(180L)
            }
            if (lastRepoIsPublic) {
                throw IllegalStateException("Gagal mengirim sinyal FIRE ke Real-Time Relay pada repo PUBLIC (tidak ditulis ke GitHub demi privasi).")
            }
        }
        putJsonFileInternal(
            cfg,
            "runner/command.json",
            JSONObject().apply {
                put("sessionId", sessionId)
                put("action", "FIRE")
                put("url", url.trim())
                put("source", source)
                put("firedAt", System.currentTimeMillis())
            },
            "chore: fire runner command"
        )
        GithubFireResult(via = "GITHUB", delivered = 0)
    }

    suspend fun pollStatus(settings: AppSettings, etag: String): GithubPollResult = withContext(Dispatchers.IO) {
        val cfg = normalizeConfig(settings)
        if (!cfg.ok) return@withContext GithubPollResult(notModified = true, notFound = false, etag = etag, data = null)
        getJsonFileInternal(cfg, "runner/status.json", etag)
    }

    suspend fun pollResult(settings: AppSettings, sessionId: String, etag: String): GithubPollResult = withContext(Dispatchers.IO) {
        val cfg = normalizeConfig(settings)
        if (!cfg.ok) return@withContext GithubPollResult(notModified = true, notFound = false, etag = etag, data = null)
        val res = getJsonFileInternal(cfg, "runner/result.json", etag)
        if (res.notModified || res.notFound || res.data == null) return@withContext res
        if (res.data.optString("sessionId", "") == sessionId) {
            res
        } else {
            GithubPollResult(notModified = false, notFound = true, etag = res.etag, data = null)
        }
    }

    suspend fun getRunStatus(settings: AppSettings, runId: String): Pair<String, String>? = withContext(Dispatchers.IO) {
        val cfg = normalizeConfig(settings)
        if (!cfg.ok || runId.isBlank()) return@withContext null
        runCatching {
            val req = Request.Builder()
                .url("https://api.github.com/repos/${cfg.owner}/${cfg.repo}/actions/runs/${encodeRef(runId)}")
                .withGithubHeaders(cfg.token)
                .get()
                .build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@use null
                val json = JSONObject(res.body?.string().orEmpty().ifBlank { "{}" })
                json.optString("status", "") to json.optString("conclusion", "")
            }
        }.getOrNull()
    }

    private suspend fun wipeSessionSafe(cfg: GithubRunnerConfig, sessionId: String, reason: String) {
        runCatching {
            putJsonFileInternal(
                cfg,
                "runner/session.json",
                JSONObject().apply {
                    put("cleared", true)
                    put("sessionId", sessionId)
                    put("reason", reason)
                    put("clearedAt", System.currentTimeMillis())
                },
                "chore: wipe runner session"
            )
        }
    }

    private fun cancelRunById(cfg: GithubRunnerConfig, runId: String) {
        if (runId.isBlank()) return
        runCatching {
            val req = Request.Builder()
                .url("https://api.github.com/repos/${cfg.owner}/${cfg.repo}/actions/runs/${encodeRef(runId)}/cancel")
                .withGithubHeaders(cfg.token)
                .post(emptyJsonBody)
                .build()
            client.newCall(req).execute().use { /* ignore status */ }
        }
    }

    suspend fun cancelRunAndCleanup(
        settings: AppSettings,
        sessionId: String,
        runId: String,
        reason: String
    ) = withContext(Dispatchers.IO) {
        val cfg = normalizeConfig(settings)
        if (!cfg.ok) return@withContext

        if (cfg.hasRelay && sessionId.isNotBlank()) {
            sendRelaySignal(settings = settings, sessionId = sessionId, action = "STOP", reason = reason)
            clearRelaySession(cfg, sessionId)
        } else {
            runCatching {
                putJsonFileInternal(
                    cfg,
                    "runner/command.json",
                    JSONObject().apply {
                        put("sessionId", sessionId)
                        put("action", "STOP")
                        put("url", "")
                        put("reason", reason)
                        put("updatedAt", System.currentTimeMillis())
                    },
                    "chore: stop runner command"
                )
            }
            wipeSessionSafe(cfg, sessionId, reason)
        }
        if (runId.isNotBlank()) {
            cancelRunById(cfg, runId)
        }

        // Safety sweep: cancel any active/queued workflow_dispatch runs for this workflow
        runCatching {
            val url = "https://api.github.com/repos/${cfg.owner}/${cfg.repo}/actions/workflows/${encodeRef(cfg.workflowFile)}/runs?event=workflow_dispatch&per_page=10"
            val req = Request.Builder().url(url).withGithubHeaders(cfg.token).get().build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@use
                val json = JSONObject(res.body?.string().orEmpty().ifBlank { "{}" })
                val runs = json.optJSONArray("workflow_runs") ?: JSONArray()
                for (i in 0 until runs.length()) {
                    val r = runs.optJSONObject(i) ?: continue
                    val st = r.optString("status", "")
                    if (st == "queued" || st == "in_progress" || st == "waiting") {
                        val id = r.optLong("id", 0L)
                        if (id > 0L) cancelRunById(cfg, id.toString())
                    }
                }
            }
        }
    }
}
