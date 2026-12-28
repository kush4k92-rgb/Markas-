package com.vesper.assistant.core.phone_control

import android.content.Context
import android.media.AudioManager
import android.os.Build
import com.vesper.assistant.core.config.ExecutionMode
import java.util.Locale

data class OfflineRouteResult(
    val handled: Boolean,
    val summary: String,
    val actionName: String = "",
    val requiresConfirmation: Boolean = false,
    val needsForegroundInBg: Boolean = false,
    val targetAppQuery: String? = null
)

/**
 * Ultra-fast (<200ms) deterministic local command router.
 * Executes safe single-step commands 100% locally BEFORE any remote AI API call.
 * Strictly gated by IntentGuard so negations, questions, past-tense narration, and
 * noisy fragments are never mistakenly executed.
 */
object OfflineCommandRouter {

    @Volatile
    private var previousAppPackage: String? = null

    fun recordPreviousApp(pkg: String?) {
        if (!pkg.isNullOrBlank() && pkg != "com.vesper.assistant") {
            previousAppPackage = pkg
        }
    }

    fun getPreviousApp(): String? = previousAppPackage

    fun shouldPauseForExternalMedia(
        externalMediaPlaying: Boolean,
        isAssistantSpeaking: Boolean
    ): Boolean = externalMediaPlaying && !isAssistantSpeaking

    fun tryRoute(
        context: Context,
        rawUtterance: String,
        executionMode: ExecutionMode = ExecutionMode.FAST,
        allowExecution: Boolean = true,
        deduplicator: CommandDeduplicator? = null,
        isAssistantSpeaking: Boolean = false
    ): OfflineRouteResult? {
        val externalMediaPlaying = com.vesper.assistant.core.voice_engine.VesperVoiceForegroundService
            .isExternalMediaPlaying(context)
        if (allowExecution && shouldPauseForExternalMedia(externalMediaPlaying, isAssistantSpeaking)) {
            return null
        }
        if (IntentGuard.route(rawUtterance) != IntentRoute.SINGLE_STEP_LOCAL) return null
        val lower = SpeechNormalizer.normalizeForIntent(rawUtterance)
        if (lower.isEmpty()) return null

        // Multi-step compound commands ("open youtube and search...") go to planner/AI
        if (PhoneControlEngine.parseOpenAndAct(lower) != null) return null
        if (lower.contains(" and ") || lower.contains(" aur ") || lower.contains(" phir ") || lower.contains(" karke ")) return null

        // 1. Back / Home / Recents / Previous App ("Wapas aao")
        if (matchesPreviousApp(lower)) {
            if (!allowExecution) return OfflineRouteResult(true, "Return to previous app", "previous_app")
            val prev = previousAppPackage
            if (!prev.isNullOrBlank()) {
                val res = PhoneControlTools.openApp(context, prev)
                if (res.success) return OfflineRouteResult(true, res.message, "previous_app")
            }
            val backOk = VesperAccessibilityService.instance?.performGlobal(VesperAccessibilityService.GlobalKey.BACK) == true
            return if (backOk) OfflineRouteResult(true, "Returned to previous screen.", "back") else null
        }
        if (matchesBack(lower)) {
            if (executionMode == ExecutionMode.BG) {
                return OfflineRouteResult(true, "Back navigation needs foreground.", "back", needsForegroundInBg = true)
            }
            if (!allowExecution) return OfflineRouteResult(true, "Go back", "back")
            val ok = VesperAccessibilityService.instance?.performGlobal(VesperAccessibilityService.GlobalKey.BACK) == true
            return if (ok) OfflineRouteResult(true, "Went back.", "back") else null
        }
        if (matchesHome(lower)) {
            if (!allowExecution) return OfflineRouteResult(true, "Go home", "home")
            val ok = VesperAccessibilityService.instance?.performGlobal(VesperAccessibilityService.GlobalKey.HOME) == true
            return if (ok) OfflineRouteResult(true, "Opened Home screen.", "home") else null
        }
        if (matchesRecents(lower)) {
            if (!allowExecution) return OfflineRouteResult(true, "Open recents", "recents")
            val ok = VesperAccessibilityService.instance?.performGlobal(VesperAccessibilityService.GlobalKey.RECENTS) == true
            return if (ok) OfflineRouteResult(true, "Opened recent apps.", "recents") else null
        }

        // 2. Flashlight / Torch (BG safe)
        parseFlashlight(lower)?.let { turnOn ->
            if (!allowExecution) return OfflineRouteResult(true, if (turnOn) "Flashlight on" else "Flashlight off", "toggle_flashlight")
            val res = PhoneControlTools.toggleFlashlight(context, turnOn)
            return OfflineRouteResult(true, res.message, "toggle_flashlight")
        }

        // 3. Brightness % (BG safe)
        parseBrightnessPercent(lower)?.let { percent ->
            if (!allowExecution) return OfflineRouteResult(true, "Brightness $percent%", "set_brightness")
            val res = PhoneControlTools.setBrightness(context, percent)
            return OfflineRouteResult(true, res.message, "set_brightness")
        }

        // 4. Volume % / Mute / Max (BG safe)
        parseVolumeCommand(lower)?.let { (stream, percent) ->
            if (!allowExecution) return OfflineRouteResult(true, "Volume $percent%", "set_volume")
            val res = PhoneControlTools.setVolume(context, stream, percent)
            return OfflineRouteResult(true, res.message, "set_volume")
        }

        // 5. DND / Silent / Vibrate / Ring (BG safe)
        parseDndOrRinger(lower)?.let { mode ->
            if (!allowExecution) return OfflineRouteResult(true, "Sound mode $mode", "set_dnd_mode")
            val res = applySoundMode(context, mode)
            return OfflineRouteResult(true, res.message, "set_dnd_mode")
        }

        // 6. Media controls (BG safe)
        parseMediaAction(lower)?.let { action ->
            if (!allowExecution) return OfflineRouteResult(true, "Media ${action.name.lowercase()}", "media_control")
            val res = PhoneControlTools.mediaControl(context, action)
            return OfflineRouteResult(true, res.message, "media_control")
        }

        // 7. Timer / Alarm (BG intent-safe)
        parseTimerSeconds(lower)?.let { seconds ->
            if (!allowExecution) return OfflineRouteResult(true, "Set timer ${seconds}s", "set_timer")
            val res = PhoneControlTools.setTimer(context, seconds, "Vesper Timer")
            return OfflineRouteResult(true, res.message, "set_timer")
        }
        parseAlarmTime(lower)?.let { (hour, minute) ->
            if (!allowExecution) return OfflineRouteResult(true, "Set alarm $hour:$minute", "set_alarm")
            val res = PhoneControlTools.setAlarm(context, hour, minute, "Vesper Alarm")
            return OfflineRouteResult(true, res.message, "set_alarm")
        }

        // 8. Single-step "Open <App>" (foreground required in BG mode)
        parseOpenAppQuery(lower)?.let { appQuery ->
            if (executionMode == ExecutionMode.BG) {
                return OfflineRouteResult(
                    handled = true,
                    summary = "Opening $appQuery needs foreground.",
                    actionName = "open_app",
                    needsForegroundInBg = true,
                    targetAppQuery = appQuery
                )
            }
            if (!allowExecution) return OfflineRouteResult(true, "Open $appQuery", "open_app", targetAppQuery = appQuery)
            if (deduplicator != null &&
                deduplicator.evaluateAndAcquire(CommandDeduplicator.ACTION_OPEN_APP, appQuery) == DedupeDecision.SKIP_DUPLICATE
            ) {
                return OfflineRouteResult(true, "Already opened $appQuery.", "open_app", targetAppQuery = appQuery)
            }
            val current = VesperAccessibilityService.currentPackageName.value
            recordPreviousApp(current)
            val res = PhoneControlTools.openApp(context, appQuery)
            return if (res.success) {
                OfflineRouteResult(true, res.message, "open_app", targetAppQuery = appQuery)
            } else {
                null // Let AI handle ambiguous/non-app queries gracefully
            }
        }

        return null
    }

    private fun applySoundMode(context: Context, mode: String): ToolExecutionResult {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        return when (mode) {
            "silent" -> {
                try {
                    audio?.ringerMode = AudioManager.RINGER_MODE_SILENT
                    ToolExecutionResult(true, "Phone set to silent.")
                } catch (_: SecurityException) {
                    PhoneControlTools.setDndMode(context, "on")
                }
            }
            "vibrate" -> {
                try {
                    audio?.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                    ToolExecutionResult(true, "Phone set to vibrate.")
                } catch (_: Exception) {
                    ToolExecutionResult(false, "Unable to switch to vibrate mode.")
                }
            }
            "normal" -> {
                try {
                    audio?.ringerMode = AudioManager.RINGER_MODE_NORMAL
                    PhoneControlTools.setDndMode(context, "off")
                    ToolExecutionResult(true, "Sound mode set to normal.")
                } catch (_: Exception) {
                    ToolExecutionResult(false, "Unable to restore ring mode.")
                }
            }
            "dnd_on" -> PhoneControlTools.setDndMode(context, "on")
            "dnd_off" -> PhoneControlTools.setDndMode(context, "off")
            else -> ToolExecutionResult(false, "Unsupported sound mode.")
        }
    }

    internal fun matchesPreviousApp(lower: String): Boolean =
        Regex("""^(?:wapas\s+aao|wapas\s+jao|peeche\s+wapas|go\s+back\s+to\s+(?:previous|last)\s+app|previous\s+app|last\s+app|return\s+back)$""").matches(lower)

    internal fun matchesBack(lower: String): Boolean =
        lower in setOf("back", "go back", "peeche", "piche", "piche jao", "peeche jao", "navigate back")

    internal fun matchesHome(lower: String): Boolean =
        lower in setOf("home", "go home", "home screen", "home screen par jao", "home jao")

    internal fun matchesRecents(lower: String): Boolean =
        lower in setOf("recents", "recent apps", "open recents", "app switcher")

    internal fun parseFlashlight(lower: String): Boolean? {
        if (!Regex("""\b(flashlight|torch|flash|टॉर्च|फ्लैश)\b""").containsMatchIn(lower)) return null
        return when {
            Regex("""\b(on|enable|start|turn on|chalu|jala|jalao|jalo|खोलो|जलाओ|चालू)\b""").containsMatchIn(lower) -> true
            Regex("""\b(off|disable|stop|turn off|band|bujhao|बंद)\b""").containsMatchIn(lower) -> false
            else -> null
        }
    }

    internal fun parseBrightnessPercent(lower: String): Int? {
        if (!Regex("""\b(brightness|bright|रोशनी|ब्राइटनेस)\b""").containsMatchIn(lower)) return null
        Regex("""(\d{1,3})\s*(?:%|percent|प्रतिशत)?""").find(lower)?.groupValues?.get(1)?.toIntOrNull()?.let {
            return it.coerceIn(5, 100)
        }
        return when {
            Regex("""\b(max|full|maximum|100|zyada)\b""").containsMatchIn(lower) -> 100
            Regex("""\b(min|low|dim|minimum|kam)\b""").containsMatchIn(lower) -> 15
            Regex("""\b(medium|half|mid|normal)\b""").containsMatchIn(lower) -> 50
            else -> null
        }
    }

    internal fun parseVolumeCommand(lower: String): Pair<String, Int>? {
        if (lower == "mute") return "media" to 0
        if (lower == "unmute") return "media" to 60
        if (!Regex("""\b(volume|awaz|awaaz|sound|आवाज़|वॉल्यूम)\b""").containsMatchIn(lower)) return null
        val stream = when {
            lower.contains("alarm") -> "alarm"
            lower.contains("ring") || lower.contains("call") -> "ring"
            else -> "media"
        }
        Regex("""(\d{1,3})\s*(?:%|percent)?""").find(lower)?.groupValues?.get(1)?.toIntOrNull()?.let {
            return stream to it.coerceIn(0, 100)
        }
        return when {
            Regex("""\b(mute|zero|band|off|silent)\b""").containsMatchIn(lower) -> stream to 0
            Regex("""\b(full|max|maximum|100|tez)\b""").containsMatchIn(lower) -> stream to 100
            Regex("""\b(half|medium|mid|normal)\b""").containsMatchIn(lower) -> stream to 50
            Regex("""\b(low|kam|dheema)\b""").containsMatchIn(lower) -> stream to 25
            else -> null
        }
    }

    internal fun parseDndOrRinger(lower: String): String? = when {
        Regex("""\b(dnd|do not disturb)\b""").containsMatchIn(lower) &&
            Regex("""\b(off|disable|band|stop)\b""").containsMatchIn(lower) -> "dnd_off"
        Regex("""\b(dnd|do not disturb)\b""").containsMatchIn(lower) &&
            Regex("""\b(on|enable|chalu|lagao|start)\b""").containsMatchIn(lower) -> "dnd_on"
        Regex("""\b(silent\s+mode|phone\s+silent|make\s+(?:it\s+)?silent|silent\s+karo|silent)\b""").matches(lower) -> "silent"
        Regex("""\b(vibrate\s+mode|phone\s+vibrate|vibrate\s+karo|vibrate)\b""").matches(lower) -> "vibrate"
        Regex("""\b(ring\s+mode|normal\s+mode|unmute\s+phone|sound\s+on)\b""").matches(lower) -> "normal"
        else -> null
    }

    internal fun parseMediaAction(lower: String): MediaAction? = when {
        lower in setOf("pause", "pause music", "pause song", "gaana roko", "music band karo", "stop music") -> MediaAction.PAUSE
        lower in setOf("play", "resume", "resume music", "play music", "gaana chalao", "continue music") -> MediaAction.PLAY
        lower in setOf("next", "next song", "next track", "skip", "skip song", "agla gaana") -> MediaAction.NEXT
        lower in setOf("previous", "prev", "previous song", "previous track", "pichla gaana") -> MediaAction.PREVIOUS
        else -> null
    }

    internal fun parseTimerSeconds(lower: String): Int? {
        if (!lower.contains("timer") && !lower.contains("टाइमर")) return null
        val match = Regex("""(\d{1,3})\s*(sec|second|seconds|min|minute|minutes|hr|hour|hours|घंटे|मिनट|सेकंड)""").find(lower)
            ?: return null
        val value = match.groupValues[1].toIntOrNull() ?: return null
        val unit = match.groupValues[2]
        return when {
            unit.startsWith("hr") || unit.startsWith("hour") || unit.contains("घंटे") -> value * 3600
            unit.startsWith("min") || unit.contains("मिनट") -> value * 60
            else -> value
        }.coerceIn(1, 86400)
    }

    internal fun parseAlarmTime(lower: String): Pair<Int, Int>? {
        if (!lower.contains("alarm") && !lower.contains("अलार्म")) return null
        val match = Regex("""(\d{1,2})(?::(\d{2}))?\s*(am|pm|baje|बजे)?""").find(lower) ?: return null
        var hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: 0
        val meridiem = match.groupValues[3]
        if (meridiem == "pm" && hour in 1..11) hour += 12
        if (meridiem == "am" && hour == 12) hour = 0
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour to minute
    }

    internal fun parseOpenAppQuery(lower: String): String? {
        val prefixes = listOf(
            Regex("""^(?:please\s+)?(?:open|launch|start)\s+(.+)$"""),
            Regex("""^(.+?)\s+(?:open(?:\s+karo)?|kholo|khol\s+do|chalu\s+karo|launch\s+karo|खोलो|खोल\s+दो)$""")
        )
        for (regex in prefixes) {
            val match = regex.matchEntire(lower) ?: continue
            val candidate = match.groupValues[1]
                .replace(Regex("""\b(the|app|application|mera|meri|zara|please|pls|ऐप|karo)\b"""), "")
                .replace(Regex("""\s+"""), " ")
                .trim()
            if (candidate.length in 2..28 &&
                !candidate.contains("message") &&
                !candidate.contains("camera video") &&
                candidate !in setOf("torch", "flashlight", "flash", "wifi", "wi-fi", "hotspot", "bluetooth", "dnd", "volume", "brightness", "alarm", "timer")
            ) {
                return candidate
            }
        }
        return null
    }
}
