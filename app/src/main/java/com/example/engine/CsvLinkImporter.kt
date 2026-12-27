package com.example.engine

import com.example.data.model.UserAgentPreset
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.io.ByteArrayOutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class RemoteCsvKind { FOLDER, DRIVE_FILE, SHEET, DIRECT }

data class RemoteCsvItem(
    val id: String,
    val name: String,
    val displayName: String,
    val kind: RemoteCsvKind,
    val resourceKey: String = "",
    val gid: String = "",
    val modifiedText: String = "",
    val url: String = "",
    val nameFromUrlFallback: Boolean = false
)

data class RemoteCsvInspectResult(
    val isFolder: Boolean,
    val normalizedUrl: String,
    val folderName: String,
    val skippedCount: Int,
    val files: List<RemoteCsvItem>
)

data class DownloadedCsvFile(
    val fileName: String,
    val text: String
)

enum class CsvLinkAuthMode { AUTO, PUBLIC, PROFILE }

enum class RemoteLinkTarget { CSV, ACCOUNT }

object CsvLinkImporter {

    private const val MAX_CSV_BYTES = 10 * 1024 * 1024 // 10 MB
    private const val MAX_HTML_BYTES = 4 * 1024 * 1024 // 4 MB
    private const val MAX_REDIRECTS = 8
    private const val SHEET_MIME = "application/vnd.google-apps.spreadsheet"
    private const val FOLDER_MIME = "application/vnd.google-apps.folder"

    private val csvMimeTypes = setOf(
        "text/csv",
        "text/comma-separated-values",
        "application/csv",
        "application/excel",
        "application/vnd.ms-excel",
        "application/vnd.msexcel",
        "text/tab-separated-values",
        "text/plain"
    )

    private val accountMimeTypes = setOf(
        "application/json",
        "text/json",
        "text/plain"
    )

    private val desktopUa = UserAgentPreset.CHROME_DESKTOP.userAgent

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    private data class FetchResult(
        val ok: Boolean,
        val status: Int,
        val finalUrl: String,
        val contentType: String,
        val contentDisposition: String,
        val text: String,
        val redirectedToLogin: Boolean
    )

    private data class ClassifiedUrl(
        val kind: RemoteCsvKind,
        val id: String = "",
        val gid: String = "",
        val resourceKey: String = "",
        val url: String = "",
        val normalizedUrl: String
    )

    fun isGoogleHost(url: HttpUrl?): Boolean {
        val host = url?.host?.lowercase(Locale.US) ?: return false
        return host == "google.com" || host.endsWith(".google.com") || host.endsWith(".googleusercontent.com")
    }

    private fun isLoginHost(url: HttpUrl?): Boolean {
        val host = url?.host?.lowercase(Locale.US) ?: return false
        return host == "accounts.google.com" ||
            (host == "drive.google.com" && url.encodedPath.lowercase(Locale.US).contains("servicelogin"))
    }

    fun looksLikeFolderUrl(raw: String): Boolean {
        val trimmed = raw.trim().lowercase(Locale.US)
        return trimmed.contains("drive.google.com") &&
            (trimmed.contains("/folders/") || trimmed.contains("embeddedfolderview") || trimmed.contains("folderview"))
    }

    fun normalizeInputUrl(raw: String): HttpUrl? {
        var str = raw.trim()
        if (str.isEmpty()) return null
        if (Regex("^(drive|docs|sheets)\\.google\\.com/", RegexOption.IGNORE_CASE).containsMatchIn(str) ||
            Regex("^(www\\.)?(dropbox\\.com|github\\.com|raw\\.githubusercontent\\.com)/", RegexOption.IGNORE_CASE).containsMatchIn(str)
        ) {
            str = "https://$str"
        }
        val parsed = str.toHttpUrlOrNull() ?: return null
        return if (parsed.scheme == "https" || parsed.scheme == "http") parsed else null
    }

    private fun sanitizeFileName(rawName: String?, fallback: String = "import.csv"): String {
        var name = (rawName ?: "")
            .replace(Regex("[\\r\\n\\t\\u0000-\\u001F]"), " ")
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .trim()
        if (name.isEmpty() || name == "." || name == "..") name = fallback
        if (name.length > 120) {
            val extIdx = name.lastIndexOf('.')
            val ext = if (extIdx > 0 && name.length - extIdx <= 8) name.substring(extIdx) else ""
            name = name.substring(0, 120 - ext.length).trim() + ext
        }
        return name
    }

    private fun ensureCsvExtension(name: String?, isSheet: Boolean): String {
        val clean = sanitizeFileName(name, if (isSheet) "spreadsheet.csv" else "import.csv")
        val low = clean.lowercase(Locale.US)
        if (low.endsWith(".csv") || low.endsWith(".tsv") || low.endsWith(".txt")) return clean
        return "$clean.csv"
    }

    private fun ensureAccountExtension(name: String?): String {
        val clean = sanitizeFileName(name, "akun.json")
        val low = clean.lowercase(Locale.US)
        if (low.endsWith(".json") || low.endsWith(".txt")) return clean
        return "$clean.json"
    }

    private fun isSupportedCsvFileName(name: String): Boolean {
        val low = name.trim().lowercase(Locale.US)
        return low.endsWith(".csv") || low.endsWith(".tsv") || low.endsWith(".txt")
    }

    private fun isSupportedAccountFileName(name: String): Boolean {
        val low = name.trim().lowercase(Locale.US)
        return low.endsWith(".json") || low.endsWith(".txt")
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun urlDecodeSafe(value: String): String = runCatching {
        URLDecoder.decode(value, "UTF-8")
    }.getOrDefault(value)

    private fun parseContentDispositionFilename(header: String): String? {
        if (header.isBlank()) return null
        val starMatch = Regex("filename\\*\\s*=\\s*(?:UTF-8''|utf-8'')([^;\\r\\n]+)", RegexOption.IGNORE_CASE)
            .find(header)?.groupValues?.getOrNull(1)
        if (!starMatch.isNullOrBlank()) {
            return urlDecodeSafe(starMatch.trim().trim('"'))
        }
        val quotedMatch = Regex("filename\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
            .find(header)?.groupValues?.getOrNull(1)
        if (!quotedMatch.isNullOrBlank()) return quotedMatch.trim()
        val plainMatch = Regex("filename\\s*=\\s*([^;\\r\\n]+)", RegexOption.IGNORE_CASE)
            .find(header)?.groupValues?.getOrNull(1)
        if (!plainMatch.isNullOrBlank()) return plainMatch.trim().trim('"')
        return null
    }

    private fun extractUrlBasename(urlStr: String): String? {
        val parsed = urlStr.toHttpUrlOrNull() ?: return null
        val segs = parsed.pathSegments.filter { it.isNotBlank() }
        if (segs.isEmpty()) return null
        val last = urlDecodeSafe(segs.last())
        if (last.lowercase(Locale.US) in setOf("download", "uc", "export", "view", "edit")) return null
        return last
    }

    private fun classifyUrl(rawUrl: String, target: RemoteLinkTarget = RemoteLinkTarget.CSV): ClassifiedUrl {
        val u = normalizeInputUrl(rawUrl)
            ?: throw IllegalArgumentException(
                if (target == RemoteLinkTarget.ACCOUNT) {
                    "URL tidak valid. Masukkan link http:// atau https:// (folder/file Google Drive atau link .json akun langsung)."
                } else {
                    "URL tidak valid. Masukkan link http:// atau https:// (folder/file Google Drive, Google Sheets, atau link .csv langsung)."
                }
            )
        val normalized = u.toString()
        val host = u.host.lowercase(Locale.US)
        val path = u.encodedPath
        val resourceKey = u.queryParameter("resourcekey").orEmpty()

        // Google Drive folder
        if (host == "drive.google.com") {
            val folderMatch = Regex("/(?:drive/)?(?:(?:u/\\d+|mobile)/)*folders/([a-zA-Z0-9_-]{10,})")
                .find(path)?.groupValues?.getOrNull(1)
            if (!folderMatch.isNullOrBlank()) {
                val rkPart = if (resourceKey.isNotBlank()) "?resourcekey=${urlEncode(resourceKey)}" else ""
                return ClassifiedUrl(
                    kind = RemoteCsvKind.FOLDER,
                    id = folderMatch,
                    resourceKey = resourceKey,
                    normalizedUrl = "https://drive.google.com/drive/folders/$folderMatch$rkPart"
                )
            }
            if (path == "/embeddedfolderview" || path == "/folderview") {
                val qId = u.queryParameter("id").orEmpty()
                if (Regex("^[a-zA-Z0-9_-]{10,}$").matches(qId)) {
                    val rkPart = if (resourceKey.isNotBlank()) "?resourcekey=${urlEncode(resourceKey)}" else ""
                    return ClassifiedUrl(
                        kind = RemoteCsvKind.FOLDER,
                        id = qId,
                        resourceKey = resourceKey,
                        normalizedUrl = "https://drive.google.com/drive/folders/$qId$rkPart"
                    )
                }
            }
        }

        // Google Sheets
        if (host == "docs.google.com" || host == "sheets.google.com") {
            val sheetMatch = Regex("/spreadsheets/(?:u/\\d+/)?d/([a-zA-Z0-9_-]{10,})")
                .find(path)?.groupValues?.getOrNull(1)
            if (!sheetMatch.isNullOrBlank()) {
                val hashGid = Regex("gid=(\\d+)").find(u.fragment.orEmpty())?.groupValues?.getOrNull(1).orEmpty()
                val gid = u.queryParameter("gid").orEmpty().ifBlank { hashGid }
                return ClassifiedUrl(
                    kind = RemoteCsvKind.SHEET,
                    id = sheetMatch,
                    gid = gid,
                    resourceKey = resourceKey,
                    normalizedUrl = normalized
                )
            }
        }

        // Google Drive single file
        if (host == "drive.google.com" || host == "drive.usercontent.google.com") {
            val fileMatch = Regex("/file/(?:u/\\d+/)?d/([a-zA-Z0-9_-]{10,})")
                .find(path)?.groupValues?.getOrNull(1)
            if (!fileMatch.isNullOrBlank()) {
                return ClassifiedUrl(
                    kind = RemoteCsvKind.DRIVE_FILE,
                    id = fileMatch,
                    resourceKey = resourceKey,
                    normalizedUrl = normalized
                )
            }
            val qId = u.queryParameter("id").orEmpty()
            if (Regex("^[a-zA-Z0-9_-]{10,}$").matches(qId)) {
                return ClassifiedUrl(
                    kind = RemoteCsvKind.DRIVE_FILE,
                    id = qId,
                    resourceKey = resourceKey,
                    normalizedUrl = normalized
                )
            }
        }

        // Direct URL (Dropbox & GitHub blob convenience)
        var directUrl = normalized
        if (host == "dropbox.com" || host == "www.dropbox.com") {
            directUrl = u.newBuilder().setQueryParameter("dl", "1").build().toString()
        } else if (host == "github.com") {
            val ghMatch = Regex("^/([^/]+)/([^/]+)/blob/(.+)$").find(path)
            if (ghMatch != null) {
                directUrl = "https://raw.githubusercontent.com/${ghMatch.groupValues[1]}/${ghMatch.groupValues[2]}/${ghMatch.groupValues[3]}"
            }
        }

        return ClassifiedUrl(
            kind = RemoteCsvKind.DIRECT,
            url = directUrl,
            normalizedUrl = normalized
        )
    }

    private fun readBodyCapped(body: okhttp3.ResponseBody?, maxBytes: Int): String {
        if (body == null) return ""
        val declaredLen = body.contentLength()
        if (declaredLen > maxBytes) {
            throw IllegalStateException("Ukuran file terlalu besar (>${maxBytes / (1024 * 1024)} MB).")
        }
        val out = ByteArrayOutputStream()
        body.byteStream().use { input ->
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    throw IllegalStateException("Ukuran file terlalu besar (>${maxBytes / (1024 * 1024)} MB).")
                }
                out.write(buf, 0, read)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun fetchWithGoogleCookies(startUrl: String, cookieHeader: String, maxBytes: Int): FetchResult {
        var currentUrl = startUrl.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("URL tidak valid.")

        for (hop in 0 until MAX_REDIRECTS) {
            val reqBuilder = Request.Builder()
                .url(currentUrl)
                .get()
                .header("User-Agent", desktopUa)
                .header("Accept-Language", "id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7")
            if (cookieHeader.isNotBlank() && isGoogleHost(currentUrl)) {
                reqBuilder.header("Cookie", cookieHeader)
            }

            client.newCall(reqBuilder.build()).execute().use { res ->
                if (res.code in 300..399) {
                    val loc = res.header("Location")
                    if (loc.isNullOrBlank()) {
                        return FetchResult(
                            ok = false,
                            status = res.code,
                            finalUrl = currentUrl.toString(),
                            contentType = "",
                            contentDisposition = "",
                            text = "",
                            redirectedToLogin = isLoginHost(currentUrl)
                        )
                    }
                    val nextUrl = currentUrl.resolve(loc)
                        ?: throw IllegalStateException("Redirect URL tidak valid.")
                    if (nextUrl.scheme != "https" && nextUrl.scheme != "http") {
                        throw IllegalStateException("Skema redirect URL tidak didukung.")
                    }
                    if (isLoginHost(nextUrl) && cookieHeader.isBlank()) {
                        return FetchResult(
                            ok = false,
                            status = res.code,
                            finalUrl = nextUrl.toString(),
                            contentType = "text/html",
                            contentDisposition = "",
                            text = "",
                            redirectedToLogin = true
                        )
                    }
                    currentUrl = nextUrl
                    return@use
                }

                val contentType = res.header("Content-Type").orEmpty().lowercase(Locale.US)
                val contentDisposition = res.header("Content-Disposition").orEmpty()
                val text = readBodyCapped(res.body, maxBytes)
                return FetchResult(
                    ok = res.isSuccessful,
                    status = res.code,
                    finalUrl = currentUrl.toString(),
                    contentType = contentType,
                    contentDisposition = contentDisposition,
                    text = text,
                    redirectedToLogin = isLoginHost(currentUrl)
                )
            }
        }
        throw IllegalStateException("Terlalu banyak redirect saat mengakses URL.")
    }

    private fun looksLikeHtml(contentType: String, text: String): Boolean {
        if (contentType.contains("text/html") || contentType.contains("application/xhtml")) return true
        val head = text.removePrefix("\uFEFF").trimStart().take(120).lowercase(Locale.US)
        return head.startsWith("<!doctype html") || head.startsWith("<html")
    }

    private fun isGoogleAccessBlocked(res: FetchResult): Boolean {
        if (res.redirectedToLogin || res.status == 401 || res.status == 403) return true
        if (!looksLikeHtml(res.contentType, res.text)) return false
        val low = res.text.take(20_000).lowercase(Locale.US)
        return low.contains("accounts.google.com/servicelogin") ||
            low.contains("accounts.google.com/v3/signin") ||
            low.contains("id=\"identifierid\"") ||
            low.contains("name=\"identifier\"") ||
            low.contains("you need access") ||
            low.contains("anda perlu akses") ||
            low.contains("minta akses") ||
            low.contains("request access") ||
            low.contains("sign in to continue to google drive") ||
            low.contains("login untuk melanjutkan ke google drive")
    }

    private fun buildCookieAttempts(cookieHeader: String, authMode: CsvLinkAuthMode): List<String> {
        val clean = cookieHeader.trim()
        return when (authMode) {
            CsvLinkAuthMode.PUBLIC -> listOf("")
            CsvLinkAuthMode.PROFILE -> if (clean.isNotEmpty()) listOf(clean) else listOf("")
            CsvLinkAuthMode.AUTO -> if (clean.isNotEmpty()) listOf("", clean) else listOf("")
        }
    }

    private data class ParsedFolder(
        val folderName: String,
        val items: List<RemoteCsvItem>,
        val skippedCount: Int
    )

    private fun parseEmbeddedFolderHtml(html: String, target: RemoteLinkTarget): ParsedFolder {
        val doc = Jsoup.parse(html)
        val rawTitle = doc.title().trim()
        val folderName = rawTitle.replace(Regex("\\s*[-–|]\\s*Google Drive$", RegexOption.IGNORE_CASE), "").trim()

        val seen = LinkedHashSet<String>()
        val items = mutableListOf<RemoteCsvItem>()
        var skippedCount = 0

        for (entry in doc.select(".flip-entry")) {
            val linkEl = entry.selectFirst("a[href]")
            val href = linkEl?.attr("href").orEmpty().trim()
            val entryIdAttr = entry.attr("id").trim()
            val title = (entry.selectFirst(".flip-entry-title")?.text() ?: linkEl?.text()).orEmpty().trim()
            val modifiedText = entry.selectFirst(".flip-entry-last-modified")?.text().orEmpty().trim()
            if (title.isEmpty()) continue

            val lowHref = href.lowercase(Locale.US)
            if (lowHref.contains("/folders/") || lowHref.contains("folderview")) continue

            var kind = RemoteCsvKind.DRIVE_FILE
            var fileId = ""
            var gid = ""

            if (lowHref.contains("/spreadsheets/d/")) {
                kind = RemoteCsvKind.SHEET
                fileId = Regex("/spreadsheets/(?:u/\\d+/)?d/([a-zA-Z0-9_-]{10,})")
                    .find(href)?.groupValues?.getOrNull(1).orEmpty()
                gid = Regex("[?&#]gid=(\\d+)").find(href)?.groupValues?.getOrNull(1).orEmpty()
            } else {
                fileId = Regex("/file/(?:u/\\d+/)?d/([a-zA-Z0-9_-]{10,})").find(href)?.groupValues?.getOrNull(1)
                    ?: Regex("[?&]id=([a-zA-Z0-9_-]{10,})").find(href)?.groupValues?.getOrNull(1)
                    ?: Regex("^entry-([a-zA-Z0-9_-]{10,})$").find(entryIdAttr)?.groupValues?.getOrNull(1)
                    ?: ""
            }

            val resourceKey = Regex("[?&]resourcekey=([^&#]+)", RegexOption.IGNORE_CASE)
                .find(href)?.groupValues?.getOrNull(1)?.let { urlDecodeSafe(it) }.orEmpty()

            if (fileId.isEmpty() || !seen.add(fileId)) continue

            val supported = when (target) {
                RemoteLinkTarget.CSV -> kind == RemoteCsvKind.SHEET || isSupportedCsvFileName(title)
                RemoteLinkTarget.ACCOUNT -> kind == RemoteCsvKind.DRIVE_FILE && isSupportedAccountFileName(title)
            }

            if (supported) {
                val resolvedName = when (target) {
                    RemoteLinkTarget.CSV -> ensureCsvExtension(title, kind == RemoteCsvKind.SHEET)
                    RemoteLinkTarget.ACCOUNT -> ensureAccountExtension(title)
                }
                items.add(
                    RemoteCsvItem(
                        id = fileId,
                        name = resolvedName,
                        displayName = title,
                        kind = kind,
                        resourceKey = resourceKey,
                        gid = gid,
                        modifiedText = modifiedText,
                        url = href
                    )
                )
            } else {
                skippedCount++
            }
        }
        return ParsedFolder(folderName, items, skippedCount)
    }

    private fun parseFullFolderFallbackHtml(html: String, target: RemoteLinkTarget): ParsedFolder {
        val doc = Jsoup.parse(html)
        val rawTitle = doc.title().trim()
        val folderName = rawTitle.replace(Regex("\\s*[-–|]\\s*Google Drive$", RegexOption.IGNORE_CASE), "").trim()

        val decoded = html
            .replace(Regex("\\\\x22", RegexOption.IGNORE_CASE), "\"")
            .replace(Regex("\\\\x5b", RegexOption.IGNORE_CASE), "[")
            .replace(Regex("\\\\x5d", RegexOption.IGNORE_CASE), "]")
            .replace(Regex("\\\\x27", RegexOption.IGNORE_CASE), "'")
            .replace(Regex("\\\\x3d", RegexOption.IGNORE_CASE), "=")
            .replace("\\/", "/")

        val seen = LinkedHashSet<String>()
        val items = mutableListOf<RemoteCsvItem>()
        var skippedCount = 0

        val regex = Regex("\\[\"([a-zA-Z0-9_-]{15,})\"\\s*,\\s*\\[\"[a-zA-Z0-9_-]{10,}\"\\]\\s*,\\s*\"([^\"\\\\]{1,200})\"\\s*,\\s*\"([^\"\\\\]{1,120})\"")
        for (m in regex.findAll(decoded)) {
            val fileId = m.groupValues[1]
            val title = m.groupValues[2].trim()
            val mime = m.groupValues[3].trim().lowercase(Locale.US)
            if (title.isEmpty() || mime == FOLDER_MIME || !seen.add(fileId)) continue

            when (target) {
                RemoteLinkTarget.CSV -> when {
                    mime == SHEET_MIME -> items.add(
                        RemoteCsvItem(
                            id = fileId,
                            name = ensureCsvExtension(title, true),
                            displayName = title,
                            kind = RemoteCsvKind.SHEET,
                            url = "https://docs.google.com/spreadsheets/d/$fileId/export?format=csv"
                        )
                    )
                    mime in csvMimeTypes || isSupportedCsvFileName(title) -> items.add(
                        RemoteCsvItem(
                            id = fileId,
                            name = ensureCsvExtension(title, false),
                            displayName = title,
                            kind = RemoteCsvKind.DRIVE_FILE,
                            url = "https://drive.google.com/file/d/$fileId/view"
                        )
                    )
                    else -> skippedCount++
                }
                RemoteLinkTarget.ACCOUNT -> when {
                    mime != SHEET_MIME && (mime in accountMimeTypes || isSupportedAccountFileName(title)) -> items.add(
                        RemoteCsvItem(
                            id = fileId,
                            name = ensureAccountExtension(title),
                            displayName = title,
                            kind = RemoteCsvKind.DRIVE_FILE,
                            url = "https://drive.google.com/file/d/$fileId/view"
                        )
                    )
                    else -> skippedCount++
                }
            }
        }
        return ParsedFolder(folderName, items, skippedCount)
    }

    private fun sortNaturally(items: List<RemoteCsvItem>): List<RemoteCsvItem> {
        val chunkRegex = Regex("(\\d+|\\D+)")
        return items.sortedWith { a, b ->
            val partsA = chunkRegex.findAll(a.displayName.lowercase(Locale.US)).map { it.value }.toList()
            val partsB = chunkRegex.findAll(b.displayName.lowercase(Locale.US)).map { it.value }.toList()
            val len = minOf(partsA.size, partsB.size)
            for (i in 0 until len) {
                val pa = partsA[i]
                val pb = partsB[i]
                val na = pa.toLongOrNull()
                val nb = pb.toLongOrNull()
                val cmp = if (na != null && nb != null) na.compareTo(nb) else pa.compareTo(pb)
                if (cmp != 0) return@sortedWith cmp
            }
            partsA.size.compareTo(partsB.size)
        }
    }

    fun inspectAccountSource(
        rawUrl: String,
        cookieHeader: String = "",
        authMode: CsvLinkAuthMode = CsvLinkAuthMode.AUTO
    ): RemoteCsvInspectResult = inspectSource(rawUrl, cookieHeader, authMode, RemoteLinkTarget.ACCOUNT)

    fun inspectSource(
        rawUrl: String,
        cookieHeader: String = "",
        authMode: CsvLinkAuthMode = CsvLinkAuthMode.AUTO,
        target: RemoteLinkTarget = RemoteLinkTarget.CSV
    ): RemoteCsvInspectResult {
        val info = classifyUrl(rawUrl, target)
        if (info.kind != RemoteCsvKind.FOLDER) {
            if (target == RemoteLinkTarget.ACCOUNT && info.kind == RemoteCsvKind.SHEET) {
                throw IllegalArgumentException("Link Google Sheets tidak didukung untuk import akun. Gunakan file .json atau .txt backup akun.")
            }
            val defaultName = when (target) {
                RemoteLinkTarget.CSV -> when (info.kind) {
                    RemoteCsvKind.SHEET -> "sheet_${info.id.take(8)}.csv"
                    RemoteCsvKind.DRIVE_FILE -> "drive_${info.id.take(8)}.csv"
                    else -> ensureCsvExtension(extractUrlBasename(info.url) ?: "import_link.csv", false)
                }
                RemoteLinkTarget.ACCOUNT -> when (info.kind) {
                    RemoteCsvKind.DRIVE_FILE -> "akun_${info.id.take(8)}.json"
                    else -> ensureAccountExtension(extractUrlBasename(info.url) ?: "akun_import.json")
                }
            }
            return RemoteCsvInspectResult(
                isFolder = false,
                normalizedUrl = info.normalizedUrl,
                folderName = "",
                skippedCount = 0,
                files = listOf(
                    RemoteCsvItem(
                        id = info.id.ifBlank { info.url },
                        name = defaultName,
                        displayName = defaultName,
                        kind = info.kind,
                        resourceKey = info.resourceKey,
                        gid = info.gid,
                        url = info.url.ifBlank { info.normalizedUrl },
                        nameFromUrlFallback = true
                    )
                )
            )
        }

        val rkQuery = if (info.resourceKey.isNotBlank()) "&resourcekey=${urlEncode(info.resourceKey)}" else ""
        val embeddedUrl = "https://drive.google.com/embeddedfolderview?id=${urlEncode(info.id)}$rkQuery"
        val fullUrl = "https://drive.google.com/drive/folders/${urlEncode(info.id)}" +
            if (info.resourceKey.isNotBlank()) "?resourcekey=${urlEncode(info.resourceKey)}" else ""

        val attempts = buildCookieAttempts(cookieHeader, authMode)
        var lastAuthBlocked = false
        var lastNotFound = false
        var lastError: Exception? = null
        var bestEmpty: Pair<String, Int>? = null

        for (ck in attempts) {
            try {
                val embRes = fetchWithGoogleCookies(embeddedUrl, ck, MAX_HTML_BYTES)
                if (embRes.status == 404) {
                    lastNotFound = true
                    continue
                }
                if (isGoogleAccessBlocked(embRes)) {
                    lastAuthBlocked = true
                    continue
                }
                if (embRes.ok && embRes.text.isNotEmpty()) {
                    val parsed = parseEmbeddedFolderHtml(embRes.text, target)
                    if (parsed.items.isNotEmpty()) {
                        return RemoteCsvInspectResult(
                            isFolder = true,
                            normalizedUrl = info.normalizedUrl,
                            folderName = parsed.folderName.ifBlank { "Folder Google Drive" },
                            skippedCount = parsed.skippedCount,
                            files = sortNaturally(parsed.items)
                        )
                    }
                    bestEmpty = parsed.folderName.ifBlank { "Folder Google Drive" } to parsed.skippedCount
                }

                val fullRes = fetchWithGoogleCookies(fullUrl, ck, MAX_HTML_BYTES)
                if (fullRes.status == 404) {
                    lastNotFound = true
                    continue
                }
                if (isGoogleAccessBlocked(fullRes)) {
                    lastAuthBlocked = true
                    continue
                }
                if (fullRes.ok && fullRes.text.isNotEmpty()) {
                    val parsedFull = parseFullFolderFallbackHtml(fullRes.text, target)
                    if (parsedFull.items.isNotEmpty()) {
                        return RemoteCsvInspectResult(
                            isFolder = true,
                            normalizedUrl = info.normalizedUrl,
                            folderName = parsedFull.folderName.ifBlank { bestEmpty?.first ?: "Folder Google Drive" },
                            skippedCount = parsedFull.skippedCount,
                            files = sortNaturally(parsedFull.items)
                        )
                    }
                }
            } catch (e: Exception) {
                lastError = e
            }
        }

        if (lastAuthBlocked && bestEmpty == null) {
            throw IllegalStateException(
                "Folder Google Drive terkunci / butuh login. Ubah izin berbagi folder ke 'Siapa saja yang memiliki link' (Pelihat), atau pilih akun Google yang sudah login di aplikasi."
            )
        }
        if (lastNotFound && bestEmpty == null) {
            throw IllegalStateException("Folder Google Drive tidak ditemukan (HTTP 404). Periksa kembali link folder.")
        }
        if (bestEmpty != null) {
            return RemoteCsvInspectResult(
                isFolder = true,
                normalizedUrl = info.normalizedUrl,
                folderName = bestEmpty.first,
                skippedCount = bestEmpty.second,
                files = emptyList()
            )
        }
        throw IllegalStateException(lastError?.message ?: "Gagal membaca isi folder Google Drive.")
    }

    private fun extractDriveConfirmUrl(html: String, baseUrl: String): String? {
        return runCatching {
            val doc = Jsoup.parse(html, baseUrl)
            val form = doc.selectFirst("#download-form, form[action*=download]") ?: return null
            val absAction = form.absUrl("action").ifBlank { return null }
            val builder = absAction.toHttpUrlOrNull()?.newBuilder() ?: return null
            for (input in form.select("input[type=hidden][name]")) {
                val name = input.attr("name")
                val value = input.attr("value")
                if (name.isNotBlank()) builder.setQueryParameter(name, value)
            }
            builder.build().toString()
        }.getOrNull()
    }

    fun downloadAccountItem(
        item: RemoteCsvItem,
        cookieHeader: String = "",
        authMode: CsvLinkAuthMode = CsvLinkAuthMode.AUTO
    ): DownloadedCsvFile = downloadCsvItem(item, cookieHeader, authMode, RemoteLinkTarget.ACCOUNT)

    fun downloadCsvItem(
        item: RemoteCsvItem,
        cookieHeader: String = "",
        authMode: CsvLinkAuthMode = CsvLinkAuthMode.AUTO,
        target: RemoteLinkTarget = RemoteLinkTarget.CSV
    ): DownloadedCsvFile {
        val rk = if (item.resourceKey.isNotBlank()) "&resourcekey=${urlEncode(item.resourceKey)}" else ""
        val candidateUrls = when (item.kind) {
            RemoteCsvKind.DRIVE_FILE -> listOf(
                "https://drive.usercontent.google.com/download?id=${urlEncode(item.id)}&export=download&confirm=t$rk",
                "https://drive.google.com/uc?export=download&confirm=t&id=${urlEncode(item.id)}$rk"
            )
            RemoteCsvKind.SHEET -> {
                val gid = if (item.gid.isNotBlank()) "&gid=${urlEncode(item.gid)}" else ""
                listOf("https://docs.google.com/spreadsheets/d/${urlEncode(item.id)}/export?format=csv$gid")
            }
            else -> listOf(item.url)
        }

        val attempts = buildCookieAttempts(cookieHeader, authMode)
        var lastAuthBlocked = false
        var lastStatus = 0
        var lastError: Exception? = null
        var sawUnexpectedHtml = false

        for (ck in attempts) {
            for (url in candidateUrls) {
                try {
                    var res = fetchWithGoogleCookies(url, ck, MAX_CSV_BYTES)
                    lastStatus = res.status

                    if (res.ok && item.kind == RemoteCsvKind.DRIVE_FILE && looksLikeHtml(res.contentType, res.text)) {
                        val confirmUrl = extractDriveConfirmUrl(res.text, res.finalUrl)
                        if (confirmUrl != null) {
                            res = fetchWithGoogleCookies(confirmUrl, ck, MAX_CSV_BYTES)
                            lastStatus = res.status
                        }
                    }

                    if (isGoogleAccessBlocked(res)) {
                        lastAuthBlocked = true
                        continue
                    }
                    if (!res.ok) continue
                    if (looksLikeHtml(res.contentType, res.text)) {
                        sawUnexpectedHtml = true
                        continue
                    }
                    if (res.text.isBlank()) {
                        throw IllegalStateException("File kosong.")
                    }

                    var resolvedName = item.displayName.ifBlank { item.name }.ifBlank {
                        if (target == RemoteLinkTarget.ACCOUNT) "akun.json" else "import.csv"
                    }
                    if (item.nameFromUrlFallback) {
                        val cdName = parseContentDispositionFilename(res.contentDisposition)
                        val urlName = extractUrlBasename(res.finalUrl)
                        if (!cdName.isNullOrBlank()) resolvedName = cdName
                        else if (!urlName.isNullOrBlank()) resolvedName = urlName
                    }
                    resolvedName = when (target) {
                        RemoteLinkTarget.CSV -> ensureCsvExtension(resolvedName, item.kind == RemoteCsvKind.SHEET)
                        RemoteLinkTarget.ACCOUNT -> ensureAccountExtension(resolvedName)
                    }
                    return DownloadedCsvFile(
                        fileName = resolvedName,
                        text = res.text.removePrefix("\uFEFF")
                    )
                } catch (e: Exception) {
                    lastError = e
                }
            }
        }

        if (lastAuthBlocked) {
            throw IllegalStateException(
                "Butuh akses login Google. Ubah izin berbagi ke 'Siapa saja yang memiliki link' atau pilih akun Google yang sudah login."
            )
        }
        if (lastStatus == 404) {
            throw IllegalStateException("File tidak ditemukan (HTTP 404).")
        }
        if (sawUnexpectedHtml) {
            throw IllegalStateException(
                if (target == RemoteLinkTarget.ACCOUNT) {
                    "Link mengembalikan halaman web (HTML), bukan file JSON backup akun."
                } else {
                    "Link mengembalikan halaman web (HTML), bukan file CSV mentah."
                }
            )
        }
        throw IllegalStateException(lastError?.message ?: "Gagal mengunduh file (HTTP ${if (lastStatus > 0) lastStatus else "ERR"}).")
    }
}
