package com.example.ui.screens

import android.net.Uri
import android.provider.OpenableColumns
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.UploadFile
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.CsvRowEntity
import com.example.data.repository.MultiProfileRowMode
import com.example.ui.theme.AmberGold
import com.example.ui.theme.CoralRed
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NeonEmerald
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TerminalBorder
import com.example.ui.viewmodel.MainViewModel

@Composable
fun CsvConfigScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    val csvRows by viewModel.csvRows.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    var showPasteDialog by remember { mutableStateOf(false) }
    var apiAttemptsInput by remember(settings.apiMaxAttempts) { mutableStateOf(settings.apiMaxAttempts.toString()) }
    var spamShotsInput by remember(settings.spamMaxShots) { mutableStateOf(settings.spamMaxShots.toString()) }
    var spamIntervalInput by remember(settings.spamIntervalMs) { mutableStateOf(settings.spamIntervalMs.toString()) }

    val openCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val content = runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()

        if (content.isNullOrBlank()) {
            Toast.makeText(context, "Gagal membaca file CSV.", Toast.LENGTH_SHORT).show()
            return@rememberLauncherForActivityResult
        }

        val displayName = runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
            }
        }.getOrNull() ?: "data.csv"

        viewModel.importCsvText(displayName, content) { count ->
            Toast.makeText(
                context,
                if (count > 0) "CSV dimuat: $count baris." else "Format CSV tidak valid.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Import / Paste CSV Card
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
                            Icon(Icons.Default.TableChart, null, tint = ElectricCyan, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Data CSV Target Form", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = if (settings.lastCsvFileName.isNotBlank()) {
                                        "${settings.lastCsvFileName} • ${csvRows.size} baris"
                                    } else {
                                        "Kolom: EMAIL, NAMA, NOMOR (NO KENDARAAN), FOTO KENDARAAN"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (csvRows.isNotEmpty()) {
                                IconButton(
                                    onClick = { viewModel.clearCsvRows() },
                                    modifier = Modifier.testTag("clear_csv_btn")
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = "Hapus CSV", tint = CoralRed)
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    openCsvLauncher.launch(
                                        arrayOf("text/*", "text/csv", "text/comma-separated-values", "*/*")
                                    )
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("upload_csv_btn"),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ElectricCyan,
                                    contentColor = ObsidianBg
                                )
                            ) {
                                Icon(Icons.Default.UploadFile, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Pilih File CSV", fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = { showPasteDialog = true },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("paste_csv_btn")
                            ) {
                                Icon(Icons.Default.ContentPaste, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Paste CSV")
                            }
                        }
                    }
                }
            }

            // 2. Multi-Profile Row Strategy & Bot Engine Config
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
                        Text("Strategi Multi-Profile & API v2.2.0", style = MaterialTheme.typography.titleMedium)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            MultiProfileRowMode.entries.forEach { mode ->
                                val selected = settings.multiProfileRowMode == mode.name
                                FilterChip(
                                    selected = selected,
                                    onClick = { viewModel.setMultiProfileRowMode(mode.name) },
                                    label = { Text(mode.label, fontSize = 11.sp) },
                                    modifier = Modifier.weight(1f),
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = ElectricCyan.copy(alpha = 0.2f),
                                        selectedLabelColor = ElectricCyan
                                    )
                                )
                            }
                        }
                        val activeMode = MultiProfileRowMode.entries.firstOrNull {
                            it.name == settings.multiProfileRowMode
                        } ?: MultiProfileRowMode.SAME_ROW_ALL_PROFILES
                        Text(
                            text = activeMode.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = apiAttemptsInput,
                                onValueChange = { apiAttemptsInput = it.filter { c -> c.isDigit() } },
                                label = { Text("Normal Retry") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = spamShotsInput,
                                onValueChange = { spamShotsInput = it.filter { c -> c.isDigit() } },
                                label = { Text("Spam Shots") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = spamIntervalInput,
                                onValueChange = { spamIntervalInput = it.filter { c -> c.isDigit() } },
                                label = { Text("Interval ms") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Button(
                            onClick = {
                                val retry = apiAttemptsInput.toIntOrNull() ?: 20
                                val shots = spamShotsInput.toIntOrNull() ?: 20
                                val interval = spamIntervalInput.toIntOrNull() ?: 300
                                viewModel.setApiConfig(retry, shots, interval)
                                Toast.makeText(context, "Konfigurasi API disimpan.", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("save_api_config_btn"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NeonEmerald,
                                contentColor = ObsidianBg
                            )
                        ) {
                            Text("Simpan Parameter Tembak API", fontWeight = FontWeight.Bold)
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Kompres Foto Target 3–5 KB", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "Mengikuti skrip: JPEG terkompresi cepat agar upload Drive & submit form kilat.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.compressPhotoEnabled,
                                onCheckedChange = { viewModel.setCompressPhotoEnabled(it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = ObsidianBg,
                                    checkedTrackColor = NeonEmerald
                                )
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Khusus Link forms.gle/", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "Jika nonaktif, link docs.google.com/forms/ langsung dari WA juga akan ditembak.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.onlyFormsGleLinks,
                                onCheckedChange = { viewModel.setOnlyFormsGleLinks(it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = ObsidianBg,
                                    checkedTrackColor = ElectricCyan
                                )
                            )
                        }
                    }
                }
            }

            // 3. CSV Rows List
            if (csvRows.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("Belum Ada Baris CSV", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Pilih file CSV atau Paste CSV agar semua profile Google siap menembak form saat link WA tertangkap.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                item {
                    Text(
                        text = "Daftar Baris CSV (Ketuk untuk pilih baris aktif)",
                        style = MaterialTheme.typography.titleSmall,
                        color = ElectricCyan
                    )
                }
                items(csvRows, key = { it.id }) { row ->
                    CsvRowCard(
                        row = row,
                        isActive = row.rowIndex == settings.currentCsvIndex,
                        onSelect = { viewModel.setCurrentCsvIndex(row.rowIndex) }
                    )
                }
            }
        }
    }

    if (showPasteDialog) {
        PasteCsvDialog(
            onDismiss = { showPasteDialog = false },
            onImport = { name, raw ->
                showPasteDialog = false
                viewModel.importCsvText(name, raw) { count ->
                    Toast.makeText(
                        context,
                        if (count > 0) "CSV dimuat: $count baris." else "Format CSV tidak valid.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }
}

@Composable
private fun CsvRowCard(
    row: CsvRowEntity,
    isActive: Boolean,
    onSelect: () -> Unit
) {
    val statusColor = when (row.status) {
        "SUCCESS" -> NeonEmerald
        "FAILED" -> CoralRed
        else -> if (isActive) ElectricCyan else AmberGold
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .testTag("csv_row_${row.rowIndex}"),
        colors = CardDefaults.cardColors(
            containerColor = if (isActive) ElectricCyan.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surface
        ),
        border = BorderStroke(
            width = if (isActive) 1.5.dp else 1.dp,
            color = if (isActive) ElectricCyan else TerminalBorder
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "#${row.rowIndex + 1}",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        color = ElectricCyan
                    )
                    Text(
                        text = row.nama,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (isActive) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = "Baris aktif",
                            tint = ElectricCyan,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
                Text(
                    text = "${row.nomor} • ${row.email}",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (row.fotoKendaraan.isNotBlank()) {
                    Text(
                        text = "Foto: ${row.fotoKendaraan}",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Surface(color = statusColor.copy(alpha = 0.16f), shape = RoundedCornerShape(6.dp)) {
                Text(
                    text = if (isActive && row.status == "PENDING") "AKTIF" else row.status,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = statusColor,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun PasteCsvDialog(
    onDismiss: () -> Unit,
    onImport: (fileName: String, content: String) -> Unit
) {
    var rawText by remember {
        mutableStateOf("EMAIL,NAMA,NOMOR,FOTO KENDARAAN\n")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Paste Isi CSV") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Mendukung pemisah koma (,) atau titik koma (;). Kolom minimal: EMAIL, NAMA, NOMOR / NO KENDARAAN, FOTO KENDARAAN.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = rawText,
                    onValueChange = { rawText = it },
                    minLines = 6,
                    maxLines = 10,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("paste_csv_input"),
                    textStyle = MaterialTheme.typography.labelMedium
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onImport("pasted_data.csv", rawText) },
                modifier = Modifier.testTag("confirm_paste_csv_btn")
            ) {
                Text("Muat CSV")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Batal") }
        }
    )
}
