package com.hrcan.downloader.model

enum class MediaType(val label: String) {
    VIDEO("Video"),
    IMAGE("Fotoğraf"),
    AUDIO("Ses (MP3)")
}

enum class DownloadMode(val label: String) {
    MAX_VIDEO("Maks. Video + Ses"),
    AUDIO_ONLY("Sadece Ses (MP3)")
}

data class DownloadItem(
    val id: String,
    val title: String,
    val platform: Platform,
    val mediaType: MediaType,
    val contentUri: String,
    val relativePath: String,
    val sourceUrl: String,
    val fileSizeBytes: Long,
    val timestampMillis: Long
)

enum class DownloadState {
    IDLE,
    PREPARING,
    DOWNLOADING,
    SAVING,
    SUCCESS,
    ERROR
}

data class ActiveDownload(
    val url: String = "",
    val platform: Platform = Platform.OTHER,
    val state: DownloadState = DownloadState.IDLE,
    val progress: Float = 0f, // 0f..1f, negative for indeterminate
    val statusMessage: String = "",
    val errorMessage: String? = null,
    val savedItems: List<DownloadItem> = emptyList()
)
