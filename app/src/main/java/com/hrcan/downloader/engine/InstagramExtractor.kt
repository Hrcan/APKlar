package com.hrcan.downloader.engine

import com.hrcan.downloader.auth.InstagramAuthManager
import com.hrcan.downloader.log.AppLogger
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.math.BigInteger
import java.util.concurrent.TimeUnit

data class ExtractedMedia(
    val url: String,
    val isVideo: Boolean,
    val title: String
)

class InstagramExtractor(
    private val authManager: InstagramAuthManager
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    companion object {
        private const val IG_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        private const val WEB_APP_ID = "936619743392459"
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 16; SM-S948B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        private val SHORTCODE_REGEX = Regex("""instagram\.com/(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)""")
        private val STORY_REGEX = Regex("""instagram\.com/stories/([^/]+)/(\d+)""")
    }

    fun isPostOrCarouselUrl(url: String): Boolean {
        return url.contains("instagram.com/p/") || url.contains("instagr.am/p/")
    }

    fun isStoryUrl(url: String): Boolean {
        return STORY_REGEX.containsMatchIn(url)
    }

    fun resolveAndDownload(
        rawUrl: String,
        workDir: File,
        onStatus: (String, Float) -> Unit
    ): List<File> {
        onStatus("Instagram bağlantısı çözümleniyor...", -1f)
        val resolvedUrl = resolveRedirectUrl(rawUrl)
        AppLogger.i("IG", "Çözümlenen URL: $resolvedUrl (Girişli: ${authManager.isLoggedIn()})")

        val mediaItems = mutableListOf<ExtractedMedia>()

        // 1) Check Story URL first
        val storyMatch = STORY_REGEX.find(resolvedUrl)
        if (storyMatch != null) {
            val storyId = storyMatch.groupValues[2]
            AppLogger.i("IG", "Hikaye algılandı, storyId=$storyId")
            if (authManager.isLoggedIn()) {
                mediaItems.addAll(fetchViaPrivateMediaInfo(storyId))
            } else {
                AppLogger.w("IG", "Hikaye indirmek için Instagram girişi gerekli.")
            }
        }

        // 2) Check Post / Reel / TV shortcode
        val codeMatch = SHORTCODE_REGEX.find(resolvedUrl)
        if (mediaItems.isEmpty() && codeMatch != null) {
            val shortcode = codeMatch.groupValues[1]
            val mediaId = shortcodeToMediaId(shortcode)
            AppLogger.i("IG", "Shortcode=$shortcode -> mediaId=$mediaId")

            if (authManager.isLoggedIn() && mediaId != null) {
                mediaItems.addAll(fetchViaPrivateMediaInfo(mediaId))
            }

            if (mediaItems.isEmpty()) {
                mediaItems.addAll(fetchViaEmbedPage(shortcode))
            }
        }

        AppLogger.i("IG", "Bulunan medya sayısı: ${mediaItems.size}")
        if (mediaItems.isEmpty()) return emptyList()

        val downloaded = mutableListOf<File>()
        mediaItems.forEachIndexed { index, item ->
            val ext = if (item.isVideo) "mp4" else "jpg"
            val suffix = if (mediaItems.size > 1) "_${index + 1}" else ""
            val outFile = File(workDir, "${item.title}$suffix.$ext")
            onStatus(
                if (mediaItems.size > 1) "İndiriliyor (${index + 1}/${mediaItems.size})..." else "İndiriliyor...",
                index.toFloat() / mediaItems.size.toFloat()
            )
            downloadDirect(item.url, outFile) { fileFraction ->
                val overall = (index + fileFraction) / mediaItems.size.toFloat()
                onStatus(
                    if (mediaItems.size > 1) "İndiriliyor (${index + 1}/${mediaItems.size})..." else "İndiriliyor...",
                    overall
                )
            }
            if (outFile.exists() && outFile.length() > 0) {
                downloaded.add(outFile)
            }
        }
        return downloaded
    }

    private fun resolveRedirectUrl(url: String): String {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                resp.request.url.toString()
            }
        } catch (e: Exception) {
            AppLogger.w("IG", "Yönlendirme çözülemedi: ${e.message}")
            url
        }
    }

    private fun shortcodeToMediaId(shortcode: String): String? {
        return try {
            var id = BigInteger.ZERO
            val base = BigInteger.valueOf(64)
            for (ch in shortcode) {
                val idx = IG_ALPHABET.indexOf(ch)
                if (idx < 0) return null
                id = id.multiply(base).add(BigInteger.valueOf(idx.toLong()))
            }
            id.toString()
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchViaPrivateMediaInfo(mediaId: String): List<ExtractedMedia> {
        val cookieHeader = authManager.getRawCookieHeader() ?: return emptyList()
        val csrfToken = authManager.getCookieValue("csrftoken") ?: ""
        val apiUrl = "https://i.instagram.com/api/v1/media/$mediaId/info/"

        val request = Request.Builder()
            .url(apiUrl)
            .header("User-Agent", USER_AGENT)
            .header("Cookie", cookieHeader)
            .header("X-IG-App-ID", WEB_APP_ID)
            .header("X-CSRFToken", csrfToken)
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Accept", "application/json")
            .build()

        return try {
            client.newCall(request).execute().use { resp ->
                AppLogger.i("IG-API", "HTTP ${resp.code} ($apiUrl)")
                if (!resp.isSuccessful) return emptyList()
                val body = resp.body?.string() ?: return emptyList()
                parseMediaInfoJson(body)
            }
        } catch (e: Exception) {
            AppLogger.e("IG-API", "API hatası: ${e.message}", e)
            emptyList()
        }
    }

    private fun parseMediaInfoJson(jsonStr: String): List<ExtractedMedia> {
        val result = mutableListOf<ExtractedMedia>()
        val root = JSONObject(jsonStr)
        val items = root.optJSONArray("items") ?: return emptyList()
        if (items.length() == 0) return emptyList()

        val item = items.getJSONObject(0)
        val username = item.optJSONObject("user")?.optString("username")?.takeIf { it.isNotBlank() } ?: "instagram"
        val code = item.optString("code").takeIf { it.isNotBlank() } ?: item.optString("pk", "media")
        val title = "${username}_$code"

        val carousel = item.optJSONArray("carousel_media")
        if (carousel != null && carousel.length() > 0) {
            for (i in 0 until carousel.length()) {
                val child = carousel.getJSONObject(i)
                extractBestFromMediaObject(child, title)?.let { result.add(it) }
            }
        } else {
            extractBestFromMediaObject(item, title)?.let { result.add(it) }
        }
        return result
    }

    private fun extractBestFromMediaObject(obj: JSONObject, title: String): ExtractedMedia? {
        val videos = obj.optJSONArray("video_versions")
        if (videos != null && videos.length() > 0) {
            var bestUrl: String? = null
            var bestArea = -1L
            for (i in 0 until videos.length()) {
                val v = videos.getJSONObject(i)
                val url = v.optString("url")
                val area = v.optLong("width", 0L) * v.optLong("height", 0L)
                if (url.isNotBlank() && area >= bestArea) {
                    bestArea = area
                    bestUrl = url
                }
            }
            if (bestUrl != null) {
                return ExtractedMedia(url = bestUrl, isVideo = true, title = title)
            }
        }

        val candidates = obj.optJSONObject("image_versions2")?.optJSONArray("candidates")
        if (candidates != null && candidates.length() > 0) {
            var bestUrl: String? = null
            var bestArea = -1L
            for (i in 0 until candidates.length()) {
                val c = candidates.getJSONObject(i)
                val url = c.optString("url")
                val area = c.optLong("width", 0L) * c.optLong("height", 0L)
                if (url.isNotBlank() && area >= bestArea) {
                    bestArea = area
                    bestUrl = url
                }
            }
            if (bestUrl != null) {
                return ExtractedMedia(url = bestUrl, isVideo = false, title = title)
            }
        }

        return null
    }

    private fun fetchViaEmbedPage(shortcode: String): List<ExtractedMedia> {
        val embedUrl = "https://www.instagram.com/p/$shortcode/embed/captioned/"
        val reqBuilder = Request.Builder()
            .url(embedUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml")

        authManager.getRawCookieHeader()?.let { reqBuilder.header("Cookie", it) }

        return try {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                AppLogger.i("IG-EMBED", "HTTP ${resp.code} ($embedUrl)")
                if (!resp.isSuccessful) return emptyList()
                val html = resp.body?.string() ?: return emptyList()
                val found = mutableListOf<ExtractedMedia>()
                val title = "instagram_$shortcode"

                val videoRegex = Regex(""""video_url"\s*:\s*"(https?:[^"]+)"""")
                val videoMatches = videoRegex.findAll(html).map { unescapeJsonUrl(it.groupValues[1]) }.distinct().toList()
                if (videoMatches.isNotEmpty()) {
                    videoMatches.forEach { url ->
                        found.add(ExtractedMedia(url = url, isVideo = true, title = title))
                    }
                    return found
                }

                val imgRegex = Regex(""""display_url"\s*:\s*"(https?:[^"]+)"""")
                val imgMatches = imgRegex.findAll(html).map { unescapeJsonUrl(it.groupValues[1]) }.distinct().toList()
                if (imgMatches.isNotEmpty()) {
                    imgMatches.forEach { url ->
                        found.add(ExtractedMedia(url = url, isVideo = false, title = title))
                    }
                    return found
                }

                val embedImgRegex = Regex("""class="EmbeddedMediaImage"[^>]*src="([^"]+)"""")
                embedImgRegex.find(html)?.let { match ->
                    val url = match.groupValues[1].replace("&amp;", "&")
                    found.add(ExtractedMedia(url = url, isVideo = false, title = title))
                }

                found
            }
        } catch (e: Exception) {
            AppLogger.e("IG-EMBED", "Embed çözümleme hatası: ${e.message}", e)
            emptyList()
        }
    }

    private fun unescapeJsonUrl(raw: String): String {
        return raw
            .replace("\\u0026", "&")
            .replace("\\/", "/")
            .replace("&amp;", "&")
    }

    private fun downloadDirect(url: String, target: File, onProgress: (Float) -> Unit) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Medya indirilemedi (HTTP ${resp.code})")
            val body = resp.body ?: throw IllegalStateException("Boş medya yanıtı")
            val total = body.contentLength()
            var copied = 0L
            body.byteStream().use { input ->
                target.outputStream().use { output ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        output.write(buf, 0, read)
                        copied += read
                        if (total > 0) {
                            onProgress((copied.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            AppLogger.i("IG", "Dosya indirildi: ${target.name} (${copied / 1024} KB)")
        }
    }
}
