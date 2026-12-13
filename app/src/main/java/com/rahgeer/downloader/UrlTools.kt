package com.rahgeer.downloader

import android.net.Uri

private val URL_RE = Regex("""(?i)\bhttps?://[^\s<>"']+""")
private val BARE_RE = Regex("""(?i)^((?:[a-z0-9-]+\.)+[a-z]{2,}(?:/\S*)?)$""")

/**
 * Pulls a real web link out of pasted or shared text.
 * Returns null when the text does not contain a valid link.
 */
fun extractUrl(text: String): String? {
    val t = text.trim()
    if (t.isEmpty()) return null
    var u: String = URL_RE.find(t)?.value
        ?: (if (t.none { it.isWhitespace() }) BARE_RE.find(t)?.groupValues?.get(1)?.let { "https://$it" } else null)
        ?: return null
    u = u.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}', '\u201d', '\u2019')
    if (u.startsWith("http://", ignoreCase = true)) u = "https://" + u.substring(7)
    val host = Uri.parse(u).host
    return if (host != null && host.contains('.')) u else null
}
