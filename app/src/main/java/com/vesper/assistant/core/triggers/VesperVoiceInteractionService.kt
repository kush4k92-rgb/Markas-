package com.vesper.assistant.core.triggers

import android.service.voice.VoiceInteractionService

/**
 * Android Default Digital Assistant service allowing users to select VESPER
 * under Settings -> Apps -> Default apps -> Digital assistant app.
 */
class VesperVoiceInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
    }
}
