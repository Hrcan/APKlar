package com.hrcan.downloader.engine

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.hrcan.downloader.log.AppLogger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Headless WebView extractor that runs inside the real logged-in www.instagram.com origin.
 * Executes a genuine same-origin fetch('/api/v1/media/{mediaId}/info/') and falls back to
 * scraping high-resolution <img>/<video> elements from the rendered DOM.
 */
class InstagramWebViewExtractor(private val context: Context) {

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    suspend fun extract(
        pageUrl: String,
        mediaId: String?,
        shortcode: String
    ): List<ExtractedMedia> = withContext(Dispatchers.Main) {
        val resultDeferred = CompletableDeferred<List<ExtractedMedia>>()
        var webView: WebView? = null

        try {
            AppLogger.i("IG-WV", "Görünmez WebView çözücü başlatılıyor: $pageUrl")
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)

            val wv = WebView(context.applicationContext)
            webView = wv
            cookieManager.setAcceptThirdPartyCookies(wv, true)

            val defaultUa = WebSettings.getDefaultUserAgent(context)
            val cleanUa = defaultUa.replace("; wv", "").replace("Version/4.0 ", "")

            wv.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                userAgentString = cleanUa
            }

            wv.addJavascriptInterface(
                object {
                    @JavascriptInterface
                    fun onResult(jsonPayload: String) {
                        if (!resultDeferred.isCompleted) {
                            val parsed = parseBridgeResult(jsonPayload, shortcode)
                            AppLogger.i("IG-WV", "WebView çözücü ${parsed.size} medya döndürdü")
                            resultDeferred.complete(parsed)
                        }
                    }

                    @JavascriptInterface
                    fun onLog(msg: String) {
                        AppLogger.i("IG-WV", msg)
                    }
                },
                "HrcanBridge"
            )

            var scriptInjected = false
            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (scriptInjected || view == null) return
                    if (url != null && url.contains("/accounts/login")) {
                        AppLogger.w("IG-WV", "WebView login sayfasına yönlendirildi.")
                        if (!resultDeferred.isCompleted) resultDeferred.complete(emptyList())
                        return
                    }
                    scriptInjected = true
                    val safeMediaId = mediaId ?: ""
                    val js = buildExtractionJs(safeMediaId)
                    view.evaluateJavascript(js, null)
                }
            }

            wv.loadUrl(pageUrl)

            withTimeoutOrNull(18_000L) {
                resultDeferred.await()
            } ?: run {
                AppLogger.w("IG-WV", "WebView çözücü zaman aşımına uğradı.")
                emptyList()
            }
        } catch (e: Exception) {
            AppLogger.e("IG-WV", "WebView çözücü hatası: ${e.message}", e)
            emptyList()
        } finally {
            webView?.apply {
                stopLoading()
                removeJavascriptInterface("HrcanBridge")
                destroy()
            }
        }
    }

    private fun buildExtractionJs(mediaId: String): String {
        return """
            (async function() {
                function getCookie(name) {
                    var m = document.cookie.match(new RegExp('(?:^|; )' + name + '=([^;]*)'));
                    return m ? decodeURIComponent(m[1]) : '';
                }
                var out = { items: [] };
                try {
                    var mediaId = "$mediaId";
                    if (mediaId) {
                        var csrf = getCookie('csrftoken');
                        var resp = await fetch('/api/v1/media/' + mediaId + '/info/', {
                            credentials: 'include',
                            headers: {
                                'X-IG-App-ID': '936619743392459',
                                'X-ASBD-ID': '129477',
                                'X-CSRFToken': csrf,
                                'X-Requested-With': 'XMLHttpRequest'
                            }
                        });
                        HrcanBridge.onLog('Same-origin fetch HTTP ' + resp.status);
                        if (resp.ok) {
                            var text = await resp.text();
                            if (text && text.trim().startsWith('{')) {
                                var data = JSON.parse(text);
                                if (data.items && data.items.length > 0) {
                                    HrcanBridge.onResult(JSON.stringify({ apiJson: data }));
                                    return;
                                }
                            }
                        }
                    }
                } catch (err) {
                    HrcanBridge.onLog('fetch hata: ' + err);
                }

                // Fallback: wait briefly for React DOM to render images/videos, then scrape
                var attempts = 0;
                function scrapeDom() {
                    attempts++;
                    var found = [];
                    var seen = {};
                    document.querySelectorAll('video').forEach(function(v) {
                        var s = v.currentSrc || v.src || '';
                        if (s && s.startsWith('http') && !seen[s]) {
                            seen[s] = true;
                            found.push({ url: s, isVideo: true });
                        }
                    });
                    document.querySelectorAll('article img, main img, img').forEach(function(img) {
                        var s = img.currentSrc || img.src || '';
                        var w = img.naturalWidth || img.width || 0;
                        var h = img.naturalHeight || img.height || 0;
                        if (s && s.startsWith('http') && (s.indexOf('cdninstagram') !== -1 || s.indexOf('fbcdn') !== -1)) {
                            if (w >= 250 || h >= 250 || (w === 0 && s.indexOf('s150x150') === -1 && s.indexOf('s320x320') === -1)) {
                                if (!seen[s]) {
                                    seen[s] = true;
                                    found.push({ url: s, isVideo: false });
                                }
                            }
                        }
                    });
                    if (found.length > 0 || attempts >= 8) {
                        HrcanBridge.onLog('DOM tarama deneme=' + attempts + ' bulunan=' + found.length);
                        HrcanBridge.onResult(JSON.stringify({ domItems: found }));
                    } else {
                        setTimeout(scrapeDom, 700);
                    }
                }
                setTimeout(scrapeDom, 1000);
            })();
        """.trimIndent()
    }

    private fun parseBridgeResult(jsonPayload: String, shortcode: String): List<ExtractedMedia> {
        return try {
            val root = JSONObject(jsonPayload)
            val apiJson = root.optJSONObject("apiJson")
            if (apiJson != null) {
                return parseMediaInfoRoot(apiJson, shortcode)
            }
            val domItems = root.optJSONArray("domItems") ?: return emptyList()
            val result = mutableListOf<ExtractedMedia>()
            for (i in 0 until domItems.length()) {
                val obj = domItems.getJSONObject(i)
                val url = obj.optString("url")
                val isVideo = obj.optBoolean("isVideo", false)
                if (url.isNotBlank()) {
                    result.add(ExtractedMedia(url = url, isVideo = isVideo, title = "instagram_$shortcode"))
                }
            }
            result
        } catch (e: Exception) {
            AppLogger.e("IG-WV", "Bridge JSON parse hatası: ${e.message}")
            emptyList()
        }
    }

    private fun parseMediaInfoRoot(root: JSONObject, shortcode: String): List<ExtractedMedia> {
        val result = mutableListOf<ExtractedMedia>()
        val items = root.optJSONArray("items") ?: return emptyList()
        if (items.length() == 0) return emptyList()

        val item = items.getJSONObject(0)
        val username = item.optJSONObject("user")?.optString("username")?.takeIf { it.isNotBlank() } ?: "instagram"
        val title = "${username}_$shortcode"

        val carousel = item.optJSONArray("carousel_media")
        if (carousel != null && carousel.length() > 0) {
            for (i in 0 until carousel.length()) {
                extractBest(carousel.getJSONObject(i), title)?.let { result.add(it) }
            }
        } else {
            extractBest(item, title)?.let { result.add(it) }
        }
        return result
    }

    private fun extractBest(obj: JSONObject, title: String): ExtractedMedia? {
        val videos = obj.optJSONArray("video_versions")
        if (videos != null && videos.length() > 0) {
            pickLargest(videos)?.let { return ExtractedMedia(url = it, isVideo = true, title = title) }
        }
        val candidates = obj.optJSONObject("image_versions2")?.optJSONArray("candidates")
        if (candidates != null && candidates.length() > 0) {
            pickLargest(candidates)?.let { return ExtractedMedia(url = it, isVideo = false, title = title) }
        }
        return null
    }

    private fun pickLargest(arr: JSONArray): String? {
        var bestUrl: String? = null
        var bestArea = -1L
        for (i in 0 until arr.length()) {
            val c = arr.getJSONObject(i)
            val url = c.optString("url")
            val area = c.optLong("width", 0L) * c.optLong("height", 0L)
            if (url.isNotBlank() && area >= bestArea) {
                bestArea = area
                bestUrl = url
            }
        }
        return bestUrl
    }
}
