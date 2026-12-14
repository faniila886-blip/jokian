package com.example.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class CompressedPhoto(
    val bytes: ByteArray,
    val base64: String,
    val mime: String,
    val fromCache: Boolean = false
)

class PhotoCompressor(private val httpClient: OkHttpClient) {

    companion object {
        private const val COMPRESS_THRESHOLD_BYTES = 5 * 1024
        private const val TARGET_MIN_BYTES = 3 * 1024
        private const val TARGET_MAX_BYTES = 5 * 1024
        private val MAX_DIM_STEPS = intArrayOf(340, 260, 200, 150, 110, 80)
    }

    private val prewarmCache = ConcurrentHashMap<String, CompressedPhoto>()

    fun clearCache() {
        prewarmCache.clear()
    }

    fun getCachedStatus(source: String): CompressedPhoto? = prewarmCache[source.trim()]

    fun extractDriveId(raw: String): String? {
        val str = raw.trim()
        if (str.isEmpty()) return null
        if (Regex("^[a-zA-Z0-9_-]{15,}$").matches(str)) return str
        val pathMatch = Regex("/d/([a-zA-Z0-9_-]+)").find(str)?.groupValues?.get(1)
        val queryMatch = Regex("[?&]id=([a-zA-Z0-9_-]+)").find(str)?.groupValues?.get(1)
        return pathMatch ?: queryMatch
    }

    fun buildDirectDriveUrls(rawValue: String): List<String> {
        val clean = rawValue.trim()
        val id = extractDriveId(clean)
        return if (id != null) {
            listOf(
                "https://lh3.googleusercontent.com/d/$id",
                "https://drive.google.com/uc?export=download&id=$id",
                "https://drive.google.com/uc?export=view&id=$id"
            )
        } else {
            listOf(clean)
        }
    }

    fun prewarmForSource(
        rawSource: String,
        cookieHeader: String,
        compressEnabled: Boolean,
        onLog: (String) -> Unit
    ): CompressedPhoto? {
        val clean = rawSource.trim()
        if (clean.isEmpty()) return null
        prewarmCache[clean]?.let { return it }

        onLog("Pre-warm & kompres foto untuk sumber: $clean")
        val downloaded = downloadAndCompress(clean, cookieHeader, compressEnabled, onLog)
        if (downloaded != null) {
            prewarmCache[clean] = downloaded
            onLog("Pre-cache foto tersimpan (${String.format("%.2f", downloaded.bytes.size / 1024.0)} KB)")
        }
        return downloaded
    }

    fun getOrDownload(
        rawSource: String,
        cookieHeader: String,
        compressEnabled: Boolean,
        onLog: (String) -> Unit
    ): CompressedPhoto? {
        val clean = rawSource.trim()
        if (clean.isEmpty()) return null
        prewarmCache[clean]?.let { cached ->
            onLog("Foto diambil dari pre-cache (${String.format("%.2f", cached.bytes.size / 1024.0)} KB)")
            return cached.copy(fromCache = true)
        }
        onLog("Mendownload foto langsung dari sumber: $clean")
        val result = downloadAndCompress(clean, cookieHeader, compressEnabled, onLog)
        if (result != null) {
            prewarmCache[clean] = result
        } else {
            onLog("Gagal mendownload foto dari semua URL sumber: $clean")
        }
        return result
    }

    private fun downloadAndCompress(
        cleanSource: String,
        cookieHeader: String,
        compressEnabled: Boolean,
        onLog: (String) -> Unit
    ): CompressedPhoto? {
        for (url in buildDirectDriveUrls(cleanSource)) {
            val raw = fetchBytes(url, cookieHeader) ?: continue
            if (raw.first.isNotEmpty()) {
                return if (compressEnabled) {
                    compressIfNeeded(raw.first, raw.second, onLog)
                } else {
                    CompressedPhoto(
                        bytes = raw.first,
                        base64 = Base64.encodeToString(raw.first, Base64.NO_WRAP),
                        mime = raw.second
                    )
                }
            }
        }
        return null
    }

    private fun fetchBytes(url: String, cookieHeader: String): Pair<ByteArray, String>? {
        val attempts = if (cookieHeader.isNotBlank()) listOf("", cookieHeader) else listOf("")
        for (ck in attempts) {
            try {
                val reqBuilder = Request.Builder().url(url).get()
                if (ck.isNotBlank()) reqBuilder.header("Cookie", ck)
                httpClient.newCall(reqBuilder.build()).execute().use { res ->
                    if (res.isSuccessful) {
                        val ct = res.header("Content-Type")?.lowercase().orEmpty()
                        if (!ct.contains("text/html")) {
                            val bytes = res.body?.bytes()
                            if (bytes != null && bytes.isNotEmpty()) {
                                val mime = if (ct.startsWith("image/")) {
                                    ct.substringBefore(";").trim()
                                } else {
                                    "image/jpeg"
                                }
                                return bytes to mime
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun compressIfNeeded(
        rawBytes: ByteArray,
        mime: String,
        onLog: (String) -> Unit
    ): CompressedPhoto {
        if (rawBytes.size <= COMPRESS_THRESHOLD_BYTES) {
            return CompressedPhoto(
                bytes = rawBytes,
                base64 = Base64.encodeToString(rawBytes, Base64.NO_WRAP),
                mime = mime
            )
        }

        val bitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
            ?: return CompressedPhoto(
                bytes = rawBytes,
                base64 = Base64.encodeToString(rawBytes, Base64.NO_WRAP),
                mime = mime
            )

        val natW = max(1, bitmap.width)
        val natH = max(1, bitmap.height)

        data class Candidate(
            val bytes: ByteArray,
            val width: Int,
            val height: Int,
            val quality: Int
        )

        fun encodeAt(maxDim: Int, quality: Int): Candidate {
            var w = natW
            var h = natH
            if (w > maxDim || h > maxDim) {
                val scale = min(maxDim.toFloat() / w, maxDim.toFloat() / h)
                w = max(1, (w * scale).roundToInt())
                h = max(1, (h * scale).roundToInt())
            }
            val scaled = if (w != natW || h != natH) {
                Bitmap.createScaledBitmap(bitmap, w, h, true)
            } else {
                bitmap
            }
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (scaled !== bitmap) scaled.recycle()
            return Candidate(out.toByteArray(), w, h, quality)
        }

        var bestUnderMax: Candidate? = null
        var smallestOverall: Candidate? = null

        for (maxDim in MAX_DIM_STEPS) {
            var lo = 8
            var hi = 85
            for (iter in 0 until 6) {
                val q = (lo + hi) / 2
                val cand = encodeAt(maxDim, q)
                if (smallestOverall == null || cand.bytes.size < smallestOverall.bytes.size) {
                    smallestOverall = cand
                }
                if (cand.bytes.size <= TARGET_MAX_BYTES) {
                    if (bestUnderMax == null || cand.bytes.size > bestUnderMax.bytes.size) {
                        bestUnderMax = cand
                    }
                    lo = q + 1
                } else {
                    hi = q - 1
                }
                if (cand.bytes.size in TARGET_MIN_BYTES..TARGET_MAX_BYTES) break
            }
            if (bestUnderMax != null && (bestUnderMax.bytes.size >= TARGET_MIN_BYTES || bestUnderMax.quality >= 72)) {
                break
            }
        }

        bitmap.recycle()
        val picked = bestUnderMax ?: smallestOverall
        return if (picked != null && picked.bytes.isNotEmpty() && picked.bytes.size < rawBytes.size) {
            onLog(
                "Kompres foto sukses: ${String.format("%.1f", rawBytes.size / 1024.0)} KB -> " +
                    "${String.format("%.2f", picked.bytes.size / 1024.0)} KB (${picked.width}x${picked.height}, q=${picked.quality})"
            )
            CompressedPhoto(
                bytes = picked.bytes,
                base64 = Base64.encodeToString(picked.bytes, Base64.NO_WRAP),
                mime = "image/jpeg"
            )
        } else {
            CompressedPhoto(
                bytes = rawBytes,
                base64 = Base64.encodeToString(rawBytes, Base64.NO_WRAP),
                mime = mime
            )
        }
    }
}
