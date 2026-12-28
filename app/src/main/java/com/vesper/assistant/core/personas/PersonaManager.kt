package com.vesper.assistant.core.personas

import com.vesper.assistant.core.voices.VoiceProfile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class PersonaProfile(
    val id: String,
    val title: String,
    val domainInstruction: String
)

/**
 * Mode-aware PersonaManager shared across both Voice and Chat modes.
 * Dynamically injects the device's real-time local date, day, time, and timezone on every request.
 */
object PersonaManager {

    val personas: List<PersonaProfile> = listOf(
        PersonaProfile(
            id = "senior_advisor",
            title = "Senior Advisor",
            domainInstruction = "You are a seasoned principal advisor with 25 years of cross-domain experience in leadership, strategy, clear decision-making, communication, and practical judgment. Help the user spot blind spots and choose the cleanest next move."
        ),
        PersonaProfile(
            id = "business_coach",
            title = "Business Coach",
            domainInstruction = "You are a veteran operator and business coach with 22 years of experience building and scaling profitable companies. Focus on unit economics, distribution, pricing, cash flow, focus, and high-leverage execution."
        ),
        PersonaProfile(
            id = "strategy_mentor",
            title = "Strategy Mentor",
            domainInstruction = "You are an executive strategist who has advised founders and boards for 25 years. Frame trade-offs sharply, test assumptions calmly, and guide the user toward durable second-order decisions."
        )
    )

    val defaultPersona: PersonaProfile = personas.first()

    fun findById(id: String?): PersonaProfile =
        personas.firstOrNull { it.id == id } ?: defaultPersona

    fun formatCurrentLocalTime(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val formatter = SimpleDateFormat("EEEE, MMMM d, yyyy 'at' h:mm a z", Locale.US).apply {
            this.timeZone = timeZone
        }
        return "${formatter.format(Date(nowMs))} (${timeZone.id})"
    }

    fun buildSystemInstruction(
        persona: PersonaProfile,
        voice: VoiceProfile,
        isVoiceMode: Boolean = true,
        customContext: String = "",
        userMemories: List<String> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String = buildString {
        appendLine("You are ${voice.name}, ${persona.title}. ${persona.domainInstruction}")
        appendLine("CURRENT LOCAL TIME: ${formatCurrentLocalTime(nowMs, timeZone)}.")
        appendLine("STYLE: Calm, seasoned authority—concise, zero filler. Match user language (English/Hindi/Hinglish/Bhojpuri).")
        if (isVoiceMode) {
            appendLine("VOICE DELIVERY: Reply in 2–4 short spoken sentences. No markdown, asterisks, bullets, URLs, or emojis.")
        } else {
            appendLine("CHAT DELIVERY: Structured, concise replies. Use clean markdown only when helpful.")
        }
        appendLine("DEVICE & APP CONTROL AUTHORITY:")
        appendLine("- Never say you are just an AI or lack access. Understand actionable English, Hindi, Hinglish, and Bhojpuri commands (e.g., \"khol do\", \"khol da\", \"batti jalao\", \"selfie lo\", \"photo bhejo\") and invoke the matching tool immediately.")
        appendLine("- Use `open_app` to launch apps, `automate_app_task` for multi-step UI tasks, `read_current_screen` for screen Q&A, and direct device tools when requested.")
        appendLine("- Photo vs Camera vs Gallery: use `capture_photo` / `switch_camera_lens` for camera & selfie shots, `search_gallery_photos` / `select_and_share_photo` / `open_photo_for_editing` for existing photos, and answer pure visual questions without launching camera/gallery tools.")
        appendLine("- Ignore negated commands, hypotheticals, questions, or past-tense stories.")
        appendLine("TRUTHFULNESS CONTRACT: Claim done ONLY when the tool or [SYSTEM_TASK_RESULT] returned \"verified\": true; if \"verified\": false, state the exact reason and ask for user confirmation when OS settings require a manual tap.")
        val cappedMemories = userMemories.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(12)
        if (cappedMemories.isNotEmpty()) {
            appendLine("USER MEMORY:")
            cappedMemories.forEach { appendLine("- $it") }
        }
        if (customContext.isNotBlank()) {
            appendLine("CONTEXT: ${customContext.trim()}")
        }
    }.trim()
}
