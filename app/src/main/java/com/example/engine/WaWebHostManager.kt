package com.example.engine

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.os.Handler
import android.os.Looper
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

private const val WHATSAPP_WEB_URL = "https://web.whatsapp.com/"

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
    private val onLink: (String, String) -> Unit
) {
    @JavascriptInterface
    fun onLoginStateChanged(loggedIn: Boolean, detail: String) {
        onStatus(loggedIn, detail)
    }

    @JavascriptInterface
    fun onLinkDetected(url: String, sender: String) {
        onLink(url, sender)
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
