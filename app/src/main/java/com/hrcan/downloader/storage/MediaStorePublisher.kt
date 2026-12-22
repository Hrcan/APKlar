package com.hrcan.downloader.storage

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.hrcan.downloader.model.MediaType
import com.hrcan.downloader.model.Platform
import java.io.File
import java.io.IOException

data class PublishedMedia(
    val uri: Uri,
    val displayName: String,
    val relativePath: String,
    val sizeBytes: Long,
    val mediaType: MediaType
)

object MediaStorePublisher {

    fun publishFile(
        context: Context,
        sourceFile: File,
        platform: Platform,
        preferredTitle: String? = null
    ): PublishedMedia {
        val ext = sourceFile.extension.lowercase().ifBlank { "mp4" }
        val mediaType = when (ext) {
            "jpg", "jpeg", "png", "webp", "heic", "gif", "avif" -> MediaType.IMAGE
            "mp3", "m4a", "opus", "ogg", "wav", "flac", "aac" -> MediaType.AUDIO
            else -> MediaType.VIDEO
        }
        val mimeType = when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "avif" -> "image/avif"
            "heic" -> "image/heic"
            "mp3" -> "audio/mpeg"
            "m4a", "aac" -> "audio/mp4"
            "opus", "ogg" -> "audio/ogg"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            else -> "video/mp4"
        }

        val rootDir = when (mediaType) {
            MediaType.IMAGE -> Environment.DIRECTORY_PICTURES
            MediaType.AUDIO -> Environment.DIRECTORY_MUSIC
            MediaType.VIDEO -> Environment.DIRECTORY_MOVIES
        }
        val relativePath = "$rootDir/Hrcan/${platform.folderName}"

        val baseName = sanitizeFileName(preferredTitle ?: sourceFile.nameWithoutExtension)
            .ifBlank { "${platform.folderName}_${System.currentTimeMillis()}" }
        val fileName = "${baseName}_${System.currentTimeMillis() % 100000}.$ext"
        val fileSize = sourceFile.length()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = when (mediaType) {
                MediaType.IMAGE -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                MediaType.AUDIO -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                MediaType.VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }

            val resolver = context.contentResolver
            val itemUri = resolver.insert(collection, values)
                ?: throw IOException("Galeriye kayıt oluşturulamadı ($relativePath)")

            try {
                resolver.openOutputStream(itemUri)?.use { out ->
                    sourceFile.inputStream().use { input ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                    }
                } ?: throw IOException("Dosya akışı açılamadı")

                val publishValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(itemUri, publishValues, null, null)
            } catch (e: Exception) {
                resolver.delete(itemUri, null, null)
                throw e
            }

            return PublishedMedia(
                uri = itemUri,
                displayName = fileName,
                relativePath = "$relativePath/$fileName",
                sizeBytes = fileSize,
                mediaType = mediaType
            )
        } else {
            @Suppress("DEPRECATION")
            val targetDir = File(Environment.getExternalStoragePublicDirectory(rootDir), "Hrcan/${platform.folderName}")
            if (!targetDir.exists()) targetDir.mkdirs()
            val targetFile = File(targetDir, fileName)
            sourceFile.copyTo(targetFile, overwrite = true)
            MediaScannerConnection.scanFile(context, arrayOf(targetFile.absolutePath), arrayOf(mimeType), null)
            return PublishedMedia(
                uri = Uri.fromFile(targetFile),
                displayName = fileName,
                relativePath = "$relativePath/$fileName",
                sizeBytes = fileSize,
                mediaType = mediaType
            )
        }
    }

    private fun sanitizeFileName(raw: String): String {
        return raw
            .replace(Regex("""[^\p{L}\p{N}_\-\s]"""), "")
            .trim()
            .replace(Regex("""\s+"""), "_")
            .take(64)
    }
}
