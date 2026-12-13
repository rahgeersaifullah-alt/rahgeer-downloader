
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

const val UA =
    "Mozilla/5.0 (Linux; Android 13) RAHGEERDownloader/1.0"

fun platformOf(url: String): String? {
    val h = Uri.parse(url).host?.lowercase() ?: return null

    return when {
        h.contains("youtube") || h.contains("youtu.be") -> "YouTube"
        h.contains("facebook") || h.contains("fb.watch") -> "Facebook"
        h.contains("instagram") -> "Instagram"
        h.contains("tiktok") -> "TikTok"
        h.contains("whatsapp") -> "WhatsApp"
        h.contains("pinterest") || h == "pin.it" -> "Pinterest"
        h == "x.com" || h.endsWith(".x.com") ||
                h.contains("twitter.com") || h == "t.co" -> "X"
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

    return if (h > 0)
        "%d:%02d:%02d".format(h, m, sec)
    else
        "%d:%02d".format(m, sec)
}

fun connect(url: String, method: String = "GET"): HttpURLConnection {
    val c = URL(url).openConnection() as HttpURLConnection

    c.requestMethod = method
    c.connectTimeout = 15000
    c.readTimeout = 20000
    c.instanceFollowRedirects = true
    c.setRequestProperty("User-Agent", UA)
    c.setRequestProperty("Accept", "*/*")

    return c
}

private fun ctype(c: HttpURLConnection): String =
    (c.contentType ?: "")
        .substringBefore(";")
        .trim()
        .lowercase()

private fun httpText(url: String, max: Int = 500_000): String? {
    val c = connect(url)

    return try {
        if (c.responseCode !in 200..299) {
            null
        } else {
            c.inputStream.use { s ->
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
        }
    } finally {
        c.disconnect()
    }
}

private fun fetchBitmap(url: String): Bitmap? {
    val c = connect(url)

    return try {
        if (c.responseCode != 200 ||
            !ctype(c).startsWith("image/")
        ) {
            null
        } else {
            val b = c.inputStream.use { it.readBytes() }

            if (b.size > 10_000_000) null
            else decodeSampled(b, 512)
        }
    } finally {
        c.disconnect()
    }
}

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
    } catch (_: IOException) {
        code = -1
    }

    if (code !in 200..299 || mime.isEmpty()) {
        val c = connect(url, "GET")
        c.setRequestProperty("Range", "bytes=0-0")

        try {
            code = c.responseCode
            mime = ctype(c)

            val cr = c.getHeaderField("Content-Range")
            len = cr?.substringAfter('/')?.toLongOrNull()
                ?: c.contentLengthLong
        } finally {
            c.disconnect()
        }
    }

    if (code !in 200..299) throw HttpErr(code)

    val ext = MimeTypeMap.getFileExtensionFromUrl(url).lowercase()

    if (mime.isEmpty() ||
        mime == "application/octet-stream" ||
        mime == "binary/octet-stream"
    ) {
        MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(ext)
            ?.let { mime = it }
    }

    if (!(mime.startsWith("video/") ||
                mime.startsWith("audio/") ||
                mime.startsWith("image/"))
    ) return null

    var name = Uri.parse(url).lastPathSegment ?: "media"

    name = URLDecoder.decode(name, "UTF-8")
        .replace(Regex("[\\\\/:*?\"<>|]"), "_")

    if (!name.contains('.')) {
        val e = MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(mime) ?: "bin"

        name = "$name.$e"
    }

    return MediaMeta(mime, len, name)
}

private fun decodeHtml(value: String): String {
    return value
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("\\/", "/")
}

private fun absoluteUrl(base: String, value: String?): String? {
    if (value.isNullOrBlank()) return null

    val clean = decodeHtml(value.trim())
        .replace("\\u0026", "&")

    if (clean.startsWith("data:") ||
        clean.startsWith("blob:") ||
        clean.startsWith("javascript:")
    ) return null

    return try {
        URL(URL(base), clean).toString()
    } catch (_: Exception) {
        null
    }
}

private fun metaValue(html: String, key: String): String? {
    val escaped = Regex.escape(key)

    val patterns = listOf(
        Regex(
            """<meta[^>]+(?:property|name)=["']$escaped["'][^>]*content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        ),
        Regex(
            """<meta[^>]+content=["']([^"']+)["'][^>]*(?:property|name)=["']$escaped["']""",
            RegexOption.IGNORE_CASE
        )
    )

    return patterns.firstNotNullOfOrNull { pattern ->
        pattern.find(html)?.groupValues?.get(1)
    }?.let { decodeHtml(it) }
}

private fun extractVideoCandidate(html: String): String? {

    val candidates = listOf(
        Regex(
            """<meta[^>]+(?:property|name)=["']og:video(?::secure_url|:url)?["'][^>]*content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        ),
        Regex(
            """<meta[^>]+content=["']([^"']+)["'][^>]*(?:property|name)=["']og:video(?::secure_url|:url)?["']""",
            RegexOption.IGNORE_CASE
        ),
        Regex(
            """<video[^>]+src=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        ),
        Regex(
            """<source[^>]+src=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        )
    )

    for (pattern in candidates) {
        val match = pattern.find(html)
        val value = match?.groupValues?.getOrNull(1)

        if (!value.isNullOrBlank()) {
            return value
        }
    }

    return null
}

private fun genericInfo(
    url: String,
    platform: String? = null
): LinkInfo {

    val html = httpText(url)
        ?: return LinkInfo(
            url,
            platform = platform,
            noteRes = if (platform != null)
                noteResFor(platform)
            else R.string.note_nomedia
        )

    val title = metaValue(html, "og:title")
        ?: metaValue(html, "twitter:title")

    val image = metaValue(html, "og:image")
        ?: metaValue(html, "twitter:image")

    val thumb = absoluteUrl(url, image)
        ?.let { runCatching { fetchBitmap(it) }.getOrNull() }

    val candidate = extractVideoCandidate(html)
    val videoUrl = absoluteUrl(url, candidate)

    if (videoUrl != null) {
        val media = runCatching {
            probeMedia(videoUrl)
        }.getOrNull()

        if (media != null && media.mime.startsWith("video/")) {
            return LinkInfo(
                url = url,
                platform = platform,
                title = title ?: media.name,
                thumb = thumb,
                mime = media.mime,
                size = media.size,
                mediaUrl = videoUrl,
                fileName = media.name,
                noteRes = if (platform != null)
                    noteResFor(platform)
                else R.string.note_page_video
            )
        }
    }

    return LinkInfo(
        url = url,
        platform = platform,
        title = title,
        thumb = thumb,
        noteRes = if (platform != null)
            noteResFor(platform)
        else R.string.note_nomedia,
        openUrl = url
    )
}

private fun socialInfo(url: String, p: String): LinkInfo {
    val ep = when (p) {
        "YouTube" ->
            "https://www.youtube.com/oembed?format=json&url="

        "TikTok" ->
            "https://www.tiktok.com/oembed?url="

        "X" ->
            "https://publish.twitter.com/oembed?url="

        "Pinterest" ->
            "https://www.pinterest.com/oembed.json?url="

        else -> null
    }

    var title: String? = null
    var author: String? = null
    var thumb: Bitmap? = null

    if (ep != null) {
        runCatching {
            val json = JSONObject(
                httpText(
                    ep + URLEncoder.encode(url, "UTF-8")
                ) ?: "{}"
            )

            title = json.optString("title")
                .ifBlank { null }

            author = json.optString("author_name")
                .ifBlank { null }

            val t = json.optString("thumbnail_url")

            if (t.startsWith("https://")) {
                thumb = fetchBitmap(t)
            }
        }
    }

    return LinkInfo(
        url = url,
        platform = p,
        title = title,
        author = author,
        thumb = thumb,
        noteRes = noteResFor(p),
        openUrl = url
    )
}

suspend fun directInfo(
    url: String,
    m: MediaMeta
): LinkInfo {

    var thumb: Bitmap? = null
    var duration = 0L

    if (m.mime.startsWith("image/")) {
        thumb = runCatching {
            fetchBitmap(url)
        }.getOrNull()

    } else if (m.mime.startsWith("video/")) {

        val task = CoroutineScope(Dispatchers.IO).async {
            runCatching {
                val retriever = MediaMetadataRetriever()

                try {
                    retriever.setDataSource(
                        url,
                        HashMap<String, String>()
                    )

                    val dur = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_DURATION
                    )?.toLongOrNull() ?: 0L

                    val frame = retriever.getFrameAtTime(
                        1_000_000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    )

                    Pair(dur, frame)
                } finally {
                    retriever.release()
                }
            }.getOrNull()
        }

        val result = withTimeoutOrNull(10000) {
            task.await()
        }

        if (result != null) {
            duration = result.first
            thumb = result.second
        }
    }

    return LinkInfo(
        url = url,
        title = m.name,
        thumb = thumb,
        durationMs = duration,
        mime = m.mime,
        size = m.size,
        mediaUrl = url,
        fileName = m.name
    )
}

suspend fun buildInfo(url: String): LinkInfo {

    val platform = platformOf(url)

    // Direct downloadable media link
    val direct = runCatching {
        probeMedia(url)
    }.getOrNull()

    if (direct != null) {
        return directInfo(url, direct).copy(
            platform = platform
        )
    }

    // Public webpage video metadata
    val page = genericInfo(url, platform)

    // A publicly accessible direct video URL was found
    if (page.mediaUrl != null) {
        return page
    }

    // Social platform information / preview
    if (platform != null) {
        val social = socialInfo(url, platform)

        return social.copy(
            title = page.title ?: social.title,
            thumb = page.thumb ?: social.thumb,
            mediaUrl = null,
            noteRes = noteResFor(platform),
            openUrl = url
        )
    }

    return page
}
