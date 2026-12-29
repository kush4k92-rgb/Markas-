package com.vesper.assistant.core.chat_engine

import com.vesper.assistant.core.config.ApiMode
import com.vesper.assistant.core.config.AppConfig
import com.vesper.assistant.core.config.CustomApiProtocol
import com.vesper.assistant.core.config.CustomHeader
import com.vesper.assistant.core.config.ProviderChainExhaustedException
import com.vesper.assistant.core.config.ProviderHttpException
import com.vesper.assistant.core.config.ProviderRouter
import com.vesper.assistant.core.config.SavedProviderProfile
import com.vesper.assistant.core.config.VoiceProvider
import com.vesper.assistant.core.phone_control.PhoneControlEngine
import com.vesper.assistant.core.phone_control.ToolCallRequest
import com.vesper.assistant.core.phone_control.ToolCallResult
import com.vesper.assistant.core.phone_control.VesperToolRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Multi-provider real-time SSE streaming chat client with native tool-calling support:
 * - Direct API: Google Gemini, OpenAI, Anthropic, OpenRouter (with 429/503 retry + fallback routing)
 * - Custom API: OpenAI Compatible, Google Gemini, Anthropic Claude, Ollama (Local), Auto Detect
 *   with optional empty API keys, custom headers, configurable timeout (15–60s), multimodal image/text
 *   attachments, and automatic non-streaming JSON fallback.
 * - Native tool calls (`tools` declarations) for Gemini, OpenAI, and Anthropic PLUS single-turn
 *   JSON tool fallback (`{"vesper_tool":"...","arguments":{...}}`) for third-party REST models.
 */
class ChatEngine {

    private val baseClient = com.vesper.assistant.core.config.VesperHttpClient.shared

    private val activeCall = AtomicReference<Call?>(null)

    private fun clientForTimeout(timeoutSeconds: Int, connectTimeoutSeconds: Long = 4L): OkHttpClient {
        val clamped = timeoutSeconds.coerceIn(5, AppConfig.MAX_CUSTOM_TIMEOUT_SEC)
        return baseClient.newBuilder()
            .connectTimeout(connectTimeoutSeconds.coerceIn(3L, 10L), TimeUnit.SECONDS)
            .readTimeout(clamped.toLong(), TimeUnit.SECONDS)
            .writeTimeout(minOf(clamped, 15).toLong(), TimeUnit.SECONDS)
            .build()
    }

    fun cancelActive() {
        activeCall.getAndSet(null)?.cancel()
    }

    private data class StreamingTurnResult(
        val textEmitted: Boolean,
        val fullText: String,
        val nativeToolCalls: List<ToolCallRequest>
    )

    fun streamReply(
        provider: VoiceProvider,
        apiMode: ApiMode,
        customBaseUrl: String,
        apiKey: String,
        model: String,
        fallbackModels: List<String> = emptyList(),
        systemInstruction: String,
        history: List<ChatMessage>,
        attachment: ChatAttachment?,
        allowInternalRetry: Boolean = true,
        overrideTimeoutSeconds: Int? = null,
        maxTokens: Int? = null,
        temperature: Double? = null,
        onToolCall: (suspend (ToolCallRequest) -> ToolCallResult)? = null
    ): Flow<String> = flow {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            throw ProviderHttpException(401, "Add your ${provider.displayName} API key in AI Provider first.")
        }

        val primaryModel = if (AppConfig.isVoiceOnlyModel(provider, model) || model.isBlank()) {
            provider.defaultChatModel
        } else {
            model
        }

        val candidates = buildList {
            add(primaryModel)
            fallbackModels.forEach { fb ->
                if (fb.isNotBlank() && !AppConfig.isVoiceOnlyModel(provider, fb) && fb !in this) {
                    add(fb)
                }
            }
        }

        val protocol = when (provider) {
            VoiceProvider.GOOGLE_GEMINI -> CustomApiProtocol.GOOGLE_GEMINI
            VoiceProvider.ANTHROPIC -> CustomApiProtocol.ANTHROPIC_CLAUDE
            VoiceProvider.OPENAI, VoiceProvider.OPENROUTER -> CustomApiProtocol.OPENAI_COMPATIBLE
        }

        val baseUrl = when (provider) {
            VoiceProvider.GOOGLE_GEMINI -> if (apiMode == ApiMode.CUSTOM && customBaseUrl.isNotBlank()) customBaseUrl else "https://generativelanguage.googleapis.com"
            VoiceProvider.OPENAI -> if (apiMode == ApiMode.CUSTOM && customBaseUrl.isNotBlank()) customBaseUrl else "https://api.openai.com/v1"
            VoiceProvider.OPENROUTER -> if (apiMode == ApiMode.CUSTOM && customBaseUrl.isNotBlank()) customBaseUrl else "https://openrouter.ai/api/v1"
            VoiceProvider.ANTHROPIC -> if (apiMode == ApiMode.CUSTOM && customBaseUrl.isNotBlank()) customBaseUrl else "https://api.anthropic.com"
        }

        val headers = if (provider == VoiceProvider.OPENROUTER) {
            listOf(CustomHeader("X-Title", "VESPER"))
        } else {
            emptyList()
        }

        val effectiveTimeout = overrideTimeoutSeconds ?: 20
        val client = clientForTimeout(effectiveTimeout)
        var lastError: Exception? = null
        var emittedAnything = false

        outer@ for ((idx, candidateModel) in candidates.withIndex()) {
            val maxAttemptsForModel = if (idx == 0 && allowInternalRetry) 2 else 1
            for (attempt in 1..maxAttemptsForModel) {
                val request = buildProtocolRequest(
                    protocol = protocol,
                    baseUrl = baseUrl,
                    apiKey = trimmedKey,
                    model = candidateModel,
                    systemInstruction = systemInstruction,
                    history = history,
                    attachment = attachment,
                    customHeaders = headers,
                    includeTools = onToolCall != null,
                    maxTokens = maxTokens,
                    temperature = temperature
                )

                cancelActive()
                val call = client.newCall(request)
                activeCall.set(call)

                try {
                    val result = call.execute().use { response ->
                        if (!response.isSuccessful) {
                            val code = response.code
                            val errorBody = response.body?.string().orEmpty()
                            val parsed = parseErrorMessage(errorBody)
                            val retryable = code == 429 || code == 503 || code == 500 || code == 502 || code == 504
                            val msg = when (code) {
                                401, 403 -> "Your ${provider.displayName} API key was rejected (HTTP $code)."
                                402 -> parsed ?: "Quota or balance exhausted (HTTP 402)."
                                404 -> "Model '$candidateModel' was not found (HTTP 404)."
                                429 -> parsed ?: "High demand or rate limit reached (HTTP 429). Please retry."
                                503 -> parsed ?: "Service temporarily busy (HTTP 503). Please retry."
                                else -> parsed ?: "Request failed (HTTP $code)."
                            }
                            lastError = ProviderHttpException(code, msg)
                            if (allowInternalRetry && retryable && !emittedAnything) {
                                if (attempt < maxAttemptsForModel) {
                                    delay(750)
                                    return@use null
                                } else {
                                    throw lastError!!
                                }
                            } else {
                                throw lastError!!
                            }
                        }

                        readResponseBody(
                            protocol = protocol,
                            contentType = response.header("Content-Type").orEmpty(),
                            byteStream = response.body?.byteStream(),
                            bufferForToolFallback = onToolCall != null
                        ) { chunk ->
                            emittedAnything = true
                            emit(chunk)
                        }
                    }

                    if (result == null) {
                        continue
                    }

                    if (onToolCall != null) {
                        val toolToRun = result.nativeToolCalls.firstOrNull()
                            ?: parseFallbackToolCallJson(result.fullText)
                        if (toolToRun != null) {
                            val toolResult = onToolCall(toolToRun)
                            if (!emittedAnything && toolResult.resultText.isNotBlank()) {
                                emittedAnything = true
                                emit(toolResult.resultText)
                            }
                            return@flow
                        } else if (!emittedAnything && result.fullText.isNotBlank()) {
                            emittedAnything = true
                            emit(result.fullText)
                        }
                    }
                    return@flow
                } catch (e: SocketTimeoutException) {
                    lastError = IllegalStateException("Request timed out after $effectiveTimeout seconds. Tap Retry to try again.")
                    if (!emittedAnything && attempt < maxAttemptsForModel) {
                        delay(500)
                        continue
                    }
                    throw lastError!!
                } catch (e: Exception) {
                    if (call.isCanceled()) throw e
                    lastError = e
                    if (emittedAnything) throw e
                    if (attempt < maxAttemptsForModel) {
                        delay(600)
                        continue
                    }
                    if (idx == candidates.lastIndex) throw e
                    continue@outer
                } finally {
                    activeCall.compareAndSet(call, null)
                }
            }
        }

        throw (lastError ?: IllegalStateException("Unable to reach ${provider.displayName}. Please retry."))
    }.flowOn(Dispatchers.IO)

    fun streamCustomReply(
        baseUrl: String,
        apiKey: String,
        modelId: String,
        protocol: CustomApiProtocol,
        customHeaders: List<CustomHeader>,
        timeoutSeconds: Int,
        systemInstruction: String,
        history: List<ChatMessage>,
        attachment: ChatAttachment? = null,
        allowInternalRetry: Boolean = true,
        overrideTimeoutSeconds: Int? = null,
        maxTokens: Int? = null,
        temperature: Double? = null,
        onToolCall: (suspend (ToolCallRequest) -> ToolCallResult)? = null
    ): Flow<String> = flow {
        val cleanBase = CustomApiProtocol.normalizeBaseUrl(baseUrl)
        if (cleanBase.isEmpty()) {
            throw IllegalStateException("Configure your Base URL in AI Provider.")
        }
        val cleanModel = modelId.trim()
        if (cleanModel.isEmpty()) {
            throw IllegalStateException("Enter or discover a Model ID in AI Provider.")
        }

        val resolvedProtocol = CustomApiProtocol.resolve(protocol, cleanBase)
        val clampedTimeout = overrideTimeoutSeconds?.coerceIn(5, AppConfig.MAX_CUSTOM_TIMEOUT_SEC)
            ?: timeoutSeconds.coerceIn(AppConfig.MIN_CUSTOM_TIMEOUT_SEC, AppConfig.MAX_CUSTOM_TIMEOUT_SEC)
        val client = clientForTimeout(clampedTimeout)
        val request = buildProtocolRequest(
            protocol = resolvedProtocol,
            baseUrl = cleanBase,
            apiKey = apiKey.trim(),
            model = cleanModel,
            systemInstruction = systemInstruction,
            history = history,
            attachment = attachment,
            customHeaders = customHeaders,
            includeTools = onToolCall != null && resolvedProtocol != CustomApiProtocol.OLLAMA_LOCAL,
            maxTokens = maxTokens,
            temperature = temperature
        )

        var lastError: Exception? = null
        var emittedAnything = false
        val maxAttempts = if (allowInternalRetry) 2 else 1
        for (attempt in 1..maxAttempts) {
            cancelActive()
            val call = client.newCall(request)
            activeCall.set(call)
            try {
                val result = call.execute().use { response ->
                    if (!response.isSuccessful) {
                        val code = response.code
                        val errorBody = response.body?.string().orEmpty()
                        val parsed = parseErrorMessage(errorBody)
                        val msg = when (code) {
                            401, 403 -> parsed ?: "Authentication rejected (HTTP $code). Check your API Key."
                            402 -> parsed ?: "Quota or balance exhausted (HTTP 402)."
                            404 -> parsed ?: "Endpoint or model '$cleanModel' not found (HTTP 404)."
                            429 -> parsed ?: "Rate limit reached (HTTP 429). Please retry."
                            503 -> parsed ?: "Provider temporarily busy (HTTP 503). Please retry."
                            else -> parsed ?: "Request failed (HTTP $code)."
                        }
                        lastError = ProviderHttpException(code, msg)
                        if (allowInternalRetry && (code == 429 || code == 503) && attempt == 1 && !emittedAnything) {
                            delay(700)
                            return@use null
                        }
                        throw lastError!!
                    }

                    readResponseBody(
                        protocol = resolvedProtocol,
                        contentType = response.header("Content-Type").orEmpty(),
                        byteStream = response.body?.byteStream(),
                        bufferForToolFallback = onToolCall != null
                    ) { chunk ->
                        emittedAnything = true
                        emit(chunk)
                    }
                }

                if (result == null) continue

                if (onToolCall != null) {
                    val toolToRun = result.nativeToolCalls.firstOrNull()
                        ?: parseFallbackToolCallJson(result.fullText)
                    if (toolToRun != null) {
                        val toolResult = onToolCall(toolToRun)
                        if (!emittedAnything && toolResult.resultText.isNotBlank()) {
                            emittedAnything = true
                            emit(toolResult.resultText)
                        }
                        return@flow
                    } else if (!emittedAnything && result.fullText.isNotBlank()) {
                        emittedAnything = true
                        emit(result.fullText)
                    }
                }
                return@flow
            } catch (e: SocketTimeoutException) {
                lastError = IllegalStateException("Request timed out after ${clampedTimeout}s. Tap Retry to try again.")
                if (allowInternalRetry && !emittedAnything && attempt == 1) {
                    delay(400)
                    continue
                }
                throw lastError!!
            } catch (e: Exception) {
                if (call.isCanceled()) throw e
                throw e
            } finally {
                activeCall.compareAndSet(call, null)
            }
        }
        throw (lastError ?: IllegalStateException("Unable to reach Custom API endpoint."))
    }.flowOn(Dispatchers.IO)

    fun streamWithFailover(
        router: ProviderRouter,
        candidates: List<SavedProviderProfile>,
        resolveApiKey: (SavedProviderProfile) -> String,
        systemInstruction: String,
        history: List<ChatMessage>,
        attachment: ChatAttachment? = null,
        onProviderSwitched: (profile: SavedProviderProfile, isFailover: Boolean) -> Unit = { _, _ -> },
        overrideTimeoutSeconds: Int? = null,
        maxTokens: Int? = null,
        temperature: Double? = null,
        onToolCall: (suspend (ToolCallRequest) -> ToolCallResult)? = null
    ): Flow<String> = flow {
        if (candidates.isEmpty()) {
            throw ProviderChainExhaustedException("Add and enable at least one provider in AI Provider to start chatting.")
        }

        var lastError: Throwable? = null
        val hasMultiple = candidates.size > 1
        var attemptedAny = false

        for ((index, profile) in candidates.withIndex()) {
            val apiKey = resolveApiKey(profile)
            val isFailover = index > 0 && attemptedAny
            if (isFailover) {
                onProviderSwitched(profile, true)
            }
            attemptedAny = true
            var emittedFromThisProvider = false

            try {
                val flowForProfile = if (profile.apiMode == ApiMode.CUSTOM) {
                    streamCustomReply(
                        baseUrl = profile.baseUrl,
                        apiKey = apiKey,
                        modelId = profile.modelId,
                        protocol = profile.protocol,
                        customHeaders = profile.customHeaders,
                        timeoutSeconds = profile.timeoutSeconds,
                        systemInstruction = systemInstruction,
                        history = history,
                        attachment = attachment,
                        allowInternalRetry = !hasMultiple,
                        overrideTimeoutSeconds = overrideTimeoutSeconds,
                        maxTokens = maxTokens,
                        temperature = temperature,
                        onToolCall = onToolCall
                    )
                } else {
                    streamReply(
                        provider = profile.directProvider,
                        apiMode = ApiMode.DIRECT,
                        customBaseUrl = "",
                        apiKey = apiKey,
                        model = profile.resolveChatModel(),
                        fallbackModels = emptyList(),
                        systemInstruction = systemInstruction,
                        history = history,
                        attachment = attachment,
                        allowInternalRetry = !hasMultiple,
                        overrideTimeoutSeconds = overrideTimeoutSeconds,
                        maxTokens = maxTokens,
                        temperature = temperature,
                        onToolCall = onToolCall
                    )
                }

                flowForProfile.collect { delta ->
                    emittedFromThisProvider = true
                    emit(delta)
                }
                router.clearCooldown(profile.id)
                return@flow
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                val shouldFailover = !emittedFromThisProvider &&
                    hasMultiple &&
                    index < candidates.lastIndex &&
                    ProviderRouter.isFailoverError(e)

                if (ProviderRouter.isFailoverError(e)) {
                    router.markExhausted(profile.id, e.message.orEmpty())
                }

                if (shouldFailover) {
                    continue
                } else {
                    throw e
                }
            }
        }

        throw ProviderChainExhaustedException(
            message = lastError?.message?.takeIf { it.isNotBlank() }
                ?: "All enabled providers are temporarily unavailable.",
            lastCause = lastError
        )
    }.flowOn(Dispatchers.IO)

    private suspend fun readResponseBody(
        protocol: CustomApiProtocol,
        contentType: String,
        byteStream: java.io.InputStream?,
        bufferForToolFallback: Boolean,
        onChunk: suspend (String) -> Unit
    ): StreamingTurnResult {
        val stream = byteStream ?: throw IllegalStateException("Empty response from API.")
        val isExplicitJson = contentType.contains("application/json", ignoreCase = true) &&
            !contentType.contains("text/event-stream", ignoreCase = true)

        val collectedText = StringBuilder()
        val nativeToolCalls = mutableListOf<ToolCallRequest>()

        // OpenAI streaming tool_calls accumulator (index -> Pair<id/name, argsBuilder>)
        val openAiToolAccum = mutableMapOf<Int, Triple<String, String, StringBuilder>>()
        // Anthropic streaming tool_use accumulator
        var activeAnthropicToolId = ""
        var activeAnthropicToolName = ""
        val activeAnthropicToolArgs = StringBuilder()

        var emittedAny = false
        var decidedStreamText = !bufferForToolFallback

        suspend fun emitOrBuffer(chunk: String) {
            if (chunk.isEmpty()) return
            collectedText.append(chunk)
            if (!decidedStreamText) {
                val trimmedStart = collectedText.toString().trimStart()
                // If response starts like JSON tool fallback, hold briefly so raw JSON doesn't flash in UI.
                if (trimmedStart.startsWith("{") || trimmedStart.startsWith("```")) {
                    if (collectedText.length < 1200) return
                }
                decidedStreamText = true
                emittedAny = true
                onChunk(collectedText.toString())
            } else {
                emittedAny = true
                onChunk(chunk)
            }
        }

        if (isExplicitJson && protocol != CustomApiProtocol.OLLAMA_LOCAL) {
            val fullRaw = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            nativeToolCalls += extractNonStreamingToolCalls(protocol, fullRaw)
            val text = extractNonStreamingText(protocol, fullRaw)
            if (text.isNotEmpty()) {
                collectedText.append(text)
                if (!bufferForToolFallback) {
                    emittedAny = true
                    onChunk(text)
                }
            } else if (nativeToolCalls.isEmpty()) {
                val err = parseErrorMessage(fullRaw)
                if (!err.isNullOrBlank()) throw IllegalStateException(err)
            }
            return StreamingTurnResult(emittedAny, collectedText.toString(), nativeToolCalls)
        }

        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
            val rawFallback = StringBuilder()
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val current = line ?: continue
                val trimmed = current.trim()
                if (trimmed.isEmpty()) continue

                if (protocol == CustomApiProtocol.OLLAMA_LOCAL && !trimmed.startsWith("data:")) {
                    val delta = extractOllamaDelta(trimmed)
                    if (!delta.isNullOrEmpty()) emitOrBuffer(delta)
                    continue
                }

                if (trimmed.startsWith("data:")) {
                    val payload = trimmed.removePrefix("data:").trim()
                    if (payload.isEmpty() || payload == "[DONE]") continue
                    val obj = try { JSONObject(payload) } catch (_: Exception) { null } ?: continue

                    when (protocol) {
                        CustomApiProtocol.GOOGLE_GEMINI -> {
                            val parts = obj.optJSONArray("candidates")
                                ?.optJSONObject(0)
                                ?.optJSONObject("content")
                                ?.optJSONArray("parts")
                            if (parts != null) {
                                for (i in 0 until parts.length()) {
                                    val part = parts.optJSONObject(i) ?: continue
                                    part.optJSONObject("functionCall")?.let { fc ->
                                        val name = fc.optString("name").trim()
                                        if (name.isNotEmpty()) {
                                            nativeToolCalls += ToolCallRequest(
                                                callId = "gem_${nativeToolCalls.size}",
                                                name = name,
                                                argumentsJson = fc.optJSONObject("args")?.toString() ?: "{}"
                                            )
                                        }
                                    }
                                    val t = part.optString("text")
                                    if (t.isNotEmpty()) emitOrBuffer(t)
                                }
                            }
                        }
                        CustomApiProtocol.ANTHROPIC_CLAUDE -> {
                            val type = obj.optString("type")
                            if (type == "content_block_start") {
                                val block = obj.optJSONObject("content_block")
                                if (block?.optString("type") == "tool_use") {
                                    activeAnthropicToolId = block.optString("id").ifBlank { "anth_${nativeToolCalls.size}" }
                                    activeAnthropicToolName = block.optString("name").trim()
                                    activeAnthropicToolArgs.setLength(0)
                                }
                            } else if (type == "content_block_delta") {
                                val deltaObj = obj.optJSONObject("delta")
                                when (deltaObj?.optString("type")) {
                                    "input_json_delta" -> activeAnthropicToolArgs.append(deltaObj.optString("partial_json"))
                                    else -> {
                                        val text = deltaObj?.optString("text").orEmpty()
                                        if (text.isNotEmpty()) emitOrBuffer(text)
                                    }
                                }
                            } else if (type == "content_block_stop" && activeAnthropicToolName.isNotEmpty()) {
                                nativeToolCalls += ToolCallRequest(
                                    callId = activeAnthropicToolId,
                                    name = activeAnthropicToolName,
                                    argumentsJson = activeAnthropicToolArgs.toString().ifBlank { "{}" }
                                )
                                activeAnthropicToolName = ""
                                activeAnthropicToolArgs.setLength(0)
                            }
                        }
                        CustomApiProtocol.OLLAMA_LOCAL -> {
                            extractOllamaDelta(payload)?.let { emitOrBuffer(it) }
                        }
                        CustomApiProtocol.OPENAI_COMPATIBLE, CustomApiProtocol.AUTO_DETECT -> {
                            val deltaObj = obj.optJSONArray("choices")
                                ?.optJSONObject(0)
                                ?.optJSONObject("delta")
                            deltaObj?.optJSONArray("tool_calls")?.let { tcArr ->
                                for (i in 0 until tcArr.length()) {
                                    val tc = tcArr.optJSONObject(i) ?: continue
                                    val idx = tc.optInt("index", i)
                                    val id = tc.optString("id")
                                    val fn = tc.optJSONObject("function")
                                    val fnName = fn?.optString("name").orEmpty()
                                    val fnArgs = fn?.optString("arguments").orEmpty()
                                    val prev = openAiToolAccum[idx]
                                    val mergedId = id.ifBlank { prev?.first ?: "oai_$idx" }
                                    val mergedName = fnName.ifBlank { prev?.second.orEmpty() }
                                    val sb = prev?.third ?: StringBuilder()
                                    sb.append(fnArgs)
                                    openAiToolAccum[idx] = Triple(mergedId, mergedName, sb)
                                }
                            }
                            val text = deltaObj?.optString("content").orEmpty()
                            if (text.isNotEmpty()) emitOrBuffer(text)
                        }
                    }
                } else if (collectedText.isEmpty()) {
                    rawFallback.append(current)
                }
            }

            if (openAiToolAccum.isNotEmpty()) {
                openAiToolAccum.entries.sortedBy { it.key }.forEach { (_, triple) ->
                    if (triple.second.isNotBlank()) {
                        nativeToolCalls += ToolCallRequest(
                            callId = triple.first,
                            name = triple.second,
                            argumentsJson = triple.third.toString().ifBlank { "{}" }
                        )
                    }
                }
            }

            if (collectedText.isEmpty() && nativeToolCalls.isEmpty() && rawFallback.isNotEmpty()) {
                val rawStr = rawFallback.toString()
                nativeToolCalls += extractNonStreamingToolCalls(protocol, rawStr)
                val fallbackText = extractNonStreamingText(protocol, rawStr)
                if (fallbackText.isNotEmpty()) {
                    collectedText.append(fallbackText)
                    if (!bufferForToolFallback) {
                        emittedAny = true
                        onChunk(fallbackText)
                    }
                }
            }
        }

        return StreamingTurnResult(emittedAny, collectedText.toString(), nativeToolCalls)
    }

    private fun extractNonStreamingToolCalls(protocol: CustomApiProtocol, rawJson: String): List<ToolCallRequest> {
        val result = mutableListOf<ToolCallRequest>()
        try {
            val obj = JSONObject(rawJson)
            when (protocol) {
                CustomApiProtocol.GOOGLE_GEMINI -> {
                    val parts = obj.optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val fc = parts.optJSONObject(i)?.optJSONObject("functionCall") ?: continue
                            val name = fc.optString("name").trim()
                            if (name.isNotEmpty()) {
                                result += ToolCallRequest("gem_$i", name, fc.optJSONObject("args")?.toString() ?: "{}")
                            }
                        }
                    }
                }
                CustomApiProtocol.ANTHROPIC_CLAUDE -> {
                    val content = obj.optJSONArray("content")
                    if (content != null) {
                        for (i in 0 until content.length()) {
                            val b = content.optJSONObject(i) ?: continue
                            if (b.optString("type") == "tool_use") {
                                val name = b.optString("name").trim()
                                if (name.isNotEmpty()) {
                                    result += ToolCallRequest(
                                        b.optString("id").ifBlank { "anth_$i" },
                                        name,
                                        b.optJSONObject("input")?.toString() ?: "{}"
                                    )
                                }
                            }
                        }
                    }
                }
                CustomApiProtocol.OPENAI_COMPATIBLE, CustomApiProtocol.AUTO_DETECT -> {
                    val tcs = obj.optJSONArray("choices")
                        ?.optJSONObject(0)
                        ?.optJSONObject("message")
                        ?.optJSONArray("tool_calls")
                    if (tcs != null) {
                        for (i in 0 until tcs.length()) {
                            val tc = tcs.optJSONObject(i) ?: continue
                            val fn = tc.optJSONObject("function") ?: continue
                            val name = fn.optString("name").trim()
                            if (name.isNotEmpty()) {
                                result += ToolCallRequest(
                                    tc.optString("id").ifBlank { "oai_$i" },
                                    name,
                                    fn.optString("arguments").ifBlank { "{}" }
                                )
                            }
                        }
                    }
                }
                CustomApiProtocol.OLLAMA_LOCAL -> Unit
            }
        } catch (_: Exception) {
        }
        return result
    }

    private fun buildProtocolRequest(
        protocol: CustomApiProtocol,
        baseUrl: String,
        apiKey: String,
        model: String,
        systemInstruction: String,
        history: List<ChatMessage>,
        attachment: ChatAttachment?,
        customHeaders: List<CustomHeader>,
        includeTools: Boolean,
        maxTokens: Int? = null,
        temperature: Double? = null
    ): Request = when (protocol) {
        CustomApiProtocol.GOOGLE_GEMINI -> buildGeminiRequest(
            baseUrl, apiKey, model, systemInstruction, history, attachment, customHeaders, includeTools, maxTokens, temperature
        )
        CustomApiProtocol.ANTHROPIC_CLAUDE -> buildAnthropicRequest(
            baseUrl, apiKey, model, systemInstruction, history, attachment, customHeaders, includeTools, maxTokens, temperature
        )
        CustomApiProtocol.OLLAMA_LOCAL -> buildOllamaRequest(
            baseUrl, apiKey, model, systemInstruction, history, attachment, customHeaders, maxTokens, temperature
        )
        CustomApiProtocol.OPENAI_COMPATIBLE, CustomApiProtocol.AUTO_DETECT -> buildOpenAiCompatibleRequest(
            baseUrl, apiKey, model, systemInstruction, history, attachment, customHeaders, includeTools, maxTokens, temperature
        )
    }

    private fun buildGeminiRequest(
        baseUrl: String,
        apiKey: String,
        model: String,
        systemInstruction: String,
        history: List<ChatMessage>,
        attachment: ChatAttachment?,
        customHeaders: List<CustomHeader>,
        includeTools: Boolean,
        maxTokens: Int? = null,
        temperature: Double? = null
    ): Request {
        val root = CustomApiProtocol.normalizeBaseUrl(baseUrl).removeSuffix("/v1beta").removeSuffix("/v1")
        val cleanModel = model.removePrefix("models/").ifBlank { VoiceProvider.GOOGLE_GEMINI.defaultChatModel }
        val keySuffix = if (apiKey.isNotEmpty()) "&key=${URLEncoder.encode(apiKey, "UTF-8")}" else ""
        val url = "$root/v1beta/models/$cleanModel:streamGenerateContent?alt=sse$keySuffix"

        val contents = JSONArray()
        val usableHistory = history.filter { !it.isError && (it.text.isNotBlank() || it.attachmentName != null) }
        usableHistory.forEachIndexed { index, msg ->
            val parts = JSONArray()
            val isLastUser = index == usableHistory.lastIndex && msg.role == ChatRole.USER
            if (isLastUser && attachment != null) {
                if ((attachment.isImage || attachment.mimeType == "application/pdf") && !attachment.base64Data.isNullOrBlank()) {
                    parts.put(
                        JSONObject().put(
                            "inlineData",
                            JSONObject()
                                .put("mimeType", attachment.mimeType)
                                .put("data", attachment.base64Data)
                        )
                    )
                } else if (!attachment.textContent.isNullOrBlank()) {
                    parts.put(
                        JSONObject().put(
                            "text",
                            "[Attached file: ${attachment.displayName}]\n${attachment.textContent}"
                        )
                    )
                }
            }
            if (msg.text.isNotBlank()) {
                parts.put(JSONObject().put("text", msg.text))
            }
            if (parts.length() > 0) {
                contents.put(
                    JSONObject()
                        .put("role", if (msg.role == ChatRole.USER) "user" else "model")
                        .put("parts", parts)
                )
            }
        }

        val json = JSONObject().apply {
            put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction))))
            put("contents", contents)
            put(
                "generationConfig",
                JSONObject().apply {
                    put("temperature", temperature ?: 0.7)
                    if (maxTokens != null && maxTokens > 0) put("maxOutputTokens", maxTokens)
                }
            )
            if (includeTools) {
                put("tools", VesperToolRegistry.toGeminiToolsArray())
            }
        }

        return applyCustomHeaders(
            Request.Builder().url(url).post(json.toString().toRequestBody(JSON_MEDIA_TYPE)),
            customHeaders
        ).build()
    }

    private fun buildOpenAiCompatibleRequest(
        baseUrl: String,
        apiKey: String,
        model: String,
        systemInstruction: String,
        history: List<ChatMessage>,
        attachment: ChatAttachment?,
        customHeaders: List<CustomHeader>,
        includeTools: Boolean,
        maxTokens: Int? = null,
        temperature: Double? = null
    ): Request {
        val v1Root = CustomApiProtocol.openAiV1Root(baseUrl)
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", systemInstruction))

        val usableHistory = history.filter { !it.isError && (it.text.isNotBlank() || it.attachmentName != null) }
        usableHistory.forEachIndexed { index, msg ->
            val role = if (msg.role == ChatRole.USER) "user" else "assistant"
            val isLastUser = index == usableHistory.lastIndex && msg.role == ChatRole.USER
            if (isLastUser && attachment != null && attachment.isImage && !attachment.base64Data.isNullOrBlank()) {
                val contentArr = JSONArray()
                if (msg.text.isNotBlank()) {
                    contentArr.put(JSONObject().put("type", "text").put("text", msg.text))
                }
                contentArr.put(
                    JSONObject()
                        .put("type", "image_url")
                        .put(
                            "image_url",
                            JSONObject().put("url", "data:${attachment.mimeType};base64,${attachment.base64Data}")
                        )
                )
                messages.put(JSONObject().put("role", role).put("content", contentArr))
            } else {
                val text = buildString {
                    if (isLastUser && attachment != null && !attachment.textContent.isNullOrBlank()) {
                        append("[Attached file: ").append(attachment.displayName).append("]\n")
                        append(attachment.textContent).append("\n\n")
                    }
                    append(msg.text)
                }.trim()
                if (text.isNotEmpty()) {
                    messages.put(JSONObject().put("role", role).put("content", text))
                }
            }
        }

        val json = JSONObject().apply {
            put("model", model)
            put("stream", true)
            put("messages", messages)
            if (temperature != null) put("temperature", temperature)
            if (maxTokens != null && maxTokens > 0) put("max_tokens", maxTokens)
            if (includeTools) {
                put("tools", VesperToolRegistry.toOpenAiChatToolsArray())
                put("tool_choice", "auto")
            }
        }

        val builder = Request.Builder()
            .url("$v1Root/chat/completions")
            .post(json.toString().toRequestBody(JSON_MEDIA_TYPE))
        if (apiKey.isNotEmpty()) {
            builder.addHeader("Authorization", "Bearer $apiKey")
        }
        return applyCustomHeaders(builder, customHeaders).build()
    }

    private fun buildAnthropicRequest(
        baseUrl: String,
        apiKey: String,
        model: String,
        systemInstruction: String,
        history: List<ChatMessage>,
        attachment: ChatAttachment?,
        customHeaders: List<CustomHeader>,
        includeTools: Boolean,
        maxTokens: Int? = null,
        temperature: Double? = null
    ): Request {
        val root = CustomApiProtocol.normalizeBaseUrl(baseUrl).removeSuffix("/v1")
        val messages = JSONArray()
        val usableHistory = history.filter { !it.isError && (it.text.isNotBlank() || it.attachmentName != null) }
        usableHistory.forEachIndexed { index, msg ->
            val role = if (msg.role == ChatRole.USER) "user" else "assistant"
            val isLastUser = index == usableHistory.lastIndex && msg.role == ChatRole.USER
            if (isLastUser && attachment != null && attachment.isImage && !attachment.base64Data.isNullOrBlank()) {
                val contentArr = JSONArray().put(
                    JSONObject()
                        .put("type", "image")
                        .put(
                            "source",
                            JSONObject()
                                .put("type", "base64")
                                .put("media_type", attachment.mimeType)
                                .put("data", attachment.base64Data)
                        )
                )
                if (msg.text.isNotBlank()) {
                    contentArr.put(JSONObject().put("type", "text").put("text", msg.text))
                }
                messages.put(JSONObject().put("role", role).put("content", contentArr))
            } else {
                val text = buildString {
                    if (isLastUser && attachment != null && !attachment.textContent.isNullOrBlank()) {
                        append("[Attached file: ").append(attachment.displayName).append("]\n")
                        append(attachment.textContent).append("\n\n")
                    }
                    append(msg.text)
                }.trim()
                if (text.isNotEmpty()) {
                    messages.put(JSONObject().put("role", role).put("content", text))
                }
            }
        }

        val json = JSONObject().apply {
            put("model", model.ifBlank { VoiceProvider.ANTHROPIC.defaultChatModel })
            put("max_tokens", maxTokens?.coerceIn(64, 4096) ?: 2048)
            if (temperature != null) put("temperature", temperature)
            put("stream", true)
            put("system", systemInstruction)
            put("messages", messages)
            if (includeTools) {
                put("tools", VesperToolRegistry.toAnthropicToolsArray())
            }
        }

        val builder = Request.Builder()
            .url("$root/v1/messages")
            .addHeader("anthropic-version", "2023-06-01")
            .post(json.toString().toRequestBody(JSON_MEDIA_TYPE))
        if (apiKey.isNotEmpty()) {
            builder.addHeader("x-api-key", apiKey)
        }
        return applyCustomHeaders(builder, customHeaders).build()
    }

    private fun buildOllamaRequest(
        baseUrl: String,
        apiKey: String,
        model: String,
        systemInstruction: String,
        history: List<ChatMessage>,
        attachment: ChatAttachment?,
        customHeaders: List<CustomHeader>,
        maxTokens: Int? = null,
        temperature: Double? = null
    ): Request {
        val root = CustomApiProtocol.ollamaRoot(baseUrl)
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", systemInstruction))

        val usableHistory = history.filter { !it.isError && (it.text.isNotBlank() || it.attachmentName != null) }
        usableHistory.forEachIndexed { index, msg ->
            val role = if (msg.role == ChatRole.USER) "user" else "assistant"
            val isLastUser = index == usableHistory.lastIndex && msg.role == ChatRole.USER
            val text = buildString {
                if (isLastUser && attachment != null && !attachment.textContent.isNullOrBlank()) {
                    append("[Attached file: ").append(attachment.displayName).append("]\n")
                    append(attachment.textContent).append("\n\n")
                }
                append(msg.text)
            }.trim()

            val obj = JSONObject().put("role", role).put("content", text)
            if (isLastUser && attachment != null && attachment.isImage && !attachment.base64Data.isNullOrBlank()) {
                obj.put("images", JSONArray().put(attachment.base64Data))
            }
            messages.put(obj)
        }

        val json = JSONObject().apply {
            put("model", model)
            put("stream", true)
            put("messages", messages)
            if (temperature != null || maxTokens != null) {
                put("options", JSONObject().apply {
                    if (temperature != null) put("temperature", temperature)
                    if (maxTokens != null && maxTokens > 0) put("num_predict", maxTokens)
                })
            }
        }

        val builder = Request.Builder()
            .url("$root/api/chat")
            .post(json.toString().toRequestBody(JSON_MEDIA_TYPE))
        if (apiKey.isNotEmpty()) {
            builder.addHeader("Authorization", "Bearer $apiKey")
        }
        return applyCustomHeaders(builder, customHeaders).build()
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

    private fun extractOllamaDelta(jsonLine: String): String? = try {
        val obj = JSONObject(jsonLine)
        obj.optJSONObject("message")?.optString("content")?.takeIf { it.isNotEmpty() }
            ?: obj.optString("response").takeIf { it.isNotEmpty() }
    } catch (_: Exception) {
        null
    }

    private fun extractNonStreamingText(protocol: CustomApiProtocol, rawJson: String): String = try {
        val obj = JSONObject(rawJson)
        when (protocol) {
            CustomApiProtocol.GOOGLE_GEMINI -> {
                val parts = obj.optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                buildString {
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            append(parts.optJSONObject(i)?.optString("text").orEmpty())
                        }
                    }
                }
            }
            CustomApiProtocol.ANTHROPIC_CLAUDE -> {
                val content = obj.optJSONArray("content")
                buildString {
                    if (content != null) {
                        for (i in 0 until content.length()) {
                            append(content.optJSONObject(i)?.optString("text").orEmpty())
                        }
                    }
                }
            }
            CustomApiProtocol.OLLAMA_LOCAL -> extractOllamaDelta(rawJson).orEmpty()
            CustomApiProtocol.OPENAI_COMPATIBLE, CustomApiProtocol.AUTO_DETECT -> {
                obj.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    .orEmpty()
            }
        }
    } catch (_: Exception) {
        ""
    }

    private fun parseErrorMessage(raw: String): String? = try {
        val obj = JSONObject(raw)
        obj.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
            ?: obj.optString("message").takeIf { it.isNotBlank() }
            ?: obj.optString("error").takeIf { it.isNotBlank() && !it.startsWith("{") }
    } catch (_: Exception) {
        null
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        /**
         * Parses third-party REST JSON tool fallback replies of shape:
         * `{"vesper_tool":"open_app","arguments":{"app_name":"YouTube"}}`
         */
        fun parseFallbackToolCallJson(rawText: String): ToolCallRequest? {
            val jsonSlice = PhoneControlEngine.extractBalancedJsonObject(rawText) ?: return null
            return try {
                val obj = JSONObject(jsonSlice)
                val toolName = obj.optString("vesper_tool").trim()
                if (toolName.isEmpty() || toolName !in VesperToolRegistry.toolNames) return null
                val argsObj = obj.optJSONObject("arguments") ?: JSONObject()
                ToolCallRequest(
                    callId = "fallback_${System.currentTimeMillis()}",
                    name = toolName,
                    argumentsJson = argsObj.toString()
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}
