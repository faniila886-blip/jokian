package com.example.engine

import com.example.data.model.BrowserProfile
import java.security.MessageDigest

object GoogleAuthHelper {

    private const val DOCS_ORIGIN = "https://docs.google.com"

    fun sha1Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun buildSapisidAuthHeader(profile: BrowserProfile): String {
        val extracted = ProfileWebViewHelper.extractGoogleCookies(
            profile = profile,
            readLiveCookieStore = !profile.hasSapisidAuth()
        )
        val s0 = extracted.sapisid.ifBlank { profile.sapisid }
        val s1 = extracted.sapisid1p.ifBlank { profile.sapisid1p }
        val s3 = extracted.sapisid3p.ifBlank { profile.sapisid3p }
        val ts = System.currentTimeMillis() / 1000L

        return buildList {
            if (s0.isNotBlank()) add("SAPISIDHASH ${ts}_${sha1Hex("$ts $s0 $DOCS_ORIGIN")}")
            if (s1.isNotBlank()) add("SAPISID1PHASH ${ts}_${sha1Hex("$ts $s1 $DOCS_ORIGIN")}")
            if (s3.isNotBlank()) add("SAPISID3PHASH ${ts}_${sha1Hex("$ts $s3 $DOCS_ORIGIN")}")
        }.joinToString(" ")
    }

    fun extractOuidFromHtml(html: String, fallback: String = ""): String {
        val regex = Regex("\"(?:ouid|docs-pid|S06Grb)\"\\s*:\\s*\"(\\d+)\"")
        return regex.find(html)?.groupValues?.get(1) ?: fallback
    }

    fun extractAuthUserFromUrl(url: String, fallback: String = "0"): String {
        val pathMatch = Regex("/u/(\\d+)/").find(url)?.groupValues?.get(1)
        val queryMatch = Regex("[?&]authuser=(\\d+)").find(url)?.groupValues?.get(1)
        return pathMatch ?: queryMatch ?: fallback.ifBlank { "0" }
    }
}
