package com.example.ui.screens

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cookie
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.BrowserProfile
import com.example.data.model.UserAgentPreset
import com.example.engine.ProfileWebViewHelper
import com.example.ui.theme.AmberGold
import com.example.ui.theme.CoralRed
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.NeonEmerald
import com.example.ui.theme.ObsidianBg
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
    var showCreateDialog by remember { mutableStateOf(false) }
    var editingProfile by remember { mutableStateOf<BrowserProfile?>(null) }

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
                                text = "Multi-Profile Akun Google (Isolasi Cookies)",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = if (ProfileWebViewHelper.isMultiProfileSupported()) {
                                    "WebKit Multi-Profile AKTIF. Setiap profile memiliki session, cookies SAPISID, __Secure-1PAPISID, __Secure-3PAPISID, dan OUID terpisah untuk tembak API Form bersamaan."
                                } else {
                                    "Mode isolasi cookies per-profile aktif. Login Google di masing-masing browser profile untuk mengambil SAPISID."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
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
                                    text = "Tambahkan beberapa profile terpisah, login akun Google berbeda di setiap profile, lalu ambil cookies SAPISID agar siap menembak form serentak.",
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
                    items(profiles, key = { it.id }) { profile ->
                        ProfileCard(
                            profile = profile,
                            onToggleEnabled = { viewModel.setProfileEnabled(profile.id, it) },
                            onOpenBrowser = { onOpenProfileBrowser(profile.id) },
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
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileCard(
    profile: BrowserProfile,
    onToggleEnabled: (Boolean) -> Unit,
    onOpenBrowser: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val accent = Color(profile.colorHex)
    val sapisidReady = profile.hasSapisidAuth()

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
