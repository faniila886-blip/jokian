package com.example.service

import android.Manifest
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.content.ContextCompat

object PermissionHelper {

    fun canDrawOverlays(context: Context): Boolean {
        if (Settings.canDrawOverlays(context)) return true
        return isOverlayAllowedViaAppOps(context)
    }

    fun isOverlayAllowedViaAppOps(context: Context): Boolean {
        return runCatching {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
                ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                    Process.myUid(),
                    context.packageName
                )
            }
            mode == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)
    }

    /**
     * Real WindowManager probe to catch OEM ROMs (MIUI/HyperOS/ColorOS/Samsung) where
     * Settings.canDrawOverlays() temporarily or falsely returns false after granting permission.
     */
    fun probeOverlayWindow(context: Context): Boolean {
        if (Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) return false
        return runCatching {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                ?: return false
            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val probeView = View(context)
            val params = WindowManager.LayoutParams(
                1,
                1,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }
            wm.addView(probeView, params)
            runCatching { wm.removeViewImmediate(probeView) }
            true
        }.getOrDefault(false)
    }

    fun isNotificationListenerEnabled(context: Context): Boolean {
        val cn = ComponentName(context, WhatsAppLinkListenerService::class.java)
        val flat = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        return flat.split(":").any {
            ComponentName.unflattenFromString(it) == cn
        }
    }

    fun requestNotificationListenerRebind(context: Context) {
        if (Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) return
        if (!isNotificationListenerEnabled(context)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching {
                val cn = ComponentName(context, WhatsAppLinkListenerService::class.java)
                NotificationListenerService.requestRebind(cn)
            }
        }
    }

    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        val cn = ComponentName(context, WhatsAppScreenWatcherService::class.java)
        val fullName = cn.flattenToString()
        val shortName = cn.flattenToShortString()
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.split(":").any {
            it.equals(fullName, ignoreCase = true) ||
                it.equals(shortName, ignoreCase = true) ||
                ComponentName.unflattenFromString(it) == cn
        }
    }

    fun hasPostNotificationsPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun buildOverlaySettingsIntent(context: Context, newTask: Boolean = false): Intent {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val targeted = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri)
        val resolved = if (targeted.resolveActivity(context.packageManager) != null) {
            targeted
        } else {
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
        }
        return if (newTask) resolved.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else resolved
    }

    fun buildNotificationListenerSettingsIntent(newTask: Boolean = false): Intent {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        return if (newTask) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else intent
    }

    fun buildAccessibilitySettingsIntent(newTask: Boolean = false): Intent {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        return if (newTask) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else intent
    }
}
