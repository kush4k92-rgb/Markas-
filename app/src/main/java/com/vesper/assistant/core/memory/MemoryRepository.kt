package com.vesper.assistant.core.memory

import android.content.Context
import com.vesper.assistant.core.config.SecureKeyStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class MemoryEntry(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val category: String = "Preference",
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Local encrypted long-term user memory store (backed by Android Keystore AES-256-GCM via SecureKeyStore).
 * Deduplicates entries, caps prompt injection to the 12 freshest facts, and supports full user CRUD.
 */
class MemoryRepository(
    context: Context,
    private val keyStore: SecureKeyStore = SecureKeyStore(context.applicationContext)
) {
    private val _memories = MutableStateFlow<List<MemoryEntry>>(loadFromDisk())
    val memories: StateFlow<List<MemoryEntry>> = _memories.asStateFlow()

    fun addOrUpdate(rawText: String, category: String = "Preference"): MemoryEntry? {
        val clean = normalizeText(rawText)
        if (clean.length < 3) return null
        val current = _memories.value.toMutableList()
        val existingIdx = current.indexOfFirst { normalizeKey(it.text) == normalizeKey(clean) }
        val entry = if (existingIdx >= 0) {
            current[existingIdx].copy(
                text = clean,
                category = category.ifBlank { current[existingIdx].category },
                updatedAtMs = System.currentTimeMillis()
            ).also { current[existingIdx] = it }
        } else {
            MemoryEntry(
                text = clean,
                category = category.ifBlank { "Preference" },
                updatedAtMs = System.currentTimeMillis()
            ).also { current.add(0, it) }
        }
        val sorted = current.sortedByDescending { it.updatedAtMs }.take(MAX_STORED_MEMORIES)
        saveToDisk(sorted)
        _memories.value = sorted
        return entry
    }

    fun edit(id: String, newText: String, category: String? = null): Boolean {
        val clean = normalizeText(newText)
        if (clean.length < 3) return false
        val current = _memories.value
        val target = current.firstOrNull { it.id == id } ?: return false
        val updated = current
            .filterNot { it.id != id && normalizeKey(it.text) == normalizeKey(clean) }
            .map {
                if (it.id == id) {
                    it.copy(
                        text = clean,
                        category = category?.takeIf { c -> c.isNotBlank() } ?: target.category,
                        updatedAtMs = System.currentTimeMillis()
                    )
                } else it
            }
            .sortedByDescending { it.updatedAtMs }
        saveToDisk(updated)
        _memories.value = updated
        return true
    }

    fun delete(id: String) {
        val updated = _memories.value.filterNot { it.id == id }
        saveToDisk(updated)
        _memories.value = updated
    }

    fun clearAll() {
        keyStore.removeSecret(KEY_MEMORY_JSON)
        _memories.value = emptyList()
    }

    fun promptMemories(enabled: Boolean): List<String> {
        if (!enabled) return emptyList()
        return capForPrompt(_memories.value.map { it.text })
    }

    fun maybeExtractFromUserMessage(message: String): MemoryEntry? {
        val candidate = extractCandidateFact(message) ?: return null
        return addOrUpdate(candidate, category = "Auto")
    }

    fun exportJson(): JSONArray = serializeEntries(_memories.value)

    fun importJson(array: JSONArray, replace: Boolean = false): Int {
        val imported = parseEntries(array)
        if (imported.isEmpty() && !replace) return 0
        val merged = if (replace) {
            imported
        } else {
            deduplicateAndSort(imported + _memories.value)
        }.take(MAX_STORED_MEMORIES)
        saveToDisk(merged)
        _memories.value = merged
        return imported.size
    }

    private fun loadFromDisk(): List<MemoryEntry> {
        val raw = keyStore.readSecret(KEY_MEMORY_JSON)
        if (raw.isBlank()) return emptyList()
        return try {
            parseEntries(JSONArray(raw))
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveToDisk(entries: List<MemoryEntry>) {
        if (entries.isEmpty()) {
            keyStore.removeSecret(KEY_MEMORY_JSON)
            return
        }
        keyStore.saveSecret(KEY_MEMORY_JSON, serializeEntries(entries).toString())
    }

    companion object {
        const val KEY_MEMORY_JSON = "vesper_user_memories_v1"
        const val MAX_STORED_MEMORIES = 100
        const val MAX_PROMPT_MEMORIES = 12
        private const val MAX_ENTRY_LENGTH = 160

        fun normalizeText(raw: String): String =
            raw.trim().replace(Regex("\\s+"), " ").take(MAX_ENTRY_LENGTH)

        fun normalizeKey(raw: String): String =
            normalizeText(raw).lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N}\\s]"), "").trim()

        fun capForPrompt(items: List<String>, limit: Int = MAX_PROMPT_MEMORIES): List<String> {
            val seen = HashSet<String>()
            val result = mutableListOf<String>()
            for (item in items) {
                val clean = normalizeText(item)
                val key = normalizeKey(clean)
                if (clean.isNotEmpty() && key.isNotEmpty() && seen.add(key)) {
                    result.add(clean)
                    if (result.size >= limit) break
                }
            }
            return result
        }

        fun deduplicateAndSort(entries: List<MemoryEntry>): List<MemoryEntry> {
            val map = LinkedHashMap<String, MemoryEntry>()
            for (entry in entries.sortedByDescending { it.updatedAtMs }) {
                val key = normalizeKey(entry.text)
                if (key.isNotEmpty() && !map.containsKey(key)) {
                    map[key] = entry.copy(text = normalizeText(entry.text))
                }
            }
            return map.values.toList()
        }

        /**
         * Lightweight heuristic extractor for explicit personal facts & preferences
         * (zero extra LLM calls). Captures statements like "Remember that ...", "My name is ...",
         * "I prefer ...", "I live in ...", "Call me ...".
         */
        fun extractCandidateFact(message: String): String? {
            val clean = normalizeText(message)
            if (clean.length < 8 || clean.endsWith("?")) return null
            val patterns = listOf(
                Regex("^(?:please\\s+)?remember(?:\\s+that)?\\s+(.+)$", RegexOption.IGNORE_CASE),
                Regex("^(?:my name is|call me)\\s+([A-Za-z][A-Za-z\\s'-]{1,40})$", RegexOption.IGNORE_CASE),
                Regex("^(?:i prefer|always reply in|please reply in|speak to me in)\\s+(.+)$", RegexOption.IGNORE_CASE),
                Regex("^(?:i live in|i am based in|my timezone is)\\s+(.+)$", RegexOption.IGNORE_CASE),
                Regex("^(?:mera naam)\\s+([A-Za-z\\s'-]{2,40})\\s+hai$", RegexOption.IGNORE_CASE),
                Regex("^(?:yaad rakhna|yaad rakho)\\s+(.+)$", RegexOption.IGNORE_CASE)
            )
            for (regex in patterns) {
                val match = regex.find(clean) ?: continue
                val value = match.groupValues.getOrNull(1)?.trim()?.trimEnd('.', '!') ?: continue
                if (value.length in 2..120) {
                    return when {
                        clean.lowercase().startsWith("my name is") ||
                            clean.lowercase().startsWith("call me") ||
                            clean.lowercase().startsWith("mera naam") -> "User's name is $value"
                        clean.lowercase().startsWith("i live in") ||
                            clean.lowercase().startsWith("i am based in") -> "Lives in $value"
                        clean.lowercase().startsWith("my timezone is") -> "Timezone is $value"
                        clean.lowercase().startsWith("i prefer") -> "Prefers $value"
                        clean.lowercase().startsWith("always reply in") ||
                            clean.lowercase().startsWith("please reply in") ||
                            clean.lowercase().startsWith("speak to me in") -> "Preferred reply style/language: $value"
                        else -> value.replaceFirstChar { it.uppercaseChar() }
                    }
                }
            }
            return null
        }

        fun serializeEntries(entries: List<MemoryEntry>): JSONArray = JSONArray().apply {
            entries.forEach { e ->
                put(
                    JSONObject()
                        .put("id", e.id)
                        .put("text", e.text)
                        .put("category", e.category)
                        .put("updatedAtMs", e.updatedAtMs)
                )
            }
        }

        fun parseEntries(array: JSONArray): List<MemoryEntry> {
            val out = mutableListOf<MemoryEntry>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val text = normalizeText(obj.optString("text", ""))
                if (text.length < 3) continue
                out.add(
                    MemoryEntry(
                        id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                        text = text,
                        category = obj.optString("category", "Preference").ifBlank { "Preference" },
                        updatedAtMs = obj.optLong("updatedAtMs", System.currentTimeMillis())
                    )
                )
            }
            return deduplicateAndSort(out)
        }
    }
}
