package com.mechi.tiktokdownload

enum class MediaPlatform(val displayName: String) {
    TIKTOK("TikTok"),
    YOUTUBE("YouTube"),
    INSTAGRAM("Instagram")
}

data class ParsedMediaUrl(
    val url: String,
    val platform: MediaPlatform
)

object TikTokUrlParser {
    private val TIKTOK_REGEX = Regex(
        pattern = """https?://([a-z0-9-]+\.)?tiktok\.com/[^\s]+""",
        option = RegexOption.IGNORE_CASE
    )
    private val YOUTUBE_REGEX = Regex(
        pattern = """https?://([a-z0-9-]+\.)?(youtube\.com|youtu\.be)/[^\s]+""",
        option = RegexOption.IGNORE_CASE
    )
    private val INSTAGRAM_REGEX = Regex(
        pattern = """https?://([a-z0-9-]+\.)?instagram\.com/[^\s]+""",
        option = RegexOption.IGNORE_CASE
    )

    fun extractMediaUrl(input: String): ParsedMediaUrl? {
        val candidates = listOf(
            MediaPlatform.TIKTOK to TIKTOK_REGEX,
            MediaPlatform.YOUTUBE to YOUTUBE_REGEX,
            MediaPlatform.INSTAGRAM to INSTAGRAM_REGEX
        )
        for ((platform, regex) in candidates) {
            val match = regex.find(input) ?: continue
            val clean = match.value.trimEnd('.', ',', ';', ')', ']', '>', '"', '\'')
            return ParsedMediaUrl(url = clean, platform = platform)
        }
        return null
    }
}
