package com.example.engine

import com.example.data.model.ApiReportEntity
import com.example.data.model.BrowserProfile
import com.example.data.model.CsvRowEntity
import com.example.data.repository.AppSettings
import com.example.data.repository.VeloRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class DriveUploadItem(
    val driveId: String,
    val safeName: String,
    val mime: String
)

data class HeadlessFormContext(
    val formUrl: String,
    val postUrl: String,
    val baseFields: MutableList<Pair<String, String>>,
    val ouid: String
)

data class FormFillState(
    val textEntryMap: Map<String, String>,
    val emailVal: String
)

data class ParsedFormResult(
    val state: String, // "ready", "closed", "already_success"
    val finalUrl: String,
    val headlessCtx: HeadlessFormContext? = null,
    val fillState: FormFillState? = null,
    val photoEntryId: String? = null
)

data class FormRunOutcome(
    val profile: BrowserProfile,
    val row: CsvRowEntity,
    val outcome: String, // "success", "closed", "failed", "stopped"
    val detail: String,
    val durationMs: Long
)

class GoogleFormApiEngine(
    private val repository: VeloRepository,
    val photoCompressor: PhotoCompressor
) {
    private val apiDispatcher = Dispatcher().apply {
        maxRequests = 256
        maxRequestsPerHost = 128
    }

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(apiDispatcher)
        .connectionPool(ConnectionPool(64, 5, TimeUnit.MINUTES))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    companion object {
        private val CLOSED_OR_FULL_REGEX = Regex(
            "no\\s+longer\\s+accepting\\s+responses|tidak\\s+lagi\\s+menerima\\s+(tanggapan|respons|jawaban)|" +
                "try\\s+contacting\\s+the\\s+owner|coba\\s+hubungi\\s+pemilik\\s+formulir|" +
                "(pendaftaran|formulir|form)\\s+(sudah|telah)?\\s*(ditutup|penuh)|" +
                "(kuota|kapasitas)\\s+(sudah|telah)?\\s*penuh|" +
                "registration\\s+is\\s+(closed|full)|form\\s+is\\s+(closed|full)",
            RegexOption.IGNORE_CASE
        )
        private val SUCCESS_REGEX = Regex(
            "(respons|jawaban)\\s+anda\\s+telah\\s+(dicatat|direkam)|your\\s+response\\s+has\\s+been\\s+recorded",
            RegexOption.IGNORE_CASE
        )
        private const val DRIVE_UPLOAD_URL =
            "https://clients6.google.com/upload/drive/v2internal/files?openDrive=false&reason=907&syncType=0&errorRecovery=false&OriginatorHint=MISC_FIRST_PARTY_APP&uploadType=multipart&supportsTeamDrives=true&fields=id,title,mimeType&pinned=false&key=AIzaSyAw-cTyp9Xotzvu3vNDWhDU3E9NConkKxQ"
        private const val FAKE_NAME_BASE = "trukjagoanku"
    }

    suspend fun executeForProfile(
        formUrl: String,
        profile: BrowserProfile,
        row: CsvRowEntity,
        totalRows: Int,
        settings: AppSettings,
        shouldContinue: () -> Boolean,
        onStatusUpdate: (phaseLabel: String, detail: String) -> Unit,
        onLog: (level: String, msg: String) -> Unit
    ): FormRunOutcome {
        val overallStart = System.currentTimeMillis()
        val cookies = ProfileWebViewHelper.extractGoogleCookies(
            profile = profile,
            extraUrl = formUrl,
            readLiveCookieStore = !profile.hasSapisidAuth()
        )
        val cookieHeader = cookies.fullCookieHeader

        if (!cookies.hasAuthCookies()) {
            val msg = "Cookie SAPISID kosong (belum login Google di profile ini)."
            recordReport(
                profile = profile, row = row, totalRows = totalRows,
                phase = "auth_check", attempt = 1, maxAttempts = 1, durationMs = 0L,
                requestUrl = formUrl, finalUrl = formUrl, statusCode = 0, statusText = "",
                isSuccess = false, kind = "missing_cookie", detail = msg,
                hasTok = false, hasTag = false, sentKeys = emptyList(),
                responseHeaders = "", responseBody = ""
            )
            return FormRunOutcome(profile, row, "failed", msg, System.currentTimeMillis() - overallStart)
        }

        try {
            onStatusUpdate("GET FORM", "Mengambil struktur form...")
            onLog("INFO", "[${profile.name}] 🌐 Mengambil struktur form baris ${row.rowIndex + 1}/$totalRows...")

            val parsed = fetchAndParseFormHeadless(
                initialUrl = formUrl,
                profile = profile,
                cookieHeader = cookieHeader,
                row = row,
                totalRows = totalRows,
                maxAttempts = 5,
                shouldContinue = shouldContinue,
                onLog = onLog
            )

            if (!shouldContinue()) {
                return FormRunOutcome(profile, row, "stopped", "Dihentikan oleh user.", System.currentTimeMillis() - overallStart)
            }

            if (parsed.state == "closed") {
                return FormRunOutcome(profile, row, "closed", "Formulir ditutup/penuh.", System.currentTimeMillis() - overallStart)
            }
            if (parsed.state == "already_success") {
                return FormRunOutcome(profile, row, "success", "Halaman sudah tercatat sukses.", System.currentTimeMillis() - overallStart)
            }

            val headlessCtx = parsed.headlessCtx!!
            val fillState = parsed.fillState!!
            val resolvedFormUrl = parsed.finalUrl

            var uploadedItems = emptyList<DriveUploadItem>()
            if (row.fotoKendaraan.isNotBlank()) {
                val photoEntryId = parsed.photoEntryId
                    ?: throw IllegalStateException("Entry ID foto tidak ditemukan di form.")
                onStatusUpdate("UPLOAD FOTO", "Download & upload Drive API...")
                val photoData = photoCompressor.getOrDownload(
                    rawSource = row.fotoKendaraan,
                    cookieHeader = cookieHeader,
                    compressEnabled = settings.compressPhotoEnabled,
                    onLog = { m -> onLog("INFO", "[${profile.name}] $m") }
                ) ?: throw IllegalStateException("Gagal download foto: ${row.fotoKendaraan}")

                val safeName = "${FAKE_NAME_BASE}_${System.currentTimeMillis()}_${(1000..9999).random()}_1.jpg"
                onLog(
                    "INFO",
                    "[${profile.name}] ⚡ Upload foto API (${String.format("%.2f", photoData.bytes.size / 1024.0)} KB${if (photoData.fromCache) " [Cache]" else ""})..."
                )
                val up = uploadSinglePhotoViaApi(
                    photo = photoData,
                    safeName = safeName,
                    targetFormUrl = resolvedFormUrl,
                    profile = profile,
                    cookieHeader = cookieHeader,
                    row = row,
                    totalRows = totalRows,
                    maxAttempts = 3
                )
                uploadedItems = listOf(up)
                onLog("OK", "[${profile.name}] ✅ Foto terupload API! ID: ${up.driveId.take(12)}...")
            }

            if (!shouldContinue()) {
                return FormRunOutcome(profile, row, "stopped", "Dihentikan oleh user.", System.currentTimeMillis() - overallStart)
            }

            val result = if (settings.spamMode) {
                val spamRes = shootSpamBurstPhase(
                    uploadedItems = uploadedItems,
                    photoEntryId = parsed.photoEntryId,
                    fillState = fillState,
                    headlessCtx = headlessCtx,
                    profile = profile,
                    cookieHeader = cookieHeader,
                    row = row,
                    totalRows = totalRows,
                    spamMax = settings.spamMaxShots,
                    intervalMinMs = settings.spamIntervalMinMs,
                    intervalMaxMs = settings.spamIntervalMaxMs,
                    shouldContinue = shouldContinue,
                    onStatusUpdate = onStatusUpdate,
                    onLog = onLog
                )
                if (spamRes.handled) {
                    spamRes
                } else if (!shouldContinue()) {
                    ShootResult(true, "stopped", "Dihentikan oleh user.")
                } else {
                    onLog(
                        "WARN",
                        "[${profile.name}] ⚠️ [SPAM] ${settings.spamMaxShots}x tembakan penuh masih ${spamRes.detail}, lanjut retry normal hingga ${settings.spamNormalRetryMax}x..."
                    )
                    shootNormalRetryLoop(
                        uploadedItems = uploadedItems,
                        photoEntryId = parsed.photoEntryId,
                        fillState = fillState,
                        headlessCtx = headlessCtx,
                        profile = profile,
                        cookieHeader = cookieHeader,
                        row = row,
                        totalRows = totalRows,
                        phaseName = "full_api_submit_spam_retry",
                        maxTry = settings.spamNormalRetryMax,
                        breakOnCaptcha = false,
                        shouldContinue = shouldContinue,
                        onStatusUpdate = onStatusUpdate,
                        onLog = onLog
                    )
                }
            } else {
                shootNormalRetryLoop(
                    uploadedItems = uploadedItems,
                    photoEntryId = parsed.photoEntryId,
                    fillState = fillState,
                    headlessCtx = headlessCtx,
                    profile = profile,
                    cookieHeader = cookieHeader,
                    row = row,
                    totalRows = totalRows,
                    phaseName = "full_api_submit",
                    maxTry = settings.apiMaxAttempts,
                    breakOnCaptcha = true,
                    shouldContinue = shouldContinue,
                    onStatusUpdate = onStatusUpdate,
                    onLog = onLog
                )
            }

            return FormRunOutcome(
                profile = profile,
                row = row,
                outcome = result.outcome,
                detail = result.detail,
                durationMs = System.currentTimeMillis() - overallStart
            )
        } catch (e: Exception) {
            val msg = e.message ?: "Error tidak diketahui"
            onLog("ERR", "[${profile.name}] ❌ $msg")
            return FormRunOutcome(profile, row, "failed", msg, System.currentTimeMillis() - overallStart)
        }
    }

    private suspend fun fetchAndParseFormHeadless(
        initialUrl: String,
        profile: BrowserProfile,
        cookieHeader: String,
        row: CsvRowEntity,
        totalRows: Int,
        maxAttempts: Int,
        shouldContinue: () -> Boolean,
        onLog: (String, String) -> Unit
    ): ParsedFormResult {
        var res = gmGetTextFollowUrl(
            initialUrl, profile, cookieHeader, row, totalRows, maxAttempts, shouldContinue, onLog
        )
        if (!res.finalUrl.contains("/forms/") && res.html.contains("docs.google.com/forms/", ignoreCase = true)) {
            val m = Regex("https://docs\\.google\\.com/forms/[^\\s\"'<>\\\\]+", RegexOption.IGNORE_CASE)
                .find(res.html)
            if (m != null) {
                val followUrl = m.value.replace("&amp;", "&")
                res = gmGetTextFollowUrl(
                    followUrl, profile, cookieHeader, row, totalRows, maxAttempts, shouldContinue, onLog
                )
            }
        }

        val finalUrl = res.finalUrl
        val doc = Jsoup.parse(res.html, finalUrl)

        if (hasFormClosedElement(doc)) {
            recordReport(
                profile, row, totalRows, "headless_get_form", 1, 1, res.durationMs,
                initialUrl, finalUrl, res.status, res.statusText, false, "closed",
                "Formulir ditutup/penuh", false, false, emptyList(), res.headers, res.html
            )
            return ParsedFormResult("closed", finalUrl)
        }

        if (hasSuccessConfirmationElement(doc)) {
            recordReport(
                profile, row, totalRows, "headless_get_form", 1, 1, res.durationMs,
                initialUrl, finalUrl, res.status, res.statusText, true, "already_success",
                "Halaman sudah sukses", false, false, emptyList(), res.headers, res.html
            )
            return ParsedFormResult("already_success", finalUrl)
        }

        val formEl = doc.selectFirst("form#mG61Hd, form[action*=formResponse], form")
        if (formEl == null) {
            recordReport(
                profile, row, totalRows, "headless_get_form", 1, 1, res.durationMs,
                initialUrl, finalUrl, res.status, res.statusText, false, "no_form",
                "Form HTML tidak ditemukan (mungkin butuh login/captcha)",
                false, false, emptyList(), res.headers, res.html
            )
            throw IllegalStateException("Form HTML tidak ditemukan (butuh login/link tidak valid).")
        }

        val baseFields = mutableListOf<Pair<String, String>>()
        formEl.select("input, textarea, select").forEach { el ->
            val type = el.attr("type").lowercase()
            val name = el.attr("name")
            if (type in listOf("button", "submit", "file", "image", "reset") || name.isBlank()) return@forEach
            if (type == "radio" || type == "checkbox") {
                if (el.hasAttr("checked")) baseFields.add(name to el.attr("value"))
            } else {
                val v = if (el.tagName() == "textarea") el.text() else el.attr("value")
                baseFields.add(name to v)
            }
        }

        if (baseFields.none { it.first == "fbzx" }) {
            recordReport(
                profile, row, totalRows, "headless_get_form", 1, 1, res.durationMs,
                initialUrl, finalUrl, res.status, res.statusText, false, "missing_fbzx",
                "Token fbzx tidak ada di HTML", false, false, emptyList(), res.headers, res.html
            )
            throw IllegalStateException("Token fbzx tidak ditemukan di HTML form.")
        }

        val rawAction = formEl.attr("action")
        val postUrl = if (rawAction.isNotBlank()) {
            formEl.absUrl("action").ifBlank {
                finalUrl.replace(Regex("/viewform(\\?.*)?$"), "/formResponse")
            }
        } else {
            finalUrl.replace(Regex("/viewform(\\?.*)?$"), "/formResponse")
        }

        val ids = extractEntryIds(doc, res.html)
        if (ids.namaEntryId == null || ids.nomorEntryId == null) {
            recordReport(
                profile, row, totalRows, "headless_get_form", 1, 1, res.durationMs,
                initialUrl, finalUrl, res.status, res.statusText, false, "missing_entry_ids",
                "Entry ID NAMA/NO KENDARAAN tidak ditemukan", false, false, emptyList(), res.headers, res.html
            )
            throw IllegalStateException("Entry ID NAMA / NO KENDARAAN tidak ditemukan di form.")
        }

        val ouid = GoogleAuthHelper.extractOuidFromHtml(res.html, profile.ouid)
        val hasTok = baseFields.any { it.first == "token" }
        val hasTag = baseFields.any { it.first == "tag" }

        recordReport(
            profile, row, totalRows, "headless_get_form", 1, 1, res.durationMs,
            initialUrl, finalUrl, res.status, res.statusText, true, "success",
            "Form parsed OK | emailEid=${ids.emailEntryId ?: "emailAddress"} namaEid=${ids.namaEntryId} nomorEid=${ids.nomorEntryId} photoEid=${ids.photoEntryId ?: "-"}",
            hasTok, hasTag, emptyList(), res.headers, res.html
        )
        onLog(
            "INFO",
            "[${profile.name}] Form ter-parse (${res.durationMs}ms): nama=${ids.namaEntryId}, nomor=${ids.nomorEntryId}, foto=${ids.photoEntryId ?: "-"}"
        )

        val textMap = linkedMapOf<String, String>()
        if (ids.emailEntryId != null) textMap[ids.emailEntryId] = row.email
        textMap[ids.namaEntryId] = row.nama
        textMap[ids.nomorEntryId] = row.nomor

        return ParsedFormResult(
            state = "ready",
            finalUrl = finalUrl,
            headlessCtx = HeadlessFormContext(
                formUrl = finalUrl,
                postUrl = postUrl,
                baseFields = baseFields,
                ouid = ouid
            ),
            fillState = FormFillState(
                textEntryMap = textMap,
                emailVal = row.email.ifBlank { profile.googleEmail }
            ),
            photoEntryId = ids.photoEntryId
        )
    }

    private data class GetHtmlResult(
        val finalUrl: String,
        val html: String,
        val status: Int,
        val statusText: String,
        val headers: String,
        val durationMs: Long
    )

    private suspend fun gmGetTextFollowUrl(
        url: String,
        profile: BrowserProfile,
        cookieHeader: String,
        row: CsvRowEntity,
        totalRows: Int,
        maxAttempts: Int,
        shouldContinue: () -> Boolean,
        onLog: (String, String) -> Unit
    ): GetHtmlResult {
        var lastErr = "GET Form gagal"
        for (attempt in 1..maxAttempts) {
            if (!shouldContinue()) throw IllegalStateException("Dihentikan oleh user.")
            val t0 = System.currentTimeMillis()
            try {
                val req = Request.Builder()
                    .url(url)
                    .get()
                    .header("User-Agent", profile.resolveUserAgent())
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .apply { if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader) }
                    .build()

                httpClient.newCall(req).execute().use { res ->
                    val dur = System.currentTimeMillis() - t0
                    val body = res.body?.string().orEmpty()
                    val hdrs = formatHeaders(res)
                    val finalUrl = res.request.url.toString()
                    if (res.code in 200..399 && body.isNotBlank()) {
                        return GetHtmlResult(finalUrl, body, res.code, res.message, hdrs, dur)
                    }
                    lastErr = "GET Form HTTP ${res.code}"
                    recordReport(
                        profile, row, totalRows, "headless_get_form", attempt, maxAttempts, dur,
                        url, finalUrl, res.code, res.message, false, "http_error",
                        lastErr, false, false, emptyList(), hdrs, body
                    )
                    if (res.code != 0 && res.code != 408 && res.code != 429 && res.code < 500) {
                        throw IllegalStateException(lastErr)
                    }
                }
            } catch (e: IllegalStateException) {
                throw e
            } catch (e: Exception) {
                val dur = System.currentTimeMillis() - t0
                lastErr = e.message ?: "GET Form network error"
                recordReport(
                    profile, row, totalRows, "headless_get_form", attempt, maxAttempts, dur,
                    url, url, 0, "network", false, "network", lastErr, false, false,
                    emptyList(), "", ""
                )
            }
            if (attempt < maxAttempts) {
                onLog("WARN", "[${profile.name}] ⚠️ GET Form gagal ($lastErr), coba lagi (${attempt + 1}/$maxAttempts)...")
                delay(250)
            }
        }
        throw IllegalStateException(lastErr)
    }

    private data class EntryIds(
        val emailEntryId: String?,
        val namaEntryId: String?,
        val nomorEntryId: String?,
        val photoEntryId: String?
    )

    private data class QuestionItem(val title: String, val qType: Int, val eid: String)

    private fun extractEntryIds(doc: Document, rawHtml: String): EntryIds {
        val items = mutableListOf<QuestionItem>()
        val fbData = extractFbPublicLoadData(rawHtml)
        val questionsArr = fbData?.optJSONArray(1)?.optJSONArray(1)
        if (questionsArr != null) {
            for (i in 0 until questionsArr.length()) {
                val q = questionsArr.optJSONArray(i) ?: continue
                val title = q.optString(1).replace(Regex("\\s+"), " ").trim()
                val qType = q.optInt(3, -1)
                val eid = q.optJSONArray(4)?.optJSONArray(0)?.opt(0)?.toString()
                if (!eid.isNullOrBlank() && qType !in listOf(6, 8, 11)) {
                    items.add(QuestionItem(title, qType, eid))
                }
            }
        }

        if (items.isEmpty()) {
            doc.select("[data-params]").forEach { blk ->
                val raw = blk.attr("data-params")
                if (!raw.startsWith("%.@.")) return@forEach
                runCatching {
                    val arr = JSONArray("[" + raw.substring(4))
                    val q = arr.optJSONArray(0) ?: return@runCatching
                    val title = q.optString(1).replace(Regex("\\s+"), " ").trim()
                    val qType = q.optInt(3, -1)
                    val eid = q.optJSONArray(4)?.optJSONArray(0)?.opt(0)?.toString()
                    if (!eid.isNullOrBlank()) items.add(QuestionItem(title, qType, eid))
                }
            }
        }

        val emailQ = items.firstOrNull { it.qType != 13 && it.title.equals("EMAIL", true) }
            ?: items.firstOrNull { it.qType != 13 && it.title.contains("EMAIL", true) }
        val namaQ = items.firstOrNull { it.qType != 13 && it != emailQ && it.title.equals("NAMA", true) }
            ?: items.firstOrNull { it.qType != 13 && it != emailQ && it.title.contains("NAMA", true) }
        val nomorQ = items.firstOrNull {
            it.qType != 13 && it != emailQ && it != namaQ &&
                (it.title.contains("NO KENDARAAN", true) || it.title.contains("NOMOR", true) || it.title.contains("PLAT", true))
        }
        val photoQ = items.firstOrNull { it.qType == 13 }

        return EntryIds(
            emailEntryId = emailQ?.eid,
            namaEntryId = namaQ?.eid,
            nomorEntryId = nomorQ?.eid,
            photoEntryId = photoQ?.eid ?: findPhotoQuestionEntryId(doc)
        )
    }

    private fun extractFbPublicLoadData(html: String): JSONArray? {
        val idx = html.indexOf("FB_PUBLIC_LOAD_DATA_")
        if (idx == -1) return null
        val eqIdx = html.indexOf('=', idx + 20)
        if (eqIdx == -1) return null
        val start = html.indexOf('[', eqIdx)
        if (start == -1) return null
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until html.length) {
            val ch = html[i]
            if (inStr) {
                if (esc) esc = false
                else if (ch == '\\') esc = true
                else if (ch == '"') inStr = false
            } else {
                when (ch) {
                    '"' -> inStr = true
                    '[' -> depth++
                    ']' -> {
                        depth--
                        if (depth == 0) {
                            return runCatching { JSONArray(html.substring(start, i + 1)) }.getOrNull()
                        }
                    }
                }
            }
        }
        return null
    }

    private fun findPhotoQuestionEntryId(doc: Document): String? {
        val fu = doc.selectFirst("input[name=fuIds]")?.attr("value")?.trim()
        if (!fu.isNullOrBlank() && Regex("^\\d{4,}$").matches(fu)) return fu
        doc.select("div[jsmodel=CP1oW][data-params], [data-params]").forEach { blk ->
            val raw = blk.attr("data-params")
            if (raw.startsWith("%.@.")) {
                runCatching {
                    val arr = JSONArray("[" + raw.substring(4))
                    val q = arr.optJSONArray(0)
                    if (q?.optInt(3) == 13) {
                        val eid = q.optJSONArray(4)?.optJSONArray(0)?.opt(0)?.toString()
                        if (!eid.isNullOrBlank()) return eid
                    }
                }
            }
            val hasUploadBtn = blk.select("[role=button], button").any { b ->
                val t = "${b.attr("aria-label")} ${b.text()}".lowercase()
                t.contains("add file") || t.contains("tambahkan file")
            }
            if (hasUploadBtn) {
                Regex("\\[\\[(\\d{5,}),").find(raw)?.groupValues?.get(1)?.let { return it }
            }
        }
        return null
    }

    private suspend fun uploadSinglePhotoViaApi(
        photo: CompressedPhoto,
        safeName: String,
        targetFormUrl: String,
        profile: BrowserProfile,
        cookieHeader: String,
        row: CsvRowEntity,
        totalRows: Int,
        maxAttempts: Int
    ): DriveUploadItem {
        val authHeader = GoogleAuthHelper.buildSapisidAuthHeader(profile)
        if (authHeader.isBlank()) {
            throw IllegalStateException("SAPISIDHASH kosong (belum login Google).")
        }

        val boundary = "gf" + System.currentTimeMillis().toString(36) + (1000..9999).random()
        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val metaJson = JSONObject().apply {
            put("title", safeName)
            put("mimeType", photo.mime)
            put("modifiedDate", isoFmt.format(Date()))
        }.toString()

        val bodyString = buildString {
            append("--$boundary\r\n")
            append("content-type: application/json; charset=UTF-8\r\n\r\n")
            append(metaJson)
            append("\r\n--$boundary\r\n")
            append("content-transfer-encoding: base64\r\n")
            append("content-length: ${photo.base64.length}\r\n")
            append("content-type: ${photo.mime}\r\n\r\n")
            append(photo.base64)
            append("\r\n--$boundary--")
        }

        val authUser = GoogleAuthHelper.extractAuthUserFromUrl(targetFormUrl, profile.authUser)
        var lastErr = "API Upload gagal"

        for (attempt in 1..maxAttempts) {
            val t0 = System.currentTimeMillis()
            try {
                val req = Request.Builder()
                    .url(DRIVE_UPLOAD_URL)
                    .post(bodyString.toRequestBody("multipart/related; boundary=\"$boundary\"".toMediaType()))
                    .header("User-Agent", profile.resolveUserAgent())
                    .header("authorization", authHeader)
                    .header("origin", "https://docs.google.com")
                    .header("referer", "https://docs.google.com/")
                    .header("x-goog-authuser", authUser)
                    .header(
                        "x-goog-ext-525001598-jspb",
                        "W1s5MDcsbnVsbCxudWxsLG51bGwsbnVsbCxudWxsLG51bGwsIk1JU0NfRklSU1RfUEFSVFlfQVBQIixudWxsLG51bGwsbnVsbCxbMl1dXQ=="
                    )
                    .header("x-goog-upload-header-content-length", photo.bytes.size.toString())
                    .header("x-goog-upload-header-content-type", photo.mime)
                    .header("x-goog-upload-protocol", "multipart")
                    .apply { if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader) }
                    .build()

                httpClient.newCall(req).execute().use { res ->
                    val dur = System.currentTimeMillis() - t0
                    val respText = res.body?.string().orEmpty()
                    val hdrs = formatHeaders(res)
                    if (res.code == 200 && respText.isNotBlank()) {
                        val json = runCatching { JSONObject(respText) }.getOrNull()
                        val driveId = json?.optString("id").orEmpty()
                        if (driveId.isNotBlank()) {
                            val title = json?.optString("title").orEmpty().ifBlank { safeName }
                            val mime = json?.optString("mimeType").orEmpty().ifBlank { photo.mime }
                            recordReport(
                                profile, row, totalRows, "drive_upload_api", attempt, maxAttempts, dur,
                                DRIVE_UPLOAD_URL, res.request.url.toString(), res.code, res.message,
                                true, "success",
                                "Drive ID: $driveId | Nama: $title | Size: ${String.format("%.2f", photo.bytes.size / 1024.0)} KB",
                                false, false, emptyList(), hdrs, respText
                            )
                            return DriveUploadItem(driveId, title, mime)
                        }
                    }
                    lastErr = "API Upload HTTP ${res.code}"
                    recordReport(
                        profile, row, totalRows, "drive_upload_api", attempt, maxAttempts, dur,
                        DRIVE_UPLOAD_URL, res.request.url.toString(), res.code, res.message,
                        false, "drive_upload_error", "Drive $lastErr",
                        false, false, emptyList(), hdrs, respText
                    )
                    if (res.code != 0 && res.code != 408 && res.code != 429 && res.code < 500) {
                        throw IllegalStateException(lastErr)
                    }
                }
            } catch (e: IllegalStateException) {
                throw e
            } catch (e: Exception) {
                val dur = System.currentTimeMillis() - t0
                lastErr = e.message ?: "API Upload network error"
                recordReport(
                    profile, row, totalRows, "drive_upload_api", attempt, maxAttempts, dur,
                    DRIVE_UPLOAD_URL, DRIVE_UPLOAD_URL, 0, "network",
                    false, "network", lastErr, false, false, emptyList(), "", ""
                )
            }
            if (attempt < maxAttempts) delay(200)
        }
        throw IllegalStateException(lastErr)
    }

    private data class BuiltPayload(
        val postUrl: String,
        val encodedBody: String,
        val sentKeys: List<String>,
        val hasTok: Boolean,
        val hasTag: Boolean,
        val token: String,
        val fbzx: String
    )

    private fun buildFormApiPayload(
        uploadedItems: List<DriveUploadItem>,
        photoEntryId: String?,
        fillState: FormFillState,
        headlessCtx: HeadlessFormContext
    ): BuiltPayload {
        val params = LinkedHashMap<String, MutableList<String>>()
        fun append(k: String, v: String) {
            params.getOrPut(k) { mutableListOf() }.add(v)
        }
        fun set(k: String, v: String) {
            params[k] = mutableListOf(v)
        }

        var hasEntryField = false
        for ((k, v) in headlessCtx.baseFields) {
            append(k, v)
            if (k.startsWith("entry.") && v.isNotEmpty()) hasEntryField = true
        }
        for ((eid, valStr) in fillState.textEntryMap) {
            set("entry.$eid", valStr)
            if (valStr.isNotEmpty()) hasEntryField = true
        }
        if (fillState.emailVal.isNotBlank() && params["emailAddress"].isNullOrEmpty()) {
            set("emailAddress", fillState.emailVal)
        }

        if (uploadedItems.isNotEmpty() && !photoEntryId.isNullOrBlank()) {
            val pName = "entry.$photoEntryId"
            val fileArr = JSONArray().apply {
                uploadedItems.forEach { item ->
                    put(JSONArray().apply {
                        put(item.driveId)
                        put(item.safeName)
                        put(item.mime)
                    })
                }
            }
            val outerArr = JSONArray().apply { put(fileArr) }
            set(pName, outerArr.toString())
            set("fuIds", photoEntryId)
            hasEntryField = true

            val fbzx = params["fbzx"]?.firstOrNull().orEmpty()
            val emailAddr = params["emailAddress"]?.firstOrNull() ?: fillState.emailVal.ifBlank { null }
            val pr = JSONArray()
            for ((k, vals) in params) {
                if (!k.startsWith("entry.") || k.endsWith("_sentinel")) continue
                val eid = k.substring(6).toIntOrNull() ?: continue
                val v = vals.firstOrNull().orEmpty()
                if (k == pName) {
                    pr.put(JSONArray().apply {
                        put(JSONObject.NULL)
                        put(eid)
                        put(JSONObject.NULL)
                        put(0)
                        put(JSONArray().apply { put(fileArr) })
                    })
                } else {
                    pr.put(JSONArray().apply {
                        put(JSONObject.NULL)
                        put(eid)
                        put(JSONArray().apply { put(v) })
                        put(0)
                    })
                }
            }
            if (fbzx.isNotBlank() && pr.length() > 0) {
                val partial = JSONArray().apply {
                    put(pr)
                    put(JSONObject.NULL)
                    put(fbzx)
                    put(JSONObject.NULL)
                    put(JSONObject.NULL)
                    put(JSONObject.NULL)
                    put(emailAddr ?: JSONObject.NULL)
                    put(1)
                }
                set("partialResponse", partial.toString())
            }
        }

        if (!params.containsKey("fbzx") || !hasEntryField) {
            throw IllegalStateException("Token fbzx/entry.* belum siap.")
        }

        val encodedBody = params.entries.flatMap { (k, values) ->
            values.map { v ->
                "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
            }
        }.joinToString("&")

        return BuiltPayload(
            postUrl = headlessCtx.postUrl,
            encodedBody = encodedBody,
            sentKeys = params.keys.toList(),
            hasTok = params.containsKey("token"),
            hasTag = params.containsKey("tag"),
            token = params["token"]?.firstOrNull().orEmpty(),
            fbzx = params["fbzx"]?.firstOrNull().orEmpty()
        )
    }

    private data class ResponseCheck(
        val kind: String, // success, closed, captcha, overload, other, rejected
        val detail: String = "",
        val matchedText: String = "",
        val staleDraft: Boolean = false
    )

    private fun verifyApiResponseDom(rawHtml: String, status: Int, finalUrl: String): ResponseCheck {
        val doc = runCatching { Jsoup.parse(rawHtml) }.getOrNull()
        if (doc != null) {
            val hasForm = doc.selectFirst("form#mG61Hd, form[action*=formResponse]") != null
            val alerts = doc.select("[role=alert], .SL4Sz, .aGJE1b, .M6tHv")
                .map { it.text().replace(Regex("\\s+"), " ").trim() }
                .filter { it.isNotEmpty() }
                .take(3)
                .joinToString(" | ")
            val lowBody = doc.body()?.text()?.replace(Regex("\\s+"), " ")?.trim()?.lowercase()
                ?: rawHtml.lowercase()
            val naip = doc.selectFirst("[jsname=NAIPbb]")
            val trueFlags = naip?.attributes()?.asList()
                ?.filter { it.value == "true" }
                ?.map { it.key.removePrefix("data-") }
                .orEmpty()
            val staleDraft = doc.selectFirst("form")?.attr("data-draft-response-stale") == "true"

            if (doc.selectFirst(".g-recaptcha, iframe[src*=recaptcha], [data-sitekey], #recaptcha, script[src*=recaptcha/api.js]") != null ||
                naip?.attr("data-captcha-required") == "true" ||
                naip?.attr("data-captcha-challenge-failed") == "true" ||
                Regex("captcha|recaptcha", RegexOption.IGNORE_CASE).containsMatchIn(alerts)
            ) {
                return ResponseCheck("captcha", "HTTP $status ${alerts.ifBlank { "Captcha / reCAPTCHA terdeteksi" }}".trim())
            }

            val closedText = doc.selectFirst(".UatU5d")?.text()?.replace(Regex("\\s+"), " ")?.trim()?.lowercase().orEmpty()
            if (closedText.contains("try contacting the owner") || closedText.contains("coba hubungi pemilik formulir")) {
                return ResponseCheck("closed", closedText)
            }

            val vhwText = doc.select(".vHW8K, .freebirdFormviewerViewResponseConfirmationMessage")
                .text().replace(Regex("\\s+"), " ").trim()
            if (status == 200 && !hasForm && vhwText.isNotEmpty() && SUCCESS_REGEX.containsMatchIn(vhwText)) {
                return ResponseCheck("success", matchedText = vhwText)
            }

            if (!hasForm && CLOSED_OR_FULL_REGEX.containsMatchIn("$vhwText $lowBody")) {
                val msg = vhwText.ifBlank {
                    doc.selectFirst(".cBGGJd, .m7w29c")?.text()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                }.ifBlank { "Pendaftaran ditutup atau penuh" }
                return ResponseCheck("closed", msg.take(140))
            }

            if (status == 408 || status == 429 || status >= 500 || status == 0 ||
                naip?.attr("data-has-retryable-error") == "true" ||
                naip?.attr("data-too-many-responses") == "true" ||
                Regex("harap coba lagi|coba lagi|try again|terjadi error saat mengirim jawaban anda|problem submitting your response", RegexOption.IGNORE_CASE)
                    .containsMatchIn("$alerts $lowBody")
            ) {
                val detail = "HTTP $status ${alerts.ifBlank { if (trueFlags.isNotEmpty()) "retryable (${trueFlags.joinToString(",")})" else "server sibuk/timeout" }}".trim()
                return ResponseCheck("overload", detail, staleDraft = staleDraft)
            }

            if (status != 200) {
                return ResponseCheck("other", "HTTP $status", staleDraft = staleDraft)
            }

            val redirectNote = if (finalUrl.contains("accounts.google.com")) "Login required; " else ""
            return ResponseCheck(
                kind = "rejected",
                staleDraft = staleDraft,
                detail = "${redirectNote}flags=[${trueFlags.joinToString(",")}]${if (staleDraft) " staleDraft=true" else ""} $alerts"
                    .trim()
                    .ifBlank { "Respon tidak berisi teks dicatat/direkam/recorded" }
            )
        }
        return ResponseCheck("other", "HTTP $status")
    }

    private fun refreshHeadlessTokensFromHtml(ctx: HeadlessFormContext, rawHtml: String): Boolean {
        val doc = runCatching { Jsoup.parse(rawHtml) }.getOrNull() ?: return false
        var updated = false
        for (n in listOf("token", "tag", "fbzx", "dlut")) {
            val v = doc.selectFirst("form input[name=$n]")?.attr("value").orEmpty()
            if (v.isNotBlank() && setHeadlessField(ctx, n, v)) {
                updated = true
            }
        }
        return updated
    }

    private fun setHeadlessField(ctx: HeadlessFormContext, name: String, value: String): Boolean {
        if (value.isBlank()) return false
        val idx = ctx.baseFields.indexOfFirst { it.first == name }
        return if (idx >= 0) {
            if (ctx.baseFields[idx].second != value) {
                ctx.baseFields[idx] = name to value
                true
            } else false
        } else {
            ctx.baseFields.add(name to value)
            true
        }
    }

    private suspend fun syncStaleDraftForHeadless(
        ctx: HeadlessFormContext,
        postUrl: String,
        token: String,
        fbzx: String,
        uploadedItems: List<DriveUploadItem>,
        photoEntryId: String?,
        fillState: FormFillState,
        profile: BrowserProfile,
        cookieHeader: String,
        row: CsvRowEntity,
        totalRows: Int,
        onLog: (String, String) -> Unit
    ) {
        val freshTok = ctx.baseFields.firstOrNull { it.first == "token" }?.second ?: token
        val freshFbzx = ctx.baseFields.firstOrNull { it.first == "fbzx" }?.second ?: fbzx
        if (freshTok.isBlank() || freshFbzx.isBlank()) return

        onLog("INFO", "[${profile.name}] ⚡ Draf basi terdeteksi, sinkronisasi draftresponse API...")
        val entries = JSONArray()
        for ((eid, valStr) in fillState.textEntryMap) {
            val numId = eid.toIntOrNull() ?: continue
            entries.put(JSONArray().apply {
                put(JSONObject.NULL)
                put(JSONObject.NULL)
                put(JSONArray().apply { put(valStr) })
                put(0)
                put(JSONObject.NULL)
                put(JSONObject.NULL)
                put(numId)
            })
        }
        if (uploadedItems.isNotEmpty() && !photoEntryId.isNullOrBlank()) {
            val pId = photoEntryId.toIntOrNull()
            if (pId != null) {
                val fileArr = JSONArray().apply {
                    uploadedItems.forEach { it ->
                        put(JSONArray().apply {
                            put(it.driveId)
                            put(it.safeName)
                            put(it.mime)
                        })
                    }
                }
                entries.put(JSONArray().apply {
                    put(JSONObject.NULL)
                    put(JSONObject.NULL)
                    put(JSONObject.NULL)
                    put(0)
                    put(JSONArray().apply { put(fileArr) })
                    put(JSONObject.NULL)
                    put(pId)
                })
            }
        }
        if (entries.length() == 0) return

        val baseDraftUrl = postUrl.replace(Regex("/formResponse(\\?.*)?$", RegexOption.IGNORE_CASE), "/draftresponse")
        val ouid = ctx.ouid.ifBlank { profile.ouid }
        val draftUrl = "$baseDraftUrl?token=${URLEncoder.encode(freshTok, "UTF-8")}${
            if (ouid.isNotBlank()) "&ouid=${URLEncoder.encode(ouid, "UTF-8")}" else ""
        }"
        val reqTs = System.currentTimeMillis()
        val payloadArr = JSONArray().apply {
            put(1)
            put(fillState.emailVal)
            put(entries)
            put(reqTs)
            put(JSONArray().apply { put(freshFbzx) })
        }
        val body = "draft_response_action_request=${URLEncoder.encode(payloadArr.toString(), "UTF-8")}"
        val t0 = System.currentTimeMillis()

        runCatching {
            val req = Request.Builder()
                .url(draftUrl)
                .post(body.toRequestBody("application/x-www-form-urlencoded;charset=UTF-8".toMediaType()))
                .header("User-Agent", profile.resolveUserAgent())
                .header("Origin", "https://docs.google.com")
                .header("Referer", ctx.formUrl)
                .header("X-Client-Deadline-Ms", "20000")
                .header("X-Same-Domain", "1")
                .apply { if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader) }
                .build()

            httpClient.newCall(req).execute().use { res ->
                val dur = System.currentTimeMillis() - t0
                val respText = res.body?.string().orEmpty()
                val ok = res.code in 200..299
                val serverDlut = if (ok) {
                    Regex("\\b(1[6-9]\\d{11})\\b").find(respText)?.groupValues?.get(1) ?: reqTs.toString()
                } else null

                recordReport(
                    profile, row, totalRows, "draft_autosave_api", 1, 1, dur,
                    draftUrl, res.request.url.toString(), res.code, res.message,
                    ok, if (ok) "success" else "draft_error",
                    if (ok) "Draft autosave synced (dlut=$serverDlut)" else "Draft HTTP ${res.code}",
                    true, false, emptyList(), formatHeaders(res), respText
                )

                if (serverDlut != null) {
                    setHeadlessField(ctx, "dlut", serverDlut)
                    setHeadlessField(ctx, "hud", "true")
                }
            }
        }
    }

    private data class ShootResult(val handled: Boolean, val outcome: String, val detail: String)

    private suspend fun shootNormalRetryLoop(
        uploadedItems: List<DriveUploadItem>,
        photoEntryId: String?,
        fillState: FormFillState,
        headlessCtx: HeadlessFormContext,
        profile: BrowserProfile,
        cookieHeader: String,
        row: CsvRowEntity,
        totalRows: Int,
        phaseName: String,
        maxTry: Int,
        breakOnCaptcha: Boolean,
        shouldContinue: () -> Boolean,
        onStatusUpdate: (String, String) -> Unit,
        onLog: (String, String) -> Unit
    ): ShootResult {
        var lastFailDetail = "unknown"
        var staleSynced = false
        val lock = Any()

        for (attempt in 1..maxTry) {
            if (!shouldContinue()) return ShootResult(true, "stopped", "Dihentikan oleh user.")
            val payload = synchronized(lock) {
                buildFormApiPayload(uploadedItems, photoEntryId, fillState, headlessCtx)
            }
            onStatusUpdate("SHOOT $attempt/$maxTry", "Menembak formResponse...")
            onLog("INFO", "[${profile.name}] ⚡ Menembak Ke: ($attempt/$maxTry)...")

            val t0 = System.currentTimeMillis()
            try {
                val req = Request.Builder()
                    .url(payload.postUrl)
                    .post(payload.encodedBody.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                    .header("User-Agent", profile.resolveUserAgent())
                    .header("Origin", "https://docs.google.com")
                    .header("Referer", headlessCtx.formUrl)
                    .apply { if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader) }
                    .build()

                httpClient.newCall(req).execute().use { res ->
                    val dur = System.currentTimeMillis() - t0
                    val respText = res.body?.string().orEmpty()
                    val finalUrl = res.request.url.toString()
                    val chk = verifyApiResponseDom(respText, res.code, finalUrl)

                    recordReport(
                        profile, row, totalRows, phaseName, attempt, maxTry, dur,
                        payload.postUrl, finalUrl, res.code, res.message,
                        chk.kind == "success", chk.kind,
                        if (chk.kind == "success") chk.matchedText.ifBlank { "Submit API sukses" } else chk.detail,
                        payload.hasTok, payload.hasTag, payload.sentKeys, formatHeaders(res), respText
                    )

                    if (chk.kind == "success") {
                        onLog("OK", "[${profile.name}] ✅ BOOM! Pembantaian Sukses (${dur}ms: \"${chk.matchedText}\")")
                        return ShootResult(true, "success", chk.matchedText.ifBlank { "Berhasil dicatat!" })
                    }
                    lastFailDetail = "${chk.kind}: ${chk.detail.ifBlank { "HTTP ${res.code}" }}"
                    if (chk.kind == "closed") {
                        return ShootResult(true, "closed", chk.detail)
                    }
                    if (breakOnCaptcha && chk.kind == "captcha") {
                        onLog("WARN", "[${profile.name}] ⚠️ Captcha terdeteksi, menghentikan tembakan.")
                        return ShootResult(false, "failed", lastFailDetail)
                    }

                    synchronized(lock) {
                        refreshHeadlessTokensFromHtml(headlessCtx, respText)
                    }
                    if (chk.staleDraft && !staleSynced) {
                        staleSynced = true
                        syncStaleDraftForHeadless(
                            headlessCtx, payload.postUrl, payload.token, payload.fbzx,
                            uploadedItems, photoEntryId, fillState, profile, cookieHeader, row, totalRows, onLog
                        )
                    }
                    if (attempt < maxTry) {
                        onLog("WARN", "[${profile.name}] ⚠️ API #$attempt belum sukses ($lastFailDetail, ${dur}ms), coba #${attempt + 1}/$maxTry...")
                    }
                }
            } catch (e: Exception) {
                val dur = System.currentTimeMillis() - t0
                lastFailDetail = e.message ?: "Network error"
                recordReport(
                    profile, row, totalRows, phaseName, attempt, maxTry, dur,
                    payload.postUrl, payload.postUrl, 0, "network", false, "network",
                    lastFailDetail, payload.hasTok, payload.hasTag, payload.sentKeys, "", ""
                )
                if (attempt < maxTry) {
                    onLog("WARN", "[${profile.name}] ⚠️ API #$attempt error (${dur}ms), coba #${attempt + 1}/$maxTry...")
                }
            }
        }
        onLog("ERR", "[${profile.name}] ❌ Full API gagal setelah ${maxTry}x ($lastFailDetail)")
        return ShootResult(false, "failed", lastFailDetail)
    }

    private suspend fun shootSpamBurstPhase(
        uploadedItems: List<DriveUploadItem>,
        photoEntryId: String?,
        fillState: FormFillState,
        headlessCtx: HeadlessFormContext,
        profile: BrowserProfile,
        cookieHeader: String,
        row: CsvRowEntity,
        totalRows: Int,
        spamMax: Int,
        intervalMinMs: Int,
        intervalMaxMs: Int,
        shouldContinue: () -> Boolean,
        onStatusUpdate: (String, String) -> Unit,
        onLog: (String, String) -> Unit
    ): ShootResult {
        val activeCalls = Collections.newSetFromMap(ConcurrentHashMap<Call, Boolean>())
        val terminal = AtomicReference<ShootResult?>(null)
        val terminalDeferred = CompletableDeferred<ShootResult>()
        val staleSynced = AtomicBoolean(false)
        val lock = Any()
        var lastFailDetail = "unknown"

        val safeMinMs = minOf(intervalMinMs.coerceAtLeast(0), intervalMaxMs.coerceAtLeast(0))
        val safeMaxMs = maxOf(intervalMinMs.coerceAtLeast(0), intervalMaxMs.coerceAtLeast(0))
        val intervalSummary = if (safeMinMs == safeMaxMs) "${safeMinMs}ms" else "${safeMinMs}-${safeMaxMs}ms"

        fun abortAllActive() {
            activeCalls.toList().forEach { call -> runCatching { call.cancel() } }
            activeCalls.clear()
        }

        fun triggerTerminal(res: ShootResult) {
            if (terminal.compareAndSet(null, res)) {
                abortAllActive()
                terminalDeferred.complete(res)
            }
        }

        val jobs = mutableListOf<Job>()
        val burstScope = CoroutineScope(Dispatchers.IO)

        for (attempt in 1..spamMax) {
            if (terminal.get() != null) break
            if (!shouldContinue()) {
                triggerTerminal(ShootResult(true, "stopped", "Dihentikan oleh user."))
                break
            }

            val nextDelayMs = if (attempt < spamMax) {
                if (safeMaxMs > safeMinMs) kotlin.random.Random.nextInt(safeMinMs, safeMaxMs + 1) else safeMinMs
            } else {
                0
            }

            val job = burstScope.launch {
                if (terminal.get() != null) return@launch
                val payload = synchronized(lock) {
                    buildFormApiPayload(uploadedItems, photoEntryId, fillState, headlessCtx)
                }
                onStatusUpdate("SPAM #$attempt/$spamMax", "Ngengkel ($intervalSummary)")
                onLog(
                    "WA",
                    "[${profile.name}] 🔥 [ULTI] Tembakan Ke: #$attempt/$spamMax (jeda ${if (attempt < spamMax) "${nextDelayMs}ms" else "akhir"} | set $intervalSummary)..."
                )

                val req = Request.Builder()
                    .url(payload.postUrl)
                    .post(payload.encodedBody.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                    .header("User-Agent", profile.resolveUserAgent())
                    .header("Origin", "https://docs.google.com")
                    .header("Referer", headlessCtx.formUrl)
                    .apply { if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader) }
                    .build()

                val call = httpClient.newCall(req)
                activeCalls.add(call)
                val t0 = System.currentTimeMillis()

                try {
                    call.execute().use { res ->
                        if (terminal.get() != null) return@launch
                        val dur = System.currentTimeMillis() - t0
                        val respText = res.body?.string().orEmpty()
                        val finalUrl = res.request.url.toString()
                        val chk = verifyApiResponseDom(respText, res.code, finalUrl)

                        recordReport(
                            profile, row, totalRows, "full_api_submit_spam", attempt, spamMax, dur,
                            payload.postUrl, finalUrl, res.code, res.message,
                            chk.kind == "success", chk.kind,
                            if (chk.kind == "success") chk.matchedText.ifBlank { "Spam Submit API sukses" } else chk.detail,
                            payload.hasTok, payload.hasTag, payload.sentKeys, formatHeaders(res), respText
                        )

                        if (chk.kind == "success") {
                            onLog("OK", "[${profile.name}] ✅ BOOM! Pembantaian Sukses pada tembakan #$attempt (${dur}ms: \"${chk.matchedText}\")")
                            triggerTerminal(ShootResult(true, "success", chk.matchedText.ifBlank { "Berhasil dicatat!" }))
                            return@launch
                        }
                        if (chk.kind == "closed") {
                            onLog("ERR", "[${profile.name}] 🛑 [SPAM] Pendaftaran ditutup/penuh pada tembakan #$attempt (${chk.detail}).")
                            triggerTerminal(ShootResult(true, "closed", chk.detail))
                            return@launch
                        }

                        lastFailDetail = "${chk.kind}: ${chk.detail.ifBlank { "HTTP ${res.code}" }}"
                        synchronized(lock) {
                            refreshHeadlessTokensFromHtml(headlessCtx, respText)
                        }
                        if (chk.staleDraft && staleSynced.compareAndSet(false, true)) {
                            syncStaleDraftForHeadless(
                                headlessCtx, payload.postUrl, payload.token, payload.fbzx,
                                uploadedItems, photoEntryId, fillState, profile, cookieHeader, row, totalRows, onLog
                            )
                        }
                    }
                } catch (e: Exception) {
                    if (terminal.get() != null) return@launch
                    val dur = System.currentTimeMillis() - t0
                    val detail = e.message ?: "Network error"
                    lastFailDetail = detail
                    recordReport(
                        profile, row, totalRows, "full_api_submit_spam", attempt, spamMax, dur,
                        payload.postUrl, payload.postUrl, 0, "network", false, "network",
                        detail, payload.hasTok, payload.hasTag, payload.sentKeys, "", ""
                    )
                } finally {
                    activeCalls.remove(call)
                }
            }
            jobs.add(job)
            if (jobs.size > 64) {
                jobs.removeAll { !it.isActive }
            }

            if (attempt < spamMax && nextDelayMs > 0 && terminal.get() == null) {
                var remainingMs = nextDelayMs.toLong()
                while (remainingMs > 0L && terminal.get() == null && shouldContinue()) {
                    val step = minOf(25L, remainingMs)
                    delay(step)
                    remainingMs -= step
                }
            }
        }

        if (terminal.get() == null) {
            onLog("INFO", "[${profile.name}] ⏳ [SPAM] ${spamMax}x tembakan dilepas, menunggu sisa respon...")
            while (jobs.any { it.isActive } && terminal.get() == null) {
                if (!shouldContinue()) {
                    triggerTerminal(ShootResult(true, "stopped", "Dihentikan oleh user."))
                    break
                }
                delay(50)
            }
        }

        burstScope.cancel()
        return terminal.get() ?: ShootResult(false, "failed", lastFailDetail)
    }

    private fun hasFormClosedElement(doc: Document): Boolean {
        val phrases = listOf("try contacting the owner", "coba hubungi pemilik formulir")
        if (doc.select(".UatU5d").any { n ->
                val t = n.text().replace(Regex("\\s+"), " ").trim().lowercase()
                phrases.any { t.contains(it) }
            }
        ) return true
        if (doc.selectFirst("form#mG61Hd, form[action*=formResponse]") == null) {
            val msg = doc.select(".vHW8K, .cBGGJd, .m7w29c, .freebirdFormviewerViewResponseConfirmationMessage")
                .text().replace(Regex("\\s+"), " ").trim()
            if (msg.isNotEmpty() && CLOSED_OR_FULL_REGEX.containsMatchIn(msg)) return true
        }
        return false
    }

    private fun hasSuccessConfirmationElement(doc: Document): Boolean {
        if (doc.selectFirst("form#mG61Hd, form[action*=formResponse]") != null) return false
        return doc.select(".vHW8K, .freebirdFormviewerViewResponseConfirmationMessage").any { n ->
            SUCCESS_REGEX.containsMatchIn(n.text().replace(Regex("\\s+"), " ").trim())
        }
    }

    private fun formatHeaders(res: okhttp3.Response): String {
        return res.headers.toMultimap().entries.joinToString("\n") { (k, v) ->
            "$k: ${v.joinToString(", ")}"
        }
    }

    private suspend fun recordReport(
        profile: BrowserProfile,
        row: CsvRowEntity,
        totalRows: Int,
        phase: String,
        attempt: Int,
        maxAttempts: Int,
        durationMs: Long?,
        requestUrl: String,
        finalUrl: String,
        statusCode: Int,
        statusText: String,
        isSuccess: Boolean,
        kind: String,
        detail: String,
        hasTok: Boolean,
        hasTag: Boolean,
        sentKeys: List<String>,
        responseHeaders: String,
        responseBody: String
    ) {
        val safeBody = if (responseBody.length > 120_000) {
            responseBody.take(120_000) + "\n...[dipotong, total ${responseBody.length} chars]"
        } else {
            responseBody
        }
        repository.insertReport(
            ApiReportEntity(
                profileId = profile.id,
                profileName = profile.name,
                rowNumber = row.rowIndex + 1,
                totalRows = totalRows,
                email = row.email,
                nama = row.nama,
                nomor = row.nomor,
                phase = phase,
                attempt = attempt,
                maxAttempts = maxAttempts,
                durationMs = durationMs,
                requestUrl = requestUrl,
                finalUrl = finalUrl,
                statusCode = statusCode,
                statusText = statusText,
                outcome = if (isSuccess) "SUKSES" else "GAGAL",
                kind = kind,
                detail = detail,
                hasTok = hasTok,
                hasTag = hasTag,
                sentKeys = sentKeys.joinToString(", "),
                responseHeaders = responseHeaders,
                responseBody = safeBody
            )
        )
    }
}
