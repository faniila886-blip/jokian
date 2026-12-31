package com.example.engine

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager

/**
 * Manages a non-reference-counted PARTIAL_WAKE_LOCK and WifiLock while the WA Web
 * watcher is actively armed so CPU and Wi-Fi stay responsive when the screen is off.
 */
class WaWebKeepAlive(context: Context) {

    private val appContext = context.applicationContext
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    val isHeld: Boolean
        @Synchronized get() = (wakeLock?.isHeld == true) || (wifiLock?.isHeld == true)

    /**
     * Acquires or renews CPU + Wi-Fi keep-alive locks.
     * Returns true when at least one lock newly transitioned to held state.
     */
    @Synchronized
    fun acquire(): Boolean {
        val wasHeld = isHeld
        val cpuOk = runCatching {
            val lock = wakeLock ?: powerManager?.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                WAKE_LOCK_TAG
            )?.apply {
                setReferenceCounted(false)
            }?.also { wakeLock = it }
            if (lock != null) {
                lock.acquire(MAX_LOCK_DURATION_MS)
                lock.isHeld
            } else {
                false
            }
        }.getOrDefault(false)

        val wifiOk = runCatching {
            val lock = wifiLock ?: createWifiLock()?.apply {
                setReferenceCounted(false)
            }?.also { wifiLock = it }
            if (lock != null) {
                if (!lock.isHeld) {
                    lock.acquire()
                }
                lock.isHeld
            } else {
                false
            }
        }.getOrDefault(false)

        return !wasHeld && (cpuOk || wifiOk)
    }

    /**
     * Safely releases both locks if held.
     * Returns true when at least one lock was actually released.
     */
    @Synchronized
    fun release(): Boolean {
        var releasedAny = false
        runCatching {
            val lock = wakeLock
            if (lock != null && lock.isHeld) {
                lock.release()
                releasedAny = true
            }
        }
        runCatching {
            val lock = wifiLock
            if (lock != null && lock.isHeld) {
                lock.release()
                releasedAny = true
            }
        }
        return releasedAny
    }

    @Suppress("DEPRECATION")
    private fun createWifiLock(): WifiManager.WifiLock? {
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        return wifiManager?.createWifiLock(mode, WIFI_LOCK_TAG)
    }

    companion object {
        private const val WAKE_LOCK_TAG = "GFormJoki::WaWebWatcher"
        private const val WIFI_LOCK_TAG = "GFormJoki::WaWebWifi"
        // Safety cap matching maximum GitHub runner standby window (6 hours)
        private const val MAX_LOCK_DURATION_MS = 6L * 60L * 60L * 1000L
    }
}
