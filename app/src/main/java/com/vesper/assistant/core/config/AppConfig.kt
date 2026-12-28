package com.vesper.assistant.core.config

import com.vesper.assistant.core.personas.PersonaManager
import com.vesper.assistant.core.voices.VoiceRegistry

enum class ApiMode(val id: String, val label: String) {
    DIRECT("direct", "Direct API"),
    CUSTOM("custom", "Custom API");

    companion object {
        fun fromId(id: String?): ApiMode =
            entries.firstOrNull { it.id == id } ?: DIRECT
    }
}

enum class ExecutionMode(val id: String, val label: String) {
    FAST("fast", "Fast"),
    BG("bg", "BG");

    companion object {
        fun fromId(id: String?): ExecutionMode =
            entries.firstOrNull { it.id == id } ?: FAST
    }
}

enum class VoiceProvider(
    val id: String,
    val displayName: String,
    val badgeLetter: String,
    val defaultVoiceModel: String,
    val defaultChatModel: String,
    val defaultModels: List<String>,
    val keyPlaceholder: String,
    val supportsLiveVoice: Boolean
) {
    GOOGLE_GEMINI(
        id = "google_gemini",
        displayName = "Google Gemini",
        badgeLetter = "G",
        defaultVoiceModel = "gemini-live-1",
        defaultChatModel = "gemini-4-hydrogen",
        defaultModels = listOf("gemini-live-1", "gemini-4-hydrogen", "gemini-3.5-flash-lite", "gemini-4-live"),
        keyPlaceholder = "Enter Google Gemini API key",
        supportsLiveVoice = true
    ),
    OPENAI(
        id = "openai",
        displayName = "OpenAI",
        badgeLetter = "O",
        defaultVoiceModel = "gpt-realtime",
        defaultChatModel = "gpt-4.1-mini",
        defaultModels = listOf("gpt-realtime", "gpt-realtime-2", "gpt-4.1-mini", "gpt-4o"),
        keyPlaceholder = "Enter OpenAI API key",
        supportsLiveVoice = true
    ),
    ANTHROPIC(
        id = "anthropic",
        displayName = "Anthropic",
        badgeLetter = "A",
        defaultVoiceModel = "",
        defaultChatModel = "claude-sonnet-4-5",
        defaultModels = listOf("claude-sonnet-4-5", "claude-haiku-4-5", "claude-opus-4-1"),
        keyPlaceholder = "Enter Anthropic API key",
        supportsLiveVoice = false
    ),
    OPENROUTER(
        id = "openrouter",
        displayName = "OpenRouter",
        badgeLetter = "R",
        defaultVoiceModel = "",
        defaultChatModel = "google/gemini-2.5-flash",
        defaultModels = listOf("openai/gpt-4.1-mini", "anthropic/claude-sonnet-4.5"),
        keyPlaceholder = "Enter OpenRouter API key",
        supportsLiveVoice = false
    );

    val defaultModel: String
        get() = if (supportsLiveVoice) defaultVoiceModel else defaultChatModel

    companion object {
        fun fromId(id: String?): VoiceProvider =
            entries.firstOrNull { it.id == id } ?: GOOGLE_GEMINI
    }
}

/**
 * Immutable persisted app configuration covering both Direct API and full Custom API providers.
 * VAD, instant barge-in, auto-reconnect, and AEC are always automated in the background.
 */
data class AppConfig(
    val apiMode: ApiMode = ApiMode.DIRECT,
    val provider: VoiceProvider = VoiceProvider.GOOGLE_GEMINI,
    val customBaseUrl: String = "",
    val customModelId: String = "",
    val customProtocol: CustomApiProtocol = CustomApiProtocol.AUTO_DETECT,
    val customHeaders: List<CustomHeader> = emptyList(),
    val customTimeoutSeconds: Int = DEFAULT_CUSTOM_TIMEOUT_SEC,
    val customVoiceEndpointOverride: String = "",
    val customDetectedModels: List<String> = emptyList(),
    val selectedModelsByProvider: Map<String, String> = emptyMap(),
    val detectedModels: List<String> = emptyList(),
    val selectedVoiceId: String = VoiceRegistry.defaultVoice.id,
    val selectedPersonaId: String = PersonaManager.defaultPersona.id,
    val outputVolume: Float = 1.0f,
    val speechSpeed: Float = 1.0f,
    val savedKeyProviders: Set<String> = emptySet(),
    val hasCustomKey: Boolean = false,
    val savedProviders: List<SavedProviderProfile> = emptyList(),
    val executionMode: ExecutionMode = ExecutionMode.FAST,
    val hasCompletedOnboarding: Boolean = false,
    val floatingTriggerEnabled: Boolean = false,
    val visionDailyCap: Int = DEFAULT_VISION_DAILY_CAP,
    val memoryEnabled: Boolean = true,
    val soundCuesEnabled: Boolean = true
) {
    val activeModel: String
        get() = if (apiMode == ApiMode.CUSTOM) {
            customModelId.ifBlank { customDetectedModels.firstOrNull().orEmpty() }
        } else {
            selectedModelsByProvider[provider.id]?.takeIf { it.isNotBlank() }
                ?: provider.defaultModel
        }

    val effectiveCustomProtocol: CustomApiProtocol
        get() = CustomApiProtocol.resolve(customProtocol, customBaseUrl)

    val activeChatModel: String
        get() {
            if (apiMode == ApiMode.CUSTOM) {
                return customModelId.ifBlank { customDetectedModels.firstOrNull().orEmpty() }
            }
            val selected = activeModel
            val isLiveOnly = isVoiceOnlyModel(provider, selected)
            if (!isLiveOnly) return selected
            val detectedChat = detectedModels.firstOrNull { !isVoiceOnlyModel(provider, it) }
            return detectedChat ?: provider.defaultChatModel
        }

    val fallbackChatModels: List<String>
        get() = if (apiMode == ApiMode.CUSTOM) {
            emptyList()
        } else {
            when (provider) {
                VoiceProvider.GOOGLE_GEMINI -> listOf(
                    provider.defaultChatModel,
                    "gemini-3.5-flash-lite",
                    "gemini-2.5-flash",
                    "gemini-2.5-flash-lite"
                )
                VoiceProvider.OPENAI -> listOf(
                    provider.defaultChatModel,
                    "gpt-4o-mini",
                    "gpt-4o"
                )
                VoiceProvider.ANTHROPIC -> listOf(
                    "claude-haiku-4-5",
                    provider.defaultChatModel
                )
                VoiceProvider.OPENROUTER -> listOf(
                    provider.defaultChatModel,
                    "openai/gpt-4.1-mini"
                )
            }.filter { it.isNotBlank() && it != activeChatModel }.distinct()
        }

    val activeVoiceModel: String
        get() {
            if (apiMode == ApiMode.CUSTOM) return customModelId
            val selected = activeModel
            if (isVoiceOnlyModel(provider, selected)) return selected
            val detectedLive = detectedModels.firstOrNull { isVoiceOnlyModel(provider, it) }
            return detectedLive ?: provider.defaultVoiceModel
        }

    val hasActiveApiKey: Boolean
        get() = savedProviders.any { it.isEnabled && (it.hasApiKey || (it.apiMode == ApiMode.CUSTOM && CustomApiProtocol.isLocalEndpoint(it.baseUrl))) } ||
            if (apiMode == ApiMode.CUSTOM) {
                hasCustomKey || CustomApiProtocol.isLocalEndpoint(customBaseUrl)
            } else {
                provider.id in savedKeyProviders
            }

    val isConfigured: Boolean
        get() = savedProviders.any { it.isEnabled } || if (apiMode == ApiMode.CUSTOM) {
            customBaseUrl.isNotBlank() && customModelId.isNotBlank()
        } else {
            provider.id in savedKeyProviders
        }

    companion object {
        const val DEFAULT_CUSTOM_TIMEOUT_SEC = 25
        const val MIN_CUSTOM_TIMEOUT_SEC = 15
        const val MAX_CUSTOM_TIMEOUT_SEC = 60
        const val DEFAULT_VISION_DAILY_CAP = 40

        fun isVoiceOnlyModel(provider: VoiceProvider, model: String): Boolean {
            val lower = model.lowercase()
            return when (provider) {
                VoiceProvider.GOOGLE_GEMINI ->
                    lower.contains("live") || lower.contains("native-audio") || lower.contains("bidi")
                VoiceProvider.OPENAI ->
                    lower.contains("realtime")
                VoiceProvider.ANTHROPIC, VoiceProvider.OPENROUTER -> false
            }
        }
    }
}
