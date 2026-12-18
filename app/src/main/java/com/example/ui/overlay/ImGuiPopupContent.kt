package com.example.ui.overlay

import android.widget.Toast
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.HorizontalRule
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.BrowserProfile
import com.example.data.model.CsvDatasetEntity
import com.example.data.model.CsvRowEntity
import com.example.data.repository.AppSettings
import com.example.data.repository.WaLinkSourceMode
import com.example.engine.AutomationCoordinator
import com.example.engine.BotMoodState
import com.example.engine.ConsoleLine
import com.example.engine.ProfileRunState
import com.example.engine.ReportExportMode
import com.example.engine.ReportExportResult
import com.example.engine.ReportExporter
import com.example.engine.RunPhase
import com.example.ui.theme.AmberGold
import com.example.ui.theme.CoralRed
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NeonEmerald
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.SpaceGroteskFontFamily
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalCard
import com.example.ui.theme.TerminalPanel
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ImGuiFloatingHud(
    coordinator: AutomationCoordinator,
    onDragDelta: (dx: Float, dy: Float) -> Unit,
    onRequestFocusable: (Boolean) -> Unit,
    onOpenMainApp: () -> Unit,
    onOpenProfileBrowser: (Long) -> Unit,
    onCloseOverlay: () -> Unit,
    onExitApp: () -> Unit
) {
    var isExpanded by remember { mutableStateOf(true) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var manualUrl by remember { mutableStateOf("https://forms.gle/") }

    val context = LocalContext.current
    val profiles by coordinator.repository.profilesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val csvDatasets by coordinator.repository.csvDatasetsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val allCsvRows by coordinator.repository.csvRowsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val settings by coordinator.settingsStore.settingsFlow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val profileStates by coordinator.profileStates.collectAsStateWithLifecycle()
    val consoleLines by coordinator.consoleLines.collectAsStateWithLifecycle()
    val lastLink by coordinator.lastCaughtLink.collectAsStateWithLifecycle()
    val isWaConnected by coordinator.isWaListenerConnected.collectAsStateWithLifecycle()
    val isWaAccessibilityConnected by coordinator.isWaAccessibilityConnected.collectAsStateWithLifecycle()
    val isWaWebConnected by coordinator.isWaWebConnected.collectAsStateWithLifecycle()
    val isBurstRunning by coordinator.isBurstRunning.collectAsStateWithLifecycle()
    val botMoodState by coordinator.botMoodState.collectAsStateWithLifecycle()
    val lastMissionSummary by coordinator.lastMissionSummary.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current

    val enabledCount = profiles.count { it.isEnabledForBurst }
    val globalDataset = csvDatasets.firstOrNull { it.id == settings.activeCsvDatasetId } ?: csvDatasets.firstOrNull()
    val globalRows = remember(allCsvRows, globalDataset) {
        if (globalDataset == null) emptyList()
        else allCsvRows.filter { it.datasetId == globalDataset.id }.sortedBy { it.rowIndex }
    }
    val activeRow = globalRows.getOrNull(settings.currentCsvIndex)

    val effectiveMood = when {
        isBurstRunning -> BotMoodState.RUNNING
        settings.isWatcherArmed -> BotMoodState.WATCHING
        else -> botMoodState
    }

    if (!isExpanded) {
        val infiniteTransition = rememberInfiniteTransition(label = "spinner_arc")
        val sweepAngle by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(1000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "rotation"
        )
        val bubbleBg = when (effectiveMood) {
            BotMoodState.HAPPY -> Color(0xEE0B2A1E)
            BotMoodState.SAD -> Color(0xEE2C1015)
            else -> ObsidianBg.copy(alpha = 0.94f)
        }
        val bubbleBorder = when (effectiveMood) {
            BotMoodState.HAPPY -> NeonEmerald
            BotMoodState.SAD -> CoralRed
            BotMoodState.RUNNING -> AmberGold
            BotMoodState.WATCHING -> ElectricCyan
            BotMoodState.IDLE -> if (settings.spamMode) AmberGold.copy(alpha = 0.7f) else ElectricCyan.copy(alpha = 0.6f)
        }
        Surface(
            modifier = Modifier
                .size(58.dp)
                .testTag("imgui_collapsed_spinner")
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        onDragDelta(dragAmount.x, dragAmount.y)
                    }
                }
                .clickable {
                    onRequestFocusable(false)
                    isExpanded = true
                },
            shape = CircleShape,
            color = bubbleBg,
            border = BorderStroke(1.8.dp, bubbleBorder),
            shadowElevation = 12.dp
        ) {
            Box(contentAlignment = Alignment.Center) {
                when (effectiveMood) {
                    BotMoodState.HAPPY, BotMoodState.SAD -> {
                        BotMoodEmoteCanvas(
                            moodState = effectiveMood,
                            size = 42.dp
                        )
                    }
                    BotMoodState.WATCHING, BotMoodState.RUNNING -> {
                        Canvas(modifier = Modifier.size(40.dp)) {
                            drawCircle(
                                color = Color.White.copy(alpha = 0.14f),
                                style = Stroke(width = 3.dp.toPx())
                            )
                            drawArc(
                                color = if (effectiveMood == BotMoodState.RUNNING) AmberGold else ElectricCyan,
                                startAngle = sweepAngle,
                                sweepAngle = 215f,
                                useCenter = false,
                                style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(11.dp)
                                .clip(CircleShape)
                                .background(
                                    if (effectiveMood == BotMoodState.RUNNING) AmberGold else NeonEmerald
                                )
                        )
                    }
                    BotMoodState.IDLE -> {
                        Canvas(modifier = Modifier.size(38.dp)) {
                            drawCircle(
                                color = Color.White.copy(alpha = 0.14f),
                                style = Stroke(width = 2.5.dp.toPx())
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(TextSecondary)
                        )
                    }
                }
            }
        }
        return
    }

    val windowBorderColor = when (effectiveMood) {
        BotMoodState.HAPPY -> NeonEmerald.copy(alpha = 0.9f)
        BotMoodState.SAD -> CoralRed.copy(alpha = 0.9f)
        BotMoodState.RUNNING -> AmberGold.copy(alpha = 0.9f)
        else -> if (settings.spamMode) AmberGold.copy(alpha = 0.8f) else ElectricCyan.copy(alpha = 0.7f)
    }

    // Expanded ImGui Window
    Surface(
        modifier = Modifier
            .width(342.dp)
            .testTag("imgui_expanded_window"),
        shape = RoundedCornerShape(8.dp),
        color = Color(0xEE0D1119),
        border = BorderStroke(1.2.dp, windowBorderColor),
        shadowElevation = 16.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // ImGui Title Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF152236))
                    .pointerInput(Unit) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            onDragDelta(dragAmount.x, dragAmount.y)
                        }
                    }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.DragIndicator,
                    contentDescription = "Drag HUD",
                    tint = ElectricCyan,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                when (effectiveMood) {
                    BotMoodState.HAPPY, BotMoodState.SAD -> {
                        BotMoodEmoteCanvas(moodState = effectiveMood, size = 18.dp)
                    }
                    else -> {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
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
                Spacer(modifier = Modifier.width(6.dp))
                val titleBadge = when (effectiveMood) {
                    BotMoodState.HAPPY -> " • SUKSES"
                    BotMoodState.SAD -> " • GAGAL"
                    BotMoodState.RUNNING -> " • RUN"
                    BotMoodState.WATCHING -> " • PANTAU"
                    BotMoodState.IDLE -> ""
                }
                Text(
                    text = "GForm Joki • ${enabledCount}P • ${csvDatasets.size} CSV$titleBadge",
                    fontFamily = SpaceGroteskFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    color = when (effectiveMood) {
                        BotMoodState.HAPPY -> NeonEmerald
                        BotMoodState.SAD -> CoralRed
                        else -> TextPrimary
                    },
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                IconButton(onClick = onOpenMainApp, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.OpenInNew, "Buka Aplikasi", tint = ElectricCyan, modifier = Modifier.size(15.dp))
                }
                IconButton(
                    onClick = {
                        focusManager.clearFocus()
                        onRequestFocusable(false)
                        isExpanded = false
                    },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(Icons.Default.HorizontalRule, "Mode Bubble", tint = TextSecondary, modifier = Modifier.size(15.dp))
                }
                IconButton(onClick = onCloseOverlay, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.Close, "Tutup Overlay", tint = CoralRed, modifier = Modifier.size(15.dp))
                }
            }

            HorizontalDivider(thickness = 1.dp, color = ElectricCyan.copy(alpha = 0.35f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(TerminalPanel)
                    .padding(horizontal = 10.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "GForm Joki by Rich",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 9.sp,
                    color = ElectricCyan
                )
                Text(
                    text = "WA: 085155369470",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 9.sp,
                    color = NeonEmerald
                )
            }

            // ImGui Tabs
            val tabs = listOf(
                "BOT",
                "AKUN ($enabledCount)",
                "CSV (${csvDatasets.size})",
                "LOG (${consoleLines.size})"
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(TerminalPanel)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                tabs.forEachIndexed { idx, label ->
                    val selected = selectedTab == idx
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (selected) ElectricCyan.copy(alpha = 0.22f) else TerminalCard)
                            .border(
                                1.dp,
                                if (selected) ElectricCyan else TerminalBorder,
                                RoundedCornerShape(4.dp)
                            )
                            .clickable {
                                if (idx != 0) onRequestFocusable(false)
                                selectedTab = idx
                            }
                            .padding(vertical = 5.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) ElectricCyan else TextSecondary,
                            maxLines = 1
                        )
                    }
                }
            }

            // Tab Body
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 230.dp, max = 330.dp)
                    .padding(8.dp)
            ) {
                when (selectedTab) {
                    0 -> {
                        val waHpReady = isWaConnected || isWaAccessibilityConnected
                        val activeSourceReady = when (settings.resolvedLinkSource) {
                            WaLinkSourceMode.WA_WEB -> isWaWebConnected
                            WaLinkSourceMode.WA_ANDROID -> waHpReady
                            WaLinkSourceMode.BOTH -> isWaWebConnected || waHpReady
                        }
                        val statusText = when (settings.resolvedLinkSource) {
                            WaLinkSourceMode.WA_WEB -> if (isWaWebConnected) "WA Web Online" else "WA Web Belum Login"
                            WaLinkSourceMode.WA_ANDROID -> when {
                                isWaConnected && isWaAccessibilityConnected -> "WA Notif+Layar"
                                isWaAccessibilityConnected -> "WA Layar Ready"
                                isWaConnected -> "WA Notif Ready"
                                else -> "WA HP Offline"
                            }
                            WaLinkSourceMode.BOTH -> "Web:${if (isWaWebConnected) "ON" else "OFF"} HP:${if (waHpReady) "ON" else "OFF"}"
                        }
                        ImGuiBotTab(
                            settings = settings,
                            moodState = effectiveMood,
                            missionSummary = lastMissionSummary,
                            isWaReady = activeSourceReady,
                            waStatusLabel = statusText,
                            isBurstRunning = isBurstRunning,
                            globalDataset = globalDataset,
                            activeRow = activeRow,
                            totalRows = globalRows.size,
                            csvDatasets = csvDatasets,
                            profiles = profiles,
                            profileStates = profileStates,
                            lastLink = lastLink?.url ?: settings.lastFormUrl,
                            manualUrl = manualUrl,
                            onManualUrlChange = { manualUrl = it },
                            onFocusChanged = onRequestFocusable,
                            onToggleSpamMode = { spam ->
                                scope.launch { coordinator.settingsStore.setSpamMode(spam) }
                            },
                            onChangeSourceMode = { mode ->
                                scope.launch {
                                    coordinator.settingsStore.setWaLinkSourceMode(mode)
                                    coordinator.appendLog("INFO", "Sumber link HUD diubah ke ${mode.label}.")
                                    if (mode != WaLinkSourceMode.WA_ANDROID) {
                                        coordinator.requestWaWebImmediateScan()
                                    }
                                }
                            },
                            onStartWatcher = { coordinator.startWatcher() },
                            onStopWatcher = { coordinator.stopWatcher() },
                            onFireManual = {
                                focusManager.clearFocus()
                                onRequestFocusable(false)
                                coordinator.fireManualLink(manualUrl, "IMGUI_HUD")
                            },
                            onExitApp = onExitApp
                        )
                    }

                    1 -> ImGuiAccountsTab(
                        profiles = profiles,
                        csvDatasets = csvDatasets,
                        globalDataset = globalDataset,
                        onToggleProfile = { id, enabled ->
                            scope.launch { coordinator.repository.setProfileEnabled(id, enabled) }
                        },
                        onAssignCsv = { profileId, datasetId ->
                            scope.launch { coordinator.repository.setProfileCsvDataset(profileId, datasetId, 0) }
                        },
                        onOpenProfileBrowser = onOpenProfileBrowser
                    )

                    2 -> ImGuiCsvTab(
                        datasets = csvDatasets,
                        allRows = allCsvRows,
                        globalDatasetId = globalDataset?.id ?: 0L,
                        currentIndex = settings.currentCsvIndex,
                        onSelectGlobalDataset = { dsId ->
                            scope.launch {
                                coordinator.settingsStore.setActiveCsvDatasetId(dsId)
                                coordinator.settingsStore.setCurrentCsvIndex(0)
                            }
                        },
                        onSelectRowIndex = { dsId, idx ->
                            scope.launch {
                                coordinator.settingsStore.setActiveCsvDatasetId(dsId)
                                coordinator.settingsStore.setCurrentCsvIndex(idx)
                            }
                        },
                        onDeleteDataset = { dsId ->
                            scope.launch { coordinator.repository.deleteCsvDataset(dsId) }
                        }
                    )

                    else -> ImGuiLogTab(
                        lines = consoleLines,
                        onClear = { coordinator.clearConsoleDisplayOnly() },
                        onExportReports = { mode ->
                            val appContext = context.applicationContext
                            scope.launch {
                                val message = try {
                                    when (val result = ReportExporter.exportAndShareReports(context, coordinator.repository, settings, mode)) {
                                        ReportExportResult.Busy -> "Sedang menyiapkan laporan..."
                                        ReportExportResult.Empty -> when (mode) {
                                            ReportExportMode.STATUS_ONLY -> "Belum ada data SUKSES / GAGAL."
                                            ReportExportMode.LOGS_AND_REPORTS -> "Belum ada log / respon server."
                                            ReportExportMode.ALL -> "Belum ada laporan tercatat."
                                        }
                                        is ReportExportResult.Success -> {
                                            if (result.savedToDownloadsCount > 0 && result.savedLocation != null) {
                                                "${result.savedToDownloadsCount} file disimpan ke ${result.savedLocation}"
                                            } else {
                                                "Menyiapkan ${result.fileCount} file laporan."
                                            }
                                        }
                                        is ReportExportResult.Error -> "Gagal unduh laporan: ${result.message}"
                                    }
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (t: Throwable) {
                                    "Gagal unduh laporan: ${t.message ?: "terjadi kesalahan"}"
                                }
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ImGuiBotTab(
    settings: AppSettings,
    moodState: BotMoodState,
    missionSummary: String,
    isWaReady: Boolean,
    waStatusLabel: String,
    isBurstRunning: Boolean,
    globalDataset: CsvDatasetEntity?,
    activeRow: CsvRowEntity?,
    totalRows: Int,
    csvDatasets: List<CsvDatasetEntity>,
    profiles: List<BrowserProfile>,
    profileStates: Map<Long, ProfileRunState>,
    lastLink: String,
    manualUrl: String,
    onManualUrlChange: (String) -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    onToggleSpamMode: (Boolean) -> Unit,
    onChangeSourceMode: (WaLinkSourceMode) -> Unit,
    onStartWatcher: () -> Unit,
    onStopWatcher: () -> Unit,
    onFireManual: () -> Unit,
    onExitApp: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (moodState == BotMoodState.HAPPY || moodState == BotMoodState.SAD) {
            val isHappy = moodState == BotMoodState.HAPPY
            val bannerColor = if (isHappy) NeonEmerald else CoralRed
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(bannerColor.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
                    .border(1.dp, bannerColor.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BotMoodEmoteCanvas(moodState = moodState, size = 26.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isHappy) "MISI SUKSES • BOT BERHENTI" else "MISI GAGAL • BOT BERHENTI",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        color = bannerColor
                    )
                    if (missionSummary.isNotBlank()) {
                        Text(
                            text = missionSummary,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 9.sp,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Source Selector Strip: WA HP / WA Web / Semua
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            WaLinkSourceMode.entries.forEach { mode ->
                val selected = settings.resolvedLinkSource == mode
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (selected) ElectricCyan.copy(alpha = 0.2f) else TerminalCard)
                        .border(
                            1.dp,
                            if (selected) ElectricCyan else TerminalBorder,
                            RoundedCornerShape(4.dp)
                        )
                        .clickable { onChangeSourceMode(mode) }
                        .padding(vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = mode.shortLabel,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 9.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) ElectricCyan else TextSecondary,
                        maxLines = 1
                    )
                }
            }
        }

        // Mode Ngengkel Toggle Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(TerminalCard, RoundedCornerShape(4.dp))
                .border(
                    1.dp,
                    if (settings.spamMode) AmberGold else TerminalBorder,
                    RoundedCornerShape(4.dp)
                )
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (settings.spamMode) "MODE NGENGKEL: ON" else "MODE NGENGKEL: OFF",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = if (settings.spamMode) AmberGold else TextPrimary
                )
                Text(
                    text = if (settings.spamMode) "${settings.spamMaxShots}x/${settings.spamIntervalLabel} -> ${settings.spamNormalRetryMax}x retry • $waStatusLabel"
                    else "Normal ${settings.apiMaxAttempts}x retry • $waStatusLabel",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 9.sp,
                    color = if (isWaReady) TextSecondary else CoralRed
                )
            }
            Switch(
                checked = settings.spamMode,
                onCheckedChange = onToggleSpamMode,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = ObsidianBg,
                    checkedTrackColor = AmberGold
                )
            )
        }

        // Start Watcher / Stop / Keluar App Buttons
        val watcherActive = settings.isWatcherArmed || isBurstRunning
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(4.dp))
                    .clickable(enabled = !watcherActive) { onStartWatcher() },
                color = when {
                    isBurstRunning -> AmberGold.copy(alpha = 0.25f)
                    settings.isWatcherArmed -> NeonEmerald.copy(alpha = 0.2f)
                    else -> Color(0xFF2563EB)
                }
            ) {
                Box(
                    modifier = Modifier.padding(vertical = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = when {
                            isBurstRunning -> "TEMBAK..."
                            settings.isWatcherArmed -> "PANTAU WA..."
                            else -> "MULAI WATCHER"
                        },
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        color = when {
                            isBurstRunning -> AmberGold
                            settings.isWatcherArmed -> NeonEmerald
                            else -> Color.White
                        }
                    )
                }
            }
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable { onStopWatcher() },
                color = CoralRed.copy(alpha = 0.85f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(Icons.Default.Stop, null, tint = Color.White, modifier = Modifier.size(13.dp))
                    Text(
                        text = "STOP",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        color = Color.White
                    )
                }
            }
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable { onExitApp() }
                    .testTag("imgui_exit_app_btn"),
                color = Color(0xFF2A1419),
                border = BorderStroke(1.dp, CoralRed.copy(alpha = 0.7f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(Icons.Default.PowerSettingsNew, "Keluar Aplikasi", tint = CoralRed, modifier = Modifier.size(13.dp))
                    Text(
                        text = "KELUAR",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        color = CoralRed
                    )
                }
            }
        }

        // Active CSV Row Strip
        Text(
            text = if (activeRow != null && globalDataset != null) {
                "DEF [${globalDataset.name} #${settings.currentCsvIndex + 1}/$totalRows]: ${activeRow.nama}"
            } else {
                "CSV kosong — tambah CSV di menu utama"
            },
            fontFamily = JetBrainsMonoFontFamily,
            fontSize = 10.sp,
            color = ElectricCyan,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        // Manual form link + FIRE
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .background(ObsidianBg, RoundedCornerShape(4.dp))
                    .border(1.dp, TerminalBorder, RoundedCornerShape(4.dp))
                    .padding(horizontal = 8.dp, vertical = 7.dp)
            ) {
                BasicTextField(
                    value = manualUrl,
                    onValueChange = onManualUrlChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 11.sp,
                        color = TextPrimary
                    ),
                    cursorBrush = SolidColor(ElectricCyan),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { onFocusChanged(it.isFocused) }
                )
            }
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable(enabled = !isBurstRunning) { onFireManual() },
                color = if (isBurstRunning) AmberGold else ElectricCyan
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(
                        imageVector = if (isBurstRunning) Icons.Default.Bolt else Icons.Default.PlayArrow,
                        contentDescription = "Tembak",
                        tint = ObsidianBg,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = if (isBurstRunning) "RUN" else "TEMBAK",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        color = ObsidianBg
                    )
                }
            }
        }

        if (lastLink.isNotBlank()) {
            Text(
                text = "LAST: $lastLink",
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 9.sp,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Per-profile live shot matrix
        val enabledProfiles = profiles.filter { it.isEnabledForBurst }
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            contentPadding = PaddingValues(bottom = 4.dp)
        ) {
            items(enabledProfiles, key = { "hud_bot_profile_${it.id}" }) { p ->
                val st = profileStates[p.id]
                val ds = csvDatasets.firstOrNull { it.id == p.selectedCsvDatasetId } ?: globalDataset
                val rowIdx = if (p.selectedCsvDatasetId > 0L && ds != null) p.selectedCsvRowIndex else settings.currentCsvIndex
                val statusColor = when (st?.phase) {
                    RunPhase.RUNNING -> AmberGold
                    RunPhase.SUCCESS -> NeonEmerald
                    RunPhase.ERROR -> CoralRed
                    else -> if (p.hasSapisidAuth()) ElectricCyan else TextSecondary
                }
                val label = st?.stepLabel ?: if (p.hasSapisidAuth()) "SAPISID OK" else "NO COOKIE"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(TerminalCard, RoundedCornerShape(4.dp))
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "${p.name}${if (ds != null) " (${ds.name.take(8)}#${rowIdx + 1})" else ""}",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = label + (st?.lastDurationMs?.let { " (${it}ms)" } ?: ""),
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        color = statusColor
                    )
                }
            }
        }
    }
}

@Composable
private fun ImGuiAccountsTab(
    profiles: List<BrowserProfile>,
    csvDatasets: List<CsvDatasetEntity>,
    globalDataset: CsvDatasetEntity?,
    onToggleProfile: (Long, Boolean) -> Unit,
    onAssignCsv: (profileId: Long, datasetId: Long) -> Unit,
    onOpenProfileBrowser: (Long) -> Unit
) {
    if (profiles.isEmpty()) {
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(
                text = "Belum ada akun Google.\nBuka App -> Akun -> + Tambah Profile.",
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 11.sp,
                color = TextSecondary
            )
        }
        return
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(profiles, key = { "hud_acc_profile_${it.id}" }) { profile ->
            var menuOpen by remember { mutableStateOf(false) }
            val assignedDs = csvDatasets.firstOrNull { it.id == profile.selectedCsvDatasetId }
            val csvBadge = assignedDs?.name?.take(12) ?: "Def:${globalDataset?.name?.take(8) ?: "-"}"

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(TerminalCard, RoundedCornerShape(4.dp))
                    .border(1.dp, TerminalBorder, RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = profile.isEnabledForBurst,
                    onCheckedChange = { onToggleProfile(profile.id, it) },
                    colors = CheckboxDefaults.colors(checkedColor = ElectricCyan, checkmarkColor = ObsidianBg),
                    modifier = Modifier.size(30.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = profile.name,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        color = TextPrimary,
                        maxLines = 1
                    )
                    Text(
                        text = if (profile.hasSapisidAuth()) {
                            profile.googleEmail.ifBlank { "SAPISID Ready" }
                        } else {
                            "Perlu Login Google"
                        },
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 9.sp,
                        color = if (profile.hasSapisidAuth()) NeonEmerald else AmberGold,
                        maxLines = 1
                    )
                }

                Box {
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .clickable(enabled = csvDatasets.isNotEmpty()) { menuOpen = true },
                        color = ElectricCyan.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.45f))
                    ) {
                        Text(
                            text = csvBadge,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 9.sp,
                            color = ElectricCyan,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                            maxLines = 1
                        )
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Default Global") },
                            onClick = {
                                menuOpen = false
                                onAssignCsv(profile.id, 0L)
                            }
                        )
                        csvDatasets.forEach { ds ->
                            DropdownMenuItem(
                                text = { Text("${ds.name} (${ds.rowCount})") },
                                onClick = {
                                    menuOpen = false
                                    onAssignCsv(profile.id, ds.id)
                                }
                            )
                        }
                    }
                }

                Spacer(Modifier.width(2.dp))
                IconButton(onClick = { onOpenProfileBrowser(profile.id) }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Public, "Login Google", tint = ElectricCyan, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun ImGuiCsvTab(
    datasets: List<CsvDatasetEntity>,
    allRows: List<CsvRowEntity>,
    globalDatasetId: Long,
    currentIndex: Int,
    onSelectGlobalDataset: (Long) -> Unit,
    onSelectRowIndex: (datasetId: Long, rowIndex: Int) -> Unit,
    onDeleteDataset: (Long) -> Unit
) {
    if (datasets.isEmpty()) {
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(
                text = "Belum ada data CSV.\nTambah CSV di tab CSV pada aplikasi utama.",
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 11.sp,
                color = TextSecondary
            )
        }
        return
    }

    var viewingDatasetId by remember { mutableLongStateOf(globalDatasetId) }
    LaunchedEffect(datasets, globalDatasetId) {
        if (datasets.none { it.id == viewingDatasetId }) {
            viewingDatasetId = globalDatasetId.takeIf { id -> datasets.any { it.id == id } }
                ?: datasets.first().id
        }
    }

    val rows = remember(allRows, viewingDatasetId) {
        allRows.filter { it.datasetId == viewingDatasetId }.sortedBy { it.rowIndex }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            datasets.forEach { ds ->
                val active = ds.id == viewingDatasetId
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable {
                            viewingDatasetId = ds.id
                            onSelectGlobalDataset(ds.id)
                        },
                    color = if (active) ElectricCyan.copy(alpha = 0.2f) else TerminalCard,
                    border = BorderStroke(1.dp, if (active) ElectricCyan else TerminalBorder)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "${ds.name.take(12)} (${ds.rowCount})",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 9.sp,
                            color = if (active) ElectricCyan else TextSecondary
                        )
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Hapus ${ds.name}",
                            tint = CoralRed,
                            modifier = Modifier
                                .size(12.dp)
                                .clickable { onDeleteDataset(ds.id) }
                        )
                    }
                }
            }
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(rows, key = { "hud_csv_row_${it.datasetId}_${it.id}" }) { row ->
                val selected = viewingDatasetId == globalDatasetId && row.rowIndex == currentIndex
                val statusColor = when (row.status) {
                    "SUCCESS" -> NeonEmerald
                    "FAILED" -> CoralRed
                    else -> if (selected) ElectricCyan else TextSecondary
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (selected) ElectricCyan.copy(alpha = 0.14f) else TerminalCard)
                        .border(1.dp, if (selected) ElectricCyan else TerminalBorder, RoundedCornerShape(4.dp))
                        .clickable { onSelectRowIndex(viewingDatasetId, row.rowIndex) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "#${row.rowIndex + 1}",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        color = statusColor
                    )
                    Spacer(Modifier.width(6.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${row.nama} • ${row.nomor}",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 11.sp,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = row.email,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 9.sp,
                            color = TextSecondary,
                            maxLines = 1
                        )
                    }
                    Text(
                        text = if (selected) "AKTIF" else row.status,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = statusColor
                    )
                }
            }
        }
    }
}

@Composable
private fun ImGuiLogTab(
    lines: List<ConsoleLine>,
    onClear: () -> Unit,
    onExportReports: (ReportExportMode) -> Unit
) {
    var showExportMenu by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { showExportMenu = true },
                    color = NeonEmerald.copy(alpha = 0.2f),
                    border = BorderStroke(1.dp, NeonEmerald.copy(alpha = 0.6f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Default.Download, null, tint = NeonEmerald, modifier = Modifier.size(12.dp))
                        Text(
                            text = "UNDUH LAPORAN ▾",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 9.sp,
                            color = NeonEmerald
                        )
                    }
                }
                DropdownMenu(
                    expanded = showExportMenu,
                    onDismissRequest = { showExportMenu = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Status Data Saja (1 File)", fontSize = 12.sp) },
                        onClick = {
                            showExportMenu = false
                            onExportReports(ReportExportMode.STATUS_ONLY)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Log & Respon Server (2 File)", fontSize = 12.sp) },
                        onClick = {
                            showExportMenu = false
                            onExportReports(ReportExportMode.LOGS_AND_REPORTS)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Semua Laporan (3 File)", fontSize = 12.sp) },
                        onClick = {
                            showExportMenu = false
                            onExportReports(ReportExportMode.ALL)
                        }
                    )
                }
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable { onClear() }
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.DeleteSweep, null, tint = TextSecondary, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(3.dp))
                Text("CLEAR", fontFamily = JetBrainsMonoFontFamily, fontSize = 9.sp, color = TextSecondary)
            }
        }
        Spacer(Modifier.height(4.dp))
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 170.dp, max = 270.dp)
                .background(ObsidianBg, RoundedCornerShape(4.dp))
                .border(1.dp, TerminalBorder, RoundedCornerShape(4.dp))
                .padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            items(lines.asReversed(), key = { "hud_log_${it.id}" }) { line ->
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
                    fontSize = 10.sp,
                    lineHeight = 13.sp,
                    color = color
                )
            }
        }
    }
}

@Composable
fun BotMoodEmoteCanvas(
    moodState: BotMoodState,
    size: Dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val strokeW = (w * 0.095f).coerceAtLeast(1.8.dp.toPx())

        when (moodState) {
            BotMoodState.HAPPY -> {
                // Soft outer emerald ring
                drawCircle(
                    color = NeonEmerald,
                    radius = w * 0.45f,
                    style = Stroke(width = strokeW * 0.85f)
                )
                // Left cheerful eye arc (^^)
                drawArc(
                    color = NeonEmerald,
                    startAngle = 195f,
                    sweepAngle = 150f,
                    useCenter = false,
                    topLeft = Offset(w * 0.22f, h * 0.31f),
                    size = Size(w * 0.20f, h * 0.16f),
                    style = Stroke(width = strokeW, cap = StrokeCap.Round)
                )
                // Right cheerful eye arc (^^)
                drawArc(
                    color = NeonEmerald,
                    startAngle = 195f,
                    sweepAngle = 150f,
                    useCenter = false,
                    topLeft = Offset(w * 0.58f, h * 0.31f),
                    size = Size(w * 0.20f, h * 0.16f),
                    style = Stroke(width = strokeW, cap = StrokeCap.Round)
                )
                // Happy glowing cheeks
                drawCircle(
                    color = NeonEmerald.copy(alpha = 0.55f),
                    radius = w * 0.055f,
                    center = Offset(w * 0.23f, h * 0.56f)
                )
                drawCircle(
                    color = NeonEmerald.copy(alpha = 0.55f),
                    radius = w * 0.055f,
                    center = Offset(w * 0.77f, h * 0.56f)
                )
                // Wide happy smile
                drawArc(
                    color = Color.White,
                    startAngle = 15f,
                    sweepAngle = 150f,
                    useCenter = false,
                    topLeft = Offset(w * 0.27f, h * 0.42f),
                    size = Size(w * 0.46f, h * 0.36f),
                    style = Stroke(width = strokeW * 1.1f, cap = StrokeCap.Round)
                )
            }
            BotMoodState.SAD -> {
                // Outer coral ring
                drawCircle(
                    color = CoralRed,
                    radius = w * 0.45f,
                    style = Stroke(width = strokeW * 0.85f)
                )
                // Sad slanted brows
                drawLine(
                    color = CoralRed,
                    start = Offset(w * 0.22f, h * 0.34f),
                    end = Offset(w * 0.39f, h * 0.27f),
                    strokeWidth = strokeW * 0.85f,
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = CoralRed,
                    start = Offset(w * 0.61f, h * 0.27f),
                    end = Offset(w * 0.78f, h * 0.34f),
                    strokeWidth = strokeW * 0.85f,
                    cap = StrokeCap.Round
                )
                // Sad eyes
                drawCircle(
                    color = CoralRed,
                    radius = w * 0.065f,
                    center = Offset(w * 0.34f, h * 0.44f)
                )
                drawCircle(
                    color = CoralRed,
                    radius = w * 0.065f,
                    center = Offset(w * 0.66f, h * 0.44f)
                )
                // Teardrop under right eye
                val tearPath = Path().apply {
                    moveTo(w * 0.70f, h * 0.51f)
                    lineTo(w * 0.65f, h * 0.62f)
                    lineTo(w * 0.75f, h * 0.62f)
                    close()
                }
                drawPath(path = tearPath, color = ElectricCyan)
                drawCircle(
                    color = ElectricCyan,
                    radius = w * 0.052f,
                    center = Offset(w * 0.70f, h * 0.63f)
                )
                // Sad frown arc
                drawArc(
                    color = Color.White,
                    startAngle = 200f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(w * 0.29f, h * 0.58f),
                    size = Size(w * 0.42f, h * 0.28f),
                    style = Stroke(width = strokeW * 1.05f, cap = StrokeCap.Round)
                )
            }
            else -> {
                drawCircle(
                    color = ElectricCyan,
                    radius = w * 0.42f,
                    style = Stroke(width = strokeW)
                )
            }
        }
    }
}
