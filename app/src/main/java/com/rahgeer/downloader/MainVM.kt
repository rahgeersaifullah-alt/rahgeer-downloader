package com.rahgeer.downloader

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainVM(app: Application) : AndroidViewModel(app) {
    private val dao = AppDb.get(app).dao()

    val items: StateFlow<List<DownloadItem>> =
        dao.all().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val msg = MutableStateFlow<Msg?>(null)
    val busy = MutableStateFlow(false)
    val info = MutableStateFlow<LinkInfo?>(null)
    val sharedUrl = MutableStateFlow<String?>(null)
    val inputUrl = MutableStateFlow("")

    init {
        DownloadEngine.init(app)
        viewModelScope.launch { DownloadEngine.events.collect { msg.value = it } }
    }

    fun speedText(i: DownloadItem): String = DownloadEngine.speeds[i.id]?.let { " • $it" } ?: ""

    /** Called when another app shares a link (Share sheet) or opens one: fills the field and checks it. */
    fun openShared(text: String) {
        inputUrl.value = text
        sharedUrl.value = text
        analyze(text)
    }

    /** Takes any pasted or shared text, extracts the real link, then checks it. */
    fun analyze(raw: String) {
        val url = extractUrl(raw)
        if (url == null) {
            msg.value = Msg(if (raw.isBlank()) R.string.err_empty else R.string.err_notlink)
            return
        }
        inputUrl.value = url
        viewModelScope.launch {
            busy.value = true
            info.value = null
            val r = withContext(Dispatchers.IO) { runCatching { buildInfo(url) } }
            busy.value = false
            val v = r.getOrNull()
            if (v != null) info.value = v
            else {
                val e = r.exceptionOrNull()
                msg.value = if (e is HttpErr) Msg(R.string.err_server, e.code.toString()) else Msg(R.string.err_network)
            }
        }
    }

    fun download(i: LinkInfo) {
        val u = i.mediaUrl ?: return
        info.value = null
        DownloadEngine.enqueue(u, i.mime ?: "application/octet-stream", i.fileName ?: "media", i.size)
        msg.value = Msg(R.string.started)
    }

    /** Direct-link download (used by the in-app browser). */
    fun startDownload(url: String) {
        if (!url.startsWith("https://")) {
            msg.value = Msg(if (url.startsWith("http://")) R.string.err_https else R.string.err_notlink)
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
            if (m == null) {
                msg.value = Msg(R.string.err_not_media)
                return@launch
            }
            DownloadEngine.enqueue(url, m.mime, m.name, m.size)
            msg.value = Msg(R.string.started)
        }
    }

    fun pause(i: DownloadItem) = DownloadEngine.pause(i.id)
    fun resume(i: DownloadItem) = DownloadEngine.resume(i.id)
    fun cancel(i: DownloadItem) = DownloadEngine.cancel(i.id)
    fun retry(i: DownloadItem) = DownloadEngine.resume(i.id)
    fun delete(i: DownloadItem) = DownloadEngine.delete(i)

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
