package com.rahgeer.downloader

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.annotation.StringRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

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

data class MediaMeta(val mime: String, val size: Long, val name: String)

class HttpErr(val code: Int) : IOException("HTTP $code")

const val UA = "Mozilla/5.0 (Linux; Android 13) RAHGEERDownloader/1.0"

// ---------- Platform detection ----------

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

// ---------- HTTP helpers ----------

fun connect(url: String, method: String = "GET"): HttpURLConnection {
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

/** Real network check: media details when the link is a direct video/audio/image file, null otherwise. */
fun probeMedia(url: String): MediaMeta? {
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

// ---------- Platform adapters (information only, no downloading of protected media) ----------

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

suspend fun directInfo(url: String, m: MediaMeta): LinkInfo {
    var thumb: Bitmap? = null
    var dur = 0L
    if (m.mime.startsWith("image/")) {
        thumb = runCatching { fetchBitmap(url) }.getOrNull()
    } else if (m.mime.startsWith("video/")) {
        val d = CoroutineScope(Dispatchers.IO).async {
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

suspend fun buildInfo(url: String): LinkInfo {
    val p = platformOf(url)
    if (p != null) return socialInfo(url, p)
    val m = probeMedia(url)
    if (m != null) return directInfo(url, m)
    return genericInfo(url)
}
