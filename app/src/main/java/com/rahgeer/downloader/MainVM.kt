package com.rahgeer.downloader

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.webkit.MimeTypeMap
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

data class Msg(@StringRes val res: Int, val arg: String = "")

fun platformOf(url: String): String? {
    val h = Uri.parse(url).host?.lowercase() ?: return null
    return when {
        h.contains("youtube") || h.contains("youtu.be") -> "YouTube"
        h.contains("facebook") || h.contains("fb.watch") -> "Facebook"
        h.contains("instagram") -> "Instagram"
        h.contains("tiktok") -> "TikTok"
        h.contains("whatsapp") -> "WhatsApp"
        h == "x.com" || h.endsWith(".x.com") || h.contains("twitter.com") || h == "t.co" -> "X"
        else -> null
    }
}

class MainVM(app: Application) : AndroidViewModel(app) {
    private val dao = AppDb.get(app).dao()
    private val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    val items: StateFlow<List<DownloadItem>> =
        dao.all().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val msg = MutableStateFlow<Msg?>(null)
    val busy = MutableStateFlow(false)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                try { poll() } catch (_: Exception) {}
                delay(1000)
            }
        }
    }

    private suspend fun poll() {
        for (i in dao.running()) {
            val c = dm.query(DownloadManager.Query().setFilterById(i.dmId))
            c.use {
                if (!it.moveToFirst()) {
                    dao.update(i.copy(status = "FAILED"))
                } else {
                    val st = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    val got = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    val tot = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    val p = if (tot > 0) ((got * 100) / tot).toInt() else 0
                    when (st) {
                        DownloadManager.STATUS_SUCCESSFUL -> dao.update(
                            i.copy(
                                status = "COMPLETED", progress = 100,
                                size = maxOf(tot, got),
                                uri = dm.getUriForDownloadedFile(i.dmId)?.toString()
                            )
                        )
                        DownloadManager.STATUS_FAILED -> dao.update(i.copy(status = "FAILED"))
                        else -> if (p != i.progress) dao.update(i.copy(progress = p, size = tot))
                    }
                }
            }
        }
    }

    /** Returns (mime, fileName) when the link points to a direct media file, otherwise null. */
    private fun probe(url: String): Pair<String, String>? {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "HEAD"
            c.connectTimeout = 10000
            c.readTimeout = 10000
            c.instanceFollowRedirects = true
            val code = c.responseCode
            var mime = (c.contentType ?: "").substringBefore(";").trim().lowercase()
            val ext = MimeTypeMap.getFileExtensionFromUrl(url).lowercase()
            if (mime.isEmpty() || mime == "application/octet-stream" || code >= 400) {
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { mime = it }
            }
            if (!(mime.startsWith("video/") || mime.startsWith("audio/") || mime.startsWith("image/"))) return null
            var name = Uri.parse(url).lastPathSegment ?: "media"
            name = URLDecoder.decode(name, "UTF-8").replace(Regex("[\\\\/:*?\"<>|]"), "_")
            if (!name.contains('.')) {
                val e = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"
                name = "$name.$e"
            }
            return mime to name
        } finally {
            c.disconnect()
        }
    }

    fun startDownload(url: String) {
        if (!url.startsWith("https://")) {
            msg.value = Msg(if (url.startsWith("http://")) R.string.err_https else R.string.err_invalid)
            return
        }
        viewModelScope.launch {
            busy.value = true
            val r = withContext(Dispatchers.IO) { runCatching { probe(url) } }
            busy.value = false
            if (r.isFailure) { msg.value = Msg(R.string.err_network); return@launch }
            val p = r.getOrNull()
            if (p == null) { msg.value = Msg(R.string.err_not_media); return@launch }
            withContext(Dispatchers.IO) { enqueue(url, p.first, p.second) }
            msg.value = Msg(R.string.started)
        }
    }

    private suspend fun enqueue(url: String, mime: String, name: String) {
        val req = DownloadManager.Request(Uri.parse(url))
            .setTitle(name)
            .setMimeType(mime)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "RAHGEER/$name")
        val id = dm.enqueue(req)
        dao.insert(DownloadItem(dmId = id, title = name, url = url, mime = mime, status = "RUNNING"))
    }

    fun cancel(i: DownloadItem) = viewModelScope.launch(Dispatchers.IO) {
        runCatching { dm.remove(i.dmId) }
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
