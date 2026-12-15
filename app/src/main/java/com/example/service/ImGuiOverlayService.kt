package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.example.MainActivity
import com.example.R
import com.example.VeloRunnerApp
import com.example.ui.overlay.ImGuiFloatingHud
import com.example.ui.theme.VeloRunnerTheme
import kotlin.math.roundToInt

class ImGuiOverlayService : Service(), LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {

    companion object {
        private const val CHANNEL_ID = "velorunner_imgui_hud"
        private const val NOTIFICATION_ID = 4001
        const val EXTRA_OPEN_PROFILE_ID = "extra_open_profile_id"
        const val EXTRA_EXIT_APP = "extra_exit_app"

        fun start(context: Context) {
            val intent = Intent(context, ImGuiOverlayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ImGuiOverlayService::class.java))
        }
    }

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val viewModelStore: ViewModelStore get() = store
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private lateinit var windowManager: WindowManager
    private var overlayView: ComposeView? = null
    private lateinit var windowParams: WindowManager.LayoutParams

    override fun onCreate() {
        super.onCreate()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)

        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val app = application as VeloRunnerApp

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        windowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 140
        }

        val themedContext = ContextThemeWrapper(this, R.style.Theme_MyApplication)
        val composeView = ComposeView(themedContext).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setViewTreeLifecycleOwner(this@ImGuiOverlayService)
            setViewTreeViewModelStoreOwner(this@ImGuiOverlayService)
            setViewTreeSavedStateRegistryOwner(this@ImGuiOverlayService)
            setContent {
                VeloRunnerTheme(darkTheme = true) {
                    ImGuiFloatingHud(
                        coordinator = app.coordinator,
                        onDragDelta = { dx, dy ->
                            windowParams.x = (windowParams.x + dx).roundToInt()
                            windowParams.y = (windowParams.y + dy).roundToInt()
                            runCatching {
                                windowManager.updateViewLayout(this, windowParams)
                            }
                        },
                        onRequestFocusable = { focusable ->
                            val hasNotFocusable = (windowParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0
                            if (focusable && hasNotFocusable) {
                                windowParams.flags = windowParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
                                runCatching { windowManager.updateViewLayout(this, windowParams) }
                            } else if (!focusable && !hasNotFocusable) {
                                windowParams.flags = windowParams.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                runCatching { windowManager.updateViewLayout(this, windowParams) }
                            }
                        },
                        onOpenMainApp = {
                            val intent = Intent(this@ImGuiOverlayService, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            }
                            startActivity(intent)
                        },
                        onOpenProfileBrowser = { profileId ->
                            val intent = Intent(this@ImGuiOverlayService, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                putExtra(EXTRA_OPEN_PROFILE_ID, profileId)
                            }
                            startActivity(intent)
                        },
                        onCloseOverlay = {
                            stopSelf()
                        },
                        onExitApp = {
                            app.coordinator.stopWatcher()
                            val exitIntent = Intent(this@ImGuiOverlayService, MainActivity::class.java).apply {
                                addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK or
                                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                                )
                                putExtra(EXTRA_EXIT_APP, true)
                            }
                            runCatching { startActivity(exitIntent) }
                            stopSelf()
                        }
                    )
                }
            }
        }

        try {
            windowManager.addView(composeView, windowParams)
            overlayView = composeView
            app.coordinator.setOverlayRunning(true)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        } catch (t: Throwable) {
            app.coordinator.setOverlayRunning(false)
            app.coordinator.appendLog(
                "ERR",
                "Izin overlay belum aktif di sistem Android (${t.javaClass.simpleName}). Aktifkan 'Tampilkan di atas aplikasi lain' untuk VeloRunner."
            )
            Toast.makeText(
                this,
                "Izin overlay ditolak sistem. Aktifkan 'Tampilkan di atas aplikasi lain' untuk VeloRunner.",
                Toast.LENGTH_LONG
            ).show()
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        overlayView?.let {
            runCatching { windowManager.removeView(it) }
        }
        overlayView = null
        store.clear()
        (application as? VeloRunnerApp)?.coordinator?.setOverlayRunning(false)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.overlay_service_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.overlay_service_channel_desc)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_bolt)
            .setContentTitle("VeloRunner ImGui HUD Active")
            .setContentText("Listening for WhatsApp links & ready for parallel API burst")
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .build()
    }
}
