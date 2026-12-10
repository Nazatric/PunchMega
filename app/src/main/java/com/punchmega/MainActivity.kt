package com.punchmega

import android.content.ClipboardManager
import android.Manifest
import android.content.pm.PackageManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.os.Bundle
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.punchmega.download.DownloadText
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlinx.serialization.Serializable
import com.punchmega.core.mega.*
import com.punchmega.core.proxy.*
import com.punchmega.core.stream.*
import com.punchmega.data.*
import com.punchmega.ui.settings.SettingsScreen
import com.punchmega.ui.downloads.DownloadsScreen
import com.punchmega.ui.explore.ExploreScreen
import com.punchmega.ui.theme.PunchMegaTheme
import com.punchmega.diagnostics.DebugLogger
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import androidx.compose.runtime.snapshotFlow

class MainActivity : ComponentActivity() {
    private val incoming = mutableStateOf("")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); enableEdgeToEdge(); accept(intent)
        setContent { PunchApp(incoming.value) }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); accept(intent) }
    private fun accept(intent: Intent?) { incoming.value = when (intent?.action) { Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT); Intent.ACTION_VIEW -> intent.dataString; else -> null } ?: "" }
}

@Serializable private data object ExploreRoute
@Serializable private data object DownloadsRoute
@Serializable private data object SettingsRoute

@Composable fun PunchApp(incoming: String, vm: AppViewModel = viewModel()) {
    val settings by vm.prefs.collectAsStateWithLifecycle()
    PunchMegaTheme(settings) {
        val nav = rememberNavController()
        LaunchedEffect(nav) {
            vm.downloadsRequested.collect {
                nav.navigate(DownloadsRoute) { popUpTo(nav.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true }
            }
        }
        val backStack by nav.currentBackStackEntryAsState()
        val tabs = listOf("Explore", "Downloads", "Settings")
        val icons = listOf(Icons.Default.Explore, Icons.Default.Download, Icons.Default.Settings)
        Scaffold(bottomBar = { NavigationBar(containerColor = MaterialTheme.colorScheme.surface) { tabs.forEachIndexed { index, label -> NavigationBarItem(selected = when (index) { 0 -> backStack?.destination?.hasRoute<ExploreRoute>() == true; 1 -> backStack?.destination?.hasRoute<DownloadsRoute>() == true; else -> backStack?.destination?.hasRoute<SettingsRoute>() == true }, onClick = {
            when (index) {
                0 -> nav.navigate(ExploreRoute) { popUpTo(nav.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true }
                1 -> nav.navigate(DownloadsRoute) { popUpTo(nav.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true }
                else -> nav.navigate(SettingsRoute) { popUpTo(nav.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true }
            }
        }, icon = { Icon(icons[index], null) }, label = { Text(label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }) } } }) { padding ->
            NavHost(navController = nav, startDestination = ExploreRoute, modifier = Modifier.padding(padding).fillMaxSize()) {
                composable<ExploreRoute> { ExploreScreen(vm, incoming) }
                composable<DownloadsRoute> { DownloadsScreen(vm) }
                composable<SettingsRoute> { SettingsScreen(vm) }
            }
        }
    }
}
