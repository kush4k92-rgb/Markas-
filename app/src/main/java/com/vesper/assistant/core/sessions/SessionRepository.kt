package com.vesper.assistant.core.sessions

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local session history store persisted cleanly in SharedPreferences as JSON.
 * Supports Saved/Pinned-first sorting, permanent custom titles, single delete, bulk delete, and Undo restore.
 */
class SessionRepository(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    private val _sessions = MutableStateFlow(loadSessions())
    val sessions: StateFlow<List<SessionRecord>> = _sessions.asStateFlow()

    fun saveSession(record: SessionRecord) {
        val existing = _sessions.value.firstOrNull { it.id == record.id }
        val merged = if (existing != null) {
            record.copy(
                title = if (existing.isCustomTitle) existing.title else record.title,
                isCustomTitle = existing.isCustomTitle || record.isCustomTitle,
                isSaved = existing.isSaved,
                savedAtMs = existing.savedAtMs
            )
        } else {
            record
        }
        val updated = SessionRecord.sortSavedFirst(
            listOf(merged) + _sessions.value.filterNot { it.id == record.id }
        ).take(MAX_SESSIONS)
        _sessions.value = updated
        persist(updated)
    }

    fun toggleSaved(sessionId: String) {
        val now = System.currentTimeMillis()
        val updated = SessionRecord.sortSavedFirst(
            _sessions.value.map {
                if (it.id == sessionId) {
                    val nextSaved = !it.isSaved
                    it.copy(
                        isSaved = nextSaved,
                        savedAtMs = if (nextSaved) now else 0L
                    )
                } else {
                    it
                }
            }
        )
        _sessions.value = updated
        persist(updated)
    }

    fun renameSession(sessionId: String, newTitle: String) {
        val cleaned = newTitle.trim().replace(Regex("\\s+"), " ")
        if (cleaned.isEmpty()) return
        val updated = SessionRecord.sortSavedFirst(
            _sessions.value.map {
                if (it.id == sessionId) {
                    it.copy(title = cleaned, isCustomTitle = true)
                } else {
                    it
                }
            }
        )
        _sessions.value = updated
        persist(updated)
    }

    fun deleteSession(sessionId: String): SessionRecord? {
        val target = _sessions.value.firstOrNull { it.id == sessionId } ?: return null
        val updated = SessionRecord.sortSavedFirst(_sessions.value.filterNot { it.id == sessionId })
        _sessions.value = updated
        persist(updated)
        return target
    }

    fun deleteSessions(sessionIds: Set<String>): List<SessionRecord> {
        if (sessionIds.isEmpty()) return emptyList()
        val targets = _sessions.value.filter { it.id in sessionIds }
        if (targets.isEmpty()) return emptyList()
        val updated = SessionRecord.sortSavedFirst(_sessions.value.filterNot { it.id in sessionIds })
        _sessions.value = updated
        persist(updated)
        return targets
    }

    fun restoreSessions(records: List<SessionRecord>) {
        if (records.isEmpty()) return
        val restoredIds = records.map { it.id }.toSet()
        val updated = SessionRecord.sortSavedFirst(
            _sessions.value.filterNot { it.id in restoredIds } + records
        ).take(MAX_SESSIONS)
        _sessions.value = updated
        persist(updated)
    }

    private fun loadSessions(): List<SessionRecord> {
        val raw = prefs.getString(KEY_SESSIONS, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            val parsed = buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val msgArray = obj.optJSONArray("messages") ?: JSONArray()
                    val msgs = buildList {
                        for (j in 0 until msgArray.length()) {
                            val m = msgArray.optJSONObject(j) ?: continue
                            add(
                                SessionMessage(
                                    role = m.optString("role", "user"),
                                    text = m.optString("text", ""),
                                    attachmentName = m.optString("attachmentName").takeIf { it.isNotBlank() }
                                )
                            )
                        }
                    }
                    add(
                        SessionRecord(
                            id = obj.optString("id"),
                            title = obj.optString("title", "Voice Session"),
                            timestampMs = obj.optLong("timestampMs", System.currentTimeMillis()),
                            durationSeconds = obj.optLong("durationSeconds", 0L),
                            voiceName = obj.optString("voiceName", "Marcus"),
                            personaTitle = obj.optString("personaTitle", "Senior Advisor"),
                            messages = msgs,
                            isSaved = obj.optBoolean("isSaved", false),
                            savedAtMs = obj.optLong("savedAtMs", 0L),
                            isCustomTitle = obj.optBoolean("isCustomTitle", false)
                        )
                    )
                }
            }
            SessionRecord.sortSavedFirst(parsed)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun persist(list: List<SessionRecord>) {
        val array = JSONArray()
        list.forEach { rec ->
            val msgArray = JSONArray()
            rec.messages.forEach { m ->
                val obj = JSONObject()
                    .put("role", m.role)
                    .put("text", m.text)
                if (!m.attachmentName.isNullOrBlank()) {
                    obj.put("attachmentName", m.attachmentName)
                }
                msgArray.put(obj)
            }
            array.put(
                JSONObject()
                    .put("id", rec.id)
                    .put("title", rec.title)
                    .put("timestampMs", rec.timestampMs)
                    .put("durationSeconds", rec.durationSeconds)
                    .put("voiceName", rec.voiceName)
                    .put("personaTitle", rec.personaTitle)
                    .put("isSaved", rec.isSaved)
                    .put("savedAtMs", rec.savedAtMs)
                    .put("isCustomTitle", rec.isCustomTitle)
                    .put("messages", msgArray)
            )
        }
        prefs.edit().putString(KEY_SESSIONS, array.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "vesper_sessions_v1"
        private const val KEY_SESSIONS = "records"
        private const val MAX_SESSIONS = 50
    }
}
