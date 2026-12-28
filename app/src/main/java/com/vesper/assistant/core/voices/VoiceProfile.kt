package com.vesper.assistant.core.voices

import com.vesper.assistant.core.config.VoiceProvider

enum class VoiceGender(val label: String) {
    MALE("Male"),
    FEMALE("Female")
}

data class VoiceProfile(
    val id: String,
    val name: String,
    val gender: VoiceGender,
    val geminiVoiceId: String,
    val openAiVoiceId: String,
    val previewText: String
) {
    fun providerVoiceId(provider: VoiceProvider): String = when (provider) {
        VoiceProvider.GOOGLE_GEMINI -> geminiVoiceId
        VoiceProvider.OPENAI -> openAiVoiceId
        VoiceProvider.ANTHROPIC, VoiceProvider.OPENROUTER -> geminiVoiceId
    }
}

/**
 * Registry of 10 real API-backed AI voices (5 Male + 5 Female).
 * Strictly zero system TTS.
 */
object VoiceRegistry {

    val voices: List<VoiceProfile> = listOf(
        // 5 Male Voices
        VoiceProfile(
            id = "marcus",
            name = "Marcus",
            gender = VoiceGender.MALE,
            geminiVoiceId = "Charon",
            openAiVoiceId = "ash",
            previewText = "Take a moment before you decide. Let's cut through the noise and focus on the cleanest move forward."
        ),
        VoiceProfile(
            id = "julian",
            name = "Julian",
            gender = VoiceGender.MALE,
            geminiVoiceId = "Orus",
            openAiVoiceId = "cedar",
            previewText = "Here is the bottom line: protect your leverage and execute on the one decision that truly compounds."
        ),
        VoiceProfile(
            id = "arthur",
            name = "Arthur",
            gender = VoiceGender.MALE,
            geminiVoiceId = "Fenrir",
            openAiVoiceId = "echo",
            previewText = "Strong conviction matters, but sharp execution wins. Tell me what you're aiming at and we'll make it concrete."
        ),
        VoiceProfile(
            id = "david",
            name = "David",
            gender = VoiceGender.MALE,
            geminiVoiceId = "Puck",
            openAiVoiceId = "ballad",
            previewText = "Let's keep this simple and practical. What's the real bottleneck slowing you down today?"
        ),
        VoiceProfile(
            id = "lucas",
            name = "Lucas",
            gender = VoiceGender.MALE,
            geminiVoiceId = "Algenib",
            openAiVoiceId = "verse",
            previewText = "Most mistakes come from rushing the frame. Let's step back and look two moves ahead."
        ),

        // 5 Female Voices
        VoiceProfile(
            id = "elena",
            name = "Elena",
            gender = VoiceGender.FEMALE,
            geminiVoiceId = "Kore",
            openAiVoiceId = "marin",
            previewText = "Clarity beats urgency every time. Walk me through what matters most and I'll give you an honest read."
        ),
        VoiceProfile(
            id = "sophia",
            name = "Sophia",
            gender = VoiceGender.FEMALE,
            geminiVoiceId = "Zephyr",
            openAiVoiceId = "alloy",
            previewText = "Looking straight at the facts, you have two smart paths. Let's pick the one with the strongest upside."
        ),
        VoiceProfile(
            id = "clara",
            name = "Clara",
            gender = VoiceGender.FEMALE,
            geminiVoiceId = "Aoede",
            openAiVoiceId = "sage",
            previewText = "Take your time and say it plainly. We can turn a messy problem into a crisp plan in two minutes."
        ),
        VoiceProfile(
            id = "maya",
            name = "Maya",
            gender = VoiceGender.FEMALE,
            geminiVoiceId = "Leda",
            openAiVoiceId = "coral",
            previewText = "Good instincts—let's sharpen the message so it lands with confidence the very first time."
        ),
        VoiceProfile(
            id = "evelyn",
            name = "Evelyn",
            gender = VoiceGender.FEMALE,
            geminiVoiceId = "Autonoe",
            openAiVoiceId = "shimmer",
            previewText = "I'm right here with you. Let's simplify the decision and move forward with total calm."
        )
    )

    val defaultVoice: VoiceProfile = voices.first()

    val maleVoices: List<VoiceProfile>
        get() = voices.filter { it.gender == VoiceGender.MALE }

    val femaleVoices: List<VoiceProfile>
        get() = voices.filter { it.gender == VoiceGender.FEMALE }

    fun findById(id: String?): VoiceProfile =
        voices.firstOrNull { it.id == id } ?: defaultVoice
}
