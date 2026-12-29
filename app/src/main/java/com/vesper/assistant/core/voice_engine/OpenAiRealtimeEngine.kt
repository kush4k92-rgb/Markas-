package com.vesper.assistant.core.voice_engine

import android.content.Context
import android.util.Base64
import android.util.Log
import com.vesper.assistant.core.config.ApiMode
import com.vesper.assistant.core.config.VoiceProvider
import com.vesper.assistant.core.phone_control.ToolCallRequest
import com.vesper.assistant.core.phone_control.VesperToolRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * OpenAI Realtime API bidirectional WebSocket engine with automated server_vad,
 * instant barge-in interruption, background automation pause/resume, and auto-reconnect.
 */
class OpenAiRealtimeEngine(
    private val context: Context
) : VoiceEngine {

    override val provider: VoiceProvider = VoiceProvider.OPENAI

    private val client = com.vesper.assistant.core.config.VesperHttpClient.shared.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var webSocket: WebSocket? = null
    private var audioPipeline: AudioPipeline? = null
    private var activeConfig: VoiceEngineConfig? = null
    private var callbacks: VoiceEngineCallbacks? = null
    private var reconnectJob: Job? = null
    private var sessionTimeoutJob: Job? = null

    private val isStopped = AtomicBoolean(true)
    private val isSessionReady = AtomicBoolean(false)
    private val isAssistantSpeaking = AtomicBoolean(false)
    private val isMuted = AtomicBoolean(false)
    private val isAutomationPaused = AtomicBoolean(false)
    private val isPhoneCallPaused = AtomicBoolean(false)
    @Volatile private var outputVolume: Float = 1.0f
    @Volatile private var speechSpeed: Float = 1.0f
    private val reconnectAttempts = AtomicInteger(0)
    private val repliedCallIds = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val completedResponseIds = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val duplicateTurnGuard = GeminiLiveEngine.DuplicateTurnGuard()

    override fun start(config: VoiceEngineConfig, callbacks: VoiceEngineCallbacks) {
        stop()
        this.activeConfig = config
        this.callbacks = callbacks
        this.isStopped.set(false)
        this.isSessionReady.set(false)
        this.isAssistantSpeaking.set(false)
        this.isAutomationPaused.set(false)
        this.reconnectAttempts.set(0)
        this.completedResponseIds.clear()
        this.duplicateTurnGuard.reset()
        this.outputVolume = config.outputVolume.coerceIn(0f, 1f)
        this.speechSpeed = config.speechSpeed.coerceIn(0.75f, 1.50f)

        callbacks.onStateChanged(VoiceCallState.Connecting)
        connectWebSocket(config)
    }

    private fun buildWebSocketUrl(config: VoiceEngineConfig): String {
        val encodedModel = URLEncoder.encode(config.model.trim(), "UTF-8")
        if (config.apiMode == ApiMode.CUSTOM && config.customBaseUrl.isNotBlank()) {
            val wsBase = config.customBaseUrl
                .trim()
                .trimEnd('/')
                .replaceFirst(Regex("^https://"), "wss://")
                .replaceFirst(Regex("^http://"), "ws://")
            return "$wsBase/realtime?model=$encodedModel"
        }
        return "wss://api.openai.com/v1/realtime?model=$encodedModel"
    }

    private fun connectWebSocket(config: VoiceEngineConfig) {
        if (isStopped.get()) return
        val isLegacyPreview = config.model.contains("preview", ignoreCase = true)
        val requestBuilder = Request.Builder()
            .url(buildWebSocketUrl(config))
            .addHeader("Authorization", "Bearer ${config.apiKey.trim()}")
        if (isLegacyPreview) {
            requestBuilder.addHeader("OpenAI-Beta", "realtime=v1")
        }

        webSocket = client.newWebSocket(requestBuilder.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (isStopped.get()) {
                    webSocket.close(1000, "Stopped")
                    return
                }
                reconnectAttempts.set(0)
                startSessionTimeout()
                sendSessionUpdate(webSocket, config, isLegacyPreview)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerEvent(webSocket, text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (isStopped.get()) return
                sessionTimeoutJob?.cancel()
                val fatal = code == 1002 || code == 1003 || code == 1007 || code == 1008
                if (fatal || (!isSessionReady.get() && config.apiMode == ApiMode.CUSTOM)) {
                    stopInternal(emitIdle = false)
                    val conciseReason = reason.trim().take(80)
                    val detail = if (conciseReason.isNotEmpty()) "Realtime Error $code: $conciseReason" else "Realtime Error $code"
                    val msg = if (code == 1008) {
                        "$detail. Check API key or Realtime voice access in AI Provider."
                    } else {
                        "$detail. Check AI Provider settings."
                    }
                    callbacks?.onStateChanged(VoiceCallState.Error(msg, isAuthError = true))
                } else if (!isSessionReady.get() && reconnectAttempts.get() >= 1) {
                    stopInternal(emitIdle = false)
                    callbacks?.onStateChanged(
                        VoiceCallState.Error(
                            "Couldn't start a live voice session. Check your key or model in AI Provider.",
                            isAuthError = true
                        )
                    )
                } else {
                    scheduleReconnect()
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (isStopped.get()) return
                val code = response?.code
                Log.e(TAG, "OpenAI WS failure code=$code msg=${t.message}", t)
                when (code) {
                    400, 401, 403, 404, 405, 426, 501 -> {
                        val msg = when (code) {
                            401, 403 -> "API key rejected or lacks Realtime voice access."
                            404 -> "Voice model '${config.model}' unavailable."
                            405, 426, 501 -> "This endpoint doesn't support live voice streaming."
                            else -> "Voice session setup wasn't accepted."
                        }
                        stopInternal(emitIdle = false)
                        callbacks?.onStateChanged(VoiceCallState.Error(msg, isAuthError = true))
                    }
                    else -> {
                        if (config.apiMode == ApiMode.CUSTOM && !isSessionReady.get()) {
                            stopInternal(emitIdle = false)
                            callbacks?.onStateChanged(
                                VoiceCallState.Error(
                                    "This Custom API doesn't support live WebSocket voice. Switch to Direct API in AI Provider.",
                                    isAuthError = true
                                )
                            )
                        } else {
                            scheduleReconnect()
                        }
                    }
                }
            }
        })
    }

    private fun sendSessionUpdate(ws: WebSocket, config: VoiceEngineConfig, isLegacyPreview: Boolean) {
        val turnDetection = JSONObject().apply {
            put("type", "server_vad")
            put("threshold", 0.5)
            put("prefix_padding_ms", 280)
            put("silence_duration_ms", 800)
            put("interrupt_response", true)
            put("create_response", true)
        }
        val sessionObj = JSONObject().apply {
            if (!isLegacyPreview) put("type", "realtime")
            put("modalities", JSONArray().put("audio").put("text"))
            put("instructions", config.systemInstruction)
            put("voice", config.voice.openAiVoiceId)
            put("input_audio_format", "pcm16")
            put("output_audio_format", "pcm16")
            put("input_audio_transcription", JSONObject().put("model", "whisper-1"))
            put("turn_detection", turnDetection)
            put("temperature", 0.75)
            put("tools", VesperToolRegistry.toOpenAiRealtimeToolsArray())
            put("tool_choice", "auto")
        }
        ws.send(JSONObject().put("type", "session.update").put("session", sessionObj).toString())
    }

    private fun handleServerEvent(ws: WebSocket, rawJson: String) {
        if (isStopped.get()) return
        val event = try { JSONObject(rawJson) } catch (_: Exception) { return }

        when (event.optString("type")) {
            "session.created", "session.updated" -> {
                sessionTimeoutJob?.cancel()
                sessionTimeoutJob = null
                if (isSessionReady.compareAndSet(false, true)) {
                    startAudioPipelineIfNeeded()
                    callbacks?.onStateChanged(VoiceCallState.Listening)
                }
            }
            "input_audio_buffer.speech_started" -> {
                if (isAutomationPaused.get()) return
                if (isAssistantSpeaking.get()) {
                    isAssistantSpeaking.set(false)
                    audioPipeline?.flushPlayback()
                    ws.send(JSONObject().put("type", "response.cancel").toString())
                    callbacks?.onBargeIn()
                }
                callbacks?.onStateChanged(VoiceCallState.Listening)
            }
            "input_audio_buffer.speech_stopped" -> {
                if (isAutomationPaused.get()) return
                if (!isAssistantSpeaking.get()) callbacks?.onStateChanged(VoiceCallState.Thinking)
            }
            "conversation.item.input_audio_transcription.completed" -> {
                val text = event.optString("transcript").trim()
                if (text.isNotEmpty()) callbacks?.onUserTranscript(text, append = false, isFinal = true)
            }
            "response.audio.delta", "response.output_audio.delta" -> {
                val respId = event.optString("response_id")
                if (respId.isNotEmpty() && completedResponseIds.containsKey(respId)) return
                val delta = event.optString("delta")
                if (delta.isNotEmpty() && !duplicateTurnGuard.shouldSuppressAudioChunk(delta)) {
                    val pcmBytes = Base64.decode(delta, Base64.DEFAULT)
                    if (isAssistantSpeaking.compareAndSet(false, true)) {
                        callbacks?.onStateChanged(VoiceCallState.Speaking)
                    }
                    audioPipeline?.enqueuePlayback(pcmBytes)
                }
            }
            "response.audio_transcript.delta", "response.output_audio_transcript.delta" -> {
                val respId = event.optString("response_id")
                if (respId.isNotEmpty() && completedResponseIds.containsKey(respId)) return
                val delta = event.optString("delta")
                if (delta.isNotEmpty() && !duplicateTurnGuard.shouldSuppressTextDelta(delta)) {
                    callbacks?.onAssistantTranscript(delta, append = true, isFinal = false)
                }
            }
            "response.audio_transcript.done", "response.output_audio_transcript.done" -> {
                duplicateTurnGuard.finishTurn()
                callbacks?.onAssistantTranscript("", append = false, isFinal = true)
            }
            "response.done" -> {
                val respId = event.optJSONObject("response")?.optString("id").orEmpty()
                if (respId.isNotEmpty()) completedResponseIds[respId] = true
                duplicateTurnGuard.finishTurn()
                isAssistantSpeaking.set(false)
                callbacks?.onStateChanged(VoiceCallState.Listening)
            }
            "response.function_call_arguments.done" -> {
                val callId = event.optString("call_id").ifBlank { "openai_call_${System.currentTimeMillis()}" }
                val name = event.optString("name").trim()
                val argsJson = event.optString("arguments").ifBlank { "{}" }
                if (name.isNotEmpty()) {
                    val request = ToolCallRequest(callId = callId, name = name, argumentsJson = argsJson)
                    if (name == "automate_app_task") {
                        val ackJson = GeminiLiveEngine.buildInProgressToolPayloadJson()
                        sendFunctionCallOutputOnce(callId = callId, output = ackJson)
                        callbacks?.onToolCall(request) { finalRes ->
                            val statusJson = com.vesper.assistant.core.phone_control.PhoneControlOrchestrator
                                .buildVerifiedToolPayloadJson(
                                    status = if (finalRes.verified) "completed" else "failed",
                                    verified = finalRes.verified,
                                    summary = finalRes.resultText,
                                    reason = if (!finalRes.verified) finalRes.resultText else ""
                                )
                            injectSystemTaskResult(statusJson)
                        }
                    } else {
                        callbacks?.onToolCall(request) { res ->
                            val statusJson = com.vesper.assistant.core.phone_control.PhoneControlOrchestrator
                                .buildVerifiedToolPayloadJson(
                                    status = if (res.verified) "completed" else "failed",
                                    verified = res.verified,
                                    summary = res.resultText,
                                    reason = if (!res.verified) res.resultText else ""
                                )
                            sendFunctionCallOutputOnce(res.callId, statusJson)
                        }
                    }
                }
            }
            "error" -> {
                val err = event.optJSONObject("error")
                val code = err?.optString("code").orEmpty()
                val msg = err?.optString("message").orEmpty().ifBlank { "Realtime API error." }
                if (code == "response_cancel_not_active") return
                if (code == "rate_limit_exceeded") {
                    scheduleReconnect()
                } else {
                    val isAuth = code == "invalid_api_key" || code == "insufficient_quota"
                    if (isAuth) stopInternal(emitIdle = false)
                    callbacks?.onStateChanged(VoiceCallState.Error(msg, isAuthError = isAuth))
                }
            }
        }
    }

    private fun sendFunctionCallOutputOnce(callId: String, output: String) {
        if (repliedCallIds.putIfAbsent(callId, true) != null) return
        val activeWs = webSocket ?: return
        val outputEvent = buildFunctionCallOutputJson(callId, output)
        val nextResp = JSONObject().put("type", "response.create")
        try {
            activeWs.send(outputEvent.toString())
            activeWs.send(nextResp.toString())
        } catch (_: Exception) {
        }
    }

    private fun injectSystemTaskResult(verifiedResultJson: String) {
        if (isStopped.get() || !isSessionReady.get()) return
        val activeWs = webSocket ?: return
        val itemEvent = buildSystemTaskResultItemJson(verifiedResultJson)
        val responseEvent = JSONObject().apply {
            put("type", "response.create")
            put("response", JSONObject().apply {
                put("modalities", JSONArray().put("audio").put("text"))
            })
        }
        try {
            activeWs.send(itemEvent.toString())
            activeWs.send(responseEvent.toString())
        } catch (_: Exception) {
        }
    }

    private fun startAudioPipelineIfNeeded() {
        if (audioPipeline != null) return
        val pipeline = AudioPipeline(
            context = context,
            inputSampleRate = 24000,
            outputSampleRate = 24000,
            onMicChunk = { pcmBytes, rms ->
                if (isAutomationPaused.get()) {
                    callbacks?.onInputAmplitude(0f)
                    return@AudioPipeline
                }
                callbacks?.onInputAmplitude(rms)
                if (pcmBytes.isNotEmpty() && isSessionReady.get() && !isStopped.get()) {
                    val b64 = Base64.encodeToString(pcmBytes, Base64.NO_WRAP)
                    val msg = JSONObject()
                        .put("type", "input_audio_buffer.append")
                        .put("audio", b64)
                    webSocket?.send(msg.toString())
                }
            },
            onOutputAmplitude = { rms -> callbacks?.onOutputAmplitude(rms) }
        )
        pipeline.setMuted(isMuted.get())
        pipeline.setCallPaused(isPhoneCallPaused.get())
        pipeline.setOutputVolume(outputVolume)
        pipeline.setSpeechSpeed(speechSpeed)
        if (!pipeline.start()) {
            stopInternal(emitIdle = false)
            callbacks?.onStateChanged(VoiceCallState.Error("Microphone unavailable. Check permission."))
            return
        }
        audioPipeline = pipeline
    }

    override fun setAutomationPaused(paused: Boolean) {
        isAutomationPaused.set(paused)
        if (paused) {
            isAssistantSpeaking.set(false)
            audioPipeline?.flushPlayback()
            callbacks?.onInputAmplitude(0f)
        } else if (!isStopped.get() && isSessionReady.get() && !isAssistantSpeaking.get() && !isPhoneCallPaused.get()) {
            callbacks?.onStateChanged(VoiceCallState.Listening)
        }
    }

    override fun setPhoneCallPaused(paused: Boolean) {
        isPhoneCallPaused.set(paused)
        audioPipeline?.setCallPaused(paused)
        if (paused) {
            isAssistantSpeaking.set(false)
            callbacks?.onInputAmplitude(0f)
        } else if (!isStopped.get() && isSessionReady.get() && !isAutomationPaused.get()) {
            callbacks?.onStateChanged(VoiceCallState.Listening)
        }
    }

    private fun startSessionTimeout() {
        sessionTimeoutJob?.cancel()
        sessionTimeoutJob = scope.launch {
            delay(SESSION_TIMEOUT_MS)
            if (!isStopped.get() && !isSessionReady.get()) {
                stopInternal(emitIdle = false)
                callbacks?.onStateChanged(
                    VoiceCallState.Error("Realtime setup timed out (8s). Check your key or network in AI Provider.")
                )
            }
        }
    }

    override fun setMediaEchoGuardActive(@Suppress("UNUSED_PARAMETER") active: Boolean) {
        // No-op: live voice mic stays continuous during external media playback.
    }

    override fun speakText(text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || isStopped.get() || !isSessionReady.get()) return
        val ws = webSocket ?: return
        val itemEvent = JSONObject().apply {
            put("type", "conversation.item.create")
            put("item", JSONObject().apply {
                put("type", "message")
                put("role", "user")
                put("content", JSONArray().put(
                    JSONObject()
                        .put("type", "input_text")
                        .put("text", "Confirm this action result briefly and naturally to the user: $clean")
                ))
            })
        }
        val responseEvent = JSONObject().apply {
            put("type", "response.create")
            put("response", JSONObject().apply {
                put("modalities", JSONArray().put("audio").put("text"))
            })
        }
        ws.send(itemEvent.toString())
        ws.send(responseEvent.toString())
    }

    private fun scheduleReconnect() {
        val cfg = activeConfig ?: return
        if (isStopped.get()) return
        val maxAttempts = if (isAutomationPaused.get()) MAX_PAUSED_RECONNECT_ATTEMPTS else MAX_RECONNECT_ATTEMPTS
        val attempt = reconnectAttempts.incrementAndGet()
        if (attempt > maxAttempts) {
            stopInternal(emitIdle = false)
            callbacks?.onStateChanged(VoiceCallState.Error("Connection lost. Tap to reconnect."))
            return
        }
        isSessionReady.set(false)
        isAssistantSpeaking.set(false)
        audioPipeline?.flushPlayback()
        callbacks?.onStateChanged(VoiceCallState.Reconnecting(attempt, maxAttempts))
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay((1200L * (1 shl (attempt - 1).coerceAtMost(4))).coerceAtMost(10_000L))
            if (!isStopped.get()) connectWebSocket(cfg)
        }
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

    override fun stop() = stopInternal(emitIdle = true)

    private fun stopInternal(emitIdle: Boolean) {
        if (isStopped.getAndSet(true)) return
        reconnectJob?.cancel()
        reconnectJob = null
        sessionTimeoutJob?.cancel()
        sessionTimeoutJob = null
        isSessionReady.set(false)
        isAssistantSpeaking.set(false)
        isAutomationPaused.set(false)
        repliedCallIds.clear()
        completedResponseIds.clear()
        duplicateTurnGuard.reset()
        try { webSocket?.close(1000, "Session ended") } catch (_: Exception) {}
        webSocket = null
        audioPipeline?.release()
        audioPipeline = null
        callbacks?.onInputAmplitude(0f)
        callbacks?.onOutputAmplitude(0f)
        if (emitIdle) callbacks?.onStateChanged(VoiceCallState.Idle)
    }

    fun release() {
        stop()
        scope.cancel()
    }

    companion object {
        private const val TAG = "OpenAiRealtimeEngine"
        private const val MAX_RECONNECT_ATTEMPTS = 3
        private const val MAX_PAUSED_RECONNECT_ATTEMPTS = 8
        private const val SESSION_TIMEOUT_MS = 8_000L

        fun buildFunctionCallOutputJson(callId: String, output: String): JSONObject =
            JSONObject().apply {
                put("type", "conversation.item.create")
                put("item", JSONObject().apply {
                    put("type", "function_call_output")
                    put("call_id", callId)
                    put("output", output)
                })
            }

        fun buildSystemTaskResultItemJson(verifiedResultJson: String): JSONObject =
            JSONObject().apply {
                put("type", "conversation.item.create")
                put("item", JSONObject().apply {
                    put("type", "message")
                    put("role", "user")
                    put("content", JSONArray().put(
                        JSONObject()
                            .put("type", "input_text")
                            .put("text", "[SYSTEM_TASK_RESULT] $verifiedResultJson")
                    ))
                })
            }
    }
}
