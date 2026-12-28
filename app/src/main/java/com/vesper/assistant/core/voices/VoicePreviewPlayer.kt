package com.vesper.assistant.core.voices

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import android.util.Log
import com.vesper.assistant.core.config.ApiMode
import com.vesper.assistant.core.config.CustomApiProtocol
import com.vesper.assistant.core.config.ProviderRouter
import com.vesper.assistant.core.config.SavedProviderProfile
import com.vesper.assistant.core.config.VesperHttpClient
import com.vesper.assistant.core.config.VoiceProvider
import com.vesper.assistant.core.voice_engine.AudioPipeline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

sealed interface PreviewState {
    data object Idle : PreviewState
    data class Loading(val voiceId: String) : PreviewState
    data class Playing(val voiceId: String, val amplitude: Float = 0f) : PreviewState
    data class Error(val voiceId: String, val message: String) : PreviewState
}

/**
 * Fetches and plays real AI API voice samples for all 10 voices in Voice Studio.
 * Supports Direct API (Gemini/OpenAI) AND Custom API OpenAI-compatible /audio/speech endpoints
 * with automatic fallback across saved voice-capable providers via ProviderRouter.
 * Strictly zero system TTS fallback.
 */
class VoicePreviewPlayer {

    private val client = VesperHttpClient.shared.newBuilder()
        .connectTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var previewJob: Job? = null
    private var activeTrack: AudioTrack? = null

    private val _state = MutableStateFlow<PreviewState>(PreviewState.Idle)
    val state: StateFlow<PreviewState> = _state.asStateFlow()

    /**
     * Legacy entry-point preserved for direct callers.
     */
    fun preview(
        voice: VoiceProfile,
        apiMode: ApiMode,
        provider: VoiceProvider,
        customBaseUrl: String,
        apiKey: String
    ) {
        val synthetic = SavedProviderProfile(
            id = "preview_direct",
            apiMode = apiMode,
            displayName = if (apiMode == ApiMode.DIRECT) provider.displayName else "Custom API",
            directProvider = provider,
            baseUrl = customBaseUrl,
            modelId = if (apiMode == ApiMode.DIRECT) provider.defaultVoiceModel else "gpt-4o-mini-tts",
            hasApiKey = apiKey.isNotBlank()
        )
        previewWithFailover(
            voice = voice,
            candidates = listOf(synthetic),
            resolveApiKey = { apiKey }
        )
    }

    /**
     * Resolves an AI audio preview across all saved providers ordered by ProviderRouter.
     * Supports Gemini TTS, OpenAI /audio/speech, and Custom API OpenAI-compatible /audio/speech
     * or custom voice endpoint override.
     */
    fun previewWithFailover(
        voice: VoiceProfile,
        candidates: List<SavedProviderProfile>,
        resolveApiKey: (SavedProviderProfile) -> String,
        router: ProviderRouter? = null
    ) {
        val current = _state.value
        if ((current is PreviewState.Loading && current.voiceId == voice.id) ||
            (current is PreviewState.Playing && current.voiceId == voice.id)
        ) {
            stop()
            return
        }

        val ordered = if (router != null) {
            router.buildVoiceAudioCandidates(candidates)
        } else {
            candidates.filter { it.isEnabled }
        }

        if (ordered.isEmpty()) {
            _state.value = PreviewState.Error(
                voice.id,
                "No voice-capable provider saved. Add a Gemini, OpenAI, or Custom /audio/speech key in AI Provider."
            )
            return
        }

        stop()
        _state.value = PreviewState.Loading(voice.id)

        previewJob = scope.launch {
            var lastError: String? = null
            for (profile in ordered) {
                val apiKey = resolveApiKey(profile).trim()
                val isLocal = profile.apiMode == ApiMode.CUSTOM && CustomApiProtocol.isLocalEndpoint(profile.baseUrl)
                if (apiKey.isEmpty() && !isLocal) continue

                try {
                    val pcmBytes = fetchPreviewForProfile(voice, profile, apiKey)
                    if (!isActive) return@launch
                    playPcm24k(voice.id, pcmBytes)
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e.message
                    Log.w(TAG, "Preview failed on ${profile.displayName}: ${e.message}")
                }
            }
            _state.value = PreviewState.Error(
                voice.id,
                lastError?.take(140)
                    ?: "No active provider supports AI audio previews. Add Gemini, OpenAI, or a Custom /audio/speech endpoint."
            )
        }
    }

    private fun fetchPreviewForProfile(
        voice: VoiceProfile,
        profile: SavedProviderProfile,
        apiKey: String
    ): ByteArray {
        return when {
            profile.apiMode == ApiMode.DIRECT && profile.directProvider == VoiceProvider.GOOGLE_GEMINI ->
                fetchGeminiPreviewPcm(voice, "https://generativelanguage.googleapis.com", apiKey)
            profile.apiMode == ApiMode.DIRECT && profile.directProvider == VoiceProvider.OPENAI ->
                fetchOpenAiSpeechPcm(voice, "https://api.openai.com/v1/audio/speech", apiKey, "gpt-4o-mini-tts", emptyList())
            profile.apiMode == ApiMode.CUSTOM -> {
                val protocol = CustomApiProtocol.resolve(profile.protocol, profile.baseUrl)
                if (protocol == CustomApiProtocol.GOOGLE_GEMINI && profile.voiceEndpointOverride.isBlank()) {
                    val base = CustomApiProtocol.normalizeBaseUrl(profile.baseUrl).substringBefore("/v1beta")
                    fetchGeminiPreviewPcm(voice, base, apiKey)
                } else {
                    val speechUrl = resolveCustomSpeechEndpoint(profile)
                    val model = if (profile.modelId.lowercase().contains("tts")) profile.modelId else "tts-1"
                    fetchOpenAiSpeechPcm(voice, speechUrl, apiKey, model, profile.customHeaders)
                }
            }
            else -> throw IllegalStateException("${profile.displayName} does not expose an audio preview endpoint.")
        }
    }

    private fun fetchGeminiPreviewPcm(
        voice: VoiceProfile,
        baseRoot: String,
        apiKey: String
    ): ByteArray {
        val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
        val base = baseRoot.trim().trimEnd('/')
        val bodyJson = JSONObject().apply {
            put("contents", JSONArray().put(
                JSONObject().put("parts", JSONArray().put(
                    JSONObject().put("text", voice.previewText)
                ))
            ))
            put("generationConfig", JSONObject().apply {
                put("responseModalities", JSONArray().put("AUDIO"))
                put("speechConfig", JSONObject().apply {
                    put("voiceConfig", JSONObject().apply {
                        put("prebuiltVoiceConfig", JSONObject().apply {
                            put("voiceName", voice.geminiVoiceId)
                        })
                    })
                })
            })
        }
        val payloadStr = bodyJson.toString()
        val candidateModels = listOf(
            "gemini-2.5-flash-preview-tts",
            "gemini-3.1-flash-tts-preview"
        )
        var lastError: String? = null
        for (ttsModel in candidateModels) {
            val url = "$base/v1beta/models/$ttsModel:generateContent?key=$encodedKey"
            val request = Request.Builder()
                .url(url)
                .post(payloadStr.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    lastError = parseErrorMessage(raw) ?: "Preview failed (HTTP ${response.code})."
                    if (response.code in setOf(400, 404) && ttsModel != candidateModels.last()) {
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
                if (dataB64.isBlank()) throw IllegalStateException("API returned empty audio.")
                return stripWavHeaderIfPresent(Base64.decode(dataB64, Base64.DEFAULT))
            }
        }
        throw IllegalStateException(lastError ?: "Gemini audio preview unavailable.")
    }

    private fun fetchOpenAiSpeechPcm(
        voice: VoiceProfile,
        speechUrl: String,
        apiKey: String,
        model: String,
        extraHeaders: List<com.vesper.assistant.core.config.CustomHeader>
    ): ByteArray {
        val bodyJson = JSONObject().apply {
            put("model", model)
            put("voice", voice.openAiVoiceId)
            put("input", voice.previewText)
            put("response_format", "pcm")
        }
        val builder = Request.Builder()
            .url(speechUrl)
            .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
        if (apiKey.isNotBlank()) {
            builder.addHeader("Authorization", "Bearer $apiKey")
        }
        extraHeaders.forEach { header ->
            if (header.key.isNotBlank()) builder.addHeader(header.key, header.value)
        }

        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                val raw = response.body?.string().orEmpty()
                val msg = parseErrorMessage(raw) ?: "Audio endpoint returned HTTP ${response.code}."
                throw IllegalStateException(msg)
            }
            val bytes = response.body?.bytes()
            if (bytes == null || bytes.isEmpty()) {
                throw IllegalStateException("API returned empty audio.")
            }
            return stripWavHeaderIfPresent(bytes)
        }
    }

    private suspend fun playPcm24k(voiceId: String, pcmBytes: ByteArray) {
        val sampleRate = 24000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf * 2, 4800))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        activeTrack = track
        try {
            track.play()
            val chunkSize = 2400
            var offset = 0
            while (offset < pcmBytes.size && currentCoroutineContext().isActive) {
                val end = minOf(offset + chunkSize, pcmBytes.size)
                val len = end - offset
                val rms = AudioPipeline.computeNormalizedRms(pcmBytes.copyOfRange(offset, end), len)
                _state.value = PreviewState.Playing(voiceId, rms)
                val written = track.write(pcmBytes, offset, len)
                if (written <= 0) break
                offset += written
            }
            delay(180)
        } finally {
            try {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                    track.stop()
                }
                track.release()
            } catch (_: Exception) {}
            if (activeTrack === track) activeTrack = null
            if (_state.value is PreviewState.Playing &&
                (_state.value as PreviewState.Playing).voiceId == voiceId
            ) {
                _state.value = PreviewState.Idle
            }
        }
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

    private fun parseErrorMessage(json: String): String? = try {
        JSONObject(json).optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    fun stop() {
        previewJob?.cancel()
        previewJob = null
        activeTrack?.let { track ->
            try {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                    track.stop()
                }
                track.release()
            } catch (_: Exception) {}
        }
        activeTrack = null
        _state.value = PreviewState.Idle
    }

    fun release() {
        stop()
        scope.cancel()
    }

    companion object {
        private const val TAG = "VoicePreviewPlayer"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun resolveCustomSpeechEndpoint(profile: SavedProviderProfile): String {
            val override = profile.voiceEndpointOverride.trim().trimEnd('/')
            if (override.isNotEmpty()) {
                return if (override.endsWith("/audio/speech")) override else "$override/audio/speech"
            }
            val root = CustomApiProtocol.openAiV1Root(profile.baseUrl)
            return "$root/audio/speech"
        }
    }
}
