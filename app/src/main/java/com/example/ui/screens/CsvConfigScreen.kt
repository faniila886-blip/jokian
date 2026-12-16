package com.example.ui.screens

import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.BrowserProfile
import com.example.data.model.CsvDatasetEntity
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CsvConfigScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    val csvDatasets by viewModel.csvDatasets.collectAsStateWithLifecycle()
    val allCsvRows by viewModel.csvRows.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val csvLinkImportState by viewModel.csvLinkImportState.collectAsStateWithLifecycle()

    var showPasteDialog by remember { mutableStateOf(false) }
    var showImportLinkDialog by remember { mutableStateOf(false) }
    var editingDataset by remember { mutableStateOf<CsvDatasetEntity?>(null) }
    var editingRow by remember { mutableStateOf<CsvRowEntity?>(null) }
    var addingRowToDatasetId by remember { mutableStateOf<Long?>(null) }
    var inspectedDatasetId by remember { mutableLongStateOf(0L) }
    var rowTargetProfileId by remember { mutableLongStateOf(0L) } // 0L = Default Global

    var apiAttemptsInput by remember(settings.apiMaxAttempts) { mutableStateOf(settings.apiMaxAttempts.toString()) }
    var spamShotsInput by remember(settings.spamMaxShots) { mutableStateOf(settings.spamMaxShots.toString()) }
    var spamIntervalMinInput by remember(settings.spamIntervalMinMs) { mutableStateOf(settings.spamIntervalMinMs.toString()) }
    var spamIntervalMaxInput by remember(settings.spamIntervalMaxMs) { mutableStateOf(settings.spamIntervalMaxMs.toString()) }

    val activeGlobalDatasetId = remember(csvDatasets, settings.activeCsvDatasetId) {
        csvDatasets.firstOrNull { it.id == settings.activeCsvDatasetId }?.id
            ?: csvDatasets.firstOrNull()?.id ?: 0L
    }

    LaunchedEffect(csvDatasets, activeGlobalDatasetId) {
        if (csvDatasets.none { it.id == inspectedDatasetId }) {
            inspectedDatasetId = activeGlobalDatasetId
        }
    }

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
        }.getOrNull() ?: "data_${csvDatasets.size + 1}.csv"

        viewModel.importCsvText(displayName, content) { count, newId ->
            if (count > 0) {
                inspectedDatasetId = newId
                Toast.makeText(context, "CSV '$displayName' ditambahkan ($count baris).", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "Format CSV tidak valid.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val inspectedDataset = csvDatasets.firstOrNull { it.id == inspectedDatasetId }
    val inspectedRows = remember(allCsvRows, inspectedDatasetId) {
        allCsvRows.filter { it.datasetId == inspectedDatasetId }.sortedBy { it.rowIndex }
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Import / Tambah CSV Card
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
                                Text("Daftar CSV Multi-Data (${csvDatasets.size} File)", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "Setiap import CSV akan ditambahkan ke daftar (tidak menimpa CSV lama). Tiap profile di tab Akun bisa memilih file CSV-nya sendiri.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (csvDatasets.isNotEmpty()) {
                                IconButton(
                                    onClick = { viewModel.clearAllCsvDatasets() },
                                    modifier = Modifier.testTag("clear_all_csv_btn")
                                ) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = "Hapus semua CSV", tint = CoralRed)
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
                                Text("Tambah CSV", fontWeight = FontWeight.Bold)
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

                        OutlinedButton(
                            onClick = {
                                viewModel.resetCsvLinkImportState()
                                showImportLinkDialog = true
                            },
                            border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.7f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("import_csv_link_btn")
                        ) {
                            Icon(Icons.Default.CloudDownload, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Import via Link / Google Drive",
                                color = ElectricCyan,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            // 2. All Imported CSV Datasets List (each with individual Delete button)
            if (csvDatasets.isEmpty()) {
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
                            Text("Belum Ada Daftar CSV", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Tekan Tambah CSV, Paste CSV, atau Import via Link / Google Drive untuk mengambil banyak file CSV sekaligus.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(csvDatasets, key = { "dataset_${it.id}" }) { dataset ->
                    val dsRows = allCsvRows.filter { it.datasetId == dataset.id }
                    val assignedProfiles = profiles.filter { p ->
                        p.selectedCsvDatasetId == dataset.id ||
                            (p.selectedCsvDatasetId == 0L && dataset.id == activeGlobalDatasetId)
                    }
                    CsvDatasetCard(
                        dataset = dataset,
                        rows = dsRows,
                        isGlobalDefault = dataset.id == activeGlobalDatasetId,
                        isInspected = dataset.id == inspectedDatasetId,
                        assignedProfiles = assignedProfiles,
                        onInspect = { inspectedDatasetId = dataset.id },
                        onSetDefault = {
                            viewModel.selectGlobalCsvDataset(dataset.id)
                            inspectedDatasetId = dataset.id
                        },
                        onEditDataset = { editingDataset = dataset },
                        onDelete = { viewModel.deleteCsvDataset(dataset) }
                    )
                }
            }

            // 3. Inspected CSV Rows Section
            if (inspectedDataset != null) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.45f))
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Baris Data: ${inspectedDataset.name} (${inspectedRows.size} baris)",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = ElectricCyan
                                    )
                                    Text(
                                        text = "Ketuk baris untuk set aktif, atau tekan ikon pensil untuk edit.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                OutlinedButton(
                                    onClick = { editingDataset = inspectedDataset },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.testTag("edit_inspected_csv_text_btn")
                                ) {
                                    Icon(Icons.Default.Edit, null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Edit Teks", fontSize = 11.sp)
                                }
                                Button(
                                    onClick = { addingRowToDatasetId = inspectedDataset.id },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = ElectricCyan,
                                        contentColor = ObsidianBg
                                    ),
                                    modifier = Modifier.testTag("add_csv_row_btn")
                                ) {
                                    Icon(Icons.Default.Add, null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Baris", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                FilterChip(
                                    selected = rowTargetProfileId == 0L,
                                    onClick = { rowTargetProfileId = 0L },
                                    label = { Text("Default Global", fontSize = 11.sp) }
                                )
                                profiles.forEach { prof ->
                                    FilterChip(
                                        selected = rowTargetProfileId == prof.id,
                                        onClick = { rowTargetProfileId = prof.id },
                                        label = { Text(prof.name, fontSize = 11.sp) }
                                    )
                                }
                            }
                        }
                    }
                }

                if (inspectedRows.isEmpty()) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, TerminalBorder)
                        ) {
                            Text(
                                text = "CSV ini belum memiliki baris. Tekan tombol + Baris di atas untuk menambah data.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }
                } else {
                    items(inspectedRows, key = { "csv_row_${it.datasetId}_${it.id}" }) { row ->
                        val targetProf = profiles.firstOrNull { it.id == rowTargetProfileId }
                        val isActive = if (targetProf == null) {
                            inspectedDataset.id == activeGlobalDatasetId && row.rowIndex == settings.currentCsvIndex
                        } else {
                            targetProf.selectedCsvDatasetId == inspectedDataset.id && row.rowIndex == targetProf.selectedCsvRowIndex
                        }

                        CsvRowCard(
                            row = row,
                            isActive = isActive,
                            onSelect = {
                                if (targetProf == null) {
                                    viewModel.setCurrentCsvIndex(row.rowIndex, inspectedDataset.id)
                                    Toast.makeText(
                                        context,
                                        "Default Global: ${inspectedDataset.name} baris #${row.rowIndex + 1}",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    viewModel.assignProfileCsv(targetProf.id, inspectedDataset.id, row.rowIndex)
                                    Toast.makeText(
                                        context,
                                        "${targetProf.name}: ${inspectedDataset.name} baris #${row.rowIndex + 1}",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            onEdit = { editingRow = row },
                            onDelete = {
                                viewModel.deleteCsvRow(row)
                                Toast.makeText(
                                    context,
                                    "Baris #${row.rowIndex + 1} dihapus.",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        )
                    }
                }
            }

            // 4. Multi-Profile Row Strategy & Bot Engine Config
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
                        Text("Strategi Multi-Profile & API • GForm Joki", style = MaterialTheme.typography.titleMedium)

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
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = spamShotsInput,
                                onValueChange = { spamShotsInput = it.filter { c -> c.isDigit() } },
                                label = { Text("Spam Shots (Bebas)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = spamIntervalMinInput,
                                onValueChange = { spamIntervalMinInput = it.filter { c -> c.isDigit() } },
                                label = { Text("Interval Min (ms)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = spamIntervalMaxInput,
                                onValueChange = { spamIntervalMaxInput = it.filter { c -> c.isDigit() } },
                                label = { Text("Interval Max (ms)") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Text(
                            text = "Spam Shots tidak dibatasi. Isi Interval Min & Max berbeda (misal 100 dan 300) untuk jeda acak tiap tembakan, atau samakan untuk jeda tetap.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Button(
                            onClick = {
                                val retry = (apiAttemptsInput.toIntOrNull() ?: 20).coerceAtLeast(1)
                                val shots = (spamShotsInput.toIntOrNull() ?: 20).coerceAtLeast(1)
                                val minMs = (spamIntervalMinInput.toIntOrNull() ?: 100).coerceAtLeast(0)
                                val maxMs = (spamIntervalMaxInput.toIntOrNull() ?: minMs).coerceAtLeast(0)
                                val finalMin = minOf(minMs, maxMs)
                                val finalMax = maxOf(minMs, maxMs)
                                viewModel.setApiConfig(retry, shots, finalMin, finalMax)
                                val intervalDesc = if (finalMin == finalMax) "${finalMin}ms" else "${finalMin}-${finalMax}ms acak"
                                Toast.makeText(
                                    context,
                                    "Tersimpan: ${shots}x shots • interval $intervalDesc",
                                    Toast.LENGTH_SHORT
                                ).show()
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
        }
    }

    if (showPasteDialog) {
        PasteCsvDialog(
            defaultFileName = "csv_${csvDatasets.size + 1}.csv",
            onDismiss = { showPasteDialog = false },
            onImport = { name, raw ->
                showPasteDialog = false
                viewModel.importCsvText(name, raw) { count, newId ->
                    if (count > 0) {
                        inspectedDatasetId = newId
                        Toast.makeText(context, "CSV '$name' ditambahkan ($count baris).", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "Format CSV tidak valid.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }

    if (showImportLinkDialog) {
        CsvImportLinkDialog(
            initialUrl = settings.lastCsvImportUrl,
            profiles = profiles,
            existingDatasets = csvDatasets,
            state = csvLinkImportState,
            onUrlEdited = { viewModel.clearCsvLinkInspected() },
            onInspect = { url, authOption, overwrite ->
                viewModel.inspectCsvLink(url, authOption, overwrite)
            },
            onImportItems = { items, sourceUrl, authOption, overwrite ->
                viewModel.importRemoteCsvItems(items, sourceUrl, authOption, overwrite)
            },
            onCompleted = { firstId, message ->
                if (firstId > 0L) inspectedDatasetId = firstId
                showImportLinkDialog = false
                viewModel.resetCsvLinkImportState()
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            },
            onDismiss = {
                showImportLinkDialog = false
                viewModel.resetCsvLinkImportState()
            }
        )
    }
    editingDataset?.let { ds ->
        val dsRows = remember(allCsvRows, ds.id) {
            allCsvRows.filter { it.datasetId == ds.id }.sortedBy { it.rowIndex }
        }
        EditCsvDatasetDialog(
            dataset = ds,
            rows = dsRows,
            onDismiss = { editingDataset = null },
            onSave = { newName, rawText ->
                viewModel.updateCsvDatasetFromText(ds, newName, rawText) { updatedCount ->
                    if (updatedCount > 0) {
                        editingDataset = null
                        Toast.makeText(
                            context,
                            "CSV '$newName' disimpan ($updatedCount baris).",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(
                            context,
                            "Format CSV tidak valid (butuh header + minimal 1 baris data).",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        )
    }

    editingRow?.let { targetRow ->
        val dsName = csvDatasets.firstOrNull { it.id == targetRow.datasetId }?.name ?: "CSV"
        EditCsvRowDialog(
            datasetName = dsName,
            existingRow = targetRow,
            onDismiss = { editingRow = null },
            onSave = { email, nama, nomor, foto, status ->
                editingRow = null
                viewModel.updateCsvRow(
                    targetRow.copy(
                        email = email,
                        nama = nama,
                        nomor = nomor,
                        fotoKendaraan = foto,
                        status = status
                    )
                )
                Toast.makeText(context, "Baris #${targetRow.rowIndex + 1} diperbarui.", Toast.LENGTH_SHORT).show()
            }
        )
    }

    addingRowToDatasetId?.let { dsId ->
        val dsName = csvDatasets.firstOrNull { it.id == dsId }?.name ?: "CSV"
        EditCsvRowDialog(
            datasetName = dsName,
            existingRow = null,
            onDismiss = { addingRowToDatasetId = null },
            onSave = { email, nama, nomor, foto, status ->
                addingRowToDatasetId = null
                viewModel.addCsvRow(
                    datasetId = dsId,
                    email = email,
                    nama = nama,
                    nomor = nomor,
                    fotoKendaraan = foto,
                    status = status
                )
                Toast.makeText(context, "Baris baru ditambahkan ke $dsName.", Toast.LENGTH_SHORT).show()
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CsvDatasetCard(
    dataset: CsvDatasetEntity,
    rows: List<CsvRowEntity>,
    isGlobalDefault: Boolean,
    isInspected: Boolean,
    assignedProfiles: List<BrowserProfile>,
    onInspect: () -> Unit,
    onSetDefault: () -> Unit,
    onEditDataset: () -> Unit,
    onDelete: () -> Unit
) {
    val pendingCount = rows.count { it.status == "PENDING" }
    val successCount = rows.count { it.status == "SUCCESS" }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onInspect)
            .testTag("csv_dataset_card_${dataset.id}"),
        colors = CardDefaults.cardColors(
            containerColor = if (isInspected) ElectricCyan.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surface
        ),
        border = BorderStroke(
            width = if (isInspected || isGlobalDefault) 1.5.dp else 1.dp,
            color = when {
                isInspected -> ElectricCyan
                isGlobalDefault -> NeonEmerald.copy(alpha = 0.7f)
                else -> TerminalBorder
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Description, null, tint = ElectricCyan, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = dataset.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${rows.size} baris • $pendingCount pending • $successCount sukses",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (isGlobalDefault) {
                    Surface(color = NeonEmerald.copy(alpha = 0.16f), shape = RoundedCornerShape(6.dp)) {
                        Text(
                            text = "DEFAULT",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = NeonEmerald,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
                IconButton(
                    onClick = onEditDataset,
                    modifier = Modifier.testTag("edit_csv_dataset_btn_${dataset.id}")
                ) {
                    Icon(Icons.Default.Edit, contentDescription = "Edit CSV ${dataset.name}", tint = ElectricCyan)
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_csv_dataset_btn_${dataset.id}")
                ) {
                    Icon(Icons.Default.Delete, contentDescription = "Hapus CSV ${dataset.name}", tint = CoralRed)
                }
            }

            if (assignedProfiles.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    assignedProfiles.forEach { p ->
                        Surface(
                            color = ElectricCyan.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(5.dp)
                        ) {
                            Text(
                                text = "${p.name} (#${p.selectedCsvRowIndex + 1})",
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                color = ElectricCyan,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onInspect,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (isInspected) "Sedang Dilihat" else "Lihat Baris (${rows.size})",
                        fontSize = 11.sp
                    )
                }
                if (!isGlobalDefault) {
                    Button(
                        onClick = onSetDefault,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = NeonEmerald.copy(alpha = 0.18f),
                            contentColor = NeonEmerald
                        )
                    ) {
                        Text("Jadikan Default", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun CsvRowCard(
    row: CsvRowEntity,
    isActive: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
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
                .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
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
                        text = row.nama.ifBlank { "(Tanpa Nama)" },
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
            Spacer(Modifier.width(6.dp))
            Surface(color = statusColor.copy(alpha = 0.16f), shape = RoundedCornerShape(6.dp)) {
                Text(
                    text = if (isActive && row.status == "PENDING") "AKTIF" else row.status,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = statusColor,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                )
            }
            IconButton(
                onClick = onEdit,
                modifier = Modifier.testTag("edit_csv_row_btn_${row.rowIndex}")
            ) {
                Icon(Icons.Default.Edit, contentDescription = "Edit baris #${row.rowIndex + 1}", tint = ElectricCyan, modifier = Modifier.size(18.dp))
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.testTag("delete_csv_row_btn_${row.rowIndex}")
            ) {
                Icon(Icons.Default.Delete, contentDescription = "Hapus baris #${row.rowIndex + 1}", tint = CoralRed, modifier = Modifier.size(18.dp))
            }
        }
    }
}
