package com.vesper.assistant.core.phone_control

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.net.URLEncoder
import java.util.Locale

data class ToolExecutionResult(
    val success: Boolean,
    val message: String,
    val missingPermission: String? = null
)

sealed interface ContactLookupResult {
    data class Unique(val candidate: ContactCandidate) : ContactLookupResult
    data class Ambiguous(val candidates: List<ContactCandidate>) : ContactLookupResult
    data object NotFound : ContactLookupResult
    data object PermissionMissing : ContactLookupResult
}

/**
 * Layer A direct fast Android device & hardware execution tools.
 * - Dynamic all-app indexer with English, Hindi, and Hinglish alias matching.
 * - Phonetic contact lookup returning top-3 ambiguity disambiguation when needed.
 * - Privileged launching via VesperAccessibilityService context to bypass Android 10+ BAL blocks.
 */
object PhoneControlTools {

    data class AppCandidate(val label: String, val packageName: String)

    private val APP_ALIASES: Map<String, List<String>> = mapOf(
        "whatsapp" to listOf("whats app", "watsapp", "watsap", "whatsap", "vaatsapp", "wa", "व्हाट्सएप", "व्हाट्सअप", "whatsapp business"),
        "youtube" to listOf("you tube", "yt", "utube", "यूट्यूब"),
        "play store" to listOf("playstore", "google play", "google play store", "store", "प्ले स्टोर", "app store"),
        "chrome" to listOf("google chrome", "browser", "internet browser", "क्रोम"),
        "instagram" to listOf("insta", "ig", "इंस्टाग्राम", "इंस्टा"),
        "settings" to listOf("setting", "phone settings", "system settings", "सेटिंग", "सेटिंग्स"),
        "camera" to listOf("cam", "photo", "कैमरा"),
        "gallery" to listOf("photos", "google photos", "album", "गैलरी", "फोटो"),
        "maps" to listOf("google maps", "map", "navigation", "मैप", "मैप्स"),
        "phone" to listOf("dialer", "call", "phone app", "फ़ोन", "फोन", "डायलर"),
        "messages" to listOf("sms", "text", "messaging", "मैसेज", "संदेश"),
        "clock" to listOf("alarm", "timer", "अलार्म", "घड़ी"),
        "calculator" to listOf("calc", "कैलकुलेटर"),
        "spotify" to listOf("music", "song", "स्पॉटिफाई"),
        "gmail" to listOf("mail", "email", "google mail", "जीमेल", "ईमेल"),
        "telegram" to listOf("tg", "टेलीग्राम"),
        "paytm" to listOf("पेटीएम"),
        "phonepe" to listOf("phone pe", "फोनपे", "फ़ोनपे"),
        "google pay" to listOf("gpay", "g pay", "जीपे"),
        "amazon" to listOf("अमेज़न", "अमेजन"),
        "flipkart" to listOf("फ्लिपकार्ट"),
        "zomato" to listOf("जोमैटो"),
        "swiggy" to listOf("स्विगी"),
        "uber" to listOf("उबर"),
        "ola" to listOf("ओला")
    )

    private val HINDI_STOP_WORDS = setOf(
        "app", "application", "please", "pls", "kholo", "khol", "open", "launch",
        "start", "chalao", "chala", "do", "karo", "zara", "mera", "meri", "the", "को", "खोलो", "ऐप"
    )

    @Volatile
    private var cachedLaunchableApps: List<AppCandidate>? = null
    private val appCacheLock = Any()

    fun invalidateAppCache() {
        synchronized(appCacheLock) {
            cachedLaunchableApps = null
        }
    }

    fun getCachedAppCount(): Int = cachedLaunchableApps?.size ?: 0

    fun indexInstalledApps(context: Context, forceRefresh: Boolean = false): List<AppCandidate> {
        if (!forceRefresh) {
            cachedLaunchableApps?.let { if (it.isNotEmpty()) return it }
        }
        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val installed = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, 0)
            }
        } catch (_: Exception) {
            emptyList()
        }
        val built = installed
            .map { info ->
                val label = info.loadLabel(pm)?.toString().orEmpty().trim()
                AppCandidate(label = label, packageName = info.activityInfo.packageName)
            }
            .filter { it.label.isNotBlank() && it.packageName != context.packageName }
            .distinctBy { it.packageName }
        synchronized(appCacheLock) {
            if (built.isNotEmpty()) cachedLaunchableApps = built
        }
        return built
    }

    fun openApp(context: Context, appQuery: String): ToolExecutionResult {
        val needle = appQuery.trim()
        if (needle.isEmpty()) return ToolExecutionResult(false, "Please tell me which app to open.")

        val candidates = indexInstalledApps(context)
        val match = matchAppCandidate(query = needle, candidates = candidates)
            ?: return ToolExecutionResult(false, "I couldn't find an installed app matching \"$needle\".")

        val launch = context.packageManager.getLaunchIntentForPackage(match.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            ?: return ToolExecutionResult(false, "Unable to launch ${match.label}.")

        val launched = launchIntentSafely(context, launch)
        return if (launched) {
            ToolExecutionResult(true, "Opened ${match.label}.")
        } else {
            ToolExecutionResult(false, "Failed to open ${match.label}.")
        }
    }

    fun resolveAppPackage(context: Context, appQuery: String): String? =
        matchAppCandidate(appQuery, indexInstalledApps(context))?.packageName

    fun matchAppCandidate(query: String, candidates: List<AppCandidate>): AppCandidate? {
        val rawLower = SpeechNormalizer.normalizeAppAlias(query).ifEmpty {
            query.trim().lowercase(Locale.ROOT)
        }
        if (rawLower.isEmpty()) return null

        val cleaned = cleanAppQuery(rawLower)
        val expandedQueries = buildSet {
            add(rawLower)
            if (cleaned.isNotEmpty()) add(cleaned)
            APP_ALIASES.forEach { (canonical, aliases) ->
                if (rawLower == canonical || cleaned == canonical || aliases.any { it == rawLower || it == cleaned }) {
                    add(canonical)
                    addAll(aliases.filter { it.all { ch -> ch.code < 128 } })
                }
            }
        }

        // 1. Exact label match
        for (q in expandedQueries) {
            candidates.firstOrNull { it.label.lowercase(Locale.ROOT) == q }?.let { return it }
        }
        // 2. Prefix match
        for (q in expandedQueries) {
            if (q.length < 2) continue
            candidates.firstOrNull { it.label.lowercase(Locale.ROOT).startsWith(q) }?.let { return it }
        }
        // 3. Contains label match (shortest label wins to prefer "WhatsApp" over "WhatsApp Business")
        for (q in expandedQueries) {
            if (q.length < 2) continue
            candidates
                .filter { it.label.lowercase(Locale.ROOT).contains(q) }
                .minByOrNull { it.label.length }
                ?.let { return it }
        }
        // 4. Package name compact match
        for (q in expandedQueries) {
            val compact = q.replace(" ", "").replace(".", "")
            if (compact.length < 3) continue
            candidates
                .filter { it.packageName.lowercase(Locale.ROOT).replace(".", "").contains(compact) }
                .minByOrNull { it.label.length }
                ?.let { return it }
        }
        // 5. Token / fuzzy score match
        val qTokens = cleaned.split(Regex("\\s+")).filter { it.length >= 2 }
        if (qTokens.isNotEmpty()) {
            return candidates
                .map { candidate ->
                    val labelLower = candidate.label.lowercase(Locale.ROOT)
                    val score = qTokens.sumOf { tok ->
                        when {
                            labelLower == tok -> 10
                            labelLower.startsWith(tok) -> 5
                            labelLower.contains(tok) -> 3
                            normalizePhonetic(labelLower).contains(normalizePhonetic(tok)) && normalizePhonetic(tok).length >= 3 -> 2
                            else -> 0
                        }
                    }
                    candidate to score
                }
                .filter { it.second >= 2 }
                .maxByOrNull { it.second }
                ?.first
        }
        return null
    }

    private fun cleanAppQuery(rawLower: String): String =
        rawLower.split(Regex("\\s+"))
            .filter { it.isNotBlank() && it !in HINDI_STOP_WORDS }
            .joinToString(" ")
            .trim()

    /**
     * Launches an Activity Intent via privileged AccessibilityService context first (avoids
     * Android 10+ background activity launch restrictions), falling back to standard startActivity.
     */
    fun launchIntentSafely(context: Context, intent: Intent): Boolean {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        val a11y = VesperAccessibilityService.instance
        if (a11y != null && a11y.launchIntentFromService(intent)) {
            return true
        }
        return try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun lookupContact(context: Context, nameOrNumber: String): ContactLookupResult {
        val trimmed = nameOrNumber.trim()
        if (trimmed.isEmpty()) return ContactLookupResult.NotFound

        val digitsOnly = trimmed.filter { it.isDigit() || it == '+' }
        if (digitsOnly.count { it.isDigit() } >= 6 && trimmed.all { it.isDigit() || it == '+' || it == '-' || it == ' ' || it == '(' || it == ')' }) {
            return ContactLookupResult.Unique(ContactCandidate(displayName = trimmed, number = digitsOnly))
        }
        if (!PermissionManager.arePermissionsGranted(context, listOf(Manifest.permission.READ_CONTACTS))) {
            return ContactLookupResult.PermissionMissing
        }

        val allContacts = mutableListOf<ContactCandidate>()
        try {
            val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                val seen = HashSet<String>()
                while (cursor.moveToNext()) {
                    val displayName = cursor.getString(0)?.trim().orEmpty()
                    val number = cursor.getString(1)?.trim().orEmpty()
                    if (displayName.isEmpty() || number.isEmpty()) continue
                    val normNum = number.filter { it.isDigit() }
                    val dedupKey = "${displayName.lowercase(Locale.ROOT)}|${normNum.takeLast(10)}"
                    if (seen.add(dedupKey)) {
                        allContacts += ContactCandidate(displayName = displayName, number = number)
                    }
                }
            }
        } catch (_: Exception) {
            return ContactLookupResult.NotFound
        }

        val ranked = rankContacts(trimmed, allContacts)
        return when {
            ranked.isEmpty() -> ContactLookupResult.NotFound
            ranked.size == 1 -> ContactLookupResult.Unique(ranked.first())
            ranked[0].displayName.equals(trimmed, ignoreCase = true) &&
                !ranked[1].displayName.equals(trimmed, ignoreCase = true) -> ContactLookupResult.Unique(ranked.first())
            else -> ContactLookupResult.Ambiguous(ranked.take(3))
        }
    }

    /** Pure helper: ranks contacts by exact, prefix, substring, and phonetic similarity (top matches). */
    fun rankContacts(query: String, contacts: List<ContactCandidate>): List<ContactCandidate> {
        val q = SpeechNormalizer.canonicalizeContactQuery(query).ifEmpty {
            query.trim().lowercase(Locale.ROOT)
        }
        if (q.isEmpty()) return emptyList()
        val qPhonetic = normalizePhonetic(q)

        val scored = contacts.mapNotNull { candidate ->
            val name = SpeechNormalizer.transliterateDevanagari(candidate.displayName).lowercase(Locale.ROOT)
            val namePhonetic = normalizePhonetic(name)
            val tokens = name.split(Regex("\\s+")).filter { it.isNotBlank() }

            val score = when {
                name == q -> 100
                tokens.any { it == q } -> 85
                name.startsWith(q) -> 75
                tokens.any { it.startsWith(q) } -> 65
                name.contains(q) -> 55
                qPhonetic.length >= 3 && namePhonetic == qPhonetic -> 70
                qPhonetic.length >= 3 && namePhonetic.contains(qPhonetic) -> 45
                qPhonetic.length >= 3 && tokens.any { levenshteinDistance(normalizePhonetic(it), qPhonetic) <= 1 } -> 35
                else -> 0
            }
            if (score > 0) candidate to score else null
        }

        return scored
            .sortedWith(compareByDescending<Pair<ContactCandidate, Int>> { it.second }.thenBy { it.first.displayName.length })
            .map { it.first }
    }

    /** Simple phonetic normalizer handling common Hindi/English transliterations (ph/f, w/v, ee/i, oo/u, double letters). */
    fun normalizePhonetic(input: String): String {
        val latin = SpeechNormalizer.transliterateDevanagari(input)
        val lower = latin.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() || it == ' ' }.trim()
        val replaced = lower
            .replace("ph", "f")
            .replace("bh", "b")
            .replace("dh", "d")
            .replace("th", "t")
            .replace("kh", "k")
            .replace("sh", "s")
            .replace("wh", "w")
            .replace("ee", "i")
            .replace("oo", "u")
            .replace("aa", "a")
            .replace("w", "v")
            .replace("y", "i")
            .replace("z", "s")
            .replace("q", "k")
            .replace("c", "k")
            .replace(" ", "")
        return buildString {
            var prev = '\u0000'
            for (ch in replaced) {
                if (ch != prev) append(ch)
                prev = ch
            }
        }
    }

    private fun levenshteinDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            System.arraycopy(cur, 0, prev, 0, prev.size)
        }
        return prev[b.length]
    }

    fun resolveContactNumber(context: Context, nameOrNumber: String): Pair<String, String?> =
        when (val res = lookupContact(context, nameOrNumber)) {
            is ContactLookupResult.Unique -> res.candidate.displayName to res.candidate.number
            is ContactLookupResult.Ambiguous -> res.candidates.first().displayName to res.candidates.first().number
            ContactLookupResult.NotFound, ContactLookupResult.PermissionMissing -> nameOrNumber.trim() to null
        }

    suspend fun makeCall(
        context: Context,
        targetNumber: String,
        speakerOn: Boolean = false,
        simSlot: Int? = null
    ): ToolExecutionResult {
        if (!PermissionManager.arePermissionsGranted(context, listOf(Manifest.permission.CALL_PHONE))) {
            return ToolExecutionResult(
                success = false,
                message = "Phone & Calls permission is off. Enable it in Settings → Custom App → Permissions to place calls directly.",
                missingPermission = "Phone & Calls"
            )
        }
        val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(targetNumber)}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val matchedSim = DualSimHelper.attachCallSimAccountIfRequested(
            context = context,
            intent = intent,
            preferredSlot = simSlot
        )
        val launched = launchIntentSafely(context, intent)
        if (!launched) {
            return ToolExecutionResult(false, "Unable to place call to $targetNumber.")
        }
        if (speakerOn) {
            delay(1200L)
            enableSpeakerphone(context, true)
        }
        val simSuffix = matchedSim?.let { " via SIM ${it.slotNumber}" }.orEmpty()
        return ToolExecutionResult(
            true,
            if (speakerOn) "Calling $targetNumber$simSuffix on speakerphone." else "Calling $targetNumber$simSuffix."
        )
    }

    private fun enableSpeakerphone(context: Context, enabled: Boolean) {
        try {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (enabled) {
                    val speaker = audio.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    }
                    if (speaker != null) audio.setCommunicationDevice(speaker)
                } else {
                    audio.clearCommunicationDevice()
                }
            } else {
                @Suppress("DEPRECATION")
                audio.isSpeakerphoneOn = enabled
            }
        } catch (_: Exception) {
        }
    }

    fun sendSms(
        context: Context,
        targetNumber: String,
        message: String,
        simSlot: Int? = null
    ): ToolExecutionResult {
        if (!PermissionManager.arePermissionsGranted(context, listOf(Manifest.permission.SEND_SMS))) {
            return ToolExecutionResult(
                success = false,
                message = "SMS Messages permission is off. Enable it in Settings → Custom App → Permissions to send texts directly.",
                missingPermission = "SMS Messages"
            )
        }
        return try {
            val (smsManager, matchedSim) = DualSimHelper.resolveSmsManager(
                context = context,
                preferredSlot = simSlot
            )
            val parts = smsManager.divideMessage(message)
            if (parts.size > 1) {
                smsManager.sendMultipartTextMessage(targetNumber, null, parts, null, null)
            } else {
                smsManager.sendTextMessage(targetNumber, null, message, null, null)
            }
            val simSuffix = matchedSim?.let { " via SIM ${it.slotNumber}" }.orEmpty()
            ToolExecutionResult(true, "SMS sent to $targetNumber$simSuffix.")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Failed to send SMS: ${e.message ?: "unknown error"}")
        }
    }

    fun openWhatsAppChat(context: Context, targetNumber: String, prefillText: String? = null): ToolExecutionResult {
        val countryIso = detectCountryIso(context)
        val deepLink = buildWhatsAppDeepLink(targetNumber, prefillText, countryIso)
            ?: return ToolExecutionResult(false, "Invalid phone number for WhatsApp chat.")
        val uri = Uri.parse(deepLink)

        val packagesToTry = listOf("com.whatsapp", "com.whatsapp.w4b")
        for (pkg in packagesToTry) {
            val isInstalled = try {
                context.packageManager.getPackageInfo(pkg, 0)
                true
            } catch (_: Exception) {
                false
            }
            if (!isInstalled) continue
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage(pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (launchIntentSafely(context, intent)) {
                return ToolExecutionResult(
                    true,
                    if (prefillText.isNullOrBlank()) "Opened WhatsApp chat for $targetNumber."
                    else "Opened WhatsApp chat for $targetNumber with your message ready."
                )
            }
        }
        val fallbackIntent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (launchIntentSafely(context, fallbackIntent)) {
            return ToolExecutionResult(
                true,
                if (prefillText.isNullOrBlank()) "Opened WhatsApp chat for $targetNumber."
                else "Opened WhatsApp chat for $targetNumber with your message ready."
            )
        }
        return ToolExecutionResult(false, "WhatsApp doesn't appear to be installed on this device.")
    }

    fun detectCountryIso(context: Context): String {
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager
        val sim = tm?.simCountryIso?.takeIf { it.length == 2 }
        val net = tm?.networkCountryIso?.takeIf { it.length == 2 }
        return (sim ?: net ?: Locale.getDefault().country).uppercase(Locale.ROOT)
    }

    fun normalizeToE164Digits(rawNumber: String, countryIso: String = "IN"): String {
        val trimmed = rawNumber.trim()
        val digits = trimmed.filter { it.isDigit() }
        if (digits.length < 7) return ""
        if (trimmed.startsWith("+") || digits.length >= 11) {
            return digits.trimStart('0')
        }
        val cc = when (countryIso.uppercase(Locale.ROOT)) {
            "IN" -> "91"
            "US", "CA" -> "1"
            "GB" -> "44"
            "AU" -> "61"
            "AE" -> "971"
            "SG" -> "65"
            "DE" -> "49"
            "FR" -> "33"
            else -> "91"
        }
        val local = if (digits.length == 10) digits else digits.trimStart('0')
        return if (local.length == 10) "$cc$local" else digits
    }

    fun buildWhatsAppDeepLink(rawNumber: String, prefillText: String? = null, countryIso: String = "IN"): String? {
        val e164 = normalizeToE164Digits(rawNumber, countryIso)
        if (e164.length < 10) return null
        val encodedText = if (!prefillText.isNullOrBlank()) {
            "&text=${URLEncoder.encode(prefillText, "UTF-8")}"
        } else ""
        return "https://api.whatsapp.com/send?phone=$e164$encodedText"
    }

    fun tryLaunchFastDeepLink(context: Context, appQuery: String, searchOrQuery: String): Boolean {
        val app = appQuery.lowercase(Locale.ROOT)
        val q = searchOrQuery.trim()
        if (q.isEmpty()) return false
        val encoded = URLEncoder.encode(q, "UTF-8")
        val intent = when {
            app.contains("youtube") || app == "yt" ->
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$encoded")).setPackage("com.google.android.youtube")
            app.contains("play") || app.contains("store") ->
                Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=$encoded&c=apps")).setPackage("com.android.vending")
            app.contains("map") ->
                Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$encoded")).setPackage("com.google.android.apps.maps")
            app.contains("chrome") || app.contains("browser") ->
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$encoded")).setPackage("com.android.chrome")
            app.contains("spotify") ->
                Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:$encoded")).setPackage("com.spotify.music")
            app.contains("telegram") ->
                Intent(Intent.ACTION_VIEW, Uri.parse("tg://resolve?domain=$encoded")).setPackage("org.telegram.messenger")
            app.contains("instagram") || app == "insta" ->
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.instagram.com/$encoded/")).setPackage("com.instagram.android")
            else -> null
        } ?: return false
        return launchIntentSafely(context, intent)
    }

    @SuppressLint("MissingPermission")
    suspend fun toggleConnectivity(
        context: Context,
        target: ConnectivityTarget,
        turnOn: Boolean? = null
    ): ToolExecutionResult = when (target) {
        ConnectivityTarget.WIFI -> toggleWifi(context, turnOn)
        ConnectivityTarget.MOBILE_DATA -> toggleMobileData(context, turnOn)
        ConnectivityTarget.HOTSPOT -> toggleHotspot(context, turnOn)
        ConnectivityTarget.BLUETOOTH -> toggleBluetooth(context, turnOn)
        ConnectivityTarget.LOCATION -> toggleLocation(context, turnOn)
    }

    @SuppressLint("MissingPermission")
    suspend fun toggleWifi(context: Context, turnOn: Boolean? = null): ToolExecutionResult {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val hasWifiStatePerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_WIFI_STATE
        ) == PackageManager.PERMISSION_GRANTED

        val currentEnabled: Boolean? = if (wm != null && hasWifiStatePerm) {
            try {
                wm.isWifiEnabled
            } catch (_: Exception) {
                null
            }
        } else null

        if (turnOn != null && currentEnabled != null && currentEnabled == turnOn) {
            return ToolExecutionResult(true, if (turnOn) "Wi-Fi is already on." else "Wi-Fi is already off.")
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && wm != null) {
            val desired = turnOn ?: !(currentEnabled ?: false)
            val changed = try {
                @Suppress("DEPRECATION")
                wm.setWifiEnabled(desired)
            } catch (_: Exception) {
                false
            }
            if (changed) {
                return ToolExecutionResult(true, if (desired) "Wi-Fi turned on." else "Wi-Fi turned off.")
            }
        }

        val panelIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
        } else {
            Intent(Settings.ACTION_WIFI_SETTINGS)
        }

        val opened = startActivityWithFallback(
            context = context,
            primary = panelIntent,
            fallback = Intent(Settings.ACTION_WIFI_SETTINGS)
        )
        if (!opened) return ToolExecutionResult(false, "Unable to open Wi-Fi settings on this device.")

        if (VesperAccessibilityService.isServiceActive()) {
            delay(850L)
            val a11y = VesperAccessibilityService.instance
            val toggled = a11y != null && (a11y.clickByTextOrId("Wi-Fi") || a11y.clickByTextOrId("Internet"))
            if (toggled) {
                val hint = when (turnOn) {
                    true -> "on"
                    false -> "off"
                    null -> "toggled"
                }
                return ToolExecutionResult(true, "Opened Internet panel and switched Wi-Fi ($hint).")
            }
        }
        return ToolExecutionResult(true, "Opened Internet panel so you can toggle Wi-Fi.")
    }

    suspend fun toggleMobileData(context: Context, turnOn: Boolean? = null): ToolExecutionResult {
        val primary = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
        } else {
            Intent(Settings.ACTION_DATA_ROAMING_SETTINGS)
        }

        val opened = startActivityWithFallback(
            context = context,
            primary = primary,
            fallback = Intent(Settings.ACTION_WIRELESS_SETTINGS)
        )
        if (!opened) return ToolExecutionResult(false, "Unable to open mobile network settings.")

        if (VesperAccessibilityService.isServiceActive()) {
            delay(850L)
            val a11y = VesperAccessibilityService.instance
            val clicked = a11y != null && (
                a11y.clickByTextOrId("Mobile data") ||
                    a11y.clickByTextOrId("Cellular") ||
                    a11y.clickByTextOrId("SIM")
                )
            if (clicked) {
                val hint = when (turnOn) {
                    true -> "on"
                    false -> "off"
                    null -> "toggled"
                }
                return ToolExecutionResult(true, "Opened Internet panel and tapped Mobile data ($hint).")
            }
        }
        return ToolExecutionResult(true, "Opened Internet panel for Mobile data controls.")
    }

    suspend fun toggleHotspot(context: Context, turnOn: Boolean? = null): ToolExecutionResult {
        val tetherIntent = Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings")
        val opened = startActivityWithFallback(
            context = context,
            primary = tetherIntent,
            fallback = Intent(Settings.ACTION_WIRELESS_SETTINGS)
        )
        if (!opened) return ToolExecutionResult(false, "Unable to open Hotspot & Tethering settings.")

        if (VesperAccessibilityService.isServiceActive()) {
            delay(850L)
            val a11y = VesperAccessibilityService.instance
            val clicked = a11y != null && (
                a11y.clickByTextOrId("Wi-Fi hotspot") ||
                    a11y.clickByTextOrId("Portable hotspot") ||
                    a11y.clickByTextOrId("Personal hotspot") ||
                    a11y.clickByTextOrId("Hotspot")
                )
            if (clicked) {
                val hint = when (turnOn) {
                    true -> "on"
                    false -> "off"
                    null -> "toggled"
                }
                return ToolExecutionResult(true, "Opened Hotspot settings and tapped Hotspot ($hint).")
            }
        }
        return ToolExecutionResult(true, "Opened Hotspot settings.")
    }

    @SuppressLint("MissingPermission")
    suspend fun toggleBluetooth(context: Context, turnOn: Boolean? = null): ToolExecutionResult {
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = bm?.adapter ?: return ToolExecutionResult(false, "Bluetooth hardware isn't available.")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !PermissionManager.arePermissionsGranted(context, listOf(Manifest.permission.BLUETOOTH_CONNECT))
        ) {
            return ToolExecutionResult(
                success = false,
                message = "Bluetooth & Nearby permission is off. Enable it in Permissions to control Bluetooth.",
                missingPermission = "Bluetooth & Nearby"
            )
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            val desired = turnOn ?: !adapter.isEnabled
            val ok = try {
                @Suppress("DEPRECATION")
                if (desired) adapter.enable() else adapter.disable()
            } catch (_: Exception) {
                false
            }
            if (ok) {
                return ToolExecutionResult(true, if (desired) "Bluetooth turned on." else "Bluetooth turned off.")
            }
        } else if (turnOn == true && !adapter.isEnabled) {
            val launched = launchIntentSafely(context, Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            if (launched) return ToolExecutionResult(true, "Prompted to turn Bluetooth on.")
        }

        val opened = startActivityWithFallback(
            context,
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        if (!opened) return ToolExecutionResult(false, "Unable to open Bluetooth settings.")
        if (VesperAccessibilityService.isServiceActive()) {
            delay(800L)
            VesperAccessibilityService.instance?.clickByTextOrId("Bluetooth")
        }
        return ToolExecutionResult(true, "Opened Bluetooth settings.")
    }

    suspend fun toggleLocation(context: Context, turnOn: Boolean? = null): ToolExecutionResult {
        val opened = startActivityWithFallback(
            context,
            Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        if (!opened) return ToolExecutionResult(false, "Unable to open Location settings.")
        if (VesperAccessibilityService.isServiceActive()) {
            delay(800L)
            val toggled = VesperAccessibilityService.instance?.let {
                it.clickByTextOrId("Use location") || it.clickByTextOrId("Location")
            } == true
            if (toggled) {
                val hint = when (turnOn) {
                    true -> "on"
                    false -> "off"
                    null -> "toggled"
                }
                return ToolExecutionResult(true, "Opened Location settings and toggled Location ($hint).")
            }
        }
        return ToolExecutionResult(true, "Opened Location settings.")
    }

    private fun startActivityWithFallback(
        context: Context,
        primary: Intent,
        fallback: Intent
    ): Boolean {
        if (launchIntentSafely(context, primary)) return true
        return launchIntentSafely(context, fallback)
    }

    fun setBrightness(context: Context, percent: Int): ToolExecutionResult {
        if (!Settings.System.canWrite(context)) {
            return ToolExecutionResult(
                success = false,
                message = "Modify System Settings permission is off. Enable it to adjust brightness.",
                missingPermission = "Modify System Settings"
            )
        }
        val clamped = percent.coerceIn(5, 100)
        val raw = ((clamped / 100f) * 255f).toInt().coerceIn(10, 255)
        return try {
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, raw)
            ToolExecutionResult(true, "Brightness set to $clamped%.")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Unable to change brightness: ${e.message ?: "error"}")
        }
    }

    fun toggleAutoRotate(context: Context, enabled: Boolean): ToolExecutionResult {
        if (!Settings.System.canWrite(context)) {
            return ToolExecutionResult(
                success = false,
                message = "Modify System Settings permission is off. Enable it to toggle auto-rotate.",
                missingPermission = "Modify System Settings"
            )
        }
        return try {
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.ACCELEROMETER_ROTATION,
                if (enabled) 1 else 0
            )
            ToolExecutionResult(true, if (enabled) "Auto-rotate turned on." else "Auto-rotate turned off.")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Unable to update auto-rotate: ${e.message ?: "error"}")
        }
    }

    fun setVolume(context: Context, streamName: String, percent: Int): ToolExecutionResult {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val clamped = percent.coerceIn(0, 100)
        val stream = when (streamName.lowercase(Locale.ROOT)) {
            "ring", "ringer" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "call", "voice" -> AudioManager.STREAM_VOICE_CALL
            "notification", "notifications" -> AudioManager.STREAM_NOTIFICATION
            else -> AudioManager.STREAM_MUSIC
        }
        return try {
            val max = audio.getStreamMaxVolume(stream)
            val level = ((clamped / 100f) * max).toInt().coerceIn(0, max)
            audio.setStreamVolume(stream, level, AudioManager.FLAG_SHOW_UI)
            ToolExecutionResult(true, "Set ${streamName.ifBlank { "media" }} volume to $clamped%.")
        } catch (_: SecurityException) {
            ToolExecutionResult(
                success = false,
                message = "Do Not Disturb Access permission is required to adjust ringer volume.",
                missingPermission = "Do Not Disturb Access"
            )
        } catch (e: Exception) {
            ToolExecutionResult(false, "Unable to adjust volume: ${e.message ?: "error"}")
        }
    }

    fun mediaControl(context: Context, action: MediaAction): ToolExecutionResult {
        val keyCode = when (action) {
            MediaAction.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaAction.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaAction.PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            MediaAction.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaAction.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        return try {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val now = android.os.SystemClock.uptimeMillis()
            audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
            val desc = when (action) {
                MediaAction.PLAY -> "Resumed media playback."
                MediaAction.PAUSE -> "Paused media playback."
                MediaAction.PLAY_PAUSE -> "Toggled media playback."
                MediaAction.NEXT -> "Skipped to next track."
                MediaAction.PREVIOUS -> "Went back to previous track."
            }
            ToolExecutionResult(true, desc)
        } catch (e: Exception) {
            ToolExecutionResult(false, "Unable to control media: ${e.message ?: "error"}")
        }
    }

    fun setDndMode(context: Context, mode: String): ToolExecutionResult {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (!nm.isNotificationPolicyAccessGranted) {
            return ToolExecutionResult(
                success = false,
                message = "Do Not Disturb Access permission is off. Enable it to switch silent, vibrate, ring, or DND.",
                missingPermission = "Do Not Disturb Access"
            )
        }
        return try {
            when (mode.lowercase(Locale.ROOT)) {
                "dnd", "on", "priority" -> {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                    ToolExecutionResult(true, "Do Not Disturb turned on.")
                }
                "silent", "mute" -> {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
                    audio.ringerMode = AudioManager.RINGER_MODE_SILENT
                    ToolExecutionResult(true, "Phone switched to silent mode.")
                }
                "vibrate" -> {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                    ToolExecutionResult(true, "Phone switched to vibrate mode.")
                }
                else -> {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                    audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
                    ToolExecutionResult(true, "Normal ring mode restored.")
                }
            }
        } catch (e: Exception) {
            ToolExecutionResult(false, "Unable to update sound mode: ${e.message ?: "error"}")
        }
    }

    fun toggleFlashlight(context: Context, turnOn: Boolean): ToolExecutionResult {
        if (!PermissionManager.arePermissionsGranted(context, listOf(Manifest.permission.CAMERA))) {
            return ToolExecutionResult(
                success = false,
                message = "Camera & Flashlight permission is off. Enable it to control the torch.",
                missingPermission = "Camera & Flashlight"
            )
        }
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val torchCameraId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return ToolExecutionResult(false, "No flashlight hardware detected on this device.")
            cm.setTorchMode(torchCameraId, turnOn)
            ToolExecutionResult(true, if (turnOn) "Flashlight turned on." else "Flashlight turned off.")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Unable to toggle flashlight: ${e.message ?: "error"}")
        }
    }

    fun setAlarm(context: Context, hour: Int, minute: Int, label: String): ToolExecutionResult {
        val h = hour.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, h)
            putExtra(AlarmClock.EXTRA_MINUTES, m)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.take(60))
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        }
        val launched = launchIntentSafely(context, intent)
        return if (launched) {
            val hh = if (h == 0) 12 else if (h > 12) h - 12 else h
            val amPm = if (h < 12) "AM" else "PM"
            val mm = m.toString().padStart(2, '0')
            ToolExecutionResult(true, "Alarm set for $hh:$mm $amPm${if (label.isNotBlank()) " ($label)" else ""}.")
        } else {
            ToolExecutionResult(false, "No clock app available to set an alarm.")
        }
    }

    fun setTimer(context: Context, seconds: Int, label: String = ""): ToolExecutionResult {
        val clamped = seconds.coerceIn(1, 86_400)
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, clamped)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.take(60))
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        }
        val launched = launchIntentSafely(context, intent)
        return if (launched) {
            val mins = clamped / 60
            val secs = clamped % 60
            val formatted = when {
                mins > 0 && secs > 0 -> "${mins}m ${secs}s"
                mins > 0 -> "${mins}m"
                else -> "${secs}s"
            }
            ToolExecutionResult(true, "Timer started for $formatted${if (label.isNotBlank()) " ($label)" else ""}.")
        } else {
            ToolExecutionResult(false, "No clock app available to start a timer.")
        }
    }

    fun getActiveNotifications(context: Context, appFilter: String? = null): ToolExecutionResult {
        if (!PermissionManager.isNotificationAccessEnabled(context)) {
            return ToolExecutionResult(
                success = false,
                message = "Notification Access is off. Enable it in Permissions to read active notifications.",
                missingPermission = "Notification Access"
            )
        }
        val list = VesperNotificationService.readNotifications(appFilter)
        if (list.isEmpty()) {
            val target = appFilter?.takeIf { it.isNotBlank() }?.let { " from $it" }.orEmpty()
            return ToolExecutionResult(true, "No active notifications$target right now.")
        }
        val summary = list.take(8).joinToString("\n") { n ->
            val replyTag = if (n.canReply) " [can reply]" else ""
            "• [${n.id}] ${n.appName} — ${n.sender}: ${n.message}$replyTag"
        }
        return ToolExecutionResult(true, "Active notifications:\n$summary")
    }

    fun dismissNotificationById(context: Context, id: String): ToolExecutionResult {
        if (!PermissionManager.isNotificationAccessEnabled(context)) {
            return ToolExecutionResult(false, "Notification Access is off.", "Notification Access")
        }
        return if (VesperNotificationService.dismissNotification(id)) {
            ToolExecutionResult(true, "Notification dismissed.")
        } else {
            ToolExecutionResult(false, "Couldn't dismiss notification (it may already be cleared).")
        }
    }

    fun replyNotificationById(context: Context, id: String, text: String): ToolExecutionResult {
        if (!PermissionManager.isNotificationAccessEnabled(context)) {
            return ToolExecutionResult(false, "Notification Access is off.", "Notification Access")
        }
        return if (VesperNotificationService.replyToNotification(id, text)) {
            ToolExecutionResult(true, "Reply sent.")
        } else {
            ToolExecutionResult(false, "Couldn't send quick reply for that notification.")
        }
    }
}
