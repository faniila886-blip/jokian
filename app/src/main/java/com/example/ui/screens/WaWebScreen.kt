package com.example.ui.screens

import android.view.ViewGroup
import android.widget.FrameLayout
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
import kotlinx.coroutines.launch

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
    val loadProgress by viewModel.waWebHost.loadProgress.collectAsStateWithLifecycle()

    var screenContainer by remember { mutableStateOf<FrameLayout?>(null) }
    var showLogoutDialog by remember { mutableStateOf(false) }

    val effectiveMood = when {
        isBurstRunning -> BotMoodState.RUNNING
        settings.isWatcherArmed -> BotMoodState.WATCHING
        else -> botMoodState
    }

    BackHandler(enabled = isVisible) {
        if (viewModel.waWebHost.canGoBack()) {
            viewModel.waWebHost.goBack()
        } else {
            onBackToHud()
        }
    }

    LaunchedEffect(isVisible, screenContainer) {
        val container = screenContainer
        if (container != null) {
            viewModel.waWebHost.setScreenContainer(container, visibleToUser = isVisible)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.waWebHost.setScreenContainer(null, visibleToUser = false)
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
                        viewModel.waWebHost.reload()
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

        // Persistent Shared WA Web Viewport Slot
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    FrameLayout(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        screenContainer = this
                    }
                },
                update = { container ->
                    if (screenContainer !== container) {
                        screenContainer = container
                    }
                    viewModel.waWebHost.setScreenContainer(container, visibleToUser = isVisible)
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
                        viewModel.waWebHost.resetSession()
                        scope.launch {
                            viewModel.settingsStore.setWaWebWasLoggedIn(false)
                        }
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
