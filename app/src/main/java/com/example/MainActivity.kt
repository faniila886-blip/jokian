package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Chat
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import android.view.ViewGroup
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.viewinterop.AndroidView
import com.example.engine.NonInteractiveFrameLayout
import com.example.service.ImGuiOverlayService
import com.example.service.PermissionHelper
import com.example.ui.navigation.CsvConfigRoute
import com.example.ui.navigation.HudRoute
import com.example.ui.navigation.LogsRoute
import com.example.ui.navigation.ProfileBrowserRoute
import com.example.ui.navigation.ProfilesRoute
import com.example.ui.navigation.WaWebRoute
import com.example.ui.screens.CsvConfigScreen
import com.example.ui.screens.HudDashboardScreen
import com.example.ui.screens.LogsScreen
import com.example.ui.screens.ProfileBrowserScreen
import com.example.ui.screens.ProfilesScreen
import com.example.ui.screens.WaWebScreen
import com.example.ui.theme.CoralRed
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.VeloRunnerTheme
import com.example.ui.viewmodel.MainViewModel
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private val pendingOpenProfileId = MutableStateFlow<Long?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.getBooleanExtra(ImGuiOverlayService.EXTRA_EXIT_APP, false) == true) {
            viewModel.exitApp(this)
            return
        }
        enableEdgeToEdge()
        handleIntent(intent)

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val openProfileId by pendingOpenProfileId.collectAsStateWithLifecycle()

            VeloRunnerTheme(darkTheme = settings.isDarkTheme) {
                VeloRunnerRoot(
                    viewModel = viewModel,
                    isDarkTheme = settings.isDarkTheme,
                    pendingProfileId = openProfileId,
                    onConsumedPendingProfile = { pendingOpenProfileId.value = null },
                    onExitApp = { viewModel.exitApp(this@MainActivity) }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.waWebHost.setMainActivityLifecycle(this, started = true)
    }

    override fun onResume() {
        super.onResume()
        PermissionHelper.requestNotificationListenerRebind(this)
        viewModel.refreshPermissionsWithRetry()
    }

    override fun onStop() {
        super.onStop()
        viewModel.waWebHost.setMainActivityLifecycle(this, started = false)
    }

    override fun onDestroy() {
        viewModel.waWebHost.setMainActivityLifecycle(null, started = false)
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            viewModel.refreshPermissionsWithRetry()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(ImGuiOverlayService.EXTRA_EXIT_APP, false)) {
            viewModel.exitApp(this)
            return
        }
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val shared = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!shared.isNullOrBlank()) {
                viewModel.handleIncomingSharedText(shared)
            }
        }
        val profileId = intent.getLongExtra(ImGuiOverlayService.EXTRA_OPEN_PROFILE_ID, -1L)
        if (profileId > 0L) {
            pendingOpenProfileId.value = profileId
            intent.removeExtra(ImGuiOverlayService.EXTRA_OPEN_PROFILE_ID)
        }
    }
}

private data class TopDestination(
    val route: Any,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VeloRunnerRoot(
    viewModel: MainViewModel,
    isDarkTheme: Boolean,
    pendingProfileId: Long?,
    onConsumedPendingProfile: () -> Unit,
    onExitApp: () -> Unit
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDest = backStackEntry?.destination
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    var showExitConfirmDialog by remember { mutableStateOf(false) }
    var waWebBootstrapped by remember { mutableStateOf(false) }

    LaunchedEffect(pendingProfileId) {
        if (pendingProfileId != null && pendingProfileId > 0L) {
            navController.navigate(ProfileBrowserRoute(pendingProfileId))
            onConsumedPendingProfile()
        }
    }

    val isWaWebTab = currentDest?.hasRoute<WaWebRoute>() == true
    val hostBootstrapped by viewModel.waWebHost.isBootstrapped.collectAsStateWithLifecycle()
    LaunchedEffect(isWaWebTab, settings.usesWaWebSource, settings.waWebWasLoggedIn, hostBootstrapped) {
        if (isWaWebTab || hostBootstrapped || (settings.usesWaWebSource && settings.waWebWasLoggedIn)) {
            waWebBootstrapped = true
            viewModel.waWebHost.ensureInitialized()
        }
    }

    val topDestinations = listOf(
        TopDestination(HudRoute, "HUD", Icons.Filled.Bolt, Icons.Outlined.Bolt, "nav_hud"),
        TopDestination(WaWebRoute, "WA Web", Icons.Filled.Chat, Icons.Outlined.Chat, "nav_wa_web"),
        TopDestination(ProfilesRoute, "Akun", Icons.Filled.People, Icons.Outlined.People, "nav_profiles"),
        TopDestination(CsvConfigRoute, "CSV", Icons.Filled.TableChart, Icons.Outlined.TableChart, "nav_csv"),
        TopDestination(LogsRoute, "Laporan", Icons.Filled.History, Icons.Outlined.History, "nav_logs")
    )

    val isBrowserFullscreen = currentDest?.hasRoute<ProfileBrowserRoute>() == true

    fun navigateTop(route: Any) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                if (!isBrowserFullscreen) {
                    TopAppBar(
                        title = {
                            val appContext = LocalContext.current
                            val versionName = remember(appContext) {
                                runCatching {
                                    appContext.packageManager
                                        .getPackageInfo(appContext.packageName, 0)
                                        .versionName
                                        .orEmpty()
                                }.getOrDefault("")
                            }
                            Column {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "GForm Joki",
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Surface(
                                        color = ElectricCyan.copy(alpha = 0.14f),
                                        shape = RoundedCornerShape(6.dp),
                                        modifier = Modifier
                                            .border(
                                                width = 1.dp,
                                                color = ElectricCyan.copy(alpha = 0.45f),
                                                shape = RoundedCornerShape(6.dp)
                                            )
                                            .testTag("app_version_badge")
                                    ) {
                                        Text(
                                            text = if (versionName.isNotBlank()) "ANDROID v$versionName" else "ANDROID",
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = ElectricCyan,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = "by Rich • WA: 085155369470",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.sp,
                                    color = ElectricCyan
                                )
                            }
                        },
                        actions = {
                            IconButton(
                                onClick = { viewModel.setDarkTheme(!isDarkTheme) },
                                modifier = Modifier.testTag("theme_toggle_btn")
                            ) {
                                Icon(
                                    imageVector = if (isDarkTheme) Icons.Default.LightMode else Icons.Default.DarkMode,
                                    contentDescription = "Ganti tema",
                                    tint = ElectricCyan
                                )
                            }
                            IconButton(
                                onClick = { showExitConfirmDialog = true },
                                modifier = Modifier.testTag("exit_app_topbar_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PowerSettingsNew,
                                    contentDescription = "Keluar Aplikasi",
                                    tint = CoralRed
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        )
                    )
                }
            },
            bottomBar = {
                if (!useNavRail && !isBrowserFullscreen) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        windowInsets = WindowInsets.navigationBars
                    ) {
                        topDestinations.forEach { dest ->
                            val selected = currentDest?.hasRoute(dest.route::class) == true
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTop(dest.route) },
                                modifier = Modifier.testTag(dest.testTag),
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = { Text(dest.label) }
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavRail && !isBrowserFullscreen) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
                    ) {
                        topDestinations.forEach { dest ->
                            val selected = currentDest?.hasRoute(dest.route::class) == true
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTop(dest.route) },
                                modifier = Modifier.testTag(dest.testTag),
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = { Text(dest.label) }
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    NavHost(
                        navController = navController,
                        startDestination = HudRoute,
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background)
                            .zIndex(if (isWaWebTab) 0f else 1f)
                    ) {
                        composable<HudRoute> {
                            HudDashboardScreen(
                                viewModel = viewModel,
                                onNavigateToProfiles = { navigateTop(ProfilesRoute) },
                                onNavigateToCsv = { navigateTop(CsvConfigRoute) },
                                onNavigateToWaWeb = { navigateTop(WaWebRoute) }
                            )
                        }
                        composable<WaWebRoute> {
                            Box(modifier = Modifier.fillMaxSize())
                        }
                        composable<ProfilesRoute> {
                            ProfilesScreen(
                                viewModel = viewModel,
                                onOpenProfileBrowser = { profileId ->
                                    navController.navigate(ProfileBrowserRoute(profileId))
                                }
                            )
                        }
                        composable<CsvConfigRoute> {
                            CsvConfigScreen(viewModel = viewModel)
                        }
                        composable<LogsRoute> {
                            LogsScreen(viewModel = viewModel)
                        }
                        composable<ProfileBrowserRoute> { backStack ->
                            val args = backStack.toRoute<ProfileBrowserRoute>()
                            ProfileBrowserScreen(
                                profileId = args.profileId,
                                viewModel = viewModel,
                                onBack = { navController.popBackStack() }
                            )
                        }
                    }

                    if (waWebBootstrapped && !isBrowserFullscreen) {
                        DisposableEffect(Unit) {
                            onDispose {
                                viewModel.waWebHost.setActivityHiddenContainer(null)
                            }
                        }
                        AndroidView(
                            modifier = Modifier
                                .fillMaxSize()
                                .alpha(0f)
                                .zIndex(-1f),
                            factory = { ctx ->
                                NonInteractiveFrameLayout(ctx).apply {
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                    viewModel.waWebHost.setActivityHiddenContainer(this)
                                }
                            },
                            update = { container ->
                                viewModel.waWebHost.setActivityHiddenContainer(container)
                            }
                        )
                    }

                    if (isWaWebTab && !isBrowserFullscreen) {
                        WaWebScreen(
                            isVisible = true,
                            viewModel = viewModel,
                            onBackToHud = { navigateTop(HudRoute) },
                            modifier = Modifier
                                .fillMaxSize()
                                .zIndex(2f)
                        )
                    }
                }
            }
        }
    }

    if (showExitConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showExitConfirmDialog = false },
            title = { Text("Keluar dari GForm Joki?") },
            text = {
                Text("Watcher dan popup ImGui akan dihentikan serta aplikasi ditutup sepenuhnya.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showExitConfirmDialog = false
                        onExitApp()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CoralRed)
                ) {
                    Text("Keluar Aplikasi")
                }
            },
            dismissButton = {
                TextButton(onClick = { showExitConfirmDialog = false }) {
                    Text("Batal")
                }
            }
        )
    }
}
