package com.btautotether.app.data

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogLevel { INFO, WARN, ERROR }

data class LogEntry(
    val timestampMs: Long,
    val level: LogLevel,
    val tag: String,
    val message: String
) {
    fun formattedLine(): String {
        val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        val time = fmt.format(Date(timestampMs))
        val lvl = when (level) {
            LogLevel.INFO -> "I"
            LogLevel.WARN -> "W"
            LogLevel.ERROR -> "E"
        }
        return "$time [$lvl/$tag] $message"
    }
}

class LogRepository(private val maxEntries: Int = 250) {

    private val lock = Any()
    private val buffer = ArrayDeque<LogEntry>(maxEntries)
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    fun info(tag: String, message: String) = append(LogLevel.INFO, tag, message)
    fun warn(tag: String, message: String) = append(LogLevel.WARN, tag, message)
    fun error(tag: String, message: String) = append(LogLevel.ERROR, tag, message)

    private fun append(level: LogLevel, tag: String, message: String) {
        val entry = LogEntry(
            timestampMs = System.currentTimeMillis(),
            level = level,
            tag = tag,
            message = message
        )
        runCatching {
            when (level) {
                LogLevel.INFO -> Log.i("BTAutoTether/$tag", message)
                LogLevel.WARN -> Log.w("BTAutoTether/$tag", message)
                LogLevel.ERROR -> Log.e("BTAutoTether/$tag", message)
            }
        }
        synchronized(lock) {
            if (buffer.size >= maxEntries) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
            _entries.value = buffer.toList()
        }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _entries.value = emptyList()
        }
    }

    fun exportAsText(): String {
        return _entries.value.joinToString("\n") { it.formattedLine() }
    }
}
