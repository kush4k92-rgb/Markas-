package com.vesper.assistant.core.sessions

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

data class SessionMessage(
    val role: String, // "user" or "assistant"
    val text: String,
    val attachmentName: String? = null
)

data class SessionRecord(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val timestampMs: Long,
    val durationSeconds: Long,
    val voiceName: String,
    val personaTitle: String,
    val messages: List<SessionMessage>,
    val isSaved: Boolean = false,
    val savedAtMs: Long = 0L,
    val isCustomTitle: Boolean = false
) {
    val subtitle: String
        get() = "${formatRelativeDate(timestampMs)} • ${formatDuration(durationSeconds)}"

    companion object {
        /**
         * Strict drawer ordering:
         * 1. Saved chats (isSaved == true) always appear first, most recently saved first.
         * 2. Unsaved chats appear directly below, newest first.
         */
        fun sortSavedFirst(list: List<SessionRecord>): List<SessionRecord> =
            list.sortedWith(
                compareByDescending<SessionRecord> { it.isSaved }
                    .thenByDescending { if (it.isSaved) it.savedAtMs else 0L }
                    .thenByDescending { it.timestampMs }
            )

        fun formatRelativeDate(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
            val calNow = Calendar.getInstance().apply { timeInMillis = nowMs }
            val calTarget = Calendar.getInstance().apply { timeInMillis = timestampMs }
            val sameYear = calNow.get(Calendar.YEAR) == calTarget.get(Calendar.YEAR)
            val dayDiff = calNow.get(Calendar.DAY_OF_YEAR) - calTarget.get(Calendar.DAY_OF_YEAR)
            return when {
                sameYear && dayDiff == 0 -> "Today"
                sameYear && dayDiff == 1 -> "Yesterday"
                else -> SimpleDateFormat("MMM d", Locale.US).format(Date(timestampMs))
            }
        }

        fun formatDateTime(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
            val datePart = formatRelativeDate(timestampMs, nowMs)
            val timePart = SimpleDateFormat("h:mm a", Locale.US).format(Date(timestampMs))
            return "$datePart • $timePart"
        }

        fun formatDuration(durationSeconds: Long): String {
            if (durationSeconds < 60L) {
                val secs = durationSeconds.coerceAtLeast(1L)
                return "$secs sec"
            }
            val mins = ((durationSeconds + 30L) / 60L).coerceAtLeast(1L)
            return "$mins min"
        }

        fun deriveTitle(firstUserText: String?, personaTitle: String): String {
            val cleaned = firstUserText
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                ?.trimEnd('.', '?', '!', ',')
                .orEmpty()
            if (cleaned.isEmpty()) return "$personaTitle Session"

            val fillerPrefixes = listOf(
                "can you please ", "could you please ", "would you please ",
                "can you ", "could you ", "please ", "tell me ", "explain ",
                "help me ", "what is ", "what are ", "how do i ", "how can i ",
                "hey vesper ", "hi vesper ", "hello vesper ", "hey ", "hi ", "hello "
            )
            var normalized = cleaned
            val lower = normalized.lowercase(Locale.US)
            for (prefix in fillerPrefixes) {
                if (lower.startsWith(prefix)) {
                    normalized = normalized.substring(prefix.length).trim()
                    break
                }
            }
            val words = normalized.split(" ").filter { it.isNotBlank() }
            if (words.isEmpty()) return "$personaTitle Session"
            val title = words.take(4).joinToString(" ")
            return title.replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString()
            }
        }
    }
}
