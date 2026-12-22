package com.hrcan.downloader.engine

import android.content.Context
import com.hrcan.downloader.log.AppLogger
import com.hrcan.downloader.model.DownloadMode
import com.hrcan.downloader.model.Platform
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

class YtDlpEngine(private val context: Context) {

    private val initMutex = Mutex()
    @Volatile
    private var initialized = false

    suspend fun ensureInitialized(): Result<Unit> = withContext(Dispatchers.IO) {
        if (initialized) return@withContext Result.success(Unit)
        initMutex.withLock {
            if (initialized) return@withContext Result.success(Unit)
            AppLogger.i("MOTOR", "YoutubeDL ve FFmpeg başlatılıyor...")
            runCatching {
                YoutubeDL.getInstance().init(context.applicationContext)
                FFmpeg.getInstance().init(context.applicationContext)
                initialized = true
                AppLogger.i("MOTOR", "Başlatıldı. yt-dlp sürümü: ${getVersion()}")
            }.onFailure { err ->
                AppLogger.e("MOTOR", "Başlatma hatası: ${err.message}", err)
            }
        }
    }

    fun getVersion(): String {
        return runCatching {
            YoutubeDL.getInstance().version(context.applicationContext) ?: "Bilinmiyor"
        }.getOrDefault("Hazırlanıyor...")
    }

    suspend fun updateEngine(): Result<String> = withContext(Dispatchers.IO) {
        ensureInitialized().onFailure { return@withContext Result.failure(it) }
        AppLogger.i("MOTOR", "yt-dlp güncellemesi başlatıldı...")
        runCatching {
            val status = YoutubeDL.getInstance().updateYoutubeDL(
                context.applicationContext,
                YoutubeDL.UpdateChannel._STABLE
            )
            val msg = when (status) {
                YoutubeDL.UpdateStatus.DONE -> "Motor başarıyla güncellendi (${getVersion()})"
                YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Motor zaten en güncel sürümde (${getVersion()})"
                else -> "Güncelleme durumu kontrol edildi"
            }
            AppLogger.i("MOTOR", msg)
            msg
        }.onFailure { err ->
            AppLogger.e("MOTOR", "Güncelleme başarısız: ${err.message}", err)
        }
    }

    suspend fun download(
        url: String,
        platform: Platform,
        mode: DownloadMode,
        cookiesFile: File?,
        workDir: File,
        processId: String,
        onProgress: (Float, String) -> Unit
    ): List<File> = withContext(Dispatchers.IO) {
        ensureInitialized().getOrThrow()

        val outputTemplate = File(workDir, "%(title).60s_%(id)s.%(ext)s").absolutePath
        val request = YoutubeDLRequest(url).apply {
            addOption("-o", outputTemplate)
            addOption("--no-playlist")
            addOption("--restrict-filenames")
            addOption("--no-mtime")
            addOption("--add-metadata")

            if (cookiesFile != null && cookiesFile.exists()) {
                addOption("--cookies", cookiesFile.absolutePath)
                AppLogger.i("YT-DLP", "Çerez dosyası eklendi (${cookiesFile.length()} B)")
            }

            when (mode) {
                DownloadMode.MAX_VIDEO -> {
                    addOption("-f", "bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best")
                    addOption("--merge-output-format", "mp4")
                }
                DownloadMode.AUDIO_ONLY -> {
                    addOption("-x")
                    addOption("--audio-format", "mp3")
                    addOption("--audio-quality", "0")
                }
            }

            if (platform == Platform.TIKTOK) {
                addOption("--extractor-args", "tiktok:api_hostname=api16-normal-c-useast1a.tiktokv.com")
            }
        }

        AppLogger.i("YT-DLP", "Çalıştırılıyor: $url (Mod: ${mode.name})")

        val response = try {
            YoutubeDL.getInstance().execute(request, processId) { progress, etaInSeconds, line ->
                if (line.isNotBlank()) {
                    AppLogger.i("YT-DLP", line)
                }
                val fraction = if (progress >= 0f) (progress / 100f).coerceIn(0f, 1f) else -1f
                val statusText = when {
                    line.contains("[Merger]", ignoreCase = true) || line.contains("[ExtractAudio]", ignoreCase = true) ->
                        "Görüntü ve ses birleştiriliyor..."
                    progress >= 0f && etaInSeconds > 0 ->
                        "İndiriliyor... %${progress.toInt()} (~${etaInSeconds}s)"
                    progress >= 0f ->
                        "İndiriliyor... %${progress.toInt()}"
                    else -> "Medya analiz ediliyor..."
                }
                onProgress(fraction, statusText)
            }
        } catch (e: Exception) {
            AppLogger.e("YT-DLP", "Çalıştırma hatası: ${e.message}", e)
            throw e
        }

        if (response.err.isNotBlank()) {
            AppLogger.w("YT-DLP", "stderr: ${response.err.take(600)}")
        }
        AppLogger.i("YT-DLP", "Çıkış kodu: ${response.exitCode}")

        val files = workDir.listFiles()
            ?.filter { it.isFile && it.length() > 0 && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
            ?.sortedBy { it.name }
            ?: emptyList()

        AppLogger.i("YT-DLP", "Üretilen dosya sayısı: ${files.size}")
        files
    }

    fun cancel(processId: String) {
        AppLogger.w("YT-DLP", "İndirme iptal ediliyor ($processId)")
        runCatching {
            YoutubeDL.getInstance().destroyProcessById(processId)
        }
    }
}
