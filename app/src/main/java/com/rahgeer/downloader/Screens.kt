package com.rahgeer.downloader

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.text.format.Formatter
import android.util.Size
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.os.LocaleListCompat
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer

// ---------- shared helpers ----------

@Composable
fun SubHeader(title: Int, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, stringResource(R.string.back)) }
        Text(stringResource(title), fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun EmptyState(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(icon, null, Modifier.size(64.dp), tint = Purple)
        Spacer(Modifier.height(12.dp))
        Text(text, fontSize = 15.sp)
    }
}

@Composable
fun Thumb(uri: Uri, size: Dp = 56.dp) {
    val ctx = LocalContext.current
    val bmp by produceState<Bitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            runCatching { ctx.contentResolver.loadThumbnail(uri, Size(192, 192), null) }.getOrNull()
        }
    }
    Box(
        Modifier.size(size).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.08f)),
        contentAlignment = Alignment.Center
    ) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Rounded.Image, null)
    }
}

fun shareItem(ctx: Context, i: DownloadItem) {
    val u = i.uri ?: return
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = i.mime
        putExtra(Intent.EXTRA_STREAM, Uri.parse(u))
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(intent, null))
}

fun isPlayable(i: DownloadItem) = i.mime.startsWith("video/") || i.mime.startsWith("audio/")

@Composable
fun ItemCard(item: DownloadItem, vm: MainVM, onPlay: (String) -> Unit, onPreview: (DownloadItem) -> Unit = {}) {
    val ctx = LocalContext.current
    GlassCard(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.status == "COMPLETED" && item.uri != null && !item.mime.startsWith("audio/")) {
                    Thumb(Uri.parse(item.uri))
                } else {
                    Icon(
                        when {
                            item.mime.startsWith("audio/") -> Icons.Rounded.MusicNote
                            item.mime.startsWith("image/") -> Icons.Rounded.Image
                            else -> Icons.Rounded.VideoLibrary
                        }, null, Modifier.size(40.dp), tint = Purple
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    val st = when (item.status) {
                        "RUNNING" -> stringResource(R.string.st_running, item.progress) + vm.speedText(item)
                        "COMPLETED" -> stringResource(R.string.st_completed) +
                            if (item.size > 0) " • " + Formatter.formatFileSize(ctx, item.size) else ""
                        "CANCELED" -> stringResource(R.string.st_canceled)
                        else -> stringResource(R.string.st_failed)
                    }
                    Text(st, fontSize = 12.sp, color = if (item.status == "COMPLETED") Gold else Color.Unspecified)
                }
            }
            if (item.status == "RUNNING") {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = { item.progress / 100f }, Modifier.fillMaxWidth())
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                when (item.status) {
                    "RUNNING" -> TextButton(onClick = { vm.cancel(item) }) { Text(stringResource(R.string.cancel)) }
                    "COMPLETED" -> {
                        if (isPlayable(item) && item.uri != null)
                            TextButton(onClick = { onPlay(item.uri) }) { Text(stringResource(R.string.play)) }
                        if (item.mime.startsWith("image/"))
                            TextButton(onClick = { onPreview(item) }) { Text(stringResource(R.string.open_file)) }
                        TextButton(onClick = { shareItem(ctx, item) }) { Text(stringResource(R.string.share)) }
                        TextButton(onClick = { vm.delete(item) }) { Text(stringResource(R.string.delete)) }
                    }
                    else -> {
                        if (item.url.isNotEmpty())
                            TextButton(onClick = { vm.retry(item) }) { Text(stringResource(R.string.retry)) }
                        TextButton(onClick = { vm.delete(item) }) { Text(stringResource(R.string.delete)) }
                    }
                }
            }
        }
    }
}

// ---------- Downloads (manager + history) ----------

@Composable
fun DownloadsScreen(vm: MainVM, onPlay: (String) -> Unit) {
    val items by vm.items.collectAsState()
    val ctx = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }
    fun inTab(i: DownloadItem, t: Int) = when (t) {
        0 -> i.status == "RUNNING"
        1 -> i.status == "COMPLETED"
        else -> i.status == "FAILED" || i.status == "CANCELED"
    }
    val list = items.filter { inTab(it, tab) }
    val used = items.filter { it.status == "COMPLETED" }.sumOf { it.size }
    var preview by remember { mutableStateOf<DownloadItem?>(null) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Text(stringResource(R.string.downloads), fontSize = 26.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 12.dp))
        Text(stringResource(R.string.downloaded_fmt, Formatter.formatFileSize(ctx, used)), fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        TabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
            listOf(R.string.active, R.string.completed, R.string.failed).forEachIndexed { idx, r ->
                Tab(selected = tab == idx, onClick = { tab = idx },
                    text = { Text(stringResource(r) + " (" + items.count { inTab(it, idx) } + ")", maxLines = 1, fontSize = 13.sp) })
            }
        }
        if (list.isEmpty()) EmptyState(Icons.Rounded.Download, stringResource(R.string.empty_list))
        else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
            items(list, key = { it.id }) { ItemCard(it, vm, onPlay) { p -> preview = p } }
        }
    }
    preview?.let { ImagePreviewDialog(it.uri) { preview = null } }
}

@Composable
fun ImagePreviewDialog(uri: String?, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val bmp by produceState<Bitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            runCatching { ctx.contentResolver.openInputStream(Uri.parse(uri))?.use { decodeSampled(it.readBytes()) } }.getOrNull()
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
        text = {
            val b = bmp
            if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxWidth())
            else CircularProgressIndicator()
        }
    )
}

fun decodeSampled(bytes: ByteArray, maxDim: Int = 2048): Bitmap? {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
    var s = 1
    while (o.outWidth / s > maxDim || o.outHeight / s > maxDim) s *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })
}

// ---------- Files ----------

@Composable
fun FilesScreen(vm: MainVM, onBack: () -> Unit, onPlay: (String) -> Unit) {
    val items by vm.items.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var preview by remember { mutableStateOf<DownloadItem?>(null) }
    val prefix = listOf("video/", "image/", "audio/")
    val list = items.filter { it.status == "COMPLETED" && it.mime.startsWith(prefix[tab]) }
    Column(Modifier.fillMaxSize()) {
        SubHeader(R.string.my_files, onBack)
        TabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
            listOf(R.string.videos, R.string.images, R.string.audio).forEachIndexed { idx, r ->
                Tab(selected = tab == idx, onClick = { tab = idx }, text = { Text(stringResource(r)) })
            }
        }
        if (list.isEmpty()) EmptyState(Icons.Rounded.Folder, stringResource(R.string.empty_list))
        else LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
            items(list, key = { it.id }) { ItemCard(it, vm, onPlay) { p -> preview = p } }
        }
    }
    preview?.let { ImagePreviewDialog(it.uri) { preview = null } }
}

// ---------- Player ----------

@Composable
fun PlayerScreen(vm: MainVM, playUri: String?, fs: Boolean, onPlay: (String) -> Unit, onFs: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val items by vm.items.collectAsState()
    val exo = remember { ExoPlayer.Builder(ctx).build() }
    DisposableEffect(Unit) { onDispose { exo.release() } }
    LaunchedEffect(playUri) {
        if (playUri != null) {
            exo.setMediaItem(MediaItem.fromUri(Uri.parse(playUri)))
            exo.prepare()
            exo.play()
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) onPlay(u.toString())
    }
    @Composable
    fun PlayerBox(mod: Modifier) {
        AndroidView(
            modifier = mod,
            factory = { c -> PlayerView(c).apply { player = exo } },
            update = { v ->
                v.player = exo
                v.setFullscreenButtonClickListener { _ -> onFs(!fs) }
            }
        )
    }
    if (fs && playUri != null) {
        Box(Modifier.fillMaxSize().background(Color.Black)) { PlayerBox(Modifier.fillMaxSize()) }
        return
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Text(stringResource(R.string.player), fontSize = 26.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))
        if (playUri != null) {
            PlayerBox(Modifier.fillMaxWidth().aspectRatio(16 / 9f).clip(RoundedCornerShape(16.dp)).background(Color.Black))
        } else {
            GlassCard(Modifier.fillMaxWidth().aspectRatio(16 / 9f)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.select_player))
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = { picker.launch(arrayOf("video/*", "audio/*")) }, Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.FolderOpen, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.open_file))
        }
        val media = items.filter { it.status == "COMPLETED" && isPlayable(it) && it.uri != null }
        if (media.isEmpty()) EmptyState(Icons.Rounded.PlayCircle, stringResource(R.string.empty_list))
        else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
            items(media, key = { it.id }) { m ->
                GlassCard(Modifier.fillMaxWidth().padding(vertical = 4.dp), onClick = { onPlay(m.uri!!) }) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.PlayCircle, null, tint = Gold)
                        Spacer(Modifier.width(10.dp))
                        Text(m.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

// ---------- Settings / info ----------

@Composable
fun SettingsScreen(dark: Boolean, onOpen: (String) -> Unit) {
    val ctx = LocalContext.current
    val stat = remember { StatFs(Environment.getExternalStorageDirectory().path) }
    val total = stat.totalBytes
    val used = total - stat.availableBytes
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(stringResource(R.string.settings), fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(14.dp))
        GlassCard(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.DarkMode, null); Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.dark_theme), Modifier.weight(1f))
                Switch(checked = dark, onCheckedChange = {
                    Prefs.setDark(ctx, it)
                    AppCompatDelegate.setDefaultNightMode(
                        if (it) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
                    )
                })
            }
        }
        Spacer(Modifier.height(10.dp))
        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Language, null); Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.language))
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = false, onClick = {
                        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("en"))
                    }, label = { Text("English") })
                    FilterChip(selected = false, onClick = {
                        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("ur"))
                    }, label = { Text("اردو") })
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Storage, null); Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.storage))
                }
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = { (used.toFloat() / total.toFloat()).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.storage_fmt, Formatter.formatFileSize(ctx, used), Formatter.formatFileSize(ctx, total)),
                    fontSize = 12.sp
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        GlassCard(Modifier.fillMaxWidth(), onClick = { onOpen("privacy") }) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.PrivacyTip, null); Spacer(Modifier.width(12.dp)); Text(stringResource(R.string.privacy))
            }
        }
        Spacer(Modifier.height(10.dp))
        GlassCard(Modifier.fillMaxWidth(), onClick = { onOpen("about") }) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Info, null); Spacer(Modifier.width(12.dp)); Text(stringResource(R.string.about))
            }
        }
    }
}

@Composable
fun InfoScreen(title: Int, body: Int, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        SubHeader(title, onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            GlassCard(Modifier.fillMaxWidth()) { Text(stringResource(body), Modifier.padding(16.dp), lineHeight = 22.sp) }
        }
    }
}

// ---------- Status Saver ----------

@Composable
fun StatusSaverScreen(vm: MainVM, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tree by remember { mutableStateOf(Prefs.tree(ctx)) }
    var files by remember { mutableStateOf<List<DocumentFile>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }

    fun load() {
        val t = tree ?: return
        scope.launch {
            loading = true
            files = withContext(Dispatchers.IO) {
                runCatching {
                    DocumentFile.fromTreeUri(ctx, Uri.parse(t))?.listFiles()?.filter {
                        val m = it.type ?: ""
                        m.startsWith("image/") || m.startsWith("video/")
                    } ?: emptyList()
                }.getOrDefault(emptyList())
            }
            loading = false
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        if (u != null) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            Prefs.setTree(ctx, u.toString())
            tree = u.toString()
        }
    }
    LaunchedEffect(tree) { load() }

    Column(Modifier.fillMaxSize()) {
        SubHeader(R.string.status_saver, onBack)
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(stringResource(R.string.status_hint), fontSize = 12.sp)
            Spacer(Modifier.height(8.dp))
            Button(onClick = { picker.launch(null) }, Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.FolderOpen, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.pick_folder))
            }
        }
        when {
            loading -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            tree == null -> EmptyState(Icons.Rounded.FolderOpen, stringResource(R.string.no_folder))
            files.isEmpty() -> EmptyState(Icons.Rounded.PlayCircle, stringResource(R.string.empty_list))
            else -> LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                items(files, key = { it.uri.toString() }) { f ->
                    GlassCard(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Thumb(f.uri, 64.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(f.name ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(Formatter.formatFileSize(ctx, f.length()), fontSize = 12.sp)
                            }
                            Button(onClick = {
                                scope.launch {
                                    val name = "STATUS_" + (f.name ?: System.currentTimeMillis().toString())
                                    val mime = f.type ?: "video/mp4"
                                    val out = withContext(Dispatchers.IO) {
                                        runCatching {
                                            ctx.contentResolver.openInputStream(f.uri)?.use { saveToDownloads(ctx, it, name, mime) }
                                        }.getOrNull()
                                    }
                                    if (out != null) {
                                        vm.addSaved(name, out.toString(), mime, f.length())
                                        vm.msg.value = Msg(R.string.saved)
                                    } else vm.msg.value = Msg(R.string.err_save)
                                }
                            }) { Text(stringResource(R.string.save)) }
                        }
                    }
                }
            }
        }
    }
}

// ---------- Image Saver ----------

private fun fetchImage(url: String): Pair<ByteArray, String>? {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = 10000
    c.readTimeout = 15000
    return try {
        val mime = (c.contentType ?: "").substringBefore(";").trim().lowercase()
        if (c.responseCode != 200 || !mime.startsWith("image/")) null
        else {
            val b = c.inputStream.use { it.readBytes() }
            if (b.size > 25_000_000) null else b to mime
        }
    } finally {
        c.disconnect()
    }
}

@Composable
fun ImageSaverScreen(vm: MainVM, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var data by remember { mutableStateOf<Pair<ByteArray, String>?>(null) }
    var bmp by remember { mutableStateOf<Bitmap?>(null) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SubHeader(R.string.image_saver, onBack)
        Column(Modifier.padding(horizontal = 16.dp)) {
            OutlinedTextField(
                value = url, onValueChange = { url = it }, singleLine = true,
                label = { Text(stringResource(R.string.image_url)) },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)
            )
            Spacer(Modifier.height(10.dp))
            GradientButton(stringResource(R.string.load), Icons.Rounded.Image, loading = loading) {
                val u = url.trim()
                if (!u.startsWith("https://")) { vm.msg.value = Msg(R.string.err_https); return@GradientButton }
                scope.launch {
                    loading = true
                    val r = withContext(Dispatchers.IO) { runCatching { fetchImage(u) } }
                    loading = false
                    val v = r.getOrNull()
                    if (r.isFailure) vm.msg.value = Msg(R.string.err_network)
                    else if (v == null) vm.msg.value = Msg(R.string.err_not_media)
                    else { data = v; bmp = decodeSampled(v.first) }
                }
            }
            Spacer(Modifier.height(14.dp))
            val b = bmp
            val d = data
            if (b != null && d != null) {
                GlassCard(Modifier.fillMaxWidth()) {
                    Image(b.asImageBitmap(), null, Modifier.fillMaxWidth().padding(8.dp).clip(RoundedCornerShape(14.dp)))
                }
                Spacer(Modifier.height(10.dp))
                Button(onClick = {
                    scope.launch {
                        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(d.second) ?: "jpg"
                        val name = "IMG_${System.currentTimeMillis()}.$ext"
                        val out = withContext(Dispatchers.IO) {
                            runCatching { saveToDownloads(ctx, d.first.inputStream(), name, d.second) }.getOrNull()
                        }
                        if (out != null) {
                            vm.addSaved(name, out.toString(), d.second, d.first.size.toLong())
                            vm.msg.value = Msg(R.string.saved)
                        } else vm.msg.value = Msg(R.string.err_save)
                    }
                }, Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Download, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.save))
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

// ---------- Audio Extractor ----------

fun extractAudio(ctx: Context, src: Uri, out: File): Boolean {
    val ex = MediaExtractor()
    return try {
        ex.setDataSource(ctx, src, null)
        var idx = -1
        for (i in 0 until ex.trackCount) {
            if ((ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) { idx = i; break }
        }
        if (idx < 0) return false
        ex.selectTrack(idx)
        val mux = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val t = mux.addTrack(ex.getTrackFormat(idx))
        mux.start()
        val buf = ByteBuffer.allocate(1 shl 20)
        val info = MediaCodec.BufferInfo()
        while (true) {
            buf.clear()
            val n = ex.readSampleData(buf, 0)
            if (n < 0) break
            info.set(0, n, ex.sampleTime, ex.sampleFlags)
            mux.writeSampleData(t, buf, info)
            ex.advance()
        }
        mux.stop(); mux.release()
        true
    } catch (e: Exception) {
        false
    } finally {
        ex.release()
    }
}

@Composable
fun AudioExtractorScreen(vm: MainVM, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var src by remember { mutableStateOf<Uri?>(null) }
    var working by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) src = u }

    Column(Modifier.fillMaxSize()) {
        SubHeader(R.string.audio_extractor, onBack)
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(stringResource(R.string.audio_hint), fontSize = 13.sp)
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = { picker.launch(arrayOf("video/*")) }, Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.VideoLibrary, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.pick_video))
            }
            src?.let { s ->
                Spacer(Modifier.height(12.dp))
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Thumb(s, 64.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(s.lastPathSegment ?: "", maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.height(12.dp))
                GradientButton(stringResource(R.string.extract), Icons.Rounded.MusicNote, loading = working) {
                    scope.launch {
                        working = true
                        val tmp = File(ctx.cacheDir, "extract_${System.currentTimeMillis()}.m4a")
                        val ok = withContext(Dispatchers.IO) { extractAudio(ctx, s, tmp) }
                        if (!ok) {
                            tmp.delete()
                            vm.msg.value = Msg(R.string.no_audio)
                        } else {
                            val name = "AUDIO_${System.currentTimeMillis()}.m4a"
                            val out = withContext(Dispatchers.IO) {
                                runCatching { tmp.inputStream().use { saveToDownloads(ctx, it, name, "audio/mp4") } }.getOrNull()
                            }
                            if (out != null) {
                                vm.addSaved(name, out.toString(), "audio/mp4", tmp.length())
                                vm.msg.value = Msg(R.string.saved)
                            } else vm.msg.value = Msg(R.string.err_save)
                            tmp.delete()
                        }
                        working = false
                    }
                }
            }
        }
    }
}
