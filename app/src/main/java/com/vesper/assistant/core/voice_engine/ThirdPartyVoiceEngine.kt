package com.vesper.assistant.core.voice_engine

import android.content.Context
import android.util.Base64
import android.util.Log
import com.vesper.assistant.core.chat_engine.ChatEngine
import com.vesper.assistant.core.chat_engine.ChatMessage
import com.vesper.assistant.core.chat_engine.ChatRole
import com.vesper.assistant.core.config.CustomApiProtocol
import com.vesper.assistant.core.config.VoiceProvider
import com.vesper.assistant.core.phone_control.ToolCallRequest
import com.vesper.assistant.core.phone_control.ToolCallResult
import com.vesper.assistant.core.phone_control.VesperToolRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Full streaming REST voice pipeline for standard third-party Custom API providers
 * (OpenRouter, Groq, DeepSeek, Together, LM Studio, Ollama, Anthropic proxies, etc.).
 *
 * Pipeline:
 * 1. Capture 16kHz PCM16 mic with hardware AEC + VAD (~900ms silence end-of-speech) + instant barge-in.
 * 2. STT via /audio/transcriptions (override endpoint -> Groq/OpenAI-compatible custom -> saved Direct OpenAI key).
 * 3. Brain via ChatEngine.streamCustomReply(...) streaming natural spoken sentences.
 * 4. TTS via AI API ONLY (/audio/speech PCM OR Gemini Audio API fallback) — strictly zero system TTS.
 */
class ThirdPartyVoiceEngine(
    private val context: Context
) : VoiceEngine {

    override val provider: VoiceProvider = VoiceProvider.OPENAI

    private val httpClient = com.vesper.assistant.core.config.VesperHttpClient.withReadTimeout(30)

    private val chatEngine = ChatEngine()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var audioPipeline: AudioPipeline? = null
    private var activeConfig: VoiceEngineConfig? = null
    private var callbacks: VoiceEngineCallbacks? = null
    private var turnJob: Job? = null

    private val isStopped = AtomicBoolean(true)
    private val isMuted = AtomicBoolean(false)
    private val isAutomationPaused = AtomicBoolean(false)
    private val isPhoneCallPaused = AtomicBoolean(false)
    private val isSpeaking = AtomicBoolean(false)
    private val isProcessingTurn = AtomicBoolean(false)
    private val bargeInFrames = AtomicInteger(0)

    @Volatile private var outputVolume: Float = 1.0f
    @Volatile private var speechSpeed: Float = 1.0f

    private val utteranceLock = Any()
    private var utteranceStream = ByteArrayOutputStream()
    private var speechActive = false
    private var lastVoiceMs = 0L
    private var speechStartMs = 0L

    private val conversationHistory = mutableListOf<ChatMessage>()

    private data class VoiceEndpointAuth(
        val baseUrl: String,
        val apiKey: String,
        val isGeminiTts: Boolean = false,
        val sttModel: String = "whisper-1"
    )

    override fun start(config: VoiceEngineConfig, callbacks: VoiceEngineCallbacks) {
        stop()
        this.activeConfig = config
        this.callbacks = callbacks
        this.isStopped.set(false)
        this.isMuted.set(false)
        this.isAutomationPaused.set(false)
        this.isSpeaking.set(false)
        this.isProcessingTurn.set(false)
        this.outputVolume = config.outputVolume.coerceIn(0f, 1f)
        this.speechSpeed = config.speechSpeed.coerceIn(0.75f, 1.50f)
        this.conversationHistory.clear()

        // Verify upfront that both an API STT endpoint and an API TTS endpoint exist (zero system TTS).
        val sttAuth = resolveSttEndpoint(config)
        val ttsAuth = resolveTtsEndpoint(config)
        if (sttAuth == null || ttsAuth == null) {
            val missing = when {
                sttAuth == null && ttsAuth == null -> "speech-to-text and voice API"
                sttAuth == null -> "speech-to-text API"
                else -> "AI voice API"
            }
            callbacks.onStateChanged(
                VoiceCallState.Error(
                    "No $missing key configured for this Custom API. Add a Voice/TTS Endpoint Override in Advanced API Configuration, or save an OpenAI/Gemini key in Direct API.",
                    isAuthError = true
                )
            )
            return
        }

        val pipeline = AudioPipeline(
            context = context,
            inputSampleRate = INPUT_SAMPLE_RATE,
            outputSampleRate = OUTPUT_SAMPLE_RATE,
            onMicChunk = { pcmBytes, rms -> handleMicChunk(pcmBytes, rms) },
            onOutputAmplitude = { rms -> callbacks.onOutputAmplitude(rms) }
        )
        pipeline.setOutputVolume(outputVolume)
        pipeline.setSpeechSpeed(speechSpeed)
        pipeline.setCallPaused(isPhoneCallPaused.get())
        if (!pipeline.start()) {
            callbacks.onStateChanged(VoiceCallState.Error("Microphone unavailable. Check permission."))
            return
        }
        audioPipeline = pipeline
        callbacks.onStateChanged(VoiceCallState.Listening)
    }

    private fun resolveSttEndpoint(config: VoiceEngineConfig): VoiceEndpointAuth? {
        val override = CustomApiProtocol.normalizeBaseUrl(config.voiceEndpointOverride)
        if (override.isNotEmpty()) {
            val key = config.apiKey.ifBlank { config.fallbackOpenAiKey }
            return VoiceEndpointAuth(
                baseUrl = CustomApiProtocol.openAiV1Root(override),
                apiKey = key,
                sttModel = if (override.contains("groq", ignoreCase = true)) "whisper-large-v3-turbo" else "whisper-1"
            )
        }
        val lowerCustom = config.customBaseUrl.lowercase()
        if (lowerCustom.contains("groq.com") && config.apiKey.isNotBlank()) {
            return VoiceEndpointAuth(
                baseUrl = CustomApiProtocol.openAiV1Root(config.customBaseUrl),
                apiKey = config.apiKey,
                sttModel = "whisper-large-v3-turbo"
            )
        }
        if (lowerCustom.contains("api.openai.com") && config.apiKey.isNotBlank()) {
            return VoiceEndpointAuth(
                baseUrl = CustomApiProtocol.openAiV1Root(config.customBaseUrl),
                apiKey = config.apiKey,
                sttModel = "whisper-1"
            )
        }
        if (config.fallbackOpenAiKey.isNotBlank()) {
            return VoiceEndpointAuth(
                baseUrl = "https://api.openai.com/v1",
                apiKey = config.fallbackOpenAiKey,
                sttModel = "whisper-1"
            )
        }
        return null
    }

    private fun resolveTtsEndpoint(config: VoiceEngineConfig): VoiceEndpointAuth? {
        val override = CustomApiProtocol.normalizeBaseUrl(config.voiceEndpointOverride)
        if (override.isNotEmpty()) {
            val key = config.apiKey.ifBlank { config.fallbackOpenAiKey }
            return VoiceEndpointAuth(
                baseUrl = CustomApiProtocol.openAiV1Root(override),
                apiKey = key,
                isGeminiTts = false
            )
        }
        if (config.customBaseUrl.contains("api.openai.com", ignoreCase = true) && config.apiKey.isNotBlank()) {
            return VoiceEndpointAuth(
                baseUrl = CustomApiProtocol.openAiV1Root(config.customBaseUrl),
                apiKey = config.apiKey,
                isGeminiTts = false
            )
        }
        if (config.fallbackOpenAiKey.isNotBlank()) {
            return VoiceEndpointAuth(
                baseUrl = "https://api.openai.com/v1",
                apiKey = config.fallbackOpenAiKey,
                isGeminiTts = false
            )
        }
        if (config.fallbackGeminiKey.isNotBlank()) {
            return VoiceEndpointAuth(
                baseUrl = "https://generativelanguage.googleapis.com",
                apiKey = config.fallbackGeminiKey,
                isGeminiTts = true
            )
        }
        return null
    }

    private fun handleMicChunk(pcmBytes: ByteArray, rms: Float) {
        if (isStopped.get()) return
        if (isAutomationPaused.get()) {
            bargeInFrames.set(0)
            callbacks?.onInputAmplitude(0f)
            return
        }
        callbacks?.onInputAmplitude(rms)
        if (pcmBytes.isEmpty() || isMuted.get()) {
            bargeInFrames.set(0)
            return
        }

        val now = System.currentTimeMillis()

        // Instant barge-in cancellation if user talks over AI speech output
        if (isSpeaking.get() || isProcessingTurn.get()) {
            if (rms >= BARGE_IN_RMS_THRESHOLD) {
                if (bargeInFrames.incrementAndGet() >= BARGE_IN_FRAMES_REQUIRED) {
                    bargeInFrames.set(0)
                    cancelActiveTurn()
                    callbacks?.onBargeIn()
                    callbacks?.onStateChanged(VoiceCallState.Listening)
                }
            } else {
                bargeInFrames.set(0)
            }
            if (isSpeaking.get() || isProcessingTurn.get()) return
        }

        var completedAudio: ByteArray? = null
        synchronized(utteranceLock) {
            if (rms >= SPEECH_ONSET_RMS_THRESHOLD) {
                if (!speechActive) {
                    speechActive = true
                    speechStartMs = now
                    utteranceStream.reset()
                }
                lastVoiceMs = now
                if (utteranceStream.size() < MAX_UTTERANCE_BYTES) {
                    utteranceStream.write(pcmBytes)
                }
            } else if (speechActive) {
                if (utteranceStream.size() < MAX_UTTERANCE_BYTES) {
                    utteranceStream.write(pcmBytes)
                }
                val silenceElapsed = now - lastVoiceMs
                val totalElapsed = now - speechStartMs
                if (silenceElapsed >= VAD_SILENCE_MS) {
                    speechActive = false
                    if (totalElapsed >= MIN_UTTERANCE_MS && utteranceStream.size() > 6400) {
                        completedAudio = utteranceStream.toByteArray()
                    }
                    utteranceStream.reset()
                }
            }
        }

        completedAudio?.let { pcm -> launchTurn(pcm) }
    }

    private fun cancelActiveTurn() {
        turnJob?.cancel()
        turnJob = null
        chatEngine.cancelActive()
        isSpeaking.set(false)
        isProcessingTurn.set(false)
        audioPipeline?.flushPlayback()
    }

    private fun launchTurn(pcm16Bytes: ByteArray) {
        val cfg = activeConfig ?: return
        val sttAuth = resolveSttEndpoint(cfg) ?: return
        val ttsAuth = resolveTtsEndpoint(cfg) ?: return

        isProcessingTurn.set(true)
        callbacks?.onStateChanged(VoiceCallState.Thinking)

        turnJob?.cancel()
        turnJob = scope.launch {
            try {
                // Step 2: STT transcription
                val userText = transcribePcm16(pcm16Bytes, sttAuth)
                if (!isActive || isStopped.get()) return@launch
                if (userText.isBlank()) {
                    isProcessingTurn.set(false)
                    callbacks?.onStateChanged(VoiceCallState.Listening)
                    return@launch
                }

                callbacks?.onUserTranscript(userText, append = false, isFinal = true)
                conversationHistory.add(ChatMessage(role = ChatRole.USER, text = userText))
                if (conversationHistory.size > 16) conversationHistory.removeAt(0)

                // Step 3: Stream brain response & split into spoken sentences
                val sentenceBuffer = StringBuilder()
                val fullReply = StringBuilder()

                val toolBridge: (suspend (ToolCallRequest) -> ToolCallResult)? = callbacks?.let { cb ->
                    { req ->
                        val deferred = CompletableDeferred<ToolCallResult>()
                        cb.onToolCall(req) { res -> deferred.complete(res) }
                        deferred.await()
                    }
                }
                val enrichedInstruction = cfg.systemInstruction + "\n\n" + VesperToolRegistry.toCompactPromptFallback()
                val sentenceQueue = kotlinx.coroutines.channels.Channel<String>(
                    capacity = kotlinx.coroutines.channels.Channel.UNLIMITED
                )
                val ttsConsumerJob = launch {
                    for (sentence in sentenceQueue) {
                        if (!isActive || isStopped.get()) break
                        speakSentence(sentence, cfg, ttsAuth)
                    }
                }

                try {
                    chatEngine.streamCustomReply(
                        baseUrl = cfg.customBaseUrl,
                        apiKey = cfg.apiKey,
                        modelId = cfg.model,
                        protocol = cfg.customProtocol,
                        customHeaders = cfg.customHeaders,
                        timeoutSeconds = cfg.timeoutSeconds,
                        systemInstruction = enrichedInstruction,
                        history = conversationHistory.toList(),
                        onToolCall = toolBridge
                    ).collect { delta ->
                        if (!isActive || isStopped.get()) return@collect
                        fullReply.append(delta)
                        sentenceBuffer.append(delta)
                        callbacks?.onAssistantTranscript(delta, append = true, isFinal = false)

                        val flushable = extractCompletedSentence(sentenceBuffer)
                        if (flushable != null) {
                            sentenceQueue.trySend(flushable)
                        }
                    }

                    val remaining = sentenceBuffer.toString().trim()
                    if (remaining.isNotEmpty() && isActive && !isStopped.get()) {
                        sentenceQueue.trySend(remaining)
                    }
                } finally {
                    sentenceQueue.close()
                }
                ttsConsumerJob.join()

                val finalText = fullReply.toString().trim()
                if (finalText.isNotEmpty()) {
                    conversationHistory.add(ChatMessage(role = ChatRole.ASSISTANT, text = finalText))
                }
                callbacks?.onAssistantTranscript("", append = false, isFinal = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Third-party voice turn failed", e)
                if (!isStopped.get()) {
                    callbacks?.onStateChanged(
                        VoiceCallState.Error(e.message ?: "Voice request failed. Check AI Provider settings.")
                    )
                }
                return@launch
            } finally {
                isSpeaking.set(false)
                isProcessingTurn.set(false)
            }

            if (!isStopped.get() && isActive) {
                callbacks?.onStateChanged(VoiceCallState.Listening)
            }
        }
    }

    override fun setAutomationPaused(paused: Boolean) {
        isAutomationPaused.set(paused)
        bargeInFrames.set(0)
        synchronized(utteranceLock) {
            if (paused) {
                speechActive = false
                utteranceStream.reset()
            }
        }
        if (paused) {
            callbacks?.onInputAmplitude(0f)
        } else if (!isStopped.get() && !isSpeaking.get() && !isProcessingTurn.get() && !isPhoneCallPaused.get()) {
            callbacks?.onStateChanged(VoiceCallState.Listening)
        }
    }

    override fun setPhoneCallPaused(paused: Boolean) {
        isPhoneCallPaused.set(paused)
        audioPipeline?.setCallPaused(paused)
        if (paused) {
            cancelActiveTurn()
            callbacks?.onInputAmplitude(0f)
        } else if (!isStopped.get() && !isAutomationPaused.get()) {
            callbacks?.onStateChanged(VoiceCallState.Listening)
        }
    }

    override fun setMediaEchoGuardActive(@Suppress("UNUSED_PARAMETER") active: Boolean) {
        // No-op: live voice mic stays continuous during external media playback.
    }

    override fun speakText(text: String) {
        val clean = sanitizeForSpeech(text)
        val cfg = activeConfig ?: return
        if (clean.isEmpty() || isStopped.get()) return
        val ttsAuth = resolveTtsEndpoint(cfg) ?: return
        scope.launch {
            try {
                callbacks?.onAssistantTranscript(clean, append = false, isFinal = true)
                speakSentence(clean, cfg, ttsAuth)
            } catch (e: Exception) {
                Log.w(TAG, "speakText failed: ${e.message}")
            } finally {
                isSpeaking.set(false)
                if (!isStopped.get()) {
                    callbacks?.onStateChanged(VoiceCallState.Listening)
                }
            }
        }
    }

    private suspend fun speakSentence(sentence: String, cfg: VoiceEngineConfig, ttsAuth: VoiceEndpointAuth) {
        val clean = sanitizeForSpeech(sentence)
        if (clean.isBlank()) return
        val pcm24k = if (ttsAuth.isGeminiTts) {
            fetchGeminiTtsPcm(clean, cfg.voice.geminiVoiceId, ttsAuth.apiKey)
        } else {
            fetchOpenAiCompatibleTtsPcm(clean, cfg.voice.openAiVoiceId, ttsAuth)
        }
        if (pcm24k.isNotEmpty() && !isStopped.get()) {
            if (isSpeaking.compareAndSet(false, true)) {
                callbacks?.onStateChanged(VoiceCallState.Speaking)
            }
            audioPipeline?.enqueuePlayback(pcm24k)
        }
    }

    private fun transcribePcm16(pcmBytes: ByteArray, auth: VoiceEndpointAuth): String {
        val wavBytes = encodePcm16ToWav(pcmBytes, INPUT_SAMPLE_RATE)
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", auth.sttModel)
            .addFormDataPart(
                "file",
                "speech.wav",
                wavBytes.toRequestBody("audio/wav".toMediaType())
            )
            .build()
        val reqBuilder = Request.Builder()
            .url("${auth.baseUrl}/audio/transcriptions")
            .post(body)
        if (auth.apiKey.isNotBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer ${auth.apiKey}")
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val msg = parseError(raw) ?: "Speech recognition failed (HTTP ${resp.code})."
                throw IllegalStateException(msg)
            }
            return JSONObject(raw).optString("text").trim()
        }
    }

    private fun fetchOpenAiCompatibleTtsPcm(
        text: String,
        voiceId: String,
        auth: VoiceEndpointAuth
    ): ByteArray {
        val payload = JSONObject().apply {
            put("model", "gpt-4o-mini-tts")
            put("voice", voiceId)
            put("input", text)
            put("response_format", "pcm")
        }
        val reqBuilder = Request.Builder()
            .url("${auth.baseUrl}/audio/speech")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
        if (auth.apiKey.isNotBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer ${auth.apiKey}")
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                val raw = resp.body?.string().orEmpty()
                throw IllegalStateException(parseError(raw) ?: "Voice synthesis failed (HTTP ${resp.code}).")
            }
            return resp.body?.bytes() ?: ByteArray(0)
        }
    }

    private fun fetchGeminiTtsPcm(text: String, voiceName: String, apiKey: String): ByteArray {
        val encoded = URLEncoder.encode(apiKey.trim(), "UTF-8")
        val payload = JSONObject().apply {
            put("contents", JSONArray().put(
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text)))
            ))
            put("generationConfig", JSONObject().apply {
                put("responseModalities", JSONArray().put("AUDIO"))
                put("speechConfig", JSONObject().apply {
                    put("voiceConfig", JSONObject().apply {
                        put("prebuiltVoiceConfig", JSONObject().apply {
                            put("voiceName", voiceName)
                        })
                    })
                })
            })
        }
        val payloadStr = payload.toString()
        var lastError: String? = null
        for (ttsModel in GEMINI_TTS_MODELS) {
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$ttsModel:generateContent?key=$encoded")
                .post(payloadStr.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    lastError = parseError(raw) ?: "Voice synthesis failed (HTTP ${resp.code})."
                    if (resp.code in setOf(400, 404) && ttsModel != GEMINI_TTS_MODELS.last()) {
                        return@use
                    }
                    throw IllegalStateException(lastError)
                }
                val dataB64 = JSONObject(raw)
                    .optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optJSONObject("inlineData")
                    ?.optString("data")
                    .orEmpty()
                if (dataB64.isBlank()) return ByteArray(0)
                return stripWavHeaderIfPresent(Base64.decode(dataB64, Base64.DEFAULT))
            }
        }
        throw IllegalStateException(lastError ?: "Voice synthesis failed.")
    }

    private fun extractCompletedSentence(buffer: StringBuilder): String? {
        val text = buffer.toString()
        val matchIdx = text.indexOfFirst { it == '.' || it == '?' || it == '!' || it == '\n' }
        if (matchIdx != -1 && matchIdx >= 14) {
            val sentence = text.substring(0, matchIdx + 1).trim()
            buffer.delete(0, matchIdx + 1)
            return sentence
        }
        return null
    }

    private fun sanitizeForSpeech(text: String): String =
        text.replace(Regex("[*#`_~>]+"), "")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun encodePcm16ToWav(pcmData: ByteArray, sampleRate: Int): ByteArray {
        val totalLen = pcmData.size + 36
        val byteRate = sampleRate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalLen)
            put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmData.size)
        }.array()
        return header + pcmData
    }

    private fun stripWavHeaderIfPresent(bytes: ByteArray): ByteArray {
        if (bytes.size > 44 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()
        ) {
            return bytes.copyOfRange(44, bytes.size)
        }
        return bytes
    }

    private fun parseError(raw: String): String? = try {
        val obj = JSONObject(raw)
        obj.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
            ?: obj.optString("message").takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    override fun setMuted(muted: Boolean) {
        isMuted.set(muted)
        audioPipeline?.setMuted(muted)
    }

    override fun setOutputVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        outputVolume = clamped
        audioPipeline?.setOutputVolume(clamped)
    }

    override fun setSpeechSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.75f, 1.50f)
        speechSpeed = clamped
        audioPipeline?.setSpeechSpeed(clamped)
    }

    override fun stop() {
        if (isStopped.getAndSet(true)) return
        cancelActiveTurn()
        isAutomationPaused.set(false)
        audioPipeline?.release()
        audioPipeline = null
        callbacks?.onInputAmplitude(0f)
        callbacks?.onOutputAmplitude(0f)
        callbacks?.onStateChanged(VoiceCallState.Idle)
    }

    fun release() {
        stop()
        scope.cancel()
    }

    companion object {
        private const val TAG = "ThirdPartyVoiceEngine"
        private const val INPUT_SAMPLE_RATE = 16000
        private const val OUTPUT_SAMPLE_RATE = 24000
        private const val VAD_SILENCE_MS = 800L
        private const val MIN_UTTERANCE_MS = 350L
        private const val MAX_UTTERANCE_BYTES = INPUT_SAMPLE_RATE * 2 * 25
        private const val SPEECH_ONSET_RMS_THRESHOLD = 0.045f
        private const val BARGE_IN_RMS_THRESHOLD = 0.065f
        private const val BARGE_IN_FRAMES_REQUIRED = 4
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        val GEMINI_TTS_MODELS: List<String> = listOf(
            "gemini-2.5-flash-preview-tts",
            "gemini-3.1-flash-tts-preview"
        )
    }
}
