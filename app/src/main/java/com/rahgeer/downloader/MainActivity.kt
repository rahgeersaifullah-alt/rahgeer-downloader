package com.rahgeer.downloader

import android.Manifest
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.util.Patterns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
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
        if (Build.VERSION.SDK_INT >= 33) {
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
                .launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent { RahgeerApp(vm) { fs -> setFullscreen(fs) } }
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
    var tab by remember { mutableIntStateOf(0) }
    var sub by remember { mutableStateOf<String?>(null) }
    var fs by remember { mutableStateOf(false) }
    var playUri by remember { mutableStateOf<String?>(null) }
    val snack = remember { SnackbarHostState() }
    val msg by vm.msg.collectAsState()

    LaunchedEffect(msg) {
        msg?.let {
            snack.showSnackbar(if (it.arg.isEmpty()) ctx.getString(it.res) else ctx.getString(it.res, it.arg))
            vm.msg.value = null
        }
    }
    BackHandler(enabled = fs) { fs = false; onFullscreen(false) }
    BackHandler(enabled = sub != null && !fs) { sub = null }

    RahgeerTheme(dark) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            AppBackground(dark) {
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
                            "files" -> FilesScreen(vm, back) { playUri = it; sub = null; tab = 2 }
                            "about" -> InfoScreen(R.string.about, R.string.about_text, back)
                            "privacy" -> InfoScreen(R.string.privacy, R.string.privacy_text, back)
                            else -> when (tab) {
                                0 -> HomeScreen2(vm, onOpen = { sub = it }, onTab = { tab = it })
                                1 -> DownloadsScreen(vm) { playUri = it; tab = 2 }
                                2 -> PlayerScreen(vm, playUri, fs, onPlay = { playUri = it }) { f -> fs = f; onFullscreen(f) }
                                else -> SettingsScreen(dark, onOpen = { sub = it })
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class Plat(val name: String, val letter: String, val color: Color)

private val platforms = listOf(
    Plat("YouTube", "▶", Color(0xFFE62117)),
    Plat("Facebook", "f", Color(0xFF1877F2)),
    Plat("Instagram", "IG", Color(0xFFC13584)),
    Plat("TikTok", "♪", Color(0xFF111111)),
    Plat("WhatsApp", "W", Color(0xFF25D366)),
    Plat("X", "X", Color(0xFF000000))
)

@Composable
fun HomeScreen(vm: MainVM, onOpen: (String) -> Unit, onTab: (Int) -> Unit) {
    val clip = LocalClipboardManager.current
    var url by remember { mutableStateOf("") }
    var dlg by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    val busy by vm.busy.collectAsState()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.Menu, stringResource(R.string.menu)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.about)) },
                        onClick = { menu = false; onOpen("about") })
                    DropdownMenuItem(text = { Text(stringResource(R.string.privacy)) },
                        onClick = { menu = false; onOpen("privacy") })
                }
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { onTab(3) }) { Icon(Icons.Rounded.Settings, stringResource(R.string.settings)) }
        }

        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("👑", fontSize = 26.sp)
            Text("RAHGEER", fontSize = 40.sp, fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic)
            Text(
                "DOWNLOADER", fontSize = 34.sp, fontWeight = FontWeight.Black, fontStyle = FontStyle.Italic,
                style = TextStyle(brush = Brush.horizontalGradient(listOf(Gold, Color(0xFFFF9F1A))))
            )
            Text(stringResource(R.string.tagline), fontStyle = FontStyle.Italic, fontSize = 15.sp)
        }
        Spacer(Modifier.height(18.dp))

        OutlinedTextField(
            value = url, onValueChange = { url = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(stringResource(R.string.paste_hint)) },
            leadingIcon = { Icon(Icons.Rounded.Link, null) },
            trailingIcon = {
                Row {
                    IconButton(onClick = { clip.getText()?.text?.let { url = it.trim() } }) {
                        Icon(Icons.Rounded.ContentPaste, stringResource(R.string.paste))
                    }
                    if (url.isNotEmpty()) IconButton(onClick = { url = "" }) {
                        Icon(Icons.Rounded.Close, stringResource(R.string.clear))
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(18.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
        )
        Spacer(Modifier.height(14.dp))
        GradientButton(stringResource(R.string.download_now), Icons.Rounded.Download, loading = busy) {
            val u = url.trim()
            if (!u.startsWith("http") || !Patterns.WEB_URL.matcher(u).matches()) {
                vm.msg.value = Msg(R.string.err_invalid)
            } else {
                val p = platformOf(u)
                if (p != null) dlg = p else vm.startDownload(u)
            }
        }
        Spacer(Modifier.height(18.dp))

        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Text("🔥  " + stringResource(R.string.supported), fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    platforms.forEach { p ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickableNoRipple { dlg = p.name }) {
                            Box(
                                Modifier.size(44.dp).clip(CircleShape).background(p.color),
                                contentAlignment = Alignment.Center
                            ) { Text(p.letter, color = Color.White, fontWeight = FontWeight.Bold) }
                            Spacer(Modifier.height(4.dp))
                            Text(p.name, fontSize = 10.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Tile(R.string.status_saver, Icons.Rounded.PlayCircle, Purple) { onOpen("status") }
            Tile(R.string.image_saver, Icons.Rounded.Image, Color(0xFF2ECC71)) { onOpen("image") }
            Tile(R.string.audio_extractor, Icons.Rounded.MusicNote, Magenta) { onOpen("audio") }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Tile(R.string.my_files, Icons.Rounded.Folder, Gold) { onOpen("files") }
            Tile(R.string.history, Icons.Rounded.History, Blue) { onTab(1) }
            Tile(R.string.player, Icons.Rounded.VideoLibrary, Color(0xFF00C2FF)) { onTab(2) }
        }
        Spacer(Modifier.height(16.dp))
    }

    dlg?.let { name ->
        val wa = name == "WhatsApp"
        AlertDialog(
            onDismissRequest = { dlg = null },
            title = { Text(name) },
            text = {
                Text(
                    if (wa) stringResource(R.string.notice_whatsapp)
                    else stringResource(R.string.notice_social, name)
                )
            },
            confirmButton = {
                TextButton(onClick = { dlg = null; if (wa) onOpen("status") }) {
                    Text(stringResource(if (wa) R.string.status_saver else R.string.ok))
                }
            },
            dismissButton = if (wa) ({
                TextButton(onClick = { dlg = null }) { Text(stringResource(R.string.close)) }
            }) else null
        )
    }
}

@Composable
private fun RowScope.Tile(label: Int, icon: ImageVector, tint: Color, onClick: () -> Unit) {
    GlassCard(Modifier.weight(1f).height(98.dp), onClick = onClick) {
        Column(
            Modifier.fillMaxSize().padding(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(32.dp))
            Spacer(Modifier.height(6.dp))
            Text(stringResource(label), fontSize = 12.sp, textAlign = TextAlign.Center, maxLines = 2)
        }
    }
}
