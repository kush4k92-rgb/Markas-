package com.vesper.assistant.core.phone_control

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import com.vesper.assistant.core.chat_engine.ChatEngine
import com.vesper.assistant.core.config.ProviderRouter
import com.vesper.assistant.core.config.SavedProviderProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.Locale

/**
 * Process-safe singleton orchestrator owning all VESPER phone & app control tasks.
 * - Executes inside an Application-scoped CoroutineScope(SupervisorJob() + Dispatchers.IO),
 *   never inside viewModelScope, so app switches or Activity recreation never abort a live task.
 * - Enforces single-flight execution via Mutex + AutomationState machine.
 * - Manages multi-turn PendingTaskState (60s TTL) for contact disambiguation.
 * - Guards locked screens via KeyguardManager and acquires a timeout-capped PARTIAL_WAKE_LOCK.
 */
class PhoneControlOrchestrator private constructor(
    private val appContext: Context,
    private val chatEngine: ChatEngine = ChatEngine()
) {
    private val orchestratorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val engine = PhoneControlEngine(appContext, chatEngine)
    private val executionMutex = Mutex()
    private val deduplicator = CommandDeduplicator()
    private val traceLock = Any()
    private val traceBuffer = ArrayDeque<DiagnosticTraceEntry>()

    @Volatile
    private var activeTaskJob: Job? = null

    @Volatile
    private var pendingTask: PendingTaskState? = null

    private data class PendingAppChoice(
        val candidates: List<PhoneControlTools.AppCandidate>,
        val createdAtMs: Long = System.currentTimeMillis()
    ) {
        fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
            nowMs - createdAtMs > PendingTaskState.DEFAULT_TTL_MS
    }

    @Volatile
    private var pendingAppChoice: PendingAppChoice? = null

    private val _state = MutableStateFlow(AutomationState.IDLE)
    val state: StateFlow<AutomationState> = _state.asStateFlow()

    private val _diagnostics = MutableStateFlow(DiagnosticsSnapshot())
    val diagnostics: StateFlow<DiagnosticsSnapshot> = _diagnostics.asStateFlow()

    val isRunning: StateFlow<Boolean> = engine.isRunning

    init {
        VesperControlOverlayService.setOnStopRequested {
            emergencyStop("Stopped from overlay.")
        }
    }

    fun refreshDiagnostics() {
        val snapshot = synchronized(traceLock) {
            _diagnostics.value.copy(
                accessibilityConnected = VesperAccessibilityService.isServiceActive(),
                overlayActive = VesperControlOverlayService.isOverlayActive.value,
                notificationsConnected = VesperNotificationService.isServiceActive(),
                state = _state.value,
                lastTrace = traceBuffer.toList()
            )
        }
        _diagnostics.value = snapshot
    }

    fun emergencyStop(reason: String = "Stopped by user.") {
        _state.value = AutomationState.CANCELLING
        pendingTask = null
        pendingAppChoice = null
        deduplicator.clear()
        activeTaskJob?.cancel()
        activeTaskJob = null
        engine.stopCurrentTask()
        VesperControlOverlayService.resolvePendingConfirmation(false)
        VesperControlOverlayService.resolvePendingHandover(false)
        VesperControlOverlayService.hide(appContext)
        recordTrace(step = 0, action = "emergency_stop", detail = reason, success = true)
        _state.value = AutomationState.IDLE
        refreshDiagnostics()
    }

    /**
     * Handles a raw user utterance from Chat or Voice:
     * 1. Emergency stop always wins immediately.
     * 2. Pending contact disambiguation (60s TTL) resolves before fresh intent parsing.
     * 3. IntentGuard filters out negations, questions, past-tense, and 1-word fragments.
     * 4. Runs fast direct shortcuts or multi-step UI automation inside the single-flight scope.
     */
    suspend fun handleUtterance(
        userPrompt: String,
        router: ProviderRouter,
        candidates: List<SavedProviderProfile>,
        resolveApiKey: (SavedProviderProfile) -> String,
        onAutomationPauseChanged: (Boolean) -> Unit = {},
        onMediaPlaybackStarted: () -> Unit = {},
        isAssistantSpeaking: Boolean = false
    ): PhoneControlOutcome {
        val raw = userPrompt.trim()
        if (raw.isEmpty()) return PhoneControlOutcome(false, "")

        if (IntentGuard.isEmergencyStop(raw)) {
            if (_state.value != AutomationState.IDLE || engine.isRunning.value || pendingTask != null) {
                emergencyStop("Emergency stop voice/text command: \"$raw\"")
                return PhoneControlOutcome(true, "Stopped.")
            }
            return PhoneControlOutcome(false, "")
        }

        // Check active multi-turn app disambiguation (e.g. WhatsApp vs WhatsApp Business)
        resolvePendingAppChoice(raw)?.let { chosenApp ->
            pendingAppChoice = null
            return runWithSingleFlight("open_app:${chosenApp.packageName}") {
                val res = PhoneControlTools.openAppVerified(appContext, chosenApp.label)
                recordTrace(0, "open_app:choice", res.message, res.verified)
                playOutcomeCue(res.verified)
                PhoneControlOutcome(res.verified, res.message, res.missingPermission != null)
            }
        }

        // Check active multi-turn contact disambiguation
        resolvePendingDisambiguation(raw)?.let { resolved ->
            val (task, selected) = resolved
            pendingTask = null
            return executeResolvedContactTask(task, selected, onAutomationPauseChanged)
        }

        // Guard against negations, questions, past-tense, and single-word fragments
        val intentRoute = IntentGuard.route(raw)
        if (intentRoute == IntentRoute.NON_ACTION) {
            return PhoneControlOutcome(false, "")
        }

        val executionMode = com.vesper.assistant.core.config.ConfigRepository(appContext).config.value.executionMode

        // Ultra-fast (<300ms) deterministic Offline Local Command Router ONLY for SINGLE_STEP_LOCAL
        if (intentRoute == IntentRoute.SINGLE_STEP_LOCAL) {
            OfflineCommandRouter.tryRoute(
                context = appContext,
                rawUtterance = raw,
                executionMode = executionMode,
                deduplicator = deduplicator,
                isAssistantSpeaking = isAssistantSpeaking
            )?.let { routed ->
                if (routed.needsForegroundInBg) {
                    val returnPkg = VesperAccessibilityService.currentPackageName.value.orEmpty()
                        .takeIf { it.isNotBlank() && it != appContext.packageName }.orEmpty()
                    val pending = PendingBackgroundCommandStore.createAndSave(
                        context = appContext,
                        originalCommand = raw,
                        targetApp = routed.targetAppQuery.orEmpty(),
                        returnPackage = returnPkg,
                        executionMode = com.vesper.assistant.core.config.ExecutionMode.FAST
                    )
                    val launchIntent = PendingBackgroundCommandStore.attachToIntent(
                        android.content.Intent(appContext, com.vesper.assistant.MainActivity::class.java),
                        pending
                    )
                    VesperControlOverlayService.postBgForegroundHandoffNotification(
                        context = appContext,
                        title = "Needs Foreground",
                        detail = "${routed.summary} Tap Run & Return to execute.",
                        runIntent = launchIntent
                    )
                    recordTrace(0, "bg_handoff", routed.summary, true)
                    return PhoneControlOutcome(true, "${routed.summary} Tap the notification to run & return.")
                }
                if (routed.actionName != "open_app") {
                    deduplicator.recordExecution(
                        routed.actionName,
                        routed.targetAppQuery.orEmpty(),
                        raw,
                        status = if (routed.verified) LockStatus.SUCCEEDED else LockStatus.FAILED
                    )
                }
                recordTrace(0, "offline:${routed.actionName}", routed.summary, routed.verified)
                if (routed.actionName == "media_control" && routed.verified) onMediaPlaybackStarted()
                if (!routed.verified) playOutcomeCue(false)
                return PhoneControlOutcome(true, routed.summary)
            }

            // Handle suspendable Photo / Camera / Gallery local commands
            val normalizedForPhoto = SpeechNormalizer.normalizeForIntent(raw)
            OfflineCommandRouter.parsePhotoCommand(normalizedForPhoto)?.let { photoCmd ->
                return executeParsedPhotoCommand(photoCmd, attachedUri = null)
            }
        }

        val lower = SpeechNormalizer.normalizeForIntent(raw).ifEmpty { raw.lowercase(Locale.ROOT) }
        // Fast connectivity toggles
        PhoneControlEngine.parseConnectivityCommand(lower)?.let { cmd ->
            if (deduplicator.evaluateAndAcquire("toggle_connectivity", cmd.target.name, cmd.turnOn?.toString().orEmpty()) == DedupeDecision.SKIP_DUPLICATE) {
                return PhoneControlOutcome(true, "Already updated ${cmd.target.name.lowercase(Locale.ROOT).replace('_', ' ')}.")
            }
            return runWithSingleFlight("connectivity:${cmd.target}") {
                val res = PhoneControlTools.toggleConnectivity(appContext, cmd.target, cmd.turnOn)
                deduplicator.markOutcome(
                    "toggle_connectivity",
                    cmd.target.name,
                    cmd.turnOn?.toString().orEmpty(),
                    if (res.verified) LockStatus.SUCCEEDED else LockStatus.FAILED
                )
                recordTrace(0, "connectivity", res.message, res.verified)
                PhoneControlOutcome(true, res.message, res.missingPermission != null)
            }
        }

        // Fast "open <app> and <goal>" -> multi-step
        IntentGuard.extractMultiStepParts(raw)?.let { (appName, goal) ->
            return runMultiStepInOrchestrator(
                appName = appName,
                goal = goal,
                router = router,
                candidates = candidates,
                resolveApiKey = resolveApiKey,
                onAutomationPauseChanged = onAutomationPauseChanged
            )
        }

        // Plain "open <app>" (English + simple Hinglish "kholo")
        val openEn = Regex("""^(?:please\s+)?(?:open|launch|start)\s+([a-zA-Z0-9 .+\-]{2,36})$""", RegexOption.IGNORE_CASE)
            .find(raw)
        val openHi = Regex("""^([a-zA-Z0-9 .+\-]{2,36}?)\s+(?:open\s+karo|kholo|khol\s+do|chalu\s+karo|khol\s+da|khol\s+de)$""", RegexOption.IGNORE_CASE)
            .find(raw)
        val openMatch = openEn ?: openHi
        if (openMatch != null) {
            val targetApp = openMatch.groupValues[1].trim()
                .removeSuffix(" app").removeSuffix(" please").trim()
            if (targetApp.isNotEmpty() && targetApp.lowercase(Locale.ROOT) !in NON_APP_WORDS) {
                val apps = PhoneControlTools.indexInstalledApps(appContext)
                val lookup = PhoneControlTools.matchAppCandidates(targetApp, apps)
                if (lookup is AppLookupResult.Ambiguous) {
                    pendingAppChoice = PendingAppChoice(lookup.candidates)
                    val options = lookup.candidates.mapIndexed { idx, c -> "${idx + 1}. ${c.label}" }.joinToString("\n")
                    return PhoneControlOutcome(true, "I found multiple apps for \"$targetApp\". Which one should I open?\n$options")
                }
                if (deduplicator.evaluateAndAcquire(CommandDeduplicator.ACTION_OPEN_APP, targetApp) == DedupeDecision.SKIP_DUPLICATE) {
                    return PhoneControlOutcome(true, "$targetApp is already opened.")
                }
                return runWithSingleFlight("open_app:$targetApp") {
                    val launchStart = System.currentTimeMillis()
                    val res = PhoneControlTools.openAppVerified(appContext, targetApp)
                    val launchMs = System.currentTimeMillis() - launchStart
                    deduplicator.markOutcome(
                        CommandDeduplicator.ACTION_OPEN_APP,
                        targetApp,
                        "",
                        if (res.verified) LockStatus.SUCCEEDED else LockStatus.FAILED
                    )
                    recordTrace(0, "open_app", "${res.message} (launchMs=$launchMs)", res.verified)
                    if (!res.verified) playOutcomeCue(false)
                    PhoneControlOutcome(true, res.message, res.missingPermission != null)
                }
            }
        }

        // Flashlight shortcut
        if (lower.contains("flashlight") || lower.contains("torch")) {
            val turnOn = lower.contains("on") || lower.contains("enable") || lower.contains("start") || lower.contains("chalu") || lower.contains("jala")
            val turnOff = lower.contains("off") || lower.contains("disable") || lower.contains("stop") || lower.contains("band")
            if (turnOn || turnOff) {
                val res = PhoneControlTools.toggleFlashlight(appContext, turnOn && !turnOff)
                recordTrace(0, "flashlight", res.message, res.success)
                return PhoneControlOutcome(true, res.message, res.missingPermission != null)
            }
        }

        // Media play/pause/next shortcut
        if (lower == "pause music" || lower == "pause video" || lower == "pause song") {
            val res = PhoneControlTools.mediaControl(appContext, MediaAction.PAUSE)
            return PhoneControlOutcome(true, res.message)
        }
        if (lower == "resume music" || lower == "play music" || lower == "play song") {
            onMediaPlaybackStarted()
            val res = PhoneControlTools.mediaControl(appContext, MediaAction.PLAY)
            return PhoneControlOutcome(true, res.message)
        }

        return PhoneControlOutcome(false, "")
    }

    /**
     * Executes any native tool call issued by Gemini Live, OpenAI Realtime, ChatEngine, or
     * third-party REST JSON tool fallback.
     */
    suspend fun executeToolCall(
        request: ToolCallRequest,
        router: ProviderRouter,
        candidates: List<SavedProviderProfile>,
        resolveApiKey: (SavedProviderProfile) -> String,
        onAutomationPauseChanged: (Boolean) -> Unit = {},
        onMediaPlaybackStarted: () -> Unit = {}
    ): ToolCallResult {
        val args = try {
            if (request.argumentsJson.isBlank()) JSONObject() else JSONObject(request.argumentsJson)
        } catch (_: Exception) {
            JSONObject()
        }

        val name = request.name.trim().lowercase(Locale.ROOT)
        if (name == "stop_automation") {
            emergencyStop("AI tool stop_automation called.")
            return ToolCallResult(request.callId, request.name, true, "Stopped any running automation.")
        }

        return when (name) {
            "open_app" -> {
                val appName = args.optString("app_name").trim()
                val decision = deduplicator.evaluateAndAcquire(CommandDeduplicator.ACTION_OPEN_APP, appName)
                if (decision == DedupeDecision.SKIP_DUPLICATE) {
                    recordTrace(0, "dedupe:open_app", "Skipped duplicate open_app($appName)", true)
                    return ToolCallResult(
                        request.callId,
                        request.name,
                        true,
                        buildVerifiedToolPayloadJson("already_completed", true, "$appName is already opened.")
                    )
                }
                val startMs = System.currentTimeMillis()
                val res = PhoneControlTools.openAppVerified(appContext, appName)
                val launchMs = System.currentTimeMillis() - startMs
                deduplicator.markOutcome(
                    CommandDeduplicator.ACTION_OPEN_APP,
                    appName,
                    "",
                    if (res.verified) LockStatus.SUCCEEDED else LockStatus.FAILED
                )
                recordTrace(0, "tool:open_app", "$appName -> ${res.message} (launchMs=$launchMs)", res.verified)
                ToolCallResult(
                    request.callId,
                    request.name,
                    res.verified,
                    buildVerifiedToolPayloadJson(if (res.verified) "completed" else "failed", res.verified, res.message),
                    res.missingPermission != null
                )
            }
            "read_current_screen" -> {
                val includeShot = args.optBoolean("include_screenshot", false)
                val res = ScreenContextReader.readCurrentScreen(appContext, includeScreenshot = includeShot)
                recordTrace(0, "tool:read_current_screen", res.packageName.ifBlank { "active" }, res.success)
                ToolCallResult(request.callId, request.name, res.success, res.readableText)
            }
            "automate_app_task" -> {
                val appName = args.optString("app_name").trim()
                val goal = args.optString("full_goal").trim()
                if (goal.isEmpty()) {
                    return ToolCallResult(request.callId, request.name, false, "Missing full_goal for app automation.")
                }
                val decision = deduplicator.evaluateAndAcquire(CommandDeduplicator.ACTION_MULTI_STEP, appName, goal)
                if (decision == DedupeDecision.SKIP_DUPLICATE) {
                    return ToolCallResult(
                        request.callId,
                        request.name,
                        true,
                        buildVerifiedToolPayloadJson("already_completed", true, "Task in $appName was just completed.")
                    )
                }
                val mode = com.vesper.assistant.core.config.ConfigRepository(appContext).config.value.executionMode
                if (mode == com.vesper.assistant.core.config.ExecutionMode.BG) {
                    deduplicator.releaseLock(CommandDeduplicator.ACTION_MULTI_STEP, appName, goal)
                    val returnPkg = VesperAccessibilityService.currentPackageName.value.orEmpty()
                        .takeIf { it.isNotBlank() && it != appContext.packageName }.orEmpty()
                    val pending = PendingBackgroundCommandStore.createAndSave(
                        context = appContext,
                        originalCommand = "open $appName and $goal",
                        targetApp = appName,
                        returnPackage = returnPkg,
                        executionMode = com.vesper.assistant.core.config.ExecutionMode.FAST
                    )
                    val launchIntent = PendingBackgroundCommandStore.attachToIntent(
                        android.content.Intent(appContext, com.vesper.assistant.MainActivity::class.java),
                        pending
                    )
                    VesperControlOverlayService.postBgForegroundHandoffNotification(
                        context = appContext,
                        title = "Needs Foreground • $appName",
                        detail = "Tap Run & Return to execute: $goal",
                        runIntent = launchIntent
                    )
                    return ToolCallResult(
                        request.callId,
                        request.name,
                        false,
                        buildVerifiedToolPayloadJson("needs_foreground", false, "BG mode active: posted a Run & Return notification for $appName.")
                    )
                }
                val effectiveGoal = if (decision == DedupeDecision.UPGRADE_TO_MULTI_STEP) {
                    val resolvedPkg = PhoneControlTools.resolveAppPackage(appContext, appName)
                    val currentPkg = VesperAccessibilityService.currentPackageName.value
                    if (CommandDeduplicator.isTargetAlreadyForeground(currentPkg, resolvedPkg)) {
                        recordTrace(0, "dedupe:upgrade", "Upgraded open_app -> automate_app_task($appName) without relaunch", true)
                        "Already in foreground of $appName. Do NOT relaunch the app. Execute directly: $goal"
                    } else {
                        goal
                    }
                } else {
                    goal
                }
                val outcome = runMultiStepInOrchestrator(
                    appName = appName,
                    goal = effectiveGoal,
                    router = router,
                    candidates = candidates,
                    resolveApiKey = resolveApiKey,
                    onAutomationPauseChanged = onAutomationPauseChanged
                )
                val verified = isOutcomeStrictlyVerified(outcome)
                deduplicator.markOutcome(
                    CommandDeduplicator.ACTION_MULTI_STEP,
                    appName,
                    goal,
                    if (verified) LockStatus.SUCCEEDED else LockStatus.FAILED
                )
                ToolCallResult(
                    request.callId,
                    request.name,
                    verified,
                    buildVerifiedToolPayloadJson(if (verified) "completed" else "failed", verified, outcome.responseText),
                    outcome.needsPermissionsShortcut
                )
            }
            "make_call" -> {
                val query = args.optString("contact_or_number").trim()
                val speakerOn = args.optBoolean("speaker_on", false)
                val outcome = startContactTaskWithDisambiguation(
                    taskType = PendingTaskType.CALL,
                    query = query,
                    messageBody = "",
                    speakerOn = speakerOn,
                    onAutomationPauseChanged = onAutomationPauseChanged
                )
                val ok = isOutcomeStrictlyVerified(outcome)
                ToolCallResult(request.callId, request.name, ok, outcome.responseText, outcome.needsPermissionsShortcut, verified = ok)
            }
            "send_sms" -> {
                val query = args.optString("contact_or_number").trim()
                val message = args.optString("message").trim()
                if (message.isEmpty()) {
                    return ToolCallResult(request.callId, request.name, false, "SMS message body cannot be empty.", verified = false)
                }
                val outcome = startContactTaskWithDisambiguation(
                    taskType = PendingTaskType.SMS,
                    query = query,
                    messageBody = message,
                    speakerOn = false,
                    onAutomationPauseChanged = onAutomationPauseChanged
                )
                val ok = isOutcomeStrictlyVerified(outcome)
                ToolCallResult(request.callId, request.name, ok, outcome.responseText, outcome.needsPermissionsShortcut, verified = ok)
            }
            "open_whatsapp_chat" -> {
                val query = args.optString("contact_or_number").trim()
                val prefill = args.optString("prefill_text").trim()
                val outcome = startContactTaskWithDisambiguation(
                    taskType = PendingTaskType.WHATSAPP_CHAT,
                    query = query,
                    messageBody = prefill,
                    speakerOn = false,
                    onAutomationPauseChanged = onAutomationPauseChanged
                )
                val ok = isOutcomeStrictlyVerified(outcome)
                ToolCallResult(request.callId, request.name, ok, outcome.responseText, outcome.needsPermissionsShortcut, verified = ok)
            }
            "set_brightness" -> {
                val pct = args.optInt("percent", 50)
                val res = PhoneControlTools.setBrightness(appContext, pct)
                recordTrace(0, "tool:set_brightness", res.message, res.verified)
                ToolCallResult(request.callId, request.name, res.success, res.message, res.missingPermission != null, verified = res.verified)
            }
            "toggle_auto_rotate" -> {
                val enabled = args.optBoolean("enabled", true)
                val res = PhoneControlTools.toggleAutoRotate(appContext, enabled)
                recordTrace(0, "tool:toggle_auto_rotate", res.message, res.verified)
                ToolCallResult(request.callId, request.name, res.success, res.message, res.missingPermission != null, verified = res.verified)
            }
            "set_volume" -> {
                val stream = args.optString("stream", "media")
                val pct = args.optInt("percent", 50)
                val res = PhoneControlTools.setVolume(appContext, stream, pct)
                recordTrace(0, "tool:set_volume", res.message, res.verified)
                ToolCallResult(request.callId, request.name, res.success, res.message, res.missingPermission != null, verified = res.verified)
            }
            "media_control" -> {
                val actionStr = args.optString("action", "play_pause").lowercase(Locale.ROOT)
                val action = when (actionStr) {
                    "play" -> MediaAction.PLAY
                    "pause" -> MediaAction.PAUSE
                    "next" -> MediaAction.NEXT
                    "previous", "prev" -> MediaAction.PREVIOUS
                    else -> MediaAction.PLAY_PAUSE
                }
                if (action == MediaAction.PLAY || action == MediaAction.PLAY_PAUSE) {
                    onMediaPlaybackStarted()
                }
                val res = PhoneControlTools.mediaControl(appContext, action)
                recordTrace(0, "tool:media_control", res.message, res.verified)
                ToolCallResult(request.callId, request.name, res.success, res.message, verified = res.verified)
            }
            "toggle_flashlight" -> {
                val enabled = args.optBoolean("enabled", true)
                val res = PhoneControlTools.toggleFlashlight(appContext, enabled)
                recordTrace(0, "tool:toggle_flashlight", res.message, res.verified)
                ToolCallResult(request.callId, request.name, res.success, res.message, res.missingPermission != null, verified = res.verified)
            }
            "set_dnd_mode" -> {
                val mode = args.optString("mode", "dnd")
                val res = PhoneControlTools.setDndMode(appContext, mode)
                recordTrace(0, "tool:set_dnd_mode", res.message, res.verified)
                ToolCallResult(request.callId, request.name, res.success, res.message, res.missingPermission != null, verified = res.verified)
            }
            "set_alarm" -> {
                val hour = args.optInt("hour", 7)
                val minute = args.optInt("minute", 0)
                val label = args.optString("label", "")
                val res = PhoneControlTools.setAlarm(appContext, hour, minute, label)
                recordTrace(0, "tool:set_alarm", res.message, res.verified)
                ToolCallResult(request.callId, request.name, res.success, res.message, verified = res.verified)
            }
            "set_timer" -> {
                val seconds = args.optInt("seconds", 60)
                val label = args.optString("label", "")
                val res = PhoneControlTools.setTimer(appContext, seconds, label)
                recordTrace(0, "tool:set_timer", res.message, res.verified)
                ToolCallResult(request.callId, request.name, res.success, res.message, verified = res.verified)
            }
            "toggle_connectivity" -> {
                val target = when (args.optString("target").lowercase(Locale.ROOT)) {
                    "mobile_data", "data", "cellular" -> ConnectivityTarget.MOBILE_DATA
                    "hotspot", "tethering" -> ConnectivityTarget.HOTSPOT
                    "bluetooth" -> ConnectivityTarget.BLUETOOTH
                    "location", "gps" -> ConnectivityTarget.LOCATION
                    else -> ConnectivityTarget.WIFI
                }
                val turnOn = if (args.has("enabled")) args.optBoolean("enabled") else null
                val res = PhoneControlTools.toggleConnectivity(appContext, target, turnOn)
                recordTrace(0, "tool:toggle_connectivity", res.message, res.verified)
                ToolCallResult(request.callId, request.name, res.success, res.message, res.missingPermission != null, verified = res.verified)
            }
            "read_notifications" -> {
                val filter = args.optString("app_filter").takeIf { it.isNotBlank() }
                val res = PhoneControlTools.getActiveNotifications(appContext, filter)
                recordTrace(0, "tool:read_notifications", if (res.success) "Read notifications." else res.message, res.verified)
                ToolCallResult(request.callId, request.name, res.success, res.message, res.missingPermission != null, verified = res.verified)
            }
            "dismiss_notification" -> {
                val id = args.optString("id").trim()
                val res = PhoneControlTools.dismissNotificationById(appContext, id)
                recordTrace(0, "tool:dismiss_notification", res.message, res.verified)
                ToolCallResult(request.callId, request.name, res.success, res.message, res.missingPermission != null, verified = res.verified)
            }
            "reply_notification" -> {
                val id = args.optString("id").trim()
                val text = args.optString("text").trim()
                if (id.isEmpty() || text.isEmpty()) {
                    return ToolCallResult(request.callId, request.name, false, "Notification id and reply text are required.", verified = false)
                }
                var replyVerified = false
                val outcome = runWithSingleFlight("reply_notification") {
                    _state.value = AutomationState.AWAITING_CONFIRMATION
                    refreshDiagnostics()
                    val allowed = VesperControlOverlayService.requestConfirmation(
                        context = appContext,
                        title = "Send Notification Reply?",
                        detail = "Reply: \"$text\"",
                        timeoutMs = CONFIRMATION_TIMEOUT_MS
                    )
                    val res = if (!allowed) {
                        ToolExecutionResult(false, "Reply cancelled or timed out.", verified = false)
                    } else {
                        PhoneControlTools.replyNotificationById(appContext, id, text)
                    }
                    replyVerified = res.verified
                    recordTrace(0, "tool:reply_notification", res.message, res.verified)
                    PhoneControlOutcome(true, res.message, res.missingPermission != null)
                }
                ToolCallResult(
                    request.callId,
                    request.name,
                    replyVerified,
                    outcome.responseText,
                    outcome.needsPermissionsShortcut,
                    verified = replyVerified
                )
            }
            "capture_photo" -> {
                val lens = args.optString("lens", "back")
                val autoShutter = args.optBoolean("auto_shutter", true)
                val res = PhotoCameraTools.capturePhoto(appContext, lens, autoShutter)
                recordTrace(0, "tool:capture_photo", res.message, res.verified)
                playOutcomeCue(res.verified)
                ToolCallResult(
                    request.callId,
                    request.name,
                    res.verified,
                    buildVerifiedToolPayloadJson(res.status, res.verified, res.message),
                    res.missingPermission != null
                )
            }
            "switch_camera_lens" -> {
                val lens = args.optString("lens", "front")
                val res = PhotoCameraTools.switchCameraLens(appContext, lens)
                recordTrace(0, "tool:switch_camera_lens", res.message, res.verified)
                ToolCallResult(
                    request.callId,
                    request.name,
                    res.verified,
                    buildVerifiedToolPayloadJson(res.status, res.verified, res.message),
                    res.missingPermission != null
                )
            }
            "search_gallery_photos" -> {
                val query = args.optString("query", "latest")
                val limit = args.optInt("limit", 5)
                val res = PhotoCameraTools.searchGalleryPhotos(appContext, query, limit)
                recordTrace(0, "tool:search_gallery_photos", res.message, res.verified)
                ToolCallResult(
                    request.callId,
                    request.name,
                    res.verified,
                    buildVerifiedToolPayloadJson(res.status, res.verified, res.message),
                    res.missingPermission != null
                )
            }
            "select_and_share_photo" -> {
                val query = args.optString("query", "latest")
                val targetApp = args.optString("target_app", "")
                val recipient = args.optString("recipient", "")
                val res = PhotoCameraTools.selectAndSharePhoto(
                    context = appContext,
                    query = query,
                    targetApp = targetApp,
                    recipient = recipient,
                    confirmFn = { title, detail ->
                        VesperControlOverlayService.requestConfirmation(appContext, title, detail, timeoutMs = CONFIRMATION_TIMEOUT_MS)
                    }
                )
                recordTrace(0, "tool:select_and_share_photo", res.message, res.verified)
                playOutcomeCue(res.verified)
                ToolCallResult(
                    request.callId,
                    request.name,
                    res.verified,
                    buildVerifiedToolPayloadJson(res.status, res.verified, res.message),
                    res.missingPermission != null
                )
            }
            "open_photo_for_editing" -> {
                val query = args.optString("query", "latest")
                val res = PhotoCameraTools.openPhotoForEditing(appContext, query)
                recordTrace(0, "tool:open_photo_for_editing", res.message, res.verified)
                ToolCallResult(
                    request.callId,
                    request.name,
                    res.verified,
                    buildVerifiedToolPayloadJson(res.status, res.verified, res.message),
                    res.missingPermission != null
                )
            }
            else -> ToolCallResult(request.callId, request.name, false, "Unknown tool: ${request.name}")
        }
    }

    suspend fun executeParsedPhotoCommand(
        cmd: ParsedPhotoCommand,
        attachedUri: android.net.Uri?
    ): PhoneControlOutcome = runWithSingleFlight("photo:${cmd.javaClass.simpleName}") {
        val res = when (cmd) {
            is ParsedPhotoCommand.Capture -> PhotoCameraTools.capturePhoto(appContext, cmd.lens, cmd.autoShutter)
            is ParsedPhotoCommand.SwitchLens -> PhotoCameraTools.switchCameraLens(appContext, cmd.lens)
            is ParsedPhotoCommand.SearchGallery -> PhotoCameraTools.searchGalleryPhotos(appContext, cmd.query)
            is ParsedPhotoCommand.SharePhoto -> PhotoCameraTools.selectAndSharePhoto(
                context = appContext,
                query = cmd.query,
                targetApp = cmd.targetApp,
                recipient = cmd.recipient,
                attachedUri = attachedUri,
                confirmFn = { title, detail ->
                    _state.value = AutomationState.AWAITING_CONFIRMATION
                    refreshDiagnostics()
                    VesperControlOverlayService.requestConfirmation(appContext, title, detail, timeoutMs = CONFIRMATION_TIMEOUT_MS)
                }
            )
            is ParsedPhotoCommand.EditPhoto -> PhotoCameraTools.openPhotoForEditing(appContext, cmd.query, attachedUri)
        }
        recordTrace(0, "photo:${res.status}", res.message, res.verified)
        playOutcomeCue(res.verified)
        PhoneControlOutcome(true, res.message, res.missingPermission != null)
    }

    private suspend fun startContactTaskWithDisambiguation(
        taskType: PendingTaskType,
        query: String,
        messageBody: String,
        speakerOn: Boolean,
        onAutomationPauseChanged: (Boolean) -> Unit
    ): PhoneControlOutcome {
        return when (val lookup = PhoneControlTools.lookupContact(appContext, query)) {
            ContactLookupResult.PermissionMissing -> PhoneControlOutcome(
                true,
                "Contacts permission is off. Enable it in Settings → Custom App → Permissions to look up \"$query\".",
                needsPermissionsShortcut = true
            )
            ContactLookupResult.NotFound -> PhoneControlOutcome(
                true,
                "I couldn't find any contact matching \"$query\"."
            )
            is ContactLookupResult.Unique -> {
                val task = PendingTaskState(
                    taskType = taskType,
                    query = query,
                    messageBody = messageBody,
                    speakerOn = speakerOn,
                    candidates = listOf(lookup.candidate)
                )
                executeResolvedContactTask(task, lookup.candidate, onAutomationPauseChanged)
            }
            is ContactLookupResult.Ambiguous -> {
                val task = PendingTaskState(
                    taskType = taskType,
                    query = query,
                    messageBody = messageBody,
                    speakerOn = speakerOn,
                    candidates = lookup.candidates
                )
                pendingTask = task
                _state.value = AutomationState.AWAITING_DISAMBIGUATION
                refreshDiagnostics()
                val options = lookup.candidates.mapIndexed { idx, c ->
                    "${idx + 1}. ${c.displayName} (${c.maskedLast4})"
                }.joinToString("\n")
                val actionLabel = when (taskType) {
                    PendingTaskType.CALL -> "call"
                    PendingTaskType.SMS -> "text"
                    PendingTaskType.WHATSAPP_CHAT -> "message on WhatsApp"
                }
                PhoneControlOutcome(
                    true,
                    "I found multiple contacts for \"$query\". Which one should I $actionLabel?\n$options"
                )
            }
        }
    }

    private suspend fun executeResolvedContactTask(
        task: PendingTaskState,
        target: ContactCandidate,
        onAutomationPauseChanged: (Boolean) -> Unit
    ): PhoneControlOutcome = runWithSingleFlight("contact:${task.taskType}") {
        onAutomationPauseChanged(true)
        try {
            when (task.taskType) {
                PendingTaskType.CALL -> {
                    if (!PermissionManager.arePermissionsGranted(appContext, listOf(Manifest.permission.CALL_PHONE))) {
                        return@runWithSingleFlight PhoneControlOutcome(
                            true,
                            "Phone & Calls permission is off. Enable it in Settings → Custom App → Permissions.",
                            needsPermissionsShortcut = true
                        )
                    }
                    _state.value = AutomationState.AWAITING_CONFIRMATION
                    refreshDiagnostics()
                    VesperControlOverlayService.showStatus(appContext, "Confirm call to ${target.displayName}...")
                    val allowed = VesperControlOverlayService.requestConfirmation(
                        appContext,
                        title = "Place Phone Call?",
                        detail = "Call ${target.displayName} (${target.maskedLast4})${if (task.speakerOn) " on speaker" else ""}?",
                        timeoutMs = CONFIRMATION_TIMEOUT_MS
                    )
                    val res = if (allowed) PhoneControlTools.makeCall(appContext, target.number, task.speakerOn)
                    else ToolExecutionResult(false, "Call to ${target.displayName} cancelled.")
                    recordTrace(0, "make_call", res.message, res.success)
                    PhoneControlOutcome(true, res.message, res.missingPermission != null)
                }
                PendingTaskType.SMS -> {
                    if (!PermissionManager.arePermissionsGranted(appContext, listOf(Manifest.permission.SEND_SMS))) {
                        return@runWithSingleFlight PhoneControlOutcome(
                            true,
                            "SMS Messages permission is off. Enable it in Settings → Custom App → Permissions.",
                            needsPermissionsShortcut = true
                        )
                    }
                    _state.value = AutomationState.AWAITING_CONFIRMATION
                    refreshDiagnostics()
                    VesperControlOverlayService.showStatus(appContext, "Confirm SMS to ${target.displayName}...")
                    val allowed = VesperControlOverlayService.requestConfirmation(
                        appContext,
                        title = "Send Text Message?",
                        detail = "To: ${target.displayName} (${target.maskedLast4})\nMessage: \"${task.messageBody}\"",
                        timeoutMs = CONFIRMATION_TIMEOUT_MS
                    )
                    val res = if (allowed) PhoneControlTools.sendSms(appContext, target.number, task.messageBody)
                    else ToolExecutionResult(false, "SMS to ${target.displayName} cancelled.")
                    recordTrace(0, "send_sms", res.message, res.success)
                    PhoneControlOutcome(true, res.message, res.missingPermission != null)
                }
                PendingTaskType.WHATSAPP_CHAT -> {
                    val res = PhoneControlTools.openWhatsAppChat(appContext, target.number, task.messageBody.ifBlank { null })
                    recordTrace(0, "open_whatsapp_chat", res.message, res.success)
                    PhoneControlOutcome(true, res.message)
                }
            }
        } finally {
            VesperControlOverlayService.hide(appContext)
            onAutomationPauseChanged(false)
        }
    }

    private suspend fun runMultiStepInOrchestrator(
        appName: String,
        goal: String,
        router: ProviderRouter,
        candidates: List<SavedProviderProfile>,
        resolveApiKey: (SavedProviderProfile) -> String,
        onAutomationPauseChanged: (Boolean) -> Unit
    ): PhoneControlOutcome {
        if (isScreenLocked()) {
            val msg = "Your phone screen is locked. Please unlock it first so I can operate $appName."
            recordTrace(0, "keyguard_guard", msg, false)
            return PhoneControlOutcome(true, msg)
        }
        return runWithSingleFlight("automate:$appName") {
            val wakeLock = acquireKeepAwakeWakeLock()
            try {
                val outcome = engine.runMultiStepTask(
                    appName = appName,
                    goal = goal,
                    router = router,
                    candidates = candidates,
                    resolveApiKey = resolveApiKey,
                    onAutomationPauseChanged = onAutomationPauseChanged,
                    onTraceStep = { entry -> recordTrace(entry.step, entry.action, entry.detail, entry.success) },
                    onStateChanged = { st ->
                        _state.value = st
                        refreshDiagnostics()
                    }
                )
                val verified = isOutcomeStrictlyVerified(outcome)
                playOutcomeCue(verified)
                outcome
            } finally {
                releaseWakeLockSafely(wakeLock)
            }
        }
    }

    private fun playOutcomeCue(verified: Boolean) {
        val soundEnabled = com.vesper.assistant.core.config.ConfigRepository(appContext).config.value.soundCuesEnabled
        val cue = if (verified) {
            com.vesper.assistant.core.voice_engine.CueType.TASK_DONE
        } else {
            com.vesper.assistant.core.voice_engine.CueType.TASK_ERROR
        }
        com.vesper.assistant.core.voice_engine.AudioCuePlayer.playCue(appContext, cue, soundEnabled)
    }

    private fun resolvePendingAppChoice(userReply: String): PhoneControlTools.AppCandidate? {
        val current = pendingAppChoice ?: return null
        if (current.isExpired()) {
            pendingAppChoice = null
            return null
        }
        val lower = userReply.trim().lowercase(Locale.ROOT)
        val ordinal = when {
            Regex("""\b(1|first|1st|one|pehla)\b""").containsMatchIn(lower) -> 0
            Regex("""\b(2|second|2nd|two|dusra|doosra)\b""").containsMatchIn(lower) -> 1
            Regex("""\b(3|third|3rd|three|teesra)\b""").containsMatchIn(lower) -> 2
            else -> -1
        }
        if (ordinal in current.candidates.indices) return current.candidates[ordinal]
        return current.candidates.firstOrNull { lower.contains(it.label.lowercase(Locale.ROOT)) }
    }

    private suspend fun runWithSingleFlight(
        label: String,
        block: suspend () -> PhoneControlOutcome
    ): PhoneControlOutcome {
        if (!executionMutex.tryLock()) {
            return PhoneControlOutcome(
                true,
                "Another phone control task is already running. Say \"Stop\" to cancel it first."
            )
        }
        val deferredResult = kotlinx.coroutines.CompletableDeferred<PhoneControlOutcome>()
        val job = orchestratorScope.launch {
            _state.value = AutomationState.RUNNING
            refreshDiagnostics()
            try {
                val outcome = block()
                deferredResult.complete(outcome)
            } catch (_: CancellationException) {
                deferredResult.complete(PhoneControlOutcome(true, "Task stopped."))
            } catch (e: Exception) {
                val err = e.message ?: "unexpected error"
                recordTrace(0, label, err, false)
                deferredResult.complete(PhoneControlOutcome(true, "Phone control failed: $err"))
            } finally {
                _state.value = AutomationState.IDLE
                activeTaskJob = null
                refreshDiagnostics()
            }
        }
        activeTaskJob = job
        return try {
            deferredResult.await()
        } catch (_: CancellationException) {
            PhoneControlOutcome(true, "Task stopped.")
        } finally {
            executionMutex.unlock()
        }
    }

    private fun resolvePendingDisambiguation(userText: String): Pair<PendingTaskState, ContactCandidate>? {
        val current = pendingTask ?: return null
        val matched = resolveDisambiguationChoice(current, userText, System.currentTimeMillis())
        if (current.isExpired(System.currentTimeMillis())) {
            pendingTask = null
            if (_state.value == AutomationState.AWAITING_DISAMBIGUATION) {
                _state.value = AutomationState.IDLE
                refreshDiagnostics()
            }
            return null
        }
        return matched?.let { current to it }
    }

    private fun isScreenLocked(): Boolean {
        val km = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
        return try {
            km.isKeyguardLocked
        } catch (_: Exception) {
            false
        }
    }

    private fun acquireKeepAwakeWakeLock(): PowerManager.WakeLock? {
        return try {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return null
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vesper:phone_control_task").apply {
                setReferenceCounted(false)
                acquire(MAX_WAKELOCK_MS)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun releaseWakeLockSafely(wl: PowerManager.WakeLock?) {
        try {
            if (wl != null && wl.isHeld) wl.release()
        } catch (_: Exception) {
        }
    }

    fun recordTrace(step: Int, action: String, detail: String, success: Boolean) {
        val entry = DiagnosticTraceEntry(
            timestampMs = System.currentTimeMillis(),
            step = step,
            action = action,
            detail = detail.take(220),
            success = success
        )
        synchronized(traceLock) {
            traceBuffer.addLast(entry)
            while (traceBuffer.size > MAX_TRACE_ENTRIES) {
                traceBuffer.removeFirst()
            }
            _diagnostics.update { prev ->
                prev.copy(
                    accessibilityConnected = VesperAccessibilityService.isServiceActive(),
                    overlayActive = VesperControlOverlayService.isOverlayActive.value,
                    notificationsConnected = VesperNotificationService.isServiceActive(),
                    state = _state.value,
                    lastError = if (!success) detail.take(220) else prev.lastError,
                    lastTrace = traceBuffer.toList()
                )
            }
        }
    }

    companion object {
        private const val MAX_TRACE_ENTRIES = 10
        private const val MAX_WAKELOCK_MS = 180_000L
        const val CONFIRMATION_TIMEOUT_MS = VesperControlOverlayService.CONFIRMATION_TIMEOUT_MS

        private val NON_APP_WORDS = setOf(
            "discussion", "topic", "conversation", "mind", "door", "window", "question", "file"
        )

        @Volatile
        private var instance: PhoneControlOrchestrator? = null

        fun getInstance(context: Context): PhoneControlOrchestrator {
            return instance ?: synchronized(this) {
                instance ?: PhoneControlOrchestrator(context.applicationContext).also { instance = it }
            }
        }

        /**
         * Strict verification gate for TASK_DONE vs TASK_ERROR audio cues and truthful AI reporting.
         */
        fun isOutcomeStrictlyVerified(outcome: PhoneControlOutcome): Boolean {
            if (!outcome.handled || outcome.needsPermissionsShortcut) return false
            val msg = outcome.responseText.lowercase(Locale.ROOT)
            val failureMarkers = listOf(
                "failed", "couldn't", "could not", "unable", "locked", "stopped",
                "cancelled", "canceled", "timed out", "timeout", "blocked",
                "error", "not found", "disconnected", "permission is off", "handover",
                "please confirm", "please toggle", "please unlock", "please tap", "manual",
                "multiple contacts", "which one", "invalid phone"
            )
            return failureMarkers.none { msg.contains(it) }
        }

        /**
         * Builds the strict truthful JSON payload returned to live voice / chat AI models.
         * Never sets verified=true unless the underlying action actually succeeded.
         */
        fun buildVerifiedToolPayloadJson(
            status: String,
            verified: Boolean,
            summary: String,
            reason: String = ""
        ): String = JSONObject().apply {
            put("status", status)
            put("verified", verified)
            put("summary", summary)
            if (reason.isNotBlank()) put("reason", reason)
        }.toString()

        /**
         * Pure deterministic resolver for multi-turn contact disambiguation (60s TTL).
         * Supports ordinal replies ("1", "first", "pehla", "second", "2", "dusra", "third", "3", "teesra")
         * and name/last-4 matching.
         */
        fun resolveDisambiguationChoice(
            pending: PendingTaskState,
            userReply: String,
            nowMs: Long = System.currentTimeMillis()
        ): ContactCandidate? {
            if (pending.isExpired(nowMs) || pending.candidates.isEmpty()) return null
            val lower = userReply.trim().lowercase(Locale.ROOT)
            if (lower.isEmpty()) return null

            val ordinalIndex = when {
                Regex("""\b(1|first|1st|one|pehla|pehle|pahla|पहला)\b""").containsMatchIn(lower) -> 0
                Regex("""\b(2|second|2nd|two|dusra|doosra|दूसरा)\b""").containsMatchIn(lower) -> 1
                Regex("""\b(3|third|3rd|three|teesra|tisra|तीसरा)\b""").containsMatchIn(lower) -> 2
                else -> -1
            }
            if (ordinalIndex in pending.candidates.indices) {
                return pending.candidates[ordinalIndex]
            }

            // Match by display name or last 4 digits
            pending.candidates.firstOrNull { candidate ->
                val name = candidate.displayName.lowercase(Locale.ROOT)
                val digits = candidate.number.filter { it.isDigit() }.takeLast(4)
                lower.contains(name) || name.split(Regex("\\s+")).any { it.length >= 3 && lower.contains(it) } ||
                    (digits.length == 4 && lower.contains(digits))
            }?.let { return it }

            return null
        }

        /**
         * Pure single-flight state guard helper useful for deterministic JVM testing.
         */
        class SingleFlightGate {
            private val mutex = Mutex()
            var state: AutomationState = AutomationState.IDLE
                private set

            fun tryEnter(target: AutomationState = AutomationState.RUNNING): Boolean {
                if (!mutex.tryLock()) return false
                state = target
                return true
            }

            fun release() {
                state = AutomationState.IDLE
                if (mutex.isLocked) mutex.unlock()
            }
        }
    }
}
