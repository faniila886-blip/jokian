package com.example.ui.screens

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Cookie
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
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
import com.example.data.model.UserAgentPreset
import com.example.engine.AccountBackupHelper
import com.example.engine.AccountImportMode
import com.example.engine.AccountImportParseResult
import com.example.engine.ProfileWebViewHelper
import com.example.ui.theme.AmberGold
import com.example.ui.theme.CoralRed
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NeonEmerald
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TerminalBorder
import com.example.ui.viewmodel.MainViewModel

private val PROFILE_ACCENT_COLORS = listOf(
    0xFF00E5FFL,
    0xFF00E676L,
    0xFFFFB300L,
    0xFFB388FFL,
    0xFFFF5252L,
    0xFF40C4FFL
)

@Composable
fun ProfilesScreen(
    viewModel: MainViewModel,
    onOpenProfileBrowser: (Long) -> Unit
) {
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val csvDatasets by viewModel.csvDatasets.collectAsStateWithLifecycle()
    val allCsvRows by viewModel.csvRows.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val accountLinkState by viewModel.accountLinkImportState.collectAsStateWithLifecycle()

    val context = LocalContext.current
    var showCreateDialog by remember { mutableStateOf(false) }
    var editingProfile by remember { mutableStateOf<BrowserProfile?>(null) }
    var pastingProfile by remember { mutableStateOf<BrowserProfile?>(null) }
    var pendingImport by remember { mutableStateOf<AccountImportParseResult?>(null) }
    var pendingImportSource by remember { mutableStateOf("") }
    var pendingImportWarning by remember { mutableStateOf<String?>(null) }
    var showReplaceConfirm by remember { mutableStateOf(false) }
    var showLinkImportDialog by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            viewModel.exportAccountsToUri(uri, context)
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.inspectAccountsImportUri(uri, context) { parsed ->
                if (parsed.ok) {
                    pendingImportSource = ""
                    pendingImportWarning = null
                    pendingImport = parsed
                }
            }
        }
    }

    val globalDatasetId = remember(csvDatasets, settings.activeCsvDatasetId) {
        csvDatasets.firstOrNull { it.id == settings.activeCsvDatasetId }?.id
            ?: csvDatasets.firstOrNull()?.id ?: 0L
    }

    Scaffold(
        containerColor = Color.Transparent,
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showCreateDialog = true },
                containerColor = ElectricCyan,
                contentColor = ObsidianBg,
                modifier = Modifier.testTag("add_profile_fab")
            ) {
                Icon(Icons.Default.Add, contentDescription = "Tambah Akun Google")
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 760.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Multi-Profile Akun Google & Pilihan CSV",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = if (ProfileWebViewHelper.isMultiProfileSupported()) {
                                    "WebKit Multi-Profile AKTIF. Setiap profile punya cookies SAPISID terpisah & bisa diarahkan ke file CSV dan baris masing-masing untuk tembak API serentak."
                                } else {
                                    "Mode isolasi cookies per-profile aktif. Login Google di tiap profile dan pilih file CSV untuk masing-masing profile."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.size(4.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        exportLauncher.launch(AccountBackupHelper.buildExportFileName())
                                    },
                                    enabled = profiles.isNotEmpty(),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("export_accounts_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.FileUpload,
                                        contentDescription = "Export semua akun ke file JSON",
                                        tint = ElectricCyan,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "Export Akun",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("import_accounts_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.FileDownload,
                                        contentDescription = "Import semua akun dari file JSON",
                                        tint = NeonEmerald,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "Import File",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Spacer(Modifier.size(4.dp))
                            OutlinedButton(
                                onClick = {
                                    viewModel.resetAccountLinkImportState()
                                    showLinkImportDialog = true
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("import_accounts_link_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CloudDownload,
                                    contentDescription = "Import akun via link atau Google Drive",
                                    tint = ElectricCyan,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "Impor Akun via Link / Drive",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ElectricCyan,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                if (profiles.isEmpty()) {
                    item {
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
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Public,
                                    contentDescription = null,
                                    tint = ElectricCyan,
                                    modifier = Modifier.size(44.dp)
                                )
                                Text(
                                    text = "Belum Ada Akun Google",
                                    style = MaterialTheme.typography.titleLarge
                                )
                                Text(
                                    text = "Tambahkan beberapa profile terpisah, login akun Google berbeda di setiap profile, lalu pilih CSV untuk masing-masing profile.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(
                                    onClick = { showCreateDialog = true },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = ElectricCyan,
                                        contentColor = ObsidianBg
                                    )
                                ) {
                                    Icon(Icons.Default.Add, null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Buat Profile Pertama", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                } else {
                    items(profiles, key = { "profile_${it.id}" }) { profile ->
                        ProfileCard(
                            profile = profile,
                            csvDatasets = csvDatasets,
                            allCsvRows = allCsvRows,
                            globalDatasetId = globalDatasetId,
                            globalRowIndex = settings.currentCsvIndex,
                            onToggleEnabled = { viewModel.setProfileEnabled(profile.id, it) },
                            onAssignCsv = { dsId, rowIdx -> viewModel.assignProfileCsv(profile.id, dsId, rowIdx) },
                            onSelectRow = { rowIdx -> viewModel.setProfileCsvRowIndex(profile.id, rowIdx) },
                            onOpenBrowser = { onOpenProfileBrowser(profile.id) },
                            onCopyCookies = { viewModel.copyProfileCookies(profile, context) },
                            onPasteCookies = { pastingProfile = profile },
                            onEdit = { editingProfile = profile },
                            onDelete = { viewModel.deleteProfile(profile) }
                        )
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        ProfileEditorDialog(
            initial = null,
            defaultIndex = profiles.size + 1,
            onDismiss = { showCreateDialog = false },
            onSave = { name, uaMode, customUa, _, colorHex ->
                showCreateDialog = false
                viewModel.createProfile(name, uaMode, customUa, colorHex)
            }
        )
    }

    editingProfile?.let { prof ->
        ProfileEditorDialog(
            initial = prof,
            defaultIndex = 1,
            onDismiss = { editingProfile = null },
            onSave = { name, uaMode, customUa, authUser, colorHex ->
                editingProfile = null
                viewModel.updateProfile(
                    prof.copy(
                        name = name,
                        userAgentMode = uaMode,
                        customUserAgent = customUa,
                        authUser = authUser.ifBlank { "0" },
                        colorHex = colorHex
                    )
                )
            }
        )
    }

    pastingProfile?.let { prof ->
        PasteCookiesDialog(
            profile = prof,
            onDismiss = { pastingProfile = null },
            onSave = { rawCookies, email ->
                val ok = viewModel.pasteGoogleCookies(prof, rawCookies, email, context)
                if (ok) pastingProfile = null
            }
        )
    }

    if (showLinkImportDialog) {
        AccountImportLinkDialog(
            initialUrl = settings.lastAccountImportUrl,
            profiles = profiles,
            state = accountLinkState,
            onUrlEdited = { viewModel.clearAccountLinkInspected() },
            onInspect = { url, authOption ->
                viewModel.inspectAccountLink(url, authOption)
            },
            onDownloadItems = { items, sourceUrl, authOption ->
                viewModel.downloadAccountLinkItems(items, sourceUrl, authOption)
            },
            onPreviewReady = { parsed, sourceLabel, partialWarning ->
                viewModel.consumeAccountLinkPreview()
                showLinkImportDialog = false
                pendingImportSource = sourceLabel
                pendingImportWarning = partialWarning
                pendingImport = parsed
            },
            onDismiss = {
                showLinkImportDialog = false
                viewModel.resetAccountLinkImportState()
            }
        )
    }

    pendingImport?.let { parsed ->
        ImportAccountsDialog(
            parsed = parsed,
            sourceLabel = pendingImportSource,
            partialWarning = pendingImportWarning,
            onDismiss = {
                pendingImport = null
                pendingImportSource = ""
                pendingImportWarning = null
                showReplaceConfirm = false
            },
            onMerge = {
                pendingImport = null
                pendingImportSource = ""
                pendingImportWarning = null
                showReplaceConfirm = false
                viewModel.applyAccountsImport(parsed, AccountImportMode.MERGE, context)
            },
            onRequestReplace = { showReplaceConfirm = true }
        )
    }

    if (showReplaceConfirm) {
        val parsed = pendingImport
        AlertDialog(
            onDismissRequest = { showReplaceConfirm = false },
            title = { Text("Ganti Semua Akun?") },
            text = {
                Text(
                    "Semua akun yang tersimpan saat ini akan dihapus dan diganti dengan ${parsed?.accounts?.size ?: 0} akun dari file export."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showReplaceConfirm = false
                        pendingImport = null
                        pendingImportSource = ""
                        pendingImportWarning = null
                        if (parsed != null) {
                            viewModel.applyAccountsImport(parsed, AccountImportMode.REPLACE, context)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CoralRed,
                        contentColor = Color.White
                    ),
                    modifier = Modifier.testTag("confirm_replace_accounts_btn")
                ) {
                    Text("Ya, Ganti Semua")
                }
            },
            dismissButton = {
                TextButton(onClick = { showReplaceConfirm = false }) {
                    Text("Batal")
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileCard(
    profile: BrowserProfile,
    csvDatasets: List<CsvDatasetEntity>,
    allCsvRows: List<CsvRowEntity>,
    globalDatasetId: Long,
    globalRowIndex: Int,
    onToggleEnabled: (Boolean) -> Unit,
    onAssignCsv: (datasetId: Long, rowIndex: Int) -> Unit,
    onSelectRow: (rowIndex: Int) -> Unit,
    onOpenBrowser: () -> Unit,
    onCopyCookies: () -> Unit,
    onPasteCookies: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val accent = Color(profile.colorHex)
    val sapisidReady = profile.hasSapisidAuth()

    var showCsvMenu by remember { mutableStateOf(false) }
    var showRowMenu by remember { mutableStateOf(false) }

    val usesGlobal = profile.selectedCsvDatasetId <= 0L ||
        csvDatasets.none { it.id == profile.selectedCsvDatasetId }
    val effectiveDatasetId = if (usesGlobal) globalDatasetId else profile.selectedCsvDatasetId
    val effectiveDataset = csvDatasets.firstOrNull { it.id == effectiveDatasetId }
    val datasetRows = remember(allCsvRows, effectiveDatasetId) {
        allCsvRows.filter { it.datasetId == effectiveDatasetId }.sortedBy { it.rowIndex }
    }
    val effectiveRowIdx = if (usesGlobal) {
        globalRowIndex.coerceIn(0, (datasetRows.size - 1).coerceAtLeast(0))
    } else {
        profile.selectedCsvRowIndex.coerceIn(0, (datasetRows.size - 1).coerceAtLeast(0))
    }
    val activeRow = datasetRows.getOrNull(effectiveRowIdx)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("profile_card_${profile.id}"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            1.dp,
            if (profile.isEnabledForBurst) accent.copy(alpha = 0.55f)
            else MaterialTheme.colorScheme.outline
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.2f))
                        .border(1.5.dp, accent, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = profile.name.take(2).uppercase(),
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        color = accent
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = profile.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = profile.googleEmail.ifBlank {
                            if (sapisidReady) "Session Google Aktif (u/${profile.authUser})"
                            else "Belum login Google • klik Login & Ambil Cookies"
                        },
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 11.sp,
                        color = if (sapisidReady) NeonEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = profile.isEnabledForBurst,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.testTag("profile_enable_switch_${profile.id}"),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = ObsidianBg,
                        checkedTrackColor = accent
                    )
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SessionPill(
                    icon = Icons.Default.VerifiedUser,
                    label = if (sapisidReady) "SAPISID OK" else "Perlu Login Google",
                    color = if (sapisidReady) NeonEmerald else AmberGold
                )
                SessionPill(
                    icon = Icons.Default.Cookie,
                    label = if (profile.capturedCookies.isNotBlank()) "Cookies Tersimpan" else "Cookies Kosong",
                    color = if (profile.capturedCookies.isNotBlank()) ElectricCyan else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (profile.ouid.isNotBlank()) {
                    SessionPill(
                        icon = Icons.Default.Key,
                        label = "OUID:${profile.ouid.take(8)}...",
                        color = NeonEmerald
                    )
                }
            }

            // Per-Profile CSV Dataset & Row Picker
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                    .border(1.dp, TerminalBorder, RoundedCornerShape(8.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Default.TableChart, null, tint = ElectricCyan, modifier = Modifier.size(15.dp))
                    Text(
                        text = if (effectiveDataset == null) {
                            "Data CSV: Belum ada CSV (import di tab CSV)"
                        } else if (usesGlobal) {
                            "CSV: Ikut Default (${effectiveDataset.name})"
                        } else {
                            "CSV Pilihan: ${effectiveDataset.name}"
                        },
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 11.sp,
                        color = if (effectiveDataset != null) ElectricCyan else AmberGold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                if (activeRow != null) {
                    Text(
                        text = "Baris #${activeRow.rowIndex + 1}/${datasetRows.size}: ${activeRow.nama} (${activeRow.nomor})",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        OutlinedButton(
                            onClick = { showCsvMenu = true },
                            enabled = csvDatasets.isNotEmpty(),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("pick_profile_csv_btn_${profile.id}")
                        ) {
                            Text(
                                text = if (usesGlobal) "Ganti CSV (Default)" else "Ganti CSV",
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.Default.ArrowDropDown, null, modifier = Modifier.size(16.dp))
                        }

                        DropdownMenu(
                            expanded = showCsvMenu,
                            onDismissRequest = { showCsvMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Ikut Default Global") },
                                onClick = {
                                    showCsvMenu = false
                                    onAssignCsv(0L, 0)
                                }
                            )
                            csvDatasets.forEach { ds ->
                                DropdownMenuItem(
                                    text = { Text("${ds.name} (${ds.rowCount} baris)") },
                                    onClick = {
                                        showCsvMenu = false
                                        onAssignCsv(ds.id, 0)
                                    }
                                )
                            }
                        }
                    }

                    if (datasetRows.isNotEmpty() && !usesGlobal) {
                        Box(modifier = Modifier.weight(1f)) {
                            OutlinedButton(
                                onClick = { showRowMenu = true },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("pick_profile_row_btn_${profile.id}")
                            ) {
                                Text(
                                    text = "Baris #${effectiveRowIdx + 1}",
                                    fontSize = 11.sp
                                )
                                Spacer(Modifier.width(4.dp))
                                Icon(Icons.Default.ArrowDropDown, null, modifier = Modifier.size(16.dp))
                            }

                            DropdownMenu(
                                expanded = showRowMenu,
                                onDismissRequest = { showRowMenu = false }
                            ) {
                                datasetRows.forEach { r ->
                                    DropdownMenuItem(
                                        text = { Text("#${r.rowIndex + 1} • ${r.nama} (${r.nomor})") },
                                        onClick = {
                                            showRowMenu = false
                                            onSelectRow(r.rowIndex)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onCopyCookies,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("copy_cookies_btn_${profile.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Salin cookies ${profile.name}",
                        tint = ElectricCyan,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Salin Cookies",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = onPasteCookies,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("paste_cookies_btn_${profile.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentPaste,
                        contentDescription = "Tempel cookies ${profile.name}",
                        tint = NeonEmerald,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Tempel Cookies",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onOpenBrowser,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("open_browser_btn_${profile.id}"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (sapisidReady) ElectricCyan.copy(alpha = 0.16f) else NeonEmerald,
                        contentColor = if (sapisidReady) ElectricCyan else ObsidianBg
                    )
                ) {
                    Icon(Icons.Default.Public, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (sapisidReady) "Buka Browser & Refresh Cookies" else "Login Google / Ambil Cookies",
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onEdit,
                    modifier = Modifier.testTag("edit_profile_btn_${profile.id}")
                ) {
                    Icon(Icons.Default.Edit, contentDescription = "Edit profile")
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_profile_btn_${profile.id}")
                ) {
                    Icon(Icons.Default.Delete, contentDescription = "Hapus profile", tint = CoralRed)
                }
            }
        }
    }
}

@Composable
private fun SessionPill(
    icon: ImageVector,
    label: String,
    color: Color
) {
    Surface(
        color = color.copy(alpha = 0.14f),
        shape = RoundedCornerShape(6.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(icon, null, tint = color, modifier = Modifier.size(12.dp))
            Text(
                text = label,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.sp,
                color = color
            )
        }
    }
}

@Composable
private fun ProfileEditorDialog(
    initial: BrowserProfile?,
    defaultIndex: Int,
    onDismiss: () -> Unit,
    onSave: (
        name: String,
        uaMode: String,
        customUa: String,
        authUser: String,
        colorHex: Long
    ) -> Unit
) {
    var name by remember { mutableStateOf(initial?.name ?: "Akun Google $defaultIndex") }
    var uaMode by remember { mutableStateOf(initial?.userAgentMode ?: UserAgentPreset.CHROME_DESKTOP.name) }
    var customUa by remember { mutableStateOf(initial?.customUserAgent ?: "") }
    var authUser by remember { mutableStateOf(initial?.authUser ?: "0") }
    var selectedColor by remember {
        mutableLongStateOf(initial?.colorHex ?: PROFILE_ACCENT_COLORS[(defaultIndex - 1) % PROFILE_ACCENT_COLORS.size])
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Tambah Profile Google" else "Edit Profile") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Nama Profile") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("profile_name_input")
                )

                Text("User-Agent Mode", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    UserAgentPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = uaMode == preset.name,
                            onClick = { uaMode = preset.name },
                            label = {
                                Text(
                                    text = when (preset) {
                                        UserAgentPreset.CHROME_DESKTOP -> "Desktop"
                                        UserAgentPreset.CHROME_ANDROID -> "Android"
                                        UserAgentPreset.CUSTOM -> "Custom"
                                    },
                                    fontSize = 11.sp
                                )
                            }
                        )
                    }
                }

                if (uaMode == UserAgentPreset.CUSTOM.name) {
                    OutlinedTextField(
                        value = customUa,
                        onValueChange = { customUa = it },
                        label = { Text("Custom User-Agent") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (initial != null) {
                    OutlinedTextField(
                        value = authUser,
                        onValueChange = { authUser = it.filter { ch -> ch.isDigit() }.ifBlank { "0" } },
                        label = { Text("x-goog-authuser (default 0)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Text("Warna Badge", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PROFILE_ACCENT_COLORS.forEach { hex ->
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color(hex))
                                .border(
                                    width = if (selectedColor == hex) 2.5.dp else 0.dp,
                                    color = Color.White,
                                    shape = CircleShape
                                )
                                .clickable { selectedColor = hex }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (name.isNotBlank()) {
                        onSave(name.trim(), uaMode, customUa.trim(), authUser, selectedColor)
                    }
                },
                modifier = Modifier.testTag("save_profile_dialog_btn")
            ) {
                Text("Simpan")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Batal")
            }
        }
    )
}

@Composable
private fun PasteCookiesDialog(
    profile: BrowserProfile,
    onDismiss: () -> Unit,
    onSave: (rawCookies: String, email: String) -> Unit
) {
    val context = LocalContext.current
    var email by remember(profile.id) { mutableStateOf(profile.googleEmail) }
    var rawCookies by remember(profile.id) { mutableStateOf("") }

    val bundle = remember(rawCookies) {
        if (rawCookies.isBlank()) null else ProfileWebViewHelper.parseCookieBundle(rawCookies)
    }
    val preview = bundle?.cookies
    val parsedCount = preview?.cookieMap?.size ?: 0
    val hasAuth = preview?.hasAuthCookies() == true
    val detectedEmail = bundle?.email.orEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Tempel Cookies — ${profile.name}",
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Kompatibel dengan salinan dari Android, Windows, Linux (format GMAIL + COOKIE), DevTools Chrome (header \"Cookie:\"), atau JSON array. Jika teks memuat baris GMAIL, kolom email terisi otomatis.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Email Akun (opsional)") },
                    placeholder = { Text("nama@gmail.com") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("paste_cookies_email_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                            if (text.isNotBlank()) {
                                val trimmed = text.trim()
                                rawCookies = trimmed
                                val parsed = ProfileWebViewHelper.parseCookieBundle(trimmed)
                                if (parsed.email.isNotBlank()) {
                                    email = parsed.email
                                }
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("paste_cookies_from_clipboard_btn")
                    ) {
                        Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Tempel Clipboard", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = { rawCookies = "" },
                        enabled = rawCookies.isNotEmpty(),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("clear_pasted_cookies_btn")
                    ) {
                        Icon(Icons.Default.Clear, contentDescription = "Bersihkan teks cookies", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Hapus", fontSize = 11.sp)
                    }
                }

                OutlinedTextField(
                    value = rawCookies,
                    onValueChange = { updated ->
                        rawCookies = updated
                        val parsedEmail = ProfileWebViewHelper.parseCookieBundle(updated).email
                        if (parsedEmail.isNotBlank()) {
                            email = parsedEmail
                        }
                    },
                    label = { Text("Cookie Header / JSON") },
                    placeholder = { Text("GMAIL: nama@gmail.com\nCOOKIE: SAPISID=...; ...") },
                    minLines = 4,
                    maxLines = 8,
                    textStyle = TextStyle(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 12.sp
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("paste_cookies_input")
                )

                if (rawCookies.isNotBlank()) {
                    val statusColor = when {
                        parsedCount == 0 -> CoralRed
                        hasAuth -> NeonEmerald
                        else -> AmberGold
                    }
                    val emailSuffix = detectedEmail.ifBlank { email.trim() }.let {
                        if (it.isNotBlank()) " • $it" else ""
                    }
                    val statusLabel = when {
                        parsedCount == 0 -> "Format belum dikenali"
                        hasAuth -> "Terdeteksi $parsedCount cookie • SAPISID OK$emailSuffix"
                        else -> "Terdeteksi $parsedCount cookie • SAPISID belum ada$emailSuffix"
                    }
                    SessionPill(
                        icon = Icons.Default.Cookie,
                        label = statusLabel,
                        color = statusColor
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(rawCookies, email) },
                enabled = rawCookies.isNotBlank(),
                modifier = Modifier.testTag("save_pasted_cookies_btn"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ElectricCyan,
                    contentColor = ObsidianBg
                )
            ) {
                Text("Simpan Cookies", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Batal")
            }
        }
    )
}

@Composable
private fun ImportAccountsDialog(
    parsed: AccountImportParseResult,
    sourceLabel: String = "",
    partialWarning: String? = null,
    onDismiss: () -> Unit,
    onMerge: () -> Unit,
    onRequestReplace: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (sourceLabel.isNotBlank()) {
                    "Import Akun (${parsed.accounts.size}) — $sourceLabel"
                } else {
                    "Import Akun (${parsed.accounts.size})"
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Ditemukan ${parsed.accounts.size} akun${if (parsed.platform.isNotBlank()) " (sumber: ${parsed.platform})" else ""}. Pilih \"Gabung\" agar akun lain tetap aman, atau \"Ganti Semua\" untuk menyamakan persis dengan file.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (!partialWarning.isNullOrBlank()) {
                    Surface(
                        color = AmberGold.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, AmberGold.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Sebagian file dilewati:\n$partialWarning",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = AmberGold,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }

                parsed.accounts.forEachIndexed { idx, acc ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, TerminalBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "${idx + 1}. ${acc.name}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = acc.googleEmail.ifBlank { "Tanpa email" },
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                SessionPill(
                                    icon = Icons.Default.Cookie,
                                    label = "${acc.cookieCount} cookie",
                                    color = ElectricCyan
                                )
                                SessionPill(
                                    icon = Icons.Default.VerifiedUser,
                                    label = if (acc.hasAuth) "SAPISID OK" else "Kosong",
                                    color = if (acc.hasAuth) NeonEmerald else AmberGold
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = onRequestReplace,
                    modifier = Modifier.testTag("import_accounts_replace_btn")
                ) {
                    Text("Ganti Semua", color = AmberGold)
                }
                Button(
                    onClick = onMerge,
                    modifier = Modifier.testTag("import_accounts_merge_btn"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NeonEmerald,
                        contentColor = ObsidianBg
                    )
                ) {
                    Text("Gabung", fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Batal")
            }
        }
    )
}
