package com.example.engine

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.data.model.BrowserProfile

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

    fun isMultiProfileSupported(): Boolean {
        return runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        }.getOrDefault(false)
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun configureWebViewForProfile(webView: WebView, profile: BrowserProfile): CookieManager {
        if (isMultiProfileSupported()) {
            runCatching {
                ProfileStore.getInstance().getOrCreateProfile(profile.webkitProfileKey)
                WebViewCompat.setProfile(webView, profile.webkitProfileKey)
            }
        }

        val cookieManager = getCookieManagerForProfile(profile)
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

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
        return cookieManager
    }

    fun getCookieManagerForProfile(profile: BrowserProfile): CookieManager {
        if (isMultiProfileSupported()) {
            val profileCm = runCatching {
                ProfileStore.getInstance()
                    .getOrCreateProfile(profile.webkitProfileKey)
                    .cookieManager
            }.getOrNull()
            if (profileCm != null) return profileCm
        }
        return CookieManager.getInstance()
    }

    fun extractGoogleCookies(profile: BrowserProfile, extraUrl: String? = null): ExtractedGoogleCookies {
        val cm = getCookieManagerForProfile(profile)
        cm.flush()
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

        // Seed from stored snapshot first, then overwrite with live CookieManager values
        parseInto(profile.capturedCookies)
        if (!extraUrl.isNullOrBlank()) {
            parseInto(runCatching { cm.getCookie(extraUrl) }.getOrNull())
        }
        GOOGLE_COOKIE_DOMAINS.forEach { domainUrl ->
            parseInto(runCatching { cm.getCookie(domainUrl) }.getOrNull())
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

    fun clearProfileData(profile: BrowserProfile) {
        val cm = getCookieManagerForProfile(profile)
        cm.removeAllCookies(null)
        cm.flush()
    }
}
