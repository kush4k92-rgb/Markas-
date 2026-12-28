package com.vesper.assistant.ui

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vesper.assistant.core.chat_engine.ChatAttachment
import com.vesper.assistant.core.chat_engine.ChatEngine
import com.vesper.assistant.core.chat_engine.ChatMessage
import com.vesper.assistant.core.chat_engine.ChatRole
import com.vesper.assistant.core.config.ApiMode
import com.vesper.assistant.core.config.AppConfig
import com.vesper.assistant.core.config.BackupManager
import com.vesper.assistant.core.config.BackupPayload
import com.vesper.assistant.core.config.ConfigRepository
import com.vesper.assistant.core.config.ConnectionTestResult
import com.vesper.assistant.core.config.CrashLogEntry
import com.vesper.assistant.core.config.CrashLogStore
import com.vesper.assistant.core.config.CustomApiProtocol
import com.vesper.assistant.core.config.CustomHeader
import com.vesper.assistant.core.config.DailyUsageSnapshot
import com.vesper.assistant.core.config.ExecutionMode
import com.vesper.assistant.core.config.ModelDetectResult
import com.vesper.assistant.core.config.ModelDetector
import com.vesper.assistant.core.config.ProviderRouter
import com.vesper.assistant.core.config.SavedProviderProfile
import com.vesper.assistant.core.config.UsageTracker
import com.vesper.assistant.core.config.VoiceProvider
import com.vesper.assistant.core.license.LicenseManager
import com.vesper.assistant.core.license.LicenseState
import com.vesper.assistant.core.memory.MemoryEntry
import com.vesper.assistant.core.memory.MemoryRepository
import com.vesper.assistant.core.personas.CustomPersonaRecord
import com.vesper.assistant.core.personas.PersonaManager
import com.vesper.assistant.core.personas.PersonaRepository
import com.vesper.assistant.core.personas.PersonaTone
import com.vesper.assistant.core.phone_control.DiagnosticsSnapshot
import com.vesper.assistant.core.phone_control.HandoverRequest
import com.vesper.assistant.core.phone_control.IntentGuard
import com.vesper.assistant.core.phone_control.PendingConfirmation
import com.vesper.assistant.core.phone_control.PermissionManager
import com.vesper.assistant.core.phone_control.PermissionsSummary
import com.vesper.assistant.core.phone_control.PhoneControlOrchestrator
import com.vesper.assistant.core.phone_control.VesperControlOverlayService
import com.vesper.assistant.core.privacy.PrivacyShieldRepository
import com.vesper.assistant.core.privacy.ShieldedAppItem
import com.vesper.assistant.core.sessions.SessionMessage
import com.vesper.assistant.core.sessions.SessionRecord
import com.vesper.assistant.core.sessions.SessionRepository
import com.vesper.assistant.core.updater.AppUpdateChecker
import com.vesper.assistant.core.updater.UpdateCheckResult
import com.vesper.assistant.core.updater.UpdateManifest
import com.vesper.assistant.core.voice_engine.TranscriptRole
import com.vesper.assistant.core.voice_engine.VoiceCallState
import com.vesper.assistant.core.voice_engine.VoiceSessionController
import com.vesper.assistant.core.voices.PreviewState
import com.vesper.assistant.core.voices.VoiceProfile
import com.vesper.assistant.core.voices.VoiceRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.UUID

sealed interface VesperScreen {
    data object Home : VesperScreen
    data object Chat : VesperScreen
    data object ActiveVoice : VesperScreen
    data object Settings : VesperScreen
    data object AiHub : VesperScreen
    data object AiProvider : VesperScreen
    data object VoiceStudio : VesperScreen
    data object CustomApp : VesperScreen
    data object Permissions : VesperScreen
    data object PrivacyShield : VesperScreen
    data object Memory : VesperScreen
    data object PersonaBuilder : VesperScreen
    data object License : VesperScreen
    data object Onboarding : VesperScreen
}

class VesperViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    val configRepository = ConfigRepository(appContext)
    val sessionRepository = SessionRepository(appContext)
    val memoryRepository = MemoryRepository(appContext)
    val personaRepository = PersonaRepository(appContext)
    val privacyShieldRepository = PrivacyShieldRepository.getInstance(appContext)
    val usageTracker = UsageTracker.getInstance(appContext)
    val licenseManager = LicenseManager(appContext)
    val updateChecker = AppUpdateChecker(appContext)
    val providerRouter = ProviderRouter()
    private val chatEngine = ChatEngine()
    val phoneControlOrchestrator = PhoneControlOrchestrator.getInstance(appContext)
    val voiceController = VoiceSessionController(
        context = appContext,
        configRepository = configRepository,
        providerRouter = providerRouter
    )

    val config: StateFlow<AppConfig> = configRepository.config
    val sessions: StateFlow<List<SessionRecord>> = sessionRepository.sessions
    val memories: StateFlow<List<MemoryEntry>> = memoryRepository.memories
    val customPersonas: StateFlow<List<CustomPersonaRecord>> = personaRepository.customPersonas
    val protectedPackages: StateFlow<Set<String>> = privacyShieldRepository.protectedPackages
    val dailyUsage: StateFlow<DailyUsageSnapshot> = usageTracker.usage
    val licenseState: StateFlow<LicenseState> = licenseManager.state
    val callState: StateFlow<VoiceCallState> = voiceController.callState
    val inputAmplitude: StateFlow<Float> = voiceController.inputAmplitude
    val outputAmplitude: StateFlow<Float> = voiceController.outputAmplitude
    val isMuted: StateFlow<Boolean> = voiceController.isMuted
    val bargeInPulse: StateFlow<Long> = voiceController.bargeInPulse
    val voiceFailoverNotice: StateFlow<String?> = voiceController.failoverNotice
    val voiceToolsWarning: StateFlow<String?> = voiceController.toolsUnavailableWarning
    val previewState: StateFlow<PreviewState> = voiceController.previewPlayer.state

    private val _currentScreen = MutableStateFlow<VesperScreen>(
        if (configRepository.config.value.hasCompletedOnboarding) VesperScreen.Home else VesperScreen.Onboarding
    )
    val currentScreen: StateFlow<VesperScreen> = _currentScreen.asStateFlow()

    private var returnScreenBeforeVoice: VesperScreen = VesperScreen.Home
    private var returnScreenBeforeSettings: VesperScreen = VesperScreen.Home

    private val _isMenuOpen = MutableStateFlow(false)
    val isMenuOpen: StateFlow<Boolean> = _isMenuOpen.asStateFlow()

    private val _activeSessionId = MutableStateFlow<String?>(null)
    val activeSessionId: StateFlow<String?> = _activeSessionId.asStateFlow()
    private var activeSessionStartedMs: Long = 0L

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _inputText = MutableStateFlow("")
    val inputText: StateFlow<String> = _inputText.asStateFlow()

    private val _pendingAttachment = MutableStateFlow<ChatAttachment?>(null)
    val pendingAttachment: StateFlow<ChatAttachment?> = _pendingAttachment.asStateFlow()

    private val _isChatStreaming = MutableStateFlow(false)
    val isChatStreaming: StateFlow<Boolean> = _isChatStreaming.asStateFlow()

    private val _chatFailoverNotice = MutableStateFlow<String?>(null)
    val chatFailoverNotice: StateFlow<String?> = _chatFailoverNotice.asStateFlow()

    private val _isDetectingModels = MutableStateFlow(false)
    val isDetectingModels: StateFlow<Boolean> = _isDetectingModels.asStateFlow()

    private val _isTestingConnection = MutableStateFlow(false)
    val isTestingConnection: StateFlow<Boolean> = _isTestingConnection.asStateFlow()

    private val _providerStatusMessage = MutableStateFlow<String?>(null)
    val providerStatusMessage: StateFlow<String?> = _providerStatusMessage.asStateFlow()

    private val _providerStatusIsError = MutableStateFlow(false)
    val providerStatusIsError: StateFlow<Boolean> = _providerStatusIsError.asStateFlow()

    private val _editingProfile = MutableStateFlow<SavedProviderProfile?>(null)
    val editingProfile: StateFlow<SavedProviderProfile?> = _editingProfile.asStateFlow()

    private val _editingApiKey = MutableStateFlow("")
    val editingApiKey: StateFlow<String> = _editingApiKey.asStateFlow()

    private val _formResetToken = MutableStateFlow(0)
    val formResetToken: StateFlow<Int> = _formResetToken.asStateFlow()

    private val _cooldownSecondsByProvider = MutableStateFlow<Map<String, Int>>(emptyMap())
    val cooldownSecondsByProvider: StateFlow<Map<String, Int>> = _cooldownSecondsByProvider.asStateFlow()

    private val _permissionsSummary = MutableStateFlow(PermissionManager.loadSummary(appContext))
    val permissionsSummary: StateFlow<PermissionsSummary> = _permissionsSummary.asStateFlow()

    private val _showPermissionsShortcut = MutableStateFlow(false)
    val showPermissionsShortcut: StateFlow<Boolean> = _showPermissionsShortcut.asStateFlow()

    val pendingConfirmation: StateFlow<PendingConfirmation?> = VesperControlOverlayService.inAppConfirmation
    val pendingHandover: StateFlow<HandoverRequest?> = VesperControlOverlayService.inAppHandover
    val diagnosticsSnapshot: StateFlow<DiagnosticsSnapshot> = phoneControlOrchestrator.diagnostics
    private val _latestCrashReport = MutableStateFlow<CrashLogEntry?>(CrashLogStore.readLatest(appContext))
    val latestCrashReport: StateFlow<CrashLogEntry?> = _latestCrashReport.asStateFlow()

    private val _shieldApps = MutableStateFlow<List<ShieldedAppItem>>(emptyList())
    val shieldApps: StateFlow<List<ShieldedAppItem>> = _shieldApps.asStateFlow()

    private val _showBackupDialog = MutableStateFlow(false)
    val showBackupDialog: StateFlow<Boolean> = _showBackupDialog.asStateFlow()
    private val _backupStatusMessage = MutableStateFlow<String?>(null)
    val backupStatusMessage: StateFlow<String?> = _backupStatusMessage.asStateFlow()
    private val _backupStatusIsError = MutableStateFlow(false)
    val backupStatusIsError: StateFlow<Boolean> = _backupStatusIsError.asStateFlow()

    private val _licenseStatusMessage = MutableStateFlow<String?>(null)
    val licenseStatusMessage: StateFlow<String?> = _licenseStatusMessage.asStateFlow()
    private val _licenseStatusIsError = MutableStateFlow(false)
    val licenseStatusIsError: StateFlow<Boolean> = _licenseStatusIsError.asStateFlow()
    private val _isActivatingLicense = MutableStateFlow(false)
    val isActivatingLicense: StateFlow<Boolean> = _isActivatingLicense.asStateFlow()

    private val _availableUpdate = MutableStateFlow<UpdateManifest?>(null)
    val availableUpdate: StateFlow<UpdateManifest?> = _availableUpdate.asStateFlow()
    private val _isDownloadingUpdate = MutableStateFlow(false)
    val isDownloadingUpdate: StateFlow<Boolean> = _isDownloadingUpdate.asStateFlow()
    private val _updateProgress = MutableStateFlow(0f)
    val updateProgress: StateFlow<Float> = _updateProgress.asStateFlow()
    private val _updateErrorMessage = MutableStateFlow<String?>(null)
    val updateErrorMessage: StateFlow<String?> = _updateErrorMessage.asStateFlow()

    private var lastDeletedProvider: Pair<SavedProviderProfile, String>? = null
    private var lastDeletedSessions: List<SessionRecord> = emptyList()
    private var lastHandledVoicePrompt: String = ""
    private var chatJob: Job? = null
    private var noticeDismissJob: Job? = null
    private var lastSentAttachment: ChatAttachment? = null
    private var returnToOnboardingAfterSetup: Boolean = false

    init {
        voiceController.setMemoriesProvider {
            memoryRepository.promptMemories(config.value.memoryEnabled)
        }
        voiceController.setPersonaResolver { id ->
            personaRepository.findPersonaProfile(id)
        }
        if (configRepository.config.value.floatingTriggerEnabled) {
            VesperControlOverlayService.setQuickTriggerEnabled(appContext, true)
        }
        voiceController.setOnExternalEndCall {
            viewModelScope.launch {
                endActiveVoiceSession()
            }
        }
        voiceController.setToolCallHandler { req, respond ->
            viewModelScope.launch {
                val candidates = providerRouter.buildChatCandidates(config.value.savedProviders)
                val result = phoneControlOrchestrator.executeToolCall(
                    request = req,
                    router = providerRouter,
                    candidates = candidates,
                    resolveApiKey = ::resolveProviderApiKey,
                    onAutomationPauseChanged = { paused -> voiceController.setAutomationPaused(paused) }
                )
                _showPermissionsShortcut.value = result.needsPermissionsShortcut
                if (!result.success || result.needsPermissionsShortcut) {
                    showChatFailoverNotice(result.resultText.take(90))
                }
                respond(result)
            }
        }
        viewModelScope.launch {
            while (true) {
                _cooldownSecondsByProvider.value = providerRouter.activeCooldownsSnapshot()
                delay(1_000L)
            }
        }
        viewModelScope.launch {
            voiceController.transcript.collect { entries ->
                val lastUser = entries.lastOrNull { it.role == TranscriptRole.USER } ?: return@collect
                val text = lastUser.text.trim()
                if (text.isEmpty()) return@collect

                // Instant emergency stop even on partial live transcripts
                if (IntentGuard.isEmergencyStop(text) && phoneControlOrchestrator.isRunning.value) {
                    phoneControlOrchestrator.emergencyStop("Voice emergency stop: \"$text\"")
                    showChatFailoverNotice("Stopped automation.")
                    return@collect
                }

                if (lastUser.isPartial || text.length < 2 || text == lastHandledVoicePrompt) return@collect
                lastHandledVoicePrompt = text
                val candidates = providerRouter.buildChatCandidates(config.value.savedProviders)
                val outcome = phoneControlOrchestrator.handleUtterance(
                    userPrompt = text,
                    router = providerRouter,
                    candidates = candidates,
                    resolveApiKey = ::resolveProviderApiKey,
                    onAutomationPauseChanged = { paused -> voiceController.setAutomationPaused(paused) },
                    isAssistantSpeaking = voiceController.isAssistantSpeakingNow()
                )
                if (outcome.handled) {
                    _showPermissionsShortcut.value = outcome.needsPermissionsShortcut
                    showChatFailoverNotice(outcome.responseText.take(90))
                    voiceController.speakConfirmation(outcome.responseText)
                }
            }
        }
    }

    fun refreshPermissions() {
        _permissionsSummary.value = PermissionManager.loadSummary(appContext)
        phoneControlOrchestrator.refreshDiagnostics()
    }

    fun refreshDiagnostics() {
        phoneControlOrchestrator.refreshDiagnostics()
        _latestCrashReport.value = CrashLogStore.readLatest(appContext)
    }

    fun setAppForegroundState(inForeground: Boolean) {
        voiceController.setAppForegroundState(inForeground)
    }

    fun resolveConfirmation(allowed: Boolean) {
        VesperControlOverlayService.resolvePendingConfirmation(allowed)
    }

    fun resolveHandover(resume: Boolean) {
        VesperControlOverlayService.resolvePendingHandover(resume)
    }

    private fun resolveProviderApiKey(profile: SavedProviderProfile): String =
        if (profile.id == "legacy") {
            if (profile.apiMode == ApiMode.CUSTOM) configRepository.getCustomApiKey()
            else configRepository.getDirectApiKey(profile.directProvider)
        } else {
            configRepository.getSavedProviderApiKey(profile.id).ifBlank {
                if (profile.apiMode == ApiMode.DIRECT) configRepository.getDirectApiKey(profile.directProvider)
                else configRepository.getCustomApiKey()
            }
        }

    fun setMenuOpen(open: Boolean) {
        _isMenuOpen.value = open
    }

    fun updateInputText(text: String) {
        _inputText.value = text
    }

    fun clearAttachment() {
        _pendingAttachment.value = null
    }

    fun attachDocument(uri: Uri) {
        viewModelScope.launch {
            val attachment = withContext(Dispatchers.IO) { readAttachment(uri) }
            if (attachment != null) {
                _pendingAttachment.value = attachment
            }
        }
    }

    private fun readAttachment(uri: Uri): ChatAttachment? = try {
        val resolver = appContext.contentResolver
        val mimeType = resolver.getType(uri) ?: "application/octet-stream"
        var displayName = "Attachment"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    cursor.getString(idx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                }
            }
        }
        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        val cappedBytes = if (bytes.size > MAX_ATTACHMENT_BYTES) bytes.copyOf(MAX_ATTACHMENT_BYTES) else bytes
        val isText = mimeType.startsWith("text/", ignoreCase = true) ||
            mimeType.contains("json", ignoreCase = true) ||
            mimeType.contains("xml", ignoreCase = true) ||
            mimeType.contains("csv", ignoreCase = true)
        ChatAttachment(
            uriString = uri.toString(),
            displayName = displayName,
            mimeType = mimeType,
            base64Data = if (!isText) Base64.encodeToString(cappedBytes, Base64.NO_WRAP) else null,
            textContent = if (isText) cappedBytes.toString(Charsets.UTF_8).take(12_000) else null
        )
    } catch (_: Exception) {
        null
    }

    fun openSettings() {
        _isMenuOpen.value = false
        val current = _currentScreen.value
        if (current != VesperScreen.Settings &&
            current != VesperScreen.AiHub &&
            current != VesperScreen.AiProvider &&
            current != VesperScreen.VoiceStudio &&
            current != VesperScreen.CustomApp &&
            current != VesperScreen.Permissions &&
            current != VesperScreen.PrivacyShield &&
            current != VesperScreen.Memory &&
            current != VesperScreen.PersonaBuilder &&
            current != VesperScreen.License
        ) {
            returnScreenBeforeSettings = current
        }
        _providerStatusMessage.value = null
        usageTracker.refreshIfNewDay()
        _currentScreen.value = VesperScreen.Settings
    }

    fun openAiHub() {
        _isMenuOpen.value = false
        _providerStatusMessage.value = null
        usageTracker.refreshIfNewDay()
        _currentScreen.value = VesperScreen.AiHub
    }

    fun openCustomApp() {
        _isMenuOpen.value = false
        refreshPermissions()
        _currentScreen.value = VesperScreen.CustomApp
    }

    fun openPermissions() {
        _isMenuOpen.value = false
        val current = _currentScreen.value
        if (current == VesperScreen.Onboarding) {
            returnToOnboardingAfterSetup = true
        } else if (current != VesperScreen.CustomApp && current != VesperScreen.Permissions && current != VesperScreen.Settings) {
            returnScreenBeforeSettings = current
        }
        refreshPermissions()
        _showPermissionsShortcut.value = false
        _currentScreen.value = VesperScreen.Permissions
    }

    fun openPrivacyShield() {
        refreshShieldApps()
        _currentScreen.value = VesperScreen.PrivacyShield
    }

    fun openMemory() {
        _currentScreen.value = VesperScreen.Memory
    }

    fun openPersonaBuilder() {
        _currentScreen.value = VesperScreen.PersonaBuilder
    }

    fun openLicense() {
        _licenseStatusMessage.value = null
        _currentScreen.value = VesperScreen.License
    }

    fun openAiProvider(fromOnboarding: Boolean = false) {
        returnToOnboardingAfterSetup = fromOnboarding
        _providerStatusMessage.value = null
        _currentScreen.value = VesperScreen.AiProvider
    }

    fun openVoiceStudio() {
        _currentScreen.value = VesperScreen.VoiceStudio
    }

    fun completeOnboarding() {
        returnToOnboardingAfterSetup = false
        configRepository.setOnboardingCompleted(true)
        _currentScreen.value = VesperScreen.Home
    }

    fun toggleExecutionMode() {
        val next = if (config.value.executionMode == ExecutionMode.FAST) ExecutionMode.BG else ExecutionMode.FAST
        configRepository.setExecutionMode(next)
        showChatFailoverNotice("Switched to ${next.label} mode")
    }

    fun setExecutionMode(mode: ExecutionMode) {
        configRepository.setExecutionMode(mode)
    }

    fun setFloatingTriggerEnabled(enabled: Boolean) {
        if (enabled && !android.provider.Settings.canDrawOverlays(appContext)) {
            showChatFailoverNotice("Grant Overlay permission in Permissions first.")
            openPermissions()
            return
        }
        configRepository.setFloatingTriggerEnabled(enabled)
        VesperControlOverlayService.setQuickTriggerEnabled(appContext, enabled)
    }

    fun setSoundCuesEnabled(enabled: Boolean) {
        configRepository.setSoundCuesEnabled(enabled)
    }

    fun setVisionDailyCap(cap: Int) {
        configRepository.setVisionDailyCap(cap)
    }

    fun refreshShieldApps() {
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) { privacyShieldRepository.loadInstalledAppsList() }
            _shieldApps.value = loaded
        }
    }

    fun toggleProtectedApp(packageName: String, protected: Boolean) {
        privacyShieldRepository.setAppProtected(packageName, protected)
    }

    fun setMemoryEnabled(enabled: Boolean) {
        configRepository.setMemoryEnabled(enabled)
    }

    fun addMemory(text: String) {
        memoryRepository.addOrUpdate(text, category = "Manual")
    }

    fun editMemory(id: String, newText: String) {
        memoryRepository.edit(id, newText)
    }

    fun deleteMemory(id: String) {
        memoryRepository.delete(id)
    }

    fun clearAllMemories() {
        memoryRepository.clearAll()
    }

    fun saveCustomPersona(
        id: String?,
        name: String,
        roleTitle: String,
        tone: PersonaTone,
        instructions: String
    ) {
        personaRepository.saveCustomPersona(id, name, roleTitle, tone, instructions)
    }

    fun deleteCustomPersona(id: String) {
        personaRepository.deleteCustomPersona(id)
    }

    fun openBackupDialog() {
        _backupStatusMessage.value = null
        _showBackupDialog.value = true
    }

    fun dismissBackupDialog() {
        _showBackupDialog.value = false
    }

    fun buildEncryptedBackup(password: String, includeApiKeys: Boolean): Result<String> {
        return try {
            val cfg = config.value
            val keysMap = if (includeApiKeys) {
                buildMap {
                    cfg.savedProviders.forEach { p ->
                        val k = configRepository.getSavedProviderApiKey(p.id)
                        if (k.isNotBlank()) put(p.id, k)
                    }
                }
            } else emptyMap()
            val payload = BackupPayload(
                includeApiKeys = includeApiKeys,
                configJson = BackupManager.buildConfigJson(cfg),
                providersJson = BackupManager.buildProvidersJson(cfg.savedProviders),
                customPersonasJson = personaRepository.exportJson(),
                memoriesJson = memoryRepository.exportJson(),
                privacyShieldPackages = privacyShieldRepository.protectedPackages.value,
                apiKeysMap = keysMap
            )
            Result.success(BackupManager.encryptPayload(payload, password))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun exportBackupToUri(uri: Uri, password: String, includeApiKeys: Boolean) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                buildEncryptedBackup(password, includeApiKeys).mapCatching { encrypted ->
                    val out = appContext.contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException("Unable to open destination file.")
                    out.use { it.write(encrypted.toByteArray(Charsets.UTF_8)) }
                }
            }
            if (result.isSuccess) {
                _backupStatusIsError.value = false
                _backupStatusMessage.value = "Encrypted backup saved."
            } else {
                _backupStatusIsError.value = true
                _backupStatusMessage.value = result.exceptionOrNull()?.message ?: "Export failed."
            }
        }
    }

    fun importBackupFromUri(uri: Uri, password: String) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val raw = appContext.contentResolver.openInputStream(uri)
                        ?.use { it.readBytes().toString(Charsets.UTF_8) }
                        ?: throw IllegalStateException("Unable to read backup file.")
                    val payload = BackupManager.decryptPayload(raw, password)

                    // Apply preferences
                    payload.configJson.let { obj ->
                        if (obj.has("selectedVoiceId")) configRepository.setSelectedVoice(obj.optString("selectedVoiceId"))
                        if (obj.has("outputVolume")) configRepository.setOutputVolume(obj.optDouble("outputVolume", 1.0).toFloat())
                        if (obj.has("speechSpeed")) configRepository.setSpeechSpeed(obj.optDouble("speechSpeed", 1.0).toFloat())
                        if (obj.has("executionMode")) configRepository.setExecutionMode(ExecutionMode.fromId(obj.optString("executionMode")))
                        if (obj.has("visionDailyCap")) configRepository.setVisionDailyCap(obj.optInt("visionDailyCap", 40))
                        if (obj.has("memoryEnabled")) configRepository.setMemoryEnabled(obj.optBoolean("memoryEnabled", true))
                    }

                    // Restore custom personas & memories & privacy shield
                    personaRepository.importJson(payload.customPersonasJson)
                    memoryRepository.importJson(payload.memoriesJson)
                    if (payload.privacyShieldPackages.isNotEmpty()) {
                        privacyShieldRepository.replaceProtectedPackages(payload.privacyShieldPackages)
                    }

                    // Restore providers (with optional keys)
                    val restoredProviders = BackupManager.parseProvidersJson(payload.providersJson)
                    restoredProviders.forEach { profile ->
                        val key = payload.apiKeysMap[profile.id].orEmpty()
                        configRepository.upsertSavedProvider(profile, key, clearKeyIfBlank = false)
                    }
                    restoredProviders.size
                }
            }
            if (result.isSuccess) {
                _backupStatusIsError.value = false
                _backupStatusMessage.value = "Restored backup (${result.getOrNull() ?: 0} providers)."
            } else {
                _backupStatusIsError.value = true
                _backupStatusMessage.value = result.exceptionOrNull()?.message ?: "Restore failed."
            }
        }
    }

    fun activateLicense(rawKey: String) {
        _isActivatingLicense.value = true
        _licenseStatusMessage.value = null
        viewModelScope.launch {
            val res = licenseManager.activate(rawKey)
            _isActivatingLicense.value = false
            if (res.isSuccess) {
                _licenseStatusIsError.value = false
                _licenseStatusMessage.value = "Pro license activated."
            } else {
                _licenseStatusIsError.value = true
                _licenseStatusMessage.value = res.exceptionOrNull()?.message ?: "Invalid license key."
            }
        }
    }

    fun deactivateLicense() {
        licenseManager.deactivate()
        _licenseStatusIsError.value = false
        _licenseStatusMessage.value = "License deactivated."
    }

    fun checkForUpdates() {
        viewModelScope.launch {
            _updateErrorMessage.value = null
            when (val res = updateChecker.checkForUpdates()) {
                is UpdateCheckResult.UpdateAvailable -> {
                    _availableUpdate.value = res.manifest
                }
                UpdateCheckResult.UpToDate -> {
                    showChatFailoverNotice("You're on the latest version (v${com.vesper.assistant.BuildConfig.VERSION_NAME}).")
                }
                is UpdateCheckResult.NotConfigured -> {
                    showChatFailoverNotice("VESPER v${res.currentVersion} is installed.")
                }
                is UpdateCheckResult.Error -> {
                    showChatFailoverNotice(res.message)
                }
            }
        }
    }

    fun downloadAndInstallUpdate() {
        val manifest = _availableUpdate.value ?: return
        _isDownloadingUpdate.value = true
        _updateProgress.value = 0f
        _updateErrorMessage.value = null
        viewModelScope.launch {
            val fileRes = updateChecker.downloadAndVerifyApk(manifest) { p ->
                _updateProgress.value = p
            }
            _isDownloadingUpdate.value = false
            val file = fileRes.getOrElse {
                _updateErrorMessage.value = it.message ?: "Download failed."
                return@launch
            }
            val installRes = updateChecker.launchInstaller(file)
            if (installRes.isFailure) {
                _updateErrorMessage.value = installRes.exceptionOrNull()?.message
            } else {
                _availableUpdate.value = null
            }
        }
    }

    fun dismissUpdateDialog() {
        _availableUpdate.value = null
        _updateErrorMessage.value = null
    }

    fun navigateBack() {
        when (_currentScreen.value) {
            VesperScreen.Permissions -> {
                refreshPermissions()
                if (returnToOnboardingAfterSetup) {
                    returnToOnboardingAfterSetup = false
                    _currentScreen.value = VesperScreen.Onboarding
                } else {
                    _currentScreen.value = VesperScreen.CustomApp
                }
            }
            VesperScreen.PrivacyShield -> {
                _currentScreen.value = VesperScreen.CustomApp
            }
            VesperScreen.CustomApp -> {
                _currentScreen.value = VesperScreen.Settings
            }
            VesperScreen.Memory, VesperScreen.License -> {
                _currentScreen.value = VesperScreen.Settings
            }
            VesperScreen.PersonaBuilder -> {
                _currentScreen.value = VesperScreen.AiHub
            }
            VesperScreen.AiProvider -> {
                _editingProfile.value = null
                _editingApiKey.value = ""
                if (returnToOnboardingAfterSetup) {
                    returnToOnboardingAfterSetup = false
                    _currentScreen.value = VesperScreen.Onboarding
                } else {
                    _currentScreen.value = VesperScreen.AiHub
                }
            }
            VesperScreen.VoiceStudio -> {
                voiceController.stopPreview()
                _currentScreen.value = VesperScreen.AiHub
            }
            VesperScreen.AiHub -> {
                _currentScreen.value = VesperScreen.Settings
            }
            VesperScreen.Settings -> {
                _currentScreen.value = returnScreenBeforeSettings
            }
            VesperScreen.ActiveVoice -> {
                endActiveVoiceSession()
            }
            VesperScreen.Onboarding -> Unit
            VesperScreen.Chat, VesperScreen.Home -> {
                if (_isMenuOpen.value) _isMenuOpen.value = false
            }
        }
    }

    fun newChat() {
        cancelChatStreaming()
        _isMenuOpen.value = false
        _activeSessionId.value = null
        activeSessionStartedMs = 0L
        _messages.value = emptyList()
        _inputText.value = ""
        _pendingAttachment.value = null
        _chatFailoverNotice.value = null
        _currentScreen.value = VesperScreen.Home
    }

    fun openSession(record: SessionRecord) {
        cancelChatStreaming()
        _isMenuOpen.value = false
        _activeSessionId.value = record.id
        activeSessionStartedMs = record.timestampMs
        _messages.value = record.messages.map {
            ChatMessage(
                role = if (it.role == "user") ChatRole.USER else ChatRole.ASSISTANT,
                text = it.text,
                attachmentName = it.attachmentName
            )
        }
        _inputText.value = ""
        _pendingAttachment.value = null
        _chatFailoverNotice.value = null
        _currentScreen.value = VesperScreen.Chat
    }

    fun toggleSaveSession(sessionId: String) {
        sessionRepository.toggleSaved(sessionId)
    }

    fun renameSession(sessionId: String, newTitle: String) {
        sessionRepository.renameSession(sessionId, newTitle)
    }

    fun deleteSession(sessionId: String) {
        val removed = sessionRepository.deleteSession(sessionId)
        if (removed != null) {
            lastDeletedSessions = listOf(removed)
        }
        if (_activeSessionId.value == sessionId) {
            newChat()
        }
    }

    fun deleteSessions(sessionIds: Set<String>) {
        if (sessionIds.isEmpty()) return
        val removed = sessionRepository.deleteSessions(sessionIds)
        if (removed.isNotEmpty()) {
            lastDeletedSessions = removed
        }
        if (_activeSessionId.value in sessionIds) {
            newChat()
        }
    }

    fun undoDeleteSessions() {
        val toRestore = lastDeletedSessions
        if (toRestore.isEmpty()) return
        lastDeletedSessions = emptyList()
        sessionRepository.restoreSessions(toRestore)
    }

    fun retryLastMessage() {
        if (_isChatStreaming.value) return
        val current = _messages.value
        val lastErrorIdx = current.indexOfLast { it.isError }
        if (lastErrorIdx == -1) return
        val lastUser = current.take(lastErrorIdx).lastOrNull { it.role == ChatRole.USER } ?: return
        val attachmentToReuse = if (lastUser.attachmentName != null &&
            lastSentAttachment?.displayName == lastUser.attachmentName
        ) lastSentAttachment else null

        val cleaned = current.toMutableList().apply {
            removeAt(lastErrorIdx)
            val userIdx = indexOfLast { it.id == lastUser.id }
            if (userIdx >= 0) removeAt(userIdx)
        }
        _messages.value = cleaned
        sendChatInternal(text = lastUser.text, attachment = attachmentToReuse)
    }

    fun sendMessage() {
        val text = _inputText.value.trim()
        val attachment = _pendingAttachment.value
        if ((text.isEmpty() && attachment == null) || _isChatStreaming.value) return
        _inputText.value = ""
        _pendingAttachment.value = null
        sendChatInternal(text = text, attachment = attachment)
    }

    private fun showChatFailoverNotice(text: String) {
        noticeDismissJob?.cancel()
        _chatFailoverNotice.value = text
        noticeDismissJob = viewModelScope.launch {
            delay(4_500L)
            _chatFailoverNotice.value = null
        }
    }

    fun executePendingBackgroundCommand(pending: com.vesper.assistant.core.phone_control.PendingBackgroundCommand) {
        val cfg = config.value
        val candidates = providerRouter.buildChatCandidates(cfg.savedProviders)
        viewModelScope.launch {
            val outcome = phoneControlOrchestrator.handleUtterance(
                userPrompt = pending.originalCommand,
                router = providerRouter,
                candidates = candidates,
                resolveApiKey = ::resolveProviderApiKey,
                onAutomationPauseChanged = { paused -> voiceController.setAutomationPaused(paused) },
                isAssistantSpeaking = voiceController.isAssistantSpeakingNow()
            )
            ensureSessionStarted()
            _messages.update {
                it + ChatMessage(
                    role = ChatRole.ASSISTANT,
                    text = if (outcome.handled) outcome.responseText else "Couldn't complete background command: ${pending.originalCommand}",
                    isError = !outcome.handled
                )
            }
            persistCurrentThread()
            val verified = com.vesper.assistant.core.phone_control.PhoneControlOrchestrator.isOutcomeStrictlyVerified(outcome)
            if (verified && pending.returnPackage.isNotBlank() && pending.returnPackage != getApplication<Application>().packageName) {
                com.vesper.assistant.core.phone_control.PhoneControlTools.openApp(getApplication(), pending.returnPackage)
            }
        }
    }

    private fun sendChatInternal(text: String, attachment: ChatAttachment?) {
        val cfg = config.value
        val candidates = providerRouter.buildChatCandidates(cfg.savedProviders)
        lastSentAttachment = attachment

        val activeCandidates = if (candidates.isNotEmpty()) {
            candidates
        } else {
            val isCustom = cfg.apiMode == ApiMode.CUSTOM
            val legacyKey = if (isCustom) configRepository.getCustomApiKey()
            else configRepository.getDirectApiKey(cfg.provider)
            val legacyReady = if (isCustom) {
                cfg.customBaseUrl.isNotBlank() && cfg.customModelId.isNotBlank() &&
                    (legacyKey.isNotBlank() || CustomApiProtocol.isLocalEndpoint(cfg.customBaseUrl))
            } else {
                legacyKey.isNotBlank()
            }
            if (legacyReady) {
                listOf(
                    SavedProviderProfile(
                        id = "legacy",
                        apiMode = cfg.apiMode,
                        displayName = if (cfg.apiMode == ApiMode.DIRECT) {
                            SavedProviderProfile.shortDirectName(cfg.provider)
                        } else {
                            SavedProviderProfile.inferCustomDisplayName(cfg.customBaseUrl)
                        },
                        directProvider = cfg.provider,
                        baseUrl = cfg.customBaseUrl,
                        modelId = cfg.activeChatModel,
                        protocol = cfg.customProtocol,
                        customHeaders = cfg.customHeaders,
                        timeoutSeconds = cfg.customTimeoutSeconds,
                        voiceEndpointOverride = cfg.customVoiceEndpointOverride,
                        personaId = cfg.selectedPersonaId,
                        hasApiKey = true
                    )
                )
            } else {
                emptyList()
            }
        }

        // 1. Check actionable photo command WITH attached image BEFORE calling Vision AI
        val isImageAttachment = attachment?.mimeType?.startsWith("image/") == true
        if (isImageAttachment && text.isNotBlank() &&
            IntentGuard.isPhotoActionIntent(text) && !IntentGuard.isPureVisualQuestion(text)
        ) {
            val parsedPhoto = com.vesper.assistant.core.phone_control.OfflineCommandRouter
                .parsePhotoCommand(com.vesper.assistant.core.phone_control.SpeechNormalizer.normalizeForIntent(text))
            if (parsedPhoto != null) {
                ensureSessionStarted()
                val userMsg = ChatMessage(
                    role = ChatRole.USER,
                    text = text,
                    attachmentName = attachment?.displayName,
                    attachmentMimeType = attachment?.mimeType
                )
                val assistantMsgId = UUID.randomUUID().toString()
                _messages.update {
                    it + userMsg + ChatMessage(id = assistantMsgId, role = ChatRole.ASSISTANT, text = "", isStreaming = true)
                }
                _isChatStreaming.value = true
                _currentScreen.value = VesperScreen.Chat
                chatJob?.cancel()
                chatJob = viewModelScope.launch {
                    val attachedUri = attachment?.uriString?.takeIf { it.isNotBlank() }?.let { android.net.Uri.parse(it) }
                    val outcome = phoneControlOrchestrator.executeParsedPhotoCommand(parsedPhoto, attachedUri)
                    _showPermissionsShortcut.value = outcome.needsPermissionsShortcut
                    _messages.update { list ->
                        list.map {
                            if (it.id == assistantMsgId) it.copy(text = outcome.responseText, isStreaming = false) else it
                        }
                    }
                    persistCurrentThread()
                    _isChatStreaming.value = false
                }
                return
            }
        }

        // 2. Run offline / local single-step commands (and emergency stop) BEFORE checking AI provider/key
        if (attachment == null && text.isNotBlank()) {
            val route = IntentGuard.route(text)
            val isLocalOrStop = route == com.vesper.assistant.core.phone_control.IntentRoute.SINGLE_STEP_LOCAL ||
                route == com.vesper.assistant.core.phone_control.IntentRoute.EMERGENCY_STOP
            if (isLocalOrStop) {
                ensureSessionStarted()
                val userMsg = ChatMessage(role = ChatRole.USER, text = text)
                val assistantMsgId = UUID.randomUUID().toString()
                _messages.update {
                    it + userMsg + ChatMessage(id = assistantMsgId, role = ChatRole.ASSISTANT, text = "", isStreaming = true)
                }
                _isChatStreaming.value = true
                _showPermissionsShortcut.value = false
                _currentScreen.value = VesperScreen.Chat
                chatJob?.cancel()
                chatJob = viewModelScope.launch {
                    val controlOutcome = phoneControlOrchestrator.handleUtterance(
                        userPrompt = text,
                        router = providerRouter,
                        candidates = activeCandidates,
                        resolveApiKey = ::resolveProviderApiKey,
                        onAutomationPauseChanged = { paused -> voiceController.setAutomationPaused(paused) },
                        isAssistantSpeaking = voiceController.isAssistantSpeakingNow()
                    )
                    if (controlOutcome.handled) {
                        _showPermissionsShortcut.value = controlOutcome.needsPermissionsShortcut
                        _messages.update { list ->
                            list.map {
                                if (it.id == assistantMsgId) it.copy(text = controlOutcome.responseText, isStreaming = false) else it
                            }
                        }
                        persistCurrentThread()
                        _isChatStreaming.value = false
                        return@launch
                    }
                    if (activeCandidates.isEmpty()) {
                        _messages.update { list ->
                            list.map {
                                if (it.id == assistantMsgId) it.copy(
                                    text = "Add and enable a provider in AI Provider to start chatting.",
                                    isStreaming = false,
                                    isError = true
                                ) else it
                            }
                        }
                        _isChatStreaming.value = false
                        return@launch
                    }
                    streamNormalChatReply(
                        activeCandidates = activeCandidates,
                        historySnapshot = _messages.value.dropLast(1),
                        attachment = null,
                        assistantMsgId = assistantMsgId
                    )
                }
                return
            }

            if (route == com.vesper.assistant.core.phone_control.IntentRoute.MULTI_STEP_APP_TASK &&
                activeCandidates.isEmpty()
            ) {
                ensureSessionStarted()
                val userMsg = ChatMessage(role = ChatRole.USER, text = text)
                val errMsg = ChatMessage(
                    role = ChatRole.ASSISTANT,
                    text = "This multi-step app task needs a text/planner AI provider. Add and enable one in Settings → AI Hub → AI Provider.",
                    isError = true
                )
                _messages.update { it + userMsg + errMsg }
                _currentScreen.value = VesperScreen.Chat
                return
            }
        }

        // 3. Normal AI chat / Vision requires a configured provider
        if (activeCandidates.isEmpty()) {
            val userMsg = ChatMessage(
                role = ChatRole.USER,
                text = text,
                attachmentName = attachment?.displayName,
                attachmentMimeType = attachment?.mimeType
            )
            val errMsg = ChatMessage(
                role = ChatRole.ASSISTANT,
                text = "Add and enable a provider in AI Provider to start chatting.",
                isError = true
            )
            ensureSessionStarted()
            _messages.update { it + userMsg + errMsg }
            _currentScreen.value = VesperScreen.Chat
            return
        }

        ensureSessionStarted()
        val userMsg = ChatMessage(
            role = ChatRole.USER,
            text = text,
            attachmentName = attachment?.displayName,
            attachmentMimeType = attachment?.mimeType
        )
        val assistantMsgId = UUID.randomUUID().toString()
        val placeholderMsg = ChatMessage(
            id = assistantMsgId,
            role = ChatRole.ASSISTANT,
            text = "",
            isStreaming = true
        )

        val historySnapshot = _messages.value + userMsg
        _messages.update { it + userMsg + placeholderMsg }
        _isChatStreaming.value = true
        _showPermissionsShortcut.value = false
        _currentScreen.value = VesperScreen.Chat

        // Try multi-step phone/app control command first when there is no attachment
        chatJob?.cancel()
        if (attachment == null && text.isNotBlank()) {
            chatJob = viewModelScope.launch {
                val controlOutcome = phoneControlOrchestrator.handleUtterance(
                    userPrompt = text,
                    router = providerRouter,
                    candidates = activeCandidates,
                    resolveApiKey = ::resolveProviderApiKey,
                    onAutomationPauseChanged = { paused -> voiceController.setAutomationPaused(paused) },
                    isAssistantSpeaking = voiceController.isAssistantSpeakingNow()
                )
                if (controlOutcome.handled) {
                    _showPermissionsShortcut.value = controlOutcome.needsPermissionsShortcut
                    _messages.update { list ->
                        list.map {
                            if (it.id == assistantMsgId) it.copy(
                                text = controlOutcome.responseText,
                                isStreaming = false
                            ) else it
                        }
                    }
                    persistCurrentThread()
                    _isChatStreaming.value = false
                    return@launch
                }

                streamNormalChatReply(
                    activeCandidates = activeCandidates,
                    historySnapshot = historySnapshot,
                    attachment = null,
                    assistantMsgId = assistantMsgId
                )
            }
            return
        }

        chatJob = viewModelScope.launch {
            streamNormalChatReply(
                activeCandidates = activeCandidates,
                historySnapshot = historySnapshot,
                attachment = attachment,
                assistantMsgId = assistantMsgId
            )
        }
    }

    private suspend fun streamNormalChatReply(
        activeCandidates: List<SavedProviderProfile>,
        historySnapshot: List<ChatMessage>,
        attachment: ChatAttachment?,
        assistantMsgId: String
    ) {
        val cfg = config.value
        val primaryProfile = activeCandidates.first()
        val voice = VoiceRegistry.findById(cfg.selectedVoiceId)
        val persona = personaRepository.findPersonaProfile(primaryProfile.personaId)
        val lastUserText = historySnapshot.lastOrNull { it.role == ChatRole.USER }?.text.orEmpty()
        if (cfg.memoryEnabled && lastUserText.isNotBlank()) {
            memoryRepository.maybeExtractFromUserMessage(lastUserText)
        }
        val activeMemories = memoryRepository.promptMemories(cfg.memoryEnabled)
        usageTracker.recordChatRequest()
        val systemInstruction = PersonaManager.buildSystemInstruction(
            persona = persona,
            voice = voice,
            isVoiceMode = false,
            userMemories = activeMemories
        )
        val totalTimeoutMs = (activeCandidates.size.coerceAtLeast(1) * 45_000L).coerceAtMost(120_000L)

        val buffer = StringBuilder()
        try {
            withTimeout(totalTimeoutMs) {
                chatEngine.streamWithFailover(
                    router = providerRouter,
                    candidates = activeCandidates,
                    resolveApiKey = ::resolveProviderApiKey,
                    systemInstruction = systemInstruction,
                    history = historySnapshot,
                    attachment = attachment,
                    onProviderSwitched = { switchedProfile, isFailover ->
                        if (isFailover) {
                            showChatFailoverNotice(ProviderRouter.failoverLabel(switchedProfile))
                            _cooldownSecondsByProvider.value = providerRouter.activeCooldownsSnapshot()
                        }
                    },
                    onToolCall = if (IntentGuard.mightRequireTools(lastUserText)) {
                        { req ->
                            val res = phoneControlOrchestrator.executeToolCall(
                                request = req,
                                router = providerRouter,
                                candidates = activeCandidates,
                                resolveApiKey = ::resolveProviderApiKey,
                                onAutomationPauseChanged = { paused -> voiceController.setAutomationPaused(paused) },
                                onMediaPlaybackStarted = { voiceController.setMediaEchoGuardActive(true) }
                            )
                            _showPermissionsShortcut.value = res.needsPermissionsShortcut
                            res
                        }
                    } else {
                        null
                    }
                ).collect { delta ->
                    buffer.append(delta)
                    val currentText = buffer.toString()
                    _messages.update { list ->
                        list.map {
                            if (it.id == assistantMsgId) it.copy(text = currentText, isStreaming = true)
                            else it
                        }
                    }
                }
            }

            val finalText = buffer.toString().trim().ifEmpty { "No response received." }
            _messages.update { list ->
                list.map {
                    if (it.id == assistantMsgId) it.copy(text = finalText, isStreaming = false)
                    else it
                }
            }
            persistCurrentThread()
        } catch (_: TimeoutCancellationException) {
            chatEngine.cancelActive()
            _messages.update { list ->
                list.map {
                    if (it.id == assistantMsgId) it.copy(
                        text = "Request timed out across active providers. Tap Retry to try again.",
                        isStreaming = false,
                        isError = true
                    ) else it
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message?.takeIf { it.isNotBlank() } ?: "Unable to reach AI provider."
            _messages.update { list ->
                list.map {
                    if (it.id == assistantMsgId) it.copy(
                        text = msg,
                        isStreaming = false,
                        isError = true
                    ) else it
                }
            }
        } finally {
            _cooldownSecondsByProvider.value = providerRouter.activeCooldownsSnapshot()
            _isChatStreaming.value = false
        }
    }

    private fun cancelChatStreaming() {
        chatJob?.cancel()
        chatJob = null
        chatEngine.cancelActive()
        _isChatStreaming.value = false
    }

    fun startActiveVoiceSession() {
        cancelChatStreaming()
        _isMenuOpen.value = false
        val current = _currentScreen.value
        if (current != VesperScreen.ActiveVoice) {
            returnScreenBeforeVoice = if (_messages.value.isNotEmpty()) VesperScreen.Chat else VesperScreen.Home
        }
        _currentScreen.value = VesperScreen.ActiveVoice

        val contextSummary = _messages.value
            .filter { !it.isError && it.text.isNotBlank() }
            .takeLast(8)
            .joinToString("\n") {
                val speaker = if (it.role == ChatRole.USER) "User" else "Assistant"
                "$speaker: ${it.text.take(300)}"
            }
        voiceController.startSession(config = config.value, conversationContext = contextSummary)
    }

    fun endActiveVoiceSession() {
        val (entries, durationSec) = voiceController.endSession()
        usageTracker.recordVoiceDurationSeconds(durationSec)
        if (entries.isNotEmpty()) {
            ensureSessionStarted()
            val mapped = entries.map {
                ChatMessage(
                    role = if (it.role == TranscriptRole.USER) ChatRole.USER else ChatRole.ASSISTANT,
                    text = it.text
                )
            }
            _messages.update { it + mapped }
            persistCurrentThread()
            _currentScreen.value = VesperScreen.Chat
        } else {
            _currentScreen.value = if (_messages.value.isNotEmpty()) VesperScreen.Chat else returnScreenBeforeVoice
        }
    }

    fun toggleMute() {
        voiceController.toggleMute()
    }

    fun setOutputVolume(volume: Float) {
        voiceController.setOutputVolume(volume)
    }

    fun setSpeechSpeed(speed: Float) {
        voiceController.setSpeechSpeed(speed)
    }

    fun selectVoice(voice: VoiceProfile) {
        configRepository.setSelectedVoice(voice.id)
    }

    fun previewVoice(voice: VoiceProfile) {
        voiceController.previewVoice(voice)
    }

    fun stopPreview() {
        voiceController.stopPreview()
    }

    fun detectModels(
        apiMode: ApiMode,
        provider: VoiceProvider,
        customBaseUrl: String,
        enteredApiKey: String
    ) {
        val keyToUse = enteredApiKey.trim().ifEmpty {
            _editingProfile.value?.takeIf { it.apiMode == ApiMode.DIRECT && it.directProvider == provider }
                ?.let { configRepository.getSavedProviderApiKey(it.id) }
                .orEmpty()
                .ifBlank { configRepository.getDirectApiKey(provider) }
        }
        if (keyToUse.isBlank()) {
            _providerStatusIsError.value = true
            _providerStatusMessage.value = "Enter an API key first to detect models."
            return
        }

        _isDetectingModels.value = true
        _providerStatusMessage.value = null

        viewModelScope.launch {
            when (val result = ModelDetector.detectModels(
                apiMode = apiMode,
                provider = provider,
                customBaseUrl = customBaseUrl,
                apiKey = keyToUse
            )) {
                is ModelDetectResult.Success -> {
                    configRepository.saveDetectedModels(provider, result.models)
                    _providerStatusIsError.value = false
                    _providerStatusMessage.value = "Detected ${result.models.size} models • ${result.latencyMs}ms"
                }
                is ModelDetectResult.Failure -> {
                    _providerStatusIsError.value = true
                    _providerStatusMessage.value = result.message
                }
            }
            _isDetectingModels.value = false
        }
    }

    fun discoverCustomModels(
        baseUrl: String,
        enteredApiKey: String,
        protocol: CustomApiProtocol,
        headers: List<CustomHeader>,
        timeoutSec: Int
    ) {
        val cleanUrl = baseUrl.trim()
        if (cleanUrl.isBlank()) {
            _providerStatusIsError.value = true
            _providerStatusMessage.value = "Enter a Base URL first to discover models."
            return
        }
        val keyToUse = enteredApiKey.trim().ifEmpty {
            _editingProfile.value?.takeIf { it.apiMode == ApiMode.CUSTOM }
                ?.let { configRepository.getSavedProviderApiKey(it.id) }
                .orEmpty()
                .ifBlank {
                    if (CustomApiProtocol.isLocalEndpoint(cleanUrl)) "" else configRepository.getCustomApiKey()
                }
        }

        _isDetectingModels.value = true
        _providerStatusMessage.value = null

        viewModelScope.launch {
            when (val result = ModelDetector.discoverCustomModels(
                baseUrl = cleanUrl,
                apiKey = keyToUse,
                protocol = protocol,
                customHeaders = headers,
                timeoutSeconds = timeoutSec
            )) {
                is ModelDetectResult.Success -> {
                    configRepository.saveCustomDetectedModels(result.models)
                    _providerStatusIsError.value = false
                    val protoNote = result.resolvedProtocol?.label?.let { " • $it" }.orEmpty()
                    _providerStatusMessage.value = "Discovered ${result.models.size} models • ${result.latencyMs}ms$protoNote"
                }
                is ModelDetectResult.Failure -> {
                    _providerStatusIsError.value = true
                    _providerStatusMessage.value = result.message
                }
            }
            _isDetectingModels.value = false
        }
    }

    fun testCustomConnection(
        baseUrl: String,
        enteredApiKey: String,
        protocol: CustomApiProtocol,
        modelId: String,
        headers: List<CustomHeader>,
        timeoutSec: Int
    ) {
        val cleanUrl = baseUrl.trim()
        if (cleanUrl.isBlank()) {
            _providerStatusIsError.value = true
            _providerStatusMessage.value = "Enter a Base URL to test connection."
            return
        }
        val keyToUse = enteredApiKey.trim().ifEmpty {
            _editingProfile.value?.takeIf { it.apiMode == ApiMode.CUSTOM }
                ?.let { configRepository.getSavedProviderApiKey(it.id) }
                .orEmpty()
                .ifBlank {
                    if (CustomApiProtocol.isLocalEndpoint(cleanUrl)) "" else configRepository.getCustomApiKey()
                }
        }

        _isTestingConnection.value = true
        _providerStatusMessage.value = null

        viewModelScope.launch {
            when (val result = ModelDetector.testCustomConnection(
                baseUrl = cleanUrl,
                apiKey = keyToUse,
                protocol = protocol,
                modelId = modelId,
                customHeaders = headers,
                timeoutSeconds = timeoutSec
            )) {
                is ConnectionTestResult.Success -> {
                    _providerStatusIsError.value = false
                    val suffix = if (result.detail.isNotBlank()) " (${result.detail})" else ""
                    _providerStatusMessage.value = "Connected • ${result.latencyMs}ms$suffix"
                }
                is ConnectionTestResult.Failure -> {
                    _providerStatusIsError.value = true
                    _providerStatusMessage.value = result.message
                }
            }
            _isTestingConnection.value = false
        }
    }

    fun saveDirectProvider(
        editingId: String?,
        provider: VoiceProvider,
        enteredApiKey: String,
        model: String,
        personaId: String
    ) {
        val trimmedKey = enteredApiKey.trim()
        val existingKey = if (editingId != null) configRepository.getSavedProviderApiKey(editingId) else ""
        if (trimmedKey.isBlank() && existingKey.isBlank()) {
            _providerStatusIsError.value = true
            _providerStatusMessage.value = "Enter your ${provider.displayName} API key."
            return
        }

        val profile = SavedProviderProfile(
            id = editingId ?: UUID.randomUUID().toString(),
            apiMode = ApiMode.DIRECT,
            displayName = SavedProviderProfile.shortDirectName(provider),
            directProvider = provider,
            modelId = model.trim().ifBlank { provider.defaultModel },
            personaId = personaId
        )

        val saved = configRepository.upsertSavedProvider(
            profile = profile,
            apiKey = trimmedKey,
            clearKeyIfBlank = false
        )
        providerRouter.clearCooldown(saved.id)
        _editingProfile.value = null
        _editingApiKey.value = ""
        _formResetToken.update { it + 1 }
        _providerStatusIsError.value = false
        _providerStatusMessage.value = if (editingId != null) {
            "Updated ${saved.displayName}."
        } else {
            "Saved ${saved.displayName} to Saved Providers."
        }
    }

    fun saveCustomProvider(
        editingId: String?,
        baseUrl: String,
        enteredApiKey: String,
        clearKeyIfBlank: Boolean,
        modelId: String,
        protocol: CustomApiProtocol,
        headers: List<CustomHeader>,
        timeoutSec: Int,
        voiceEndpointOverride: String
    ) {
        val cleanUrl = baseUrl.trim()
        if (cleanUrl.isBlank()) {
            _providerStatusIsError.value = true
            _providerStatusMessage.value = "Enter a Base URL."
            return
        }
        val cleanModel = modelId.trim()
        if (cleanModel.isBlank()) {
            _providerStatusIsError.value = true
            _providerStatusMessage.value = "Enter or discover a Model ID."
            return
        }

        val profile = SavedProviderProfile(
            id = editingId ?: UUID.randomUUID().toString(),
            apiMode = ApiMode.CUSTOM,
            displayName = SavedProviderProfile.inferCustomDisplayName(cleanUrl),
            baseUrl = cleanUrl,
            modelId = cleanModel,
            protocol = protocol,
            customHeaders = headers,
            timeoutSeconds = timeoutSec,
            voiceEndpointOverride = voiceEndpointOverride.trim(),
            personaId = config.value.selectedPersonaId
        )

        val saved = configRepository.upsertSavedProvider(
            profile = profile,
            apiKey = enteredApiKey.trim(),
            clearKeyIfBlank = clearKeyIfBlank
        )
        providerRouter.clearCooldown(saved.id)
        _editingProfile.value = null
        _editingApiKey.value = ""
        _formResetToken.update { it + 1 }
        _providerStatusIsError.value = false
        _providerStatusMessage.value = if (editingId != null) {
            "Updated ${saved.displayName}."
        } else {
            "Saved ${saved.displayName} to Saved Providers."
        }
    }

    fun startEditProvider(profile: SavedProviderProfile) {
        _editingApiKey.value = configRepository.getSavedProviderApiKey(profile.id)
        _editingProfile.value = profile
        _providerStatusMessage.value = null
    }

    fun cancelEditProvider() {
        _editingProfile.value = null
        _editingApiKey.value = ""
        _formResetToken.update { it + 1 }
        _providerStatusMessage.value = null
    }

    fun toggleProviderEnabled(providerId: String) {
        configRepository.toggleSavedProviderEnabled(providerId)
        providerRouter.clearCooldown(providerId)
    }

    fun toggleProviderPin(providerId: String) {
        configRepository.toggleSavedProviderPin(providerId)
    }

    fun deleteProvider(profile: SavedProviderProfile) {
        if (_editingProfile.value?.id == profile.id) {
            cancelEditProvider()
        }
        providerRouter.clearCooldown(profile.id)
        lastDeletedProvider = configRepository.deleteSavedProvider(profile.id)
    }

    fun undoDeleteProvider() {
        val (profile, key) = lastDeletedProvider ?: return
        lastDeletedProvider = null
        configRepository.restoreSavedProvider(profile, key)
    }

    private fun ensureSessionStarted() {
        if (_activeSessionId.value == null) {
            _activeSessionId.value = UUID.randomUUID().toString()
            activeSessionStartedMs = System.currentTimeMillis()
        }
    }

    private fun persistCurrentThread() {
        val sessionId = _activeSessionId.value ?: return
        val nonEmpty = _messages.value.filter { !it.isError && (it.text.isNotBlank() || it.attachmentName != null) }
        if (nonEmpty.isEmpty()) return

        val cfg = config.value
        val voice = VoiceRegistry.findById(cfg.selectedVoiceId)
        val persona = PersonaManager.findById(cfg.selectedPersonaId)
        val firstUser = nonEmpty.firstOrNull { it.role == ChatRole.USER }?.text
        val startedMs = if (activeSessionStartedMs > 0L) activeSessionStartedMs else System.currentTimeMillis()
        val durationSec = ((System.currentTimeMillis() - startedMs) / 1000L).coerceAtLeast(1L)

        val existing = sessionRepository.sessions.value.firstOrNull { it.id == sessionId }
        val resolvedTitle = if (existing?.isCustomTitle == true) {
            existing.title
        } else {
            SessionRecord.deriveTitle(firstUser, persona.title)
        }

        sessionRepository.saveSession(
            SessionRecord(
                id = sessionId,
                title = resolvedTitle,
                timestampMs = startedMs,
                durationSeconds = durationSec,
                voiceName = voice.name,
                personaTitle = persona.title,
                messages = nonEmpty.map {
                    SessionMessage(
                        role = if (it.role == ChatRole.USER) "user" else "assistant",
                        text = it.text.trim(),
                        attachmentName = it.attachmentName
                    )
                },
                isSaved = existing?.isSaved ?: false,
                savedAtMs = existing?.savedAtMs ?: 0L,
                isCustomTitle = existing?.isCustomTitle ?: false
            )
        )
    }

    override fun onCleared() {
        super.onCleared()
        cancelChatStreaming()
        // Intentionally do NOT cancel PhoneControlOrchestrator here so active tasks survive Activity recreation.
        noticeDismissJob?.cancel()
        voiceController.release()
    }

    companion object {
        private const val MAX_ATTACHMENT_BYTES = 4 * 1024 * 1024
    }
}
