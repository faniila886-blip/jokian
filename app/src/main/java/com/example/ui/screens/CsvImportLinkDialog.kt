package com.example.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.example.data.model.BrowserProfile
import com.example.data.model.CsvDatasetEntity
import com.example.engine.CsvLinkImporter
import com.example.engine.RemoteCsvItem
import com.example.engine.RemoteCsvKind
import com.example.ui.theme.AmberGold
import com.example.ui.theme.CoralRed
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NeonEmerald
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TerminalBorder
import com.example.ui.viewmodel.CsvLinkImportUiState
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CsvImportLinkDialog(
    initialUrl: String,
    profiles: List<BrowserProfile>,
    existingDatasets: List<CsvDatasetEntity>,
    state: CsvLinkImportUiState,
    onUrlEdited: () -> Unit,
    onInspect: (url: String, authOption: String, overwriteExisting: Boolean) -> Unit,
    onImportItems: (items: List<RemoteCsvItem>, sourceUrl: String, authOption: String, overwriteExisting: Boolean) -> Unit,
    onCompleted: (firstDatasetId: Long, message: String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var urlInput by remember { mutableStateOf(initialUrl) }
    var authOption by remember { mutableStateOf("auto") }
    var overwriteExisting by remember { mutableStateOf(true) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    val authProfiles = remember(profiles) {
        profiles.filter { it.hasSapisidAuth() || it.capturedCookies.isNotBlank() }
    }
    val existingNames = remember(existingDatasets) {
        existingDatasets.map { it.name.trim().lowercase(Locale.US) }.toSet()
    }

    val inspected = state.inspected
    LaunchedEffect(inspected?.normalizedUrl, inspected?.files) {
        if (inspected != null) {
            if (inspected.normalizedUrl.isNotBlank()) {
                urlInput = inspected.normalizedUrl
            }
            selectedIds = inspected.files.map { it.id }.toSet()
        } else {
            selectedIds = emptySet()
        }
    }

    LaunchedEffect(state.summary) {
        val summary = state.summary ?: return@LaunchedEffect
        if (summary.failed.isEmpty()) {
            val total = summary.createdCount + summary.updatedCount
            val msg = if (total == 1 && !summary.singleFileName.isNullOrBlank()) {
                val action = if (summary.updatedCount > 0) "diperbarui" else "ditambahkan"
                "CSV '${summary.singleFileName}' $action (${summary.singleRowCount} baris)."
            } else {
                "$total CSV diimpor (${summary.createdCount} baru, ${summary.updatedCount} diperbarui)."
            }
            onCompleted(summary.firstDatasetId, msg)
        }
    }

    val looksLikeFolder = remember(urlInput) { CsvLinkImporter.looksLikeFolderUrl(urlInput) }

    AlertDialog(
        onDismissRequest = { if (!state.isBusy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier
            .fillMaxWidth(0.94f)
            .widthIn(max = 560.dp),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.CloudDownload, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(22.dp))
                Text("Import CSV via Link / Drive", style = MaterialTheme.typography.titleMedium)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Mendukung folder Google Drive, file Google Drive, Google Sheets, dan link .csv langsung. Pastikan izin berbagi Drive disetel ke 'Siapa saja yang memiliki link' (Pelihat), atau pilih akun Google yang sudah login.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = urlInput,
                    onValueChange = {
                        urlInput = it
                        if (inspected != null || state.errorMessage != null) {
                            onUrlEdited()
                        }
                    },
                    enabled = !state.isBusy,
                    label = { Text("Link Folder Drive / File CSV") },
                    placeholder = { Text("https://drive.google.com/drive/folders/...", fontSize = 12.sp) },
                    singleLine = true,
                    trailingIcon = {
                        IconButton(
                            enabled = !state.isBusy,
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                                if (clip.isNotEmpty()) {
                                    urlInput = clip
                                    onUrlEdited()
                                } else {
                                    Toast.makeText(context, "Clipboard kosong.", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.testTag("paste_csv_link_btn")
                        ) {
                            Icon(Icons.Default.ContentPaste, contentDescription = "Tempel link dari clipboard", tint = ElectricCyan)
                        }
                    },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("csv_link_url_input")
                )

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Akses Akun Google (opsional)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FilterChip(
                            selected = authOption == "auto",
                            enabled = !state.isBusy,
                            onClick = { authOption = "auto" },
                            label = { Text("Otomatis", fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ElectricCyan.copy(alpha = 0.2f),
                                selectedLabelColor = ElectricCyan
                            )
                        )
                        FilterChip(
                            selected = authOption == "public",
                            enabled = !state.isBusy,
                            onClick = { authOption = "public" },
                            label = { Text("Publik Saja", fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ElectricCyan.copy(alpha = 0.2f),
                                selectedLabelColor = ElectricCyan
                            )
                        )
                        authProfiles.forEach { prof ->
                            val key = prof.id.toString()
                            FilterChip(
                                selected = authOption == key,
                                enabled = !state.isBusy,
                                onClick = { authOption = key },
                                label = {
                                    Text(
                                        text = prof.name,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = NeonEmerald.copy(alpha = 0.2f),
                                    selectedLabelColor = NeonEmerald
                                )
                            )
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, TerminalBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !state.isBusy) { overwriteExisting = !overwriteExisting }
                        .testTag("csv_link_overwrite_toggle")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = overwriteExisting,
                            enabled = !state.isBusy,
                            onCheckedChange = { overwriteExisting = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = ElectricCyan,
                                checkmarkColor = ObsidianBg
                            )
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Timpa CSV jika nama sama", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = "Cocok untuk sync ulang folder Drive (assignment profile tetap aman).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (state.isBusy) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = ElectricCyan.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = state.statusMessage.ifBlank { "Memproses..." },
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp,
                                color = ElectricCyan
                            )
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                                color = ElectricCyan,
                                trackColor = ElectricCyan.copy(alpha = 0.2f)
                            )
                        }
                    }
                }

                state.errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = CoralRed.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, CoralRed.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = err,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 11.sp,
                            color = CoralRed,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                if (inspected != null && inspected.isFolder) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = inspected.folderName,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val skipText = if (inspected.skippedCount > 0) " • ${inspected.skippedCount} non-CSV dilewati" else ""
                                    Text(
                                        text = "${inspected.files.size} file CSV/Sheet$skipText",
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(
                                    enabled = !state.isBusy,
                                    onClick = { onInspect(urlInput.trim(), authOption, overwriteExisting) },
                                    modifier = Modifier.testTag("reload_drive_folder_btn")
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = "Muat ulang folder", tint = ElectricCyan)
                                }
                            }

                            if (inspected.files.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    TextButton(
                                        enabled = !state.isBusy,
                                        onClick = { selectedIds = inspected.files.map { it.id }.toSet() }
                                    ) {
                                        Text("Pilih Semua", fontSize = 11.sp)
                                    }
                                    TextButton(
                                        enabled = !state.isBusy,
                                        onClick = { selectedIds = emptySet() }
                                    ) {
                                        Text("Kosongkan", fontSize = 11.sp)
                                    }
                                }
                            }

                            HorizontalDivider(color = TerminalBorder)

                            if (inspected.files.isEmpty()) {
                                Text(
                                    text = if (inspected.skippedCount > 0) {
                                        "Folder terbuka, tetapi tidak ada file .csv atau Google Sheets."
                                    } else {
                                        "Folder kosong atau belum ada file CSV yang dapat dibaca."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(14.dp)
                                )
                            } else {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 220.dp)
                                        .verticalScroll(rememberScrollState())
                                ) {
                                    inspected.files.forEachIndexed { index, file ->
                                        val checked = file.id in selectedIds
                                        val exists = file.name.trim().lowercase(Locale.US) in existingNames
                                        val isSheet = file.kind == RemoteCsvKind.SHEET
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable(enabled = !state.isBusy) {
                                                    selectedIds = if (checked) selectedIds - file.id else selectedIds + file.id
                                                }
                                                .padding(horizontal = 6.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Checkbox(
                                                checked = checked,
                                                enabled = !state.isBusy,
                                                onCheckedChange = { isNow ->
                                                    selectedIds = if (isNow) selectedIds + file.id else selectedIds - file.id
                                                },
                                                colors = CheckboxDefaults.colors(
                                                    checkedColor = ElectricCyan,
                                                    checkmarkColor = ObsidianBg
                                                )
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = file.name,
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                if (file.modifiedText.isNotBlank()) {
                                                    Text(
                                                        text = "Diubah: ${file.modifiedText}",
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontSize = 10.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                            if (exists) {
                                                Surface(
                                                    color = AmberGold.copy(alpha = 0.18f),
                                                    shape = RoundedCornerShape(4.dp)
                                                ) {
                                                    Text(
                                                        text = if (overwriteExisting) "UPDATE" else "ADA",
                                                        fontFamily = JetBrainsMonoFontFamily,
                                                        fontSize = 9.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = AmberGold,
                                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                                    )
                                                }
                                                Spacer(Modifier.width(4.dp))
                                            }
                                            Surface(
                                                color = (if (isSheet) NeonEmerald else ElectricCyan).copy(alpha = 0.16f),
                                                shape = RoundedCornerShape(4.dp)
                                            ) {
                                                Text(
                                                    text = if (isSheet) "SHEET" else "CSV",
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (isSheet) NeonEmerald else ElectricCyan,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                        if (index < inspected.files.lastIndex) {
                                            HorizontalDivider(color = TerminalBorder.copy(alpha = 0.5f))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (inspected.files.size >= 50) {
                        Text(
                            text = "Catatan: tampilan folder Google Drive publik menampilkan sekitar 50 file pertama. Jika lebih banyak, bagi ke beberapa folder atau import via link file langsung.",
                            style = MaterialTheme.typography.bodySmall,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (inspected != null && inspected.isFolder) {
                val chosenCount = selectedIds.size
                Button(
                    enabled = !state.isBusy && chosenCount > 0,
                    onClick = {
                        val chosen = inspected.files.filter { it.id in selectedIds }
                        onImportItems(chosen, inspected.normalizedUrl.ifBlank { urlInput.trim() }, authOption, overwriteExisting)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NeonEmerald,
                        contentColor = ObsidianBg
                    ),
                    modifier = Modifier.testTag("confirm_import_drive_files_btn")
                ) {
                    Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (chosenCount > 0) "Import $chosenCount File" else "Pilih File",
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                Button(
                    enabled = !state.isBusy && urlInput.isNotBlank(),
                    onClick = { onInspect(urlInput.trim(), authOption, overwriteExisting) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ElectricCyan,
                        contentColor = ObsidianBg
                    ),
                    modifier = Modifier.testTag("inspect_csv_link_btn")
                ) {
                    Icon(
                        imageVector = if (looksLikeFolder) Icons.Default.Search else Icons.Default.CloudDownload,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (looksLikeFolder) "Cek Isi Folder" else "Muat & Import",
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        },
        dismissButton = {
            TextButton(
                enabled = !state.isBusy,
                onClick = onDismiss,
                modifier = Modifier.testTag("cancel_import_csv_link_btn")
            ) {
                Text("Tutup")
            }
        }
    )
}
