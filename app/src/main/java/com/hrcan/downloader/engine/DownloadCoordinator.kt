package com.hrcan.downloader.engine

import android.content.Context
import com.hrcan.downloader.auth.InstagramAuthManager
import com.hrcan.downloader.log.AppLogger
import com.hrcan.downloader.model.DownloadItem
import com.hrcan.downloader.model.DownloadMode
import com.hrcan.downloader.model.Platform
import com.hrcan.downloader.storage.DownloadHistoryStore
import com.hrcan.downloader.storage.MediaStorePublisher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class DownloadCoordinator(
    private val context: Context,
    val authManager: InstagramAuthManager,
    val ytDlpEngine: YtDlpEngine,
    val historyStore: DownloadHistoryStore
) {
    private val instagramExtractor = InstagramExtractor(authManager)

    suspend fun downloadUrl(
        rawUrl: String,
        mode: DownloadMode,
        processId: String,
        onProgress: (Float, String) -> Unit
    ): List<DownloadItem> = withContext(Dispatchers.IO) {
        val cleanUrl = Platform.extractFirstUrl(rawUrl)
            ?: throw IllegalArgumentException("Geçerli bir bağlantı bulunamadı.")

        val platform = Platform.detect(cleanUrl)
        AppLogger.i("INDIR", "Başladı: $cleanUrl | Platform=${platform.displayName} | Mod=${mode.name}")
        val workDir = File(context.cacheDir, "work/$processId").apply { mkdirs() }

        try {
            val downloadedFiles = mutableListOf<File>()
            val cookiesFile = if (platform == Platform.INSTAGRAM) {
                authManager.exportNetscapeCookiesFile()
            } else {
                null
            }

            val preferNativeInstagram = platform == Platform.INSTAGRAM &&
                mode == DownloadMode.MAX_VIDEO &&
                (instagramExtractor.isPostOrCarouselUrl(cleanUrl) || instagramExtractor.isStoryUrl(cleanUrl))

            if (preferNativeInstagram) {
                AppLogger.i("INDIR", "Instagram yerel fotoğraf/hikaye çözücü deneniyor...")
                val nativeFiles = runCatching {
                    instagramExtractor.resolveAndDownload(cleanUrl, workDir) { msg, prog ->
                        onProgress(prog, msg)
                    }
                }.onFailure { err ->
                    AppLogger.w("INDIR", "Yerel IG çözücü hata verdi: ${err.message}")
                }.getOrDefault(emptyList())

                if (nativeFiles.isNotEmpty()) {
                    downloadedFiles.addAll(nativeFiles)
                } else {
                    AppLogger.i("INDIR", "Yerel IG boş döndü, yt-dlp motoruna geçiliyor...")
                    onProgress(-1f, "Video motoru deneniyor...")
                    downloadedFiles.addAll(
                        ytDlpEngine.download(cleanUrl, platform, mode, cookiesFile, workDir, processId, onProgress)
                    )
                }
            } else {
                val ytResult = runCatching {
                    ytDlpEngine.download(cleanUrl, platform, mode, cookiesFile, workDir, processId, onProgress)
                }
                if (ytResult.isSuccess && ytResult.getOrNull()?.isNotEmpty() == true) {
                    downloadedFiles.addAll(ytResult.getOrThrow())
                } else if (platform == Platform.INSTAGRAM && mode == DownloadMode.MAX_VIDEO) {
                    AppLogger.w("INDIR", "yt-dlp başarısız (${ytResult.exceptionOrNull()?.message}), yerel IG deneniyor...")
                    onProgress(-1f, "Instagram fotoğraf/medya çözücü deneniyor...")
                    val nativeFiles = instagramExtractor.resolveAndDownload(cleanUrl, workDir) { msg, prog ->
                        onProgress(prog, msg)
                    }
                    if (nativeFiles.isNotEmpty()) {
                        downloadedFiles.addAll(nativeFiles)
                    } else {
                        throw ytResult.exceptionOrNull()
                            ?: IllegalStateException("Instagram içeriği alınamadı. Gizli hesap veya Hikaye ise Ayarlar'dan Instagram'a giriş yapın.")
                    }
                } else {
                    throw ytResult.exceptionOrNull()
                        ?: IllegalStateException("İndirilecek medya bulunamadı.")
                }
            }

            if (downloadedFiles.isEmpty()) {
                throw IllegalStateException("İndirilecek medya bulunamadı.")
            }

            onProgress(0.95f, "Galeriye kaydediliyor (${platform.displayName})...")
            val savedItems = downloadedFiles.map { file ->
                val published = MediaStorePublisher.publishFile(
                    context = context,
                    sourceFile = file,
                    platform = platform,
                    preferredTitle = file.nameWithoutExtension
                )
                AppLogger.i("GALERI", "Kaydedildi: ${published.relativePath} (${published.sizeBytes / 1024} KB)")
                DownloadItem(
                    id = UUID.randomUUID().toString(),
                    title = published.displayName,
                    platform = platform,
                    mediaType = published.mediaType,
                    contentUri = published.uri.toString(),
                    relativePath = published.relativePath,
                    sourceUrl = cleanUrl,
                    fileSizeBytes = published.sizeBytes,
                    timestampMillis = System.currentTimeMillis()
                )
            }

            historyStore.addItems(savedItems)
            AppLogger.i("INDIR", "Tamamlandı: ${savedItems.size} dosya kaydedildi.")
            savedItems
        } catch (e: Exception) {
            AppLogger.e("INDIR", "İndirme başarısız: ${e.message}", e)
            throw e
        } finally {
            workDir.deleteRecursively()
        }
    }

    fun cancel(processId: String) {
        ytDlpEngine.cancel(processId)
    }
}
