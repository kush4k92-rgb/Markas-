package com.vesper.assistant.core.voice_engine

import android.content.Context
import com.vesper.assistant.R
import com.vesper.assistant.core.config.ApiMode
import com.vesper.assistant.core.config.AppConfig
import com.vesper.assistant.core.config.ConfigRepository
import com.vesper.assistant.core.config.CustomApiProtocol
import com.vesper.assistant.core.config.ModelDetector
import com.vesper.assistant.core.config.ProviderRouter
import com.vesper.assistant.core.config.SavedProviderProfile
import com.vesper.assistant.core.config.VoiceProvider
import com.vesper.assistant.core.personas.PersonaManager
import com.vesper.assistant.core.personas.PersonaProfile
import com.vesper.assistant.core.phone_control.ToolCallRequest
import com.vesper.assistant.core.phone_control.ToolCallResult
import com.vesper.assistant.core.voices.VoicePreviewPlayer
import com.vesper.assistant.core.voices.VoiceProfile
import com.vesper.assistant.core.voices.VoiceRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Coordinates live streaming voice sessions and studio voice previews.
 * Keeps live voice running across app switches via VesperVoiceForegroundService,
 * pauses mic/VAD cleanly during phone automation or confirmation dialogs, and
 * speaks confirmations strictly through the active AI API voice engine.
 */
class VoiceSessionController(
    context: Context,
    private val configRepository: ConfigRepository,
    private val providerRouter: ProviderRouter = ProviderRouter()
) {
    private val appContext = context.applicationContext
    private var activeEngine: VoiceEngine? = null
    val previewPlayer = VoicePreviewPlayer()

    private val _callState = MutableStateFlow<VoiceCallState>(VoiceCallState.Idle)
    val callState: StateFlow<VoiceCallState> = _callState.asStateFlow()

    private val _inputAmplitude = MutableStateFlow(0f)
    val inputAmplitude: StateFlow<Float> = _inputAmplitude.asStateFlow()

    private val _outputAmplitude = MutableStateFlow(0f)
    val outputAmplitude: StateFlow<Float> = _outputAmplitude.asStateFlow()

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private val _transcript = MutableStateFlow<List<TranscriptEntry>>(emptyList())
    val transcript: StateFlow<List<TranscriptEntry>> = _transcript.asStateFlow()

    private val _bargeInPulse = MutableStateFlow(0L)
    val bargeInPulse: StateFlow<Long> = _bargeInPulse.asStateFlow()

    private val _failoverNotice = MutableStateFlow<String?>(null)
    val failoverNotice: StateFlow<String?> = _failoverNotice.asStateFlow()

    private val _toolsUnavailableWarning = MutableStateFlow<String?>(null)
    val toolsUnavailableWarning: StateFlow<String?> = _toolsUnavailableWarning.asStateFlow()

    private val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var liveModelResolveJob: Job? = null

    private val _isAutomationPaused = MutableStateFlow(false)
    private var isPhoneCallPaused: Boolean = false
    private var playedStartCueThisSession: Boolean = false

    fun isAssistantSpeakingNow(): Boolean = _callState.value == VoiceCallState.Speaking

    private var candidateQueue: List<SavedProviderProfile> = emptyList()
    private var activeCandidateIndex: Int = 0
    private var sessionContextSummary: String = ""
    private var sessionConfigSnapshot: AppConfig? = null
    private var onExternalEndCall: (() -> Unit)? = null
    private var toolCallHandler: ((ToolCallRequest, (ToolCallResult) -> Unit) -> Unit)? = null
    private var memoriesProvider: (() -> List<String>)? = null
    private var personaResolver: ((String?) -> PersonaProfile)? = null
    private val networkMonitor = NetworkMonitor(appContext) { transportLabel ->
        val cfg = sessionConfigSnapshot ?: return@NetworkMonitor
        val activeState = _callState.value
        if (!activeState.isActive || candidateQueue.isEmpty()) return@NetworkMonitor
        val idx = activeCandidateIndex.coerceIn(0, candidateQueue.lastIndex)
        _failoverNotice.value = "Network switched ($transportLabel) • Reconnected"
        launchCandidate(candidateQueue[idx], cfg, isFailover = false)
    }

    var sessionStartedAtMs: Long = 0L
        private set

    init {
        VesperVoiceForegroundService.setOnEndCallRequested {
            onExternalEndCall?.invoke()
        }
        VesperVoiceForegroundService.setOnPhoneCallStateChanged { inCall ->
            setPhoneCallPaused(inCall)
        }
        com.vesper.assistant.core.phone_control.VesperControlOverlayService.setOnMuteToggleRequested {
            if (_callState.value.isActive) toggleMute()
        }
    }

    fun setOnExternalEndCall(handler: (() -> Unit)?) {
        onExternalEndCall = handler
    }

    fun setToolCallHandler(handler: ((ToolCallRequest, (ToolCallResult) -> Unit) -> Unit)?) {
        toolCallHandler = handler
    }

    fun setMemoriesProvider(provider: (() -> List<String>)?) {
        memoriesProvider = provider
    }

    fun setPersonaResolver(resolver: ((String?) -> PersonaProfile)?) {
        personaResolver = resolver
    }

    fun clearFailoverNotice() {
        _failoverNotice.value = null
    }

    fun startSession(
        config: AppConfig = configRepository.config.value,
        conversationContext: String = ""
    ): Boolean {
        previewPlayer.stop()
        _failoverNotice.value = null
        _toolsUnavailableWarning.value = null
        _isAutomationPaused.value = false
        sessionConfigSnapshot = config
        sessionContextSummary = conversationContext

        val queued = providerRouter.buildVoiceCandidates(config.savedProviders)
        if (queued.isNotEmpty()) {
            candidateQueue = queued
            activeCandidateIndex = 0
            sessionStartedAtMs = System.currentTimeMillis()
            _isMuted.value = false
            playedStartCueThisSession = false
            _transcript.value = emptyList()
            networkMonitor.start()
            launchCandidate(queued[0], config, isFailover = false)
            return true
        }

        // Legacy fallback when no SavedProviderProfiles exist
        val apiKey = configRepository.getApiKey(config.provider, config.apiMode)
        if (config.apiMode == ApiMode.DIRECT) {
            if (!config.provider.supportsLiveVoice) {
                _callState.value = VoiceCallState.Error(
                    message = "Select Google Gemini or OpenAI in AI Provider for live voice.",
                    isAuthError = true
                )
                return false
            }
            if (apiKey.isBlank()) {
                _callState.value = VoiceCallState.Error(
                    message = "Add your ${config.provider.displayName} API key in AI Provider.",
                    isAuthError = true
                )
                return false
            }
        } else {
            if (config.customBaseUrl.isBlank()) {
                _callState.value = VoiceCallState.Error(
                    message = "Configure a Base URL in AI Provider (Custom API).",
                    isAuthError = true
                )
                return false
            }
        }

        candidateQueue = emptyList()
        activeCandidateIndex = 0
        sessionStartedAtMs = System.currentTimeMillis()
        _isMuted.value = false
        playedStartCueThisSession = false
        _transcript.value = emptyList()

        val legacyProfile = SavedProviderProfile(
            id = "legacy",
            apiMode = config.apiMode,
            displayName = if (config.apiMode == ApiMode.DIRECT) {
                SavedProviderProfile.shortDirectName(config.provider)
            } else {
                SavedProviderProfile.inferCustomDisplayName(config.customBaseUrl)
            },
            directProvider = config.provider,
            baseUrl = config.customBaseUrl,
            modelId = config.activeVoiceModel,
            protocol = config.customProtocol,
            customHeaders = config.customHeaders,
            timeoutSeconds = config.customTimeoutSeconds,
            voiceEndpointOverride = config.customVoiceEndpointOverride,
            personaId = config.selectedPersonaId,
            hasApiKey = apiKey.isNotBlank()
        )
        networkMonitor.start()
        launchCandidate(legacyProfile, config, isFailover = false, overrideApiKey = apiKey)
        return true
    }

    private fun launchCandidate(
        profile: SavedProviderProfile,
        config: AppConfig,
        isFailover: Boolean,
        overrideApiKey: String? = null
    ) {
        stopEngineOnly(resetCallState = false)
        _toolsUnavailableWarning.value = null

        if (isFailover) {
            _failoverNotice.value = ProviderRouter.failoverLabel(profile)
        }

        val apiKey = overrideApiKey ?: configRepository.getSavedProviderApiKey(profile.id).ifBlank {
            if (profile.apiMode == ApiMode.DIRECT) configRepository.getDirectApiKey(profile.directProvider)
            else configRepository.getCustomApiKey()
        }

        val voice = VoiceRegistry.findById(config.selectedVoiceId)
        val persona = personaResolver?.invoke(profile.personaId) ?: PersonaManager.findById(profile.personaId)
        val memories = memoriesProvider?.invoke().orEmpty()
        val instruction = PersonaManager.buildSystemInstruction(
            persona = persona,
            voice = voice,
            isVoiceMode = true,
            customContext = sessionContextSummary,
            userMemories = memories
        )

        val engine: VoiceEngine = if (profile.apiMode == ApiMode.CUSTOM) {
            val isRealtimeWs = CustomApiProtocol.isRealtimeWebSocketUrl(profile.baseUrl, profile.modelId)
            val isGeminiLiveProxy = profile.effectiveProtocol == CustomApiProtocol.GOOGLE_GEMINI &&
                profile.baseUrl.contains("generativelanguage.googleapis.com", ignoreCase = true) &&
                AppConfig.isVoiceOnlyModel(VoiceProvider.GOOGLE_GEMINI, profile.modelId)
            when {
                isRealtimeWs -> OpenAiRealtimeEngine(appContext)
                isGeminiLiveProxy -> GeminiLiveEngine(appContext)
                else -> ThirdPartyVoiceEngine(appContext)
            }
        } else {
            when (profile.directProvider) {
                VoiceProvider.GOOGLE_GEMINI -> GeminiLiveEngine(appContext)
                VoiceProvider.OPENAI -> OpenAiRealtimeEngine(appContext)
                VoiceProvider.ANTHROPIC, VoiceProvider.OPENROUTER -> {
                    ThirdPartyVoiceEngine(appContext)
                }
            }
        }

        val audioCandidates = providerRouter.buildVoiceAudioCandidates(config.savedProviders)
        val fallbackOpenAiKey = audioCandidates
            .firstOrNull { it.apiMode == ApiMode.DIRECT && it.directProvider == VoiceProvider.OPENAI && it.hasApiKey }
            ?.let { configRepository.getSavedProviderApiKey(it.id) }
            .orEmpty()
            .ifBlank { configRepository.getDirectApiKey(VoiceProvider.OPENAI) }

        val fallbackGeminiKey = audioCandidates
            .firstOrNull { it.apiMode == ApiMode.DIRECT && it.directProvider == VoiceProvider.GOOGLE_GEMINI && it.hasApiKey }
            ?.let { configRepository.getSavedProviderApiKey(it.id) }
            .orEmpty()
            .ifBlank { configRepository.getDirectApiKey(VoiceProvider.GOOGLE_GEMINI) }

        val hybridVoiceOverride = if (profile.voiceEndpointOverride.isBlank() && !profile.isLiveVoiceCapable) {
            audioCandidates.firstOrNull {
                it.apiMode == ApiMode.CUSTOM && (it.voiceEndpointOverride.isNotBlank() || it.baseUrl.contains("groq.com", ignoreCase = true))
            }?.let { it.voiceEndpointOverride.ifBlank { it.baseUrl } }.orEmpty()
        } else {
            profile.voiceEndpointOverride
        }

        val effectiveBaseUrl = if (profile.apiMode == ApiMode.DIRECT && !profile.directProvider.supportsLiveVoice) {
            if (profile.directProvider == VoiceProvider.ANTHROPIC) "https://api.anthropic.com"
            else "https://openrouter.ai/api/v1"
        } else {
            profile.baseUrl
        }

        activeEngine = engine
        val currentIdx = activeCandidateIndex

        val requestedLiveModel = if (profile.apiMode == ApiMode.DIRECT && !profile.directProvider.supportsLiveVoice) {
            profile.resolveChatModel()
        } else {
            profile.resolveVoiceModel()
        }

        val engineConfig = VoiceEngineConfig(
            apiMode = if (profile.apiMode == ApiMode.DIRECT && !profile.directProvider.supportsLiveVoice) {
                ApiMode.CUSTOM
            } else {
                profile.apiMode
            },
            provider = profile.directProvider,
            customBaseUrl = effectiveBaseUrl,
            model = requestedLiveModel,
            apiKey = apiKey,
            voice = voice,
            systemInstruction = instruction,
            outputVolume = config.outputVolume,
            speechSpeed = config.speechSpeed,
            customProtocol = if (profile.apiMode == ApiMode.DIRECT && !profile.directProvider.supportsLiveVoice) {
                profile.effectiveProtocol
            } else {
                profile.protocol
            },
            customHeaders = profile.customHeaders,
            timeoutSeconds = profile.timeoutSeconds,
            voiceEndpointOverride = hybridVoiceOverride,
            fallbackOpenAiKey = fallbackOpenAiKey,
            fallbackGeminiKey = fallbackGeminiKey,
            apiVersion = "v1beta"
        )

        val callbacks = object : VoiceEngineCallbacks {
            override fun onStateChanged(state: VoiceCallState) {
                if (engine !== activeEngine) return
                if (state is VoiceCallState.Listening || state is VoiceCallState.Speaking) {
                    providerRouter.clearCooldown(profile.id)
                }
                if (state is VoiceCallState.Error) {
                    providerRouter.markExhausted(profile.id, state.message)
                    val nextIdx = currentIdx + 1
                    val cfg = sessionConfigSnapshot
                    if (cfg != null && nextIdx < candidateQueue.size) {
                        activeCandidateIndex = nextIdx
                        launchCandidate(candidateQueue[nextIdx], cfg, isFailover = true)
                        return
                    }
                }
                if (state is VoiceCallState.Listening && !playedStartCueThisSession) {
                    playedStartCueThisSession = true
                    AudioCuePlayer.playCue(
                        appContext,
                        CueType.LISTEN_START,
                        configRepository.config.value.soundCuesEnabled
                    )
                } else if (state is VoiceCallState.Error) {
                    AudioCuePlayer.playCue(
                        appContext,
                        CueType.TASK_ERROR,
                        configRepository.config.value.soundCuesEnabled
                    )
                }
                _callState.value = state
                updateForegroundServiceNotification(state)
            }

            override fun onUserTranscript(text: String, append: Boolean, isFinal: Boolean) {
                if (engine !== activeEngine) return
                updateTranscript(TranscriptRole.USER, text, append, isFinal)
            }

            override fun onAssistantTranscript(text: String, append: Boolean, isFinal: Boolean) {
                if (engine !== activeEngine) return
                updateTranscript(TranscriptRole.ASSISTANT, text, append, isFinal)
            }

            override fun onInputAmplitude(level: Float) {
                if (engine !== activeEngine) return
                _inputAmplitude.value = level
            }

            override fun onOutputAmplitude(level: Float) {
                if (engine !== activeEngine) return
                _outputAmplitude.value = level
            }

            override fun onBargeIn() {
                if (engine !== activeEngine) return
                _bargeInPulse.value = System.currentTimeMillis()
                finalizePartial(TranscriptRole.ASSISTANT)
            }

            override fun onToolCall(request: ToolCallRequest, respond: (ToolCallResult) -> Unit) {
                if (engine !== activeEngine) return
                val handler = toolCallHandler
                if (handler != null) {
                    handler(request, respond)
                } else {
                    respond(ToolCallResult(request.callId, request.name, false, "Device control handler unavailable."))
                }
            }

            override fun onToolsUnavailableWarning(message: String?) {
                if (engine !== activeEngine) return
                _toolsUnavailableWarning.value = message
            }
        }

        if (engine is GeminiLiveEngine) {
            val cachedList = ModelDetector.getCachedLiveModels(apiKey, effectiveBaseUrl)
            if (cachedList.isNotEmpty()) {
                val chosen = ProviderRouter.selectLiveVoiceModel(requestedLiveModel, cachedList)
                engine.start(engineConfig.copy(model = chosen.modelId, apiVersion = chosen.apiVersion), callbacks)
                if (_isMuted.value) engine.setMuted(true)
                if (isPhoneCallPaused) engine.setPhoneCallPaused(true)
            } else {
                _callState.value = VoiceCallState.Connecting
                liveModelResolveJob?.cancel()
                liveModelResolveJob = controllerScope.launch {
                    val detected = ModelDetector.detectVerifiedGeminiLiveModel(
                        apiKey = apiKey,
                        customBaseUrl = effectiveBaseUrl,
                        preferredModel = requestedLiveModel
                    )
                    if (engine !== activeEngine) return@launch
                    val finalModel = detected?.modelId ?: requestedLiveModel
                    val finalVersion = detected?.apiVersion ?: "v1beta"
                    engine.start(engineConfig.copy(model = finalModel, apiVersion = finalVersion), callbacks)
                    if (_isMuted.value) engine.setMuted(true)
                    if (isPhoneCallPaused) engine.setPhoneCallPaused(true)
                }
            }
            return
        }

        engine.start(config = engineConfig, callbacks = callbacks)
        if (_isMuted.value) engine.setMuted(true)
        if (isPhoneCallPaused) engine.setPhoneCallPaused(true)
    }

    /**
     * Stops the active voice engine and returns finalized transcript entries plus duration.
     */
    fun endSession(): Pair<List<TranscriptEntry>, Long> {
        val currentTranscript = _transcript.value
            .map { it.copy(text = it.text.trim(), isPartial = false) }
            .filter { it.text.isNotBlank() }
        val durationSec = if (sessionStartedAtMs > 0L) {
            ((System.currentTimeMillis() - sessionStartedAtMs) / 1000L).coerceAtLeast(1L)
        } else 0L

        _isAutomationPaused.value = false
        networkMonitor.stop()
        stopEngineOnly(resetCallState = true)
        VesperVoiceForegroundService.stop(appContext)
        sessionStartedAtMs = 0L
        candidateQueue = emptyList()
        activeCandidateIndex = 0
        _failoverNotice.value = null
        _transcript.value = emptyList()
        return currentTranscript to durationSec
    }

    private fun stopEngineOnly(resetCallState: Boolean = true) {
        liveModelResolveJob?.cancel()
        liveModelResolveJob = null
        val engine = activeEngine
        activeEngine = null
        when (engine) {
            is GeminiLiveEngine -> engine.release()
            is OpenAiRealtimeEngine -> engine.release()
            is ThirdPartyVoiceEngine -> engine.release()
            else -> engine?.stop()
        }
        _inputAmplitude.value = 0f
        _outputAmplitude.value = 0f
        if (shouldResetMuteOnStop(resetCallState)) {
            _isMuted.value = false
            com.vesper.assistant.core.phone_control.VesperControlOverlayService.updateMicMutedState(false)
        }
        if (resetCallState) {
            _toolsUnavailableWarning.value = null
            _callState.value = VoiceCallState.Idle
            VesperVoiceForegroundService.stop(appContext)
        }
    }

    fun setAutomationPaused(paused: Boolean) {
        _isAutomationPaused.value = paused
        activeEngine?.setAutomationPaused(paused)
        if (paused) _inputAmplitude.value = 0f
        updateForegroundServiceNotification()
    }

    fun setPhoneCallPaused(paused: Boolean) {
        isPhoneCallPaused = paused
        activeEngine?.setPhoneCallPaused(paused)
        if (paused) _inputAmplitude.value = 0f
        updateForegroundServiceNotification()
    }

    fun setMediaEchoGuardActive(@Suppress("UNUSED_PARAMETER") active: Boolean) {
        // No-op: live voice mic stays continuous during external media playback.
    }

    fun speakConfirmation(text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || !_callState.value.isActive) return
        activeEngine?.speakText(clean)
    }

    private fun updateForegroundServiceNotification(state: VoiceCallState = _callState.value) {
        if (!state.isActive) {
            VesperVoiceForegroundService.stop(appContext)
            if (shownBackgroundLivePill) {
                shownBackgroundLivePill = false
                com.vesper.assistant.core.phone_control.VesperControlOverlayService.hide(appContext)
            }
            return
        }
        val statusText = when {
            isPhoneCallPaused -> appContext.getString(R.string.voice_fgs_in_call)
            _isAutomationPaused.value -> appContext.getString(R.string.voice_fgs_paused)
            state is VoiceCallState.Connecting -> appContext.getString(R.string.call_connecting)
            state is VoiceCallState.Reconnecting -> appContext.getString(R.string.call_reconnecting)
            _isMuted.value && state is VoiceCallState.Listening -> appContext.getString(R.string.call_muted)
            state is VoiceCallState.Speaking -> appContext.getString(R.string.call_speaking)
            else -> appContext.getString(R.string.call_listening)
        }
        VesperVoiceForegroundService.startOrUpdate(
            context = appContext,
            statusText = statusText,
            isAppInForeground = isUiInForeground
        )
        syncLiveOverlayPill(state)
    }

    @Volatile
    private var isUiInForeground: Boolean = true

    @Volatile
    private var shownBackgroundLivePill: Boolean = false

    fun setAppForegroundState(inForeground: Boolean) {
        isUiInForeground = inForeground
        val activeState = _callState.value
        if (activeState.isActive) {
            syncLiveOverlayPill(activeState)
        }
    }

    private fun syncLiveOverlayPill(state: VoiceCallState) {
        if (!_isAutomationPaused.value &&
            state.isActive &&
            !isUiInForeground &&
            android.provider.Settings.canDrawOverlays(appContext)
        ) {
            shownBackgroundLivePill = true
            com.vesper.assistant.core.phone_control.VesperControlOverlayService.showStatus(
                appContext,
                "VESPER • LIVE"
            )
        } else if (isUiInForeground && shownBackgroundLivePill && !_isAutomationPaused.value) {
            shownBackgroundLivePill = false
            com.vesper.assistant.core.phone_control.VesperControlOverlayService.hide(appContext)
        }
    }

    fun toggleMute() {
        val next = !_isMuted.value
        _isMuted.value = next
        activeEngine?.setMuted(next)
        com.vesper.assistant.core.phone_control.VesperControlOverlayService.updateMicMutedState(next)
        if (next) _inputAmplitude.value = 0f
        updateForegroundServiceNotification()
    }

    fun setOutputVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        configRepository.setOutputVolume(clamped)
        activeEngine?.setOutputVolume(clamped)
    }

    fun setSpeechSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.75f, 1.50f)
        configRepository.setSpeechSpeed(clamped)
        activeEngine?.setSpeechSpeed(clamped)
    }

    fun previewVoice(voice: VoiceProfile) {
        if (_callState.value.isActive) endSession()
        val cfg = configRepository.config.value
        val candidates = providerRouter.buildVoiceAudioCandidates(cfg.savedProviders)
        if (candidates.isNotEmpty()) {
            previewPlayer.previewWithFailover(
                voice = voice,
                candidates = candidates,
                router = providerRouter,
                resolveApiKey = { profile ->
                    configRepository.getSavedProviderApiKey(profile.id).ifBlank {
                        if (profile.apiMode == ApiMode.DIRECT) configRepository.getDirectApiKey(profile.directProvider)
                        else configRepository.getCustomApiKey()
                    }
                }
            )
            return
        }
        val apiKey = configRepository.getApiKey(cfg.provider, cfg.apiMode)
        previewPlayer.preview(
            voice = voice,
            apiMode = cfg.apiMode,
            provider = cfg.provider,
            customBaseUrl = cfg.customBaseUrl,
            apiKey = apiKey
        )
    }

    fun stopPreview() {
        previewPlayer.stop()
    }

    fun dismissError() {
        if (_callState.value is VoiceCallState.Error) {
            _callState.value = VoiceCallState.Idle
            VesperVoiceForegroundService.stop(appContext)
        }
    }

    private fun updateTranscript(role: TranscriptRole, text: String, append: Boolean, isFinal: Boolean) {
        _transcript.update { current ->
            val last = current.lastOrNull()
            when {
                text.isEmpty() && isFinal -> {
                    if (last != null && last.role == role && last.isPartial) {
                        current.dropLast(1) + last.copy(isPartial = false)
                    } else current
                }
                last != null && last.role == role && (last.isPartial || append) -> {
                    val merged = mergeTurnText(last.text, text, isAppend = append)
                    current.dropLast(1) + last.copy(text = merged, isPartial = !isFinal)
                }
                text.isNotBlank() -> {
                    (current + TranscriptEntry(
                        role = role,
                        text = text.trimStart(),
                        isPartial = !isFinal
                    )).takeLast(80)
                }
                else -> current
            }
        }
    }

    private fun mergeTurnText(existing: String, incoming: String, isAppend: Boolean): String {
        if (!isAppend) return incoming.trim()
        if (existing.isEmpty()) return incoming.trimStart()
        if (incoming.isEmpty()) return existing
        val needsSpace = !existing.last().isWhitespace() &&
            !incoming.first().isWhitespace() &&
            incoming.first() !in listOf('.', ',', '!', '?', ';', ':', '\'', '"', ')')
        return if (needsSpace && !existing.endsWith("-") && incoming.length > 1) {
            if (existing.last() in listOf('.', '!', '?', ';', ':')) "$existing $incoming"
            else existing + incoming
        } else {
            existing + incoming
        }
    }

    private fun finalizePartial(role: TranscriptRole) {
        _transcript.update { current ->
            val last = current.lastOrNull()
            if (last != null && last.role == role && last.isPartial) {
                current.dropLast(1) + last.copy(isPartial = false)
            } else current
        }
    }

    fun release() {
        _isAutomationPaused.value = false
        _toolsUnavailableWarning.value = null
        liveModelResolveJob?.cancel()
        networkMonitor.stop()
        stopEngineOnly()
        VesperVoiceForegroundService.stop(appContext)
        previewPlayer.release()
        controllerScope.cancel()
    }

    companion object {
        /** Manual mute must persist across failover/network reconnects and only reset on full session end. */
        fun shouldResetMuteOnStop(resetCallState: Boolean): Boolean = resetCallState
    }
}
