package com.vesper.assistant.core.voice_engine

import com.vesper.assistant.core.config.ApiMode
import com.vesper.assistant.core.config.AppConfig
import com.vesper.assistant.core.config.CustomApiProtocol
import com.vesper.assistant.core.config.CustomHeader
import com.vesper.assistant.core.config.VoiceProvider
import com.vesper.assistant.core.phone_control.ToolCallRequest
import com.vesper.assistant.core.phone_control.ToolCallResult
import com.vesper.assistant.core.voices.VoiceProfile
import java.util.UUID

sealed interface VoiceCallState {
    data object Idle : VoiceCallState
    data object Connecting : VoiceCallState
    data object Listening : VoiceCallState
    data object Thinking : VoiceCallState
    data object Speaking : VoiceCallState
    data class Reconnecting(
        val attempt: Int,
        val maxAttempts: Int
    ) : VoiceCallState
    data class Error(
        val message: String,
        val isAuthError: Boolean = false
    ) : VoiceCallState

    val isActive: Boolean
        get() = this is Connecting || this is Listening || this is Thinking ||
            this is Speaking || this is Reconnecting
}

enum class TranscriptRole {
    USER,
    ASSISTANT
}

data class TranscriptEntry(
    val id: String = UUID.randomUUID().toString(),
    val role: TranscriptRole,
    val text: String,
    val isPartial: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis()
)

data class VoiceEngineConfig(
    val apiMode: ApiMode,
    val provider: VoiceProvider,
    val customBaseUrl: String,
    val model: String,
    val apiKey: String,
    val voice: VoiceProfile,
    val systemInstruction: String,
    val outputVolume: Float = 1.0f,
    val speechSpeed: Float = 1.0f,
    val customProtocol: CustomApiProtocol = CustomApiProtocol.AUTO_DETECT,
    val customHeaders: List<CustomHeader> = emptyList(),
    val timeoutSeconds: Int = AppConfig.DEFAULT_CUSTOM_TIMEOUT_SEC,
    val voiceEndpointOverride: String = "",
    val fallbackOpenAiKey: String = "",
    val fallbackGeminiKey: String = "",
    val apiVersion: String = "v1beta"
)

interface VoiceEngineCallbacks {
    fun onStateChanged(state: VoiceCallState)
    fun onUserTranscript(text: String, append: Boolean, isFinal: Boolean)
    fun onAssistantTranscript(text: String, append: Boolean, isFinal: Boolean)
    fun onInputAmplitude(level: Float)
    fun onOutputAmplitude(level: Float)
    fun onBargeIn()
    fun onToolCall(request: ToolCallRequest, respond: (ToolCallResult) -> Unit) {}
    fun onToolsUnavailableWarning(message: String?) {}
}

interface VoiceEngine {
    val provider: VoiceProvider
    fun start(config: VoiceEngineConfig, callbacks: VoiceEngineCallbacks)
    fun setMuted(muted: Boolean)
    fun setOutputVolume(volume: Float)
    fun setSpeechSpeed(speed: Float)
    fun setAutomationPaused(paused: Boolean) {}
    fun setPhoneCallPaused(paused: Boolean) {}
    fun setMediaEchoGuardActive(active: Boolean) {}
    fun speakText(text: String) {}
    fun stop()
}
