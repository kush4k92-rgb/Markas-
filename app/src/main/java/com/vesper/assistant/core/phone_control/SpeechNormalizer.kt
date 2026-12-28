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
        Regex("""(?:सेल्फी)""", RegexOption.IGNORE_CASE) to "selfie",
        Regex("""(?:फोटो|फ़ोटो|तस्वीरें|तस्वीर|पिक्चर)""", RegexOption.IGNORE_CASE) to "photo",
        Regex("""(?:स्क्रीनशॉट)""", RegexOption.IGNORE_CASE) to "screenshot",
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
        Regex("""(?:टॉर्च|फ्लैशलाइट|फ़्लैशलाइट|फ्लैश|बत्ती)""", RegexOption.IGNORE_CASE) to "torch",
        Regex("""(?:वॉल्यूम|आवाज़|आवाज|साउंड)""", RegexOption.IGNORE_CASE) to "volume",
        Regex("""(?:ब्राइटनेस|रोशनी|चमक)""", RegexOption.IGNORE_CASE) to "brightness",
        Regex("""(?:गाना|गीत|म्यूजिक|संगीत)""", RegexOption.IGNORE_CASE) to "music",
        Regex("""(?:वापस)""", RegexOption.IGNORE_CASE) to "wapas",
        Regex("""(?:अगला)""", RegexOption.IGNORE_CASE) to "next",
        Regex("""(?:पिछला)""", RegexOption.IGNORE_CASE) to "previous",
        Regex("""(?:बजे)""", RegexOption.IGNORE_CASE) to "baje",
        Regex("""(?:सुबह)""", RegexOption.IGNORE_CASE) to "subah",
        Regex("""(?:शाम)""", RegexOption.IGNORE_CASE) to "shaam",
        Regex("""(?:रात)""", RegexOption.IGNORE_CASE) to "raat",
        Regex("""(?:दोपहर)""", RegexOption.IGNORE_CASE) to "dopahar",
        Regex("""(?:आज)""", RegexOption.IGNORE_CASE) to "aaj",
        Regex("""(?:की|के)""", RegexOption.IGNORE_CASE) to "ki"
    )

    private val VERB_RULES: List<Pair<Regex, String>> = listOf(
        // Negation guards must stay intact when normalizing verbs
        Regex("""(?:बंद\s+मत\s+करो|मत\s+बंद\s+करो)""") to "band mat karo",
        Regex("""(?:मत\s+खोलो|मत\s+खोलना|खोलना\s+मत)""") to "mat kholna",
        Regex("""(?:कॉल\s+लगाओ|कॉल\s+करो)""") to "call",
        Regex("""(?:मैसेज\s+करो|मैसेज\s+भेजो|भेजो|भेज\s+दो)""") to "message",
        // Keep device/media "band karo" distinct from emergency stop where noun precedes it
        Regex("""(?:टॉर्च|फ्लैशलाइट|फ़्लैशलाइट|फ्लैश|बत्ती|गाना|म्यूजिक|वाइफाई|वाईफाई|ब्लूटूथ|हॉटस्पॉट)\s+बंद\s+करो""") to "",
        Regex("""(?:रोक\s+दो|रोको|रुक\s+जाओ|रुकजाओ|रुको)""") to "stop",
        Regex("""(?:बंद\s+करो|बंद\s+कर\s+दो)""") to "band karo",
        Regex("""(?:जलाओ|जला\s+दो|ऑन\s+करो)""") to "on karo",
        Regex("""(?:बुझाओ|ऑफ\s+करो)""") to "off karo",
        Regex("""(?:खोलकर|खोलके|ओपन\s+करके)""") to "open karke",
        Regex("""(?:खोलो|खोल\s+दो|खोल\s+दे|खोल\s+दा|ओपन\s+करो|चलाओ|चालू\s+करो)""") to "open",
        Regex("""(?:बजाओ|चला\s+दो)""") to "play",
        Regex("""(?:खींचो|खींच\s+दो|क्लिक\s+करो|कैप्चर\s+करो)""") to "capture",
        Regex("""(?:शेयर\s+करो|सेंड\s+करो)""") to "share",
        Regex("""(?:एडिट\s+करो|संपादित\s+करो)""") to "edit",
        Regex("""(?:दिखाओ|सर्च\s+करो|खोजो|ढूंढो|ढूँढो)""") to "search",
        Regex("""(?:और)""") to "aur",
        Regex("""(?:फिर)""") to "phir",
        Regex("""(?:के\s+बाद)""") to "ke baad",
        Regex("""(?:को)""") to "ko",
        Regex("""(?:पर)""") to "par",
        Regex("""(?:में)""") to "me",
        Regex("""(?:करो)""") to "karo",
        Regex("""(?:क्या\s+तुम|क्या\s+आप)""") to "kya tum",
        Regex("""(?:सकते\s+हो|सकती\s+हो)""") to "sakte ho",
        Regex("""(?:मैंने\s+कल)""") to "maine kal",
        Regex("""(?:खोला\s+था)""") to "khola tha"
    )

    private val HINDI_NUMBER_WORDS: Map<String, Int> = mapOf(
        "ek" to 1, "एक" to 1, "one" to 1,
        "do" to 2, "दो" to 2, "two" to 2,
        "teen" to 3, "तीन" to 3, "three" to 3,
        "char" to 4, "chaar" to 4, "चार" to 4, "four" to 4,
        "panch" to 5, "paanch" to 5, "पांच" to 5, "पाँच" to 5, "five" to 5,
        "che" to 6, "chhe" to 6, "chhah" to 6, "छह" to 6, "छः" to 6, "six" to 6,
        "saat" to 7, "sat" to 7, "सात" to 7, "seven" to 7,
        "aath" to 8, "ath" to 8, "आठ" to 8, "eight" to 8,
        "nau" to 9, "no" to 9, "नौ" to 9, "nine" to 9,
        "das" to 10, "दस" to 10, "ten" to 10,
        "gyarah" to 11, "ग्यारह" to 11, "eleven" to 11,
        "barah" to 12, "baara" to 12, "बारह" to 12, "twelve" to 12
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
    private const val TIME_COLON_SENTINEL = "\uE000"

    /**
     * Parses spoken Hindi/Hinglish/English clock times into 24-hour (hour, minute).
     * Handles colons (`7:30`, `07:30 PM`, `18:45`), `7 bajkar 30 minute`,
     * `saade saat baje`, `paune aath baje`, `sawa che baje`, `dedh baje`, `dhai baje`.
     */
    fun parseTimeExpression(raw: String): Pair<Int, Int>? {
        val text = raw.trim()
            .lowercase(Locale.US)
            .replace("।", " ")
            .replace(Regex("""\s+"""), " ")

        val hasAmHint = Regex("""\b(am|subah|morning|सुबह)\b""").containsMatchIn(text)
        val hasPmHint = Regex("""\b(pm|shaam|sham|raat|dopahar|evening|night|afternoon|शाम|रात|दोपहर)\b""").containsMatchIn(text)

        fun adjustMeridiem(hourRaw: Int, explicitMeridiem: String?): Int? {
            var h = hourRaw
            val m = explicitMeridiem?.lowercase(Locale.US).orEmpty()
            when {
                m == "pm" && h in 1..11 -> h += 12
                m == "am" && h == 12 -> h = 0
                m.isEmpty() && hasPmHint && h in 1..11 -> h += 12
                m.isEmpty() && hasAmHint && h == 12 -> h = 0
            }
            return if (h in 0..23) h else null
        }

        // 1. Fixed Hindi half-hours
        if (Regex("""\b(dedh|डेढ़)\b""").containsMatchIn(text)) {
            return adjustMeridiem(1, null)?.let { it to 30 }
        }
        if (Regex("""\b(dhai|ढाई)\b""").containsMatchIn(text)) {
            return adjustMeridiem(2, null)?.let { it to 30 }
        }

        // 2. "saade <hour>" (e.g. saade saat baje -> 7:30, sade 7 -> 7:30)
        Regex("""\b(?:saade|sade|साढ़े|साढे)\s+(\d{1,2}|[a-z]+|[\u0900-\u097F]+)""").find(text)?.let { match ->
            val h = parseHourToken(match.groupValues[1]) ?: return@let
            return adjustMeridiem(h, null)?.let { it to 30 }
        }

        // 3. "paune <hour>" (e.g. paune aath baje -> 7:45)
        Regex("""\b(?:paune|pone|पौने)\s+(\d{1,2}|[a-z]+|[\u0900-\u097F]+)""").find(text)?.let { match ->
            val h = parseHourToken(match.groupValues[1]) ?: return@let
            val adjusted = adjustMeridiem(h, null) ?: return@let
            val prevHour = (adjusted + 23) % 24
            return prevHour to 45
        }

        // 4. "sawa <hour>" (e.g. sawa che baje -> 6:15)
        Regex("""\b(?:sawa|sava|सवा)\s+(\d{1,2}|[a-z]+|[\u0900-\u097F]+)""").find(text)?.let { match ->
            val h = parseHourToken(match.groupValues[1]) ?: return@let
            return adjustMeridiem(h, null)?.let { it to 15 }
        }

        // 5. "<hour> bajkar <min> minute" / "<hour> baj ke <min>"
        Regex("""(\d{1,2}|[a-z]+|[\u0900-\u097F]+)\s*(?:bajkar|baj\s*ke|बजकर|बज\s*के)\s*(\d{1,2})\s*(?:min|minute|minutes|मिनट)?""")
            .find(text)?.let { match ->
                val h = parseHourToken(match.groupValues[1]) ?: return@let
                val min = match.groupValues[2].toIntOrNull() ?: return@let
                if (min !in 0..59) return@let
                return adjustMeridiem(h, null)?.let { it to min }
            }

        // 6. Standard numeric HH:MM [am|pm] or H [am|pm|baje]
        Regex("""\b(\d{1,2}):(\d{2})\s*(am|pm)?\b""").find(text)?.let { match ->
            val h = match.groupValues[1].toIntOrNull() ?: return@let
            val min = match.groupValues[2].toIntOrNull() ?: return@let
            if (min !in 0..59) return@let
            val mer = match.groupValues[3].ifBlank { null }
            return adjustMeridiem(h, mer)?.let { it to min }
        }

        Regex("""\b(\d{1,2})\s*(am|pm|baje|बजे)\b""").find(text)?.let { match ->
            val h = match.groupValues[1].toIntOrNull() ?: return@let
            val mer = match.groupValues[2].takeIf { it == "am" || it == "pm" }
            return adjustMeridiem(h, mer)?.let { it to 0 }
        }

        // 7. Word hour + baje (e.g., "saat baje")
        Regex("""\b([a-z]+|[\u0900-\u097F]+)\s+(?:baje|बजे)\b""").find(text)?.let { match ->
            val h = parseHourToken(match.groupValues[1]) ?: return@let
            return adjustMeridiem(h, null)?.let { it to 0 }
        }

        return null
    }

    private fun parseHourToken(token: String): Int? {
        val clean = token.trim().lowercase(Locale.US)
        clean.toIntOrNull()?.let { if (it in 0..23) return it }
        return HINDI_NUMBER_WORDS[clean]
    }

    private fun preserveTimeColons(input: String): String =
        Regex("""(\d):(\d)""").replace(input, "$1$TIME_COLON_SENTINEL$2")

    private fun restoreTimeColons(input: String): String =
        input.replace(TIME_COLON_SENTINEL, ":")

    /**
     * Normalizes an entire spoken utterance into canonical lowercase tokens suitable
     * for IntentGuard, OfflineCommandRouter, and deduplication keys while preserving
     * numeric time colons (e.g. `7:30`, `18:45`).
     */
    fun normalizeForIntent(raw: String): String {
        if (raw.isBlank()) return ""
        var out = raw.trim()
            .replace("'", "")
            .replace("’", "")
            .replace("।", " ")

        // Preserve colons inside numeric time expressions (7:30, 07:30 PM, 18:45)
        out = preserveTimeColons(out)

        // Normalize Devanagari device/media "band karo" phrases cleanly before generic rules
        out = out.replace(Regex("""(टॉर्च|फ्लैशलाइट|फ़्लैशलाइट|फ्लैश|बत्ती)\s+बंद\s+करो"""), "torch off karo")
        out = out.replace(Regex("""(गाना|गीत|म्यूजिक|संगीत)\s+(?:बंद\s+करो|रोको|रोक\s+दो)"""), "music pause")
        out = out.replace(Regex("""(टॉर्च|फ्लैशलाइट|फ़्लैशलाइट|फ्लैश|बत्ती)\s+(?:जलाओ|जला\s+दो|चालू\s+करो|ऑन\s+करो)"""), "torch on karo")

        // 1. Apply verb rules first so multi-word negation/action phrases stay intact
        for ((pattern, replacement) in VERB_RULES) {
            if (replacement.isNotEmpty()) {
                out = pattern.replace(out, " $replacement ")
            }
        }
        // 2. Apply canonical app/system aliases
        for ((pattern, replacement) in APP_ALIAS_RULES) {
            out = pattern.replace(out, " $replacement ")
        }
        // 3. Transliterate any remaining Devanagari tokens (e.g., contact names)
        out = transliterateDevanagari(out)

        out = out.lowercase(Locale.US)
            .replace(Regex("""[.!,;:"()\[\]{}]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

        return restoreTimeColons(out)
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
