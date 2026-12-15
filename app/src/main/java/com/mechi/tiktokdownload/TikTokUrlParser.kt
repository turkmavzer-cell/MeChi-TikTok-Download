package com.mechi.tiktokdownload

object TikTokUrlParser {
    private val TIKTOK_REGEX = Regex(
        pattern = """https?://([a-z0-9-]+\.)?tiktok\.com/[^\s]+""",
        option = RegexOption.IGNORE_CASE
    )

    fun extractTikTokUrl(input: String): String? {
        val match = TIKTOK_REGEX.find(input) ?: return null
        return match.value.trimEnd('.', ',', ';', ')', ']', '>', '"', '\'')
    }
}
