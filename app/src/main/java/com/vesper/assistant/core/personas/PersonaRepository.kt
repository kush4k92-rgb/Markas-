package com.vesper.assistant.core.personas

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class PersonaTone(val label: String, val directive: String) {
    CALM("Calm", "Keep delivery composed, steady, and grounded."),
    DIRECT("Direct", "Be crisp, concise, and action-first with zero fluff."),
    WARM("Warm", "Be approachable, encouraging, and naturally empathetic."),
    ANALYTICAL("Analytical", "Think structurally, weigh trade-offs, and reason step-by-step.")
}

data class CustomPersonaRecord(
    val id: String = "custom_${UUID.randomUUID().toString().take(8)}",
    val name: String,
    val roleTitle: String,
    val tone: PersonaTone = PersonaTone.CALM,
    val instructions: String,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    fun toPersonaProfile(): PersonaProfile = PersonaProfile(
        id = id,
        title = roleTitle.ifBlank { name },
        domainInstruction = buildString {
            append(instructions.trim())
            append(" Tone: ")
            append(tone.directive)
        }.trim()
    )
}

/**
 * Persists user-created custom personas alongside the 3 built-in VESPER personas.
 */
class PersonaRepository(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _customPersonas = MutableStateFlow<List<CustomPersonaRecord>>(loadFromPrefs())
    val customPersonas: StateFlow<List<CustomPersonaRecord>> = _customPersonas.asStateFlow()

    fun allPersonaProfiles(): List<PersonaProfile> =
        PersonaManager.personas + _customPersonas.value.map { it.toPersonaProfile() }

    fun findPersonaProfile(id: String?): PersonaProfile {
        if (id.isNullOrBlank()) return PersonaManager.defaultPersona
        PersonaManager.personas.firstOrNull { it.id == id }?.let { return it }
        _customPersonas.value.firstOrNull { it.id == id }?.let { return it.toPersonaProfile() }
        return PersonaManager.defaultPersona
    }

    fun saveCustomPersona(
        id: String? = null,
        name: String,
        roleTitle: String,
        tone: PersonaTone,
        instructions: String
    ): CustomPersonaRecord? {
        val cleanName = name.trim().take(48)
        val cleanRole = roleTitle.trim().ifBlank { cleanName }.take(64)
        val cleanInstructions = instructions.trim().take(1000)
        if (cleanName.isEmpty() || cleanInstructions.length < 5) return null

        val current = _customPersonas.value.toMutableList()
        val record = if (!id.isNullOrBlank() && current.any { it.id == id }) {
            val idx = current.indexOfFirst { it.id == id }
            current[idx].copy(
                name = cleanName,
                roleTitle = cleanRole,
                tone = tone,
                instructions = cleanInstructions
            ).also { current[idx] = it }
        } else {
            CustomPersonaRecord(
                name = cleanName,
                roleTitle = cleanRole,
                tone = tone,
                instructions = cleanInstructions
            ).also { current.add(0, it) }
        }
        persist(current)
        _customPersonas.value = current
        return record
    }

    fun deleteCustomPersona(id: String) {
        val updated = _customPersonas.value.filterNot { it.id == id }
        persist(updated)
        _customPersonas.value = updated
    }

    fun exportJson(): JSONArray = serialize(_customPersonas.value)

    fun importJson(array: JSONArray, replace: Boolean = false): Int {
        val imported = parse(array)
        if (imported.isEmpty() && !replace) return 0
        val merged = if (replace) {
            imported
        } else {
            val map = LinkedHashMap<String, CustomPersonaRecord>()
            (imported + _customPersonas.value).forEach { map.putIfAbsent(it.id, it) }
            map.values.toList()
        }
        persist(merged)
        _customPersonas.value = merged
        return imported.size
    }

    private fun persist(list: List<CustomPersonaRecord>) {
        prefs.edit().putString(KEY_CUSTOM_PERSONAS, serialize(list).toString()).apply()
    }

    private fun loadFromPrefs(): List<CustomPersonaRecord> {
        val raw = prefs.getString(KEY_CUSTOM_PERSONAS, null) ?: return emptyList()
        return try {
            parse(JSONArray(raw))
        } catch (_: Exception) {
            emptyList()
        }
    }

    companion object {
        private const val PREFS_NAME = "vesper_personas_prefs"
        private const val KEY_CUSTOM_PERSONAS = "custom_personas_v1"

        fun serialize(list: List<CustomPersonaRecord>): JSONArray = JSONArray().apply {
            list.forEach { p ->
                put(
                    JSONObject()
                        .put("id", p.id)
                        .put("name", p.name)
                        .put("roleTitle", p.roleTitle)
                        .put("tone", p.tone.name)
                        .put("instructions", p.instructions)
                        .put("createdAtMs", p.createdAtMs)
                )
            }
        }

        fun parse(array: JSONArray): List<CustomPersonaRecord> {
            val out = mutableListOf<CustomPersonaRecord>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim()
                val instructions = obj.optString("instructions", "").trim()
                if (name.isEmpty() || instructions.length < 5) continue
                val toneName = obj.optString("tone", PersonaTone.CALM.name)
                val tone = PersonaTone.entries.firstOrNull { it.name == toneName } ?: PersonaTone.CALM
                out.add(
                    CustomPersonaRecord(
                        id = obj.optString("id").ifBlank { "custom_${UUID.randomUUID().toString().take(8)}" },
                        name = name,
                        roleTitle = obj.optString("roleTitle", name).ifBlank { name },
                        tone = tone,
                        instructions = instructions,
                        createdAtMs = obj.optLong("createdAtMs", System.currentTimeMillis())
                    )
                )
            }
            return out
        }
    }
}
