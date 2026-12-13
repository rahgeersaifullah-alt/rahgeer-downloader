
package com.rahgeer.downloader

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.annotation.StringRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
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
    "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36 RAHGEERDownloader/1.0"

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

    return if (h > 0) "%d:%02d:%02d".format(h, m, sec)
    else "%d:%02d".format(m, sec)
}

fun connect(url: String, method: String = "GET"): HttpURLConnection {
    val c = URL(url).openConnection() as HttpURLConnection

    c.requestMethod = method
    c.connectTimeout = 15000
    c.readTimeout = 20000
    c.instanceFollowRedirects = true
    c.setRequestProperty("User-Agent", UA)
    c.setRequestProperty("Accept", "*/*")
    c.setRequestProperty("Referer", "https://www.tiktok.com/")

    return c
}

private fun ctype(c: HttpURLConnection): String =
    (c.contentType ?: "").substringBefore(";").trim().lowercase()

private fun httpText(url: String, max: Int = 2_000_000): String? {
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
        ) null
        else {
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
            val range = c.getHeaderField("Content-Range")
            len = range?.substringAfter('/')?.toLongOrNull()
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
    name = runCatching {
        URLDecoder.decode(name, "UTF-8")
    }.getOrDefault(name)

    name = name.replace(
        Regex("[\\\\/:*?\"<>|]"), "_"
    )

    if (!name.contains('.')) {
        val extension = MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(mime) ?: "bin"
        name = "$name.$extension"
    }

    return MediaMeta(mime, len, name)
}

// ---------- TikTok public video resolver ----------

private fun decodeTikTokValue(value: String): String {
    var result = value
    result = result
        .replace("\\/", "/")
        .replace("\\u002F", "/")
        .replace("\\u002f", "/")
        .replace("\\u0026", "&")
        .replace("\\u0026amp;", "&")
        .replace("\\u003D", "=")
        .replace("\\u003d", "=")
        .replace("\\u003F", "?")
        .replace("\\u003f", "?")
        .replace("\\u0025", "%")
        .replace("\\u003A", ":")
        .replace("\\u003a", ":")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#38;", "&")
    return result
}

private fun extractTikTokVideoUrls(html: String): List<String> {

    val patterns = listOf(
        Regex(
            """["']playAddr["']\s*:\s*["']((?:\\.|[^"'])+)["']"""
        ),
        Regex(
            """["']downloadAddr["']\s*:\s*["']((?:\\.|[^"'])+)["']"""
        ),
        Regex(
            """["']play_addr["']\s*:\s*["']((?:\\.|[^"'])+)["']"""
        )
    )

    val results = mutableListOf<String>()
    for (pattern in patterns) {
        pattern.findAll(html).forEach { match ->

            val raw = match.groupValues[1]

            val decoded = runCatching {
                JSONObject("""{"value":"$raw"}""")
                    .optString("value")
            }.getOrElse {
                decodeTikTokValue(raw)
            }

            val clean = decodeTikTokValue(decoded)
            if (clean.startsWith("https://") &&
                (clean.contains("tiktokcdn") ||
                 clean.contains("byteoversea") ||
                 clean.contains("ibytedtos"))
            ) {
                results.add(clean)
            }
        }
    }

    return results.distinct()
}

private fun resolveTikTok(url: String): LinkInfo {

    val fallback = LinkInfo(
        url = url,
        platform = "TikTok",
        noteRes = R.string.note_tiktok,
        openUrl = url
    )
    val html = try {
        httpText(url) ?: return fallback
    } catch (_: Exception) {
        return fallback
    }

    val title = metaValue(html, "og:title")
    val image = metaValue(html, "og:image")

    val thumbnail = image?.let {
        runCatching {
            fetchBitmap(it)
        }.getOrNull()
    }

    val candidates = extractTikTokVideoUrls(html)

    for (videoUrl in candidates) {
        val media = try {
            probeMedia(videoUrl)
        } catch (_: Exception) {
            null
        }

        if (media != null && media.mime.startsWith("video/")) {
            return LinkInfo(
                url = url,
                platform = "TikTok",
                title = title ?: media.name,
                thumb = thumbnail,
                mime = media.mime,
                size = media.size,
                mediaUrl = videoUrl,
                fileName = media.name,
                noteRes = R.string.note_tiktok,
                openUrl = url
            )
        }
    }

    return fallback.copy(
        title = title,
        thumb = thumbnail
    )
}

// ---------- Page metadata ----------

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
    return patterns.firstNotNullOfOrNull {
        it.find(html)?.groupValues?.get(1)
    }?.replace("&amp;", "&")
}

private fun absoluteUrl(base: String, value: String?): String? {
    if (value.isNullOrBlank()) return null

    return try {
        URL(URL(base), value).toString()
    } catch (_: Exception) {
        null
    }
}

private fun genericInfo(url: String): LinkInfo {

    val html = httpText(url)
        ?: return LinkInfo(url, noteRes = R.string.note_nomedia)
    val title = metaValue(html, "og:title")
    val video = metaValue(html, "og:video:secure_url")
        ?: metaValue(html, "og:video:url")
        ?: metaValue(html, "og:video")

    val image = metaValue(html, "og:image")

    val thumbnail = absoluteUrl(url, image)?.let {
        runCatching { fetchBitmap(it) }.getOrNull()
    }

    val mediaUrl = absoluteUrl(url, video)

    if (mediaUrl != null) {
        val meta = runCatching {
            probeMedia(mediaUrl)
        }.getOrNull()
        if (meta != null && meta.mime.startsWith("video/")) {
            return LinkInfo(
                url = url,
                title = title ?: meta.name,
                thumb = thumbnail,
                mime = meta.mime,
                size = meta.size,
                mediaUrl = mediaUrl,
                fileName = meta.name,
                noteRes = R.string.note_page_video
            )
        }
    }
    return LinkInfo(
        url = url,
        title = title,
        thumb = thumbnail,
        noteRes = R.string.note_nomedia,
        openUrl = url
    )
}

// ---------- Social platform information ----------

private fun socialInfo(url: String, platform: String): LinkInfo {

    val endpoint = when (platform) {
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
    var thumbnail: Bitmap? = null

    if (endpoint != null) {
        runCatching {
            val json = JSONObject(
                httpText(
                    endpoint + URLEncoder.encode(url, "UTF-8")
                ) ?: "{}"
            )
            title = json.optString("title").ifBlank { null }
            author = json.optString("author_name").ifBlank { null }

            val image = json.optString("thumbnail_url")

            if (image.startsWith("https://")) {
                thumbnail = fetchBitmap(image)
            }
        }
    }
    return LinkInfo(
        url = url,
        platform = platform,
        title = title,
        author = author,
        thumb = thumbnail,
        noteRes = noteResFor(platform),
        openUrl = url
    )
}

// ---------- Direct media information ----------

suspend fun directInfo(
    url: String,
    meta: MediaMeta
): LinkInfo {

    var thumbnail: Bitmap? = null
    var duration = 0L
    if (meta.mime.startsWith("image/")) {
        thumbnail = runCatching {
            fetchBitmap(url)
        }.getOrNull()

    } else if (meta.mime.startsWith("video/")) {

        val task = CoroutineScope(Dispatchers.IO).async {

            runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(
                        url,
                        hashMapOf(
                            "User-Agent" to UA,
                            "Referer" to "https://www.tiktok.com/"
                        )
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
            thumbnail = result.second
        }
    }

    return LinkInfo(
        url = url,
        title = meta.name,
        thumb = thumbnail,
        durationMs = duration,
        mime = meta.mime,
        size = meta.size,
        mediaUrl = url,
        fileName = meta.name
    )
}

// ---------- Main resolver ----------

suspend fun buildInfo(url: String): LinkInfo {

    val platform = platformOf(url)

    // TikTok must be resolved before the generic social fallback.
    if (platform == "TikTok") {
        return withTimeoutOrNull(25000) {
            withContext(Dispatchers.IO) {
                resolveTikTok(url)
            }
        } ?: LinkInfo(
            url = url,
            platform = "TikTok",
            noteRes = R.string.note_tiktok,
            openUrl = url
        )
    }

    // Direct video, audio and image URLs.
    val direct = probeMedia(url)
    if (direct != null) {
        return directInfo(url, direct).copy(
            platform = platform
        )
    }

    // Public page video metadata.
    if (platform == null) {
        return genericInfo(url)
    }

    // Other social platforms.
    return socialInfo(url, platform)
}
