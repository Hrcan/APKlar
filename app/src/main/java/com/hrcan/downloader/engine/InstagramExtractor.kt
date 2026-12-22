package com.hrcan.downloader.engine

import com.hrcan.downloader.auth.InstagramAuthManager
import com.hrcan.downloader.log.AppLogger
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.math.BigInteger
import java.net.URLEncoder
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
        private const val GRAPHQL_POST_DOC_ID = "8845758582119845"
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 16; SM-S948B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        private val SHORTCODE_REGEX = Regex("""instagram\.com/(?:[^/]+/)?(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)""")
        private val STORY_REGEX = Regex("""instagram\.com/stories/([^/]+)/(\d+)""")
    }

    fun isPostOrCarouselUrl(url: String): Boolean {
        return url.contains("instagram.com/p/") ||
            url.contains("instagr.am/p/") ||
            url.contains("instagram.com/share/p/")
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

        // Only follow redirects for short/share links; never clobber an existing /p/ or /reel/ URL with /accounts/login
        val needsRedirectResolve = !SHORTCODE_REGEX.containsMatchIn(rawUrl) && !STORY_REGEX.containsMatchIn(rawUrl)
        val resolvedUrl = if (needsRedirectResolve) resolveRedirectUrl(rawUrl) else rawUrl
        AppLogger.i("IG", "Hedef URL: $resolvedUrl (Girişli: ${authManager.isLoggedIn()})")

        val mediaItems = mutableListOf<ExtractedMedia>()

        // 1) Check Story URL first
        val storyMatch = STORY_REGEX.find(resolvedUrl)
        if (storyMatch != null) {
            val storyId = storyMatch.groupValues[2]
            AppLogger.i("IG", "Hikaye algılandı, storyId=$storyId")
            if (authManager.isLoggedIn()) {
                mediaItems.addAll(fetchViaMediaInfoApi(storyId, resolvedUrl))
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

            // Layer 1: Authenticated www.instagram.com/api/v1/media/{mediaId}/info/
            if (authManager.isLoggedIn() && mediaId != null) {
                mediaItems.addAll(fetchViaMediaInfoApi(mediaId, "https://www.instagram.com/p/$shortcode/"))
            }

            // Layer 2: Instagram Web GraphQL query (works both logged-in and often logged-out)
            if (mediaItems.isEmpty()) {
                mediaItems.addAll(fetchViaGraphQl(shortcode))
            }

            // Layer 3: Legacy ?__a=1&__d=dis JSON endpoint with cookies
            if (mediaItems.isEmpty() && authManager.isLoggedIn()) {
                mediaItems.addAll(fetchViaLegacyJson(shortcode))
            }

            // Layer 4: Post HTML & Embed HTML fallback (og:video, og:image, embedded JSON)
            if (mediaItems.isEmpty()) {
                mediaItems.addAll(fetchViaEmbedAndPageHtml(shortcode))
            }
        }

        AppLogger.i("IG", "Bulunan toplam medya sayısı: ${mediaItems.size}")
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
            val reqBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .get()
            authManager.getRawCookieHeader()?.let { reqBuilder.header("Cookie", it) }

            client.newCall(reqBuilder.build()).execute().use { resp ->
                val finalUrl = resp.request.url.toString()
                if (finalUrl.contains("/accounts/login")) url else finalUrl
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

    private fun fetchViaMediaInfoApi(mediaId: String, referer: String): List<ExtractedMedia> {
        val cookieHeader = authManager.getRawCookieHeader() ?: return emptyList()
        val csrfToken = authManager.getCookieValue("csrftoken") ?: ""

        // Prefer www.instagram.com (same origin as WebView cookies), fallback to i.instagram.com
        val endpoints = listOf(
            "https://www.instagram.com/api/v1/media/$mediaId/info/",
            "https://i.instagram.com/api/v1/media/$mediaId/info/"
        )

        for (apiUrl in endpoints) {
            val request = Request.Builder()
                .url(apiUrl)
                .header("User-Agent", USER_AGENT)
                .header("Cookie", cookieHeader)
                .header("X-IG-App-ID", WEB_APP_ID)
                .header("X-ASBD-ID", "129477")
                .header("X-CSRFToken", csrfToken)
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Referer", referer)
                .header("Accept", "*/*")
                .build()

            val items = try {
                client.newCall(request).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    AppLogger.i("IG-API", "HTTP ${resp.code} ($apiUrl) len=${body.length}")
                    if (!resp.isSuccessful || !body.trimStart().startsWith("{")) {
                        emptyList()
                    } else {
                        parseMediaInfoJson(body)
                    }
                }
            } catch (e: Exception) {
                AppLogger.e("IG-API", "API hatası: ${e.message}", e)
                emptyList()
            }
            if (items.isNotEmpty()) return items
        }
        return emptyList()
    }

    private fun fetchViaGraphQl(shortcode: String): List<ExtractedMedia> {
        val variables = URLEncoder.encode("""{"shortcode":"$shortcode"}""", "UTF-8")
        val gqlUrl = "https://www.instagram.com/graphql/query/?doc_id=$GRAPHQL_POST_DOC_ID&variables=$variables"

        val reqBuilder = Request.Builder()
            .url(gqlUrl)
            .header("User-Agent", USER_AGENT)
            .header("X-IG-App-ID", WEB_APP_ID)
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Referer", "https://www.instagram.com/p/$shortcode/")
            .header("Accept", "*/*")

        authManager.getRawCookieHeader()?.let { reqBuilder.header("Cookie", it) }
        authManager.getCookieValue("csrftoken")?.let { reqBuilder.header("X-CSRFToken", it) }

        return try {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                AppLogger.i("IG-GQL", "HTTP ${resp.code} len=${body.length}")
                if (!resp.isSuccessful || !body.trimStart().startsWith("{")) return emptyList()
                parseGraphQlJson(body, shortcode)
            }
        } catch (e: Exception) {
            AppLogger.e("IG-GQL", "GraphQL hatası: ${e.message}", e)
            emptyList()
        }
    }

    private fun fetchViaLegacyJson(shortcode: String): List<ExtractedMedia> {
        val cookieHeader = authManager.getRawCookieHeader() ?: return emptyList()
        val url = "https://www.instagram.com/p/$shortcode/?__a=1&__d=dis"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Cookie", cookieHeader)
            .header("X-IG-App-ID", WEB_APP_ID)
            .header("Accept", "application/json")
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                AppLogger.i("IG-JSON", "HTTP ${resp.code} len=${body.length}")
                if (!resp.isSuccessful || !body.trimStart().startsWith("{")) return emptyList()
                val fromItems = parseMediaInfoJson(body)
                if (fromItems.isNotEmpty()) fromItems else parseGraphQlJson(body, shortcode)
            }
        } catch (e: Exception) {
            AppLogger.e("IG-JSON", "JSON hatası: ${e.message}", e)
            emptyList()
        }
    }

    private fun parseGraphQlJson(jsonStr: String, shortcode: String): List<ExtractedMedia> {
        val root = JSONObject(jsonStr)
        val data = root.optJSONObject("data")
        val media = data?.optJSONObject("xdt_shortcode_media")
            ?: root.optJSONObject("graphql")?.optJSONObject("shortcode_media")
            ?: return emptyList()

        val username = media.optJSONObject("owner")?.optString("username")?.takeIf { it.isNotBlank() } ?: "instagram"
        val title = "${username}_$shortcode"
        val result = mutableListOf<ExtractedMedia>()

        val edges = media.optJSONObject("edge_sidecar_to_children")?.optJSONArray("edges")
        if (edges != null && edges.length() > 0) {
            for (i in 0 until edges.length()) {
                val node = edges.getJSONObject(i).optJSONObject("node") ?: continue
                extractFromGraphQlNode(node, title)?.let { result.add(it) }
            }
        } else {
            extractFromGraphQlNode(media, title)?.let { result.add(it) }
        }
        return result
    }

    private fun extractFromGraphQlNode(node: JSONObject, title: String): ExtractedMedia? {
        val isVideo = node.optBoolean("is_video", false)
        val videoUrl = node.optString("video_url")
        if (isVideo && videoUrl.isNotBlank()) {
            return ExtractedMedia(url = videoUrl, isVideo = true, title = title)
        }
        val displayUrl = node.optString("display_url")
        if (displayUrl.isNotBlank()) {
            return ExtractedMedia(url = displayUrl, isVideo = false, title = title)
        }
        return null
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
            val bestUrl = pickLargestUrl(videos)
            if (bestUrl != null) {
                return ExtractedMedia(url = bestUrl, isVideo = true, title = title)
            }
        }

        val candidates = obj.optJSONObject("image_versions2")?.optJSONArray("candidates")
        if (candidates != null && candidates.length() > 0) {
            val bestUrl = pickLargestUrl(candidates)
            if (bestUrl != null) {
                return ExtractedMedia(url = bestUrl, isVideo = false, title = title)
            }
        }

        return null
    }

    private fun pickLargestUrl(arr: JSONArray): String? {
        var bestUrl: String? = null
        var bestArea = -1L
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            val url = item.optString("url")
            val area = item.optLong("width", 0L) * item.optLong("height", 0L)
            if (url.isNotBlank() && area >= bestArea) {
                bestArea = area
                bestUrl = url
            }
        }
        return bestUrl
    }

    private fun fetchViaEmbedAndPageHtml(shortcode: String): List<ExtractedMedia> {
        val urlsToTry = listOf(
            "https://www.instagram.com/p/$shortcode/embed/captioned/",
            "https://www.instagram.com/p/$shortcode/"
        )

        for (pageUrl in urlsToTry) {
            val reqBuilder = Request.Builder()
                .url(pageUrl)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml")

            authManager.getRawCookieHeader()?.let { reqBuilder.header("Cookie", it) }

            val found = try {
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    val html = resp.body?.string().orEmpty()
                    AppLogger.i("IG-HTML", "HTTP ${resp.code} ($pageUrl) len=${html.length}")
                    if (!resp.isSuccessful || html.isBlank()) return@use emptyList()
                    extractMediaFromHtml(html, "instagram_$shortcode")
                }
            } catch (e: Exception) {
                AppLogger.e("IG-HTML", "HTML çözümleme hatası: ${e.message}", e)
                emptyList()
            }
            if (found.isNotEmpty()) return found
        }
        return emptyList()
    }

    private fun extractMediaFromHtml(html: String, title: String): List<ExtractedMedia> {
        val found = mutableListOf<ExtractedMedia>()

        // 1) video_url in embedded JSON
        val videoRegex = Regex(""""video_url"\s*:\s*"(https?:[^"]+)"""")
        val videoMatches = videoRegex.findAll(html).map { unescapeJsonUrl(it.groupValues[1]) }.distinct().toList()
        if (videoMatches.isNotEmpty()) {
            videoMatches.forEach { found.add(ExtractedMedia(url = it, isVideo = true, title = title)) }
            return found
        }

        // 2) display_url in embedded JSON (often contains all carousel images)
        val imgRegex = Regex(""""display_url"\s*:\s*"(https?:[^"]+)"""")
        val imgMatches = imgRegex.findAll(html).map { unescapeJsonUrl(it.groupValues[1]) }.distinct().toList()
        if (imgMatches.isNotEmpty()) {
            imgMatches.forEach { found.add(ExtractedMedia(url = it, isVideo = false, title = title)) }
            return found
        }

        // 3) EmbeddedMediaImage in embed/captioned HTML
        val embedImgRegex = Regex("""class="EmbeddedMediaImage"[^>]*src="([^"]+)"""")
        embedImgRegex.find(html)?.let { match ->
            found.add(ExtractedMedia(url = match.groupValues[1].replace("&amp;", "&"), isVideo = false, title = title))
            return found
        }

        // 4) OpenGraph og:video / og:image meta tags
        val ogVideo = Regex("""<meta[^>]+property=["']og:video["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.replace("&amp;", "&")
        if (!ogVideo.isNullOrBlank()) {
            found.add(ExtractedMedia(url = ogVideo, isVideo = true, title = title))
            return found
        }

        val ogImage = Regex("""<meta[^>]+property=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.replace("&amp;", "&")
        if (!ogImage.isNullOrBlank() && !ogImage.contains("rsrc.php")) {
            found.add(ExtractedMedia(url = ogImage, isVideo = false, title = title))
        }

        return found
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
