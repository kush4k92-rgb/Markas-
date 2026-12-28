package com.vesper.assistant.core.config

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class VerifiedLiveModel(
    val modelId: String,
    val apiVersion: String = "v1beta"
)

sealed interface ModelDetectResult {
    data class Success(
        val models: List<String>,
        val latencyMs: Long,
        val resolvedProtocol: CustomApiProtocol? = null
    ) : ModelDetectResult

    data class Failure(val message: String) : ModelDetectResult
}

object ModelDetector {

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val verifiedLiveCache = ConcurrentHashMap<String, List<VerifiedLiveModel>>()

    private fun liveCacheKey(apiKey: String, customBaseUrl: String): String {
        val raw = "${customBaseUrl.trim().trimEnd('/')}|${apiKey.trim()}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun getCachedBestLiveModel(
        apiKey: String,
        customBaseUrl: String = "",
        preferredModel: String = ""
    ): VerifiedLiveModel? {
        val list = verifiedLiveCache[liveCacheKey(apiKey, customBaseUrl)] ?: return null
        return selectPreferredOrBest(list, preferredModel)
    }

    fun getCachedLiveModels(apiKey: String, customBaseUrl: String = ""): List<VerifiedLiveModel> =
        verifiedLiveCache[liveCacheKey(apiKey, customBaseUrl)].orEmpty()

    fun cacheVerifiedLiveModels(apiKey: String, customBaseUrl: String = "", models: List<VerifiedLiveModel>) {
        if (models.isNotEmpty()) {
            verifiedLiveCache[liveCacheKey(apiKey, customBaseUrl)] = models
        }
    }

    private fun selectPreferredOrBest(
        models: List<VerifiedLiveModel>,
        preferredModel: String
    ): VerifiedLiveModel? {
        val trimmedPref = preferredModel.removePrefix("models/").trim()
        if (trimmedPref.isNotEmpty()) {
            models.firstOrNull { it.modelId.equals(trimmedPref, ignoreCase = true) }?.let { return it }
        }
        return models.firstOrNull()
    }

    /**
     * Dynamically queries Gemini's /v1beta/models (falling back to /v1alpha/models if empty)
     * and returns only models explicitly declaring "bidiGenerateContent" in supportedGenerationMethods.
     */
    suspend fun detectVerifiedGeminiLiveModel(
        apiKey: String,
        customBaseUrl: String = "",
        preferredModel: String = ""
    ): VerifiedLiveModel? = withContext(Dispatchers.IO) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) return@withContext null

        getCachedBestLiveModel(trimmedKey, customBaseUrl, preferredModel)?.let { return@withContext it }

        val root = if (customBaseUrl.isNotBlank()) {
            customBaseUrl.trim().trimEnd('/').removeSuffix("/v1beta").removeSuffix("/v1alpha").removeSuffix("/v1")
        } else {
            "https://generativelanguage.googleapis.com"
        }
        val encoded = URLEncoder.encode(trimmedKey, "UTF-8")
        val client = buildClient(12)

        for (version in listOf("v1beta", "v1alpha")) {
            try {
                val req = Request.Builder()
                    .url("$root/$version/models?pageSize=200&key=$encoded")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string().orEmpty()
                    val verified = parseGeminiBidiLiveModels(body, apiVersion = version)
                    if (verified.isNotEmpty()) {
                        cacheVerifiedLiveModels(trimmedKey, customBaseUrl, verified)
                        return@withContext selectPreferredOrBest(verified, preferredModel)
                    }
                }
            } catch (_: Exception) {
                // Try next API version cleanly
            }
        }
        null
    }

    private fun buildClient(timeoutSeconds: Int): OkHttpClient = VesperHttpClient.shared.newBuilder()
        .connectTimeout(minOf(timeoutSeconds, 8).toLong(), TimeUnit.SECONDS)
        .readTimeout(timeoutSeconds.coerceIn(6, 60).toLong(), TimeUnit.SECONDS)
        .build()

    /**
     * Direct API live model detection (Google Gemini, OpenAI, Anthropic, OpenRouter).
     */
    suspend fun detectModels(
        apiMode: ApiMode,
        provider: VoiceProvider,
        customBaseUrl: String,
        apiKey: String
    ): ModelDetectResult = withContext(Dispatchers.IO) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            return@withContext ModelDetectResult.Failure("Enter an API key first.")
        }
        val base = customBaseUrl.trim().trimEnd('/')
        if (apiMode == ApiMode.CUSTOM && base.isEmpty()) {
            return@withContext ModelDetectResult.Failure("Enter a valid Base URL.")
        }

        val client = buildClient(20)
        val startedNs = System.nanoTime()
        try {
            val request = when {
                provider == VoiceProvider.GOOGLE_GEMINI -> {
                    val encoded = URLEncoder.encode(trimmedKey, "UTF-8")
                    val root = if (apiMode == ApiMode.CUSTOM) {
                        base.removeSuffix("/v1beta").removeSuffix("/v1")
                    } else {
                        "https://generativelanguage.googleapis.com"
                    }
                    Request.Builder()
                        .url("$root/v1beta/models?pageSize=200&key=$encoded")
                        .get()
                        .build()
                }
                provider == VoiceProvider.ANTHROPIC -> {
                    val root = if (apiMode == ApiMode.CUSTOM) base.removeSuffix("/v1") else "https://api.anthropic.com"
                    Request.Builder()
                        .url("$root/v1/models")
                        .addHeader("x-api-key", trimmedKey)
                        .addHeader("anthropic-version", "2023-06-01")
                        .get()
                        .build()
                }
                provider == VoiceProvider.OPENROUTER -> {
                    val root = if (apiMode == ApiMode.CUSTOM) CustomApiProtocol.openAiV1Root(base) else "https://openrouter.ai/api/v1"
                    Request.Builder()
                        .url("$root/models")
                        .addHeader("Authorization", "Bearer $trimmedKey")
                        .get()
                        .build()
                }
                else -> {
                    val root = if (apiMode == ApiMode.CUSTOM) CustomApiProtocol.openAiV1Root(base) else "https://api.openai.com/v1"
                    Request.Builder()
                        .url("$root/models")
                        .addHeader("Authorization", "Bearer $trimmedKey")
                        .get()
                        .build()
                }
            }

            client.newCall(request).execute().use { response ->
                val latencyMs = (System.nanoTime() - startedNs) / 1_000_000L
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext ModelDetectResult.Failure(formatHttpError(response.code, body))
                }

                val parsed = when (provider) {
                    VoiceProvider.GOOGLE_GEMINI -> parseGeminiModels(body)
                    VoiceProvider.OPENAI -> parseOpenAiModels(body)
                    VoiceProvider.ANTHROPIC -> parseGenericDataModels(body)
                    VoiceProvider.OPENROUTER -> parseGenericDataModels(body).take(80)
                }
                if (parsed.isEmpty()) {
                    return@withContext ModelDetectResult.Failure(
                        "Connected, but no compatible models were returned by the endpoint."
                    )
                }
                ModelDetectResult.Success(models = parsed, latencyMs = latencyMs)
            }
        } catch (e: Exception) {
            ModelDetectResult.Failure(e.localizedMessage ?: "Network unreachable. Check your connection.")
        }
    }

    /**
     * Universal Custom API model auto-discovery across:
     * OpenAI Compatible (OpenRouter, Groq, DeepSeek, Together, xAI, Mistral, LM Studio, proxies),
     * Ollama Local (/api/tags + /v1/models fallback), Google Gemini proxies, and Anthropic Claude.
     * Supports optional empty API keys for local servers.
     */
    suspend fun discoverCustomModels(
        baseUrl: String,
        apiKey: String,
        protocol: CustomApiProtocol,
        customHeaders: List<CustomHeader> = emptyList(),
        timeoutSeconds: Int = AppConfig.DEFAULT_CUSTOM_TIMEOUT_SEC
    ): ModelDetectResult = withContext(Dispatchers.IO) {
        val cleanBase = CustomApiProtocol.normalizeBaseUrl(baseUrl)
        if (cleanBase.isEmpty() || !(cleanBase.startsWith("https://") || cleanBase.startsWith("http://"))) {
            return@withContext ModelDetectResult.Failure("Enter a valid https:// or http:// Base URL.")
        }

        val resolved = CustomApiProtocol.resolve(protocol, cleanBase)
        val trimmedKey = apiKey.trim()
        val client = buildClient(timeoutSeconds)
        val startedNs = System.nanoTime()

        try {
            when (resolved) {
                CustomApiProtocol.OLLAMA_LOCAL -> {
                    val ollamaRoot = CustomApiProtocol.ollamaRoot(cleanBase)
                    val tagsReq = applyCustomHeaders(
                        Request.Builder().url("$ollamaRoot/api/tags").get(),
                        customHeaders
                    ).apply {
                        if (trimmedKey.isNotEmpty()) addHeader("Authorization", "Bearer $trimmedKey")
                    }.build()

                    client.newCall(tagsReq).execute().use { resp ->
                        val latencyMs = (System.nanoTime() - startedNs) / 1_000_000L
                        val body = resp.body?.string().orEmpty()
                        if (resp.isSuccessful) {
                            val models = parseOllamaTags(body)
                            if (models.isNotEmpty()) {
                                return@withContext ModelDetectResult.Success(models, latencyMs, resolved)
                            }
                        }
                    }

                    // Fallback to Ollama OpenAI-compatible /v1/models
                    val v1Req = applyCustomHeaders(
                        Request.Builder().url("$ollamaRoot/v1/models").get(),
                        customHeaders
                    ).apply {
                        if (trimmedKey.isNotEmpty()) addHeader("Authorization", "Bearer $trimmedKey")
                    }.build()

                    client.newCall(v1Req).execute().use { resp ->
                        val latencyMs = (System.nanoTime() - startedNs) / 1_000_000L
                        val body = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            return@withContext ModelDetectResult.Failure(formatHttpError(resp.code, body))
                        }
                        val models = parseGenericDataModels(body)
                        if (models.isEmpty()) {
                            return@withContext ModelDetectResult.Failure("Ollama connected, but no pulled models were found.")
                        }
                        ModelDetectResult.Success(models, latencyMs, resolved)
                    }
                }

                CustomApiProtocol.GOOGLE_GEMINI -> {
                    val root = cleanBase.removeSuffix("/v1beta").removeSuffix("/v1")
                    val keyQuery = if (trimmedKey.isNotEmpty()) "?key=${URLEncoder.encode(trimmedKey, "UTF-8")}" else ""
                    val url = if (cleanBase.endsWith("/v1beta") || cleanBase.endsWith("/v1")) {
                        "$cleanBase/models$keyQuery"
                    } else {
                        "$root/v1beta/models$keyQuery"
                    }
                    val req = applyCustomHeaders(
                        Request.Builder().url(url).get(),
                        customHeaders
                    ).build()

                    client.newCall(req).execute().use { resp ->
                        val latencyMs = (System.nanoTime() - startedNs) / 1_000_000L
                        val body = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            return@withContext ModelDetectResult.Failure(formatHttpError(resp.code, body))
                        }
                        val models = parseGeminiModels(body).ifEmpty { parseGenericDataModels(body) }
                        if (models.isEmpty()) {
                            return@withContext ModelDetectResult.Failure("Connected, but no models were returned by the endpoint.")
                        }
                        ModelDetectResult.Success(models, latencyMs, resolved)
                    }
                }

                CustomApiProtocol.ANTHROPIC_CLAUDE -> {
                    val root = cleanBase.removeSuffix("/v1")
                    val reqBuilder = Request.Builder()
                        .url("$root/v1/models")
                        .addHeader("anthropic-version", "2023-06-01")
                        .get()
                    if (trimmedKey.isNotEmpty()) reqBuilder.addHeader("x-api-key", trimmedKey)
                    applyCustomHeaders(reqBuilder, customHeaders)

                    client.newCall(reqBuilder.build()).execute().use { resp ->
                        val latencyMs = (System.nanoTime() - startedNs) / 1_000_000L
                        val body = resp.body?.string().orEmpty()
                        if (resp.isSuccessful) {
                            val models = parseGenericDataModels(body)
                            if (models.isNotEmpty()) {
                                return@withContext ModelDetectResult.Success(models, latencyMs, resolved)
                            }
                        }
                        // Clean fallback ONLY if proxy blocks /v1/models listing
                        if (resp.code == 404 || resp.code == 405) {
                            return@withContext ModelDetectResult.Success(
                                models = VoiceProvider.ANTHROPIC.defaultModels,
                                latencyMs = latencyMs,
                                resolvedProtocol = resolved
                            )
                        }
                        ModelDetectResult.Failure(formatHttpError(resp.code, body))
                    }
                }

                CustomApiProtocol.OPENAI_COMPATIBLE, CustomApiProtocol.AUTO_DETECT -> {
                    val v1Root = CustomApiProtocol.openAiV1Root(cleanBase)
                    val reqBuilder = Request.Builder().url("$v1Root/models").get()
                    if (trimmedKey.isNotEmpty()) {
                        reqBuilder.addHeader("Authorization", "Bearer $trimmedKey")
                    }
                    applyCustomHeaders(reqBuilder, customHeaders)

                    client.newCall(reqBuilder.build()).execute().use { resp ->
                        val latencyMs = (System.nanoTime() - startedNs) / 1_000_000L
                        val body = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            return@withContext ModelDetectResult.Failure(formatHttpError(resp.code, body))
                        }
                        val models = parseGenericDataModels(body)
                            .ifEmpty { parseOllamaTags(body) }
                            .ifEmpty { parseGeminiModels(body) }
                        if (models.isEmpty()) {
                            return@withContext ModelDetectResult.Failure("Connected, but no models were returned by /models.")
                        }
                        ModelDetectResult.Success(models, latencyMs, CustomApiProtocol.OPENAI_COMPATIBLE)
                    }
                }
            }
        } catch (e: Exception) {
            ModelDetectResult.Failure(e.localizedMessage ?: "Network unreachable. Check Base URL & connection.")
        }
    }

    /**
     * Performs a real live connection test against the configured Custom API endpoint and returns exact latency.
     */
    suspend fun testCustomConnection(
        baseUrl: String,
        apiKey: String,
        protocol: CustomApiProtocol,
        modelId: String,
        customHeaders: List<CustomHeader> = emptyList(),
        timeoutSeconds: Int = AppConfig.DEFAULT_CUSTOM_TIMEOUT_SEC
    ): ConnectionTestResult = withContext(Dispatchers.IO) {
        val cleanBase = CustomApiProtocol.normalizeBaseUrl(baseUrl)
        if (cleanBase.isEmpty() || !(cleanBase.startsWith("https://") || cleanBase.startsWith("http://"))) {
            return@withContext ConnectionTestResult.Failure("Enter a valid https:// or http:// Base URL.")
        }

        val resolved = CustomApiProtocol.resolve(protocol, cleanBase)
        val trimmedKey = apiKey.trim()
        val trimmedModel = modelId.trim()
        val client = buildClient(minOf(timeoutSeconds, 20))
        val startedNs = System.nanoTime()

        // If no model ID is provided yet, verify via live model discovery endpoint.
        if (trimmedModel.isEmpty()) {
            return@withContext when (val disc = discoverCustomModels(cleanBase, trimmedKey, protocol, customHeaders, timeoutSeconds)) {
                is ModelDetectResult.Success -> ConnectionTestResult.Success(
                    latencyMs = disc.latencyMs,
                    resolvedProtocol = disc.resolvedProtocol ?: resolved,
                    detail = "${disc.models.size} models"
                )
                is ModelDetectResult.Failure -> ConnectionTestResult.Failure(disc.message)
            }
        }

        try {
            val request = when (resolved) {
                CustomApiProtocol.OLLAMA_LOCAL -> {
                    val root = CustomApiProtocol.ollamaRoot(cleanBase)
                    val payload = JSONObject().apply {
                        put("model", trimmedModel)
                        put("stream", false)
                        put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "ping")))
                        put("options", JSONObject().put("num_predict", 4))
                    }
                    applyCustomHeaders(
                        Request.Builder()
                            .url("$root/api/chat")
                            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE)),
                        customHeaders
                    ).apply {
                        if (trimmedKey.isNotEmpty()) addHeader("Authorization", "Bearer $trimmedKey")
                    }.build()
                }
                CustomApiProtocol.GOOGLE_GEMINI -> {
                    val root = cleanBase.removeSuffix("/v1beta").removeSuffix("/v1")
                    val modelName = trimmedModel.removePrefix("models/")
                    val keyQuery = if (trimmedKey.isNotEmpty()) "?key=${URLEncoder.encode(trimmedKey, "UTF-8")}" else ""
                    val payload = JSONObject().apply {
                        put("contents", JSONArray().put(
                            JSONObject().put("parts", JSONArray().put(JSONObject().put("text", "ping")))
                        ))
                        put("generationConfig", JSONObject().put("maxOutputTokens", 4))
                    }
                    applyCustomHeaders(
                        Request.Builder()
                            .url("$root/v1beta/models/$modelName:generateContent$keyQuery")
                            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE)),
                        customHeaders
                    ).build()
                }
                CustomApiProtocol.ANTHROPIC_CLAUDE -> {
                    val root = cleanBase.removeSuffix("/v1")
                    val payload = JSONObject().apply {
                        put("model", trimmedModel)
                        put("max_tokens", 8)
                        put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "ping")))
                    }
                    val builder = Request.Builder()
                        .url("$root/v1/messages")
                        .addHeader("anthropic-version", "2023-06-01")
                        .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    if (trimmedKey.isNotEmpty()) builder.addHeader("x-api-key", trimmedKey)
                    applyCustomHeaders(builder, customHeaders).build()
                }
                CustomApiProtocol.OPENAI_COMPATIBLE, CustomApiProtocol.AUTO_DETECT -> {
                    val v1Root = CustomApiProtocol.openAiV1Root(cleanBase)
                    val payload = JSONObject().apply {
                        put("model", trimmedModel)
                        put("max_tokens", 8)
                        put("stream", false)
                        put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "ping")))
                    }
                    val builder = Request.Builder()
                        .url("$v1Root/chat/completions")
                        .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                    if (trimmedKey.isNotEmpty()) builder.addHeader("Authorization", "Bearer $trimmedKey")
                    applyCustomHeaders(builder, customHeaders).build()
                }
            }

            client.newCall(request).execute().use { resp ->
                val latencyMs = (System.nanoTime() - startedNs) / 1_000_000L
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext ConnectionTestResult.Failure(formatHttpError(resp.code, body))
                }
                ConnectionTestResult.Success(latencyMs = latencyMs, resolvedProtocol = resolved)
            }
        } catch (e: Exception) {
            ConnectionTestResult.Failure(e.localizedMessage ?: "Connection failed. Check Base URL & network.")
        }
    }

    private fun applyCustomHeaders(
        builder: Request.Builder,
        headers: List<CustomHeader>
    ): Request.Builder {
        headers.forEach { h ->
            val k = h.key.trim()
            val v = h.value.trim()
            if (k.isNotEmpty() && v.isNotEmpty()) {
                builder.header(k, v)
            }
        }
        return builder
    }

    private fun formatHttpError(code: Int, body: String): String {
        val err = parseErrorMessage(body)
        return when (code) {
            400, 401, 403 -> err ?: "API key rejected (HTTP $code)."
            404 -> err ?: "Endpoint or model not found (HTTP 404)."
            429 -> err ?: "Rate limit reached (HTTP 429). Try again shortly."
            503 -> err ?: "Provider temporarily unavailable (HTTP 503)."
            else -> err ?: "Request failed (HTTP $code)."
        }
    }

    fun parseGeminiBidiLiveModels(json: String, apiVersion: String = "v1beta"): List<VerifiedLiveModel> = try {
        val arr = JSONObject(json).optJSONArray("models") ?: return emptyList()
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name").removePrefix("models/").trim()
                if (name.isEmpty()) continue
                val methods = obj.optJSONArray("supportedGenerationMethods") ?: continue
                val supportsBidi = (0 until methods.length()).any {
                    methods.optString(it).equals("bidiGenerateContent", ignoreCase = true)
                }
                if (supportsBidi) {
                    add(VerifiedLiveModel(modelId = name, apiVersion = apiVersion))
                }
            }
        }.distinctBy { it.modelId }.sortedByDescending { item ->
            val lower = item.modelId.lowercase()
            when {
                lower.contains("native-audio") && lower.contains("2.5") -> 120
                lower.contains("native-audio") -> 110
                lower.contains("live") -> 100
                lower.contains("2.5-flash") -> 90
                lower.contains("2.0-flash") -> 80
                lower.contains("flash") -> 70
                else -> 40
            }
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun parseGeminiModels(json: String): List<String> = try {
        val arr = JSONObject(json).optJSONArray("models") ?: return emptyList()
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name").removePrefix("models/").trim()
                if (name.isEmpty()) continue
                val methods = obj.optJSONArray("supportedGenerationMethods")
                val hasBidi = methods != null && (0 until methods.length()).any {
                    methods.optString(it).equals("bidiGenerateContent", ignoreCase = true)
                }
                val hasGen = methods != null && (0 until methods.length()).any {
                    methods.optString(it).equals("generateContent", ignoreCase = true)
                }
                if (methods == null || hasBidi || hasGen) {
                    add(name)
                }
            }
        }.distinct().sortedByDescending {
            when {
                it.contains("live") || it.contains("native-audio") -> 100
                it.contains("hydrogen") || it.contains("pro") -> 80
                it.contains("flash") -> 70
                else -> 30
            }
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun parseOpenAiModels(json: String): List<String> = try {
        val arr = JSONObject(json).optJSONArray("data") ?: return emptyList()
        val filtered = buildList {
            for (i in 0 until arr.length()) {
                val id = arr.optJSONObject(i)?.optString("id").orEmpty().trim()
                if (id.isNotBlank()) add(id)
            }
        }.distinct()
        val preferred = filtered.filter { id ->
            val lower = id.lowercase()
            lower.contains("realtime") || lower.startsWith("gpt-") ||
                lower.startsWith("o1") || lower.startsWith("o3") || lower.startsWith("o4") ||
                lower.contains("gemini") || lower.contains("claude")
        }
        (preferred.ifEmpty { filtered }).sortedByDescending {
            when {
                it.contains("realtime", ignoreCase = true) -> 100
                it.contains("gpt-4.1", ignoreCase = true) || it.contains("gpt-5", ignoreCase = true) -> 80
                it.contains("mini", ignoreCase = true) -> 60
                else -> 20
            }
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun parseOllamaTags(json: String): List<String> = try {
        val arr = JSONObject(json).optJSONArray("models") ?: return emptyList()
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name").ifBlank { obj.optString("model") }.trim()
                if (name.isNotBlank()) add(name)
            }
        }.distinct()
    } catch (_: Exception) {
        emptyList()
    }

    private fun parseGenericDataModels(json: String): List<String> = try {
        val arr = JSONObject(json).optJSONArray("data") ?: return emptyList()
        buildList {
            for (i in 0 until arr.length()) {
                val id = arr.optJSONObject(i)?.optString("id").orEmpty().trim()
                if (id.isNotBlank()) add(id)
            }
        }.distinct()
    } catch (_: Exception) {
        emptyList()
    }

    private fun parseErrorMessage(json: String): String? = try {
        val obj = JSONObject(json)
        obj.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
            ?: obj.optString("message").takeIf { it.isNotBlank() }
            ?: obj.optString("error").takeIf { it.isNotBlank() && !it.startsWith("{") }
    } catch (_: Exception) {
        null
    }
}
