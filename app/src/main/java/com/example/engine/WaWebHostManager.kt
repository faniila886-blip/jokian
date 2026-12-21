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
                it(WaReportSendResult(ok = false, message = "Timeout menunggu WA Web mengirim laporan (25 detik)."))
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

            mainHandler.postDelayed(timeoutRunnable, 25_000L)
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

  function clickEl(el) {
    if (!el) return false;
    try {
      var target = el.closest('button, [role="button"], [role="listitem"], [role="row"]') || el;
      var rect = target.getBoundingClientRect();
      var opts = { bubbles: true, cancelable: true, view: window, clientX: rect.left + Math.max(1, rect.width / 2), clientY: rect.top + Math.max(1, rect.height / 2) };
      target.dispatchEvent(new MouseEvent('mousedown', opts));
      target.dispatchEvent(new MouseEvent('mouseup', opts));
      target.click();
      return true;
    } catch (e) {
      try { el.click(); return true; } catch (e2) { return false; }
    }
  }

  function isLoggedIn() {
    return !!(document.querySelector('#pane-side') || document.querySelector('[data-testid="chat-list"]') || document.querySelector('[data-icon="new-chat-outline"]') || document.querySelector('[data-icon="chats-filled"]'));
  }

  function getOpenTitle() {
    var hdr = document.querySelector('#main header');
    if (!hdr) return '';
    var t = hdr.querySelector('span[title], [data-testid="conversation-info-header-chat-title"]');
    return t ? (t.getAttribute('title') || t.textContent || '').trim() : '';
  }

  function findRow(name) {
    var target = norm(name);
    var pane = document.querySelector('#pane-side');
    if (!pane || !target) return null;
    var nodes = pane.querySelectorAll('span[title]');
    var partial = null;
    for (var i = 0; i < nodes.length; i++) {
      var title = norm(nodes[i].getAttribute('title'));
      if (!title) continue;
      var row = nodes[i].closest('[role="listitem"], [role="row"], [data-testid="cell-frame-container"]') || nodes[i];
      if (title === target) return row;
      if (!partial && title.indexOf(target) >= 0) partial = row;
    }
    return partial;
  }

  function setEditable(el, val) {
    if (!el) return;
    el.focus();
    try {
      var sel = window.getSelection();
      var range = document.createRange();
      range.selectNodeContents(el);
      sel.removeAllRanges();
      sel.addRange(range);
      document.execCommand('delete', false, null);
    } catch (e) {}
    try { document.execCommand('insertText', false, val); } catch (e) {}
    try { el.dispatchEvent(new InputEvent('input', { bubbles: true, data: val, inputType: 'insertText' })); } catch (e) {}
  }

  async function openGroup() {
    var target = norm(groupName);
    if (!target) return { ok: false, message: 'Nama grup WA kosong.' };
    var cur = norm(getOpenTitle());
    if (cur && (cur === target || cur.indexOf(target) >= 0)) return { ok: true };

    var row = findRow(groupName);
    if (row) {
      clickEl(row);
      await sleep(750);
      if (document.querySelector('#main footer')) return { ok: true };
    }

    var searchSels = ['#side [contenteditable="true"][data-tab="3"]', '[data-testid="chat-list-search"]', '#side div[contenteditable="true"][role="textbox"]', '#side div[contenteditable="true"]'];
    var searchEl = null;
    for (var s = 0; s < searchSels.length; s++) {
      var c = document.querySelector(searchSels[s]);
      if (c) { searchEl = c; break; }
    }
    if (!searchEl) return { ok: false, message: 'Grup "' + groupName + '" tidak terlihat & kolom pencarian WA tidak ditemukan.' };

    setEditable(searchEl, groupName);
    var end = Date.now() + 2800;
    while (Date.now() < end) {
      await sleep(250);
      row = findRow(groupName);
      if (row) break;
    }
    if (!row) {
      setEditable(searchEl, '');
      return { ok: false, message: 'Grup "' + groupName + '" tidak ditemukan di WA Web.' };
    }

    clickEl(row);
    var openEnd = Date.now() + 3000;
    while (Date.now() < openEnd) {
      await sleep(200);
      var ot = norm(getOpenTitle());
      if (document.querySelector('#main footer div[contenteditable="true"]') && (ot === target || ot.indexOf(target) >= 0 || Date.now() > openEnd - 800)) break;
    }
    try {
      var cancelBtn = document.querySelector('#side button[aria-label*="Cancel" i], #side button[aria-label*="Batal" i], #side span[data-icon="x-alt"]');
      if (cancelBtn) clickEl(cancelBtn);
    } catch (e) {}
    await sleep(300);
    return document.querySelector('#main') ? { ok: true } : { ok: false, message: 'Gagal membuka grup "' + groupName + '".' };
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
    if (btn) clickEl(btn);
    else composer.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true }));
    await sleep(600);
    return { ok: true };
  }

  function pickDocInput() {
    var inputs = Array.prototype.slice.call(document.querySelectorAll('input[type="file"]'));
    if (inputs.length === 0) return null;
    for (var i = 0; i < inputs.length; i++) {
      var acc = String(inputs[i].getAttribute('accept') || '').trim().toLowerCase();
      if (!acc || acc === '*/*' || acc === '*' || acc.indexOf('text/') >= 0 || acc.indexOf('.txt') >= 0) return inputs[i];
    }
    for (var j = 0; j < inputs.length; j++) {
      var a2 = String(inputs[j].getAttribute('accept') || '').trim().toLowerCase();
      if (!(a2.indexOf('image/') >= 0 && a2.indexOf('*') < 0)) return inputs[j];
    }
    return inputs[0];
  }

  async function waitPreviewSend(timeoutMs) {
    var end = Date.now() + timeoutMs;
    while (Date.now() < end) {
      await sleep(250);
      var sb = findSendBtn(true);
      if (sb) {
        await sleep(350);
        clickEl(sb);
        await sleep(600);
        return true;
      }
    }
    return false;
  }

  async function sendFile() {
    try {
      var bin = atob(fileBase64 || '');
      var bytes = new Uint8Array(bin.length);
      for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
      var file = new File([bytes], fileName || 'laporan_status_data.txt', { type: 'text/plain;charset=utf-8' });
      var dt = new DataTransfer();
      dt.items.add(file);

      var attachSels = ['#main footer button[aria-label*="Attach" i]', '#main footer button[aria-label*="Lampirkan" i]', '#main footer button[title*="Attach" i]', '#main footer button[title*="Lampirkan" i]', '#main footer span[data-icon="plus"]', '#main footer span[data-icon="plus-rounded"]', '#main footer span[data-icon="clip"]', '#main footer span[data-icon="attach-menu-plus"]'];
      for (var s = 0; s < attachSels.length; s++) {
        var ab = document.querySelector(attachSels[s]);
        if (ab) { clickEl(ab); await sleep(450); break; }
      }
      var inp = pickDocInput();
      if (inp) {
        try {
          inp.files = dt.files;
          inp.dispatchEvent(new Event('input', { bubbles: true }));
          inp.dispatchEvent(new Event('change', { bubbles: true }));
          if (await waitPreviewSend(4000)) return { ok: true };
        } catch (e) {}
      }
      var mainEl = document.querySelector('#main');
      if (mainEl) {
        try {
          mainEl.dispatchEvent(new DragEvent('dragenter', { bubbles: true, cancelable: true, dataTransfer: dt }));
          mainEl.dispatchEvent(new DragEvent('dragover', { bubbles: true, cancelable: true, dataTransfer: dt }));
          mainEl.dispatchEvent(new DragEvent('drop', { bubbles: true, cancelable: true, dataTransfer: dt }));
          if (await waitPreviewSend(3500)) return { ok: true };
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
      var tr = await sendText();
      if (tr.ok) sentText = true; else errs.push(tr.message);
    }
    if (wantFile) {
      if (sentText) await sleep(500);
      var fr = await sendFile();
      if (fr.ok) sentFile = true; else errs.push(fr.message);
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
