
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
        dao.all().stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            emptyList()
        )

    val msg = MutableStateFlow<Msg?>(null)
    val busy = MutableStateFlow(false)
    val info = MutableStateFlow<LinkInfo?>(null)
    val sharedUrl = MutableStateFlow<String?>(null)
    val inputUrl = MutableStateFlow("")

    init {
        DownloadEngine.init(app)

        viewModelScope.launch {
            DownloadEngine.events.collect {
                msg.value = it
            }
        }
    }

    fun speedText(i: DownloadItem): String =
        DownloadEngine.speeds[i.id]?.let {
            " • $it"
        } ?: ""

    // Receive links from other applications
    fun openShared(text: String) {
        inputUrl.value = text
        sharedUrl.value = text
        analyze(text)
    }

    // Analyze pasted or shared URLs
    fun analyze(raw: String) {

        val url = extractUrl(raw)

        if (url == null) {
            msg.value = Msg(
                if (raw.isBlank())
                    R.string.err_empty
                else
                    R.string.err_notlink
            )
            return
        }

        inputUrl.value = url

        viewModelScope.launch {
            busy.value = true
            info.value = null

            val result = withContext(Dispatchers.IO) {
                runCatching {
                    buildInfo(url)
                }
            }

            busy.value = false

            val link = result.getOrNull()

            if (link != null) {
                info.value = link

                if (link.mediaUrl == null) {
                    msg.value = Msg(R.string.err_not_media)
                }
            } else {
                val error = result.exceptionOrNull()

                msg.value = if (error is HttpErr) {
                    Msg(
                        R.string.err_server,
                        error.code.toString()
                    )
                } else {
                    Msg(R.string.err_network)
                }
            }
        }
    }

    // Start a download only when a real media URL exists
    fun download(i: LinkInfo) {

        val mediaUrl = i.mediaUrl

        if (mediaUrl.isNullOrBlank()) {
            msg.value = Msg(R.string.err_not_media)
            return
        }

        val mime = i.mime

        if (mime.isNullOrBlank() ||
            !(mime.startsWith("video/") ||
              mime.startsWith("audio/") ||
              mime.startsWith("image/"))
        ) {
            msg.value = Msg(R.string.err_not_media)
            return
        }

        val name = i.fileName
            ?.takeIf { it.isNotBlank() }
            ?: "RAHGEER_MEDIA"

        info.value = null

        DownloadEngine.enqueue(
            mediaUrl,
            mime,
            name,
            i.size
        )

        msg.value = Msg(R.string.started)
    }

    // Direct media download
    fun startDownload(url: String) {

        if (!url.startsWith("https://")) {
            msg.value = Msg(
                if (url.startsWith("http://"))
                    R.string.err_https
                else
                    R.string.err_notlink
            )
            return
        }

        viewModelScope.launch {

            busy.value = true

            val result = withContext(Dispatchers.IO) {
                runCatching {
                    probeMedia(url)
                }
            }

            busy.value = false

            if (result.isFailure) {

                val error = result.exceptionOrNull()

                msg.value = if (error is HttpErr) {
                    Msg(
                        R.string.err_server,
                        error.code.toString()
                    )
                } else {
                    Msg(R.string.err_network)
                }

                return@launch
            }

            val media = result.getOrNull()

            if (media == null) {
                msg.value = Msg(R.string.err_not_media)
                return@launch
            }

            DownloadEngine.enqueue(
                url,
                media.mime,
                media.name,
                media.size
            )

            msg.value = Msg(R.string.started)
        }
    }

    // Download controls
    fun pause(i: DownloadItem) =
        DownloadEngine.pause(i.id)

    fun resume(i: DownloadItem) =
        DownloadEngine.resume(i.id)

    fun cancel(i: DownloadItem) =
        DownloadEngine.cancel(i.id)

    fun retry(i: DownloadItem) =
        DownloadEngine.resume(i.id)

    fun delete(i: DownloadItem) =
        DownloadEngine.delete(i)

    // Add an already saved media item
    fun addSaved(
        name: String,
        uri: String,
        mime: String,
        size: Long = 0
    ) {

        viewModelScope.launch(Dispatchers.IO) {

            dao.insert(
                DownloadItem(
                    title = name,
                    url = "",
                    mime = mime,
                    status = "COMPLETED",
                    progress = 100,
                    uri = uri,
                    size = size
                )
            )
        }
    }
}
