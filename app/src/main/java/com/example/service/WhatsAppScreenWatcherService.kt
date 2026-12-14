package com.example.service

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.VeloRunnerApp
import com.example.engine.LinkExtractor
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

class WhatsAppScreenWatcherService : AccessibilityService() {

    companion object {
        private const val PKG_WHATSAPP = "com.whatsapp"
        private const val PKG_WHATSAPP_BUSINESS = "com.whatsapp.w4b"
        private const val SCREEN_DEDUP_MS = 45_000L
        private const val MAX_NODES_TO_VISIT = 450
    }

    private val app: VeloRunnerApp?
        get() = application as? VeloRunnerApp

    private var scanJob: Job? = null
    private val lastTriggeredAt = ConcurrentHashMap<String, Long>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        app?.coordinator?.setWaAccessibilityConnected(true)
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        app?.coordinator?.setWaAccessibilityConnected(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        scanJob?.cancel()
        app?.coordinator?.setWaAccessibilityConnected(false)
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg != PKG_WHATSAPP && pkg != PKG_WHATSAPP_BUSINESS) return

        val coordinator = app?.coordinator ?: return
        scanJob?.cancel()
        scanJob = coordinator.scope.launch {
            delay(100)
            val settings = coordinator.settingsStore.settingsFlow.first()
            if (pkg == PKG_WHATSAPP && !settings.listenWhatsApp) return@launch
            if (pkg == PKG_WHATSAPP_BUSINESS && !settings.listenWhatsAppBusiness) return@launch

            val root = runCatching { rootInActiveWindow }.getOrNull() ?: return@launch
            val collectedTexts = ArrayList<String>(64)
            var visited = 0

            fun traverse(node: AccessibilityNodeInfo?, depth: Int) {
                if (node == null || depth > 24 || visited >= MAX_NODES_TO_VISIT) return
                visited++
                node.text?.toString()?.takeIf { it.isNotBlank() }?.let { collectedTexts.add(it) }
                node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let {
                    if (it != node.text?.toString()) collectedTexts.add(it)
                }
                val count = node.childCount
                for (i in 0 until count) {
                    if (visited >= MAX_NODES_TO_VISIT) break
                    val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                    traverse(child, depth + 1)
                }
            }

            runCatching { traverse(root, 0) }
            if (collectedTexts.isEmpty()) return@launch

            val urls = if (settings.onlyFormsGleLinks) {
                collectedTexts.flatMap { LinkExtractor.extractGoogleFormLinks(it) }.distinct()
            } else {
                collectedTexts.flatMap { LinkExtractor.extractUrls(it) }.distinct()
            }

            if (urls.isEmpty()) return@launch

            val now = System.currentTimeMillis()
            val dedupWindow = maxOf(SCREEN_DEDUP_MS, settings.linkCooldownSeconds * 1000L)
            val freshUrls = urls.filter { url ->
                val prev = lastTriggeredAt[url]
                prev == null || (now - prev) >= dedupWindow
            }
            if (freshUrls.isEmpty()) return@launch

            // Prioritize newest/bottom-most link visible in the chat screen
            val targetUrl = freshUrls.last()
            freshUrls.forEach { lastTriggeredAt[it] = now }

            val chatTitle = collectedTexts.firstOrNull {
                !it.contains("http", ignoreCase = true) && it.length in 2..40
            } ?: "Layar WA"
            val sourceLabel = if (pkg == PKG_WHATSAPP_BUSINESS) "WA_LAYAR_BIZ" else "WA_LAYAR"

            coordinator.onWhatsAppLinkCaptured(
                url = targetUrl,
                sender = chatTitle,
                source = sourceLabel
            )
        }
    }
}
