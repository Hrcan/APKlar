package com.hrcan.downloader.engine

import com.hrcan.downloader.log.AppLogger
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Universal web media extractor:
 * 1) Directly downloads any image/video/audio URL (by Content-Type or extension).
 * 2) For general HTML webpages (blogs, news, Pinterest images, wallpaper sites, etc.),
 *    extracts og:video, <video>/<source>, <audio>, og:image, twitter:image, or primary <img>.
 */
class WebMediaExtractor {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 16; SM-S948B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        private val DIRECT_MEDIA_EXTENSIONS = setOf(
            "jpg", "jpeg", "png", "webp", "gif", "avif", "heic",
            "mp4", "webm", "mov", "mkv",
            "mp3", "m4a", "wav", "flac", "ogg", "opus", "aac"
        )
    }

    /**
     * Checks if the URL points directly to an image, video, or audio file and downloads it immediately.
     * Returns null if it's an HTML webpage (not a direct media file).
     */
    fun tryDirectMediaDownload(
        url: String,
        workDir: File,
        onProgress: (Float, String) -> Unit
    ): File? {
        val pathExt = runCatching {
            URI(url).path?.substringAfterLast('/')?.substringAfterLast('.', "")?.lowercase()
        }.getOrNull()

        val probeReq = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .head()
            .build()

        val contentType = runCatching {
            client.newCall(probeReq).execute().use { resp ->
                if (resp.isSuccessful) resp.header("Content-Type")?.lowercase()?.substringBefore(';')?.trim() else null
            }
        }.getOrNull()

        val isDirectByMime = contentType != null && (
            contentType.startsWith("image/") ||
                contentType.startsWith("video/") ||
                contentType.startsWith("audio/")
            )
        val isDirectByExt = pathExt != null && pathExt in DIRECT_MEDIA_EXTENSIONS

        if (!isDirectByMime && !isDirectByExt) {
            return null
        }

        AppLogger.i("WEB", "Doğrudan medya dosyası algılandı (MIME=${contentType ?: "?"}, ext=${pathExt ?: "?"})")
        onProgress(-1f, "Medya dosyası indiriliyor...")
        return downloadFile(url, contentType, workDir, "web_media") { frac ->
            onProgress(frac, "İndiriliyor... %${(frac * 100).toInt()}")
        }
    }

    /**
     * Fetches an HTML page and extracts embedded video, audio, or high-res image URLs.
     */
    fun extractAndDownloadFromWebpage(
        url: String,
        workDir: File,
        audioOnly: Boolean,
        onProgress: (Float, String) -> Unit
    ): List<File> {
        onProgress(-1f, "Web sayfasındaki medya taranıyor...")
        AppLogger.i("WEB", "HTML sayfası taranıyor: $url")

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .build()

        val (finalUrl, html, respContentType) = client.newCall(req).execute().use { resp ->
            val ct = resp.header("Content-Type")?.lowercase()?.substringBefore(';')?.trim() ?: ""
            if (!resp.isSuccessful) {
                throw IllegalStateException("Web sayfası açılamadı (HTTP ${resp.code})")
            }
            // In case HEAD was blocked but GET returned direct media
            if (ct.startsWith("image/") || ct.startsWith("video/") || ct.startsWith("audio/")) {
                val out = saveBodyToFile(resp, ct, workDir, buildBaseName(url)) { frac ->
                    onProgress(frac, "İndiriliyor... %${(frac * 100).toInt()}")
                }
                return listOfNotNull(out)
            }
            Triple(resp.request.url.toString(), resp.body?.string().orEmpty(), ct)
        }

        if (html.isBlank()) return emptyList()
        val baseHttpUrl = finalUrl.toHttpUrlOrNull()
        val baseTitle = extractPageTitle(html) ?: buildBaseName(finalUrl)

        val candidates = mutableListOf<String>()

        if (audioOnly) {
            candidates.addAll(findMatches(html, """<audio[^>]+src=["']([^"']+)["']"""))
            candidates.addAll(findMatches(html, """<source[^>]+src=["']([^"']+\.(?:mp3|m4a|ogg|wav|flac|aac)(?:\?[^"']*)?)["']"""))
        } else {
            // 1) Videos first
            candidates.addAll(findMetaContent(html, "og:video:secure_url"))
            candidates.addAll(findMetaContent(html, "og:video:url"))
            candidates.addAll(findMetaContent(html, "og:video"))
            candidates.addAll(findMetaContent(html, "twitter:player:stream"))
            candidates.addAll(findMatches(html, """<video[^>]+src=["']([^"']+)["']"""))
            candidates.addAll(findMatches(html, """<source[^>]+src=["']([^"']+\.(?:mp4|webm|mov)(?:\?[^"']*)?)["']"""))

            // 2) Audio if no video found
            if (candidates.isEmpty()) {
                candidates.addAll(findMatches(html, """<audio[^>]+src=["']([^"']+)["']"""))
                candidates.addAll(findMatches(html, """<source[^>]+src=["']([^"']+\.(?:mp3|m4a|ogg|wav|flac)(?:\?[^"']*)?)["']"""))
            }

            // 3) High-resolution Images (og:image, twitter:image, link image_src, or large <img>)
            if (candidates.isEmpty()) {
                candidates.addAll(findMetaContent(html, "og:image:secure_url"))
                candidates.addAll(findMetaContent(html, "og:image"))
                candidates.addAll(findMetaContent(html, "twitter:image"))
                candidates.addAll(findMatches(html, """<link[^>]+rel=["']image_src["'][^>]+href=["']([^"']+)["']"""))
            }
            if (candidates.isEmpty()) {
                val imgUrls = findMatches(html, """<img[^>]+src=["']([^"']+)["']""")
                    .filterNot { src ->
                        val l = src.lowercase()
                        l.startsWith("data:") || l.endsWith(".svg") || l.contains("favicon") ||
                            l.contains("logo") || l.contains("icon") || l.contains("sprite") ||
                            l.contains("avatar") || l.contains("1x1")
                    }
                    .take(5)
                candidates.addAll(imgUrls)
            }
        }

        val resolvedUrls = candidates
            .mapNotNull { raw ->
                val unescaped = raw.replace("&amp;", "&").trim()
                if (unescaped.startsWith("http://") || unescaped.startsWith("https://")) {
                    unescaped
                } else if (unescaped.startsWith("//")) {
                    "https:$unescaped"
                } else {
                    baseHttpUrl?.resolve(unescaped)?.toString()
                }
            }
            .distinct()
            .take(5)

        AppLogger.i("WEB", "Sayfada ${resolvedUrls.size} medya adayı bulundu ($respContentType)")
        if (resolvedUrls.isEmpty()) return emptyList()

        val downloaded = mutableListOf<File>()
        for ((index, mediaUrl) in resolvedUrls.withIndex()) {
            runCatching {
                val suffix = if (resolvedUrls.size > 1) "_${index + 1}" else ""
                val file = downloadFile(mediaUrl, null, workDir, "$baseTitle$suffix") { frac ->
                    val overall = (index + frac) / resolvedUrls.size.toFloat()
                    onProgress(overall, "Web medyası indiriliyor (${index + 1}/${resolvedUrls.size})...")
                }
                if (file != null && file.length() > 1024) {
                    downloaded.add(file)
                }
            }.onFailure { err ->
                AppLogger.w("WEB", "Aday indirilemedi ($mediaUrl): ${err.message}")
            }
            // If we got a primary og:video or og:image, stop after first valid primary media unless multiple <img> were gathered
            if (downloaded.isNotEmpty() && resolvedUrls.size <= 2) break
        }

        return downloaded
    }

    private fun downloadFile(
        url: String,
        knownMime: String?,
        workDir: File,
        baseName: String,
        onProgress: (Float) -> Unit
    ): File? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Dosya indirilemedi (HTTP ${resp.code})")
            val mime = resp.header("Content-Type")?.lowercase()?.substringBefore(';')?.trim() ?: knownMime ?: ""
            return saveBodyToFile(resp, mime, workDir, baseName, onProgress)
        }
    }

    private fun saveBodyToFile(
        resp: okhttp3.Response,
        mime: String,
        workDir: File,
        baseName: String,
        onProgress: (Float) -> Unit
    ): File? {
        val body = resp.body ?: return null
        val ext = guessExtension(resp.request.url.toString(), mime)
        val outFile = File(workDir, "${baseName.take(50)}.$ext")
        val total = body.contentLength()
        var copied = 0L

        body.byteStream().use { input ->
            outFile.outputStream().use { output ->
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
        AppLogger.i("WEB", "İndirildi: ${outFile.name} (${copied / 1024} KB, MIME=$mime)")
        return if (outFile.exists() && outFile.length() > 0) outFile else null
    }

    private fun guessExtension(url: String, mime: String): String {
        val fromMime = when {
            mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
            mime.contains("png") -> "png"
            mime.contains("webp") -> "webp"
            mime.contains("gif") -> "gif"
            mime.contains("avif") -> "avif"
            mime.contains("heic") -> "heic"
            mime.contains("mpeg") -> "mp3"
            mime.contains("audio/mp4") || mime.contains("aac") -> "m4a"
            mime.contains("ogg") || mime.contains("opus") -> "ogg"
            mime.contains("wav") -> "wav"
            mime.contains("flac") -> "flac"
            mime.contains("webm") -> "webm"
            mime.contains("quicktime") -> "mov"
            mime.contains("video/mp4") -> "mp4"
            else -> null
        }
        if (fromMime != null) return fromMime

        val pathExt = runCatching {
            URI(url).path?.substringAfterLast('/')?.substringAfterLast('.', "")?.lowercase()
        }.getOrNull()
        if (pathExt != null && pathExt in DIRECT_MEDIA_EXTENSIONS) return pathExt

        return when {
            mime.startsWith("image/") -> "jpg"
            mime.startsWith("audio/") -> "mp3"
            else -> "mp4"
        }
    }

    private fun findMetaContent(html: String, property: String): List<String> {
        val escaped = Regex.escape(property)
        val r1 = Regex("""<meta[^>]+(?:property|name)=["']$escaped["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val r2 = Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']$escaped["']""", RegexOption.IGNORE_CASE)
        return (r1.findAll(html) + r2.findAll(html)).map { it.groupValues[1] }.toList()
    }

    private fun findMatches(html: String, pattern: String): List<String> {
        return Regex(pattern, RegexOption.IGNORE_CASE).findAll(html).map { it.groupValues[1] }.toList()
    }

    private fun extractPageTitle(html: String): String? {
        val match = Regex("""<title[^>]*>([^<]+)</title>""", RegexOption.IGNORE_CASE).find(html)
        return match?.groupValues?.get(1)
            ?.trim()
            ?.replace(Regex("""[^\p{L}\p{N}_\-\s]"""), "")
            ?.replace(Regex("""\s+"""), "_")
            ?.take(40)
            ?.takeIf { it.isNotBlank() }
    }

    private fun buildBaseName(url: String): String {
        val host = runCatching { URI(url).host?.removePrefix("www.")?.substringBefore('.') }.getOrNull()
        return (host?.takeIf { it.isNotBlank() } ?: "web") + "_" + (System.currentTimeMillis() % 100000)
    }
}
