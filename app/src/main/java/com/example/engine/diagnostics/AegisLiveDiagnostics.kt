package com.example.engine.diagnostics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LiveDiagnosticEntry(
    val timestampMs: Long,
    val category: String,
    val message: String,
    val isWarning: Boolean = false
) {
    fun formatLine(): String {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(timestampMs))
        val prefix = if (isWarning) "!" else "•"
        return "[$time] $prefix [$category] $message"
    }
}

/**
 * Lightweight, in-memory local diagnostic ring buffer (max 45 entries, zero disk writes, zero uploads).
 * Lets the device owner inspect real-time DNS, Accessibility, Short-Form Blocker, and On-Device AI
 * events directly on their own phone so real-world failures are immediately visible instead of silent.
 */
object AegisLiveDiagnostics {

    private const val MAX_ENTRIES = 45

    private val lock = Any()
    private val buffer = ArrayDeque<LiveDiagnosticEntry>(MAX_ENTRIES + 4)

    private val _entries = MutableStateFlow<List<LiveDiagnosticEntry>>(emptyList())
    val entries: StateFlow<List<LiveDiagnosticEntry>> = _entries.asStateFlow()

    fun log(
        category: String,
        message: String,
        isWarning: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cleanMsg = message.trim().take(180)
        if (cleanMsg.isEmpty()) return
        synchronized(lock) {
            // Avoid spamming identical consecutive entries within 2 seconds
            val last = buffer.firstOrNull()
            if (last != null &&
                last.category == category &&
                last.message == cleanMsg &&
                (nowMs - last.timestampMs) < 2_000L
            ) {
                return
            }
            buffer.addFirst(
                LiveDiagnosticEntry(
                    timestampMs = nowMs,
                    category = category,
                    message = cleanMsg,
                    isWarning = isWarning
                )
            )
            while (buffer.size > MAX_ENTRIES) {
                buffer.removeLast()
            }
            _entries.value = buffer.toList()
        }
    }

    fun formatExportText(): String {
        val current = _entries.value
        if (current.isEmpty()) return "No diagnostic events recorded yet."
        return current.joinToString("\n") { it.formatLine() }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _entries.value = emptyList()
        }
    }
}
