package com.example.ui.screens

import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cookie
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.engine.GoogleAuthHelper
import com.example.engine.ProfileWebViewHelper
import com.example.ui.theme.AmberGold
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NeonEmerald
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TerminalPanel
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.viewmodel.MainViewModel
import kotlinx.coroutines.delay
import org.json.JSONObject

private const val DEFAULT_DOCS_AUTH_URL = "https://docs.google.com/forms/u/0/"
private const val GOOGLE_LOGIN_URL = "https://accounts.google.com"

@Composable
fun ProfileBrowserScreen(
    profileId: Long,
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current

    val profileFlow = remember(profileId) { viewModel.repository.observeProfile(profileId) }
    val profile by profileFlow.collectAsStateWithLifecycle(initialValue = null)

    var addressText by remember { mutableStateOf(DEFAULT_DOCS_AUTH_URL) }
    var currentUrl by remember { mutableStateOf(DEFAULT_DOCS_AUTH_URL) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var detectedEmail by remember { mutableStateOf("") }
    var detectedOuid by remember { mutableStateOf("") }
    var lastAutoSignature by remember { mutableStateOf("") }
    var liveCookieReady by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    BackHandler {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            onBack()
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
        }
    }

    val currentProfile = profile
    if (currentProfile == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.Center
        ) {
            Text("Memuat session profile...")
        }
        return
    }

    fun inspectDomMetadata(wv: WebView?, onDone: (email: String, ouid: String) -> Unit = { _, _ -> }) {
        if (wv == null) {
            onDone(detectedEmail, detectedOuid)
            return
        }
        val js = """
            (function(){
              var email = '';
              var el = document.querySelector('[data-email]');
              if (el) email = el.getAttribute('data-email') || '';
              if (!email) {
                var aria = document.querySelector('a[aria-label*="@gmail.com"], div[aria-label*="@gmail.com"]');
                if (aria) {
                  var m = (aria.getAttribute('aria-label') || '').match(/[a-zA-Z0-9._%+-]+@gmail\.com/i);
                  if (m) email = m[0];
                }
              }
              if (!email) {
                var html = document.documentElement ? document.documentElement.innerHTML : '';
                var gm = html.match(/[a-zA-Z0-9._%+-]+@gmail\.com/i);
                if (gm) email = gm[0];
              }
              var ouid = '';
              try {
                if (window.WIZ_global_data && window.WIZ_global_data['docs-pid']) {
                  ouid = String(window.WIZ_global_data['docs-pid']);
                }
              } catch(e){}
              if (!ouid) {
                var html2 = document.documentElement ? document.documentElement.innerHTML : '';
                var om = html2.match(/"(?:ouid|docs-pid|S06Grb)"\s*:\s*"(\d+)"/);
                if (om) ouid = om[1];
              }
              return JSON.stringify({email: email, ouid: ouid});
            })();
        """.trimIndent()
        wv.evaluateJavascript(js) { rawResult ->
            runCatching {
                val cleaned = rawResult
                    ?.trim()
                    ?.removeSurrounding("\"")
                    ?.replace("\\\"", "\"")
                    ?.replace("\\\\", "\\")
                if (!cleaned.isNullOrBlank() && cleaned != "null") {
                    val obj = JSONObject(cleaned)
                    val em = obj.optString("email", "").trim()
                    val ou = obj.optString("ouid", "").trim()
                    if (em.isNotBlank()) detectedEmail = em
                    if (ou.isNotBlank()) detectedOuid = ou
                }
            }
            onDone(detectedEmail, detectedOuid)
        }
    }

    fun captureCurrentSession(showToast: Boolean, autoOnlyIfChanged: Boolean) {
        val extracted = ProfileWebViewHelper.extractGoogleCookies(currentProfile, currentUrl)
        val hasAuth = extracted.hasAuthCookies()
        liveCookieReady = hasAuth
        val authUser = GoogleAuthHelper.extractAuthUserFromUrl(currentUrl, currentProfile.authUser)
        val emailToSave = detectedEmail.ifBlank { currentProfile.googleEmail }
        val ouidToSave = detectedOuid.ifBlank { currentProfile.ouid }

        val sig = "${extracted.sapisid}|${extracted.sapisid1p}|${extracted.sapisid3p}|$ouidToSave|$emailToSave"
        if (autoOnlyIfChanged && (!hasAuth || sig == lastAutoSignature)) {
            return
        }
        lastAutoSignature = sig

        viewModel.saveGoogleSession(
            profile = currentProfile,
            cookies = extracted.fullCookieHeader,
            email = emailToSave,
            isLoggedIn = hasAuth || emailToSave.isNotBlank(),
            sapisid = extracted.sapisid,
            sapisid1p = extracted.sapisid1p,
            sapisid3p = extracted.sapisid3p,
            ouid = ouidToSave,
            authUser = authUser
        )

        if (showToast) {
            Toast.makeText(
                context,
                if (hasAuth) "Cookies SAPISID tersimpan untuk ${currentProfile.name}!"
                else "Session tersimpan, silakan selesaikan login Google jika SAPISID belum muncul.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    // Periodically inspect cookies & docs metadata so login completion is detected automatically
    LaunchedEffect(currentProfile.id, webViewRef, currentUrl) {
        while (true) {
            delay(1000L)
            val extracted = ProfileWebViewHelper.extractGoogleCookies(currentProfile, currentUrl)
            liveCookieReady = extracted.hasAuthCookies()
            if (extracted.hasAuthCookies() && (
                    currentUrl.contains("docs.google.com") ||
                        currentUrl.contains("myaccount.google.com") ||
                        currentUrl.contains("accounts.google.com")
                    )
            ) {
                inspectDomMetadata(webViewRef) { _, _ ->
                    captureCurrentSession(showToast = false, autoOnlyIfChanged = true)
                }
            }
        }
    }

    fun navigateTo(raw: String) {
        val normalized = raw.trim().let {
            if (it.startsWith("http://") || it.startsWith("https://")) it
            else "https://$it"
        }
        addressText = normalized
        currentUrl = normalized
        focusManager.clearFocus()
        webViewRef?.loadUrl(normalized)
    }

    val isReadyNow = liveCookieReady || currentProfile.hasSapisidAuth()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        // Top Browser Toolbar
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(TerminalPanel)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("browser_back_to_profiles_btn")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Kembali ke daftar akun",
                        tint = TextPrimary
                    )
                }
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(Color(currentProfile.colorHex))
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = currentProfile.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = detectedEmail.ifBlank {
                            currentProfile.googleEmail.ifBlank { "Isolated (${currentProfile.webkitProfileKey})" }
                        },
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = if (isReadyNow) NeonEmerald else TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Button(
                    onClick = {
                        inspectDomMetadata(webViewRef) { _, _ ->
                            captureCurrentSession(showToast = true, autoOnlyIfChanged = false)
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("capture_session_btn"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NeonEmerald,
                        contentColor = ObsidianBg
                    )
                ) {
                    Icon(Icons.Default.BookmarkAdded, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Ambil Cookies", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }

            // Status Banner for SAPISID + OUID
            Surface(
                color = (if (isReadyNow) NeonEmerald else AmberGold).copy(alpha = 0.14f),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (isReadyNow) Icons.Default.CheckCircle else Icons.Default.Cookie,
                        contentDescription = null,
                        tint = if (isReadyNow) NeonEmerald else AmberGold,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = if (isReadyNow) {
                            val ouidInfo = detectedOuid.ifBlank { currentProfile.ouid }.let {
                                if (it.isNotBlank()) " • OUID $it" else ""
                            }
                            "Cookies SAPISID siap untuk tembak API$ouidInfo"
                        } else {
                            "Login Google di bawah lalu buka Docs Forms untuk menangkap SAPISID & OUID"
                        },
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = if (isReadyNow) NeonEmerald else AmberGold,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (isReadyNow) {
                        OutlinedButton(
                            onClick = onBack,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.testTag("browser_done_btn")
                        ) {
                            Text("Selesai", fontSize = 10.sp, color = NeonEmerald)
                        }
                    }
                }
            }

            // Address Bar + Navigation Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = { webViewRef?.goBack() },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Halaman sebelumnya", tint = TextSecondary, modifier = Modifier.size(18.dp))
                }
                IconButton(
                    onClick = { webViewRef?.goForward() },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, "Halaman berikutnya", tint = TextSecondary, modifier = Modifier.size(18.dp))
                }
                IconButton(
                    onClick = { webViewRef?.reload() },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.Default.Refresh, "Muat ulang", tint = TextSecondary, modifier = Modifier.size(18.dp))
                }
                OutlinedTextField(
                    value = addressText,
                    onValueChange = { addressText = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.labelMedium.copy(color = TextPrimary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { navigateTo(addressText) }),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("browser_url_input")
                )
            }

            // Quick Auth Navigation Chips
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AssistChip(
                    onClick = { navigateTo(DEFAULT_DOCS_AUTH_URL) },
                    label = { Text("Docs Auth", fontSize = 11.sp) },
                    leadingIcon = {
                        Icon(Icons.Default.Description, null, modifier = Modifier.size(15.dp), tint = NeonEmerald)
                    },
                    colors = AssistChipDefaults.assistChipColors(labelColor = TextPrimary)
                )
                AssistChip(
                    onClick = { navigateTo(GOOGLE_LOGIN_URL) },
                    label = { Text("Google Login", fontSize = 11.sp) },
                    leadingIcon = {
                        Icon(Icons.Default.AccountCircle, null, modifier = Modifier.size(15.dp), tint = ElectricCyan)
                    },
                    colors = AssistChipDefaults.assistChipColors(labelColor = TextPrimary)
                )
            }
        }

        if (loadProgress in 1..99) {
            LinearProgressIndicator(
                progress = { loadProgress / 100f },
                modifier = Modifier.fillMaxWidth(),
                color = ElectricCyan,
                trackColor = TerminalPanel
            )
        }

        // Isolated WebView Container
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        ProfileWebViewHelper.configureWebViewForProfile(this, currentProfile)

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
                                addressText = target
                                currentUrl = target
                                return false
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                val finalUrl = url.orEmpty()
                                if (finalUrl.isNotBlank()) {
                                    addressText = finalUrl
                                    currentUrl = finalUrl
                                }
                                inspectDomMetadata(view) { _, _ ->
                                    captureCurrentSession(showToast = false, autoOnlyIfChanged = true)
                                }
                            }
                        }

                        webViewRef = this
                        loadUrl(currentUrl)
                    }
                }
            )
        }
    }
}
