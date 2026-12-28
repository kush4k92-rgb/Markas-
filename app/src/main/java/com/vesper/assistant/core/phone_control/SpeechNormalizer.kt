package com.vesper.assistant.core.phone_control

import java.util.Locale

/**
 * Lightweight, zero-latency multilingual phonetic & script normalizer.
 * Runs BEFORE IntentGuard, OfflineCommandRouter, and app/contact matching so
 * Devanagari Hindi, Hinglish, and English ASR variations map cleanly to canonical tokens
 * without distorting natural meaning.
 */
object SpeechNormalizer {

    private val APP_ALIAS_RULES: List<Pair<Regex, String>> = listOf(
        Regex("""(?:you\s*tube|u\s*tube|यूट्यूब|यू\s*ट्यूब|\byt\b)""", RegexOption.IGNORE_CASE) to "youtube",
        Regex("""(?:what['’]?s\s*app|whats\s*app|wats\s*app|watsap|vaatsapp|व्हाट्सएप|व्हाट्सअप|वाट्सऐप|वाट्सएप|व्हाट्स\s*ऐप|\bwa\b)""", RegexOption.IGNORE_CASE) to "whatsapp",
        Regex("""(?:play\s*store|google\s*play\s*store|प्ले\s*स्टोर|प्लेस्टोर)""", RegexOption.IGNORE_CASE) to "play store",
        Regex("""(?:इंस्टाग्राम|इंस्टा|\binsta\b|\big\b)""", RegexOption.IGNORE_CASE) to "instagram",
        Regex("""(?:क्रोम|गूगल\s*क्रोम)""", RegexOption.IGNORE_CASE) to "chrome",
        Regex("""(?:सेटिंग्स|सेटिंग)""", RegexOption.IGNORE_CASE) to "settings",
        Regex("""(?:स्विगी)""", RegexOption.IGNORE_CASE) to "swiggy",
        Regex("""(?:जोमैटो|ज़ोमैटो)""", RegexOption.IGNORE_CASE) to "zomato",
        Regex("""(?:गैलरी)""", RegexOption.IGNORE_CASE) to "gallery",
        Regex("""(?:कैमरा)""", RegexOption.IGNORE_CASE) to "camera",
        Regex("""(?:जीमेल)""", RegexOption.IGNORE_CASE) to "gmail",
        Regex("""(?:टेलीग्राम|\btg\b)""", RegexOption.IGNORE_CASE) to "telegram",
        Regex("""(?:स्पॉटिफाई)""", RegexOption.IGNORE_CASE) to "spotify",
        Regex("""(?:पेटीएम)""", RegexOption.IGNORE_CASE) to "paytm",
        Regex("""(?:फोनपे|फ़ोनपे|phone\s*pe)""", RegexOption.IGNORE_CASE) to "phonepe",
        Regex("""(?:जीपे|g\s*pay)""", RegexOption.IGNORE_CASE) to "google pay",
        Regex("""(?:अमेज़न|अमेजन)""", RegexOption.IGNORE_CASE) to "amazon",
        Regex("""(?:फ्लिपकार्ट)""", RegexOption.IGNORE_CASE) to "flipkart",
        Regex("""(?:कैलकुलेटर)""", RegexOption.IGNORE_CASE) to "calculator",
        Regex("""(?:अलार्म)""", RegexOption.IGNORE_CASE) to "alarm",
        Regex("""(?:टाइमर)""", RegexOption.IGNORE_CASE) to "timer",
        Regex("""(?:टॉर्च|फ्लैशलाइट|फ्लैश)""", RegexOption.IGNORE_CASE) to "torch",
        Regex("""(?:वॉल्यूम|आवाज़|आवाज)""", RegexOption.IGNORE_CASE) to "volume",
        Regex("""(?:ब्राइटनेस|रोशनी)""", RegexOption.IGNORE_CASE) to "brightness"
    )

    private val VERB_RULES: List<Pair<Regex, String>> = listOf(
        // Negation guards must stay intact when normalizing verbs
        Regex("""(?:बंद\s+मत\s+करो|मत\s+बंद\s+करो)""") to "band mat karo",
        Regex("""(?:मत\s+खोलो|मत\s+खोलना|खोलना\s+मत)""") to "mat kholna",
        Regex("""(?:कॉल\s+लगाओ|कॉल\s+करो)""") to "call",
        Regex("""(?:मैसेज\s+करो|मैसेज\s+भेजो|भेजो|भेज\s+दो)""") to "message",
        Regex("""(?:बंद\s+करो|रोको|रुक\s+जाओ|रुकजाओ|रुको)""") to "stop",
        Regex("""(?:खोलकर|खोलके)""") to "open karke",
        Regex("""(?:खोलो|खोल\s+दो|ओपन\s+करो|चलाओ|चालू\s+करो)""") to "open",
        Regex("""(?:बजाओ|चला\s+दो)""") to "play",
        Regex("""(?:और)""") to "aur",
        Regex("""(?:फिर)""") to "phir",
        Regex("""(?:को)""") to "ko",
        Regex("""(?:पर)""") to "par",
        Regex("""(?:करो)""") to "karo",
        Regex("""(?:क्या\s+तुम|क्या\s+आप)""") to "kya tum",
        Regex("""(?:सकते\s+हो|सकती\s+हो)""") to "sakte ho",
        Regex("""(?:मैंने\s+कल)""") to "maine kal",
        Regex("""(?:खोला\s+था)""") to "khola tha"
    )

    private val KNOWN_DEVANAGARI_NAMES: Map<String, String> = mapOf(
        "विनय" to "vinay",
        "पापा" to "papa",
        "मम्मी" to "mummy",
        "माँ" to "maa",
        "राहुल" to "rahul",
        "रोहित" to "rohit",
        "अमित" to "amit",
        "अंकित" to "ankit",
        "शुभम" to "shubham",
        "प्रिया" to "priya",
        "नेहा" to "neha",
        "पूजा" to "pooja",
        "सौरभ" to "saurabh",
        "दीपक" to "deepak",
        "विकास" to "vikas",
        "विवेक" to "vivek",
        "मोहित" to "mohit",
        "रवि" to "ravi",
        "अर्जुन" to "arjun",
        "भैया" to "bhaiya",
        "दीदी" to "didi",
        "दोस्त" to "dost",
        "बॉस" to "boss"
    )

    private val DEVANAGARI_CONSONANTS: Map<Char, String> = mapOf(
        'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "ng",
        'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "ny",
        'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n",
        'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
        'प' to "p", 'फ' to "ph", 'ब' to "b", 'भ' to "bh", 'म' to "m",
        'य' to "y", 'र' to "r", 'ल' to "l", 'व' to "v",
        'श' to "sh", 'ष' to "sh", 'स' to "s", 'ह' to "h"
    )

    private val DEVANAGARI_VOWELS: Map<Char, String> = mapOf(
        'अ' to "a", 'आ' to "a", 'इ' to "i", 'ई' to "i", 'उ' to "u", 'ऊ' to "u",
        'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऋ' to "ri"
    )

    private val DEVANAGARI_MATRAS: Map<Char, String> = mapOf(
        'ा' to "a", 'ि' to "i", 'ी' to "i", 'ु' to "u", 'ू' to "u",
        'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au", 'ृ' to "ri",
        'ं' to "n", 'ँ' to "n", 'ः' to "h"
    )

    private const val VIRAMA = '्'
    private const val NUKTA = '़'

    /**
     * Normalizes an entire spoken utterance into canonical lowercase tokens suitable
     * for IntentGuard, OfflineCommandRouter, and deduplication keys.
     */
    fun normalizeForIntent(raw: String): String {
        if (raw.isBlank()) return ""
        var out = raw.trim()
            .replace("'", "")
            .replace("’", "")
            .replace("।", " ")
        // 1. Apply verb rules first so multi-word negation/action phrases stay intact
        for ((pattern, replacement) in VERB_RULES) {
            out = pattern.replace(out, " $replacement ")
        }
        // 2. Apply canonical app/system aliases
        for ((pattern, replacement) in APP_ALIAS_RULES) {
            out = pattern.replace(out, " $replacement ")
        }
        // 3. Transliterate any remaining Devanagari tokens (e.g., contact names)
        out = transliterateDevanagari(out)

        return out.lowercase(Locale.US)
            .replace(Regex("""[.!,;:"()\[\]{}]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    /**
     * Normalizes a single app query or spoken app alias into a canonical lookup string.
     */
    fun normalizeAppAlias(raw: String): String {
        if (raw.isBlank()) return ""
        var out = raw.trim().replace("'", "").replace("’", "")
        for ((pattern, replacement) in APP_ALIAS_RULES) {
            out = pattern.replace(out, " $replacement ")
        }
        out = transliterateDevanagari(out)
        return out.lowercase(Locale.US)
            .replace(Regex("""[.!,;:"()\[\]{}]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    /**
     * Converts Devanagari contact names or words into Latin phonetic keys for fuzzy
     * ContactsContract matching.
     */
    fun transliterateDevanagari(input: String): String {
        if (input.isEmpty() || input.none { it in '\u0900'..'\u097F' }) return input
        var text = input
        for ((dev, latin) in KNOWN_DEVANAGARI_NAMES) {
            if (text.contains(dev)) {
                text = text.replace(dev, latin)
            }
        }
        if (text.none { it in '\u0900'..'\u097F' }) return text

        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                ch == VIRAMA || ch == NUKTA -> {
                    // Already consumed with consonant or suppresses inherent vowel
                }
                DEVANAGARI_VOWELS.containsKey(ch) -> sb.append(DEVANAGARI_VOWELS[ch])
                DEVANAGARI_MATRAS.containsKey(ch) -> sb.append(DEVANAGARI_MATRAS[ch])
                DEVANAGARI_CONSONANTS.containsKey(ch) -> {
                    val next = text.getOrNull(i + 1)
                    if (next == NUKTA) {
                        val combined = when (ch) {
                            'क' -> "q"
                            'ख' -> "kh"
                            'ग' -> "gh"
                            'ज' -> "z"
                            'ड' -> "r"
                            'ढ' -> "rh"
                            'फ' -> "f"
                            else -> DEVANAGARI_CONSONANTS[ch]
                        }
                        sb.append(combined)
                        i++
                    } else {
                        sb.append(DEVANAGARI_CONSONANTS[ch])
                    }
                    val after = text.getOrNull(i + 1)
                    val isWordEnd = after == null || after.isWhitespace() || after !in '\u0900'..'\u097F'
                    if (after != VIRAMA && after !in DEVANAGARI_MATRAS.keys && !isWordEnd) {
                        sb.append('a')
                    }
                }
                else -> sb.append(ch)
            }
            i++
        }
        return sb.toString()
    }

    /**
     * Canonicalizes a spoken contact name for ContactsContract fuzzy ranking.
     */
    fun canonicalizeContactQuery(raw: String): String {
        val transliterated = transliterateDevanagari(raw.trim())
        return transliterated.lowercase(Locale.US)
            .replace(Regex("""\b(ko|call|message|text|par|pe|please|bhai|ji)\b"""), " ")
            .replace(Regex("""[^a-z0-9+\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }
}
