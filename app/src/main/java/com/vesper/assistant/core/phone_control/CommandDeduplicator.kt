package com.vesper.assistant.core.phone_control

import java.util.Locale

enum class DedupeDecision {
    /** Safe to execute normally. */
    ALLOW,
    /** Exact duplicate executed within the 6s window — skip re-execution and return already_completed. */
    SKIP_DUPLICATE,
    /**
     * A local single-step `open_app` already ran for this target app, and now a richer
     * `automate_app_task` arrived within 6s. NEVER block — upgrade the lock to multi-step!
     */
    UPGRADE_TO_MULTI_STEP
}

enum class LockStatus {
    IN_FLIGHT,
    SUCCEEDED,
    FAILED,
    CANCELLED
}

/**
 * Upgradeable deduplication lock preventing repeat-execution loops between
 * OfflineCommandRouter and live AI toolCalls without ever dropping multi-step goals
 * or locking out retries after failures/cancellations.
 */
class CommandDeduplicator(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private data class LockEntry(
        val actionType: String,
        val targetApp: String,
        val normalizedGoal: String,
        val timestampMs: Long,
        val status: LockStatus = LockStatus.IN_FLIGHT
    )

    private val lock = Any()
    private val recent = ArrayList<LockEntry>()

    /**
     * Evaluates whether an incoming action should execute, skip as duplicate, or upgrade
     * an existing local `open_app` lock into a richer multi-step task.
     */
    fun evaluateAndAcquire(
        actionType: String,
        targetApp: String,
        goal: String = ""
    ): DedupeDecision {
        val normAction = normalizeAction(actionType)
        val normApp = normalizeTarget(targetApp)
        val normGoal = normalizeGoal(goal)
        val now = clockMs()

        synchronized(lock) {
            purgeExpiredLocked(now)

            // 1. Exact duplicate match within window ONLY when IN_FLIGHT or SUCCEEDED
            val exactDup = recent.any { entry ->
                (entry.status == LockStatus.IN_FLIGHT || entry.status == LockStatus.SUCCEEDED) &&
                    entry.actionType == normAction &&
                    entry.targetApp == normApp &&
                    entry.normalizedGoal == normGoal
            }
            if (exactDup) return DedupeDecision.SKIP_DUPLICATE

            // 2. Critical Multi-Step Lock Upgrade Rule:
            // If `open_app("youtube")` ran locally and `automate_app_task("youtube", "play lo-fi")`
            // arrives within window, upgrade the lock instead of blocking it.
            if (normAction == ACTION_MULTI_STEP && normApp.isNotEmpty()) {
                val existingOpenIdx = recent.indexOfFirst { entry ->
                    entry.actionType == ACTION_OPEN_APP && entry.targetApp == normApp &&
                        (entry.status == LockStatus.IN_FLIGHT || entry.status == LockStatus.SUCCEEDED)
                }
                if (existingOpenIdx != -1) {
                    recent[existingOpenIdx] = LockEntry(
                        actionType = ACTION_MULTI_STEP,
                        targetApp = normApp,
                        normalizedGoal = normGoal,
                        timestampMs = now,
                        status = LockStatus.IN_FLIGHT
                    )
                    return DedupeDecision.UPGRADE_TO_MULTI_STEP
                }
            }

            recent.add(
                LockEntry(
                    actionType = normAction,
                    targetApp = normApp,
                    normalizedGoal = normGoal,
                    timestampMs = now,
                    status = LockStatus.IN_FLIGHT
                )
            )
            return DedupeDecision.ALLOW
        }
    }

    /**
     * Records a completed local execution (e.g., from OfflineCommandRouter) without blocking.
     */
    fun recordExecution(
        actionType: String,
        targetApp: String,
        goal: String = "",
        status: LockStatus = LockStatus.SUCCEEDED
    ) {
        if (status == LockStatus.FAILED || status == LockStatus.CANCELLED) {
            releaseLock(actionType, targetApp, goal)
            return
        }
        val normAction = normalizeAction(actionType)
        val normApp = normalizeTarget(targetApp)
        val normGoal = normalizeGoal(goal)
        val now = clockMs()
        synchronized(lock) {
            purgeExpiredLocked(now)
            recent.removeAll {
                it.actionType == normAction && it.targetApp == normApp && it.normalizedGoal == normGoal
            }
            recent.add(LockEntry(normAction, normApp, normGoal, now, status))
        }
    }

    /**
     * Updates the outcome of a previously acquired lock. FAILED or CANCELLED entries are
     * removed immediately so the user can retry without waiting for the dedupe window.
     */
    fun markOutcome(
        actionType: String,
        targetApp: String,
        goal: String = "",
        status: LockStatus
    ) {
        if (status == LockStatus.FAILED || status == LockStatus.CANCELLED) {
            releaseLock(actionType, targetApp, goal)
            return
        }
        val normAction = normalizeAction(actionType)
        val normApp = normalizeTarget(targetApp)
        val normGoal = normalizeGoal(goal)
        val now = clockMs()
        synchronized(lock) {
            purgeExpiredLocked(now)
            val idx = recent.indexOfLast {
                it.actionType == normAction && it.targetApp == normApp && it.normalizedGoal == normGoal
            }
            if (idx != -1) {
                recent[idx] = recent[idx].copy(timestampMs = now, status = status)
            } else {
                recent.add(LockEntry(normAction, normApp, normGoal, now, status))
            }
        }
    }

    fun releaseLock(actionType: String, targetApp: String, goal: String = "") {
        val normAction = normalizeAction(actionType)
        val normApp = normalizeTarget(targetApp)
        val normGoal = normalizeGoal(goal)
        synchronized(lock) {
            recent.removeAll {
                it.actionType == normAction && it.targetApp == normApp && it.normalizedGoal == normGoal
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            recent.clear()
        }
    }

    private fun purgeExpiredLocked(nowMs: Long) {
        recent.removeAll {
            it.status == LockStatus.FAILED ||
                it.status == LockStatus.CANCELLED ||
                nowMs - it.timestampMs > windowMs
        }
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 8_000L
        const val ACTION_OPEN_APP = "open_app"
        const val ACTION_MULTI_STEP = "automate_app_task"

        fun normalizeAction(action: String): String =
            action.trim().lowercase(Locale.US)

        fun normalizeTarget(target: String): String =
            SpeechNormalizer.normalizeAppAlias(target)
                .replace(Regex("""\bapp\b"""), "")
                .replace(Regex("""\s+"""), " ")
                .trim()

        fun normalizeGoal(goal: String): String =
            SpeechNormalizer.normalizeForIntent(goal)

        /**
         * Returns true if the resolved target package is already in the foreground so
         * an upgraded multi-step task skips redundant relaunch.
         */
        fun isTargetAlreadyForeground(currentPackage: String?, resolvedPackage: String?): Boolean {
            if (currentPackage.isNullOrBlank() || resolvedPackage.isNullOrBlank()) return false
            return currentPackage.equals(resolvedPackage, ignoreCase = true)
        }
    }
}
