package com.example.engine

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.data.model.BrowserProfile
import org.json.JSONArray
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

data class ExtractedGoogleCookies(
    val fullCookieHeader: String,
    val cookieMap: Map<String, String>,
    val sapisid: String,
    val sapisid1p: String,
    val sapisid3p: String
) {
    fun hasAuthCookies(): Boolean {
        return sapisid.isNotBlank() || sapisid1p.isNotBlank() || sapisid3p.isNotBlank()
    }
}

object ProfileWebViewHelper {

    private val GOOGLE_COOKIE_DOMAINS = listOf(
        "https://docs.google.com/",
        "https://docs.google.com/forms/u/0/",
        "https://accounts.google.com/",
        "https://www.google.com/",
        "https://drive.google.com/",
        "https://clients6.google.com/"
    )

    @Volatile
    private var multiProfileSupportedCache: Boolean? = null

    private fun <T> runOnMainSync(timeoutMs: Long = 1500L, block: () -> T?): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return runCatching(block).getOrNull()
        }
        var result: T? = null
        val latch = CountDownLatch(1)
        val posted = Handler(Looper.getMainLooper()).post {
            result = runCatching(block).getOrNull()
            latch.countDown()
        }
        if (!posted) return null
        runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
        return result
    }

    fun isMultiProfileSupported(): Boolean {
        multiProfileSupportedCache?.let { return it }
        val supported = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        }.getOrDefault(false)
        multiProfileSupportedCache = supported
        return supported
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun configureWebViewForProfile(webView: WebView, profile: BrowserProfile): CookieManager? {
        if (isMultiProfileSupported()) {
            runCatching {
                ProfileStore.getInstance().getOrCreateProfile(profile.webkitProfileKey)
                WebViewCompat.setProfile(webView, profile.webkitProfileKey)
            }
        }

        val cookieManager = getCookieManagerForProfile(profile, allowGlobalFallback = true)
            ?: runCatching { CookieManager.getInstance() }.getOrNull()
        if (cookieManager != null) {
            runCatching {
                cookieManager.setAcceptCookie(true)
                cookieManager.setAcceptThirdPartyCookies(webView, true)
            }
        }

        runCatching {
            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(false)
                loadWithOverviewMode = true
                useWideViewPort = true
                builtInZoomControls = true
                displayZoomControls = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                cacheMode = WebSettings.LOAD_DEFAULT
                userAgentString = profile.resolveUserAgent()
            }
        }
        return cookieManager
    }

    fun getCookieManagerForProfile(
        profile: BrowserProfile,
        allowGlobalFallback: Boolean = false
    ): CookieManager? {
        if (isMultiProfileSupported()) {
            val profileCm = runOnMainSync {
                ProfileStore.getInstance()
                    .getOrCreateProfile(profile.webkitProfileKey)
                    .cookieManager
            }
            if (profileCm != null) return profileCm
        }
        return if (allowGlobalFallback) runCatching { CookieManager.getInstance() }.getOrNull() else null
    }

    fun extractGoogleCookies(
        profile: BrowserProfile,
        extraUrl: String? = null,
        readLiveCookieStore: Boolean = true
    ): ExtractedGoogleCookies {
        val cookieMap = linkedMapOf<String, String>()

        fun parseInto(raw: String?) {
            if (raw.isNullOrBlank()) return
            raw.split(";").forEach { segment ->
                val idx = segment.indexOf('=')
                if (idx > 0) {
                    val key = segment.substring(0, idx).trim()
                    val value = segment.substring(idx + 1).trim()
                    if (key.isNotEmpty() && value.isNotEmpty()) {
                        cookieMap[key] = value
                    }
                }
            }
        }

        // Always start from this profile's isolated snapshot stored in Room
        parseInto(profile.capturedCookies)

        // Only query WebView CookieManager if requested AND either multi-profile isolated or no snapshot yet
        if (readLiveCookieStore) {
            val cm = getCookieManagerForProfile(
                profile = profile,
                allowGlobalFallback = profile.capturedCookies.isBlank()
            )
            if (cm != null) {
                runCatching { cm.flush() }
                if (!extraUrl.isNullOrBlank()) {
                    parseInto(runCatching { cm.getCookie(extraUrl) }.getOrNull())
                }
                GOOGLE_COOKIE_DOMAINS.forEach { domainUrl ->
                    parseInto(runCatching { cm.getCookie(domainUrl) }.getOrNull())
                }
            }
        }

        val sapisid = cookieMap["SAPISID"].orEmpty().ifBlank { profile.sapisid }
        val sapisid1p = cookieMap["__Secure-1PAPISID"].orEmpty().ifBlank { profile.sapisid1p }
        val sapisid3p = cookieMap["__Secure-3PAPISID"].orEmpty().ifBlank { profile.sapisid3p }

        val fullHeader = cookieMap.entries.joinToString("; ") { "${it.key}=${it.value}" }
        return ExtractedGoogleCookies(
            fullCookieHeader = fullHeader,
            cookieMap = cookieMap,
            sapisid = sapisid,
            sapisid1p = sapisid1p,
            sapisid3p = sapisid3p
        )
    }

    data class ParsedCookieBundle(
        val email: String,
        val cookies: ExtractedGoogleCookies
    )

    fun formatCookieWithEmail(email: String, cookies: String): String {
        val cleanCookies = cookies.trim()
        val cleanEmail = email.trim()
        if (cleanCookies.isEmpty()) return ""
        if (cleanEmail.isEmpty()) return cleanCookies
        return "GMAIL: $cleanEmail\nCOOKIE: $cleanCookies"
    }

    fun parseCookieBundle(raw: String): ParsedCookieBundle {
        var detectedEmail = ""
        val remainingLines = mutableListOf<String>()
        val metaRegex = Regex("^(?:gmail|email|akun)\\s*:\\s*(.+)$", RegexOption.IGNORE_CASE)

        raw.replace("\r\n", "\n").replace("\r", "\n").split("\n").forEach { line ->
            val match = if (remainingLines.isEmpty()) metaRegex.find(line.trim()) else null
            if (match != null) {
                if (detectedEmail.isBlank()) {
                    detectedEmail = match.groupValues[1].trim()
                }
            } else {
                remainingLines.add(line)
            }
        }

        val body = remainingLines.joinToString("\n")
            .replace(Regex("^cookie\\s*:\\s*", RegexOption.IGNORE_CASE), "")
            .trim()

        val cookieMap = linkedMapOf<String, String>()
        if (body.isNotEmpty()) {
            var parsedJson = false
            if (body.startsWith("[")) {
                runCatching {
                    val arr = JSONArray(body)
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val k = obj.optString("name", "").trim()
                        val v = if (obj.isNull("value")) "" else obj.optString("value", "").trim()
                        if (k.isNotEmpty() && v.isNotEmpty()) {
                            cookieMap[k] = v
                        }
                    }
                    parsedJson = true
                }
            }

            if (!parsedJson) {
                body.replace("\n", ";").split(";").forEach { segment ->
                    val idx = segment.indexOf('=')
                    if (idx > 0) {
                        val key = segment.substring(0, idx).trim()
                        val value = segment.substring(idx + 1).trim()
                        if (key.isNotEmpty() && value.isNotEmpty()) {
                            cookieMap[key] = value
                        }
                    }
                }
            }
        }

        val sapisid = cookieMap["SAPISID"].orEmpty()
        val sapisid1p = cookieMap["__Secure-1PAPISID"].orEmpty()
        val sapisid3p = cookieMap["__Secure-3PAPISID"].orEmpty()
        val fullHeader = cookieMap.entries.joinToString("; ") { "${it.key}=${it.value}" }
        return ParsedCookieBundle(
            email = detectedEmail,
            cookies = ExtractedGoogleCookies(
                fullCookieHeader = fullHeader,
                cookieMap = cookieMap,
                sapisid = sapisid,
                sapisid1p = sapisid1p,
                sapisid3p = sapisid3p
            )
        )
    }

    fun parseCookieInput(raw: String): ExtractedGoogleCookies {
        return parseCookieBundle(raw).cookies
    }

    fun replaceProfileCookies(profile: BrowserProfile, cookieMap: Map<String, String>) {
        // Only touch WebView CookieManager when isolated multi-profile is supported,
        // so pasting on one profile never wipes another profile's cookies on older WebViews.
        if (!isMultiProfileSupported()) return
        val cm = getCookieManagerForProfile(profile, allowGlobalFallback = false) ?: return
        runCatching {
            cm.setAcceptCookie(true)
            cm.removeAllCookies(null)
            val targets = listOf(
                "https://google.com",
                "https://docs.google.com",
                "https://accounts.google.com"
            )
            cookieMap.forEach { (key, value) ->
                if (key.isBlank() || value.isBlank()) return@forEach
                val isHostPrefixed = key.startsWith("__Host-")
                val isSecurePrefixed = key.startsWith("__Secure-") || isHostPrefixed
                val attrs = buildString {
                    append("; Path=/")
                    if (!isHostPrefixed) append("; Domain=.google.com")
                    if (isSecurePrefixed || key.contains("APISID") || key.contains("SSID") || key.contains("PSID")) {
                        append("; Secure")
                    }
                }
                val cookieLine = "$key=$value$attrs"
                targets.forEach { url ->
                    if (!isHostPrefixed || url == "https://docs.google.com" || url == "https://accounts.google.com") {
                        runCatching { cm.setCookie(url, cookieLine) }
                    }
                }
            }
            cm.flush()
        }
    }

    fun clearProfileData(profile: BrowserProfile) {
        val cm = getCookieManagerForProfile(profile, allowGlobalFallback = false) ?: return
        runCatching {
            cm.removeAllCookies(null)
            cm.flush()
        }
    }

    private const val WA_WEB_PROFILE_KEY = "wa_web_session"
    private const val WA_WEB_DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    @SuppressLint("SetJavaScriptEnabled")
    fun configureWebViewForWaWeb(webView: WebView): CookieManager? {
        var cm: CookieManager? = null
        if (isMultiProfileSupported()) {
            cm = runOnMainSync {
                val prof = ProfileStore.getInstance().getOrCreateProfile(WA_WEB_PROFILE_KEY)
                WebViewCompat.setProfile(webView, WA_WEB_PROFILE_KEY)
                prof.cookieManager
            }
        }
        if (cm == null) {
            cm = runCatching { CookieManager.getInstance() }.getOrNull()
        }
        if (cm != null) {
            runCatching {
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(webView, true)
            }
        }
        runCatching {
            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(false)
                loadWithOverviewMode = true
                useWideViewPort = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                cacheMode = WebSettings.LOAD_DEFAULT
                userAgentString = WA_WEB_DESKTOP_UA
            }
        }
        return cm
    }

    fun clearWaWebSession(webView: WebView?) {
        if (isMultiProfileSupported()) {
            runOnMainSync {
                val profCm = ProfileStore.getInstance()
                    .getOrCreateProfile(WA_WEB_PROFILE_KEY)
                    .cookieManager
                profCm.removeAllCookies(null)
                profCm.flush()
            }
        }
        webView?.evaluateJavascript(
            """
            (function() {
                try { localStorage.clear(); } catch(e) {}
                try { sessionStorage.clear(); } catch(e) {}
                try {
                    if (indexedDB && indexedDB.databases) {
                        indexedDB.databases().then(function(dbs) {
                            dbs.forEach(function(d) {
                                if (d && d.name) indexedDB.deleteDatabase(d.name);
                            });
                        });
                    }
                } catch(e) {}
            })();
            """.trimIndent(),
            null
        )
    }
}
