package com.abdullah.mp3.cutter

import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallMerge
import androidx.compose.material.icons.automirrored.rounded.CallSplit
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.abdullah.mp3.cutter.model.ExportedAudio
import com.abdullah.mp3.cutter.ui.StudioViewModel
import com.abdullah.mp3.cutter.ui.components.MiniPlayerBanner
import com.abdullah.mp3.cutter.ui.components.ProcessingOverlayDialog
import com.abdullah.mp3.cutter.ui.screens.ConverterScreen
import com.abdullah.mp3.cutter.ui.screens.CutterScreen
import com.abdullah.mp3.cutter.ui.screens.HomeScreen
import com.abdullah.mp3.cutter.ui.screens.LibraryScreen
import com.abdullah.mp3.cutter.ui.screens.MergerScreen
import com.abdullah.mp3.cutter.ui.screens.MixerScreen
import com.abdullah.mp3.cutter.ui.screens.SplitterScreen
import com.abdullah.mp3.cutter.ui.theme.Mp3CutterTheme

object StudioRoutes {
    const val HOME = "home"
    const val CUTTER = "cutter"
    const val MERGER = "merger"
    const val SPLITTER = "splitter"
    const val CONVERTER = "converter"
    const val MIXER = "mixer"
    const val LIBRARY = "library"
}

private data class NavItem(
    val route: String,
    val labelRes: Int,
    val icon: ImageVector,
    val testTag: String
)

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            Mp3CutterTheme {
                AudioStudioApp()
            }
        }
    }
}

@Composable
fun AudioStudioApp(viewModel: StudioViewModel = viewModel()) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination

    val cutterState by viewModel.cutter.collectAsStateWithLifecycle()
    val mergerState by viewModel.merger.collectAsStateWithLifecycle()
    val splitterState by viewModel.splitter.collectAsStateWithLifecycle()
    val converterState by viewModel.converter.collectAsStateWithLifecycle()
    val mixerState by viewModel.mixer.collectAsStateWithLifecycle()
    val exports by viewModel.exports.collectAsStateWithLifecycle()
    val playerState by viewModel.playerState.collectAsStateWithLifecycle()
    val processingState by viewModel.processing.collectAsStateWithLifecycle()

    var pendingSaveItem by remember { mutableStateOf<ExportedAudio?>(null) }
    val saveCopyLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("audio/*")
    ) { destUri ->
        val item = pendingSaveItem
        if (destUri != null && item != null) {
            viewModel.saveCopyToUri(item, destUri)
        }
        pendingSaveItem = null
    }

    val requestSaveCopy: (ExportedAudio) -> Unit = { item ->
        pendingSaveItem = item
        saveCopyLauncher.launch(item.fileName)
    }

    val navItems = remember {
        listOf(
            NavItem(StudioRoutes.HOME, R.string.nav_studio, Icons.Rounded.Home, "nav_home"),
            NavItem(StudioRoutes.CUTTER, R.string.nav_cutter, Icons.Rounded.ContentCut, "nav_cutter"),
            NavItem(StudioRoutes.MERGER, R.string.nav_merger, Icons.AutoMirrored.Rounded.CallMerge, "nav_merger"),
            NavItem(StudioRoutes.SPLITTER, R.string.nav_splitter, Icons.AutoMirrored.Rounded.CallSplit, "nav_splitter"),
            NavItem(StudioRoutes.CONVERTER, R.string.nav_converter, Icons.Rounded.SwapHoriz, "nav_converter"),
            NavItem(StudioRoutes.MIXER, R.string.nav_mixer, Icons.Rounded.Tune, "nav_mixer"),
            NavItem(StudioRoutes.LIBRARY, R.string.nav_library, Icons.Rounded.LibraryMusic, "nav_library")
        )
    }

    val navigateTo: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                if (!useNavigationRail) {
                    Column {
                        MiniPlayerBanner(
                            playerState = playerState,
                            onTogglePause = viewModel::pauseOrResume,
                            onStop = viewModel::stopPlayback
                        )
                        NavigationBar {
                            navItems.forEach { item ->
                                val selected = currentDestination?.hierarchy?.any { it.route == item.route } == true
                                val label = stringResource(item.labelRes)
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateTo(item.route) },
                                    icon = { Icon(item.icon, contentDescription = label) },
                                    label = {
                                        Text(
                                            text = label,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp)
                                        )
                                    },
                                    modifier = Modifier.testTag(item.testTag)
                                )
                            }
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
                if (useNavigationRail) {
                    NavigationRail(modifier = Modifier.fillMaxHeight()) {
                        navItems.forEach { item ->
                            val selected = currentDestination?.hierarchy?.any { it.route == item.route } == true
                            val label = stringResource(item.labelRes)
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTo(item.route) },
                                icon = { Icon(item.icon, contentDescription = label) },
                                label = {
                                    Text(
                                        text = label,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.testTag(item.testTag)
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    if (useNavigationRail) {
                        MiniPlayerBanner(
                            playerState = playerState,
                            onTogglePause = viewModel::pauseOrResume,
                            onStop = viewModel::stopPlayback
                        )
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        NavHost(
                            navController = navController,
                            startDestination = StudioRoutes.HOME
                        ) {
                            composable(StudioRoutes.HOME) {
                                HomeScreen(
                                    exports = exports,
                                    playerState = playerState,
                                    onNavigateToCutter = { navigateTo(StudioRoutes.CUTTER) },
                                    onNavigateToMerger = { navigateTo(StudioRoutes.MERGER) },
                                    onNavigateToSplitter = { navigateTo(StudioRoutes.SPLITTER) },
                                    onNavigateToConverter = { navigateTo(StudioRoutes.CONVERTER) },
                                    onNavigateToMixer = { navigateTo(StudioRoutes.MIXER) },
                                    onNavigateToLibrary = { navigateTo(StudioRoutes.LIBRARY) },
                                    onPlayExport = viewModel::toggleExportPlayback
                                )
                            }
                            composable(StudioRoutes.CUTTER) {
                                CutterScreen(
                                    state = cutterState,
                                    playerState = playerState,
                                    viewModel = viewModel
                                )
                            }
                            composable(StudioRoutes.MERGER) {
                                MergerScreen(
                                    state = mergerState,
                                    playerState = playerState,
                                    viewModel = viewModel
                                )
                            }
                            composable(StudioRoutes.SPLITTER) {
                                SplitterScreen(
                                    state = splitterState,
                                    playerState = playerState,
                                    viewModel = viewModel
                                )
                            }
                            composable(StudioRoutes.CONVERTER) {
                                ConverterScreen(
                                    state = converterState,
                                    playerState = playerState,
                                    viewModel = viewModel
                                )
                            }
                            composable(StudioRoutes.MIXER) {
                                MixerScreen(
                                    state = mixerState,
                                    playerState = playerState,
                                    viewModel = viewModel
                                )
                            }
                            composable(StudioRoutes.LIBRARY) {
                                LibraryScreen(
                                    exports = exports,
                                    playerState = playerState,
                                    onPlayExport = viewModel::toggleExportPlayback,
                                    onShareExport = { item -> viewModel.shareExport(context, item) },
                                    onSaveCopy = requestSaveCopy,
                                    onDeleteExport = viewModel::deleteExport
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    ProcessingOverlayDialog(
        state = processingState,
        onPlayExport = viewModel::toggleExportPlayback,
        onShareExport = { item -> viewModel.shareExport(context, item) },
        onSaveCopy = requestSaveCopy,
        onDismiss = viewModel::dismissProcessingState
    )
}
