package com.vesper.assistant.core.config

import com.vesper.assistant.core.personas.PersonaManager
import java.net.URI
import java.util.Locale
import java.util.UUID

/**
 * Persisted profile for a single saved AI provider (Direct API or Custom API).
 * Its API key is encrypted separately in SecureKeyStore under [secretKeyAlias].
 */
data class SavedProviderProfile(
    val id: String = UUID.randomUUID().toString(),
    val apiMode: ApiMode,
    val displayName: String,
    val directProvider: VoiceProvider = VoiceProvider.GOOGLE_GEMINI,
    val baseUrl: String = "",
    val modelId: String = "",
    val protocol: CustomApiProtocol = CustomApiProtocol.AUTO_DETECT,
    val customHeaders: List<CustomHeader> = emptyList(),
    val timeoutSeconds: Int = AppConfig.DEFAULT_CUSTOM_TIMEOUT_SEC,
    val voiceEndpointOverride: String = "",
    val personaId: String = PersonaManager.defaultPersona.id,
    val isEnabled: Boolean = true,
    val priorityRank: Int? = null,
    val hasApiKey: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    val secretKeyAlias: String
        get() = "${KEY_PREFIX}$id"

    val isPinned: Boolean
        get() = priorityRank != null && priorityRank > 0

    val effectiveProtocol: CustomApiProtocol
        get() = if (apiMode == ApiMode.CUSTOM) {
            CustomApiProtocol.resolve(protocol, baseUrl)
        } else {
            when (directProvider) {
                VoiceProvider.GOOGLE_GEMINI -> CustomApiProtocol.GOOGLE_GEMINI
                VoiceProvider.ANTHROPIC -> CustomApiProtocol.ANTHROPIC_CLAUDE
                VoiceProvider.OPENAI, VoiceProvider.OPENROUTER -> CustomApiProtocol.OPENAI_COMPATIBLE
            }
        }

    val isLiveVoiceCapable: Boolean
        get() = when (apiMode) {
            ApiMode.DIRECT -> directProvider.supportsLiveVoice
            ApiMode.CUSTOM -> {
                CustomApiProtocol.isRealtimeWebSocketUrl(baseUrl, modelId) ||
                    (effectiveProtocol == CustomApiProtocol.GOOGLE_GEMINI &&
                        baseUrl.contains("generativelanguage.googleapis.com", ignoreCase = true) &&
                        AppConfig.isVoiceOnlyModel(VoiceProvider.GOOGLE_GEMINI, modelId))
            }
        }

    val modeTag: String
        get() = if (apiMode == ApiMode.DIRECT) "Direct" else "Custom"

    fun resolveChatModel(): String {
        if (apiMode == ApiMode.CUSTOM) return modelId.trim()
        val selected = modelId.trim().ifBlank { directProvider.defaultChatModel }
        return if (AppConfig.isVoiceOnlyModel(directProvider, selected)) {
            directProvider.defaultChatModel
        } else {
            selected
        }
    }

    fun resolveVoiceModel(): String {
        if (apiMode == ApiMode.CUSTOM) return modelId.trim()
        val selected = modelId.trim().ifBlank { directProvider.defaultVoiceModel }
        return if (AppConfig.isVoiceOnlyModel(directProvider, selected)) {
            selected
        } else {
            directProvider.defaultVoiceModel
        }
    }

    companion object {
        const val KEY_PREFIX = "saved_provider_key_"

        fun shortDirectName(provider: VoiceProvider): String = when (provider) {
            VoiceProvider.GOOGLE_GEMINI -> "Gemini"
            VoiceProvider.OPENAI -> "OpenAI"
            VoiceProvider.ANTHROPIC -> "Claude"
            VoiceProvider.OPENROUTER -> "OpenRouter"
        }

        /**
         * Derives a clean, short provider label from a Custom API Base URL.
         */
        fun inferCustomDisplayName(baseUrl: String): String {
            val lower = baseUrl.trim().lowercase(Locale.US)
            return when {
                lower.contains("openrouter") -> "OpenRouter"
                lower.contains("deepseek") -> "DeepSeek"
                lower.contains("groq") -> "Groq"
                lower.contains("together") -> "Together"
                lower.contains("fireworks") -> "Fireworks"
                lower.contains("mistral") -> "Mistral"
                lower.contains("perplexity") -> "Perplexity"
                lower.contains("x.ai") -> "xAI"
                lower.contains("anthropic") -> "Claude"
                lower.contains("generativelanguage") || lower.contains("gemini") -> "Gemini"
                lower.contains("api.openai.com") -> "OpenAI"
                lower.contains(":11434") || lower.contains("ollama") -> "Ollama"
                lower.contains(":1234") || lower.contains("lmstudio") -> "LM Studio"
                lower.contains("localhost") || lower.contains("127.0.0.1") || lower.contains("10.0.2.2") -> "Local API"
                else -> try {
                    val host = URI(CustomApiProtocol.normalizeBaseUrl(baseUrl)).host
                        ?.removePrefix("www.")
                        ?.removePrefix("api.")
                        ?.substringBefore(".")
                        .orEmpty()
                    if (host.isNotBlank()) {
                        host.replaceFirstChar { it.titlecase(Locale.US) }
                    } else {
                        "Custom API"
                    }
                } catch (_: Exception) {
                    "Custom API"
                }
            }
        }

        /**
         * Re-indexes all pinned profiles cleanly to sequential 1, 2, 3... ranks
         * while preserving relative priority order.
         */
        fun reindexPriorities(list: List<SavedProviderProfile>): List<SavedProviderProfile> {
            val pinnedIdsOrdered = list
                .filter { it.isPinned }
                .sortedWith(compareBy<SavedProviderProfile> { it.priorityRank ?: Int.MAX_VALUE }.thenBy { it.createdAtMs })
                .map { it.id }
            val rankById = pinnedIdsOrdered.withIndex().associate { (index, id) -> id to (index + 1) }
            return list.map { profile ->
                profile.copy(priorityRank = rankById[profile.id])
            }
        }

        /**
         * Toggles pin status for [targetId].
         * Pinning appends to the end of the priority chain; unpinning removes and re-indexes remaining ranks.
         */
        fun togglePin(list: List<SavedProviderProfile>, targetId: String): List<SavedProviderProfile> {
            val target = list.firstOrNull { it.id == targetId } ?: return list
            val updated = if (target.isPinned) {
                list.map { if (it.id == targetId) it.copy(priorityRank = null) else it }
            } else {
                val nextRank = (list.mapNotNull { it.priorityRank }.maxOrNull() ?: 0) + 1
                list.map { if (it.id == targetId) it.copy(priorityRank = nextRank) else it }
            }
            return reindexPriorities(updated)
        }

        /**
         * Sorts profiles for clean display in Saved Providers list:
         * Pinned profiles first (Priority 1, 2, 3...), then unpinned by creation order.
         */
        fun sortForDisplay(list: List<SavedProviderProfile>): List<SavedProviderProfile> =
            list.sortedWith(
                compareBy<SavedProviderProfile>(
                    { if (it.isPinned) 0 else 1 },
                    { it.priorityRank ?: Int.MAX_VALUE },
                    { it.createdAtMs }
                )
            )
    }
}
