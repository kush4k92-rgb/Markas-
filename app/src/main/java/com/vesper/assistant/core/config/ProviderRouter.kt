package com.vesper.assistant.core.config

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

/**
 * Thrown when every candidate provider in the priority failover chain fails or is exhausted.
 */
class ProviderChainExhaustedException(
    message: String,
    val lastCause: Throwable? = null
) : IllegalStateException(message, lastCause)

/**
 * HTTP-aware exception allowing ChatEngine to signal exact status codes to ProviderRouter.
 */
class ProviderHttpException(
    val statusCode: Int,
    message: String
) : IllegalStateException(message)

/**
 * Centralized Multi-Pin Automatic Priority Failover Router.
 *
 * Execution Order:
 * 1. All enabled + pinned providers sorted strictly by priorityRank (Priority 1 -> 2 -> 3...)
 * 2. Fallback to any remaining enabled unpinned providers
 *
 * Providers that fail with quota/rate-limit (429), balance/token exhaustion (402), server overload
 * (500/502/503/504), auth errors (401/403), or timeouts are placed on a 2-minute cooldown so
 * subsequent turns route straight to the next healthy provider.
 */
class ProviderRouter(
    private val cooldownDurationMs: Long = DEFAULT_COOLDOWN_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private data class CooldownEntry(
        val expiresAtMs: Long,
        val reason: String
    )

    private val cooldowns = ConcurrentHashMap<String, CooldownEntry>()

    fun markExhausted(providerId: String, reason: String) {
        if (providerId.isBlank()) return
        cooldowns[providerId] = CooldownEntry(
            expiresAtMs = clockMs() + cooldownDurationMs,
            reason = reason.take(120)
        )
    }

    fun clearCooldown(providerId: String) {
        cooldowns.remove(providerId)
    }

    fun isInCooldown(providerId: String): Boolean {
        val entry = cooldowns[providerId] ?: return false
        if (clockMs() >= entry.expiresAtMs) {
            cooldowns.remove(providerId)
            return false
        }
        return true
    }

    fun remainingCooldownSec(providerId: String): Int {
        val entry = cooldowns[providerId] ?: return 0
        val remaining = entry.expiresAtMs - clockMs()
        if (remaining <= 0L) {
            cooldowns.remove(providerId)
            return 0
        }
        return ((remaining + 999L) / 1000L).toInt()
    }

    fun activeCooldownsSnapshot(): Map<String, Int> {
        val now = clockMs()
        val result = mutableMapOf<String, Int>()
        cooldowns.entries.removeIf { now >= it.value.expiresAtMs }
        cooldowns.forEach { (id, entry) ->
            val sec = ((entry.expiresAtMs - now + 999L) / 1000L).toInt()
            if (sec > 0) result[id] = sec
        }
        return result
    }

    /**
     * Returns enabled Chat Mode candidates ordered:
     * 1) Healthy pinned (Priority 1 -> 2 -> 3...)
     * 2) Healthy unpinned
     * 3) Cooldown pinned (only as last-resort fallback so user is never blocked)
     * 4) Cooldown unpinned
     */
    fun buildChatCandidates(providers: List<SavedProviderProfile>): List<SavedProviderProfile> {
        val enabled = providers.filter { it.isEnabled && isChatUsable(it) }
        val pinned = enabled
            .filter { it.isPinned }
            .sortedWith(compareBy<SavedProviderProfile> { it.priorityRank ?: Int.MAX_VALUE }.thenBy { it.createdAtMs })
        val unpinned = enabled
            .filter { !it.isPinned }
            .sortedBy { it.createdAtMs }

        val healthyPinned = pinned.filter { !isInCooldown(it.id) }
        val healthyUnpinned = unpinned.filter { !isInCooldown(it.id) }
        val coolingPinned = pinned.filter { isInCooldown(it.id) }
        val coolingUnpinned = unpinned.filter { isInCooldown(it.id) }

        return healthyPinned + healthyUnpinned + coolingPinned + coolingUnpinned
    }

    /**
     * Returns enabled Voice Mode candidates ordered:
     * 1) Healthy pinned live-voice-capable (Priority 1 -> 2 -> 3...)
     * 2) Healthy pinned third-party/REST voice-capable (ThirdPartyVoiceEngine)
     * 3) Healthy unpinned live-voice-capable
     * 4) Healthy unpinned third-party voice-capable
     * 5) Cooldown fallbacks in same order
     */
    fun buildVoiceCandidates(providers: List<SavedProviderProfile>): List<SavedProviderProfile> {
        val enabled = providers.filter { it.isEnabled && isVoiceUsable(it) }
        val comparator = compareBy<SavedProviderProfile>(
            { if (isInCooldown(it.id)) 1 else 0 },
            { if (it.isLiveVoiceCapable) 0 else 1 },
            { if (it.isPinned) 0 else 1 },
            { it.priorityRank ?: Int.MAX_VALUE },
            { it.createdAtMs }
        )
        return enabled.sortedWith(comparator)
    }

    /**
     * Dedicated Fast Planner selector for multi-step phone & app automation.
     * Picks the fastest healthy text/multimodal model (e.g., gemini-2.5-flash-lite,
     * gemini-2.5-flash, Groq fast models) and strictly excludes WebSocket-only live
     * audio models and slow reasoning models (o1/o3/r1/thinking).
     */
    fun buildFastPlannerCandidates(providers: List<SavedProviderProfile>): List<SavedProviderProfile> {
        val enabled = providers.filter { it.isEnabled && isFastPlannerUsable(it) }
        return enabled.sortedWith(
            compareBy<SavedProviderProfile>(
                { if (isInCooldown(it.id)) 1 else 0 },
                { fastPlannerTier(it) },
                { if (it.isPinned) 0 else 1 },
                { it.priorityRank ?: Int.MAX_VALUE },
                { it.createdAtMs }
            )
        )
    }

    fun selectFastPlannerProvider(providers: List<SavedProviderProfile>): SavedProviderProfile? =
        buildFastPlannerCandidates(providers).firstOrNull()

    /**
     * Hybrid Audio Routing selector for STT, AI TTS, and Voice Studio previews.
     * When the active provider is a text-only Custom API (e.g., OpenRouter, DeepSeek, Ollama),
     * returns the highest-priority saved voice-capable provider (Gemini Audio, OpenAI /audio/speech,
     * Groq Whisper, or custom voiceEndpointOverride). Zero system TTS fallback.
     */
    fun buildVoiceAudioCandidates(providers: List<SavedProviderProfile>): List<SavedProviderProfile> {
        val enabled = providers.filter { it.isEnabled && isVoiceAudioCapable(it) }
        return enabled.sortedWith(
            compareBy<SavedProviderProfile>(
                { if (isInCooldown(it.id)) 1 else 0 },
                { if (it.isPinned) 0 else 1 },
                { if (it.isLiveVoiceCapable) 0 else 1 },
                { it.priorityRank ?: Int.MAX_VALUE },
                { it.createdAtMs }
            )
        )
    }

    fun selectVoiceAudioProvider(providers: List<SavedProviderProfile>): SavedProviderProfile? =
        buildVoiceAudioCandidates(providers).firstOrNull()

    private fun isFastPlannerUsable(profile: SavedProviderProfile): Boolean {
        if (!isChatUsable(profile)) return false
        val model = (if (profile.apiMode == ApiMode.DIRECT) profile.resolveChatModel() else profile.modelId)
            .lowercase()
        if (profile.apiMode == ApiMode.DIRECT && AppConfig.isVoiceOnlyModel(profile.directProvider, model)) {
            return false
        }
        return !model.contains("realtime") && !model.contains("native-audio") && !model.contains("tts")
    }

    private fun fastPlannerTier(profile: SavedProviderProfile): Int {
        val model = (if (profile.apiMode == ApiMode.DIRECT) profile.resolveChatModel() else profile.modelId)
            .lowercase()
        val url = profile.baseUrl.lowercase()
        // Exclude slow deep-reasoning models from fast UI automation loops
        val isSlowReasoning = Regex("""\b(o1|o3|o4-mini|deepseek-r1|r1|thinking|reasoner)\b""").containsMatchIn(model)
        if (isSlowReasoning) return 4
        return when {
            model.contains("flash-lite") || model.contains("flash-8b") -> 0
            url.contains("groq.com") || model.contains("llama-3.3-70b") || model.contains("llama-3.1-8b") -> 0
            model.contains("gemini-2.5-flash") || model.contains("gemini-2.0-flash") || model.contains("gpt-4o-mini") || model.contains("gpt-4.1-mini") -> 1
            model.contains("flash") || model.contains("mini") || model.contains("haiku") -> 2
            else -> 3
        }
    }

    private fun isVoiceAudioCapable(profile: SavedProviderProfile): Boolean = when (profile.apiMode) {
        ApiMode.DIRECT -> profile.hasApiKey && profile.directProvider.supportsLiveVoice
        ApiMode.CUSTOM -> {
            val lowerUrl = profile.baseUrl.lowercase()
            val hasEndpointKey = profile.hasApiKey || CustomApiProtocol.isLocalEndpoint(profile.baseUrl)
            hasEndpointKey && (
                profile.voiceEndpointOverride.isNotBlank() ||
                    profile.isLiveVoiceCapable ||
                    lowerUrl.contains("api.openai.com") ||
                    lowerUrl.contains("groq.com") ||
                    lowerUrl.contains("generativelanguage.googleapis.com")
                )
        }
    }

    private fun isChatUsable(profile: SavedProviderProfile): Boolean = when (profile.apiMode) {
        ApiMode.DIRECT -> profile.hasApiKey
        ApiMode.CUSTOM -> profile.baseUrl.isNotBlank() && profile.modelId.isNotBlank() &&
            (profile.hasApiKey || CustomApiProtocol.isLocalEndpoint(profile.baseUrl))
    }

    private fun isVoiceUsable(profile: SavedProviderProfile): Boolean = when (profile.apiMode) {
        ApiMode.DIRECT -> profile.hasApiKey
        ApiMode.CUSTOM -> profile.baseUrl.isNotBlank() && profile.modelId.isNotBlank() &&
            (profile.hasApiKey || profile.voiceEndpointOverride.isNotBlank() ||
                CustomApiProtocol.isLocalEndpoint(profile.baseUrl))
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 120_000L // 2 minutes
        const val FAST_PLANNER_CONNECT_TIMEOUT_SEC = 6L
        const val FAST_PLANNER_READ_TIMEOUT_SEC = 15L

        /**
         * Resolves a verified bidirectional Live Voice model & API version from ModelDetector results,
         * preferring the user's configured voice model only if it supports bidiGenerateContent.
         */
        fun selectLiveVoiceModel(
            requestedModel: String,
            discoveredLiveModels: List<VerifiedLiveModel>,
            fallbackVersion: String = "v1beta"
        ): VerifiedLiveModel {
            val cleanRequested = requestedModel.removePrefix("models/").trim()
            if (discoveredLiveModels.isNotEmpty()) {
                if (cleanRequested.isNotEmpty()) {
                    discoveredLiveModels.firstOrNull {
                        it.modelId.equals(cleanRequested, ignoreCase = true)
                    }?.let { return it }
                }
                return discoveredLiveModels.first()
            }
            return VerifiedLiveModel(
                modelId = cleanRequested.ifEmpty { VoiceProvider.GOOGLE_GEMINI.defaultVoiceModel },
                apiVersion = fallbackVersion
            )
        }

        fun failoverLabel(profile: SavedProviderProfile): String {
            return if (profile.isPinned) {
                "Switched to Priority ${profile.priorityRank} • ${profile.displayName}"
            } else {
                "Switched to ${profile.displayName}"
            }
        }

        fun formatCooldown(seconds: Int): String {
            val m = seconds / 60
            val s = seconds % 60
            return if (m > 0) "${m}m ${s}s" else "${s}s"
        }

        fun isFailoverStatusCode(code: Int): Boolean =
            code in setOf(401, 402, 403, 404, 408, 429, 500, 502, 503, 504)

        fun isFailoverError(error: Throwable?): Boolean {
            if (error == null) return false
            if (error is ProviderHttpException) return isFailoverStatusCode(error.statusCode)
            if (error is SocketTimeoutException || error is ConnectException || error is UnknownHostException) {
                return true
            }
            val msg = error.message.orEmpty().lowercase()
            return msg.contains("429") ||
                msg.contains("402") ||
                msg.contains("401") ||
                msg.contains("403") ||
                msg.contains("500") ||
                msg.contains("502") ||
                msg.contains("503") ||
                msg.contains("504") ||
                msg.contains("rate limit") ||
                msg.contains("quota") ||
                msg.contains("insufficient") ||
                msg.contains("balance") ||
                msg.contains("billing") ||
                msg.contains("credit") ||
                msg.contains("token") && msg.contains("limit") ||
                msg.contains("exhausted") ||
                msg.contains("overloaded") ||
                msg.contains("high demand") ||
                msg.contains("timed out") ||
                msg.contains("timeout") ||
                msg.contains("unable to resolve host") ||
                msg.contains("failed to connect") ||
                msg.contains("connection reset") ||
                msg.contains("rejected") ||
                msg.contains("not found")
        }
    }
}
