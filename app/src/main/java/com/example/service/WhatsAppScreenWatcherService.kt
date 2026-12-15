package com.example.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.VeloRunnerApp
import com.example.engine.LinkExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class WhatsAppScreenWatcherService : AccessibilityService() {

    companion object {
        private const val PKG_WHATSAPP = "com.whatsapp"
        private const val PKG_WHATSAPP_BUSINESS = "com.whatsapp.w4b"
        private const val SCREEN_DEDUP_MS = 45_000L
        private const val MAX_NODES_PER_WINDOW = 500

        @Volatile
        private var activeInstance: WeakReference<WhatsAppScreenWatcherService>? = null

        private val armedTriggeredAt = ConcurrentHashMap<String, Long>()
        private val standbyNotifiedAt = ConcurrentHashMap<String, Long>()

        fun clearArmedCache() {
            armedTriggeredAt.clear()
        }

        fun triggerImmediateScan() {
            activeInstance?.get()?.scheduleScan(preferredPkg = null, eventSource = null)
        }
    }

    private val app: VeloRunnerApp?
        get() = application as? VeloRunnerApp

    private val isScanning = AtomicBoolean(false)
    private val pendingRescan = AtomicBoolean(false)

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = WeakReference(this)
        app?.coordinator?.setWaAccessibilityConnected(true)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (activeInstance?.get() === this) {
            activeInstance = null
        }
        app?.coordinator?.setWaAccessibilityConnected(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (activeInstance?.get() === this) {
            activeInstance = null
        }
        app?.coordinator?.setWaAccessibilityConnected(false)
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg != PKG_WHATSAPP && pkg != PKG_WHATSAPP_BUSINESS) return

        val coordinator = app?.coordinator ?: return
        if (!coordinator.isWaAccessibilityConnected.value) {
            coordinator.setWaAccessibilityConnected(true)
        }
        scheduleScan(preferredPkg = pkg, eventSource = runCatching { event.source }.getOrNull())
    }

    private fun scheduleScan(preferredPkg: String?, eventSource: AccessibilityNodeInfo?) {
        val coordinator = app?.coordinator ?: return
        if (!isScanning.compareAndSet(false, true)) {
            pendingRescan.set(true)
            return
        }

        coordinator.scope.launch(Dispatchers.Default) {
            try {
                var firstPass = true
                do {
                    pendingRescan.set(false)
                    runCatching {
                        performWindowScan(
                            preferredPkg = if (firstPass) preferredPkg else null,
                            eventSource = if (firstPass) eventSource else null
                        )
                    }
                    firstPass = false
                    if (pendingRescan.get()) {
                        delay(140)
                    }
                } while (pendingRescan.get())
            } finally {
                isScanning.set(false)
            }
        }
    }

    private suspend fun performWindowScan(
        preferredPkg: String?,
        eventSource: AccessibilityNodeInfo?
    ) {
        val coordinator = app?.coordinator ?: return
        val settings = coordinator.settingsStore.settingsFlow.first()
        if (!settings.usesWaAndroidSource) return

        // Collect all interactive WA windows (essential when ImGui floating popup is on top!)
        val candidateRoots = mutableListOf<Pair<String, AccessibilityNodeInfo>>()
        val seenRoots = HashSet<AccessibilityNodeInfo>()

        fun addCandidateRoot(node: AccessibilityNodeInfo?) {
            if (node == null) return
            val pkg = runCatching { node.packageName?.toString() }.getOrNull() ?: return
            if (pkg != PKG_WHATSAPP && pkg != PKG_WHATSAPP_BUSINESS) return
            if (pkg == PKG_WHATSAPP && !settings.listenWhatsApp) return
            if (pkg == PKG_WHATSAPP_BUSINESS && !settings.listenWhatsAppBusiness) return
            if (seenRoots.add(node)) {
                candidateRoots.add(pkg to node)
            }
        }

        runCatching { windows }.getOrNull()?.forEach { windowInfo ->
            addCandidateRoot(runCatching { windowInfo.root }.getOrNull())
        }
        addCandidateRoot(runCatching { rootInActiveWindow }.getOrNull())
        addCandidateRoot(eventSource)

        if (candidateRoots.isEmpty()) return

        for ((pkg, root) in candidateRoots) {
            val collectedTexts = ArrayList<String>(80)
            var visited = 0

            fun traverse(node: AccessibilityNodeInfo?, depth: Int) {
                if (node == null || depth > 26 || visited >= MAX_NODES_PER_WINDOW) return
                visited++
                runCatching {
                    val txt = node.text?.toString()?.takeIf { it.isNotBlank() }
                    if (txt != null) collectedTexts.add(txt)
                    val desc = node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                    if (desc != null && desc != txt) collectedTexts.add(desc)
                }
                val count = runCatching { node.childCount }.getOrDefault(0)
                for (i in 0 until count) {
                    if (visited >= MAX_NODES_PER_WINDOW) break
                    val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                    traverse(child, depth + 1)
                }
            }

            runCatching { traverse(root, 0) }
            if (collectedTexts.isEmpty()) continue

            val urls = if (settings.onlyFormsGleLinks) {
                collectedTexts.flatMap { LinkExtractor.extractGoogleFormLinks(it) }.distinct()
            } else {
                collectedTexts.flatMap { LinkExtractor.extractUrls(it) }.distinct()
            }

            if (urls.isEmpty()) continue

            val now = System.currentTimeMillis()
            val dedupWindow = maxOf(SCREEN_DEDUP_MS, settings.linkCooldownSeconds * 1000L)
            val isArmed = coordinator.isWatcherArmedFast || settings.isWatcherArmed
            val cache = if (isArmed) armedTriggeredAt else standbyNotifiedAt

            val freshUrls = urls.filter { url ->
                val prev = cache[url]
                prev == null || (now - prev) >= dedupWindow
            }
            if (freshUrls.isEmpty()) continue

            // Prioritize newest/bottom-most link visible in chat
            val targetUrl = freshUrls.last()
            freshUrls.forEach { cache[it] = now }

            val chatTitle = collectedTexts.firstOrNull {
                !it.contains("http", ignoreCase = true) && it.length in 2..40
            } ?: "Layar WA"
            val sourceLabel = if (pkg == PKG_WHATSAPP_BUSINESS) "WA_LAYAR_BIZ" else "WA_LAYAR"

            coordinator.onWhatsAppLinkCaptured(
                url = targetUrl,
                sender = chatTitle,
                source = sourceLabel
            )
            // Fire at most one window match per scan in Single-Run mode
            break
        }
    }
}
