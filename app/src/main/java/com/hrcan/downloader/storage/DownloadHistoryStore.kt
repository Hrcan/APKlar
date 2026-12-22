package com.hrcan.downloader.storage

import android.content.Context
import com.hrcan.downloader.model.DownloadItem
import com.hrcan.downloader.model.MediaType
import com.hrcan.downloader.model.Platform
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class DownloadHistoryStore(private val context: Context) {

    private val historyFile: File
        get() = File(context.filesDir, "download_history.json")

    @Synchronized
    fun loadAll(): List<DownloadItem> {
        if (!historyFile.exists()) return emptyList()
        return try {
            val raw = historyFile.readText()
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        DownloadItem(
                            id = obj.optString("id"),
                            title = obj.optString("title"),
                            platform = Platform.fromFolderName(obj.optString("platform")),
                            mediaType = runCatching { MediaType.valueOf(obj.optString("mediaType")) }
                                .getOrDefault(MediaType.VIDEO),
                            contentUri = obj.optString("contentUri"),
                            relativePath = obj.optString("relativePath"),
                            sourceUrl = obj.optString("sourceUrl"),
                            fileSizeBytes = obj.optLong("fileSizeBytes", 0L),
                            timestampMillis = obj.optLong("timestampMillis", 0L)
                        )
                    )
                }
            }.sortedByDescending { it.timestampMillis }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun addItems(newItems: List<DownloadItem>): List<DownloadItem> {
        val updated = (newItems + loadAll()).take(200)
        saveAll(updated)
        return updated
    }

    @Synchronized
    fun removeItem(id: String): List<DownloadItem> {
        val updated = loadAll().filterNot { it.id == id }
        saveAll(updated)
        return updated
    }

    @Synchronized
    fun clearAll(): List<DownloadItem> {
        if (historyFile.exists()) historyFile.delete()
        return emptyList()
    }

    private fun saveAll(items: List<DownloadItem>) {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title)
                    put("platform", item.platform.folderName)
                    put("mediaType", item.mediaType.name)
                    put("contentUri", item.contentUri)
                    put("relativePath", item.relativePath)
                    put("sourceUrl", item.sourceUrl)
                    put("fileSizeBytes", item.fileSizeBytes)
                    put("timestampMillis", item.timestampMillis)
                }
            )
        }
        historyFile.writeText(arr.toString())
    }
}
