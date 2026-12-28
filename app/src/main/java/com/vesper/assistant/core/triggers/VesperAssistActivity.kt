package com.vesper.assistant.core.triggers

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.vesper.assistant.MainActivity

/**
 * Lightweight transparent entry activity for Android's Default Digital Assistant gesture
 * (`android.intent.action.ASSIST` / `android.intent.action.VOICE_COMMAND`).
 * Immediately launches VESPER into Active Voice mode from anywhere on the phone.
 */
class VesperAssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_START_VOICE_DIRECT, true)
        }
        startActivity(launchIntent)
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        const val EXTRA_START_VOICE_DIRECT = "com.vesper.assistant.extra.START_VOICE_DIRECT"
    }
}
