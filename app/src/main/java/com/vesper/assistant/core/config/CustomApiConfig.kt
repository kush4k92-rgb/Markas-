package com.vesper.assistant.core.config

import java.util.Locale

enum class CustomApiProtocol(
    val id: String,
    val label: String,
    val subtitle: String
) {
    AUTO_DETECT(
        id = "auto_detect",
        label = "Auto Detect",
        subtitle = "Inspect Base URL & response format"
    ),
    OPENAI_COMPATIBLE(
        id = "openai_compatible",
        label = "OpenAI Compatible",
        subtitle = "OpenRouter, Groq, DeepSeek, LM Studio"
    ),
    GOOGLE_GEMINI(
        id = "google_gemini",
        label = "Google Gemini",
        subtitle = "Gemini REST & compatible proxies"
    ),
    ANTHROPIC_CLAUDE(
        id = "anthropic_claude",
        label = "Anthropic Claude",
        subtitle = "x-api-key + anthropic-version"
    ),
    OLLAMA_LOCAL(
        id = "ollama_local",
        label = "Ollama (Local)",
        subtitle = "/api/tags & /api/chat"
    );

    companion object {
        fun fromId(id: String?): CustomApiProtocol =
            entries.firstOrNull { it.id == id } ?: AUTO_DETECT

        /**
         * Resolves AUTO_DETECT to a concrete protocol based on the Base URL.
         */
        fun resolve(selected: CustomApiProtocol, baseUrl: String): CustomApiProtocol {
            if (selected != AUTO_DETECT) return selected
            val lower = baseUrl.trim().lowercase(Locale.US)
            return when {
                lower.contains(":11434") || lower.contains("ollama") || lower.endsWith("/api/chat") ->
                    OLLAMA_LOCAL
                lower.contains("generativelanguage.googleapis.com") ||
                    lower.contains("/v1beta") ||
                    lower.contains("gemini") && !lower.contains("openrouter") ->
                    GOOGLE_GEMINI
                lower.contains("api.anthropic.com") || lower.contains("/v1/messages") ->
                    ANTHROPIC_CLAUDE
                else -> OPENAI_COMPATIBLE
            }
        }

        /**
         * Normalizes a Custom API Base URL by trimming whitespace and trailing slashes.
         */
        fun normalizeBaseUrl(raw: String): String =
            raw.trim()
                .trimEnd('/')
                .removeSuffix("/chat/completions")
                .removeSuffix("/messages")
                .removeSuffix("/api/chat")
                .removeSuffix("/api/tags")
                .trimEnd('/')

        /**
         * Builds the OpenAI-compatible root ending in /v1 when appropriate
         * (preserving paths like /openai/v1 or /api/v1).
         */
        fun openAiV1Root(rawBaseUrl: String): String {
            val clean = normalizeBaseUrl(rawBaseUrl)
            if (clean.isEmpty()) return ""
            return when {
                Regex(".*/v\\d+(?:beta|alpha)?$").matches(clean) -> clean
                clean.contains("openrouter.ai") && !clean.contains("/api") -> "$clean/api/v1"
                else -> "$clean/v1"
            }
        }

        /**
         * Returns the Ollama root host without trailing /v1.
         */
        fun ollamaRoot(rawBaseUrl: String): String =
            normalizeBaseUrl(rawBaseUrl)
                .removeSuffix("/v1")
                .removeSuffix("/api")
                .trimEnd('/')

        /**
         * Checks whether a custom Base URL is explicitly a Realtime WebSocket endpoint.
         */
        fun isRealtimeWebSocketUrl(rawBaseUrl: String, modelId: String): Boolean {
            val lowerUrl = rawBaseUrl.trim().lowercase(Locale.US)
            val lowerModel = modelId.trim().lowercase(Locale.US)
            return lowerUrl.startsWith("wss://") ||
                lowerUrl.startsWith("ws://") ||
                lowerUrl.contains("/realtime") ||
                (lowerUrl.contains("api.openai.com") && lowerModel.contains("realtime"))
        }

        /**
         * Checks whether a custom URL points to a known local/loopback host where an empty API key is expected.
         */
        fun isLocalEndpoint(rawBaseUrl: String): Boolean {
            val lower = rawBaseUrl.trim().lowercase(Locale.US)
            return lower.contains("localhost") ||
                lower.contains("127.0.0.1") ||
                lower.contains("10.0.2.2") ||
                lower.contains(":11434") ||
                lower.contains(":1234")
        }
    }
}

data class CustomHeader(
    val key: String = "",
    val value: String = ""
)

sealed interface ConnectionTestResult {
    data class Success(
        val latencyMs: Long,
        val resolvedProtocol: CustomApiProtocol,
        val detail: String = ""
    ) : ConnectionTestResult

    data class Failure(val message: String) : ConnectionTestResult
}
