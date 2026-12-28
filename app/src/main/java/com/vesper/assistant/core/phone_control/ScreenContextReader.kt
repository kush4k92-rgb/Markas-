package com.vesper.assistant.core.phone_control

import android.content.Context
import com.vesper.assistant.core.config.ConfigRepository
import com.vesper.assistant.core.config.UsageTracker
import com.vesper.assistant.core.privacy.PrivacyShieldRepository
import org.json.JSONObject

data class ScreenContextResult(
    val success: Boolean,
    val packageName: String = "",
    val readableText: String = "",
    val screenshotBase64: String? = null,
    val blockedByPrivacyShield: Boolean = false,
    val visionCapReached: Boolean = false
)

/**
 * Fast read-only "Ask About This Screen" extractor.
 * Pulls clean readable text from the active foreground app (WhatsApp, Gmail, Chrome, PDFs, SMS, popups)
 * without touching or modifying anything on screen.
 * Strictly enforces Privacy Shield and the Daily Vision Screenshot Cap.
 */
object ScreenContextReader {

    suspend fun readCurrentScreen(
        context: Context,
        includeScreenshot: Boolean = false
    ): ScreenContextResult {
        val a11y = VesperAccessibilityService.instance
            ?: return ScreenContextResult(
                success = false,
                readableText = "Accessibility service is not enabled yet. Please grant Accessibility in Settings → Custom App → Permissions."
            )

        val perception = a11y.perceiveScreen(maxNodes = 65)
        val pkg = perception.packageName
        val shield = PrivacyShieldRepository.getInstance(context)
        if (shield.isProtected(pkg)) {
            return ScreenContextResult(
                success = false,
                packageName = pkg,
                readableText = PrivacyShieldRepository.BLOCKED_MESSAGE,
                blockedByPrivacyShield = true
            )
        }

        val cleanText = extractReadableTextFromTreeJson(perception.jsonSnapshot)
        var screenshotB64: String? = null
        var capReached = false

        if (includeScreenshot) {
            val usage = UsageTracker.getInstance(context)
            val dailyCap = ConfigRepository(context).config.value.visionDailyCap
            if (usage.canCaptureVisionScreenshot(dailyCap)) {
                when (val cap = a11y.captureScreenResult(maxWidth = 720, quality = 65)) {
                    is ScreenCaptureResult.Success -> {
                        screenshotB64 = cap.base64Jpeg
                        usage.recordVisionScreenshot()
                    }
                    ScreenCaptureResult.SecureScreenBlocked -> {
                        return ScreenContextResult(
                            success = false,
                            packageName = pkg,
                            readableText = PrivacyShieldRepository.BLOCKED_MESSAGE,
                            blockedByPrivacyShield = true
                        )
                    }
                    else -> {}
                }
            } else {
                capReached = true
            }
        }

        return ScreenContextResult(
            success = true,
            packageName = pkg,
            readableText = cleanText.ifBlank { "No readable text found on the current screen ($pkg)." },
            screenshotBase64 = screenshotB64,
            visionCapReached = capReached
        )
    }

    /** Pure JSON-to-text formatter safe for JVM/Robolectric unit testing. */
    fun extractReadableTextFromTreeJson(treeJson: String, maxChars: Int = 2200): String {
        return try {
            val root = JSONObject(treeJson)
            val pkg = root.optString("package")
            val nodes = root.optJSONArray("nodes") ?: return ""
            val seen = LinkedHashSet<String>()
            for (i in 0 until nodes.length()) {
                val n = nodes.optJSONObject(i) ?: continue
                val text = n.optString("text").trim()
                val desc = n.optString("desc").trim()
                if (text.isNotEmpty()) seen.add(text)
                if (desc.isNotEmpty() && desc != text) seen.add(desc)
            }
            val header = if (pkg.isNotBlank()) "App: $pkg\n" else ""
            val body = seen.joinToString("\n")
            (header + body).take(maxChars).trim()
        } catch (_: Exception) {
            ""
        }
    }
}
