package com.example.engine

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.example.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

private const val WHATSAPP_WEB_URL = "https://web.whatsapp.com/"

data class WaReportSendResult(
    val ok: Boolean,
    val sentText: Boolean = false,
    val sentFile: Boolean = false,
    val message: String
)

/**
 * Non-interactive container used when the WA Web WebView is hosted invisibly
 * behind MainActivity or inside ImGuiOverlayService's background keeper window.
 */
class NonInteractiveFrameLayout(context: Context) : FrameLayout(context) {
    init {
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
    }

    override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean = false
}

private class WaWebJsBridge(
    private val onStatus: (Boolean, String) -> Unit,
    private val onLink: (String, String) -> Unit,
    private val onReportResult: (String, Boolean, Boolean, Boolean, String) -> Unit
) {
    @JavascriptInterface
    fun onLoginStateChanged(loggedIn: Boolean, detail: String) {
        onStatus(loggedIn, detail)
    }

    @JavascriptInterface
    fun onLinkDetected(url: String, sender: String) {
        onLink(url, sender)
    }

    @JavascriptInterface
    fun onSendReportResult(
        requestId: String,
        ok: Boolean,
        sentText: Boolean,
        sentFile: Boolean,
        message: String
    ) {
        onReportResult(requestId, ok, sentText, sentFile, message)
    }
}

private val WA_WEB_OBSERVER_JS = """
(function() {
  try {
    Object.defineProperty(document, 'hidden', { get: function() { return false; }, configurable: true });
    Object.defineProperty(document, 'visibilityState', { get: function() { return 'visible'; }, configurable: true });
  } catch(e) {}

  if (window.__gformWaWebInstalled) {
    if (typeof window.__gformWaScanNow === 'function') window.__gformWaScanNow(false);
    return;
  }
  window.__gformWaWebInstalled = true;

  var seenMainUrls = {};
  var paneFirstSeenAt = 0;
  var baselinePaneUrls = {};
  var seenPaneUrls = {};
  var scanTimer = null;

  function detectLoginState() {
    var loggedIn = !!(
      document.querySelector('#pane-side') ||
      document.querySelector('[data-testid="chat-list"]') ||
      document.querySelector('[data-icon="new-chat-outline"]') ||
      document.querySelector('[data-icon="chats-filled"]')
    );
    var detail = loggedIn
      ? 'Terhubung & memantau chat'
      : (document.querySelector('canvas[aria-label], [data-testid="qrcode"]')
          ? 'Siap scan QR / kode tautan'
          : 'Memuat WhatsApp Web...');
    try {
      if (window.AndroidWaWeb) {
        window.AndroidWaWeb.onLoginStateChanged(loggedIn, detail);
      }
    } catch(e) {}
    return loggedIn;
  }

  function extractRowSender(el) {
    try {
      var main = el.closest('#main');
      if (main) {
        var hdr = main.querySelector('header span[title], header [dir="auto"]');
        if (hdr && hdr.textContent) return hdr.textContent.trim().slice(0, 40);
        return 'Chat WA Web';
      }
      var row = el.closest('[role="listitem"], [role="row"], [data-testid="cell-frame-container"]');
      if (row) {
        var titleEl = row.querySelector('span[title]');
        if (titleEl && titleEl.getAttribute('title')) {
          return titleEl.getAttribute('title').trim().slice(0, 40);
        }
      }
    } catch(e) {}
    return 'WA Web';
  }

  function isValidFullUrl(rawUrl, fullText, matchEnd) {
    if (!rawUrl || typeof rawUrl !== 'string') return false;
    var url = rawUrl.trim();
    if (url.indexOf('…') !== -1 || url.indexOf('...') !== -1) return false;
    if (fullText && typeof matchEnd === 'number' && matchEnd < fullText.length) {
      var tail = fullText.slice(matchEnd);
      if (tail.indexOf('…') === 0 || tail.indexOf('...') === 0) return false;
    }
    return /^https?:\/\//i.test(url);
  }

  function collectUrlsFromRoot(root, isPaneSide) {
    if (!root) return [];
    var collected = [];
    var seenInPass = {};
    var urlRegex = /https?:\/\/[^\s<>"'\)]+/gi;

    function pushUnique(url, sender) {
      if (seenInPass[url]) return;
      seenInPass[url] = true;
      collected.push({ url: url, sender: sender });
    }

    var anchors = root.querySelectorAll('a[href]');
    for (var i = 0; i < anchors.length; i++) {
      var href = (anchors[i].getAttribute('href') || anchors[i].href || '').trim();
      var clean = href.replace(/[),.;]+$/, '');
      if (isValidFullUrl(clean)) {
        pushUnique(clean, extractRowSender(anchors[i]));
      }
    }

    var selector = isPaneSide
      ? '[data-testid="cell-frame-secondary"] span[title], [data-testid="cell-frame-secondary"] span, [role="gridcell"] span[title], [role="gridcell"] span[dir="ltr"], [role="gridcell"] span[dir="auto"], [role="listitem"] span[title], [role="listitem"] span[dir="ltr"], [role="listitem"] span[dir="auto"], [role="row"] span[title], [role="row"] span[dir="ltr"], [role="row"] span[dir="auto"]'
      : '.selectable-text, [data-testid="msg-container"] span[dir="ltr"], [data-testid="msg-container"] span[dir="auto"]';

    var textNodes = root.querySelectorAll(selector);
    for (var j = 0; j < textNodes.length; j++) {
      var node = textNodes[j];
      var titleVal = isPaneSide ? (node.getAttribute('title') || '') : '';
      var txt = titleVal || node.textContent || node.innerText || '';
      if (!txt || txt.indexOf('http') === -1) continue;

      urlRegex.lastIndex = 0;
      var m;
      while ((m = urlRegex.exec(txt)) !== null) {
        var raw = m[0].replace(/[),.;]+$/, '');
        if (isValidFullUrl(raw, txt, urlRegex.lastIndex)) {
          pushUnique(raw, extractRowSender(node));
        }
      }
    }
    return collected;
  }

  function isFormCandidate(url) {
    var low = url.toLowerCase();
    if (low.indexOf('forms.gle/') !== -1) {
      var idx = low.indexOf('forms.gle/') + 'forms.gle/'.length;
      var slug = low.slice(idx).split(/[?#]/)[0];
      return slug.length >= 6;
    }
    return low.indexOf('docs.google.com/forms/') !== -1;
  }

  function reportCandidate(item, mapRef) {
    var now = Date.now();
    var prev = mapRef[item.url] || 0;
    if (now - prev < 30000) return false;
    mapRef[item.url] = now;
    try {
      if (window.AndroidWaWeb) {
        window.AndroidWaWeb.onLinkDetected(item.url, item.sender || 'WA Web');
      }
    } catch(e) {}
    return true;
  }

  function scanWaDom(allowExistingMain) {
    var loggedIn = detectLoginState();
    if (!loggedIn) return;

    var mainEl = document.querySelector('#main');
    if (mainEl) {
      var mainItems = collectUrlsFromRoot(mainEl, false);
      var formMain = mainItems.filter(function(it) { return isFormCandidate(it.url); });
      var listToUse = formMain.length > 0 ? formMain : mainItems;
      if (listToUse.length > 0) {
        var newest = listToUse[listToUse.length - 1];
        if (allowExistingMain || !seenMainUrls[newest.url]) {
          reportCandidate(newest, seenMainUrls);
        }
      }
    }

    var paneEl = document.querySelector('#pane-side');
    if (paneEl) {
      var chatRows = paneEl.querySelectorAll('[role="listitem"], [role="row"], [data-testid="cell-frame-container"]');
      if (chatRows.length > 0 && paneFirstSeenAt === 0) {
        paneFirstSeenAt = Date.now();
      }
      var paneItems = collectUrlsFromRoot(paneEl, true);
      if (paneFirstSeenAt === 0 || (Date.now() - paneFirstSeenAt) < 2500) {
        for (var i = 0; i < paneItems.length; i++) {
          baselinePaneUrls[paneItems[i].url] = true;
        }
      } else {
        for (var j = paneItems.length - 1; j >= 0; j--) {
          var item = paneItems[j];
          if (baselinePaneUrls[item.url]) continue;
          baselinePaneUrls[item.url] = true;
          if (isFormCandidate(item.url)) {
            reportCandidate(item, seenPaneUrls);
            break;
          }
        }
      }
    }
  }

  window.__gformWaScanNow = scanWaDom;
  window.__gformWaClearAndScan = function() {
    seenMainUrls = {};
    scanWaDom(true);
  };

  function scheduleScan() {
    if (scanTimer) return;
    scanTimer = setTimeout(function() {
      scanTimer = null;
      scanWaDom(false);
    }, 60);
  }

  try {
    var obs = new MutationObserver(function() {
      scheduleScan();
    });
    if (document.body) {
      obs.observe(document.body, { childList: true, subtree: true, characterData: true });
    }
  } catch(e) {}

  setInterval(function() { scanWaDom(false); }, 1000);
  scanWaDom(false);
})();
""".trimIndent()

/**
 * Application-scoped persistent WebView host for WhatsApp Web.
 * Reparents the single WebView seamlessly between:
 *  1) WaWebScreen (when MainActivity is started AND WA Web tab is active)
 *  2) ImGuiOverlayService's invisible full-size TYPE_APPLICATION_OVERLAY keeper window
 *     (when MainActivity is minimized or on another tab while ImGui overlay is running)
 *  3) MainActivity's hidden background container (when overlay isn't running)
 *
 * Keeping the WebView attached to a View.VISIBLE overlay window when MainActivity is minimized
 * prevents Android/Chromium from throttling timers, MutationObserver, and WebSockets.
 */
class WaWebHostManager(
    private val appContext: Context,
    private val onStatusChanged: (Boolean, String) -> Unit,
    private val onRawLinkCaptured: (String, String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val themedAppContext = ContextThemeWrapper(appContext, R.style.Theme_MyApplication)
    private var mutableContext: MutableContextWrapper? = null
    private var webView: WebView? = null

    private var screenContainer: FrameLayout? = null
    private var screenInteractive: Boolean = false
    private var activityHiddenContainer: FrameLayout? = null
    private var overlayKeeperContainer: FrameLayout? = null
    private var mainActivityContext: Context? = null
    private var isMainActivityStarted: Boolean = false

    private val _loadProgress = MutableStateFlow(0)
    val loadProgress: StateFlow<Int> = _loadProgress.asStateFlow()

    private val _isBootstrapped = MutableStateFlow(false)
    val isBootstrapped: StateFlow<Boolean> = _isBootstrapped.asStateFlow()

    private val pendingReportCallbacks = ConcurrentHashMap<String, (WaReportSendResult) -> Unit>()
    private val reportSeq = AtomicLong(0L)

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    fun ensureInitialized() {
        runOnMain {
            getOrCreateWebView()
            syncAttachmentInternal()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun getOrCreateWebView(): WebView {
        webView?.let { return it }
        val wrapper = MutableContextWrapper(mainActivityContext ?: themedAppContext)
        mutableContext = wrapper

        val created = WebView(wrapper).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            ProfileWebViewHelper.configureWebViewForWaWeb(this)

            addJavascriptInterface(
                WaWebJsBridge(
                    onStatus = { loggedIn, detail ->
                        mainHandler.post { onStatusChanged(loggedIn, detail) }
                    },
                    onLink = { url, sender ->
                        mainHandler.post { onRawLinkCaptured(url, sender) }
                    },
                    onReportResult = { reqId, ok, sentText, sentFile, msg ->
                        mainHandler.post {
                            pendingReportCallbacks.remove(reqId)?.invoke(
                                WaReportSendResult(
                                    ok = ok,
                                    sentText = sentText,
                                    sentFile = sentFile,
                                    message = msg
                                )
                            )
                        }
                    }
                ),
                "AndroidWaWeb"
            )

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    _loadProgress.value = newProgress
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val target = request?.url?.toString() ?: return false
                    val lower = target.lowercase()
                    if (lower.contains("forms.gle/") || lower.contains("docs.google.com/forms")) {
                        onRawLinkCaptured(target, "Klik WA Web")
                        return true
                    }
                    if (lower.contains("whatsapp.com") || lower.contains("whatsapp.net")) {
                        return false
                    }
                    return true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    view?.evaluateJavascript(WA_WEB_OBSERVER_JS, null)
                }
            }

            loadUrl(WHATSAPP_WEB_URL)
        }

        webView = created
        _isBootstrapped.value = true
        return created
    }

    fun setMainActivityLifecycle(activityContext: Context?, started: Boolean) {
        runOnMain {
            mainActivityContext = activityContext
            isMainActivityStarted = started
            if (!started) {
                screenInteractive = false
            }
            syncAttachmentInternal()
        }
    }

    fun setScreenContainer(container: FrameLayout?, visibleToUser: Boolean) {
        runOnMain {
            screenContainer = container
            screenInteractive = container != null && visibleToUser
            if (container != null) {
                getOrCreateWebView()
            }
            syncAttachmentInternal()
        }
    }

    fun setActivityHiddenContainer(container: FrameLayout?) {
        runOnMain {
            activityHiddenContainer = container
            syncAttachmentInternal()
        }
    }

    fun setOverlayKeeperContainer(container: FrameLayout?) {
        runOnMain {
            overlayKeeperContainer = container
            syncAttachmentInternal()
        }
    }

    private fun syncAttachmentInternal() {
        val wv = webView ?: return

        val showOnScreen = screenContainer != null && screenInteractive && isMainActivityStarted
        val targetContainer: FrameLayout? = when {
            showOnScreen -> screenContainer
            overlayKeeperContainer != null -> overlayKeeperContainer
            activityHiddenContainer != null && isMainActivityStarted -> activityHiddenContainer
            else -> null
        }

        val targetInteractive = showOnScreen

        mutableContext?.baseContext = if (showOnScreen && mainActivityContext != null) {
            mainActivityContext!!
        } else {
            themedAppContext
        }

        if (targetContainer == null) {
            (wv.parent as? ViewGroup)?.removeView(wv)
            return
        }

        if (wv.parent !== targetContainer) {
            (wv.parent as? ViewGroup)?.removeView(wv)
            targetContainer.addView(
                wv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }

        wv.visibility = View.VISIBLE
        wv.isFocusable = targetInteractive
        wv.isFocusableInTouchMode = targetInteractive
        wv.isClickable = targetInteractive
        runCatching {
            wv.onResume()
            wv.resumeTimers()
        }
    }

    fun triggerImmediateScan() {
        runOnMain {
            val wv = webView ?: return@runOnMain
            runCatching {
                wv.onResume()
                wv.resumeTimers()
                wv.evaluateJavascript(
                    "if (window.__gformWaClearAndScan) { window.__gformWaClearAndScan(); }",
                    null
                )
            }
        }
    }

    suspend fun sendStatusReportToGroup(
        groupName: String,
        format: String,
        textContent: String,
        fileName: String
    ): WaReportSendResult = suspendCancellableCoroutine { cont ->
        val requestId = "warpt_${System.currentTimeMillis()}_${reportSeq.incrementAndGet()}"
        val cleanGroup = groupName.trim().ifBlank { "simulasi" }
        val cleanFormat = format.trim().uppercase()
        val fileBase64 = Base64.encodeToString(
            textContent.toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP
        )

        val timeoutRunnable = Runnable {
            pendingReportCallbacks.remove(requestId)?.let {
                it(WaReportSendResult(ok = false, message = "Timeout menunggu WA Web mengirim laporan (40 detik)."))
            }
        }

        pendingReportCallbacks[requestId] = { result ->
            mainHandler.removeCallbacks(timeoutRunnable)
            if (cont.isActive) cont.resume(result)
        }
        cont.invokeOnCancellation {
            mainHandler.removeCallbacks(timeoutRunnable)
            pendingReportCallbacks.remove(requestId)
        }

        runOnMain {
            val wv = webView
            if (wv == null) {
                pendingReportCallbacks.remove(requestId)?.invoke(
                    WaReportSendResult(ok = false, message = "WA Web belum dibuka. Buka tab WA Web dan login terlebih dahulu.")
                )
                return@runOnMain
            }

            mainHandler.postDelayed(timeoutRunnable, 40_000L)
            val js = buildSendWaReportJs(
                requestId = requestId,
                groupName = cleanGroup,
                format = cleanFormat,
                textContent = textContent,
                fileName = fileName,
                fileBase64 = fileBase64
            )
            runCatching {
                wv.onResume()
                wv.resumeTimers()
                wv.evaluateJavascript(js, null)
            }.onFailure { err ->
                mainHandler.removeCallbacks(timeoutRunnable)
                pendingReportCallbacks.remove(requestId)?.invoke(
                    WaReportSendResult(ok = false, message = "Gagal menjalankan script WA Web: ${err.message ?: "error"}")
                )
            }
        }
    }

    private fun buildSendWaReportJs(
        requestId: String,
        groupName: String,
        format: String,
        textContent: String,
        fileName: String,
        fileBase64: String
    ): String {
        val reqJson = JSONObject.quote(requestId)
        val groupJson = JSONObject.quote(groupName)
        val fmtJson = JSONObject.quote(format)
        val textJson = JSONObject.quote(textContent)
        val fileNameJson = JSONObject.quote(fileName)
        val fileB64Json = JSONObject.quote(fileBase64)
        return """
(async function() {
  var reqId = $reqJson;
  var groupName = $groupJson;
  var format = $fmtJson;
  var textContent = $textJson;
  var fileName = $fileNameJson;
  var fileBase64 = $fileB64Json;

  function reply(ok, sentText, sentFile, message) {
    try {
      if (window.AndroidWaWeb && window.AndroidWaWeb.onSendReportResult) {
        window.AndroidWaWeb.onSendReportResult(reqId, !!ok, !!sentText, !!sentFile, String(message || ''));
      }
    } catch (e) {}
  }

  function sleep(ms) { return new Promise(function(r) { setTimeout(r, ms); }); }

  function norm(s) { return String(s || '').replace(/\s+/g, ' ').trim().toLowerCase(); }

  function clickEl(el, keepExact) {
    if (!el) return false;
    try {
      var target = keepExact ? el : (el.closest('[data-testid="cell-frame-container"], [role="gridcell"], button, [role="button"], [role="listitem"], [role="row"]') || el);
      try { if (typeof target.scrollIntoView === 'function') target.scrollIntoView({ block: 'center', inline: 'nearest' }); } catch (e) {}
      var rect = target.getBoundingClientRect();
      var cx = rect.left + Math.max(1, rect.width / 2);
      var cy = rect.top + Math.max(1, rect.height / 2);
      var opts = { bubbles: true, cancelable: true, view: window, clientX: cx, clientY: cy, button: 0, buttons: 1 };
      try { target.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true, cancelable: true, view: window, clientX: cx, clientY: cy, button: 0, buttons: 1, pointerId: 1, pointerType: 'mouse', isPrimary: true })); } catch (e) {}
      target.dispatchEvent(new MouseEvent('mousedown', opts));
      try { target.dispatchEvent(new PointerEvent('pointerup', { bubbles: true, cancelable: true, view: window, clientX: cx, clientY: cy, button: 0, buttons: 0, pointerId: 1, pointerType: 'mouse', isPrimary: true })); } catch (e) {}
      target.dispatchEvent(new MouseEvent('mouseup', { bubbles: true, cancelable: true, view: window, clientX: cx, clientY: cy, button: 0, buttons: 0 }));
      target.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window, clientX: cx, clientY: cy, button: 0, buttons: 0 }));
      return true;
    } catch (e) {
      try { el.click(); return true; } catch (e2) { return false; }
    }
  }

  function clickOnce(el) {
    if (!el) return false;
    var target = el.closest('button, [role="button"]') || el;
    try {
      if (typeof target.click === 'function') { target.click(); return true; }
    } catch (e) {}
    return clickEl(target, true);
  }

  function isLoggedIn() {
    return !!(document.querySelector('#pane-side') || document.querySelector('[data-testid="chat-list"]') || document.querySelector('[data-icon="new-chat-outline"]') || document.querySelector('[data-icon="chats-filled"]'));
  }

  function isLikelySubtitle(raw) {
    var t = norm(raw);
    if (!t) return true;
    return (t.indexOf('click here for') >= 0 || t.indexOf('klik di sini untuk') >= 0 || t.indexOf('tap here for') >= 0 || t.indexOf('ketuk di sini untuk') >= 0 || t.indexOf('last seen') >= 0 || t.indexOf('terakhir dilihat') >= 0 || t === 'online' || t === 'typing...' || t === 'mengetik...' || t.indexOf('typing…') >= 0 || t.indexOf('mengetik…') >= 0 || t.indexOf('recording audio') >= 0 || t.indexOf('merekam audio') >= 0);
  }

  function getOpenTitle() {
    var hdr = document.querySelector('#main header');
    if (!hdr) return '';
    var sels = ['[data-testid="conversation-info-header-chat-title"]', 'div[role="button"] span[dir="auto"][title]', 'div[role="button"] span[dir="auto"]'];
    for (var s = 0; s < sels.length; s++) {
      var list = hdr.querySelectorAll(sels[s]);
      for (var i = 0; i < list.length; i++) {
        var raw = (list[i].getAttribute('title') || list[i].textContent || '').trim();
        if (raw && !isLikelySubtitle(raw)) return raw;
      }
    }
    var fb = hdr.querySelectorAll('span[title], h1, h2');
    for (var j = 0; j < fb.length; j++) {
      var r2 = (fb[j].getAttribute('title') || fb[j].textContent || '').trim();
      if (r2 && !isLikelySubtitle(r2)) return r2;
    }
    return '';
  }

  function isOpenMatching(name) {
    var actual = norm(getOpenTitle());
    var target = norm(name);
    if (!actual || !target) return false;
    return actual === target || (target.length >= 2 && actual.indexOf(target) >= 0);
  }

  function hasComposer() {
    return !!(document.querySelector('#main footer div[contenteditable="true"][role="textbox"]') || document.querySelector('#main footer [data-testid="conversation-compose-box-input"]') || document.querySelector('#main footer div[contenteditable="true"]'));
  }

  function extractRowTitle(row) {
    if (!row) return null;
    var exp = row.querySelector('[data-testid="cell-frame-title"] span[title], [data-testid="cell-frame-title"] span[dir="auto"], [data-testid="cell-frame-title"]');
    if (exp) {
      var et = (exp.getAttribute('title') || exp.textContent || '').trim();
      if (et) return { text: et, el: exp };
    }
    var spans = row.querySelectorAll('span[title]');
    for (var i = 0; i < spans.length; i++) {
      var sp = spans[i];
      if (sp.closest('[data-testid="cell-frame-secondary"]') || sp.closest('[data-testid="last-msg-status"]') || sp.closest('[data-testid="msg-meta"]') || sp.closest('.matched-text')) continue;
      var txt = (sp.getAttribute('title') || '').trim();
      if (!txt) continue;
      if (/^\d{1,2}[:.]\d{2}(\s?[ap]m)?$/i.test(txt)) continue;
      if (/^\d+$/.test(txt)) continue;
      return { text: txt, el: sp };
    }
    return null;
  }

  function findRow(name) {
    var target = norm(name);
    var pane = document.querySelector('#pane-side');
    if (!pane || !target) return null;
    var rows = pane.querySelectorAll('[role="row"], [role="listitem"], [data-testid="cell-frame-container"]');
    var exact = null;
    var partial = null;
    var seen = [];
    for (var i = 0; i < rows.length; i++) {
      var row = rows[i].closest('[data-testid="cell-frame-container"]') || rows[i];
      if (seen.indexOf(row) >= 0) continue;
      seen.push(row);
      var cand = extractRowTitle(row);
      if (!cand) continue;
      var tn = norm(cand.text);
      if (!tn) continue;
      if (tn === target) { exact = { row: row, titleEl: cand.el, title: cand.text }; break; }
      if (!partial && target.length >= 2 && tn.indexOf(target) >= 0) partial = { row: row, titleEl: cand.el, title: cand.text };
    }
    return exact || partial;
  }

  function setSearchValue(el, val) {
    if (!el) return;
    el.focus();
    var str = String(val || '');
    var tag = String(el.tagName || '').toLowerCase();
    if (tag === 'input' || tag === 'textarea') {
      try {
        var proto = tag === 'textarea' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
        var desc = Object.getOwnPropertyDescriptor(proto, 'value');
        if (desc && desc.set) desc.set.call(el, str); else el.value = str;
      } catch (e) { el.value = str; }
      try { el.dispatchEvent(new Event('input', { bubbles: true })); } catch (e) {}
      try { el.dispatchEvent(new Event('change', { bubbles: true })); } catch (e) {}
      try { el.dispatchEvent(new InputEvent('input', { bubbles: true, data: str, inputType: str ? 'insertText' : 'deleteContentBackward' })); } catch (e) {}
      return;
    }
    try {
      var sel = window.getSelection();
      var range = document.createRange();
      range.selectNodeContents(el);
      sel.removeAllRanges();
      sel.addRange(range);
      document.execCommand('delete', false, null);
    } catch (e) {}
    if (str) { try { document.execCommand('insertText', false, str); } catch (e) {} }
    try { el.dispatchEvent(new InputEvent('input', { bubbles: true, data: str, inputType: str ? 'insertText' : 'deleteContentBackward' })); } catch (e) {}
  }

  function findSearchInput() {
    var sels = ['#side input[type="text"]', '#side input[type="search"]', '#side input[role="textbox"]', 'input[data-testid="chat-list-search"]', 'input[aria-label*="Search" i]', 'input[aria-label*="Cari" i]', 'input[placeholder*="Search" i]', 'input[placeholder*="Cari" i]', '#side [contenteditable="true"][data-tab="3"]', '[data-testid="chat-list-search"]', '#side div[contenteditable="true"][role="textbox"]', '#side div[contenteditable="true"]'];
    for (var s = 0; s < sels.length; s++) {
      var c = document.querySelector(sels[s]);
      if (c) {
        var r = c.getBoundingClientRect();
        if (r.width > 0 && r.height > 0) return c;
      }
    }
    return null;
  }

  async function ensureSearchInput() {
    var el = findSearchInput();
    if (el) return el;
    var bs = ['#side button[aria-label*="Search" i]', '#side button[aria-label*="Cari" i]', 'button[data-testid="chat-list-search"]', '#side span[data-icon="search"]'];
    for (var i = 0; i < bs.length; i++) {
      var b = document.querySelector(bs[i]);
      if (b) { clickEl(b, false); await sleep(300); el = findSearchInput(); if (el) return el; }
    }
    return null;
  }

  function clearSearchUi(searchEl) {
    try {
      var cancelBtn = document.querySelector('#side button[aria-label*="Cancel" i], #side button[aria-label*="Batal" i], #side button[aria-label*="Clear" i], #side button[aria-label*="Hapus" i], #side span[data-icon="x-alt"], #side span[data-icon="search-back"], #side span[data-icon="back"]');
      if (cancelBtn) { clickEl(cancelBtn, false); return; }
    } catch (e) {}
    if (searchEl) { try { setSearchValue(searchEl, ''); } catch (e) {} }
  }

  async function waitHeaderMatch(name, timeoutMs) {
    var end = Date.now() + timeoutMs;
    while (Date.now() < end) {
      await sleep(200);
      if (isOpenMatching(name) && hasComposer()) { await sleep(250); return true; }
    }
    return false;
  }

  async function tryOpenMatch(match, name) {
    if (!match) return false;
    clickEl(match.row, false);
    if (await waitHeaderMatch(name, 2200)) return true;
    if (match.titleEl) {
      clickEl(match.titleEl, true);
      if (await waitHeaderMatch(name, 1800)) return true;
    }
    return false;
  }

  async function openGroup() {
    var cleanName = String(groupName || '').trim();
    if (!norm(cleanName)) return { ok: false, message: 'Nama grup WA kosong.' };
    if (isOpenMatching(cleanName) && hasComposer()) return { ok: true };

    var match = findRow(cleanName);
    if (match) {
      if (await tryOpenMatch(match, cleanName)) return { ok: true };
    }

    var searchEl = await ensureSearchInput();
    if (!searchEl) {
      return { ok: false, message: 'Kolom pencarian WA Web tidak ditemukan & grup "' + cleanName + '" belum terbuka (chat aktif: "' + (getOpenTitle() || '-') + '"). Pengiriman dibatalkan.' };
    }

    setSearchValue(searchEl, cleanName);
    var end = Date.now() + 3600;
    match = null;
    while (Date.now() < end) {
      await sleep(250);
      match = findRow(cleanName);
      if (match) break;
    }
    if (!match) {
      clearSearchUi(searchEl);
      return { ok: false, message: 'Grup "' + cleanName + '" tidak ditemukan saat dicari di WA Web. Pengiriman dibatalkan agar tidak salah kirim.' };
    }

    var opened = await tryOpenMatch(match, cleanName);
    if (!opened) {
      try {
        searchEl.focus();
        searchEl.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true }));
        searchEl.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true }));
        opened = await waitHeaderMatch(cleanName, 2000);
      } catch (e) { opened = false; }
    }

    clearSearchUi(searchEl);
    await sleep(250);

    if (!opened || !isOpenMatching(cleanName)) {
      return { ok: false, message: 'Gagal membuka grup "' + cleanName + '" (chat aktif masih "' + (getOpenTitle() || '-') + '"). Pengiriman dibatalkan agar tidak salah kirim.' };
    }
    return { ok: true };
  }

  function findSendBtn(outsideFooter) {
    var sels = ['[data-testid="send"]', 'button[data-testid="compose-btn-send"]', 'button[aria-label*="Send" i]', 'button[aria-label*="Kirim" i]', '[role="button"][aria-label*="Send" i]', '[role="button"][aria-label*="Kirim" i]', 'span[data-icon="send"]', 'span[data-icon="wds-ic-send-filled"]'];
    if (outsideFooter) {
      var footer = document.querySelector('#main footer');
      for (var i = 0; i < sels.length; i++) {
        var all = document.querySelectorAll(sels[i]);
        for (var j = 0; j < all.length; j++) {
          if (footer && footer.contains(all[j])) continue;
          var r = all[j].getBoundingClientRect();
          if (r.width > 0 && r.height > 0) return all[j];
        }
      }
    }
    var root = document.querySelector('#main footer') || document;
    for (var k = 0; k < sels.length; k++) {
      var n = root.querySelector(sels[k]);
      if (n) {
        var nr = n.getBoundingClientRect();
        if (nr.width > 0 && nr.height > 0) return n;
      }
    }
    return null;
  }

  async function sendText() {
    var composer = document.querySelector('#main footer div[contenteditable="true"][role="textbox"]') || document.querySelector('#main footer [data-testid="conversation-compose-box-input"]') || document.querySelector('#main footer div[contenteditable="true"]');
    if (!composer) return { ok: false, message: 'Kolom pesan WA Web tidak ditemukan.' };
    composer.focus();
    await sleep(120);

    if ((composer.textContent || '').trim().length > 0) {
      try {
        var sel = window.getSelection();
        var range = document.createRange();
        range.selectNodeContents(composer);
        sel.removeAllRanges();
        sel.addRange(range);
        document.execCommand('delete', false, null);
      } catch (e) {}
      await sleep(100);
    }

    var inserted = false;
    try {
      var dt = new DataTransfer();
      dt.setData('text/plain', textContent);
      composer.dispatchEvent(new ClipboardEvent('paste', { clipboardData: dt, bubbles: true, cancelable: true }));
      await sleep(220);
      if ((composer.textContent || '').trim().length > 0) inserted = true;
    } catch (e) {}

    if (!inserted) {
      var lines = String(textContent || '').split(/\r?\n/);
      for (var i = 0; i < lines.length; i++) {
        if (lines[i]) { try { document.execCommand('insertText', false, lines[i]); } catch (e) {} }
        if (i < lines.length - 1) {
          composer.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, shiftKey: true, bubbles: true, cancelable: true }));
        }
      }
      try { composer.dispatchEvent(new InputEvent('input', { bubbles: true })); } catch (e) {}
    }

    await sleep(320);
    var btn = findSendBtn(false);
    if (btn) clickOnce(btn);
    else composer.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true }));
    await sleep(650);
    return { ok: true };
  }

  function findDocInputs() {
    var inputs = Array.prototype.slice.call(document.querySelectorAll('input[type="file"]'));
    var scored = [];
    for (var i = 0; i < inputs.length; i++) {
      var acc = String(inputs[i].getAttribute('accept') || '').trim().toLowerCase();
      var score = 0;
      if (!acc || acc === '*/*' || acc === '*') score = 100;
      else if (acc.indexOf('.txt') >= 0 || acc.indexOf('text/plain') >= 0 || acc.indexOf('text/') >= 0) score = 90;
      else if (acc.indexOf('application/') >= 0) score = 70;
      else if (acc.indexOf('image/') >= 0 && acc.indexOf('*') < 0) score = -10;
      if (score >= 0) scored.push({ inp: inputs[i], score: score });
    }
    scored.sort(function(a, b) { return b.score - a.score; });
    var out = [];
    for (var j = 0; j < scored.length; j++) out.push(scored[j].inp);
    return out;
  }

  function setInputFiles(inp, fileList) {
    if (!inp) return false;
    try {
      var desc = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'files');
      if (desc && desc.set) desc.set.call(inp, fileList); else inp.files = fileList;
      inp.dispatchEvent(new Event('input', { bubbles: true }));
      inp.dispatchEvent(new Event('change', { bubbles: true }));
      return true;
    } catch (e) {
      try { inp.files = fileList; inp.dispatchEvent(new Event('change', { bubbles: true })); return true; } catch (e2) { return false; }
    }
  }

  function findPreviewSendBtn() {
    var footer = document.querySelector('#main footer');
    var side = document.querySelector('#side');
    var sels = ['[data-testid="send"]', 'div[role="button"][aria-label*="Send" i]', 'div[role="button"][aria-label*="Kirim" i]', 'button[aria-label*="Send" i]', 'button[aria-label*="Kirim" i]', 'span[data-icon="wds-ic-send-filled"]', 'span[data-icon="send"]'];
    for (var i = 0; i < sels.length; i++) {
      var all = document.querySelectorAll(sels[i]);
      for (var j = all.length - 1; j >= 0; j--) {
        var n = all[j];
        if ((footer && footer.contains(n)) || (side && side.contains(n))) continue;
        var r = n.getBoundingClientRect();
        if (r.width > 0 && r.height > 0) return n;
      }
    }
    return null;
  }

  async function waitPreviewSend(timeoutMs) {
    var end = Date.now() + timeoutMs;
    while (Date.now() < end) {
      await sleep(250);
      var sb = findPreviewSendBtn();
      if (sb) {
        await sleep(450);
        clickOnce(sb);
        var closeEnd = Date.now() + 2000;
        while (Date.now() < closeEnd) {
          await sleep(200);
          if (!findPreviewSendBtn()) break;
        }
        await sleep(400);
        return true;
      }
    }
    return false;
  }

  function isAttachMenuVisible() {
    var sels = ['li[data-animate-dropdown-item="true"] [data-icon*="doc" i]', '[data-icon="attach-document"]', '[data-icon="document-filled-refreshed"]', '[aria-label*="Document" i]', '[aria-label*="Dokumen" i]'];
    for (var i = 0; i < sels.length; i++) {
      var el = document.querySelector(sels[i]);
      if (el) {
        var r = el.getBoundingClientRect();
        if (r.width > 0 && r.height > 0) return true;
      }
    }
    return false;
  }

  function closeAttachMenu() {
    try {
      document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true }));
    } catch (e) {}
  }

  async function sendFile() {
    try {
      var bin = atob(fileBase64 || '');
      var bytes = new Uint8Array(bin.length);
      for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
      var file = new File([bytes], fileName || 'laporan_status_data.txt', { type: 'text/plain;charset=utf-8' });
      var dt = new DataTransfer();
      dt.items.add(file);

      // Strategy 1: paste File onto composer
      var composer = document.querySelector('#main footer div[contenteditable="true"][role="textbox"]') || document.querySelector('#main footer [data-testid="conversation-compose-box-input"]') || document.querySelector('#main footer div[contenteditable="true"]');
      if (composer) {
        try {
          composer.focus();
          await sleep(100);
          composer.dispatchEvent(new ClipboardEvent('paste', { clipboardData: dt, bubbles: true, cancelable: true }));
          if (await waitPreviewSend(2600)) return { ok: true };
        } catch (e) {}
      }

      // Strategy 2: already-present document input[type="file"]
      var inps = findDocInputs();
      for (var k = 0; k < inps.length; k++) {
        if (findPreviewSendBtn()) break;
        if (setInputFiles(inps[k], dt.files)) {
          if (await waitPreviewSend(2800)) return { ok: true };
        }
      }

      // Strategy 3: single-click attach menu, then inject into mounted document input
      if (!isAttachMenuVisible()) {
        var attachSels = ['#main footer button[aria-label*="Attach" i]', '#main footer button[aria-label*="Lampirkan" i]', '#main footer button[title*="Attach" i]', '#main footer button[title*="Lampirkan" i]', '#main footer span[data-icon="plus-rounded"]', '#main footer span[data-icon="plus"]', '#main footer span[data-icon="clip"]', '#main footer span[data-icon="attach-menu-plus"]'];
        for (var s = 0; s < attachSels.length; s++) {
          var ab = document.querySelector(attachSels[s]);
          if (ab) {
            var ar = ab.getBoundingClientRect();
            if (ar.width > 0 && ar.height > 0) { clickOnce(ab); await sleep(550); break; }
          }
        }
      }
      inps = findDocInputs();
      for (var m = 0; m < inps.length; m++) {
        if (findPreviewSendBtn()) break;
        if (setInputFiles(inps[m], dt.files)) {
          if (await waitPreviewSend(3500)) { closeAttachMenu(); return { ok: true }; }
        }
      }
      closeAttachMenu();

      // Strategy 4: drag & drop onto #main and #main footer
      var targets = [document.querySelector('#main'), document.querySelector('#main footer')];
      for (var t = 0; t < targets.length; t++) {
        if (!targets[t]) continue;
        try {
          targets[t].dispatchEvent(new DragEvent('dragenter', { bubbles: true, cancelable: true, dataTransfer: dt }));
          targets[t].dispatchEvent(new DragEvent('dragover', { bubbles: true, cancelable: true, dataTransfer: dt }));
          targets[t].dispatchEvent(new DragEvent('drop', { bubbles: true, cancelable: true, dataTransfer: dt }));
          if (await waitPreviewSend(3000)) return { ok: true };
        } catch (e) {}
      }

      return { ok: false, message: 'Gagal melampirkan file .txt di WebView WA Android. Gunakan mode Teks Langsung.' };
    } catch (e) {
      return { ok: false, message: 'Lampiran file tidak didukung di WebView ini: ' + (e.message || 'error') };
    }
  }

  try {
    if (window.__gformWaReportBusy) {
      reply(false, false, false, 'Pengiriman laporan WA sebelumnya masih berlangsung.');
      return;
    }
    window.__gformWaReportBusy = true;
    if (!isLoggedIn()) {
      reply(false, false, false, 'WA Web belum login.');
      return;
    }
    var openRes = await openGroup();
    if (!openRes.ok) {
      reply(false, false, false, openRes.message);
      return;
    }
    var wantText = (format === 'TEXT' || format === 'BOTH');
    var wantFile = (format === 'FILE' || format === 'BOTH');
    var sentText = false;
    var sentFile = false;
    var errs = [];
    if (wantText) {
      if (!isOpenMatching(groupName)) {
        errs.push('Chat aktif berubah ke "' + (getOpenTitle() || '-') + '", pengiriman teks dibatalkan.');
      } else {
        var tr = await sendText();
        if (tr.ok) sentText = true; else errs.push(tr.message);
      }
    }
    if (wantFile) {
      if (sentText) await sleep(500);
      if (!isOpenMatching(groupName)) {
        errs.push('Chat aktif berubah ke "' + (getOpenTitle() || '-') + '", pengiriman file dibatalkan.');
      } else {
        var fr = await sendFile();
        if (fr.ok) sentFile = true; else errs.push(fr.message);
      }
    }
    var ok = (wantText ? sentText : true) && (wantFile ? sentFile : true) && (sentText || sentFile);
    var parts = [];
    if (sentText) parts.push('teks');
    if (sentFile) parts.push('file .txt');
    var msg = ok ? ('Terkirim (' + parts.join(' + ') + ') ke grup "' + groupName + '".') : (errs.join(' | ') || 'Gagal mengirim ke grup "' + groupName + '".');
    reply(ok, sentText, sentFile, msg);
  } catch (err) {
    reply(false, false, false, String(err && err.message ? err.message : 'Error mengirim ke WA Web'));
  } finally {
    window.__gformWaReportBusy = false;
  }
})();
""".trimIndent()
    }

    fun reload() {
        runOnMain {
            getOrCreateWebView().reload()
        }
    }

    fun canGoBack(): Boolean = webView?.canGoBack() == true

    fun goBack() {
        runOnMain {
            webView?.goBack()
        }
    }

    fun resetSession() {
        runOnMain {
            val wv = webView
            ProfileWebViewHelper.clearWaWebSession(wv)
            onStatusChanged(false, "Sesi direset")
            wv?.loadUrl(WHATSAPP_WEB_URL)
        }
    }

    fun destroy() {
        runOnMain {
            screenContainer = null
            screenInteractive = false
            activityHiddenContainer = null
            overlayKeeperContainer = null
            webView?.let { wv ->
                runCatching {
                    wv.stopLoading()
                    (wv.parent as? ViewGroup)?.removeView(wv)
                    wv.destroy()
                }
            }
            webView = null
            mutableContext = null
            _isBootstrapped.value = false
            _loadProgress.value = 0
            onStatusChanged(false, "Ditutup")
        }
    }
}
