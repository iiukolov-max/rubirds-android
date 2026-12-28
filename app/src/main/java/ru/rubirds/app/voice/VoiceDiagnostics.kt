package ru.rubirds.app.voice

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class VoiceDiagEntry(
    val timestampMs: Long,
    val sessionId: Int,
    val category: String,
    val message: String,
)

/**
 * Persistent, user-copyable voice diagnostics log. Every stage of the voice pipeline
 * (engine selection, model, permission, AudioRecord, samples, RMS, partial/final text,
 * phrase end reason, parsing, saving, TTS, resume, errors) writes here, so a failure
 * stage can be identified unambiguously from the Settings screen or files/voice_diag.log.
 */
object VoiceDiag {
    private const val MAX_ENTRIES = 600
    private const val MAX_FILE_BYTES = 256 * 1024L
    private const val MAX_MESSAGE_CHARS = 1200

    private val _entries = MutableStateFlow<List<VoiceDiagEntry>>(emptyList())
    val entries: StateFlow<List<VoiceDiagEntry>> = _entries.asStateFlow()

    private val lock = Any()
    private var logFile: File? = null
    private val timeFormat = ThreadLocal.withInitial { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }

    @Volatile
    var activeSessionId: Int = 0

    fun init(context: Context) {
        synchronized(lock) {
            if (logFile != null) return
            val file = File(context.filesDir, "voice_diag.log")
            logFile = file
            runCatching {
                if (file.isFile) {
                    val loaded = file.readLines().takeLast(150).mapNotNull { parseLine(it) }
                    if (loaded.isNotEmpty()) _entries.value = loaded.reversed()
                }
            }
        }
    }

    fun log(category: String, message: String, sessionId: Int = activeSessionId) {
        val entry = VoiceDiagEntry(
            timestampMs = System.currentTimeMillis(),
            sessionId = sessionId,
            category = category,
            message = message.replace('\n', ' ').replace('\r', ' ').take(MAX_MESSAGE_CHARS),
        )
        synchronized(lock) {
            _entries.value = (listOf(entry) + _entries.value).take(MAX_ENTRIES)
            val file = logFile ?: return
            runCatching {
                if (file.length() > MAX_FILE_BYTES) {
                    val tail = file.readLines().takeLast(200)
                    file.writeText(tail.joinToString("\n", postfix = "\n"))
                }
                file.appendText(formatEntry(entry) + "\n")
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            _entries.value = emptyList()
            runCatching { logFile?.writeText("") }
        }
    }

    fun format(entries: List<VoiceDiagEntry> = _entries.value): String =
        entries.asReversed().joinToString("\n") { formatEntry(it) }

    fun lastLine(): String = _entries.value.firstOrNull()?.let { formatEntry(it) }.orEmpty()

    private fun formatEntry(entry: VoiceDiagEntry): String {
        val time = timeFormat.get()?.format(Date(entry.timestampMs)) ?: entry.timestampMs.toString()
        return "$time s${entry.sessionId} [${entry.category}] ${entry.message}"
    }

    private fun parseLine(line: String): VoiceDiagEntry? {
        val match = Regex("""^(\d{2}:\d{2}:\d{2}\.\d{3}) s(\d+) \[([^\]]+)] (.*)$""").find(line) ?: return null
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val parsed = runCatching {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
                .parse("$today ${match.groupValues[1]}")?.time
        }.getOrNull() ?: System.currentTimeMillis()
        return VoiceDiagEntry(
            timestampMs = parsed,
            sessionId = match.groupValues[2].toIntOrNull() ?: 0,
            category = match.groupValues[3],
            message = match.groupValues[4],
        )
    }
}
