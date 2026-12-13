package com.rahgeer.downloader

import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** In-app log (also written to Logcat under the tag "RahgeerEngine"). */
object AppLog {
    val lines = MutableStateFlow<List<String>>(emptyList())

    fun d(msg: String) {
        Log.d("RahgeerEngine", msg)
        val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        lines.update { (it + "$t  $msg").takeLast(400) }
    }

    fun clear() {
        lines.value = emptyList()
    }
}

private fun verifyFile(ctx: Context, uri: Uri, meta: MediaMeta): Boolean {
    var ok = true
    val size = runCatching {
        ctx.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
    }.getOrNull() ?: -1L
    AppLog.d("File size on disk: $size bytes (server said ${meta.size})")
    if (size <= 0 || (meta.size > 0 && size != meta.size)) ok = false

    runCatching {
        ctx.contentResolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH),
            null, null, null
        )?.use {
            if (it.moveToFirst()) AppLog.d("MediaStore entry: ${it.getString(0)} in ${it.getString(1)}")
        }
    }

    if (meta.mime.startsWith("video/") || meta.mime.startsWith("audio/")) {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, uri)
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: "-"
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: "-"
            AppLog.d("Decoder check: duration=${dur}ms size=${w}x${h}")
            if (dur <= 0) ok = false
        } catch (e: Exception) {
            AppLog.d("Decoder check FAILED: ${e.javaClass.simpleName}: ${e.message}")
            ok = false
        } finally {
            r.release()
        }
    }
    return ok
}

/** Runs a real download through the RAHGEER DOWNLOAD ENGINE and verifies the saved file. */
suspend fun runSelfTest(ctx: Context, input: String): Boolean {
    val app = ctx.applicationContext
    AppLog.d("=== SELF TEST START ===")
    AppLog.d("Input: $input")
    val u = extractUrl(input)
    AppLog.d("Extracted URL: $u")
    if (u == null) {
        AppLog.d("FAIL: no valid link found in the input")
        return false
    }
    AppLog.d("Platform: ${platformOf(u) ?: "none (direct or other site)"}")

    val probe = withContext(Dispatchers.IO) { runCatching { probeMedia(u) } }
    val err = probe.exceptionOrNull()
    if (err != null) {
        AppLog.d("FAIL probe: ${err.javaClass.simpleName}: ${err.message}")
        if (err is HttpErr) AppLog.d("HTTP response code from server: ${err.code}")
        return false
    }
    val meta = probe.getOrNull()
    if (meta == null) {
        AppLog.d("FAIL: link is not a direct video, audio or image file")
        return false
    }
    AppLog.d("Probe OK: mime=${meta.mime} size=${meta.size} name=${meta.name}")

    DownloadEngine.init(app)
    val dao = AppDb.get(app).dao()
    val t0 = System.currentTimeMillis()
    val evJob = CoroutineScope(Dispatchers.Default).launch {
        DownloadEngine.events.collect {
            val text = if (it.arg.isEmpty()) app.getString(it.res) else app.getString(it.res, it.arg)
            AppLog.d("Engine event: $text")
        }
    }
    DownloadEngine.enqueue(u, meta.mime, meta.name, meta.size)
    AppLog.d("Enqueued in RAHGEER DOWNLOAD ENGINE")

    var lastKey = ""
    var item: DownloadItem? = null
    val end = System.currentTimeMillis() + 180_000
    while (System.currentTimeMillis() < end) {
        item = dao.all().first().firstOrNull { it.url == u && it.createdAt >= t0 - 1000 }
        if (item != null) {
            val key = item.status + (item.progress / 10)
            if (key != lastKey) {
                lastKey = key
                AppLog.d("Status: ${item.status} ${item.progress}% total=${item.size} ${DownloadEngine.speeds[item.id] ?: ""}")
            }
            if (item.status == "COMPLETED" || item.status == "FAILED" || item.status == "CANCELED") break
        }
        delay(500)
    }
    evJob.cancel()

    val done = item
    if (done == null || done.status != "COMPLETED" || done.uri == null) {
        AppLog.d("FAIL: final status = ${done?.status ?: "not started within 3 minutes"}")
        return false
    }
    AppLog.d("Saved at: ${done.uri}")
    val ok = withContext(Dispatchers.IO) { verifyFile(app, Uri.parse(done.uri), meta) }
    AppLog.d(if (ok) "=== PASS: file saved and playable ===" else "=== FAIL: verification failed ===")
    return ok
}

private fun dmState(dm: DownloadManager, id: Long): Pair<Int, Int> {
    dm.query(DownloadManager.Query().setFilterById(id))?.use {
        if (it.moveToFirst()) {
            return it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) to
                it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
        }
    }
    return -1 to 0
}

/** Runs the same test through RahgeerDownloadEngine (Android DownloadManager) and verifies the file. */
suspend fun runSystemEngineTest(ctx: Context, input: String): Boolean {
    val app = ctx.applicationContext
    AppLog.d("=== SYSTEM ENGINE TEST START (RahgeerDownloadEngine / DownloadManager) ===")
    AppLog.d("Input: $input")
    val u = extractUrl(input)
    AppLog.d("Extracted URL: $u")
    if (u == null) {
        AppLog.d("FAIL: no valid link found in the input")
        return false
    }
    val pl = platformOf(u)
    if (pl != null) {
        AppLog.d("FAIL: $pl page URL is not a media file, so it is not passed to DownloadManager")
        return false
    }
    val probe = withContext(Dispatchers.IO) { runCatching { probeMedia(u) } }
    val err = probe.exceptionOrNull()
    if (err != null) {
        AppLog.d("FAIL probe: ${err.javaClass.simpleName}: ${err.message}")
        if (err is HttpErr) AppLog.d("HTTP response code from server: ${err.code}")
        return false
    }
    val meta = probe.getOrNull()
    if (meta == null) {
        AppLog.d("FAIL: link is not a direct video, audio or image file")
        return false
    }
    AppLog.d("Probe OK: mime=${meta.mime} size=${meta.size} name=${meta.name}")

    val id = try {
        withContext(Dispatchers.IO) { RahgeerDownloadEngine.download(app, u, meta.name) }
    } catch (e: Exception) {
        AppLog.d("FAIL enqueue: ${e.javaClass.simpleName}: ${e.message}")
        return false
    }
    AppLog.d("DownloadManager id=$id enqueued")

    val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    var lastBucket = -1
    var finished = false
    val end = System.currentTimeMillis() + 180_000
    while (System.currentTimeMillis() < end) {
        val pct = withContext(Dispatchers.IO) { RahgeerDownloadEngine.getProgress(app, id) }
        if (pct / 10 != lastBucket) {
            lastBucket = pct / 10
            AppLog.d("Progress: $pct%")
        }
        if (withContext(Dispatchers.IO) { RahgeerDownloadEngine.isCompleted(app, id) }) {
            finished = true
            break
        }
        val (st, reason) = withContext(Dispatchers.IO) { dmState(dm, id) }
        if (st == DownloadManager.STATUS_FAILED) {
            AppLog.d("FAIL: DownloadManager status=FAILED reason=$reason")
            return false
        }
        delay(500)
    }
    if (!finished) {
        AppLog.d("FAIL: not completed within 3 minutes")
        return false
    }

    val uri = dm.getUriForDownloadedFile(id)
    if (uri == null) {
        AppLog.d("FAIL: DownloadManager gave no file location")
        return false
    }
    AppLog.d("Saved at: $uri")
    val ok = withContext(Dispatchers.IO) { verifyFile(app, uri, meta) }
    if (ok) {
        val size = runCatching {
            app.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
        }.getOrNull() ?: meta.size
        AppDb.get(app).dao().insert(
            DownloadItem(
                title = meta.name, url = u, mime = meta.mime, status = "COMPLETED",
                progress = 100, uri = uri.toString(), size = size
            )
        )
        AppLog.d("Added to the Downloads screen")
    }
    AppLog.d(if (ok) "=== PASS: file saved and playable ===" else "=== FAIL: verification failed ===")
    return ok
}

@Composable
fun DiagScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("https://www.w3schools.com/html/mov_bbb.mp4") }
    var running by remember { mutableStateOf(false) }
    val lines by AppLog.lines.collectAsState()
    val listState = rememberLazyListState()
    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.size - 1)
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, null) }
            Text("Diagnostics", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.padding(horizontal = 16.dp)) {
            OutlinedTextField(
                value = url, onValueChange = { url = it }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                label = { Text("Test link") }
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !running,
                    onClick = {
                        running = true
                        scope.launch {
                            runCatching { runSelfTest(ctx, url) }
                                .onFailure { AppLog.d("FAIL: unexpected ${it.javaClass.simpleName}: ${it.message}") }
                            running = false
                        }
                    }
                ) { Text(if (running) "Running…" else "Run download test") }
                Button(
                    enabled = !running,
                    onClick = {
                        running = true
                        scope.launch {
                            runCatching { runSystemEngineTest(ctx, url) }
                                .onFailure { AppLog.d("FAIL: unexpected ${it.javaClass.simpleName}: ${it.message}") }
                            running = false
                        }
                    }
                ) { Text("System engine test") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("RAHGEER log", lines.joinToString("\n")))
                }) { Text("Copy log") }
                OutlinedButton(onClick = { AppLog.clear() }) { Text("Clear") }
            }
            Spacer(Modifier.height(8.dp))
        }
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 12.dp),
            state = listState
        ) {
            items(lines) { l ->
                Text(l, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp)
            }
        }
    }
}
