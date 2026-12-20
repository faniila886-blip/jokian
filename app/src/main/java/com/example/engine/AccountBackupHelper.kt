package com.example.engine

import com.example.data.model.BrowserProfile
import com.example.data.model.UserAgentPreset
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ImportedAccountRecord(
    val name: String,
    val googleEmail: String,
    val isEnabledForBurst: Boolean,
    val userAgentMode: String,
    val customUserAgent: String,
    val capturedCookies: String,
    val sapisid: String,
    val sapisid1p: String,
    val sapisid3p: String,
    val ouid: String,
    val authUser: String,
    val colorHex: Long,
    val isLoggedIn: Boolean,
    val hasAuth: Boolean,
    val cookieCount: Int,
    val lastLoginAt: Long
)

data class AccountImportParseResult(
    val ok: Boolean,
    val error: String? = null,
    val platform: String = "",
    val accounts: List<ImportedAccountRecord> = emptyList()
)

enum class AccountImportMode {
    MERGE,
    REPLACE
}

object AccountBackupHelper {

    const val BACKUP_SCHEMA = "gform-joki-accounts-v1"
    const val BACKUP_VERSION = 1
    private const val DEFAULT_COLOR_LONG = 0xFF00E5FFL

    fun buildExportFileName(nowMs: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date(nowMs))
        return "GFormJoki-Akun-$stamp.json"
    }

    fun colorLongToHex(color: Long): String {
        val rgb = color and 0x00FFFFFFL
        return String.format(Locale.US, "#%06X", rgb)
    }

    fun parseColorToLong(raw: Any?): Long {
        when (raw) {
            is Number -> {
                val rgb = raw.toLong() and 0x00FFFFFFL
                return 0xFF000000L or rgb
            }
            is String -> {
                val s = raw.trim()
                if (s.matches(Regex("^#[0-9a-fA-F]{6}$"))) {
                    val rgb = s.substring(1).toLong(16)
                    return 0xFF000000L or rgb
                }
                if (s.matches(Regex("^#[0-9a-fA-F]{8}$"))) {
                    val rgb = s.substring(3).toLong(16)
                    return 0xFF000000L or rgb
                }
                if (s.matches(Regex("^0x[0-9a-fA-F]{6,8}$"))) {
                    val clean = s.substring(2).takeLast(6)
                    return 0xFF000000L or clean.toLong(16)
                }
            }
        }
        return DEFAULT_COLOR_LONG
    }

    fun buildExportJson(profiles: List<BrowserProfile>, nowMs: Long = System.currentTimeMillis()): String {
        val arr = JSONArray()
        profiles.forEach { p ->
            val parsed = ProfileWebViewHelper.parseCookieBundle(p.capturedCookies).cookies
            val s0 = parsed.sapisid.ifBlank { p.sapisid }
            val s1 = parsed.sapisid1p.ifBlank { p.sapisid1p }
            val s3 = parsed.sapisid3p.ifBlank { p.sapisid3p }
            val hasAuth = s0.isNotBlank() || s1.isNotBlank() || s3.isNotBlank()
            val obj = JSONObject().apply {
                put("name", p.name.trim().ifBlank { "Akun Google" })
                put("googleEmail", p.googleEmail.trim())
                put("isEnabledForBurst", p.isEnabledForBurst)
                put("userAgentMode", p.userAgentMode.ifBlank { UserAgentPreset.CHROME_DESKTOP.name })
                put("customUserAgent", p.customUserAgent)
                put("capturedCookies", parsed.fullCookieHeader.ifBlank { p.capturedCookies })
                put("sapisid", s0)
                put("sapisid1p", s1)
                put("sapisid3p", s3)
                put("ouid", p.ouid)
                put("authUser", p.authUser.ifBlank { "0" })
                put("colorHex", colorLongToHex(p.colorHex))
                put("isLoggedIn", p.isLoggedIn || hasAuth)
                if (p.lastLoginAt != null) {
                    put("lastLoginAt", p.lastLoginAt)
                } else {
                    put("lastLoginAt", JSONObject.NULL)
                }
            }
            arr.put(obj)
        }

        val root = JSONObject().apply {
            put("schema", BACKUP_SCHEMA)
            put("version", BACKUP_VERSION)
            put("exportedAt", nowMs)
            put("platform", "android")
            put("accountCount", arr.length())
            put("accounts", arr)
        }
        return root.toString(2)
    }

    fun parseImportJson(rawText: String): AccountImportParseResult {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) {
            return AccountImportParseResult(ok = false, error = "File export akun kosong.")
        }

        var platform = ""
        val list: JSONArray? = runCatching {
            if (trimmed.startsWith("[")) {
                JSONArray(trimmed)
            } else {
                val root = JSONObject(trimmed)
                platform = root.optString("platform", "").trim()
                root.optJSONArray("accounts")
            }
        }.getOrElse {
            return AccountImportParseResult(ok = false, error = "Format file bukan JSON yang valid.")
        }

        if (list == null) {
            return AccountImportParseResult(
                ok = false,
                error = "Struktur file tidak dikenali (tidak ada daftar accounts)."
            )
        }

        val allowedUa = UserAgentPreset.entries.map { it.name }.toSet()
        val accounts = mutableListOf<ImportedAccountRecord>()

        for (i in 0 until list.length()) {
            val obj = list.optJSONObject(i) ?: continue
            val rawCookies = obj.optString("capturedCookies", "")
                .ifBlank { obj.optString("cookies", "") }
                .trim()
            val bundle = ProfileWebViewHelper.parseCookieBundle(rawCookies)
            val cookies = bundle.cookies

            val googleEmail = obj.optString("googleEmail", "")
                .ifBlank { obj.optString("email", "") }
                .ifBlank { bundle.email }
                .trim()

            val fallbackName = if (googleEmail.isNotBlank()) {
                googleEmail.substringBefore('@')
            } else {
                "Akun Google ${i + 1}"
            }
            val name = obj.optString("name", "").trim().ifBlank { fallbackName }

            val s0 = cookies.sapisid.ifBlank { obj.optString("sapisid", "").trim() }
            val s1 = cookies.sapisid1p.ifBlank { obj.optString("sapisid1p", "").trim() }
            val s3 = cookies.sapisid3p.ifBlank { obj.optString("sapisid3p", "").trim() }
            val hasAuth = s0.isNotBlank() || s1.isNotBlank() || s3.isNotBlank()

            val rawUa = obj.optString("userAgentMode", UserAgentPreset.CHROME_DESKTOP.name).trim()
            val uaMode = if (rawUa in allowedUa) rawUa else UserAgentPreset.CHROME_DESKTOP.name

            val colorVal = if (obj.has("colorHex") && !obj.isNull("colorHex")) obj.opt("colorHex") else null
            val lastLoginAt = if (obj.has("lastLoginAt") && !obj.isNull("lastLoginAt")) {
                obj.optLong("lastLoginAt", System.currentTimeMillis())
            } else {
                System.currentTimeMillis()
            }

            accounts.add(
                ImportedAccountRecord(
                    name = name,
                    googleEmail = googleEmail,
                    isEnabledForBurst = if (obj.has("isEnabledForBurst")) obj.optBoolean("isEnabledForBurst", true) else true,
                    userAgentMode = uaMode,
                    customUserAgent = obj.optString("customUserAgent", "").trim(),
                    capturedCookies = cookies.fullCookieHeader,
                    sapisid = s0,
                    sapisid1p = s1,
                    sapisid3p = s3,
                    ouid = obj.optString("ouid", "").trim(),
                    authUser = obj.optString("authUser", "0").filter { it.isDigit() }.ifBlank { "0" },
                    colorHex = parseColorToLong(colorVal),
                    isLoggedIn = (if (obj.has("isLoggedIn")) obj.optBoolean("isLoggedIn", false) else false) || hasAuth || googleEmail.isNotBlank(),
                    hasAuth = hasAuth,
                    cookieCount = cookies.cookieMap.size,
                    lastLoginAt = lastLoginAt
                )
            )
        }

        if (accounts.isEmpty()) {
            return AccountImportParseResult(ok = false, error = "Tidak ada data akun valid di dalam file.")
        }

        return AccountImportParseResult(
            ok = true,
            platform = platform,
            accounts = accounts
        )
    }
}
