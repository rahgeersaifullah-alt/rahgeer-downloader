package com.rahgeer.downloader

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

data class Msg(@StringRes val res: Int, val arg: String = "")

data class LinkInfo(
    val url: String,
    val platform: String? = null,
    val title: String? = null,
    val author: String? = null,
    val thumb: Bitmap? = null,
    val durationMs: Long = 0,
    val mime: String? = null,
    val size: Long = 0,
    val mediaUrl: String? = null,
    val fileName: String? = null,
    @StringRes val noteRes: Int? = null,
    val openUrl: String? = null
)

private data class MediaMeta(val mime: String, val size: Long, val name: String)

class HttpErr(val code: Int) : IOException("HTTP $code")

private const val UA = "Mozilla/5.0 (Linux; Android 13) RAHGEERDownloader/1.0"

fun platformOf(url: String): String? {
    val h = Uri.parse(url).host?.lowercase() ?: return null
    return when {
        h.contains("youtube") || h.contains("youtu.be") -> "YouTube"
        h.contains("facebook") || h.contains("fb.watch") -> "Facebook"
        h.contains("instagram") -> "Instagram"
        h.contains("tiktok") -> "TikTok"
        h.contains("whatsapp") -> "WhatsApp"
        h.contains("pinterest") || h == "pin.it" -> "Pinterest"
        h == "x.com" || h.endsWith(".x.com") || h.contains("twitter.com") || h == "t.co" -> "X"
        else -> null
    }
}

@StringRes
fun noteResFor(p: String): Int = when (p) {
    "YouTube" -> R.string.note_youtube
    "TikTok" -> R.string.note_tiktok
    "Facebook", "Instagram" -> R.string.note_meta
    "WhatsApp" -> R.string.notice_whatsapp
    else -> R.string.note_xpin
}

fun fmtDur(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

private fun connect(url: String, method: String = "GET"): HttpURLConnection {
    val c = URL(url).openConnection() as HttpURLConnection
    c.requestMethod = method
    c.connectTimeout = 10000
    c.readTimeout = 12000
    c.instanceFollowRedirects = true
    c.setRequestProperty("User-Agent", UA)
    return c
}

private fun ctype(c: HttpURLConnection): String =
    (c.contentType ?: "").substringBefore(";").trim().lowercase()

private fun httpText(url: String, max: Int = 300_000): String? {
    val c = connect(url)
    return try {
        if (c.responseCode != 200) null
        else c.inputStream.use { s ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (total < max) {
                val n = s.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                total += n
            }
            out.toString("UTF-8")
        }
    } finally {
        c.disconnect()
    }
}

private fun fetchBitmap(url: String): Bitmap? {
    val c = connect(url)
    return try {
        if (c.responseCode != 200 || !ctype(c).startsWith("image/")) null
        else {
            val b = c.inputStream.use { it.readBytes() }
            if (b.size > 10_000_000) null else decodeSampled(b, 512)
        }
    } finally {
        c.disconnect()
    }
}

/** Real network check: returns media details when the link is a direct video/audio/image file, null otherwise. */
private fun probeMedia(url: String): MediaMeta? {
    var code = -1
    var mime = ""
    var len = -1L
    try {
        val c = connect(url, "HEAD")
        try {
            code = c.responseCode
            mime = ctype(c)
            len = c.contentLengthLong
        } finally {
            c.disconnect()
        }
    } catch (e: IOException) {
        code = -1
    }
    if (code !in 200..299 || mime.isEmpty()) {
        val c = connect(url, "GET")
        c.setRequestProperty("Range", "bytes=0-0")
        try {
            code = c.responseCode
            mime = ctype(c)
            val cr = c.getHeaderField("Content-Range")
            len = cr?.substringAfter('/')?.toLongOrNull() ?: c.contentLengthLong
        } finally {
            c.disconnect()
        }
    }
    if (code !in 200..299) throw HttpErr(code)
    val ext = MimeTypeMap.getFileExtensionFromUrl(url).lowercase()
    if (mime.isEmpty() || mime == "application/octet-stream" || mime == "binary/octet-stream") {
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { mime = it }
    }
    if (!(mime.startsWith("video/") || mime.startsWith("audio/") || mime.startsWith("image/"))) return null
    var name = Uri.parse(url).lastPathSegment ?: "media"
    name = URLDecoder.decode(name, "UTF-8").replace(Regex("[\\\\/:*?\"<>|]"), "_")
    if (!name.contains('.')) {
        val e = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"
        name = "$name.$e"
    }
    return MediaMeta(mime, len, name)
}

private fun socialInfo(url: String, p: String): LinkInfo {
    val ep = when (p) {
        "YouTube" -> "https://www.youtube.com/oembed?format=json&url="
        "TikTok" -> "https://www.tiktok.com/oembed?url="
        "X" -> "https://publish.twitter.com/oembed?url="
        "Pinterest" -> "https://www.pinterest.com/oembed.json?url="
        else -> null
    }
    var title: String? = null
    var author: String? = null
    var thumb: Bitmap? = null
    if (ep != null) {
        runCatching {
            val j = JSONObject(httpText(ep + URLEncoder.encode(url, "UTF-8")) ?: "{}")
            title = j.optString("title").ifBlank { null }
            author = j.optString("author_name").ifBlank { null }
            val t = j.optString("thumbnail_url")
            if (t.startsWith("https://")) thumb = fetchBitmap(t)
        }
    }
    if (p == "X" && title == null && author != null) title = "Post by $author"
    return LinkInfo(
        url, platform = p, title = title, author = author, thumb = thumb,
        noteRes = noteResFor(p), openUrl = if (p == "WhatsApp") null else url
    )
}

class MainVM(app: Application) : AndroidViewModel(app) {
    private val dao = AppDb.get(app).dao()
    private val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private val last = HashMap<Long, Pair<Long, Long>>()
    private val speedInfo = ConcurrentHashMap<Long, String>()

    val items: StateFlow<List<DownloadItem>> =
        dao.all().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val msg = MutableStateFlow<Msg?>(null)
    val busy = MutableStateFlow(false)
    val info = MutableStateFlow<LinkInfo?>(null)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                try { poll() } catch (_: Exception) {}
                delay(1000)
            }
        }
    }

    fun speedText(i: DownloadItem): String = speedInfo[i.dmId]?.let { " • $it" } ?: ""

    private fun clearStats(id: Long) {
        speedInfo.remove(id)
        last.remove(id)
    }

    private fun fmtEta(sec: Long): String {
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    private suspend fun poll() {
        val app = getApplication<Application>()
        val now = System.currentTimeMillis()
        for (i in dao.running()) {
            val c = dm.query(DownloadManager.Query().setFilterById(i.dmId))
            c.use {
                if (!it.moveToFirst()) {
                    dao.update(i.copy(status = "FAILED"))
                    clearStats(i.dmId)
                } else {
                    val st = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    val got = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    val tot = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    val reason = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                    val p = if (tot > 0) ((got * 100) / tot).toInt() else 0
                    when (st) {
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            val uri = dm.getUriForDownloadedFile(i.dmId)
                            val ok = uri != null && runCatching {
                                app.contentResolver.openFileDescriptor(uri, "r")?.use { fd -> fd.statSize > 0 }
                            }.getOrNull() == true
                            if (ok) {
                                dao.update(
                                    i.copy(
                                        status = "COMPLETED", progress = 100,
                                        size = maxOf(tot, got), uri = uri.toString()
                                    )
                                )
                                msg.value = Msg(R.string.done_fmt, i.title)
                            } else {
                                dao.update(i.copy(status = "FAILED"))
                                msg.value = Msg(R.string.err_dl_failed)
                            }
                            clearStats(i.dmId)
                        }
                        DownloadManager.STATUS_FAILED -> {
                            dao.update(i.copy(status = "FAILED"))
                            msg.value = if (reason == DownloadManager.ERROR_INSUFFICIENT_SPACE)
                                Msg(R.string.err_space) else Msg(R.string.err_dl_failed)
                            clearStats(i.dmId)
                        }
                        DownloadManager.STATUS_PAUSED -> {
                            speedInfo[i.dmId] = app.getString(R.string.waiting)
                            last.remove(i.dmId)
                            if (p != i.progress) dao.update(i.copy(progress = p, size = tot))
                        }
                        else -> {
                            val prev = last[i.dmId]
                            if (prev != null && now > prev.second) {
                                val sp = ((got - prev.first) * 1000) / (now - prev.second)
                                if (sp > 0) {
                                    var t = Formatter.formatFileSize(app, sp) + "/s"
                                    if (tot > 0) t += " • " + app.getString(R.string.eta_left, fmtEta((tot - got) / sp))
                                    speedInfo[i.dmId] = t
                                }
                            }
                            last[i.dmId] = got to now
                            if (p != i.progress || tot != i.size) dao.update(i.copy(progress = p, size = tot))
                        }
                    }
                }
            }
        }
    }

    // ---------- link analysis (thumbnail, title, formats) ----------

    private suspend fun directInfo(url: String, m: MediaMeta): LinkInfo {
        var thumb: Bitmap? = null
        var dur = 0L
        if (m.mime.startsWith("image/")) {
            thumb = runCatching { fetchBitmap(url) }.getOrNull()
        } else if (m.mime.startsWith("video/")) {
            val d = viewModelScope.async(Dispatchers.IO) {
                runCatching {
                    val r = MediaMetadataRetriever()
                    try {
                        r.setDataSource(url, HashMap<String, String>())
                        val du = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                        val f = r.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        Pair(du, f)
                    } finally {
                        r.release()
                    }
                }.getOrNull()
            }
            val res = withTimeoutOrNull(10000) { d.await() }
            if (res != null) {
                dur = res.first
                thumb = res.second
            }
        }
        return LinkInfo(
            url, title = m.name, thumb = thumb, durationMs = dur,
            mime = m.mime, size = m.size, mediaUrl = url, fileName = m.name
        )
    }

    private fun genericInfo(url: String): LinkInfo {
        val html = httpText(url) ?: return LinkInfo(url, noteRes = R.string.note_nomedia)
        fun meta(p: String): String? {
            val k = Regex.escape(p)
            val a = Regex("<meta[^>]+(?:property|name)=[\"']" + k + "[\"'][^>]*content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1)
            val b = Regex("<meta[^>]+content=[\"']([^\"']+)[\"'][^>]*(?:property|name)=[\"']" + k + "[\"']", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1)
            return (a ?: b)?.replace("&amp;", "&")
        }
        val title = meta("og:title")
        val vid = meta("og:video:secure_url") ?: meta("og:video:url") ?: meta("og:video")
        val thumb = meta("og:image")?.takeIf { it.startsWith("https://") }
            ?.let { runCatching { fetchBitmap(it) }.getOrNull() }
        if (vid != null && vid.startsWith("https://")) {
            val m = runCatching { probeMedia(vid) }.getOrNull()
            if (m != null && m.mime.startsWith("video/")) {
                return LinkInfo(
                    url, title = title, thumb = thumb, mime = m.mime, size = m.size,
                    mediaUrl = vid, fileName = m.name, noteRes = R.string.note_page_video
                )
            }
        }
        return LinkInfo(url, title = title, thumb = thumb, noteRes = R.string.note_nomedia)
    }

    private suspend fun buildInfo(url: String): LinkInfo {
        val p = platformOf(url)
        if (p != null) return socialInfo(url, p)
        val m = probeMedia(url)
        if (m != null) return directInfo(url, m)
        return genericInfo(url)
    }

    fun analyze(raw: String) {
        if (!raw.startsWith("https://")) {
            msg.value = Msg(if (raw.startsWith("http://")) R.string.err_https else R.string.err_invalid)
            return
        }
        viewModelScope.launch {
            busy.value = true
            info.value = null
            val r = withContext(Dispatchers.IO) { runCatching { buildInfo(raw) } }
            busy.value = false
            val v = r.getOrNull()
            if (v != null) info.value = v
            else {
                val e = r.exceptionOrNull()
                msg.value = if (e is HttpErr) Msg(R.string.err_server, e.code.toString()) else Msg(R.string.err_network)
            }
        }
    }

    // ---------- real downloads ----------

    fun download(i: LinkInfo) {
        val u = i.mediaUrl ?: return
        info.value = null
        viewModelScope.launch(Dispatchers.IO) {
            startEnqueue(u, MediaMeta(i.mime ?: "application/octet-stream", i.size, i.fileName ?: "media"))
        }
    }

    /** Direct-link download used by Retry. */
    fun startDownload(url: String) {
        if (!url.startsWith("https://")) {
            msg.value = Msg(if (url.startsWith("http://")) R.string.err_https else R.string.err_invalid)
            return
        }
        viewModelScope.launch {
            busy.value = true
            val r = withContext(Dispatchers.IO) { runCatching { probeMedia(url) } }
            busy.value = false
            if (r.isFailure) {
                val e = r.exceptionOrNull()
                msg.value = if (e is HttpErr) Msg(R.string.err_server, e.code.toString()) else Msg(R.string.err_network)
                return@launch
            }
            val m = r.getOrNull()
            if (m == null) { msg.value = Msg(R.string.err_not_media); return@launch }
            withContext(Dispatchers.IO) { startEnqueue(url, m) }
        }
    }

    private suspend fun startEnqueue(url: String, m: MediaMeta) {
        if (m.size > 0) {
            val st = StatFs(Environment.getExternalStorageDirectory().path)
            if (st.availableBytes < m.size + 10_000_000L) {
                msg.value = Msg(R.string.err_space)
                return
            }
        }
        enqueue(url, m.mime, uniqueName(m.name))
        msg.value = Msg(R.string.started)
    }

    private fun uniqueName(name: String): String {
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        val used = items.value.filter { it.status == "RUNNING" || it.status == "COMPLETED" }.map { it.title }.toSet()
        var n = name
        var k = 1
        while (n in used) {
            n = if (ext.isEmpty()) "$base ($k)" else "$base ($k).$ext"
            k++
        }
        return n
    }

    private suspend fun enqueue(url: String, mime: String, name: String) {
        val req = DownloadManager.Request(Uri.parse(url))
            .setTitle(name)
            .setMimeType(mime)
            .addRequestHeader("User-Agent", UA)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "RAHGEER/$name")
        val id = dm.enqueue(req)
        dao.insert(DownloadItem(dmId = id, title = name, url = url, mime = mime, status = "RUNNING"))
    }

    fun cancel(i: DownloadItem) = viewModelScope.launch(Dispatchers.IO) {
        runCatching { dm.remove(i.dmId) }
        clearStats(i.dmId)
        dao.update(i.copy(status = "CANCELED"))
    }

    fun retry(i: DownloadItem) {
        viewModelScope.launch(Dispatchers.IO) { dao.delete(i) }
        startDownload(i.url)
    }

    fun delete(i: DownloadItem) = viewModelScope.launch(Dispatchers.IO) {
        runCatching {
            if (i.dmId >= 0) dm.remove(i.dmId)
            else i.uri?.let { getApplication<Application>().contentResolver.delete(Uri.parse(it), null, null) }
        }
        dao.delete(i)
    }

    fun addSaved(name: String, uri: String, mime: String, size: Long = 0) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.insert(
                DownloadItem(
                    title = name, url = "", mime = mime, status = "COMPLETED",
                    progress = 100, uri = uri, size = size
                )
            )
        }
    }
}
