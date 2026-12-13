package com.rahgeer.downloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Environment
import android.os.IBinder
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

fun fmtEta(sec: Long): String {
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

class SpaceFail : IOException("no space")

// ---------- Android media storage manager ----------

object Storage {
    fun target(name: String, mime: String): Pair<Uri, String> {
        val st = if (name.startsWith("STATUS_")) "/WhatsApp Status" else ""
        return when {
            mime.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "Movies/RAHGEER$st"
            mime.startsWith("image/") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "Pictures/RAHGEER$st"
            mime.startsWith("audio/") -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to "Music/RAHGEER$st"
            else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to "Download/RAHGEER$st"
        }
    }

    fun folderFor(name: String, mime: String): String = target(name, mime).second

    fun createPending(c: Context, name: String, mime: String): Uri? {
        val (col, rel) = target(name, mime)
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return runCatching { c.contentResolver.insert(col, v) }.getOrNull()
    }

    fun delete(c: Context, uri: Uri) {
        runCatching { c.contentResolver.delete(uri, null, null) }
    }
}

// ---------- Notification manager ----------

object Notifs {
    private const val CH_PROGRESS = "rg_progress"
    private const val CH_DONE = "rg_done"
    private const val CH_SERVICE = "rg_service"

    fun nid(id: Long): Int = (1000 + id).toInt()

    fun channels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_SERVICE, c.getString(R.string.ch_service), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_PROGRESS, c.getString(R.string.ch_progress), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_DONE, c.getString(R.string.ch_done), NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun openApp(c: Context): PendingIntent = PendingIntent.getActivity(
        c, 0,
        Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun act(c: Context, action: String, id: Long, idx: Int): PendingIntent {
        val i = Intent(c, ActionReceiver::class.java)
            .setAction(action)
            .setData(Uri.parse("rgdl://$id"))
            .putExtra("id", id)
        return PendingIntent.getBroadcast(c, id.toInt() * 4 + idx, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun post(c: Context, id: Int, n: Notification) {
        runCatching { NotificationManagerCompat.from(c).notify(id, n) }
    }

    fun summary(c: Context, n: Int): Notification =
        NotificationCompat.Builder(c, CH_SERVICE)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(c.getString(R.string.app_name))
            .setContentText(c.getString(R.string.service_text, n))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(c))
            .build()

    fun summaryUpdate(c: Context, n: Int) = post(c, 1, summary(c, n))

    fun progress(c: Context, id: Long, title: String, pct: Int, indeterminate: Boolean, text: String) {
        val b = NotificationCompat.Builder(c, CH_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(if (indeterminate) text else "$pct% • $text")
            .setProgress(100, pct, indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(c))
            .addAction(0, c.getString(R.string.pause), act(c, "rg.PAUSE", id, 0))
            .addAction(0, c.getString(R.string.cancel), act(c, "rg.CANCEL", id, 2))
        post(c, nid(id), b.build())
    }

    fun paused(c: Context, id: Long, title: String) {
        val b = NotificationCompat.Builder(c, CH_PROGRESS)
            .setSmallIcon(android.R.drawable.ic_media_pause)
            .setContentTitle(title)
            .setContentText(c.getString(R.string.notif_paused))
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(c))
            .addAction(0, c.getString(R.string.resume), act(c, "rg.RESUME", id, 1))
            .addAction(0, c.getString(R.string.cancel), act(c, "rg.CANCEL", id, 2))
        post(c, nid(id), b.build())
    }

    fun done(c: Context, id: Long, title: String, uri: Uri, mime: String) {
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(c, nid(id), view, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(c, CH_DONE)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(c.getString(R.string.notif_done))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .addAction(0, c.getString(R.string.open_file), pi)
        post(c, nid(id), b.build())
    }

    fun failed(c: Context, id: Long, title: String, reason: String) {
        val b = NotificationCompat.Builder(c, CH_DONE)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(title)
            .setContentText(c.getString(R.string.notif_failed) + ": " + reason)
            .setAutoCancel(true)
            .setContentIntent(openApp(c))
        post(c, nid(id), b.build())
    }

    fun clear(c: Context, id: Long) {
        runCatching { NotificationManagerCompat.from(c).cancel(nid(id)) }
    }
}

// ---------- Download queue manager + engine ----------

object DownloadEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val conns = ConcurrentHashMap<Long, HttpURLConnection>()
    private val intents = ConcurrentHashMap<Long, String>()
    private val limiter = Semaphore(2)
    private lateinit var app: Context
    private lateinit var dao: DownloadDao

    val speeds = ConcurrentHashMap<Long, String>()
    val events = MutableSharedFlow<Msg>(extraBufferCapacity = 8)
    val active = MutableStateFlow(0)
    val tick = MutableStateFlow(0L)

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        dao = AppDb.get(app).dao()
        Notifs.channels(app)
        scope.launch {
            dao.all().first()
                .filter { (it.status == "RUNNING" || it.status == "QUEUED") && !jobs.containsKey(it.id) }
                .forEach { dao.update(it.copy(status = "PAUSED")) }
        }
    }

    private suspend fun get(id: Long): DownloadItem? = dao.all().first().firstOrNull { it.id == id }

    private suspend fun upd(id: Long, f: (DownloadItem) -> DownloadItem) {
        val cur = get(id) ?: return
        dao.update(f(cur))
    }

    private fun sizeOf(uri: Uri): Long =
        runCatching { app.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: -1L

    private fun hasSpace(bytes: Long): Boolean {
        val st = StatFs(Environment.getExternalStorageDirectory().path)
        return st.availableBytes > bytes + 5_000_000L
    }

    // ----- controls -----

    fun enqueue(url: String, mime: String, name: String, size: Long) {
        scope.launch {
            val id = dao.insert(DownloadItem(title = name, url = url, mime = mime, status = "QUEUED", size = size))
            start(id)
        }
    }

    fun resume(id: Long) {
        scope.launch {
            if (jobs.containsKey(id)) return@launch
            val it = get(id) ?: return@launch
            if (it.status == "COMPLETED" || it.url.isEmpty()) return@launch
            upd(id) { x -> x.copy(status = "QUEUED") }
            start(id)
        }
    }

    private suspend fun stopJob(id: Long) {
        intents[id] = "STOP"
        conns[id]?.disconnect()
        jobs[id]?.cancelAndJoin()
        intents.remove(id)
    }

    fun pause(id: Long) {
        scope.launch {
            stopJob(id)
            upd(id) { x -> if (x.status == "RUNNING" || x.status == "QUEUED") x.copy(status = "PAUSED") else x }
            speeds.remove(id)
            get(id)?.let { Notifs.paused(app, id, it.title) }
            tick.value = System.nanoTime()
        }
    }

    fun cancel(id: Long) {
        scope.launch {
            stopJob(id)
            val it = get(id)
            if (it != null && it.status != "COMPLETED") {
                it.uri?.let { u -> Storage.delete(app, Uri.parse(u)) }
                dao.update(it.copy(status = "CANCELED", uri = null))
            }
            speeds.remove(id)
            Notifs.clear(app, id)
            tick.value = System.nanoTime()
        }
    }

    fun delete(item: DownloadItem) {
        scope.launch {
            stopJob(item.id)
            item.uri?.let { Storage.delete(app, Uri.parse(it)) }
            dao.delete(item)
            Notifs.clear(app, item.id)
        }
    }

    // ----- internals -----

    private fun start(id: Long) {
        runCatching { ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java)) }
        val job = scope.launch(start = CoroutineStart.LAZY) { run(id) }
        jobs[id] = job
        active.value = jobs.size
        job.invokeOnCompletion {
            jobs.remove(id)
            speeds.remove(id)
            active.value = jobs.size
            tick.value = System.nanoTime()
        }
        job.start()
    }

    private suspend fun run(id: Long) {
        limiter.withPermit {
            val item0 = get(id) ?: return@withPermit
            upd(id) { it.copy(status = "RUNNING") }
            var pending: Uri? = item0.uri?.let { Uri.parse(it) }?.takeIf { sizeOf(it) >= 0 }
            if (pending == null) {
                pending = Storage.createPending(app, item0.title, item0.mime)
                if (pending == null) {
                    fail(id, Msg(R.string.err_save), false, null)
                    return@withPermit
                }
                val created: Uri = pending
                upd(id) { it.copy(uri = created.toString(), progress = 0) }
            }
            val target: Uri = pending ?: return@withPermit
            var tries = 0
            var got = -1L
            while (true) {
                try {
                    got = transfer(id, item0.title, item0.url, target)
                    break
                } catch (e: Exception) {
                    if (intents.containsKey(id)) return@withPermit
                    if (e is CancellationException) throw e
                    if (e is HttpErr) {
                        val m = if (e.code == -1) Msg(R.string.err_not_media) else Msg(R.string.err_server, e.code.toString())
                        fail(id, m, false, target)
                        return@withPermit
                    }
                    if (e is SpaceFail || (e.message ?: "").contains("ENOSPC")) {
                        fail(id, Msg(R.string.err_space), false, target)
                        return@withPermit
                    }
                    tries++
                    if (tries > 3) {
                        fail(id, Msg(R.string.err_network), true, target)
                        return@withPermit
                    }
                    delay(2000L * tries)
                }
            }
            finish(id, item0.title, target, got, item0.mime)
        }
    }

    private suspend fun transfer(id: Long, title: String, url: String, uri: Uri): Long {
        val res = app.contentResolver
        val existing = sizeOf(uri).coerceAtLeast(0L)
        val conn = URL(url).openConnection() as HttpURLConnection
        conns[id] = conn
        try {
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept-Encoding", "identity")
            if (existing > 0) conn.setRequestProperty("Range", "bytes=$existing-")
            val code = conn.responseCode
            if (code == 416) {
                val tot = conn.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull()
                if (tot != null && tot == existing) return existing
                res.openOutputStream(uri, "wt")?.close()
                throw IOException("restart")
            }
            if (code != 200 && code != 206) throw HttpErr(code)
            val ct = (conn.contentType ?: "").substringBefore(';').trim().lowercase()
            if (ct.startsWith("text/")) throw HttpErr(-1)
            val resumed = code == 206 && existing > 0
            val clen = conn.contentLengthLong
            val total = if (code == 206) {
                conn.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull()
                    ?: (if (clen >= 0) existing + clen else -1L)
            } else clen
            var got = if (resumed) existing else 0L
            if (total > 0 && !hasSpace(total - got)) throw SpaceFail()
            upd(id) { it.copy(size = total, progress = if (total > 0) (got * 100 / total).toInt() else 0) }
            val out = res.openOutputStream(uri, if (resumed) "wa" else "wt") ?: throw IOException("no output")
            out.use { o ->
                conn.inputStream.use { inp ->
                    val buf = ByteArray(64 * 1024)
                    var lastT = SystemClock.elapsedRealtime()
                    var lastB = got
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = inp.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        got += n
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastT >= 1000) {
                            val sp = (got - lastB) * 1000 / (now - lastT)
                            lastT = now
                            lastB = got
                            publish(id, title, got, total, sp)
                        }
                    }
                    o.flush()
                }
            }
            return got
        } finally {
            conns.remove(id)
            conn.disconnect()
        }
    }

    private suspend fun publish(id: Long, title: String, got: Long, total: Long, sp: Long) {
        val pct = if (total > 0) (got * 100 / total).toInt() else 0
        var t = Formatter.formatFileSize(app, sp) + "/s"
        if (total > 0 && sp > 0) t += " • " + app.getString(R.string.eta_left, fmtEta((total - got) / sp))
        speeds[id] = t
        upd(id) { it.copy(progress = pct, size = total) }
        Notifs.progress(app, id, title, pct, total <= 0, t)
        tick.value = System.nanoTime()
    }

    private suspend fun finish(id: Long, title: String, uri: Uri, got: Long, mime: String) {
        val res = app.contentResolver
        val size = sizeOf(uri)
        val expected = get(id)?.size ?: -1L
        if (size <= 0 || size != got || (expected > 0 && size != expected)) {
            fail(id, Msg(R.string.err_corrupt), false, uri)
            return
        }
        val cv = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        res.update(uri, cv, null, null)
        var name = title
        runCatching {
            res.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) name = it.getString(0)
            }
        }
        upd(id) { it.copy(status = "COMPLETED", progress = 100, size = size, uri = uri.toString(), title = name) }
        events.tryEmit(Msg(R.string.done_fmt, name))
        Notifs.done(app, id, name, uri, mime)
        speeds.remove(id)
        tick.value = System.nanoTime()
    }

    private suspend fun fail(id: Long, m: Msg, keepPartial: Boolean, uri: Uri?) {
        if (!keepPartial && uri != null) Storage.delete(app, uri)
        upd(id) { it.copy(status = "FAILED", uri = if (keepPartial) it.uri else null) }
        events.tryEmit(m)
        val reason = if (m.arg.isEmpty()) app.getString(m.res) else app.getString(m.res, m.arg)
        Notifs.failed(app, id, get(id)?.title ?: "", reason)
        speeds.remove(id)
        tick.value = System.nanoTime()
    }
}

// ---------- Background download service ----------

class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DownloadEngine.init(applicationContext)
        scope.launch {
            DownloadEngine.active.collectLatest { n ->
                if (n == 0) {
                    delay(2000)
                    if (DownloadEngine.active.value == 0) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                } else {
                    Notifs.summaryUpdate(this@DownloadService, n)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(
            this, 1, Notifs.summary(this, DownloadEngine.active.value),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

// ---------- Notification action buttons (Pause / Resume / Cancel) ----------

class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        DownloadEngine.init(context)
        val id = intent.getLongExtra("id", -1L)
        if (id < 0) return
        when (intent.action) {
            "rg.PAUSE" -> DownloadEngine.pause(id)
            "rg.RESUME" -> DownloadEngine.resume(id)
            "rg.CANCEL" -> DownloadEngine.cancel(id)
        }
    }
}
