
suspend fun buildInfo(url: String): LinkInfo =
    withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()

        require(cleanUrl.isNotBlank()) {
            "Please enter a valid video URL"
        }

        val platform = platformOf(cleanUrl)

        // Social platform metadata and official save guidance.
        if (platform != null) {
            return@withContext socialInfo(cleanUrl, platform)
        }

        // Check whether the supplied URL is an actual media file.
        val media = runCatching {
            probeMedia(cleanUrl)
        }.getOrNull()

        if (media != null) {
            return@withContext directInfo(cleanUrl, media)
        }

        // Try publicly exposed video metadata on a webpage.
        return@withContext runCatching {
            genericInfo(cleanUrl)
        }.getOrElse {
            LinkInfo(
                url = cleanUrl,
                noteRes = R.string.note_nomedia,
                openUrl = cleanUrl
            )
        }
    }
