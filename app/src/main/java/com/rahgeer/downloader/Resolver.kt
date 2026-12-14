
package com.rahgeer.downloader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.StringRes
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

data class Msg(
    @StringRes val res: Int,
    val arg: String = ""
)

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

data class MediaMeta(
    val mime: String,
    val size: Long,
    val name: String
)

class HttpErr(val code: Int) :
    java.io.IOException("HTTP $code")

const val UA =
    "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36 RAHGEER/1.0"

private fun httpConnection(
    url: String,
    method: String = "GET"
): HttpURLConnection {
    return (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = method
        connectTimeout = 15000
        readTimeout = 20000
        instanceFollowRedirects = true
        setRequestProperty("User-Agent", UA)
        setRequestProperty("Accept", "*/*")
    }
}

fun platformOf(url: String): String? {
    val host = Uri.parse(url).host
        ?.lowercase()
        ?.removePrefix("www.")
        ?: return null

    return when {
        host == "youtu.be" ||
            host.endsWith("youtube.com") -> "YouTube"

        host == "vt.tiktok.com" ||
            host == "vm.tiktok.com" ||
            host.endsWith("tiktok.com") -> "TikTok"

        host == "fb.watch" ||
            host.endsWith("facebook.com") ||
            host.endsWith("fb.com") -> "Facebook"

        host.endsWith("instagram.com") -> "Instagram"

        host == "x.com" ||
            host.endsWith("x.com") ||
            host.endsWith("twitter.com") -> "X"

        host == "pin.it" ||
            host.endsWith("pinterest.com") -> "Pinterest"

        else -> null
    }
}

@StringRes
fun noteResFor(platform: String): Int {
    return when (platform) {
        "YouTube" -> R.string.note_youtube
        "TikTok" -> R.string.note_tiktok
        "Facebook", "Instagram" -> R.string.note_meta
        else -> R.string.note_xpin
    }
}

fun fmtDur(ms: Long): String {
    val seconds = ms / 1000
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val remaining = seconds % 60

    return if (hours > 0) {
        "%d:%02d:%02d".format(
            hours, minutes, remaining
        )
    } else {
        "%d:%02d".format(minutes, remaining)
    }
}

private fun readPage(url: String): String? {
    val connection = httpConnection(url)

    return try {
        val code = connection.responseCode

        if (code !in 200..299) {
            return null
        }

        val contentType = connection.contentType
            ?.lowercase()
            ?: ""

        if (!contentType.contains("html")) {
            return null
        }

        connection.inputStream.bufferedReader()
            .use { reader ->
                reader.readText().take(2_000_000)
            }
    } finally {
        connection.disconnect()
    }
}

private fun fetchBitmap(url: String): Bitmap? {
    val connection = httpConnection(url)

    return try {
        if (connection.responseCode !in 200..299) {
            return null
        }

        val type = connection.contentType
            ?.substringBefore(";")
            ?.lowercase()
            ?: ""

        if (!type.startsWith("image/")) {
            return null
        }

        connection.inputStream.use {
            BitmapFactory.decodeStream(it)
        }
    } catch (_: Exception) {
        null
    } finally {
        connection.disconnect()
    }
}

private fun meta(
    html: String,
    key: String
): String? {
    val k = Regex.escape(key)

    val patterns = listOf(
        Regex(
            """<meta[^>]*(?:property|name)=["']$k["'][^>]*content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        ),
        Regex(
            """<meta[^>]*content=["']([^"']+)["'][^>]*(?:property|name)=["']$k["']""",
            RegexOption.IGNORE_CASE
        )
    )

    return patterns.firstNotNullOfOrNull {
        it.find(html)?.groupValues?.getOrNull(1)
    }?.replace("&amp;", "&")
}

private fun absoluteUrl(
    base: String,
    value: String?
): String? {
    if (value.isNullOrBlank()) return null

    return runCatching {
        URL(URL(base), value).toString()
    }.getOrNull()
}

private fun safeName(url: String, mime: String): String {
    var name = Uri.parse(url).lastPathSegment
        ?: "RAHGEER_MEDIA"

    name = runCatching {
        URLDecoder.decode(name, "UTF-8")
    }.getOrDefault(name)

    name = name.replace(
        Regex("""[\\/:*?"<>|]"""),
        "_"
    )

    if (!name.contains(".")) {
        val ext = when {
            mime.startsWith("video/") -> "mp4"
            mime.startsWith("audio/") -> "mp3"
            mime == "image/jpeg" -> "jpg"
            mime == "image/png" -> "png"
            mime == "image/webp" -> "webp"
            else -> "bin"
        }

        name += ".$ext"
    }

    return name
}

fun probeMedia(url: String): MediaMeta? {
    var mime = ""
    var size = -1L
    var code = -1

    val connection = httpConnection(url, "HEAD")

    try {
        code = connection.responseCode
        mime = connection.contentType
            ?.substringBefore(";")
            ?.trim()
            ?.lowercase()
            ?: ""

        size = connection.contentLengthLong
    } catch (_: Exception) {
        code = -1
    } finally {
        connection.disconnect()
    }

    // Some servers do not support HEAD.
    if (code !in 200..299 || mime.isBlank()) {
        val fallback = httpConnection(url)

        try {
            fallback.setRequestProperty(
                "Range",
                "bytes=0-0"
            )

            code = fallback.responseCode

            mime = fallback.contentType
                ?.substringBefore(";")
                ?.trim()
                ?.lowercase()
                ?: ""

            val range = fallback.getHeaderField(
                "Content-Range"
            )

            size = range
                ?.substringAfter("/")
                ?.toLongOrNull()
                ?: fallback.contentLengthLong

        } finally {
            fallback.disconnect()
        }
    }

    if (code !in 200..299) {
        throw HttpErr(code)
    }

    if (
        mime.contains("html") ||
        mime.startsWith("text/") ||
        mime.contains("json") ||
        mime.contains("xml")
    ) {
        return null
    }

    if (
        !mime.startsWith("video/") &&
        !mime.startsWith("audio/") &&
        !mime.startsWith("image/")
    ) {
        return null
    }

    return MediaMeta(
        mime = mime,
        size = size,
        name = safeName(url, mime)
    )
}

private fun genericInfo(url: String): LinkInfo {
    val html = readPage(url)
        ?: return LinkInfo(
            url = url,
            noteRes = R.string.note_nomedia,
            openUrl = url
        )

    val title = meta(html, "og:title")
    val imageUrl = absoluteUrl(
        url,
        meta(html, "og:image")
    )

    val thumb = imageUrl?.let {
        fetchBitmap(it)
    }

    val candidates = listOf(
        meta(html, "og:video:secure_url"),
        meta(html, "og:video:url"),
        meta(html, "og:video"),
        meta(html, "twitter:player:stream")
    )

    for (candidate in candidates) {
        val mediaUrl = absoluteUrl(url, candidate)
            ?: continue

        val media = runCatching {
            probeMedia(mediaUrl)
        }.getOrNull() ?: continue

        if (media.mime.startsWith("video/")) {
            return LinkInfo(
                url = url,
                title = title ?: media.name,
                thumb = thumb,
                mime = media.mime,
                size = media.size,
                mediaUrl = mediaUrl,
                fileName = media.name,
                noteRes = R.string.note_page_video,
                openUrl = url
            )
        }
    }

    return LinkInfo(
        url = url,
        title = title,
        thumb = thumb,
        noteRes = R.string.note_nomedia,
        openUrl = url
    )
}

private fun socialInfo(
    url: String,
    platform: String
): LinkInfo {

    var title: String? = null
    var author: String? = null
    var thumbnail: Bitmap? = null

    // TikTok oEmbed provides public metadata,
    // not a general-purpose MP4 download endpoint.
    val endpoint = when (platform) {
        "TikTok" ->
            "https://www.tiktok.com/oembed?url="

        "YouTube" ->
            "https://www.youtube.com/oembed?format=json&url="

        "X" ->
            "https://publish.twitter.com/oembed?url="

        "Pinterest" ->
            "https://www.pinterest.com/oembed.json?url="

        else -> null
    }

    if (endpoint != null) {
        runCatching {
            val requestUrl = endpoint +
                URLEncoder.encode(url, "UTF-8")

            val response = readJson(requestUrl)
                ?: return@runCatching

            title = response.optString("title")
                .takeIf { it.isNotBlank() }

            author = response.optString("author_name")
                .takeIf { it.isNotBlank() }

            val image = response.optString(
                "thumbnail_url"
            )

            if (image.startsWith("https://")) {
                thumbnail = fetchBitmap(image)
            }
        }
    }

    val note = noteResFor(platform)

    return LinkInfo(
        url = url,
        platform = platform,
        title = title,
        author = author,
        thumb = thumbnail,
        mediaUrl = null,
        noteRes = note,
        openUrl = url
    )
}

private fun readJson(url: String): JSONObject? {
    val connection = httpConnection(url)

    return try {
        if (connection.responseCode !in 200..299) {
            return null
        }

        JSONObject(
            connection.inputStream.bufferedReader()
                .use { it.readText().take(1_000_000) }
        )
    } finally {
        connection.disconnect()
    }
}

suspend fun directInfo(
    url: String,
    media: MediaMeta
): LinkInfo {
    return LinkInfo(
        url = url,
        title = media.name,
        mime = media.mime,
        size = media.size,
        mediaUrl = url,
        fileName = media.name,
        noteRes = null,
        openUrl = url
    )
}

suspend fun buildInfo(url: String): LinkInfo {
    val cleanUrl = url.trim()

    require(cleanUrl.isNotBlank()) {
        "Please enter a valid URL"
    }

    // Direct MP4 / MP3 / image URLs are checked first.
    val direct = runCatching {
        probeMedia(cleanUrl)
    }.getOrNull()

    if (direct != null) {
        return directInfo(cleanUrl, direct).copy(
            platform = platformOf(cleanUrl)
        )
    }

    val platform = platformOf(cleanUrl)

    // Social platform pages show their official save guidance.
    if (platform != null) {
        return socialInfo(cleanUrl, platform)
    }

    // Public webpage metadata can expose a real media URL.
    return genericInfo(cleanUrl)
}
