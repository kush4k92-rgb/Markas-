package com.vesper.assistant.core.phone_control

import android.content.Context
import com.vesper.assistant.core.chat_engine.ChatAttachment
import com.vesper.assistant.core.chat_engine.ChatEngine
import com.vesper.assistant.core.chat_engine.ChatMessage
import com.vesper.assistant.core.chat_engine.ChatRole
import com.vesper.assistant.core.config.ApiMode
import com.vesper.assistant.core.config.AppConfig
import com.vesper.assistant.core.config.ProviderRouter
import com.vesper.assistant.core.config.SavedProviderProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

data class PhoneControlOutcome(
    val handled: Boolean,
    val responseText: String,
    val needsPermissionsShortcut: Boolean = false
)

enum class ConnectivityTarget { WIFI, MOBILE_DATA, HOTSPOT, BLUETOOTH, LOCATION }

data class ConnectivityCommand(
    val target: ConnectivityTarget,
    val turnOn: Boolean?
)

/**
 * Full 18-action autonomous UI planner schema (plus query-tap fallback compatibility).
 */
sealed interface PlannedStepAction {
    val reason: String
    val workingMemory: String
    val sensitive: Boolean

    data class OpenApp(
        val appName: String,
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction

    data class TapNode(
        val index: Int,
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction

    data class TapQuery(
        val query: String,
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction

    data class TapXY(
        val x: Int,
        val y: Int,
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction

    data class DoubleTapXY(
        val x: Int,
        val y: Int,
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction

    data class LongPressXY(
        val x: Int,
        val y: Int,
        val durationMs: Long = 700L,
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction

    data class TypeText(
        val text: String,
        val submit: Boolean = false,
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction

    data class ClearAndType(
        val text: String,
        val submit: Boolean = false,
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction

    data class Scroll(
        val direction: VesperAccessibilityService.ScrollDirection,
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction

    data class Swipe(
        val startX: Int,
        val startY: Int,
        val endX: Int,
        val endY: Int,
        val durationMs: Long = 320L,
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction

    data class PressEnter(
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction

    data class HideKeyboard(
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction

    data class Back(
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction

    data class Home(
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction

    data class Recents(
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction

    data class Wait(
        val ms: Long = 700L,
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction

    data class AskUserHandover(
        val message: String,
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction

    data class Done(
        val summary: String,
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction

    data class Fail(
        val error: String,
        override val reason: String = "",
        override val workingMemory: String = "",
        override val sensitive: Boolean = false
    ) : PlannedStepAction
}

/**
 * Layer B autonomous multi-step UI planner & executor (max 15 steps):
 * - Token-safe rolling context (goal, current_app, working_memory, last 4 summaries, pruned node list,
 *   and at most 1 screenshot when screen is sparse/WebView, previous action failed, or stuck >= 2).
 * - Fast text/multimodal model routing via ProviderRouter.buildChatCandidates (never WS Live voice models).
 * - Strict balanced JSON extraction + 1 silent format-repair retry.
 * - All 18 actions including FLAG_SECURE handover, popup recovery, STUCK_WARNING, and mandatory
 *   confirmation gate on sensitive/payment actions.
 */
class PhoneControlEngine(
    private val context: Context,
    private val chatEngine: ChatEngine = ChatEngine()
) {
    private val appContext = context.applicationContext

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    @Volatile
    private var stopRequested = false

    fun stopCurrentTask() {
        stopRequested = true
        chatEngine.cancelActive()
        VesperControlOverlayService.hide(appContext)
        _isRunning.value = false
    }

    suspend fun runMultiStepTask(
        appName: String,
        goal: String,
        router: ProviderRouter,
        candidates: List<SavedProviderProfile>,
        resolveApiKey: (SavedProviderProfile) -> String,
        onAutomationPauseChanged: (Boolean) -> Unit = {},
        onTraceStep: (DiagnosticTraceEntry) -> Unit = {},
        onStateChanged: (AutomationState) -> Unit = {}
    ): PhoneControlOutcome {
        if (!PermissionManager.isAccessibilityEnabled(appContext)) {
            val msg = "Accessibility Service is off. Enable it in Settings → Custom App → Permissions so I can operate $appName."
            onTraceStep(DiagnosticTraceEntry(step = 0, action = "preflight", detail = msg, success = false))
            return PhoneControlOutcome(handled = true, responseText = msg, needsPermissionsShortcut = true)
        }
        val a11y = VesperAccessibilityService.instance
        if (a11y == null || !VesperAccessibilityService.isServiceHealthy()) {
            val msg = "Accessibility Service isn't connected yet. Toggle it off and on in Settings → Custom App → Permissions."
            onTraceStep(DiagnosticTraceEntry(step = 0, action = "preflight", detail = "ACCESSIBILITY_DISCONNECTED: $msg", success = false))
            return PhoneControlOutcome(handled = true, responseText = msg, needsPermissionsShortcut = true)
        }

        val plannerCandidates = filterPlannerCandidates(router, candidates)
        if (plannerCandidates.isEmpty()) {
            val msg = "Add and enable a text/multimodal AI provider in AI Provider before running multi-step app automation."
            onTraceStep(DiagnosticTraceEntry(step = 0, action = "preflight", detail = msg, success = false))
            return PhoneControlOutcome(handled = true, responseText = msg)
        }

        stopRequested = false
        _isRunning.value = true
        onStateChanged(AutomationState.RUNNING)
        onAutomationPauseChanged(true)

        val recentSummaries = ArrayDeque<String>()
        var workingMemory = ""
        var lastScreenHash = ""
        var consecutiveSameScreenCount = 0
        var lastActionFailed = false
        var consecutiveFailures = 0

        return try {
            val startTargetPkg = PhoneControlTools.resolveAppPackage(appContext, appName)
            var tappedYoutubePlayOnce = false
            if (appName.isNotBlank()) {
                val launchStartMs = System.currentTimeMillis()
                VesperControlOverlayService.showStatus(appContext, "Opening $appName...")
                val launchResult = PhoneControlTools.openApp(appContext, appName)
                val launchMs = System.currentTimeMillis() - launchStartMs
                val settleStartMs = System.currentTimeMillis()
                if (launchResult.success) {
                    a11y.waitForUiSettle(targetPackage = startTargetPkg, minWaitMs = 350L, maxWaitMs = 1800L)
                }
                val settleMs = System.currentTimeMillis() - settleStartMs
                onTraceStep(
                    DiagnosticTraceEntry(
                        step = 0,
                        action = "open_app($appName)",
                        detail = "${launchResult.message} (launchMs=${launchMs}, settleMs=${settleMs})",
                        success = launchResult.success
                    )
                )
                if (!launchResult.success) {
                    return PhoneControlOutcome(true, launchResult.message)
                }
                val currentPkg = a11y.perceiveScreen(maxNodes = WindowNodeExtractor.DEFAULT_PLANNER_NODES).packageName
                if (AutomationGuards.isPureOpenAppGoal(goal, appName) &&
                    (startTargetPkg == null || CommandDeduplicator.isTargetAlreadyForeground(currentPkg, startTargetPkg))
                ) {
                    onTraceStep(
                        DiagnosticTraceEntry(
                            step = 0,
                            action = "done_open_app",
                            detail = "${launchResult.message} (verified=true, plannerMs=0)",
                            success = true
                        )
                    )
                    return PhoneControlOutcome(true, launchResult.message)
                }
            }

            for (step in 1..MAX_STEPS) {
                if (stopRequested) {
                    return PhoneControlOutcome(true, "Stopped phone control task.")
                }

                VesperControlOverlayService.showStatus(appContext, "Step $step/$MAX_STEPS • Reading screen...")
                val perception = a11y.perceiveScreen(maxNodes = WindowNodeExtractor.DEFAULT_PLANNER_NODES)
                if (com.vesper.assistant.core.privacy.PrivacyShieldRepository.getInstance(appContext).isProtected(perception.packageName)) {
                    onTraceStep(
                        DiagnosticTraceEntry(
                            step = step,
                            action = "privacy_shield",
                            detail = "Blocked ${perception.packageName} by Privacy Shield.",
                            success = true
                        )
                    )
                    return PhoneControlOutcome(true, com.vesper.assistant.core.privacy.PrivacyShieldRepository.BLOCKED_MESSAGE)
                }
                val currentHash = computeScreenHash(perception.jsonSnapshot)
                if (currentHash == lastScreenHash) {
                    consecutiveSameScreenCount++
                } else {
                    consecutiveSameScreenCount = 0
                    lastScreenHash = currentHash
                }

                val nodeTexts = perception.indexedNodes.flatMap { listOf(it.text, it.desc) }.filter { it.isNotBlank() }

                // Pre-LLM Deterministic Completion Checks (Step 0/N without unnecessary LLM latency)
                if (AutomationGuards.isPureOpenAppGoal(goal, appName) &&
                    startTargetPkg != null &&
                    CommandDeduplicator.isTargetAlreadyForeground(perception.packageName, startTargetPkg)
                ) {
                    val summary = "Opened $appName."
                    onTraceStep(DiagnosticTraceEntry(step = step, action = "deterministic_done", detail = "$summary (plannerMs=0)", success = true))
                    return PhoneControlOutcome(true, summary)
                }
                AutomationGuards.evaluateDeterministicCompletion(
                    packageName = perception.packageName,
                    goal = goal,
                    nodeTexts = nodeTexts,
                    alreadyTappedYoutubePlay = tappedYoutubePlayOnce
                )?.let { detAction ->
                    if (detAction is PlannedStepAction.Done) {
                        onTraceStep(DiagnosticTraceEntry(step = step, action = "deterministic_done", detail = "${detAction.summary} (plannerMs=0)", success = true))
                        return PhoneControlOutcome(true, detAction.summary)
                    } else if (detAction is PlannedStepAction.TapQuery) {
                        tappedYoutubePlayOnce = true
                        val actStart = System.currentTimeMillis()
                        val ok = a11y.clickByTextOrId(detAction.query)
                        val actMs = System.currentTimeMillis() - actStart
                        val settleStart = System.currentTimeMillis()
                        a11y.waitForUiSettle(perception.packageName, minWaitMs = 220L, maxWaitMs = 550L)
                        val settleMs = System.currentTimeMillis() - settleStart
                        onTraceStep(DiagnosticTraceEntry(step = step, action = "yt_play_tap", detail = "${detAction.query} (actMs=$actMs, settleMs=$settleMs)", success = ok))
                        continue
                    }
                }

                // Auto-dismiss common blocker popups when stuck
                if (consecutiveSameScreenCount >= 2 || (lastActionFailed && consecutiveSameScreenCount >= 1)) {
                    var dismissedPopup: String? = null
                    for (label in BLOCKER_DISMISS_LABELS) {
                        if (a11y.clickByTextOrId(label)) {
                            dismissedPopup = label
                            break
                        }
                    }
                    if (dismissedPopup != null) {
                        val note = "Dismissed popup \"$dismissedPopup\""
                        VesperControlOverlayService.showStatus(appContext, note)
                        pushSummary(recentSummaries, "S$step: $note")
                        onTraceStep(DiagnosticTraceEntry(step = step, action = "popup_dismiss", detail = note, success = true))
                        lastActionFailed = false
                        a11y.waitForUiSettle(perception.packageName, minWaitMs = 220L, maxWaitMs = 550L)
                        continue
                    }
                }

                // Conditional screenshot vision fallback ONLY when nodes < 5, WebView/Canvas detected, or stuck
                val needsVision = perception.indexedNodes.size < 5 || perception.hasWebViewOrCanvas || consecutiveSameScreenCount >= 2
                var screenshotAttachment: ChatAttachment? = null
                if (needsVision) {
                    val usage = com.vesper.assistant.core.config.UsageTracker.getInstance(appContext)
                    val dailyCap = com.vesper.assistant.core.config.ConfigRepository(appContext).config.value.visionDailyCap
                    if (!usage.canCaptureVisionScreenshot(dailyCap)) {
                        pushSummary(recentSummaries, "S$step: vision cap reached ($dailyCap/day), using text tree")
                    } else {
                        VesperControlOverlayService.showStatus(appContext, "Step $step/$MAX_STEPS • Inspecting screen...")
                        when (val capture = a11y.captureScreenResult(maxWidth = 720, quality = 65)) {
                            is ScreenCaptureResult.Success -> {
                                usage.recordVisionScreenshot()
                                screenshotAttachment = ChatAttachment(
                                    uriString = "screen://capture",
                                    displayName = "screen.jpg",
                                    mimeType = "image/jpeg",
                                    base64Data = capture.base64Jpeg
                                )
                            }
                            ScreenCaptureResult.SecureScreenBlocked -> {
                                onStateChanged(AutomationState.PAUSED_HANDOVER)
                                onTraceStep(
                                    DiagnosticTraceEntry(
                                        step = step,
                                        action = "secure_screen",
                                        detail = "FLAG_SECURE screen blocked screenshot — requesting handover.",
                                        success = true
                                    )
                                )
                                val resume = VesperControlOverlayService.requestHandover(
                                    context = appContext,
                                    title = "Secure Screen Detected",
                                    detail = "This screen hides content for privacy (PIN, OTP, or banking). Please complete this step yourself, then tap Resume.",
                                    isSecureScreen = true
                                )
                                if (!resume || stopRequested) {
                                    return PhoneControlOutcome(true, "Task cancelled at secure screen.")
                                }
                                onStateChanged(AutomationState.RUNNING)
                                pushSummary(recentSummaries, "S$step: user handled secure screen")
                                a11y.waitForUiSettle(null, minWaitMs = 350L, maxWaitMs = 1800L)
                                continue
                            }
                            ScreenCaptureResult.Throttled, is ScreenCaptureResult.Unavailable -> {
                                // Proceed safely with accessibility node tree.
                            }
                        }
                    }
                }

                val plannerStartMs = System.currentTimeMillis()
                val batch = askAiForNextBatch(
                    goal = goal,
                    perception = perception,
                    step = step,
                    workingMemory = workingMemory,
                    recentSummaries = recentSummaries.toList(),
                    stuckRepeatCount = consecutiveSameScreenCount,
                    screenshotAttachment = screenshotAttachment,
                    router = router,
                    candidates = plannerCandidates,
                    resolveApiKey = resolveApiKey
                )
                val plannerMs = System.currentTimeMillis() - plannerStartMs

                if (batch.isEmpty()) {
                    consecutiveFailures++
                    val err = "Planner returned an invalid action format. (plannerMs=$plannerMs)"
                    onTraceStep(DiagnosticTraceEntry(step = step, action = "planner_error", detail = err, success = false))
                    if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                        return PhoneControlOutcome(true, "Stopped after $MAX_CONSECUTIVE_FAILURES planner failures: $err")
                    }
                    pushSummary(recentSummaries, "S$step: invalid planner JSON")
                    delay(350L)
                    continue
                }

                if (stopRequested) {
                    return PhoneControlOutcome(true, "Stopped phone control task.")
                }

                for ((batchIdx, action) in batch.withIndex()) {
                    if (stopRequested) {
                        return PhoneControlOutcome(true, "Stopped phone control task.")
                    }
                    if (action.workingMemory.isNotBlank()) {
                        workingMemory = action.workingMemory.take(240)
                    }

                    // Hard Forbidden-Button Guard
                    val targetButtonLabel = resolveTargetButtonLabel(action, perception)
                    val forbiddenReason = AutomationGuards.checkForbiddenButton(
                        targetLabel = targetButtonLabel,
                        packageName = perception.packageName,
                        goal = goal,
                        screenTexts = nodeTexts
                    )
                    if (forbiddenReason != null) {
                        lastActionFailed = true
                        consecutiveFailures++
                        pushSummary(recentSummaries, "S$step: $forbiddenReason")
                        onTraceStep(DiagnosticTraceEntry(step = step, action = "forbidden_guard", detail = "$forbiddenReason (plannerMs=$plannerMs)", success = false))
                        break
                    }

                    // Mandatory safety confirmation gate
                    val actionCheckText = buildActionCheckText(action)
                    if (action.sensitive || requiresConfirmation(actionCheckText, perception.jsonSnapshot)) {
                        onStateChanged(AutomationState.AWAITING_CONFIRMATION)
                        VesperControlOverlayService.showStatus(appContext, "Confirm action...")
                        val detail = describeActionForUser(action, perception.packageName)
                        val allowed = VesperControlOverlayService.requestConfirmation(
                            context = appContext,
                            title = "Confirm Sensitive Action",
                            detail = detail
                        )
                        if (!allowed || stopRequested) {
                            onTraceStep(DiagnosticTraceEntry(step = step, action = "confirmation", detail = "User cancelled sensitive action.", success = false))
                            return PhoneControlOutcome(true, "Action cancelled for safety.")
                        }
                        onStateChanged(AutomationState.RUNNING)
                    }

                    val actStartMs = System.currentTimeMillis()
                    val executionResult = executePlannedAction(
                        a11y = a11y,
                        action = action,
                        step = step,
                        recentSummaries = recentSummaries,
                        onTraceStep = { entry ->
                            val actMs = System.currentTimeMillis() - actStartMs
                            onTraceStep(entry.copy(detail = "${entry.detail} (plannerMs=$plannerMs, actMs=$actMs)"))
                        },
                        onStateChanged = onStateChanged
                    )

                    if (executionResult.terminalOutcome != null) {
                        return executionResult.terminalOutcome
                    }

                    if (executionResult.succeeded) {
                        lastActionFailed = false
                        consecutiveFailures = 0
                    } else {
                        lastActionFailed = true
                        consecutiveFailures++
                        if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                            val reason = executionResult.detail.ifBlank { "Repeated UI action failures." }
                            return PhoneControlOutcome(true, "Stopped after $MAX_CONSECUTIVE_FAILURES failures inside $appName: $reason")
                        }
                        break
                    }

                    val settleStartMs = System.currentTimeMillis()
                    a11y.waitForUiSettle(
                        targetPackage = null,
                        minWaitMs = 350L,
                        maxWaitMs = 3500L
                    )
                    val settleMs = System.currentTimeMillis() - settleStartMs

                    // Verify before running next item in batch: abort if window OR same-app screen fingerprint changed
                    if (batchIdx < batch.lastIndex) {
                        val beforeFp = WindowNodeExtractor.computeScreenFingerprint(
                            packageName = perception.packageName,
                            nodeLabels = nodeTexts,
                            interactiveCount = perception.indexedNodes.size
                        )
                        val afterPerception = a11y.perceiveScreen(maxNodes = WindowNodeExtractor.DEFAULT_PLANNER_NODES)
                        val afterLabels = afterPerception.indexedNodes.flatMap { listOf(it.text, it.desc) }.filter { it.isNotBlank() }
                        val afterFp = WindowNodeExtractor.computeScreenFingerprint(
                            packageName = afterPerception.packageName,
                            nodeLabels = afterLabels,
                            interactiveCount = afterPerception.indexedNodes.size
                        )
                        if (afterPerception.packageName.isNotBlank() && afterPerception.packageName != perception.packageName) {
                            pushSummary(recentSummaries, "S$step: batch stopped on window switch to ${afterPerception.packageName} (${settleMs}ms)")
                            break
                        }
                        if (afterFp != beforeFp) {
                            pushSummary(recentSummaries, "S$step: batch stopped on same-app screen change (${settleMs}ms)")
                            break
                        }
                    }
                }
            }

            PhoneControlOutcome(true, "Reached max $MAX_STEPS steps in $appName. Please review the screen.")
        } catch (_: CancellationException) {
            PhoneControlOutcome(true, "Stopped phone control task.")
        } catch (e: Exception) {
            val msg = e.message ?: "unexpected error"
            onTraceStep(DiagnosticTraceEntry(step = 0, action = "exception", detail = msg, success = false))
            PhoneControlOutcome(true, "Phone control stopped: $msg")
        } finally {
            _isRunning.value = false
            onStateChanged(AutomationState.IDLE)
            VesperControlOverlayService.hide(appContext)
            onAutomationPauseChanged(false)
        }
    }

    private data class StepExecutionResult(
        val succeeded: Boolean,
        val detail: String,
        val terminalOutcome: PhoneControlOutcome? = null
    )

    private suspend fun executePlannedAction(
        a11y: VesperAccessibilityService,
        action: PlannedStepAction,
        step: Int,
        recentSummaries: ArrayDeque<String>,
        onTraceStep: (DiagnosticTraceEntry) -> Unit,
        onStateChanged: (AutomationState) -> Unit
    ): StepExecutionResult {
        return when (action) {
            is PlannedStepAction.OpenApp -> {
                VesperControlOverlayService.showStatus(appContext, "Opening ${action.appName}...")
                val res = PhoneControlTools.openApp(appContext, action.appName)
                pushSummary(recentSummaries, "S$step: open_app(${action.appName}) -> ${if (res.success) "ok" else "fail"}")
                onTraceStep(DiagnosticTraceEntry(step = step, action = "open_app", detail = "${action.appName}: ${res.message}", success = res.success))
                StepExecutionResult(res.success, res.message)
            }
            is PlannedStepAction.TapNode -> {
                VesperControlOverlayService.showStatus(appContext, "Tapping element #${action.index}...")
                val ok = a11y.tapNode(action.index)
                val detail = "node #${action.index} (${action.reason})"
                pushSummary(recentSummaries, "S$step: tap_node(${action.index}) -> ${if (ok) "ok" else "fail"}")
                onTraceStep(DiagnosticTraceEntry(step = step, action = "tap_node", detail = detail, success = ok))
                StepExecutionResult(ok, detail)
            }
            is PlannedStepAction.TapQuery -> {
                VesperControlOverlayService.showStatus(appContext, "Tapping ${action.query}...")
                val ok = a11y.clickByTextOrId(action.query)
                val detail = "\"${action.query}\" (${action.reason})"
                pushSummary(recentSummaries, "S$step: tap(\"${action.query}\") -> ${if (ok) "ok" else "fail"}")
                onTraceStep(DiagnosticTraceEntry(step = step, action = "tap_query", detail = detail, success = ok))
                StepExecutionResult(ok, detail)
            }
            is PlannedStepAction.TapXY -> {
                VesperControlOverlayService.showStatus(appContext, "Tapping (${action.x}, ${action.y})...")
                val ok = a11y.tapXY(action.x, action.y)
                val detail = "(${action.x},${action.y}) ${action.reason}"
                pushSummary(recentSummaries, "S$step: tap_xy(${action.x},${action.y}) -> ${if (ok) "ok" else "fail"}")
                onTraceStep(DiagnosticTraceEntry(step = step, action = "tap_xy", detail = detail, success = ok))
                StepExecutionResult(ok, detail)
            }
            is PlannedStepAction.DoubleTapXY -> {
                VesperControlOverlayService.showStatus(appContext, "Double tapping...")
                val ok = a11y.doubleTapXY(action.x, action.y)
                pushSummary(recentSummaries, "S$step: double_tap_xy(${action.x},${action.y}) -> ${if (ok) "ok" else "fail"}")
                onTraceStep(DiagnosticTraceEntry(step = step, action = "double_tap_xy", detail = "(${action.x},${action.y})", success = ok))
                StepExecutionResult(ok, "double_tap_xy(${action.x},${action.y})")
            }
            is PlannedStepAction.LongPressXY -> {
                VesperControlOverlayService.showStatus(appContext, "Long pressing...")
                val ok = a11y.longPressXY(action.x, action.y, action.durationMs)
                pushSummary(recentSummaries, "S$step: long_press_xy(${action.x},${action.y}) -> ${if (ok) "ok" else "fail"}")
                onTraceStep(DiagnosticTraceEntry(step = step, action = "long_press_xy", detail = "(${action.x},${action.y})", success = ok))
                StepExecutionResult(ok, "long_press_xy(${action.x},${action.y})")
            }
            is PlannedStepAction.TypeText -> {
                VesperControlOverlayService.showStatus(appContext, if (action.submit) "Typing & submitting..." else "Typing...")
                val ok = a11y.typeText(action.text, clearFirst = false, submit = action.submit)
                val detail = "\"${action.text.take(40)}\" submit=${action.submit}"
                pushSummary(recentSummaries, "S$step: type_text -> ${if (ok) "ok" else "fail"}")
                onTraceStep(DiagnosticTraceEntry(step = step, action = "type_text", detail = detail, success = ok))
                StepExecutionResult(ok, detail)
            }
            is PlannedStepAction.ClearAndType -> {
                VesperControlOverlayService.showStatus(appContext, if (action.submit) "Entering & searching..." else "Entering text...")
                val ok = a11y.typeText(action.text, clearFirst = true, submit = action.submit)
                val detail = "\"${action.text.take(40)}\" submit=${action.submit}"
                pushSummary(recentSummaries, "S$step: clear_and_type -> ${if (ok) "ok" else "fail"}")
                onTraceStep(DiagnosticTraceEntry(step = step, action = "clear_and_type", detail = detail, success = ok))
                StepExecutionResult(ok, detail)
            }
            is PlannedStepAction.Scroll -> {
                VesperControlOverlayService.showStatus(appContext, "Scrolling ${action.direction.name.lowercase()}...")
                val ok = a11y.scroll(action.direction)
                pushSummary(recentSummaries, "S$step: scroll(${action.direction}) -> ${if (ok) "ok" else "fail"}")
                onTraceStep(DiagnosticTraceEntry(step = step, action = "scroll", detail = action.direction.name, success = ok))
                StepExecutionResult(ok, "scroll(${action.direction})")
            }
            is PlannedStepAction.Swipe -> {
                VesperControlOverlayService.showStatus(appContext, "Swiping...")
                val ok = a11y.swipeNorm(action.startX, action.startY, action.endX, action.endY, action.durationMs)
                pushSummary(recentSummaries, "S$step: swipe -> ${if (ok) "ok" else "fail"}")
                onTraceStep(DiagnosticTraceEntry(step = step, action = "swipe", detail = "(${action.startX},${action.startY})->(${action.endX},${action.endY})", success = ok))
                StepExecutionResult(ok, "swipe")
            }
            is PlannedStepAction.PressEnter -> {
                VesperControlOverlayService.showStatus(appContext, "Submitting...")
                val ok = a11y.pressEnter()
                pushSummary(recentSummaries, "S$step: press_enter -> ${if (ok) "ok" else "fail"}")
                onTraceStep(DiagnosticTraceEntry(step = step, action = "press_enter", detail = action.reason, success = ok))
                StepExecutionResult(ok, "press_enter")
            }
            is PlannedStepAction.HideKeyboard -> {
                val ok = a11y.hideKeyboard()
                pushSummary(recentSummaries, "S$step: hide_keyboard -> ${if (ok) "ok" else "noop"}")
                onTraceStep(DiagnosticTraceEntry(step = step, action = "hide_keyboard", detail = "dismiss IME", success = true))
                StepExecutionResult(true, "hide_keyboard")
            }
            is PlannedStepAction.Back -> {
                VesperControlOverlayService.showStatus(appContext, "Going back...")
                val ok = a11y.performGlobal(VesperAccessibilityService.GlobalKey.BACK)
                pushSummary(recentSummaries, "S$step: back")
                onTraceStep(DiagnosticTraceEntry(step = step, action = "back", detail = action.reason, success = ok))
                StepExecutionResult(ok, "back")
            }
            is PlannedStepAction.Home -> {
                val ok = a11y.performGlobal(VesperAccessibilityService.GlobalKey.HOME)
                pushSummary(recentSummaries, "S$step: home")
                onTraceStep(DiagnosticTraceEntry(step = step, action = "home", detail = action.reason, success = ok))
                StepExecutionResult(ok, "home")
            }
            is PlannedStepAction.Recents -> {
                val ok = a11y.performGlobal(VesperAccessibilityService.GlobalKey.RECENTS)
                pushSummary(recentSummaries, "S$step: recents")
                onTraceStep(DiagnosticTraceEntry(step = step, action = "recents", detail = action.reason, success = ok))
                StepExecutionResult(ok, "recents")
            }
            is PlannedStepAction.Wait -> {
                VesperControlOverlayService.showStatus(appContext, "Waiting...")
                delay(action.ms.coerceIn(250L, 2500L))
                pushSummary(recentSummaries, "S$step: wait(${action.ms}ms)")
                onTraceStep(DiagnosticTraceEntry(step = step, action = "wait", detail = "${action.ms}ms", success = true))
                StepExecutionResult(true, "wait")
            }
            is PlannedStepAction.AskUserHandover -> {
                onStateChanged(AutomationState.PAUSED_HANDOVER)
                onTraceStep(DiagnosticTraceEntry(step = step, action = "handover", detail = action.message, success = true))
                val resume = VesperControlOverlayService.requestHandover(
                    context = appContext,
                    title = "Action Needed",
                    detail = action.message.ifBlank { "Please complete this step manually, then tap Resume." },
                    isSecureScreen = false
                )
                if (!resume || stopRequested) {
                    return StepExecutionResult(
                        succeeded = false,
                        detail = "Cancelled during handover.",
                        terminalOutcome = PhoneControlOutcome(true, "Task cancelled during handover.")
                    )
                }
                onStateChanged(AutomationState.RUNNING)
                pushSummary(recentSummaries, "S$step: user completed handover")
                StepExecutionResult(true, "handover resumed")
            }
            is PlannedStepAction.Done -> {
                val summary = action.summary.ifBlank { "Completed the task." }
                onTraceStep(DiagnosticTraceEntry(step = step, action = "done", detail = summary, success = true))
                StepExecutionResult(true, summary, PhoneControlOutcome(true, summary))
            }
            is PlannedStepAction.Fail -> {
                val error = action.error.ifBlank { "Unable to complete the requested action." }
                onTraceStep(DiagnosticTraceEntry(step = step, action = "fail", detail = error, success = false))
                StepExecutionResult(false, error, PhoneControlOutcome(true, error))
            }
        }
    }

    private suspend fun askAiForNextBatch(
        goal: String,
        perception: ScreenPerception,
        step: Int,
        workingMemory: String,
        recentSummaries: List<String>,
        stuckRepeatCount: Int,
        screenshotAttachment: ChatAttachment?,
        router: ProviderRouter,
        candidates: List<SavedProviderProfile>,
        resolveApiKey: (SavedProviderProfile) -> String
    ): List<PlannedStepAction> {
        val systemPrompt = """
            You are VESPER's autonomous Android screen planner.
            Respond with EXACTLY ONE JSON object (no markdown fences, no commentary).
            You may return a single action OR up to 3 sequential atomic actions via {"actions":[...]}.
            Every JSON object may include optional fields: "reason", "working_memory", "sensitive": true|false.
            Allowed actions (coordinates are normalized 0..1000):
            {"action":"open_app","app_name":"AppName"}
            {"action":"tap_node","index":0}
            {"action":"tap_xy","x":500,"y":500}
            {"action":"double_tap_xy","x":500,"y":500}
            {"action":"long_press_xy","x":500,"y":500,"duration_ms":700}
            {"action":"type_text","text":"...","submit":false}
            {"action":"clear_and_type","text":"...","submit":true}
            {"action":"scroll","direction":"down|up|left|right"}
            {"action":"swipe","start_x":500,"start_y":700,"end_x":500,"end_y":250,"duration_ms":320}
            {"action":"press_enter"}
            {"action":"hide_keyboard"}
            {"action":"back"}
            {"action":"home"}
            {"action":"recents"}
            {"action":"wait","ms":700}
            {"action":"ask_user_handover","message":"Ask user for OTP/PIN/CAPTCHA/login"}
            {"action":"done","summary":"Concise success message"}
            {"action":"fail","error":"Exact reason task cannot proceed"}
            Prefer tap_node using [index]; NEVER tap Cancel during downloads, Uninstall, Delete, Report, Shop, Thanks, or Share unless asked.
            Set "sensitive":true before Send, Pay, UPI, Delete, Uninstall, Purchase, Post, or Confirm Order.
        """.trimIndent()

        val userPrompt = buildString {
            appendLine("GOAL: $goal")
            appendLine("STEP: $step/$MAX_STEPS | CURRENT_APP: ${perception.packageName} | KEYBOARD_VISIBLE: ${perception.isKeyboardVisible}")
            if (workingMemory.isNotBlank()) {
                appendLine("WORKING_MEMORY: $workingMemory")
            }
            if (stuckRepeatCount >= 2) {
                appendLine("STUCK_WARNING: Screen hash repeated $stuckRepeatCount times. Choose a different strategy: scroll, press_enter, hide_keyboard, tap_xy from screenshot, or back.")
            }
            if (recentSummaries.isNotEmpty()) {
                appendLine("LAST_ACTIONS:")
                recentSummaries.takeLast(4).forEach { appendLine("- $it") }
            }
            appendLine("NODES:")
            appendLine(perception.compactText.take(3600))
        }

        val rawReply = requestPlannerRaw(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            attachment = screenshotAttachment,
            router = router,
            candidates = candidates,
            resolveApiKey = resolveApiKey
        )
        val parsed = parsePlannedBatchJson(rawReply)
        if (parsed.isNotEmpty()) return parsed

        // Exactly 1 silent format-repair retry on malformed output
        val repairPrompt = """
            Your previous response was not valid action JSON:
            ${rawReply.take(400)}
            Output ONLY ONE valid JSON object matching the required action schema.
        """.trimIndent()
        val repairedReply = requestPlannerRaw(
            systemPrompt = systemPrompt,
            userPrompt = repairPrompt,
            attachment = null,
            router = router,
            candidates = candidates,
            resolveApiKey = resolveApiKey
        )
        return parsePlannedBatchJson(repairedReply)
    }

    private suspend fun requestPlannerRaw(
        systemPrompt: String,
        userPrompt: String,
        attachment: ChatAttachment?,
        router: ProviderRouter,
        candidates: List<SavedProviderProfile>,
        resolveApiKey: (SavedProviderProfile) -> String
    ): String {
        val buffer = StringBuilder()
        chatEngine.streamWithFailover(
            router = router,
            candidates = candidates,
            resolveApiKey = resolveApiKey,
            systemInstruction = systemPrompt,
            history = listOf(ChatMessage(role = ChatRole.USER, text = userPrompt)),
            attachment = attachment,
            overrideTimeoutSeconds = 6,
            maxTokens = PLANNER_MAX_TOKENS,
            temperature = PLANNER_TEMPERATURE,
            onToolCall = null
        ).collect { chunk -> buffer.append(chunk) }
        return buffer.toString()
    }

    private fun resolveTargetButtonLabel(action: PlannedStepAction, perception: ScreenPerception): String = when (action) {
        is PlannedStepAction.TapNode -> {
            val node = perception.indexedNodes.firstOrNull { it.index == action.index }
            listOfNotNull(node?.text, node?.desc).firstOrNull { it.isNotBlank() }.orEmpty()
        }
        is PlannedStepAction.TapQuery -> action.query
        else -> ""
    }

    private fun pushSummary(queue: ArrayDeque<String>, entry: String) {
        queue.addLast(entry)
        while (queue.size > MAX_ROLLING_SUMMARIES) {
            queue.removeFirst()
        }
    }

    private fun buildActionCheckText(action: PlannedStepAction): String = when (action) {
        is PlannedStepAction.TapQuery -> "${action.query} ${action.reason}"
        is PlannedStepAction.TypeText -> "${action.text} ${action.reason}"
        is PlannedStepAction.ClearAndType -> "${action.text} ${action.reason}"
        else -> action.reason
    }

    private fun describeActionForUser(action: PlannedStepAction, pkg: String): String = when (action) {
        is PlannedStepAction.TapNode -> "Tap element #${action.index} inside $pkg.\n${action.reason}".trim()
        is PlannedStepAction.TapQuery -> "Tap \"${action.query}\" inside $pkg.\n${action.reason}".trim()
        is PlannedStepAction.TapXY -> "Tap (${action.x}, ${action.y}) inside $pkg.\n${action.reason}".trim()
        is PlannedStepAction.TypeText -> "Type \"${action.text.take(120)}\" inside $pkg.\n${action.reason}".trim()
        is PlannedStepAction.ClearAndType -> "Enter \"${action.text.take(120)}\" inside $pkg.\n${action.reason}".trim()
        else -> "Perform sensitive action (${action.reason.ifBlank { action::class.simpleName.orEmpty() }}) inside $pkg."
    }

    companion object {
        const val MAX_STEPS = 15
        const val MAX_ROLLING_SUMMARIES = 4
        const val MAX_CONSECUTIVE_FAILURES = 3
        const val PLANNER_MAX_TOKENS = 140
        const val PLANNER_TEMPERATURE = 0.0

        private val BLOCKER_DISMISS_LABELS = listOf(
            "Not now", "No thanks", "Skip", "Dismiss", "Close", "Cancel", "Later", "Maybe later"
        )

        private val SENSITIVE_KEYWORDS = listOf(
            "send", "pay", "payment", "upi", "transfer", "checkout", "buy", "order",
            "purchase", "delete", "remove", "uninstall", "erase", "reset", "confirm order",
            "call", "dial", "post", "publish", "email"
        )

        private val PAYMENT_SCREEN_KEYWORDS = listOf(
            "upi pin", "enter pin", "pay now", "proceed to pay", "bank account", "card number", "cvv", "enter otp"
        )

        /**
         * Ensures the multi-step planner strictly uses fast text/multimodal chat candidates
         * and never selects a WebSocket-only Live audio model.
         */
        fun filterPlannerCandidates(
            router: ProviderRouter,
            providers: List<SavedProviderProfile>
        ): List<SavedProviderProfile> = router.buildFastPlannerCandidates(providers)

        fun parseOpenAndAct(raw: String): Pair<String, String>? {
            val match = Regex(
                """^(?:please\s+)?(?:open|launch)\s+([a-zA-Z0-9 ]{2,24}?)\s+(?:and|then|to)\s+(.+)$""",
                RegexOption.IGNORE_CASE
            ).find(raw.trim()) ?: return null
            val app = match.groupValues[1].trim()
            val rest = match.groupValues[2].trim()
            if (app.isEmpty() || rest.isEmpty()) return null
            return app to "In $app: $rest"
        }

        fun parseConnectivityCommand(lower: String): ConnectivityCommand? {
            val hasActionVerb = Regex("""\b(turn|switch|toggle|enable|disable|activate|deactivate|connect|disconnect|open|karo|band|chalu|on|off)\b""")
                .containsMatchIn(lower)
            val isShorthandOnOff = Regex("""\b(wifi|wi-fi|hotspot|mobile data|cellular data|bluetooth|location|gps)\s+(on|off|chalu|band)\b""")
                .containsMatchIn(lower)
            if (!hasActionVerb && !isShorthandOnOff) return null

            val target = when {
                lower.contains("hotspot") || lower.contains("tethering") -> ConnectivityTarget.HOTSPOT
                lower.contains("mobile data") || lower.contains("cellular data") ||
                    lower.contains("5g data") || lower.contains("4g data") -> ConnectivityTarget.MOBILE_DATA
                lower.contains("wi-fi") || lower.contains("wifi") -> ConnectivityTarget.WIFI
                lower.contains("bluetooth") -> ConnectivityTarget.BLUETOOTH
                lower.contains("location") || lower.contains("gps") -> ConnectivityTarget.LOCATION
                else -> return null
            }

            val wantsOn = Regex("""\b(on|enable|activate|start|connect|chalu)\b""").containsMatchIn(lower)
            val wantsOff = Regex("""\b(off|disable|deactivate|stop|disconnect|band)\b""").containsMatchIn(lower)
            val turnOn = when {
                wantsOn && !wantsOff -> true
                wantsOff && !wantsOn -> false
                else -> null
            }
            return ConnectivityCommand(target = target, turnOn = turnOn)
        }

        fun computeScreenHash(screenJson: String): String {
            val canonical = try {
                val root = JSONObject(screenJson)
                val pkg = root.optString("package")
                val nodes = root.optJSONArray("nodes")
                val sb = StringBuilder(pkg).append('|')
                if (nodes != null) {
                    val limit = minOf(nodes.length(), 45)
                    for (i in 0 until limit) {
                        val n = nodes.optJSONObject(i) ?: continue
                        sb.append(n.optString("text")).append(':')
                            .append(n.optString("desc")).append(':')
                            .append(n.optString("id")).append(':')
                            .append(n.optString("cls")).append(':')
                            .append(n.optBoolean("click", false)).append(':')
                            .append(n.optBoolean("edit", false)).append(';')
                    }
                }
                sb.toString()
            } catch (_: Exception) {
                screenJson.trim()
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun isScreenSparseOrUnlabeled(screenJson: String): Boolean {
            return try {
                val root = JSONObject(screenJson)
                val nodes = root.optJSONArray("nodes") ?: return true
                if (nodes.length() < 3) return true
                var clickableCount = 0
                var unlabeledClickableCount = 0
                for (i in 0 until nodes.length()) {
                    val n = nodes.optJSONObject(i) ?: continue
                    if (n.optBoolean("click", false)) {
                        clickableCount++
                        if (n.optString("text").trim().isEmpty() && n.optString("desc").trim().isEmpty()) {
                            unlabeledClickableCount++
                        }
                    }
                }
                clickableCount > 0 && (unlabeledClickableCount * 4 >= clickableCount * 3)
            } catch (_: Exception) {
                true
            }
        }

        fun requiresConfirmation(actionDescription: String, screenSnapshot: String = ""): Boolean {
            val actionLower = actionDescription.lowercase(Locale.ROOT)
            if (SENSITIVE_KEYWORDS.any { actionLower.contains(it) }) return true
            val screenLower = screenSnapshot.lowercase(Locale.ROOT)
            return PAYMENT_SCREEN_KEYWORDS.any { screenLower.contains(it) }
        }

        /**
         * Strips markdown code fences and extracts the first balanced `{ ... }` JSON object
         * (handling nested braces and escaped quotes properly).
         */
        fun extractBalancedJsonObject(raw: String): String? {
            val cleaned = raw
                .replace(Regex("```(?:json)?", RegexOption.IGNORE_CASE), "")
                .replace("```", "")
                .trim()
            val start = cleaned.indexOf('{')
            if (start == -1) return null

            var depth = 0
            var inString = false
            var escaped = false
            for (i in start until cleaned.length) {
                val ch = cleaned[i]
                if (escaped) {
                    escaped = false
                    continue
                }
                if (ch == '\\' && inString) {
                    escaped = true
                    continue
                }
                if (ch == '"') {
                    inString = !inString
                    continue
                }
                if (!inString) {
                    if (ch == '{') depth++
                    else if (ch == '}') {
                        depth--
                        if (depth == 0) {
                            return cleaned.substring(start, i + 1)
                        }
                    }
                }
            }
            return null
        }

        fun parsePlannedActionJson(rawReply: String): PlannedStepAction? {
            val jsonSlice = extractBalancedJsonObject(rawReply) ?: return null
            return try {
                val obj = JSONObject(jsonSlice)
                val reason = obj.optString("reason")
                val wm = obj.optString("working_memory")
                val sensitive = obj.optBoolean("sensitive", false)
                when (obj.optString("action").trim().lowercase(Locale.ROOT)) {
                    "open_app" -> {
                        val app = obj.optString("app_name").ifBlank { obj.optString("app") }.trim()
                        if (app.isEmpty()) null else PlannedStepAction.OpenApp(app, reason, wm, sensitive)
                    }
                    "tap_node" -> {
                        if (!obj.has("index") && !obj.has("node_index")) null
                        else PlannedStepAction.TapNode(
                            index = if (obj.has("index")) obj.optInt("index") else obj.optInt("node_index"),
                            reason = reason,
                            workingMemory = wm,
                            sensitive = sensitive
                        )
                    }
                    "tap_xy" -> {
                        if (!obj.has("x") || !obj.has("y")) null
                        else PlannedStepAction.TapXY(
                            x = obj.optInt("x").coerceIn(0, 1000),
                            y = obj.optInt("y").coerceIn(0, 1000),
                            reason = reason,
                            workingMemory = wm,
                            sensitive = sensitive
                        )
                    }
                    "tap", "click" -> when {
                        obj.has("index") -> PlannedStepAction.TapNode(obj.optInt("index"), reason, wm, sensitive)
                        obj.optString("query").isNotBlank() -> PlannedStepAction.TapQuery(obj.optString("query"), reason, wm, sensitive)
                        obj.has("x") && obj.has("y") -> PlannedStepAction.TapXY(
                            obj.optInt("x").coerceIn(0, 1000),
                            obj.optInt("y").coerceIn(0, 1000),
                            reason, wm, sensitive
                        )
                        else -> null
                    }
                    "double_tap_xy" -> {
                        if (!obj.has("x") || !obj.has("y")) null
                        else PlannedStepAction.DoubleTapXY(
                            x = obj.optInt("x").coerceIn(0, 1000),
                            y = obj.optInt("y").coerceIn(0, 1000),
                            reason = reason,
                            workingMemory = wm,
                            sensitive = sensitive
                        )
                    }
                    "long_press_xy" -> {
                        if (!obj.has("x") || !obj.has("y")) null
                        else PlannedStepAction.LongPressXY(
                            x = obj.optInt("x").coerceIn(0, 1000),
                            y = obj.optInt("y").coerceIn(0, 1000),
                            durationMs = obj.optLong("duration_ms", 700L).coerceIn(500L, 2000L),
                            reason = reason,
                            workingMemory = wm,
                            sensitive = sensitive
                        )
                    }
                    "type_text", "type", "input" -> PlannedStepAction.TypeText(
                        text = obj.optString("text"),
                        submit = obj.optBoolean("submit", false),
                        reason = reason,
                        workingMemory = wm,
                        sensitive = sensitive
                    )
                    "clear_and_type" -> PlannedStepAction.ClearAndType(
                        text = obj.optString("text"),
                        submit = obj.optBoolean("submit", false),
                        reason = reason,
                        workingMemory = wm,
                        sensitive = sensitive
                    )
                    "scroll" -> {
                        val dir = when (obj.optString("direction").lowercase(Locale.ROOT)) {
                            "up" -> VesperAccessibilityService.ScrollDirection.UP
                            "left" -> VesperAccessibilityService.ScrollDirection.LEFT
                            "right" -> VesperAccessibilityService.ScrollDirection.RIGHT
                            else -> VesperAccessibilityService.ScrollDirection.DOWN
                        }
                        PlannedStepAction.Scroll(dir, reason, wm, sensitive)
                    }
                    "swipe" -> PlannedStepAction.Swipe(
                        startX = obj.optInt("start_x", 500).coerceIn(0, 1000),
                        startY = obj.optInt("start_y", 720).coerceIn(0, 1000),
                        endX = obj.optInt("end_x", 500).coerceIn(0, 1000),
                        endY = obj.optInt("end_y", 280).coerceIn(0, 1000),
                        durationMs = obj.optLong("duration_ms", 320L).coerceIn(80L, 1200L),
                        reason = reason,
                        workingMemory = wm,
                        sensitive = sensitive
                    )
                    "press_enter" -> PlannedStepAction.PressEnter(reason, wm, sensitive)
                    "hide_keyboard" -> PlannedStepAction.HideKeyboard(reason, wm, sensitive)
                    "back" -> PlannedStepAction.Back(reason, wm, sensitive)
                    "home" -> PlannedStepAction.Home(reason, wm, sensitive)
                    "recents" -> PlannedStepAction.Recents(reason, wm, sensitive)
                    "wait" -> PlannedStepAction.Wait(obj.optLong("ms", 700L).coerceIn(250L, 2500L), reason, wm, sensitive)
                    "ask_user_handover" -> PlannedStepAction.AskUserHandover(
                        message = obj.optString("message").ifBlank { reason },
                        reason = reason,
                        workingMemory = wm,
                        sensitive = sensitive
                    )
                    "done" -> PlannedStepAction.Done(
                        summary = obj.optString("summary", "Done."),
                        reason = reason,
                        workingMemory = wm,
                        sensitive = sensitive
                    )
                    "fail" -> PlannedStepAction.Fail(
                        error = obj.optString("error").ifBlank { reason.ifBlank { "Task failed." } },
                        reason = reason,
                        workingMemory = wm,
                        sensitive = sensitive
                    )
                    else -> null
                }
            } catch (_: Exception) {
                null
            }
        }

        /**
         * Parses up to 3 chained atomic actions (`{"actions":[...]}`) for verified multi-action
         * batching. Falls back to single-action parsing when `"actions"` is absent.
         */
        fun parsePlannedBatchJson(rawReply: String): List<PlannedStepAction> {
            val jsonSlice = extractBalancedJsonObject(rawReply) ?: return emptyList()
            return try {
                val root = JSONObject(jsonSlice)
                val arr = root.optJSONArray("actions")
                if (arr != null && arr.length() > 0) {
                    buildList {
                        for (i in 0 until minOf(arr.length(), MAX_BATCH_ACTIONS)) {
                            val item = arr.optJSONObject(i) ?: continue
                            parsePlannedActionJson(item.toString())?.let { add(it) }
                        }
                    }
                } else {
                    listOfNotNull(parsePlannedActionJson(jsonSlice))
                }
            } catch (_: Exception) {
                emptyList()
            }
        }

        /**
         * Anti-blind-tap batch runner helper: executes actions sequentially and immediately
         * aborts remaining actions if any step fails or triggers a sensitive/unexpected state.
         */
        suspend fun executeVerifiedBatch(
            actions: List<PlannedStepAction>,
            executeOne: suspend (PlannedStepAction) -> Boolean
        ): Int {
            var completed = 0
            for (action in actions.take(MAX_BATCH_ACTIONS)) {
                val ok = executeOne(action)
                if (!ok) break
                completed++
                if (action.sensitive || action is PlannedStepAction.AskUserHandover ||
                    action is PlannedStepAction.Done || action is PlannedStepAction.Fail
                ) {
                    break
                }
            }
            return completed
        }

        const val MAX_BATCH_ACTIONS = 3
    }
}
