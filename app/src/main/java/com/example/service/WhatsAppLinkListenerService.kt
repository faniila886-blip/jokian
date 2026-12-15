package com.example.service

import android.app.Notification
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.example.VeloRunnerApp
import com.example.engine.LinkExtractor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class WhatsAppLinkListenerService : NotificationListenerService() {

    companion object {
        private const val PKG_WHATSAPP = "com.whatsapp"
        private const val PKG_WHATSAPP_BUSINESS = "com.whatsapp.w4b"
    }

    private val app: VeloRunnerApp?
        get() = application as? VeloRunnerApp

    override fun onListenerConnected() {
        super.onListenerConnected()
        app?.coordinator?.setWaListenerConnected(true)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        app?.coordinator?.setWaListenerConnected(false)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        val pkg = sbn.packageName ?: return
        if (pkg != PKG_WHATSAPP && pkg != PKG_WHATSAPP_BUSINESS) return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val coordinator = app?.coordinator ?: return
        if (!coordinator.isWaListenerConnected.value) {
            coordinator.setWaListenerConnected(true)
        }
        coordinator.scope.launch {
            val settings = coordinator.settingsStore.settingsFlow.first()
            if (!settings.usesWaAndroidSource) return@launch
            if (pkg == PKG_WHATSAPP && !settings.listenWhatsApp) return@launch
            if (pkg == PKG_WHATSAPP_BUSINESS && !settings.listenWhatsAppBusiness) return@launch

            val extras = notification.extras ?: return@launch
            val sender = (extras.getCharSequence(Notification.EXTRA_TITLE)
                ?: extras.getCharSequence("android.conversationTitle"))?.toString().orEmpty()
            val candidateTexts = buildList {
                extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.let { add(it) }
                extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.let { add(it) }
                extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.let { add(it) }
                extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString()?.let { add(it) }
                extras.getCharSequence("android.conversationTitle")?.toString()?.let { add(it) }
                extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach {
                    add(it.toString())
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    @Suppress("DEPRECATION")
                    val msgs = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
                    msgs?.forEach { parcelable ->
                        (parcelable as? Bundle)?.getCharSequence("text")?.toString()?.let { add(it) }
                    }
                }
            }

            val urls = if (settings.onlyFormsGleLinks) {
                candidateTexts.flatMap { LinkExtractor.extractGoogleFormLinks(it) }.distinct()
            } else {
                candidateTexts.flatMap { LinkExtractor.extractUrls(it) }.distinct()
            }

            if (urls.isEmpty()) return@launch
            val sourceLabel = if (pkg == PKG_WHATSAPP_BUSINESS) "WA_BIZ" else "WHATSAPP"
            urls.forEach { url ->
                coordinator.onWhatsAppLinkCaptured(
                    url = url,
                    sender = sender,
                    source = sourceLabel
                )
            }
        }
    }
}
