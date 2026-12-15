package com.example.ui.screens

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.repository.WaLinkSourceMode
import com.example.engine.BotMoodState
import com.example.engine.ProfileWebViewHelper
import com.example.ui.overlay.BotMoodEmoteCanvas
import com.example.ui.theme.AmberGold
import com.example.ui.theme.CoralRed
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NeonEmerald
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalPanel
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.viewmodel.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private const val WHATSAPP_WEB_URL = "https://web.whatsapp.com/"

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
  if (window.__gformWaWebInstalled) {
    if (typeof window.__gformWaScanNow === 'function') window.__gformWaScanNow();
    return;
  }
  window.__gformWaWebInstalled = true;

  var seenUrls = {};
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
      var row = el.closest('[role="listitem"], [data-testid="cell-frame-container"]');
      if (row) {
        var titleEl = row.querySelector('span[title]');
        if (titleEl && titleEl.getAttribute('title')) {
          return titleEl.getAttribute('title').trim().slice(0, 40);
        }
      }
    } catch(e) {}
    return 'WA Web';
  }

  function reportUrl(rawUrl, sender) {
    if (!rawUrl || typeof rawUrl !== 'string') return;
    var url = rawUrl.replace(/[),.;]+$/, '').trim();
    if (!/^https?:\/\//i.test(url)) return;
    var now = Date.now();
    var prev = seenUrls[url] || 0;
    if (now - prev < 30000) return;
    seenUrls[url] = now;
    try {
      if (window.AndroidWaWeb) {
        window.AndroidWaWeb.onLinkDetected(url, sender || 'WA Web');
      }
    } catch(e) {}
  }

  function scanWaDom() {
    detectLoginState();
    var roots = [];
    var mainEl = document.querySelector('#main');
    var paneEl = document.querySelector('#pane-side');
    if (mainEl) roots.push(mainEl);
    if (paneEl) roots.push(paneEl);
    if (roots.length === 0) return;

    var urlRegex = /https?:\/\/[^\s<>"'\)]+/gi;
    roots.forEach(function(root) {
      var anchors = root.querySelectorAll('a[href]');
      for (var i = 0; i < anchors.length; i++) {
        var href = anchors[i].getAttribute('href') || anchors[i].href || '';
        if (/^https?:\/\//i.test(href)) {
          reportUrl(href, extractRowSender(anchors[i]));
        }
      }
      var textNodes = root.querySelectorAll('.selectable-text, [data-testid="msg-container"], [data-testid="cell-frame-secondary"], span[dir="ltr"], span[dir="auto"]');
      for (var j = 0; j < textNodes.length; j++) {
        var txt = textNodes[j].innerText || textNodes[j].textContent || '';
        if (!txt || txt.indexOf('http') === -1) continue;
        var matches = txt.match(urlRegex);
        if (matches) {
          var sender = extractRowSender(textNodes[j]);
          for (var k = 0; k < matches.length; k++) {
            reportUrl(matches[k], sender);
          }
        }
      }
    });
  }

  window.__gformWaScanNow = scanWaDom;
  window.__gformWaClearAndScan = function() {
    seenUrls = {};
    scanWaDom();
  };

  function scheduleScan() {
    if (scanTimer) return;
    scanTimer = setTimeout(function() {
      scanTimer = null;
      scanWaDom();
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

  setInterval(scanWaDom, 1200);
  scanWaDom();
})();
""".trimIndent()

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WaWebScreen(
    isVisible: Boolean,
    viewModel: MainViewModel,
    onBackToHud: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val isWaWebConnected by viewModel.isWaWebConnected.collectAsStateWithLifecycle()
    val waWebStatusDetail by viewModel.waWebStatusDetail.collectAsStateWithLifecycle()
    val isBurstRunning by viewModel.isBurstRunning.collectAsStateWithLifecycle()
    val botMoodState by viewModel.botMoodState.collectAsStateWithLifecycle()
    val scanResetSignal by viewModel.waWebScanResetSignal.collectAsStateWithLifecycle()

    var loadProgress by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var showLogoutDialog by remember { mutableStateOf(false) }

    val effectiveMood = when {
        isBurstRunning -> BotMoodState.RUNNING
        settings.isWatcherArmed -> BotMoodState.WATCHING
        else -> botMoodState
    }

    BackHandler(enabled = isVisible) {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            onBackToHud()
        }
    }

    LaunchedEffect(scanResetSignal, webViewRef) {
        if (scanResetSignal > 0L) {
            webViewRef?.evaluateJavascript(
                "if (window.__gformWaClearAndScan) { window.__gformWaClearAndScan(); }",
                null
            )
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.let { wv ->
                runCatching {
                    wv.stopLoading()
                    (wv.parent as? ViewGroup)?.removeView(wv)
                    wv.destroy()
                }
            }
            webViewRef = null
            viewModel.updateWaWebStatus(false, "Ditutup")
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg)
    ) {
        // Compact Top Controls for WA Web
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(TerminalPanel)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when (effectiveMood) {
                    BotMoodState.HAPPY, BotMoodState.SAD -> {
                        BotMoodEmoteCanvas(moodState = effectiveMood, size = 22.dp)
                    }
                    else -> {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        isBurstRunning -> AmberGold
                                        isWaWebConnected -> NeonEmerald
                                        else -> AmberGold
                                    }
                                )
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isWaWebConnected) "WA Web • Terhubung" else "WA Web • Login",
                        style = MaterialTheme.typography.titleSmall,
                        color = if (isWaWebConnected) NeonEmerald else TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "$waWebStatusDetail • Sumber: ${settings.resolvedLinkSource.label}",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                val watcherActive = settings.isWatcherArmed || isBurstRunning
                Button(
                    onClick = {
                        if (watcherActive) viewModel.stopWatcher() else viewModel.startWatcher()
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("wa_web_watcher_toggle_btn"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (watcherActive) CoralRed else NeonEmerald,
                        contentColor = if (watcherActive) Color.White else ObsidianBg
                    )
                ) {
                    Icon(
                        imageVector = if (watcherActive) Icons.Default.Stop else Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (watcherActive) "Stop" else "Mulai",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                IconButton(
                    onClick = {
                        webViewRef?.reload()
                        Toast.makeText(context, "Memuat ulang WA Web...", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier
                        .size(36.dp)
                        .testTag("wa_web_reload_btn")
                ) {
                    Icon(Icons.Default.Refresh, "Muat ulang WA Web", tint = ElectricCyan, modifier = Modifier.size(18.dp))
                }

                IconButton(
                    onClick = { showLogoutDialog = true },
                    modifier = Modifier
                        .size(36.dp)
                        .testTag("wa_web_logout_btn")
                ) {
                    Icon(Icons.Default.Logout, "Reset sesi WA Web", tint = CoralRed, modifier = Modifier.size(18.dp))
                }
            }

            if (!settings.usesWaWebSource) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = AmberGold.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, AmberGold.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            viewModel.setWaLinkSourceMode(WaLinkSourceMode.WA_WEB)
                            Toast.makeText(context, "Sumber link diubah ke WA Web", Toast.LENGTH_SHORT).show()
                        }
                        .testTag("wa_web_enable_source_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Sumber saat ini masih 'WA Android'. Ketuk untuk aktifkan mode WA Web.",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = AmberGold,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "AKTIFKAN",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            color = NeonEmerald
                        )
                    }
                }
            } else if (!isWaWebConnected) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = ElectricCyan.copy(alpha = 0.1f),
                    border = BorderStroke(1.dp, TerminalBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Login di 1 HP: ketuk 'Tautkan dengan nomor telepon' di halaman WA Web lalu masukkan kodenya di WhatsApp Anda, atau scan QR dari HP lain.",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = ElectricCyan,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }

        if (loadProgress in 1..99) {
            LinearProgressIndicator(
                progress = { loadProgress / 100f },
                modifier = Modifier.fillMaxWidth(),
                color = NeonEmerald,
                trackColor = TerminalPanel
            )
        }

        // Persistent Isolated WA Web Container
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        ProfileWebViewHelper.configureWebViewForWaWeb(this)

                        addJavascriptInterface(
                            WaWebJsBridge(
                                onStatus = { loggedIn, detail ->
                                    scope.launch(Dispatchers.Main) {
                                        viewModel.updateWaWebStatus(loggedIn, detail)
                                    }
                                },
                                onLink = { url, sender ->
                                    scope.launch(Dispatchers.Main) {
                                        viewModel.onWaWebLinkCaptured(url, sender)
                                    }
                                }
                            ),
                            "AndroidWaWeb"
                        )

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                loadProgress = newProgress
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
                                    viewModel.onWaWebLinkCaptured(target, "Klik WA Web")
                                    return true
                                }
                                // Keep WhatsApp domains inside WA Web WebView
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

                        webViewRef = this
                        loadUrl(WHATSAPP_WEB_URL)
                    }
                }
            )
        }
    }

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text("Reset Sesi WA Web?") },
            text = {
                Text("Sesi login WhatsApp Web di aplikasi akan dihapus sehingga Anda bisa login ulang atau ganti akun WA.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showLogoutDialog = false
                        ProfileWebViewHelper.clearWaWebSession(webViewRef)
                        viewModel.updateWaWebStatus(false, "Sesi direset")
                        scope.launch {
                            viewModel.settingsStore.setWaWebWasLoggedIn(false)
                        }
                        webViewRef?.loadUrl(WHATSAPP_WEB_URL)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CoralRed)
                ) {
                    Text("Reset & Logout")
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) {
                    Text("Batal")
                }
            }
        )
    }
}
