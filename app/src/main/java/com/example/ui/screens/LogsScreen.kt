package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.ActivityLogEntity
import com.example.data.model.ApiReportEntity
import com.example.data.repository.WaReportSendFormat
import com.example.engine.DataStatusEntry
import com.example.engine.ReportExportMode
import com.example.engine.ReportExporter
import com.example.ui.theme.AmberGold
import com.example.ui.theme.CoralRed
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NeonEmerald
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TerminalBorder
import com.example.ui.viewmodel.MainViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LogsScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    val reports by viewModel.recentReports.collectAsStateWithLifecycle()
    val activityLogs by viewModel.recentActivityLogs.collectAsStateWithLifecycle()
    val csvDatasets by viewModel.csvDatasets.collectAsStateWithLifecycle()
    val csvRows by viewModel.csvRows.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val isSendingWaTest by viewModel.isSendingWaTestReport.collectAsStateWithLifecycle()

    var sectionTab by remember { mutableStateOf("STATUS") } // STATUS, REPORTS, ACTIVITY
    var statusFilterMode by remember { mutableStateOf("ALL") } // ALL, SUKSES, GAGAL
    var filterMode by remember { mutableStateOf("ALL") }
    var showClearConfirm by remember { mutableStateOf(false) }

    var waGroupInput by remember { mutableStateOf(settings.autoSendWaGroupName) }
    LaunchedEffect(settings.autoSendWaGroupName) {
        waGroupInput = settings.autoSendWaGroupName
    }

    val statusEntries = remember(csvDatasets, csvRows) {
        ReportExporter.buildStatusEntries(csvDatasets, csvRows)
    }
    val suksesDataCount = remember(statusEntries) { statusEntries.count { it.isSuccess } }
    val gagalDataCount = remember(statusEntries) { statusEntries.size - suksesDataCount }
    val filteredStatusEntries = remember(statusEntries, statusFilterMode) {
        when (statusFilterMode) {
            "SUKSES" -> statusEntries.filter { it.isSuccess }
            "GAGAL" -> statusEntries.filter { !it.isSuccess }
            else -> statusEntries
        }
    }

    val filteredReports = remember(reports, filterMode) {
        when (filterMode) {
            "SUKSES" -> reports.filter { it.outcome == "SUKSES" }
            "GAGAL" -> reports.filter { it.outcome != "SUKSES" }
            else -> reports
        }
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Laporan & Log Bot", style = MaterialTheme.typography.titleLarge)
                            Text(
                                text = "Data: ${statusEntries.size} (SUKSES $suksesDataCount • GAGAL $gagalDataCount) • API: ${reports.size}",
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(
                            onClick = { showClearConfirm = true },
                            modifier = Modifier.testTag("clear_logs_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteSweep,
                                contentDescription = "Hapus status data, respon server, dan log aktivitas (isi data CSV tetap aman)"
                            )
                        }
                    }

                    Button(
                        onClick = { viewModel.exportTwoReportFiles(context, ReportExportMode.STATUS_ONLY) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("export_status_only_btn"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = NeonEmerald,
                            contentColor = ObsidianBg
                        )
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Unduh / Bagikan Status Data (1 File)", fontWeight = FontWeight.Bold)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { viewModel.exportTwoReportFiles(context, ReportExportMode.LOGS_AND_REPORTS) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("export_logs_reports_btn"),
                            border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.7f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = ElectricCyan),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = "Log & Respon (2 File)",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                        }
                        OutlinedButton(
                            onClick = { viewModel.exportTwoReportFiles(context, ReportExportMode.ALL) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("export_two_reports_btn"),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = "Semua (3 File)",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                        }
                    }

                    AutoSendWaReportCard(
                        enabled = settings.autoSendWaReport,
                        groupName = waGroupInput,
                        selectedFormat = settings.resolvedWaReportFormat,
                        isSendingTest = isSendingWaTest,
                        onToggleEnabled = { viewModel.setAutoSendWaReport(it, context) },
                        onGroupNameChange = { waGroupInput = it },
                        onSelectFormat = { viewModel.setAutoSendWaFormat(it) },
                        onSave = {
                            viewModel.saveAutoSendWaConfig(
                                groupName = waGroupInput,
                                format = settings.resolvedWaReportFormat,
                                context = context
                            )
                        },
                        onTestSend = {
                            viewModel.testSendWaStatusReport(
                                groupName = waGroupInput,
                                format = settings.resolvedWaReportFormat,
                                context = context
                            )
                        }
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FilterChip(
                            selected = sectionTab == "STATUS",
                            onClick = { sectionTab = "STATUS" },
                            label = { Text("Status Data (${statusEntries.size})") },
                            modifier = Modifier.testTag("logs_tab_status")
                        )
                        FilterChip(
                            selected = sectionTab == "REPORTS",
                            onClick = { sectionTab = "REPORTS" },
                            label = { Text("Laporan API (${reports.size})") },
                            modifier = Modifier.testTag("logs_tab_reports")
                        )
                        FilterChip(
                            selected = sectionTab == "ACTIVITY",
                            onClick = { sectionTab = "ACTIVITY" },
                            label = { Text("Log Aktivitas (${activityLogs.size})") },
                            modifier = Modifier.testTag("logs_tab_activity")
                        )
                    }

                    when (sectionTab) {
                        "STATUS" -> {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                FilterChip(
                                    selected = statusFilterMode == "ALL",
                                    onClick = { statusFilterMode = "ALL" },
                                    label = { Text("Semua (${statusEntries.size})") },
                                    modifier = Modifier.testTag("status_filter_all")
                                )
                                FilterChip(
                                    selected = statusFilterMode == "SUKSES",
                                    onClick = { statusFilterMode = "SUKSES" },
                                    label = { Text("SUKSES ($suksesDataCount)") },
                                    modifier = Modifier.testTag("status_filter_sukses"),
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = NeonEmerald.copy(alpha = 0.18f),
                                        selectedLabelColor = NeonEmerald
                                    ),
                                    border = FilterChipDefaults.filterChipBorder(
                                        enabled = true,
                                        selected = statusFilterMode == "SUKSES",
                                        selectedBorderColor = NeonEmerald
                                    )
                                )
                                FilterChip(
                                    selected = statusFilterMode == "GAGAL",
                                    onClick = { statusFilterMode = "GAGAL" },
                                    label = { Text("GAGAL ($gagalDataCount)") },
                                    modifier = Modifier.testTag("status_filter_gagal"),
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = CoralRed.copy(alpha = 0.18f),
                                        selectedLabelColor = CoralRed
                                    ),
                                    border = FilterChipDefaults.filterChipBorder(
                                        enabled = true,
                                        selected = statusFilterMode == "GAGAL",
                                        selectedBorderColor = CoralRed
                                    )
                                )
                            }
                        }

                        "REPORTS" -> {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                FilterChip(
                                    selected = filterMode == "ALL",
                                    onClick = { filterMode = "ALL" },
                                    label = { Text("Semua (${reports.size})") }
                                )
                                FilterChip(
                                    selected = filterMode == "SUKSES",
                                    onClick = { filterMode = "SUKSES" },
                                    label = { Text("SUKSES (${reports.count { it.outcome == "SUKSES" }})") }
                                )
                                FilterChip(
                                    selected = filterMode == "GAGAL",
                                    onClick = { filterMode = "GAGAL" },
                                    label = { Text("GAGAL (${reports.count { it.outcome != "SUKSES" }})") }
                                )
                            }
                        }
                    }
                }
            }

            when (sectionTab) {
                "STATUS" -> {
                    if (filteredStatusEntries.isEmpty()) {
                        val emptyTitle = when (statusFilterMode) {
                            "SUKSES" -> "Belum Ada Data SUKSES"
                            "GAGAL" -> "Belum Ada Data GAGAL"
                            else -> "Belum Ada Laporan Status Data"
                        }
                        item {
                            EmptyReportsCard(
                                title = emptyTitle,
                                subtitle = "Data CSV yang sudah selesai diproses (SUKSES atau GAGAL) tampil otomatis di sini dengan NAMA CSV, NAMA, NO KENDARAAN, dan STATUS, lalu ikut diunduh sebagai file ke-3 (laporan_status_data)."
                            )
                        }
                    } else {
                        items(filteredStatusEntries, key = { "status_${it.rowId}" }) { entry ->
                            DataStatusRowCard(entry = entry)
                        }
                    }
                }

                "REPORTS" -> {
                    if (filteredReports.isEmpty()) {
                        item {
                            EmptyReportsCard(
                                title = "Belum Ada Laporan Respon Server",
                                subtitle = "Setiap tembakan API Google Form (attempt, status code, tok/tag, headers, dan response body) tercatat lengkap untuk diekspor menjadi 3 file laporan bersama status data dan log kegiatan."
                            )
                        }
                    } else {
                        items(filteredReports, key = { "report_${it.id}" }) { report ->
                            ApiReportCard(report = report)
                        }
                    }
                }

                else -> {
                    if (activityLogs.isEmpty()) {
                        item {
                            EmptyReportsCard(
                                title = "Belum Ada Log Aktivitas Bot",
                                subtitle = "Seluruh aktivitas bot tercatat lengkap untuk diekspor menjadi 3 file laporan bersama status data dan respon server."
                            )
                        }
                    } else {
                        items(activityLogs, key = { "activity_${it.id}" }) { log ->
                            ActivityLogRowCard(log = log)
                        }
                    }
                }
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Hapus Semua Laporan?") },
            text = {
                Text(
                    "Semua status data (SUKSES/GAGAL), respon server, dan log kegiatan akan dibersihkan. Isi data CSV tetap aman (statusnya direset ke PENDING)."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearConfirm = false
                        viewModel.clearAllReportsAndLogs(context)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CoralRed,
                        contentColor = ObsidianBg
                    ),
                    modifier = Modifier.testTag("confirm_clear_logs_btn")
                ) {
                    Text("Ya, Hapus", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("Batal")
                }
            }
        )
    }
}

@Composable
private fun DataStatusRowCard(entry: DataStatusEntry) {
    val statusColor = if (entry.isSuccess) NeonEmerald else CoralRed

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("data_status_card_${entry.rowId}"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.4f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "NAMA CSV: ${entry.csvName}",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ElectricCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "NAMA: ${entry.nama}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "NO KENDARAAN: ${entry.nomor}",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Surface(
                color = statusColor.copy(alpha = 0.16f),
                shape = RoundedCornerShape(6.dp),
                border = BorderStroke(1.dp, statusColor.copy(alpha = 0.5f))
            ) {
                Text(
                    text = entry.statusLabel,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = statusColor,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
    }
}

@Composable
private fun EmptyReportsCard(title: String, subtitle: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.History,
                contentDescription = null,
                tint = ElectricCyan,
                modifier = Modifier.size(40.dp)
            )
            Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun ApiReportCard(report: ApiReportEntity) {
    var expanded by remember { mutableStateOf(false) }
    val timeStr = remember(report.timestamp) {
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(report.timestamp))
    }
    val isOk = report.outcome == "SUKSES"
    val statusColor = if (isOk) NeonEmerald else CoralRed

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = statusColor.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(
                        text = if (report.statusCode > 0) "${report.statusCode}" else report.outcome,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${report.profileName} • Baris ${report.rowNumber}/${report.totalRows} (${report.nama})",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "$timeStr • ${report.phase} #${report.attempt}/${report.maxAttempts} • ${report.durationMs ?: 0}ms • ${report.kind}",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = "Lihat detail respon",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Text(
                text = report.detail.ifBlank { report.requestUrl },
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 11.sp,
                color = if (isOk) ElectricCyan else AmberGold,
                maxLines = if (expanded) 4 else 1,
                overflow = TextOverflow.Ellipsis
            )

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ObsidianBg, RoundedCornerShape(6.dp))
                        .border(1.dp, TerminalBorder, RoundedCornerShape(6.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Email: ${report.email} | Nomor: ${report.nomor} | tok:${report.hasTok} tag:${report.hasTag}",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = AmberGold
                    )
                    if (report.sentKeys.isNotBlank()) {
                        Text(
                            text = "Keys: ${report.sentKeys}",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = ElectricCyan
                        )
                    }
                    if (report.responseHeaders.isNotBlank()) {
                        Text(
                            text = "Headers:\n${report.responseHeaders}",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Body:\n${report.responseBody.ifBlank { "(kosong)" }}",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@Composable
private fun ActivityLogRowCard(log: ActivityLogEntity) {
    val timeStr = remember(log.timestamp) {
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(log.timestamp))
    }
    val tagColor = when (log.tag) {
        "OK" -> NeonEmerald
        "ERR" -> CoralRed
        "WA", "WARN", "RETRY", "BURST", "WAIT" -> AmberGold
        else -> ElectricCyan
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, TerminalBorder)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "$timeStr [${log.tag}]",
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = tagColor
            )
            Text(
                text = log.message,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AutoSendWaReportCard(
    enabled: Boolean,
    groupName: String,
    selectedFormat: WaReportSendFormat,
    isSendingTest: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onGroupNameChange: (String) -> Unit,
    onSelectFormat: (WaReportSendFormat) -> Unit,
    onSave: () -> Unit,
    onTestSend: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (enabled) NeonEmerald.copy(alpha = 0.55f) else TerminalBorder
        ),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "Auto-Kirim Status ke Grup WA Web",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Kirim otomatis setelah bot selesai running. Mode Teks paling stabil di WebView Android.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.testTag("auto_send_wa_switch")
                )
            }

            OutlinedTextField(
                value = groupName,
                onValueChange = onGroupNameChange,
                label = { Text("Nama Grup WA Target") },
                placeholder = { Text("simulasi") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("auto_send_wa_group_input")
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                WaReportSendFormat.entries.forEach { fmt ->
                    val tag = when (fmt) {
                        WaReportSendFormat.TEXT -> "auto_send_wa_fmt_text"
                        WaReportSendFormat.FILE -> "auto_send_wa_fmt_file"
                        WaReportSendFormat.BOTH -> "auto_send_wa_fmt_both"
                    }
                    FilterChip(
                        selected = selectedFormat == fmt,
                        onClick = { onSelectFormat(fmt) },
                        label = { Text(fmt.shortLabel) },
                        modifier = Modifier.testTag(tag),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ElectricCyan.copy(alpha = 0.18f),
                            selectedLabelColor = ElectricCyan
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selectedFormat == fmt,
                            selectedBorderColor = ElectricCyan
                        )
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onSave,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("auto_send_wa_save_btn"),
                    border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.7f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = ElectricCyan)
                ) {
                    Text("Simpan", fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = onTestSend,
                    enabled = !isSendingTest,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("auto_send_wa_test_btn"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NeonEmerald,
                        contentColor = ObsidianBg
                    )
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (isSendingTest) "Mengirim..." else "Tes Kirim",
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
