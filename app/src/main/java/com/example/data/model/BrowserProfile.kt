package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class UserAgentPreset(val label: String, val userAgent: String) {
    CHROME_ANDROID(
        label = "Chrome Android",
        userAgent = "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    ),
    CHROME_DESKTOP(
        label = "Chrome Desktop (Google Login)",
        userAgent = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    ),
    CUSTOM(
        label = "Custom UA",
        userAgent = ""
    )
}

@Entity(tableName = "browser_profiles")
data class BrowserProfile(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val webkitProfileKey: String,
    val googleEmail: String = "",
    val isLoggedIn: Boolean = false,
    val isEnabledForBurst: Boolean = true,
    val userAgentMode: String = UserAgentPreset.CHROME_DESKTOP.name,
    val customUserAgent: String = "",
    val capturedCookies: String = "",
    val sapisid: String = "",
    val sapisid1p: String = "",
    val sapisid3p: String = "",
    val ouid: String = "",
    val authUser: String = "0",
    val selectedCsvDatasetId: Long = 0L, // 0L = ikut CSV default global
    val selectedCsvRowIndex: Int = 0,
    val colorHex: Long = 0xFF00E5FF,
    val lastLoginAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis()
) {
    fun hasSapisidAuth(): Boolean {
        return sapisid.isNotBlank() || sapisid1p.isNotBlank() || sapisid3p.isNotBlank()
    }

    fun resolveUserAgent(): String {
        return when (userAgentMode) {
            UserAgentPreset.CHROME_ANDROID.name -> UserAgentPreset.CHROME_ANDROID.userAgent
            UserAgentPreset.CUSTOM.name -> customUserAgent.ifBlank { UserAgentPreset.CHROME_DESKTOP.userAgent }
            else -> UserAgentPreset.CHROME_DESKTOP.userAgent
        }
    }
}
