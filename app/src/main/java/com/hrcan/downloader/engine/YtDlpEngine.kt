package com.hrcan.downloader.engine

import android.content.Context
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
            runCatching {
                YoutubeDL.getInstance().init(context.applicationContext)
                FFmpeg.getInstance().init(context.applicationContext)
                initialized = true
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
        runCatching {
            val status = YoutubeDL.getInstance().updateYoutubeDL(
                context.applicationContext,
                YoutubeDL.UpdateChannel._STABLE
            )
            when (status) {
                YoutubeDL.UpdateStatus.DONE -> "Motor başarıyla güncellendi (${getVersion()})"
                YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Motor zaten en güncel sürümde (${getVersion()})"
                else -> "Güncelleme durumu kontrol edildi"
            }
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
            }

            when (mode) {
                DownloadMode.MAX_VIDEO -> {
                    // Best video + best audio merged into widely compatible MP4 for Samsung Gallery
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

        YoutubeDL.getInstance().execute(request, processId) { progress, etaInSeconds, line ->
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

        workDir.listFiles()
            ?.filter { it.isFile && it.length() > 0 && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
            ?.sortedBy { it.name }
            ?: emptyList()
    }

    fun cancel(processId: String) {
        runCatching {
            YoutubeDL.getInstance().destroyProcessById(processId)
        }
    }
}
