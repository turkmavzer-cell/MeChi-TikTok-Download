package com.mechi.tiktokdownload

import java.net.URI

enum class MediaKind {
    VIDEO_OR_AUDIO,
    FREE_IMAGE
}

data class ParsedMediaUrl(
    val url: String,
    val platformName: String,
    val kind: MediaKind
)

object TikTokUrlParser {
    private val URL_REGEX = Regex(
        pattern = """https?://[^\s]+""",
        option = RegexOption.IGNORE_CASE
    )
    private val DIRECT_IMAGE_EXT_REGEX = Regex("""\.(jpe?g|png|webp)$""", RegexOption.IGNORE_CASE)

    fun extractAllMediaUrls(input: String): List<ParsedMediaUrl> {
        val seen = LinkedHashSet<String>()
        val results = mutableListOf<ParsedMediaUrl>()
        for (match in URL_REGEX.findAll(input)) {
            val clean = match.value.trimEnd('.', ',', ';', ')', ']', '>', '"', '\'')
            if (seen.add(clean)) {
                results.add(classifyUrl(clean))
            }
        }
        return results
    }

    fun extractMediaUrl(input: String): ParsedMediaUrl? {
        return extractAllMediaUrls(input).lastOrNull()
    }

    fun isPlaylistUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("list=") || lower.contains("/playlist")
    }

    private fun classifyUrl(clean: String): ParsedMediaUrl {
        val uri = runCatching { URI(clean) }.getOrNull()
        val host = uri?.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: ""
        val path = uri?.path?.lowercase().orEmpty()

        val (platformName, kind) = when {
            host.endsWith("pixabay.com") && !path.contains("/videos/") -> "Pixabay" to MediaKind.FREE_IMAGE
            host.endsWith("unsplash.com") -> "Unsplash" to MediaKind.FREE_IMAGE
            host.endsWith("pexels.com") && !path.contains("/video/") -> "Pexels" to MediaKind.FREE_IMAGE
            DIRECT_IMAGE_EXT_REGEX.containsMatchIn(path) -> "Görsel" to MediaKind.FREE_IMAGE
            host.endsWith("tiktok.com") -> "TikTok" to MediaKind.VIDEO_OR_AUDIO
            host.endsWith("youtube.com") || host == "youtu.be" -> "YouTube" to MediaKind.VIDEO_OR_AUDIO
            host.endsWith("instagram.com") -> "Instagram" to MediaKind.VIDEO_OR_AUDIO
            host == "x.com" || host.endsWith(".x.com") || host.endsWith("twitter.com") -> "X (Twitter)" to MediaKind.VIDEO_OR_AUDIO
            host.endsWith("facebook.com") || host == "fb.watch" -> "Facebook" to MediaKind.VIDEO_OR_AUDIO
            host.endsWith("reddit.com") || host == "redd.it" -> "Reddit" to MediaKind.VIDEO_OR_AUDIO
            host.endsWith("pinterest.com") || host == "pin.it" -> "Pinterest" to MediaKind.VIDEO_OR_AUDIO
            host.endsWith("vimeo.com") -> "Vimeo" to MediaKind.VIDEO_OR_AUDIO
            host.endsWith("dailymotion.com") || host == "dai.ly" -> "Dailymotion" to MediaKind.VIDEO_OR_AUDIO
            host.endsWith("twitch.tv") -> "Twitch" to MediaKind.VIDEO_OR_AUDIO
            host.endsWith("soundcloud.com") -> "SoundCloud" to MediaKind.VIDEO_OR_AUDIO
            host.endsWith("threads.net") || host.endsWith("threads.com") -> "Threads" to MediaKind.VIDEO_OR_AUDIO
            else -> "Video / Medya" to MediaKind.VIDEO_OR_AUDIO
        }

        return ParsedMediaUrl(url = clean, platformName = platformName, kind = kind)
    }
}
