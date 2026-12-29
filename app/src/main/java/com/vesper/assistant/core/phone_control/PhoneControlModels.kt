package com.vesper.assistant.core.phone_control

import org.json.JSONArray
import org.json.JSONObject

enum class AutomationState {
    IDLE,
    RUNNING,
    AWAITING_CONFIRMATION,
    AWAITING_DISAMBIGUATION,
    PAUSED_HANDOVER,
    CANCELLING
}

enum class PendingTaskType {
    CALL,
    SMS,
    WHATSAPP_CHAT
}

data class ContactCandidate(
    val displayName: String,
    val number: String,
    val maskedLast4: String = maskLast4(number)
) {
    companion object {
        fun maskLast4(number: String): String {
            val digits = number.filter { it.isDigit() }
            return if (digits.length >= 4) "••••${digits.takeLast(4)}" else number
        }
    }
}

data class PendingTaskState(
    val id: String = System.currentTimeMillis().toString(),
    val taskType: PendingTaskType,
    val query: String,
    val messageBody: String = "",
    val speakerOn: Boolean = false,
    val candidates: List<ContactCandidate>,
    val createdAtMs: Long = System.currentTimeMillis(),
    val ttlMs: Long = DEFAULT_TTL_MS
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs - createdAtMs > ttlMs

    companion object {
        const val DEFAULT_TTL_MS = 60_000L
    }
}

data class DiagnosticTraceEntry(
    val timestampMs: Long = System.currentTimeMillis(),
    val step: Int,
    val action: String,
    val detail: String,
    val success: Boolean
)

data class DiagnosticsSnapshot(
    val accessibilityConnected: Boolean = false,
    val overlayActive: Boolean = false,
    val notificationsConnected: Boolean = false,
    val state: AutomationState = AutomationState.IDLE,
    val lastError: String? = null,
    val lastTrace: List<DiagnosticTraceEntry> = emptyList()
)

data class HandoverRequest(
    val id: Long = System.currentTimeMillis(),
    val title: String,
    val detail: String,
    val isSecureScreen: Boolean = false
)

enum class MediaAction {
    PLAY,
    PAUSE,
    PLAY_PAUSE,
    NEXT,
    PREVIOUS
}

data class ToolCallRequest(
    val callId: String,
    val name: String,
    val argumentsJson: String
)

data class ToolCallResult(
    val callId: String,
    val name: String,
    val success: Boolean,
    val resultText: String,
    val needsPermissionsShortcut: Boolean = false,
    val verified: Boolean = success
)

/**
 * Single source of truth for VESPER's live Android device & app control tool schemas.
 * Generates native declarations for Gemini Live/Chat, OpenAI Realtime/Chat, Anthropic Claude,
 * and compact JSON fallback documentation for third-party REST models.
 */
object VesperToolRegistry {

    private data class ToolParam(
        val name: String,
        val type: String,
        val description: String,
        val enumValues: List<String> = emptyList(),
        val required: Boolean = false
    )

    private data class ToolSpec(
        val name: String,
        val description: String,
        val params: List<ToolParam>
    )

    private val tools: List<ToolSpec> = listOf(
        ToolSpec(
            name = "open_app",
            description = "Open any installed Android app by name (English, Hindi, or Hinglish alias). Use for simple open requests like 'YouTube kholo'.",
            params = listOf(
                ToolParam("app_name", "string", "App name or alias, e.g. YouTube, Play Store, WhatsApp, Settings", required = true)
            )
        ),
        ToolSpec(
            name = "automate_app_task",
            description = "Run a multi-step autonomous task inside an app (or across apps), such as searching/playing a video, sending a message, or navigating UI screens.",
            params = listOf(
                ToolParam("app_name", "string", "Starting app name, e.g. YouTube, WhatsApp, Chrome", required = true),
                ToolParam("full_goal", "string", "Complete user goal to accomplish inside the app", required = true)
            )
        ),
        ToolSpec(
            name = "make_call",
            description = "Place a phone call to a contact name or phone number (always shows safety confirmation first).",
            params = listOf(
                ToolParam("contact_or_number", "string", "Contact name or phone number", required = true),
                ToolParam("speaker_on", "boolean", "Enable speakerphone after placing the call", required = false)
            )
        ),
        ToolSpec(
            name = "send_sms",
            description = "Send an SMS text message to a contact name or number (always shows safety confirmation first).",
            params = listOf(
                ToolParam("contact_or_number", "string", "Recipient name or number", required = true),
                ToolParam("message", "string", "Exact SMS message body", required = true)
            )
        ),
        ToolSpec(
            name = "open_whatsapp_chat",
            description = "Jump directly to a WhatsApp chat for a contact or number, optionally prefilling text (never auto-sends without confirmation).",
            params = listOf(
                ToolParam("contact_or_number", "string", "Contact name or phone number", required = true),
                ToolParam("prefill_text", "string", "Optional message text to prefill", required = false)
            )
        ),
        ToolSpec(
            name = "set_brightness",
            description = "Set screen brightness percentage (5 to 100).",
            params = listOf(
                ToolParam("percent", "integer", "Target brightness percentage 5-100", required = true)
            )
        ),
        ToolSpec(
            name = "toggle_auto_rotate",
            description = "Enable or disable screen auto-rotation.",
            params = listOf(
                ToolParam("enabled", "boolean", "True to turn auto-rotate on, false to turn it off", required = true)
            )
        ),
        ToolSpec(
            name = "set_volume",
            description = "Set device volume for a specific stream.",
            params = listOf(
                ToolParam("stream", "string", "Audio stream name", enumValues = listOf("media", "ring", "alarm", "call", "notification"), required = true),
                ToolParam("percent", "integer", "Target volume percentage 0-100", required = true)
            )
        ),
        ToolSpec(
            name = "media_control",
            description = "Control active media playback across apps (YouTube, Spotify, music players).",
            params = listOf(
                ToolParam("action", "string", "Playback command", enumValues = listOf("play", "pause", "play_pause", "next", "previous"), required = true)
            )
        ),
        ToolSpec(
            name = "toggle_flashlight",
            description = "Turn the device camera flashlight/torch on or off.",
            params = listOf(
                ToolParam("enabled", "boolean", "True for ON, false for OFF", required = true)
            )
        ),
        ToolSpec(
            name = "set_dnd_mode",
            description = "Switch phone sound or Do Not Disturb mode.",
            params = listOf(
                ToolParam("mode", "string", "Sound mode", enumValues = listOf("silent", "vibrate", "normal", "dnd"), required = true)
            )
        ),
        ToolSpec(
            name = "set_alarm",
            description = "Set an alarm on the device clock app.",
            params = listOf(
                ToolParam("hour", "integer", "Hour in 24-hour format (0-23)", required = true),
                ToolParam("minute", "integer", "Minute (0-59)", required = true),
                ToolParam("label", "string", "Optional alarm label", required = false)
            )
        ),
        ToolSpec(
            name = "set_timer",
            description = "Start a countdown timer on the device clock app.",
            params = listOf(
                ToolParam("seconds", "integer", "Timer duration in seconds", required = true),
                ToolParam("label", "string", "Optional timer label", required = false)
            )
        ),
        ToolSpec(
            name = "toggle_connectivity",
            description = "Toggle or open settings panel for Wi-Fi, mobile data, hotspot, bluetooth, or location.",
            params = listOf(
                ToolParam("target", "string", "Connectivity radio/setting", enumValues = listOf("wifi", "mobile_data", "hotspot", "bluetooth", "location"), required = true),
                ToolParam("enabled", "boolean", "Desired state (omit to toggle)", required = false)
            )
        ),
        ToolSpec(
            name = "read_notifications",
            description = "Read active notifications on the phone, optionally filtered by app or sender.",
            params = listOf(
                ToolParam("app_filter", "string", "Optional app or sender filter", required = false)
            )
        ),
        ToolSpec(
            name = "dismiss_notification",
            description = "Dismiss a specific active notification by its ID.",
            params = listOf(
                ToolParam("id", "string", "Notification ID from read_notifications", required = true)
            )
        ),
        ToolSpec(
            name = "reply_notification",
            description = "Reply directly to an active notification (always shows safety confirmation first).",
            params = listOf(
                ToolParam("id", "string", "Notification ID from read_notifications", required = true),
                ToolParam("text", "string", "Reply text", required = true)
            )
        ),
        ToolSpec(
            name = "stop_automation",
            description = "Immediately cancel/stop any running phone or app automation task.",
            params = emptyList()
        ),
        ToolSpec(
            name = "read_current_screen",
            description = "Read-only extraction of visible text on the current screen (WhatsApp, Gmail, Chrome, PDFs, popups) without modifying anything.",
            params = listOf(
                ToolParam("include_screenshot", "boolean", "Attach throttled screenshot for visual/chart questions", required = false)
            )
        ),
        ToolSpec(
            name = "capture_photo",
            description = "Open Camera on the requested lens (front or back) and optionally tap the shutter to capture a photo.",
            params = listOf(
                ToolParam("lens", "string", "Camera lens to use", enumValues = listOf("front", "back"), required = false),
                ToolParam("auto_shutter", "boolean", "True to press shutter automatically and verify capture", required = false)
            )
        ),
        ToolSpec(
            name = "switch_camera_lens",
            description = "Switch camera lens between front/selfie and back/rear.",
            params = listOf(
                ToolParam("lens", "string", "Target camera lens", enumValues = listOf("front", "back"), required = true)
            )
        ),
        ToolSpec(
            name = "search_gallery_photos",
            description = "Search real device gallery photos by recency, folder, or keyword (latest, aaj ki photo, screenshot, WhatsApp photos).",
            params = listOf(
                ToolParam("query", "string", "Search query such as latest, today, screenshot, whatsapp, or filename", required = true),
                ToolParam("limit", "integer", "Max number of results (1-20)", required = false)
            )
        ),
        ToolSpec(
            name = "select_and_share_photo",
            description = "Select a matching gallery photo and share it to a target app (always asks Allow/Cancel confirmation first).",
            params = listOf(
                ToolParam("query", "string", "Photo query like latest photo or screenshot", required = true),
                ToolParam("target_app", "string", "Optional target app like WhatsApp, Gmail, Telegram", required = false),
                ToolParam("recipient", "string", "Optional recipient name", required = false)
            )
        ),
        ToolSpec(
            name = "open_photo_for_editing",
            description = "Open a gallery photo in the device photo editor app.",
            params = listOf(
                ToolParam("query", "string", "Photo query like latest photo or screenshot", required = true)
            )
        )
    )

    val toolNames: Set<String> = tools.map { it.name }.toSet()

    /** Gemini Live & Gemini REST `tools: [{ functionDeclarations: [...] }]` */
    fun toGeminiToolsArray(): JSONArray {
        val declarations = JSONArray()
        tools.forEach { spec ->
            val decl = JSONObject()
                .put("name", spec.name)
                .put("description", spec.description)
            if (spec.params.isNotEmpty()) {
                val properties = JSONObject()
                val required = JSONArray()
                spec.params.forEach { p ->
                    val schema = JSONObject()
                        .put("type", p.type.uppercase())
                        .put("description", p.description)
                    if (p.enumValues.isNotEmpty()) {
                        val arr = JSONArray()
                        p.enumValues.forEach { arr.put(it) }
                        schema.put("enum", arr)
                    }
                    properties.put(p.name, schema)
                    if (p.required) required.put(p.name)
                }
                val parameters = JSONObject()
                    .put("type", "OBJECT")
                    .put("properties", properties)
                if (required.length() > 0) parameters.put("required", required)
                decl.put("parameters", parameters)
            }
            declarations.put(decl)
        }
        return JSONArray().put(JSONObject().put("functionDeclarations", declarations))
    }

    private val FORBIDDEN_GEMINI_SCHEMA_KEYS = setOf(
        "default", "additionalProperties", "\$schema", "nullable", "anyOf", "oneOf", "allOf"
    )

    /**
     * Audits a Gemini functionDeclarations JSONArray recursively and returns any forbidden keys found.
     */
    fun findForbiddenGeminiSchemaKeys(toolsArray: JSONArray): List<String> {
        val found = mutableListOf<String>()
        fun walk(node: Any?) {
            when (node) {
                is JSONObject -> {
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k in FORBIDDEN_GEMINI_SCHEMA_KEYS) found.add(k)
                        walk(node.opt(k))
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        walk(node.opt(i))
                    }
                }
            }
        }
        walk(toolsArray)
        return found.distinct()
    }

    /** OpenAI Chat Completions `tools: [{ type: "function", function: {...} }]` */
    fun toOpenAiChatToolsArray(): JSONArray {
        val arr = JSONArray()
        tools.forEach { spec ->
            val fn = JSONObject()
                .put("name", spec.name)
                .put("description", spec.description)
                .put("parameters", buildJsonSchemaObject(spec))
            arr.put(JSONObject().put("type", "function").put("function", fn))
        }
        return arr
    }

    /** OpenAI Realtime `session.tools: [{ type: "function", name, description, parameters }]` */
    fun toOpenAiRealtimeToolsArray(): JSONArray {
        val arr = JSONArray()
        tools.forEach { spec ->
            arr.put(
                JSONObject()
                    .put("type", "function")
                    .put("name", spec.name)
                    .put("description", spec.description)
                    .put("parameters", buildJsonSchemaObject(spec))
            )
        }
        return arr
    }

    /** Anthropic Messages `tools: [{ name, description, input_schema }]` */
    fun toAnthropicToolsArray(): JSONArray {
        val arr = JSONArray()
        tools.forEach { spec ->
            arr.put(
                JSONObject()
                    .put("name", spec.name)
                    .put("description", spec.description)
                    .put("input_schema", buildJsonSchemaObject(spec))
            )
        }
        return arr
    }

    /** Compact prompt instruction for third-party REST models lacking native tool calls. */
    fun toCompactPromptFallback(): String = buildString {
        appendLine("JSON TOOL FALLBACK:")
        appendLine("If the user clearly asks to perform a device/app action and native tool calling is unavailable, reply with ONLY ONE JSON object:")
        appendLine("""{"vesper_tool":"<tool_name>","arguments":{...}}""")
        append("Available tools: ")
        append(tools.joinToString(", ") { it.name })
    }

    private fun buildJsonSchemaObject(spec: ToolSpec): JSONObject {
        val properties = JSONObject()
        val required = JSONArray()
        spec.params.forEach { p ->
            val schema = JSONObject()
                .put("type", p.type)
                .put("description", p.description)
            if (p.enumValues.isNotEmpty()) {
                val arr = JSONArray()
                p.enumValues.forEach { arr.put(it) }
                schema.put("enum", arr)
            }
            properties.put(p.name, schema)
            if (p.required) required.put(p.name)
        }
        val root = JSONObject()
            .put("type", "object")
            .put("properties", properties)
        if (required.length() > 0) root.put("required", required)
        return root
    }
}
