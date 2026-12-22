package com.hrcan.downloader.auth

import android.content.Context
import android.webkit.CookieManager
import java.io.File

class InstagramAuthManager(private val context: Context) {

    private val cookieFile: File
        get() = File(context.filesDir, "cookies_instagram.txt")

    fun getRawCookieHeader(): String? {
        val cm = CookieManager.getInstance()
        val cookies = cm.getCookie("https://www.instagram.com")
        return cookies?.takeIf { it.isNotBlank() }
    }

    fun isLoggedIn(): Boolean {
        val raw = getRawCookieHeader() ?: return false
        return raw.contains("sessionid=") && !raw.contains("sessionid=;") && !raw.endsWith("sessionid=")
    }

    fun getCookieValue(name: String): String? {
        val raw = getRawCookieHeader() ?: return null
        return raw.split(";")
            .map { it.trim() }
            .firstOrNull { it.startsWith("$name=") }
            ?.substringAfter("=")
            ?.takeIf { it.isNotBlank() }
    }

    fun getLoggedInUserId(): String? = getCookieValue("ds_user_id")

    /**
     * Exports WebView cookies for instagram.com to a Netscape cookies.txt file
     * so yt-dlp can authenticate private/restricted posts and stories.
     */
    fun exportNetscapeCookiesFile(): File? {
        val raw = getRawCookieHeader() ?: return null
        if (!isLoggedIn()) return null

        val expiry = (System.currentTimeMillis() / 1000L) + (365L * 24L * 3600L)
        val lines = buildString {
            appendLine("# Netscape HTTP Cookie File")
            appendLine("# Exported locally by Hrcan")
            raw.split(";").forEach { pair ->
                val trimmed = pair.trim()
                val idx = trimmed.indexOf('=')
                if (idx > 0) {
                    val key = trimmed.substring(0, idx).trim()
                    val value = trimmed.substring(idx + 1).trim()
                    if (key.isNotEmpty() && value.isNotEmpty()) {
                        appendLine(".instagram.com\tTRUE\t/\tTRUE\t$expiry\t$key\t$value")
                    }
                }
            }
        }
        cookieFile.writeText(lines)
        return cookieFile
    }

    fun clearSession() {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)
        cm.flush()
        if (cookieFile.exists()) {
            cookieFile.delete()
        }
    }
}
