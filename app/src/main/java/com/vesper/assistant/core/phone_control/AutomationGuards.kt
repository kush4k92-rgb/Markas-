package com.vesper.assistant.core.phone_control

import java.util.Locale

/**
 * Pure, unit-testable deterministic completion checks and forbidden-button safety guards
 * executed BEFORE and DURING PhoneControlEngine steps to eliminate loops and self-cancels.
 */
object AutomationGuards {

    private val PURE_OPEN_ACTION_VERBS = Regex(
        """\b(search|play|watch|send|message|type|install|download|uninstall|tap|click|scroll|call|pay|buy|order|open\s+and|aur|bhejo|chalao|bajao|likho)\b""",
        RegexOption.IGNORE_CASE
    )

    private val INSTALL_GOAL_REGEX = Regex(
        """\b(install|download|get app|play store)\b""",
        RegexOption.IGNORE_CASE
    )

    private val YOUTUBE_PLAY_GOAL_REGEX = Regex(
        """\b(play|watch|listen|song|video|music|bajao|chalao|dekho|suno|search)\b""",
        RegexOption.IGNORE_CASE
    )

    private val YOUTUBE_TIMESTAMP_REGEX = Regex("""\b\d{1,2}:\d{2}\s*/\s*\d{1,2}:\d{2}\b""")

    private val ALWAYS_FORBIDDEN_BUTTONS = setOf(
        "uninstall", "delete", "report", "shop", "thanks", "share"
    )

    private val YOUTUBE_DISTRACTION_BUTTONS = setOf(
        "more", "more actions", "ask", "download", "save", "shop", "thanks", "report", "share"
    )

    /**
     * Returns true when the user's goal is strictly to open/launch [appName] with no follow-up task.
     */
    fun isPureOpenAppGoal(goal: String, appName: String): Boolean {
        val trimmed = goal.trim()
        if (trimmed.isEmpty()) return true
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.startsWith("in ${appName.trim().lowercase(Locale.ROOT)}:")) return false
        if (PURE_OPEN_ACTION_VERBS.containsMatchIn(lower)) return false
        val stripped = lower
            .replace(Regex("""^(?:please\s+)?(?:open|launch|start|switch to)\s+"""), "")
            .replace(Regex("""\s+(?:open\s+karo|kholo|khol\s+do|chalu\s+karo|app|please)$"""), "")
            .trim()
        val appLower = appName.trim().lowercase(Locale.ROOT)
        return stripped.isEmpty() || stripped == appLower ||
            appLower.contains(stripped) || stripped.contains(appLower)
    }

    /**
     * Runs BEFORE calling the LLM planner on every step.
     * Returns a terminal [PlannedStepAction.Done] or single [PlannedStepAction.TapQuery]
     * when deterministic UI evidence proves the goal is already satisfied or ready.
     */
    fun evaluateDeterministicCompletion(
        packageName: String,
        goal: String,
        nodeTexts: List<String>,
        alreadyTappedYoutubePlay: Boolean = false
    ): PlannedStepAction? {
        val pkg = packageName.trim().lowercase(Locale.ROOT)
        val combined = nodeTexts.joinToString(" \n ").lowercase(Locale.ROOT)
        val goalLower = goal.trim().lowercase(Locale.ROOT)

        // 1. Play Store Install Goal (`com.android.vending`)
        if (pkg == "com.android.vending" && (INSTALL_GOAL_REGEX.containsMatchIn(goalLower) || combined.contains("install"))) {
            val hasCancel = nodeTexts.any { it.trim().equals("cancel", ignoreCase = true) }
            val hasActiveProgress = combined.contains("%") ||
                combined.contains(" mb") ||
                combined.contains(" of ") ||
                combined.contains("pending") ||
                combined.contains("downloading") ||
                combined.contains("installing") ||
                combined.contains("verified by play protect")
            val hasCompletedInstall = nodeTexts.any { it.trim().equals("uninstall", ignoreCase = true) } &&
                nodeTexts.any { it.trim().equals("open", ignoreCase = true) }

            if ((hasCancel && hasActiveProgress) || hasCompletedInstall) {
                return PlannedStepAction.Done(
                    summary = "App download/installation started.",
                    reason = "Deterministic Play Store install guard"
                )
            }
        }

        // 2. YouTube Play Goal (`com.google.android.youtube`)
        if (pkg == "com.google.android.youtube" && YOUTUBE_PLAY_GOAL_REGEX.containsMatchIn(goalLower)) {
            val hasPauseControl = nodeTexts.any {
                val t = it.trim().lowercase(Locale.ROOT)
                t == "pause" || t == "pause video" || t.contains("pause video")
            }
            val hasPlayControl = nodeTexts.any {
                val t = it.trim().lowercase(Locale.ROOT)
                t == "play" || t == "play video" || t.contains("play video")
            }
            val hasMinimize = nodeTexts.any {
                val t = it.trim().lowercase(Locale.ROOT)
                t == "minimize" || t.contains("minimize player")
            }
            val hasTimestamp = YOUTUBE_TIMESTAMP_REGEX.containsMatchIn(combined)
            val hasPlayerEngagement = combined.contains("subscribe") && combined.contains("like")

            if (hasPauseControl || hasMinimize || hasTimestamp || hasPlayerEngagement) {
                if (hasPlayControl && !hasPauseControl && !alreadyTappedYoutubePlay) {
                    return PlannedStepAction.TapQuery(
                        query = "Play video",
                        reason = "Deterministic YouTube resume play"
                    )
                }
                return PlannedStepAction.Done(
                    summary = "Video is now playing.",
                    reason = "Deterministic YouTube playback guard"
                )
            }
        }

        return null
    }

    /**
     * Blocks tapping dangerous/distracting buttons (`Cancel` during active downloads, `Uninstall`,
     * `Delete`, `Report`, `Shop`, `Thanks`, `Share`, or YouTube distraction controls) unless
     * explicitly requested in [goal].
     * Strictly checks short own-node labels (<= 20 chars) so bubbled descendant strings on video cards
     * never trigger false positives.
     */
    fun checkForbiddenButton(
        targetLabel: String,
        packageName: String,
        goal: String,
        screenTexts: List<String> = emptyList()
    ): String? {
        val raw = targetLabel.trim()
        // Ignore bubbled descendant text summaries (>20 chars or bullet-separated composites)
        if (raw.isEmpty() || raw.length > 20 || raw.contains(" • ")) return null
        val label = raw.lowercase(Locale.ROOT)
        val goalLower = goal.trim().lowercase(Locale.ROOT)
        val pkg = packageName.trim().lowercase(Locale.ROOT)
        val combinedScreen = screenTexts.joinToString(" ").lowercase(Locale.ROOT)

        // Never tap "Cancel" during an active Play Store / system download unless user asked to cancel
        if (label == "cancel" || label.startsWith("cancel ")) {
            val userAskedCancel = Regex("""\b(cancel|stop|abort|pause)\b""").containsMatchIn(goalLower)
            val isDownloadActive = pkg == "com.android.vending" ||
                combinedScreen.contains("downloading") ||
                combinedScreen.contains("installing") ||
                combinedScreen.contains("pending") ||
                combinedScreen.contains("%")
            if (isDownloadActive && !userAskedCancel) {
                return "Blocked tapping Cancel during active download."
            }
        }

        for (forbidden in ALWAYS_FORBIDDEN_BUTTONS) {
            val matchesLabel = label == forbidden || Regex("""\b$forbidden\b""").containsMatchIn(label)
            if (matchesLabel && !Regex("""\b$forbidden\b""").containsMatchIn(goalLower)) {
                return "Blocked unrequested button \"$targetLabel\"."
            }
        }

        if (pkg == "com.google.android.youtube") {
            for (ytForbidden in YOUTUBE_DISTRACTION_BUTTONS) {
                val matchesLabel = label == ytForbidden || Regex("""\b$ytForbidden\b""").containsMatchIn(label)
                if (matchesLabel && !Regex("""\b$ytForbidden\b""").containsMatchIn(goalLower)) {
                    return "Blocked YouTube distraction button \"$targetLabel\"."
                }
            }
        }

        return null
    }
}
