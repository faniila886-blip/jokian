package com.example.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.BrowserProfile
import com.example.data.repository.WaLinkSourceMode
import com.example.engine.BotMoodState
import com.example.engine.ProfileRunState
import com.example.engine.RunPhase
import com.example.service.PermissionHelper
import com.example.ui.overlay.BotMoodEmoteCanvas
import com.example.ui.theme.AmberGold
import com.example.ui.theme.CoralRed
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NeonEmerald
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TextSecondary
import com.example.ui.viewmodel.MainViewModel

@Composable
fun HudDashboardScreen(
    viewModel: MainViewModel,
    onNavigateToProfiles: () -> Unit,
    onNavigateToCsv: () -> Unit,
    onNavigateToWaWeb: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val csvDatasets by viewModel.csvDatasets.collectAsStateWithLifecycle()
    val allCsvRows by viewModel.csvRows.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val isOverlayRunning by viewModel.isOverlayRunning.collectAsStateWithLifecycle()
    val isWaConnected by viewModel.isWaListenerConnected.collectAsStateWithLifecycle()
    val isWaAccessibilityConnected by viewModel.isWaAccessibilityConnected.collectAsStateWithLifecycle()
    val isWaWebConnected by viewModel.isWaWebConnected.collectAsStateWithLifecycle()
    val waWebStatusDetail by viewModel.waWebStatusDetail.collectAsStateWithLifecycle()
    val isBurstRunning by viewModel.isBurstRunning.collectAsStateWithLifecycle()
    val botMoodState by viewModel.botMoodState.collectAsStateWithLifecycle()
    val lastMissionSummary by viewModel.lastMissionSummary.collectAsStateWithLifecycle()
    val profileStates by viewModel.profileStates.collectAsStateWithLifecycle()
    val consoleLines by viewModel.consoleLines.collectAsStateWithLifecycle()
    val lastLink by viewModel.lastCaughtLink.collectAsStateWithLifecycle()

    var manualFormUrl by remember { mutableStateOf("https://forms.gle/") }
    var showSimulateWaDialog by remember { mutableStateOf(false) }
    var consoleExpanded by remember { mutableStateOf(false) }
    val consoleListState = rememberLazyListState()

    val postNotifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { viewModel.refreshPermissionsWithRetry() }

    val settingsReturnLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshPermissionsWithRetry()
    }

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissionsWithRetry()
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val enabledProfiles = profiles.filter { it.isEnabledForBurst }
    val loggedInCount = enabledProfiles.count { it.hasSapisidAuth() }
    val globalDataset = csvDatasets.firstOrNull { it.id == settings.activeCsvDatasetId } ?: csvDatasets.firstOrNull()
    val globalRows = remember(allCsvRows, globalDataset) {
        if (globalDataset == null) emptyList()
        else allCsvRows.filter { it.datasetId == globalDataset.id }.sortedBy { it.rowIndex }
    }
    val activeRow = globalRows.getOrNull(settings.currentCsvIndex)

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. GForm Bot Command Card
            item {
                val effectiveMood = when {
                    isBurstRunning -> BotMoodState.RUNNING
                    settings.isWatcherArmed -> BotMoodState.WATCHING
                    else -> botMoodState
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(
                        1.dp,
                        when (effectiveMood) {
                            BotMoodState.HAPPY -> NeonEmerald.copy(alpha = 0.85f)
                            BotMoodState.SAD -> CoralRed.copy(alpha = 0.85f)
                            BotMoodState.RUNNING -> AmberGold.copy(alpha = 0.8f)
                            BotMoodState.WATCHING -> NeonEmerald.copy(alpha = 0.6f)
                            BotMoodState.IDLE -> if (settings.spamMode) AmberGold.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outline
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.linearGradient(
                                    colors = listOf(
                                        ElectricCyan.copy(alpha = 0.08f),
                                        (if (settings.spamMode) AmberGold else NeonEmerald).copy(alpha = 0.06f),
                                        Color.Transparent
                                    )
                                )
                            )
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            when (effectiveMood) {
                                BotMoodState.HAPPY, BotMoodState.SAD -> {
                                    BotMoodEmoteCanvas(moodState = effectiveMood, size = 28.dp)
                                }
                                else -> {
                                    Box(
                                        modifier = Modifier
                                            .size(11.dp)
                                            .clip(CircleShape)
                                            .background(
                                                when (effectiveMood) {
                                                    BotMoodState.RUNNING -> AmberGold
                                                    BotMoodState.WATCHING -> NeonEmerald
                                                    else -> CoralRed
                                                }
                                            )
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = when (effectiveMood) {
                                        BotMoodState.RUNNING -> "GForm Joki • NEMBAK API FORM..."
                                        BotMoodState.WATCHING -> "GForm Joki • WATCHER AKTIF"
                                        BotMoodState.HAPPY -> "GForm Joki • MISI SUKSES"
                                        BotMoodState.SAD -> "GForm Joki • MISI GAGAL"
                                        BotMoodState.IDLE -> "GForm Joki • STANDBY"
                                    },
                                    style = MaterialTheme.typography.titleLarge,
                                    color = when (effectiveMood) {
                                        BotMoodState.HAPPY -> NeonEmerald
                                        BotMoodState.SAD -> CoralRed
                                        else -> MaterialTheme.colorScheme.onSurface
                                    }
                                )
                                Text(
                                    text = if (lastMissionSummary.isNotBlank() &&
                                        (effectiveMood == BotMoodState.HAPPY || effectiveMood == BotMoodState.SAD)
                                    ) {
                                        lastMissionSummary
                                    } else {
                                        "$loggedInCount/${enabledProfiles.size} Google SAPISID siap • ${csvDatasets.size} CSV (${allCsvRows.size} baris)"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = ElectricCyan.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        cm?.setPrimaryClip(ClipData.newPlainText("WA Rich", "085155369470"))
                                        Toast.makeText(
                                            context,
                                            "Nomor WA Rich (085155369470) disalin",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                    .testTag("brand_wa_badge")
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    horizontalAlignment = Alignment.End
                                ) {
                                    Text(
                                        text = "by Rich",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp,
                                        color = ElectricCyan
                                    )
                                    Text(
                                        text = "WA: 085155369470",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 10.sp,
                                        color = NeonEmerald
                                    )
                                }
                            }
                        }

                        // Mode Ngengkel (Spam) Switch Row
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    MaterialTheme.colorScheme.surfaceVariant,
                                    RoundedCornerShape(8.dp)
                                )
                                .border(
                                    1.dp,
                                    if (settings.spamMode) AmberGold.copy(alpha = 0.6f) else TerminalBorder,
                                    RoundedCornerShape(8.dp)
                                )
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Mode Ngengkel (Spam Burst)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (settings.spamMode) AmberGold else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = if (settings.spamMode) {
                                        "AKTIF: ${settings.spamMaxShots}x tembakan / ${settings.spamIntervalLabel} -> ${settings.spamNormalRetryMax}x retry"
                                    } else {
                                        "NONAKTIF: Mode Normal ${settings.apiMaxAttempts}x retry"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.spamMode,
                                onCheckedChange = { viewModel.setSpamMode(it) },
                                modifier = Modifier.testTag("mode_ngengkel_switch"),
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = ObsidianBg,
                                    checkedTrackColor = AmberGold
                                )
                            )
                        }

                        // Mulai Watcher / Stop + Launch ImGui Popup
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    if (settings.isWatcherArmed || isBurstRunning) viewModel.stopWatcher()
                                    else viewModel.startWatcher()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("watcher_toggle_button"),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (settings.isWatcherArmed || isBurstRunning) CoralRed else NeonEmerald,
                                    contentColor = if (settings.isWatcherArmed || isBurstRunning) Color.White else ObsidianBg
                                )
                            ) {
                                Icon(
                                    imageVector = if (settings.isWatcherArmed || isBurstRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (settings.isWatcherArmed || isBurstRunning) "Stop Watcher" else "Mulai Watcher",
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            Button(
                                onClick = {
                                    if (isOverlayRunning) {
                                        viewModel.toggleOverlayService()
                                    } else {
                                        val grantedNow = viewModel.refreshPermissions(allowOverlayProbe = true)
                                        if (grantedNow) {
                                            viewModel.toggleOverlayService(forceAttemptStart = true)
                                        } else {
                                            Toast.makeText(
                                                context,
                                                "Cari & aktifkan izin overlay untuk GForm Joki, lalu kembali.",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                            settingsReturnLauncher.launch(
                                                PermissionHelper.buildOverlaySettingsIntent(context, newTask = false)
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("launch_imgui_button"),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isOverlayRunning) CoralRed else ElectricCyan,
                                    contentColor = if (isOverlayRunning) Color.White else ObsidianBg
                                )
                            ) {
                                Icon(Icons.Default.Layers, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (isOverlayRunning) "Tutup Popup" else "Popup ImGui",
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            // 2. Permissions Setup Card
            item {
                val waAndroidSourceReady = permissions.isWaNotificationAccessEnabled || permissions.isWaAccessibilityEnabled
                val waSourceReady = when (settings.resolvedLinkSource) {
                    WaLinkSourceMode.WA_WEB -> isWaWebConnected
                    WaLinkSourceMode.WA_ANDROID -> waAndroidSourceReady
                    WaLinkSourceMode.BOTH -> waAndroidSourceReady || isWaWebConnected
                }
                val allReady = permissions.canDrawOverlays &&
                    waSourceReady &&
                    permissions.hasPostNotifications

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Izin Sistem Android", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = if (allReady) "SIAP" else "PERLU IZIN",
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (allReady) NeonEmerald else AmberGold
                            )
                        }
                        if (settings.resolvedLinkSource == WaLinkSourceMode.WA_WEB) {
                            Text(
                                text = if (isWaWebConnected) {
                                    "Mode WA Web aktif — izin Notif & Layar WA HP tidak wajib (hanya perlu Overlay jika pakai Popup ImGui)."
                                } else {
                                    "Mode WA Web dipilih — login WhatsApp Web di tab WA Web untuk mulai menangkap link."
                                },
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = if (isWaWebConnected) NeonEmerald else ElectricCyan
                            )
                        }

                        PermissionRow(
                            title = "Popup Overlay (ImGui)",
                            subtitle = "Tampilkan popup mengambang di atas aplikasi WhatsApp",
                            granted = permissions.canDrawOverlays,
                            testTag = "perm_overlay_btn",
                            onGrantClick = {
                                settingsReturnLauncher.launch(
                                    PermissionHelper.buildOverlaySettingsIntent(context, newTask = false)
                                )
                            }
                        )
                        if (!permissions.canDrawOverlays) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TextButton(
                                    onClick = {
                                        val ok = viewModel.refreshPermissions(allowOverlayProbe = true)
                                        Toast.makeText(
                                            context,
                                            if (ok) "Izin overlay terdeteksi AKTIF!" else "Sistem masih melaporkan izin belum aktif.",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("refresh_overlay_perm_btn")
                                ) {
                                    Text("Sudah Izinkan? Cek Ulang", fontSize = 11.sp)
                                }
                                OutlinedButton(
                                    onClick = { viewModel.toggleOverlayService(forceAttemptStart = true) },
                                    modifier = Modifier.testTag("force_test_overlay_btn"),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                ) {
                                    Text("Tes Buka ImGui", fontSize = 11.sp)
                                }
                            }
                        }
                        PermissionRow(
                            title = "Pantau Notifikasi WhatsApp",
                            subtitle = if (isWaConnected) "Terhubung & siap menangkap link forms.gle/"
                            else "Membaca notifikasi WA Android untuk menangkap link forms.gle/",
                            granted = permissions.isWaNotificationAccessEnabled,
                            testTag = "perm_wa_listener_btn",
                            onGrantClick = {
                                settingsReturnLauncher.launch(
                                    PermissionHelper.buildNotificationListenerSettingsIntent(newTask = false)
                                )
                            }
                        )
                        PermissionRow(
                            title = "Pantau Layar Chat WA (Aksesibilitas)",
                            subtitle = if (isWaAccessibilityConnected || permissions.isWaAccessibilityEnabled) {
                                "Aktif • menangkap link langsung dari layar chat WA meski notif silent"
                            } else {
                                "Deteksi link langsung dari layar chat WA/WA Business saat notifikasi di-silent"
                            },
                            granted = permissions.isWaAccessibilityEnabled,
                            testTag = "perm_wa_accessibility_btn",
                            onGrantClick = {
                                Toast.makeText(
                                    context,
                                    "Pilih 'Layanan yang didownload' -> aktifkan GForm Joki Deteksi Layar WA.",
                                    Toast.LENGTH_LONG
                                ).show()
                                settingsReturnLauncher.launch(
                                    PermissionHelper.buildAccessibilitySettingsIntent(newTask = false)
                                )
                            }
                        )
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !permissions.hasPostNotifications) {
                            PermissionRow(
                                title = "Izin Notifikasi Service",
                                subtitle = "Agar popup ImGui tetap aktif di latar belakang",
                                granted = false,
                                testTag = "perm_post_notif_btn",
                                onGrantClick = { postNotifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                            )
                        }
                    }
                }
            }

            // 3. WhatsApp Link Catcher + Active CSV Row + Manual Shoot
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.NotificationsActive, null, tint = ElectricCyan, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "WA Link Catcher & Target CSV",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = onNavigateToCsv) {
                                Icon(Icons.Default.TableChart, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("CSV (${csvDatasets.size})")
                            }
                        }

                        if (activeRow != null && globalDataset != null) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "DEFAULT: ${globalDataset.name} • BARIS #${settings.currentCsvIndex + 1}/${globalRows.size}",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = NeonEmerald
                                )
                                Text(
                                    text = "${activeRow.nama} | ${activeRow.nomor}",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = "${activeRow.email} • Foto: ${activeRow.fotoKendaraan.ifBlank { "-" }}",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else {
                            OutlinedButton(
                                onClick = onNavigateToCsv,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.TableChart, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Upload / Paste File CSV (EMAIL, NAMA, NOMOR, FOTO)")
                            }
                        }

                        val lastUrl = lastLink?.url ?: settings.lastFormUrl
                        if (lastUrl.isNotBlank()) {
                            Text(
                                text = "Link WA Terakhir: $lastUrl",
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp,
                                color = ElectricCyan,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // Sumber Tangkap Link Selector: WA Android vs WA Web vs Keduanya
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Sumber Tangkap Link WA",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                WaLinkSourceMode.entries.forEach { mode ->
                                    val selected = settings.resolvedLinkSource == mode
                                    FilterChip(
                                        selected = selected,
                                        onClick = { viewModel.setWaLinkSourceMode(mode) },
                                        label = {
                                            Text(
                                                text = mode.label,
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("source_mode_${mode.name.lowercase()}"),
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = ElectricCyan.copy(alpha = 0.2f),
                                            selectedLabelColor = ElectricCyan
                                        )
                                    )
                                }
                            }
                            Text(
                                text = settings.resolvedLinkSource.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = if (isWaWebConnected) "WA Web: ONLINE ($waWebStatusDetail)"
                                    else "WA Web: $waWebStatusDetail",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = if (isWaWebConnected) NeonEmerald else AmberGold,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                OutlinedButton(
                                    onClick = onNavigateToWaWeb,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.testTag("open_wa_web_shortcut_btn")
                                ) {
                                    Icon(Icons.Default.Chat, null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (isWaWebConnected) "Buka WA Web" else "Login WA Web", fontSize = 11.sp)
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (settings.usesWaAndroidSource) {
                                FilterChip(
                                    selected = settings.listenWhatsApp,
                                    onClick = { viewModel.setListenWhatsApp(!settings.listenWhatsApp) },
                                    label = { Text("WhatsApp") },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = NeonEmerald.copy(alpha = 0.2f),
                                        selectedLabelColor = NeonEmerald
                                    )
                                )
                                FilterChip(
                                    selected = settings.listenWhatsAppBusiness,
                                    onClick = { viewModel.setListenWhatsAppBusiness(!settings.listenWhatsAppBusiness) },
                                    label = { Text("WA Business") },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = NeonEmerald.copy(alpha = 0.2f),
                                        selectedLabelColor = NeonEmerald
                                    )
                                )
                            }
                            OutlinedButton(
                                onClick = { showSimulateWaDialog = true },
                                modifier = Modifier.testTag("simulate_wa_button")
                            ) {
                                Icon(Icons.Default.Science, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Simulasi WA")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = manualFormUrl,
                                onValueChange = { manualFormUrl = it },
                                label = { Text("Tembak Manual Link forms.gle/") },
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("manual_url_input"),
                                textStyle = MaterialTheme.typography.labelLarge
                            )
                            Button(
                                onClick = { viewModel.fireManualLink(manualFormUrl) },
                                enabled = !isBurstRunning,
                                modifier = Modifier
                                    .height(54.dp)
                                    .testTag("fire_all_button"),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isBurstRunning) AmberGold else ElectricCyan,
                                    contentColor = ObsidianBg
                                )
                            ) {
                                Icon(if (isBurstRunning) Icons.Default.Bolt else Icons.Default.PlayArrow, null)
                                Spacer(Modifier.width(4.dp))
                                Text(if (isBurstRunning) "Run" else "Tembak")
                            }
                        }
                    }
                }
            }

            // 4. Multi-Profile Execution Matrix
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Status Akun Google (${enabledProfiles.size})", style = MaterialTheme.typography.titleMedium)
                            TextButton(onClick = onNavigateToProfiles) {
                                Text("Kelola (${profiles.size})")
                            }
                        }

                        if (enabledProfiles.isEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                                    .padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "Belum ada profile Google aktif.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(onClick = onNavigateToProfiles) {
                                    Text("Tambah & Login Akun Google")
                                }
                            }
                        } else {
                            enabledProfiles.forEach { profile ->
                                val usesGlobal = profile.selectedCsvDatasetId <= 0L ||
                                    csvDatasets.none { it.id == profile.selectedCsvDatasetId }
                                val ds = if (usesGlobal) globalDataset
                                else csvDatasets.firstOrNull { it.id == profile.selectedCsvDatasetId }
                                val rIdx = if (usesGlobal) settings.currentCsvIndex else profile.selectedCsvRowIndex
                                val csvSummary = if (ds != null) "${ds.name} #${rIdx + 1}" else "CSV kosong"
                                ProfileMatrixRow(
                                    profile = profile,
                                    csvSummary = csvSummary,
                                    runState = profileStates[profile.id]
                                )
                            }
                        }
                    }
                }
            }

            // 5. Embedded Scrollable Live Console
            item {
                val orderedConsole = remember(consoleLines) { consoleLines.asReversed() }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Live Console (${consoleLines.size})", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "Geser kotak log ke atas/bawah untuk melihat seluruh riwayat",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { consoleExpanded = !consoleExpanded },
                                    modifier = Modifier.testTag("toggle_console_height_btn")
                                ) {
                                    Icon(
                                        imageVector = if (consoleExpanded) Icons.Default.UnfoldLess else Icons.Default.UnfoldMore,
                                        contentDescription = if (consoleExpanded) "Perkecil console" else "Perbesar console",
                                        tint = ElectricCyan
                                    )
                                }
                                IconButton(
                                    onClick = { viewModel.clearConsoleDisplayOnly() },
                                    modifier = Modifier.testTag("clear_console_btn")
                                ) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = "Bersihkan tampilan log")
                                }
                            }
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(if (consoleExpanded) 420.dp else 250.dp)
                                .background(ObsidianBg, RoundedCornerShape(8.dp))
                                .border(1.dp, TerminalBorder, RoundedCornerShape(8.dp))
                                .padding(10.dp)
                        ) {
                            if (orderedConsole.isEmpty()) {
                                Text(
                                    text = "> Siap. Upload CSV, login Google di Profiles, lalu klik Mulai Watcher.",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )
                            } else {
                                LazyColumn(
                                    state = consoleListState,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .testTag("live_console_list"),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    contentPadding = PaddingValues(bottom = 8.dp)
                                ) {
                                    items(orderedConsole, key = { "console_${it.id}" }) { line ->
                                        val color = when (line.level) {
                                            "OK" -> NeonEmerald
                                            "WA" -> AmberGold
                                            "ERR" -> CoralRed
                                            "WARN" -> AmberGold
                                            else -> ElectricCyan
                                        }
                                        Text(
                                            text = "[${line.timeLabel}] ${line.message}",
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 11.sp,
                                            lineHeight = 15.sp,
                                            color = color
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSimulateWaDialog) {
        SimulateWhatsAppDialog(
            onDismiss = { showSimulateWaDialog = false },
            onSimulate = { sender, message ->
                showSimulateWaDialog = false
                viewModel.simulateWhatsAppNotification(message, sender)
            }
        )
    }
}

@Composable
private fun PermissionRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    testTag: String,
    onGrantClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
            .clickable(onClick = onGrantClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.Warning,
            contentDescription = null,
            tint = if (granted) NeonEmerald else AmberGold,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(
            onClick = onGrantClick,
            modifier = Modifier.testTag(testTag),
            border = BorderStroke(
                1.dp,
                if (granted) NeonEmerald.copy(alpha = 0.65f) else MaterialTheme.colorScheme.outline
            ),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = if (granted) NeonEmerald else MaterialTheme.colorScheme.primary
            ),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Text(
                text = if (granted) "AKTIF • Buka" else "Aktifkan",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun ProfileMatrixRow(
    profile: BrowserProfile,
    csvSummary: String,
    runState: ProfileRunState?
) {
    val phaseColor = when (runState?.phase) {
        RunPhase.RUNNING -> AmberGold
        RunPhase.SUCCESS -> NeonEmerald
        RunPhase.ERROR -> CoralRed
        else -> if (profile.hasSapisidAuth()) ElectricCyan else AmberGold
    }
    val statusText = when {
        runState != null -> runState.stepLabel + (runState.lastDurationMs?.let { " • ${it}ms" } ?: "")
        profile.hasSapisidAuth() -> "SAPISID OK"
        else -> "BELUM LOGIN"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
            .border(1.dp, phaseColor.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(Color(profile.colorHex))
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(profile.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = runState?.lastMessage?.takeIf { it.isNotBlank() }
                    ?: "$csvSummary • ${profile.googleEmail.ifBlank { "Login di tab Akun" }}",
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        Surface(color = phaseColor.copy(alpha = 0.16f), shape = RoundedCornerShape(6.dp)) {
            Text(
                text = statusText,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = phaseColor,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun SimulateWhatsAppDialog(
    onDismiss: () -> Unit,
    onSimulate: (sender: String, message: String) -> Unit
) {
    var sender by remember { mutableStateOf("Grup Orderan") }
    var message by remember { mutableStateOf("https://forms.gle/Vdz5zSdeA7GmKWJH7") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Simulasi Notifikasi WhatsApp") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Menguji ekstraksi link forms.gle/ dan eksekusi paralel ke semua akun Google.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = sender,
                    onValueChange = { sender = it },
                    label = { Text("Pengirim / Grup WA") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = message,
                    onValueChange = { message = it },
                    label = { Text("Isi Pesan Notifikasi") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSimulate(sender, message) }) { Text("Simulasikan") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Batal") }
        }
    )
}
