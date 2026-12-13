package dev.droidpilot.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

enum class LogLevel { INFO, ACTION, WARN, ERROR, SECURITY }

data class LogEvent(
    val ts: Long,
    val level: LogLevel,
    val title: String,
    val detail: String = "",
)

/**
 * On-device audit trail of everything the agent did. In-memory ring for the UI plus an
 * append-only file (rotated at 1 MB) in app-private storage.
 */
class ActivityLog(context: Context) {
    private val file = File(context.filesDir, "audit.log")
    private val writer = Executors.newSingleThreadExecutor()
    private val _events = MutableStateFlow<List<LogEvent>>(emptyList())
    val events: StateFlow<List<LogEvent>> = _events.asStateFlow()
    private val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US)

    fun add(level: LogLevel, title: String, detail: String = "") {
        val e = LogEvent(System.currentTimeMillis(), level, title, detail.take(2000))
        synchronized(this) {
            val list = ArrayList<LogEvent>(_events.value.size + 1)
            list.add(e)
            list.addAll(_events.value.take(MAX - 1))
            _events.value = list
        }
        writer.execute {
            runCatching {
                if (file.length() > 1_000_000) file.renameTo(File(file.parentFile, "audit.log.1"))
                file.appendText("${fmt.format(Date(e.ts))}\t${e.level}\t${e.title}\t${e.detail.replace('\n', ' ')}\n")
            }
        }
    }

    fun info(t: String, d: String = "") = add(LogLevel.INFO, t, d)
    fun action(t: String, d: String = "") = add(LogLevel.ACTION, t, d)
    fun warn(t: String, d: String = "") = add(LogLevel.WARN, t, d)
    fun error(t: String, d: String = "") = add(LogLevel.ERROR, t, d)
    fun security(t: String, d: String = "") = add(LogLevel.SECURITY, t, d)

    fun clear() {
        _events.value = emptyList()
        writer.execute { runCatching { file.delete() } }
    }

    fun exportFile(): File = file

    companion object { private const val MAX = 400 }
}
