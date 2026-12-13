suspend fun buildInfo(url: String): LinkInfo {
    val cleanUrl = url.trim()

    if (cleanUrl.isBlank()) {
        throw IllegalArgumentException("Video URL is empty")
    }

    val platform = platformOf(cleanUrl)

    // TikTok public video resolver
    if (platform == "TikTok") {
        return withTimeoutOrNull(30000L) {
            withContext(Dispatchers.IO) {
                resolveTikTok(cleanUrl)
            }
        } ?: LinkInfo(
            url = cleanUrl,
            platform = "TikTok",
            noteRes = R.string.note_tiktok,
            openUrl = cleanUrl
        )
    }

    // Check direct media URL safely
    val direct = withContext(Dispatchers.IO) {
        runCatching {
            probeMedia(cleanUrl)
        }.getOrNull()
    }

    if (direct != null) {
        return directInfo(cleanUrl, direct).copy(
            platform = platform
        )
    }

    // Generic public webpage
    if (platform == null) {
        return withContext(Dispatchers.IO) {
            runCatching {
                genericInfo(cleanUrl)
            }.getOrElse {
                LinkInfo(
                    url = cleanUrl,
                    noteRes = R.string.note_nomedia,
                    openUrl = cleanUrl
                )
            }
        }
    }

    // Social platform metadata
    return withContext(Dispatchers.IO) {
        runCatching {
            socialInfo(cleanUrl, platform)
        }.getOrElse {
            LinkInfo(
                url = cleanUrl,
                platform = platform,
                noteRes = noteResFor(platform),
                openUrl = cleanUrl
            )
        }
    }
}
