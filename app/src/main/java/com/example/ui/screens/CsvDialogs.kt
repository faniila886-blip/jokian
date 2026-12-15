package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.CsvDatasetEntity
import com.example.data.model.CsvRowEntity
import com.example.engine.CsvParser
import com.example.ui.theme.AmberGold
import com.example.ui.theme.CoralRed
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NeonEmerald
import com.example.ui.theme.ObsidianBg

@Composable
internal fun PasteCsvDialog(
    defaultFileName: String,
    onDismiss: () -> Unit,
    onImport: (fileName: String, content: String) -> Unit
) {
    var fileName by remember { mutableStateOf(defaultFileName) }
    var rawText by remember {
        mutableStateOf("EMAIL,NAMA,NOMOR,FOTO KENDARAAN\n")
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Tambah CSV dari Teks") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = fileName,
                    onValueChange = { fileName = it },
                    label = { Text("Nama Data CSV") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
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
                onClick = { onImport(fileName.trim().ifBlank { defaultFileName }, rawText) },
                modifier = Modifier.testTag("confirm_paste_csv_btn")
            ) {
                Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Tambahkan CSV")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Batal") }
        }
    )
}

@Composable
internal fun EditCsvDatasetDialog(
    dataset: CsvDatasetEntity,
    rows: List<CsvRowEntity>,
    onDismiss: () -> Unit,
    onSave: (newName: String, rawText: String) -> Unit
) {
    var fileName by remember(dataset.id) { mutableStateOf(dataset.name) }
    var rawText by remember(dataset.id, rows) {
        mutableStateOf(
            if (rows.isNotEmpty()) CsvParser.toCsvText(rows)
            else "EMAIL,NAMA,NOMOR,FOTO KENDARAAN\n"
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit CSV: ${dataset.name}") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = fileName,
                    onValueChange = { fileName = it },
                    label = { Text("Nama Data CSV") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_csv_name_input")
                )
                Text(
                    text = "Ubah langsung isi baris CSV di bawah (format koma/titik koma). Profile yang memakai CSV ini akan tetap terhubung.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = rawText,
                    onValueChange = { rawText = it },
                    label = { Text("Isi Teks CSV") },
                    minLines = 7,
                    maxLines = 12,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_csv_raw_input"),
                    textStyle = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 11.sp
                    )
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(fileName.trim().ifBlank { dataset.name }, rawText) },
                modifier = Modifier.testTag("confirm_edit_csv_dataset_btn"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = NeonEmerald,
                    contentColor = ObsidianBg
                )
            ) {
                Icon(Icons.Default.Save, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Simpan CSV", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Batal") }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EditCsvRowDialog(
    datasetName: String,
    existingRow: CsvRowEntity?,
    onDismiss: () -> Unit,
    onSave: (email: String, nama: String, nomor: String, fotoKendaraan: String, status: String) -> Unit
) {
    var email by remember(existingRow) { mutableStateOf(existingRow?.email.orEmpty()) }
    var nama by remember(existingRow) { mutableStateOf(existingRow?.nama.orEmpty()) }
    var nomor by remember(existingRow) { mutableStateOf(existingRow?.nomor.orEmpty()) }
    var fotoKendaraan by remember(existingRow) { mutableStateOf(existingRow?.fotoKendaraan.orEmpty()) }
    var status by remember(existingRow) { mutableStateOf(existingRow?.status ?: "PENDING") }

    val canSave = email.isNotBlank() || nama.isNotBlank() || nomor.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (existingRow != null) {
                    "Edit Baris #${existingRow.rowIndex + 1} ($datasetName)"
                } else {
                    "Tambah Baris ($datasetName)"
                }
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = nama,
                    onValueChange = { nama = it },
                    label = { Text("Nama") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_row_nama_input")
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Email") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_row_email_input")
                )
                OutlinedTextField(
                    value = nomor,
                    onValueChange = { nomor = it },
                    label = { Text("Nomor / No Kendaraan") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_row_nomor_input")
                )
                OutlinedTextField(
                    value = fotoKendaraan,
                    onValueChange = { fotoKendaraan = it },
                    label = { Text("Foto Kendaraan (URL / Path)") },
                    minLines = 2,
                    maxLines = 3,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_row_foto_input"),
                    textStyle = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = JetBrainsMonoFontFamily
                    )
                )

                Text(
                    text = "Status Baris",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("PENDING", "SUCCESS", "FAILED").forEach { candidate ->
                        val chipColor = when (candidate) {
                            "SUCCESS" -> NeonEmerald
                            "FAILED" -> CoralRed
                            else -> AmberGold
                        }
                        FilterChip(
                            selected = status == candidate,
                            onClick = { status = candidate },
                            label = { Text(candidate, fontSize = 11.sp, fontFamily = JetBrainsMonoFontFamily) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = chipColor.copy(alpha = 0.2f),
                                selectedLabelColor = chipColor
                            )
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = canSave,
                onClick = {
                    onSave(email.trim(), nama.trim(), nomor.trim(), fotoKendaraan.trim(), status)
                },
                modifier = Modifier.testTag("confirm_edit_csv_row_btn"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ElectricCyan,
                    contentColor = ObsidianBg
                )
            ) {
                Icon(Icons.Default.Save, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Simpan Baris", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Batal") }
        }
    )
}
