package com.vesper.assistant.core.phone_control

import java.util.Locale

enum class IntentClassification {
    ACTIONABLE,
    EMERGENCY_STOP,
    NEGATED,
    QUESTION,
    PAST_TENSE,
    FRAGMENT
}

/**
 * Granular routing classification required for single-step local fast-path vs
 * multi-step automation vs screen Q&A vs normal conversation.
 */
enum class IntentRoute {
    NON_ACTION,
    SINGLE_STEP_LOCAL,
    MULTI_STEP_APP_TASK,
    SCREEN_QUERY,
    EMERGENCY_STOP
}

/**
 * Guards all local fast-intent phone/app control shortcuts against false triggers:
 * - Runs SpeechNormalizer first so Devanagari & Hinglish map to canonical tokens.
 * - Hard blocks negations ("mat kholna", "don't open", "band mat karo").
 * - Hard blocks capability questions ("kya tum YouTube chala sakte ho?", "can you open WhatsApp?").
 * - Hard blocks past-tense narration ("maine kal Play Store khola tha").
 * - Hard blocks 1-word background noise unless explicitly allowlisted.
 * - Accurately splits SINGLE_STEP_LOCAL vs MULTI_STEP_APP_TASK vs SCREEN_QUERY.
 */
object IntentGuard {

    private val EMERGENCY_STOP_EXACT = setOf(
        "stop", "cancel", "abort", "ruko", "ruk", "ruk jao", "rukjao",
        "band karo", "band kr", "bas karo", "bas", "chhodo", "rehne do",
        "stop it", "stop task", "cancel task", "stop automation", "stop control"
    )

    private val EMERGENCY_STOP_PHRASES = listOf(
        Regex("""\b(ruk\s*jao|band\s+karo|bas\s+karo|stop\s+(?:the\s+)?(?:task|action|automation|control|it|now)|cancel\s+(?:the\s+)?(?:task|action|automation|it))\b""")
    )

    private val NEGATION_PATTERNS = listOf(
        Regex("""\bdon['’]?t\b"""),
        Regex("""\bdont\b"""),
        Regex("""\bdo\s+not\b"""),
        Regex("""\bnever\b"""),
        Regex("""\bmat\s+(?:khol\w*|open\w*|kar\w*|bhej\w*|message\w*|call\w*|chala\w*|baja\w*|band\s+kar\w*|on\s+kar\w*|off\s+kar\w*|delete\w*|laga\w*)\b"""),
        Regex("""\bband\s+mat\s+kar\w*\b"""),
        Regex("""\bnahi\s+(?:khol\w*|open\w*|kar\w*|bhej\w*|chahiye|chala\w*|baja\w*)\b"""),
        Regex("""\bnahin\s+(?:khol\w*|open\w*|kar\w*|bhej\w*|chahiye)\b"""),
        Regex("""\bno\s+need\s+to\b"""),
        Regex("""\bplease\s+dont\b"""),
        Regex("""\bnot\s+now\b""")
    )

    private val QUESTION_PATTERNS = listOf(
        Regex("""\bkya\s+(?:tum|aap|vesper|tu)\b"""),
        Regex("""\b(?:can|could|would|will|do)\s+you\b"""),
        Regex("""\bare\s+you\s+able\b"""),
        Regex("""\bdo\s+you\s+know\s+how\b"""),
        Regex("""\bhow\s+(?:do\s+i|to|can\s+i)\b"""),
        Regex("""\b(?:chala|khol|bhej|kar|bajaa?|open|play|message|call)\s+sakt[aei]\s+ho\b"""),
        Regex("""\bsakt[aei]\s+ho\s*(?:\?|$)"""),
        Regex("""\bis\s+it\s+possible\b"""),
        Regex("""\bwhat\s+(?:is|are|does|do)\b"""),
        Regex("""\bwhy\s+(?:is|are|did|does)\b""")
    )

    private val PAST_TENSE_PATTERNS = listOf(
        Regex("""\bmaine\s+kal\b"""),
        Regex("""\bi\s+(?:already\s+)?(?:opened|called|sent|texted|turned|switched|set|deleted|checked|launched)\b"""),
        Regex("""\b(?:yesterday|last\s+night|earlier\s+today|pichle\s+din|kal\s+raat)\b"""),
        Regex("""\b(?:khola|bheja|kiya|chalaya|bajaya|lagaya|band\s+kiya)\s+tha\b"""),
        Regex("""\b(?:kholi|bheji|ki|chalayi)\s+thi\b"""),
        Regex("""\bwas\s+(?:opening|calling|sending|turning)\b""")
    )

    private val SCREEN_QUERY_PATTERNS = listOf(
        Regex("""\b(?:read|describe|summarize|explain|check)\s+(?:the\s+|my\s+|this\s+)?screen\b"""),
        Regex("""\bwhat(?:s|\s+is)\s+on\s+(?:the\s+|my\s+)?screen\b"""),
        Regex("""\bscreen\s+(?:par|pe)\s+kya\s+(?:hai|likha)\b"""),
        Regex("""\b(?:read|show|check)\s+(?:my\s+)?notifications?\b"""),
        Regex("""\bnotifications?\s+(?:padho|batao|check)\b""")
    )

    private val MULTI_STEP_PATTERNS = listOf(
        Regex("""\bopen\s+karke\b"""),
        Regex("""\b(?:aur|and|then|phir|karke)\b"""),
        Regex("""\b(?:message|send|text|bhejo|type|search|dhundo|order|book|scroll|click|tap|reply)\b"""),
        Regex("""\b(?:play|bajao)\s+\w+.*?\b(?:song|music|video|lo-?fi|lofi|playlist|on|youtube|spotify)\b"""),
        Regex("""\bopen\s+[a-z0-9 ]+\s+to\s+\w+""")
    )

    private val SINGLE_WORD_ACTION_ALLOWLIST = setOf(
        "mute", "unmute", "pause", "play", "next", "previous", "back", "home",
        "flashlight", "torch", "wifi", "wi-fi", "hotspot", "bluetooth", "silent", "vibrate", "dnd"
    )

    private val POTENTIAL_TOOL_KEYWORDS = Regex(
        """\b(open|launch|start|close|stop|torch|flashlight|volume|brightness|wifi|bluetooth|hotspot|mobile data|dnd|silent|vibrate|alarm|timer|call|sms|text|message|whatsapp|youtube|play store|instagram|chrome|settings|swiggy|zomato|gallery|camera|maps|spotify|notification|notifications|screen|back|home|recents|pause|resume|next|previous|skip|rotate|mute|unmute|search|play|aur|karke|scroll|tap|click)\b"""
    )

    fun isEmergencyStop(raw: String): Boolean {
        val normalized = normalize(raw)
        if (normalized.isEmpty()) return false
        if (normalized in EMERGENCY_STOP_EXACT) return true
        return EMERGENCY_STOP_PHRASES.any { it.containsMatchIn(normalized) }
    }

    fun classify(raw: String): IntentClassification {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return IntentClassification.FRAGMENT

        val normalized = normalize(trimmed)
        if (isEmergencyStop(normalized)) return IntentClassification.EMERGENCY_STOP

        // Negation MUST always win before question/action checks
        if (NEGATION_PATTERNS.any { it.containsMatchIn(normalized) }) {
            return IntentClassification.NEGATED
        }

        // Capability or meta questions
        if (QUESTION_PATTERNS.any { it.containsMatchIn(normalized) }) {
            return IntentClassification.QUESTION
        }
        if (trimmed.endsWith("?") && Regex("""\b(can|could|kya|how|what|why|when|where|possible|sakte|sakti)\b""").containsMatchIn(normalized)) {
            return IntentClassification.QUESTION
        }

        // Past-tense narration
        if (PAST_TENSE_PATTERNS.any { it.containsMatchIn(normalized) }) {
            return IntentClassification.PAST_TENSE
        }

        // Drop noisy 1-word fragments (unless exact allowlisted control keyword)
        val tokens = normalized.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.size == 1 && tokens[0] !in SINGLE_WORD_ACTION_ALLOWLIST) {
            return IntentClassification.FRAGMENT
        }

        return IntentClassification.ACTIONABLE
    }

    /**
     * Granular intent router separating non-action chatter, screen Q&A,
     * single-step local fast-path commands, multi-step app tasks, and emergency stops.
     */
    fun route(raw: String): IntentRoute {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return IntentRoute.NON_ACTION
        val normalized = normalize(trimmed)
        if (normalized.isEmpty()) return IntentRoute.NON_ACTION

        if (isEmergencyStop(normalized)) return IntentRoute.EMERGENCY_STOP

        // Screen Q&A ("what's on my screen?", "read notifications") is allowed even if phrased as a question
        if (SCREEN_QUERY_PATTERNS.any { it.containsMatchIn(normalized) } &&
            NEGATION_PATTERNS.none { it.containsMatchIn(normalized) }
        ) {
            return IntentRoute.SCREEN_QUERY
        }

        if (classify(raw) != IntentClassification.ACTIONABLE) {
            return IntentRoute.NON_ACTION
        }

        // Explicit single-step media/system keywords without multi-step chaining
        val tokens = normalized.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.size == 1 && tokens[0] in SINGLE_WORD_ACTION_ALLOWLIST) {
            return IntentRoute.SINGLE_STEP_LOCAL
        }

        // Compound / in-app task detection ("YouTube open karo aur lo-fi song bajao", "WhatsApp open karke Vinay ko hello bhejo")
        if (PhoneControlEngine.parseOpenAndAct(normalized) != null) {
            return IntentRoute.MULTI_STEP_APP_TASK
        }
        val hasOpen = Regex("""\bopen\b""").containsMatchIn(normalized)
        val hasCompoundOrInApp = MULTI_STEP_PATTERNS.any { it.containsMatchIn(normalized) }
        if (hasCompoundOrInApp && (hasOpen || tokens.size >= 3)) {
            return IntentRoute.MULTI_STEP_APP_TASK
        }
        if (Regex("""\b(message|call)\b""").containsMatchIn(normalized) && tokens.size >= 2) {
            return IntentRoute.MULTI_STEP_APP_TASK
        }

        // Check deterministic single-step local controls
        if (isSingleStepLocalCandidate(normalized)) {
            return IntentRoute.SINGLE_STEP_LOCAL
        }

        return IntentRoute.NON_ACTION
    }

    /**
     * Used by ChatEngine/VesperViewModel to skip attaching heavy device-control tool schemas
     * during normal Q&A so SSE streaming starts 2x-3x faster.
     */
    fun mightRequireTools(raw: String): Boolean {
        val routed = route(raw)
        if (routed != IntentRoute.NON_ACTION) return true
        val normalized = normalize(raw)
        if (NEGATION_PATTERNS.any { it.containsMatchIn(normalized) }) return false
        if (PAST_TENSE_PATTERNS.any { it.containsMatchIn(normalized) }) return false
        return POTENTIAL_TOOL_KEYWORDS.containsMatchIn(normalized)
    }

    fun isSafeToExecuteShortcut(raw: String): Boolean =
        classify(raw) == IntentClassification.ACTIONABLE

    private fun isSingleStepLocalCandidate(normalized: String): Boolean {
        if (OfflineCommandRouter.matchesPreviousApp(normalized) ||
            OfflineCommandRouter.matchesBack(normalized) ||
            OfflineCommandRouter.matchesHome(normalized) ||
            OfflineCommandRouter.matchesRecents(normalized) ||
            OfflineCommandRouter.parseFlashlight(normalized) != null ||
            OfflineCommandRouter.parseBrightnessPercent(normalized) != null ||
            OfflineCommandRouter.parseVolumeCommand(normalized) != null ||
            OfflineCommandRouter.parseDndOrRinger(normalized) != null ||
            OfflineCommandRouter.parseMediaAction(normalized) != null ||
            OfflineCommandRouter.parseTimerSeconds(normalized) != null ||
            OfflineCommandRouter.parseAlarmTime(normalized) != null ||
            OfflineCommandRouter.parseOpenAppQuery(normalized) != null ||
            PhoneControlEngine.parseConnectivityCommand(normalized) != null
        ) {
            return true
        }
        return false
    }

    private fun normalize(raw: String): String {
        val normalized = SpeechNormalizer.normalizeForIntent(raw)
        return normalized.ifEmpty {
            raw.trim()
                .lowercase(Locale.US)
                .replace("'", "")
                .replace("’", "")
                .replace(Regex("""[.!,;:"()\[\]{}]+"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
        }
    }
}
