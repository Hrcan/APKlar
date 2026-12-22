package com.hrcan.downloader.model

import androidx.compose.ui.graphics.Color

enum class Platform(
    val displayName: String,
    val folderName: String,
    val badgeColor: Color
) {
    INSTAGRAM("Instagram", "Instagram", Color(0xFFE1306C)),
    TIKTOK("TikTok", "TikTok", Color(0xFF00D2C3)),
    YOUTUBE("YouTube", "YouTube", Color(0xFFFF3B30)),
    X("X (Twitter)", "X", Color(0xFF94A3B8)),
    FACEBOOK("Facebook", "Facebook", Color(0xFF3B82F6)),
    REDDIT("Reddit", "Reddit", Color(0xFFFF6B35)),
    THREADS("Threads", "Threads", Color(0xFFA78BFA)),
    PINTEREST("Pinterest", "Pinterest", Color(0xFFE60023)),
    OTHER("Web", "Web", Color(0xFF10B981));

    companion object {
        private val URL_REGEX = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)

        fun extractFirstUrl(rawText: String?): String? {
            if (rawText.isNullOrBlank()) return null
            val match = URL_REGEX.find(rawText.trim()) ?: return null
            return match.value.trimEnd('.', ',', ')', ']', ';', '"', '\'')
        }

        fun detect(url: String): Platform {
            val lower = url.lowercase()
            return when {
                lower.contains("instagram.com") || lower.contains("instagr.am") -> INSTAGRAM
                lower.contains("tiktok.com") || lower.contains("vm.tiktok") || lower.contains("vt.tiktok") -> TIKTOK
                lower.contains("youtube.com") || lower.contains("youtu.be") -> YOUTUBE
                lower.contains("twitter.com") || lower.contains("x.com") || lower.contains("t.co/") -> X
                lower.contains("facebook.com") || lower.contains("fb.watch") || lower.contains("fb.com") -> FACEBOOK
                lower.contains("reddit.com") || lower.contains("redd.it") -> REDDIT
                lower.contains("threads.net") || lower.contains("threads.com") -> THREADS
                lower.contains("pinterest.com") || lower.contains("pin.it") -> PINTEREST
                else -> OTHER
            }
        }

        fun fromFolderName(name: String): Platform {
            return entries.firstOrNull {
                it.folderName.equals(name, ignoreCase = true) ||
                    it.name.equals(name, ignoreCase = true) ||
                    (name.equals("Diger", ignoreCase = true) && it == OTHER)
            } ?: OTHER
        }
    }
}
