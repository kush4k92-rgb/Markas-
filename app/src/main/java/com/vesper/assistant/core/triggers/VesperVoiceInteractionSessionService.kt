package com.vesper.assistant.core.triggers

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import com.vesper.assistant.MainActivity

/**
 * Android VoiceInteractionSessionService invoked when the system assistant gesture
 * (power button hold or corner swipe) triggers VESPER from anywhere on the phone.
 */
class VesperVoiceInteractionSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession =
        VesperVoiceInteractionSession(this)
}

private class VesperVoiceInteractionSession(
    private val serviceContext: Context
) : VoiceInteractionSession(serviceContext) {

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val launchIntent = Intent(serviceContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(VesperAssistActivity.EXTRA_START_VOICE_DIRECT, true)
        }
        runCatching {
            serviceContext.startActivity(launchIntent)
        }
        finish()
    }
}
