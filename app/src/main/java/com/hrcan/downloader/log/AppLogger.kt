package com.hrcan.downloader.log

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogLevel(val tag: String) {
    INFO("INFO"),
    WARN("WARN"),
    ERROR("HATA")
}

data class LogEntry(
    val id: Long,
    val timestamp: String,
    val level: LogLevel,
    val source: String,
    val message: String
) {
    fun formatLine(): String = "[$timestamp] [${level.tag}] [$source] $message"
}

object AppLogger {
    private const val MAX_ENTRIES = 500
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private var nextId = 1L

    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    @Synchronized
    fun log(level: LogLevel, source: String, message: String) {
        val cleanMsg = message.trim()
        if (cleanMsg.isEmpty()) return
        val entry = LogEntry(
            id = nextId++,
            timestamp = timeFormat.format(Date()),
            level = level,
            source = source,
            message = cleanMsg
        )
        val current = _entries.value
        _entries.value = if (current.size >= MAX_ENTRIES) {
            current.drop(current.size - MAX_ENTRIES + 1) + entry
        } else {
            current + entry
        }
    }

    fun i(source: String, message: String) = log(LogLevel.INFO, source, message)
    fun w(source: String, message: String) = log(LogLevel.WARN, source, message)
    fun e(source: String, message: String, throwable: Throwable? = null) {
        val full = if (throwable != null) {
            val detail = throwable.stackTraceToString().lines().take(8).joinToString("\n")
            "$message\n$detail"
        } else {
            message
        }
        log(LogLevel.ERROR, source, full)
    }

    @Synchronized
    fun clear() {
        _entries.value = emptyList()
    }

    fun exportText(): String {
        return _entries.value.joinToString("\n") { it.formatLine() }
    }
}
