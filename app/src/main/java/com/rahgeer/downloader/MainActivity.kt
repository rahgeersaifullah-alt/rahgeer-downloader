package com.rahgeer.downloader

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : AppCompatActivity() {
    private val vm: MainVM by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(
            if (Prefs.isDark(this)) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Updater.cleanup(this)
        setContent { RahgeerApp(vm) { fs -> setFullscreen(fs) } }
        if (savedInstanceState == null) handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /** Receives links shared from other apps (Share sheet) or opened as links. */
    private fun handleIntent(i: Intent?) {
        val it = i ?: return
        val raw = when (it.action) {
            Intent.ACTION_SEND -> it.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> it.dataString
            else -> null
        } ?: return
        AppLog.d("Received intent action=${it.action} text=$raw")
        AppLog.d("Extracted URL from intent: ${extractUrl(raw)}")
        vm.openShared(raw)
    }

    private fun setFullscreen(fs: Boolean) {
        requestedOrientation =
            if (fs) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        val c = WindowCompat.getInsetsController(window, window.decorView)
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (fs) c.hide(WindowInsetsCompat.Type.systemBars()) else c.show(WindowInsetsCompat.Type.systemBars())
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RahgeerApp(vm: MainVM, onFullscreen: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val dark = Prefs.isDark(ctx)
    var permDone by remember {
        mutableStateOf(ctx.getSharedPreferences("rahgeer", Context.MODE_PRIVATE).getBoolean("perm_done", false))
    }
    var tab by remember { mutableIntStateOf(0) }
    var sub by remember { mutableStateOf<String?>(null) }
    var fs by remember { mutableStateOf(false) }
    var playUri by remember { mutableStateOf<String?>(null) }
    val snack = remember { SnackbarHostState() }
    val msg by vm.msg.collectAsState()
    val shared by vm.sharedUrl.collectAsState()
    val up by Updater.state.collectAsState()
    val later by Updater.dismissed.collectAsState()

    LaunchedEffect(permDone) {
        if (permDone) Updater.check(ctx, false)
    }
    LaunchedEffect(msg) {
        msg?.let {
            snack.showSnackbar(if (it.arg.isEmpty()) ctx.getString(it.res) else ctx.getString(it.res, it.arg))
            vm.msg.value = null
        }
    }
    LaunchedEffect(shared) {
        if (shared != null) {
            tab = 0
            sub = null
            vm.sharedUrl.value = null
        }
    }
    BackHandler(enabled = fs) { fs = false; onFullscreen(false) }
    BackHandler(enabled = sub != null && !fs) { sub = null }

    val u = up
    val showUpdate = permDone && !later && when (u) {
        is UpState.Available, is UpState.Downloading, is UpState.Ready, is UpState.NeedPermission -> true
        is UpState.Error -> u.info != null
        else -> false
    }

    RahgeerTheme(dark) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            AppBackground(dark) {
                if (!permDone) {
                    PermissionScreen {
                        ctx.getSharedPreferences("rahgeer", Context.MODE_PRIVATE)
                            .edit().putBoolean("perm_done", true).apply()
                        permDone = true
                    }
                } else if (showUpdate) {
                    UpdateScreen(u) { Updater.dismissed.value = true }
                } else {
                    Scaffold(
                        containerColor = Color.Transparent,
                        snackbarHost = { SnackbarHost(snack) },
                        bottomBar = {
                            if (!fs) NavigationBar(
                                containerColor = if (dark) NavyLight.copy(alpha = 0.95f) else Color.White.copy(alpha = 0.95f)
                            ) {
                                val tabs = listOf(
                                    Triple(R.string.home, Icons.Rounded.Home, 0),
                                    Triple(R.string.downloads, Icons.Rounded.Download, 1),
                                    Triple(R.string.player, Icons.Rounded.PlayCircle, 2),
                                    Triple(R.string.settings, Icons.Rounded.Settings, 3)
                                )
                                tabs.forEach { (label, icon, idx) ->
                                    NavigationBarItem(
                                        selected = tab == idx && sub == null,
                                        onClick = { tab = idx; sub = null },
                                        icon = { Icon(icon, null) },
                                        label = { Text(stringResource(label), maxLines = 1, fontSize = 11.sp) },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = Gold, selectedTextColor = Gold,
                                            indicatorColor = Purple.copy(alpha = 0.35f)
                                        )
                                    )
                                }
                            }
                        }
                    ) { pad ->
                        Box(Modifier.padding(if (fs) PaddingValues(0.dp) else pad).fillMaxSize()) {
                            val back = { sub = null }
                            when (sub) {
                                "status" -> StatusSaverScreen(vm, back)
                                "image" -> ImageSaverScreen(vm, back)
                                "audio" -> AudioExtractorScreen(vm, back)
                                "browser" -> BrowserScreen(vm, back)
                                "diag" -> DiagScreen(back)
                                "files" -> FilesScreen(vm, back) { playUri = it; sub = null; tab = 2 }
                                "about" -> InfoScreen(R.string.about, R.string.about_text, back)
                                "privacy" -> InfoScreen(R.string.privacy, R.string.privacy_text, back)
                                else -> when (tab) {
                                    0 -> HomeScreen2(vm, onOpen = { sub = it }, onTab = { tab = it })
                                    1 -> DownloadsScreen2(vm) { playUri = it; tab = 2 }
                                    2 -> PlayerScreen(vm, playUri, fs, onPlay = { playUri = it }) { f -> fs = f; onFullscreen(f) }
                                    else -> SettingsWithUpdate(dark, onOpen = { sub = it })
                                }
                            }
                            if (sub == null && tab == 0) {
                                Row(
                                    Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    IconButton(onClick = { sub = "browser" }) {
                                        Icon(Icons.Rounded.Public, stringResource(R.string.browser))
                                    }
                                    IconButton(onClick = { sub = "diag" }) {
                                        Icon(Icons.Rounded.BugReport, "Diagnostics")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
