package com.vesper.assistant.core.voice_engine

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

enum class CueType {
    LISTEN_START,
    TASK_DONE,
    TASK_ERROR
}

/**
 * Lightweight synthesized PCM earcon player (<120ms tones) via AudioTrack.
 * Honors user preference (`soundCuesEnabled`), Android silent/vibrate ringer modes,
 * and Do Not Disturb interruption filters. Zero ToneGenerator or TextToSpeech usage.
 */
object AudioCuePlayer {

    private const val SAMPLE_RATE = 24_000
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "vesper-cue-player").apply { isDaemon = true }
    }

    fun playCue(
        context: Context,
        type: CueType,
        soundCuesEnabled: Boolean
    ) {
        if (!soundCuesEnabled) return
        val appContext = context.applicationContext
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val ringerMode = am?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
        val interruptionFilter = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
        } else {
            NotificationManager.INTERRUPTION_FILTER_ALL
        }
        if (!shouldPlayCue(soundCuesEnabled, ringerMode, interruptionFilter)) return

        executor.execute {
            playSynchronously(type)
        }
    }

    private fun playSynchronously(type: CueType) {
        val pcm = synthesizePcm(type)
        if (pcm.isEmpty()) return
        val byteCount = pcm.size * 2
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        var track: AudioTrack? = null
        try {
            track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(byteCount)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            if (track.state != AudioTrack.STATE_INITIALIZED) return
            track.write(pcm, 0, pcm.size)
            track.play()
            val sleepMs = (pcm.size * 1000L / SAMPLE_RATE) + 20L
            Thread.sleep(sleepMs)
        } catch (_: Throwable) {
            // Gracefully ignore when audio device is unavailable (e.g. headless/emulator)
        } finally {
            runCatching { track?.stop() }
            runCatching { track?.release() }
        }
    }

    /**
     * Synthesizes a short (<120ms), click-free PCM-16 tone envelope.
     */
    fun synthesizePcm(type: CueType): ShortArray {
        val durationMs = when (type) {
            CueType.LISTEN_START -> 80
            CueType.TASK_DONE -> 105
            CueType.TASK_ERROR -> 110
        }
        val sampleCount = (SAMPLE_RATE * durationMs) / 1000
        val out = ShortArray(sampleCount)
        val half = sampleCount / 2
        val amplitude = 0.24 * Short.MAX_VALUE

        for (i in 0 until sampleCount) {
            val freqHz = when (type) {
                CueType.LISTEN_START -> if (i < half) 660.0 else 880.0
                CueType.TASK_DONE -> if (i < half) 587.33 else 880.0
                CueType.TASK_ERROR -> if (i < half) 330.0 else 246.94
            }
            val segLen = if (i < half) half else (sampleCount - half)
            val segIdx = if (i < half) i else (i - half)
            val env = 0.5 * (1.0 - cos(2.0 * PI * segIdx / segLen.coerceAtLeast(1)))
            val sample = sin(2.0 * PI * freqHz * i / SAMPLE_RATE) * amplitude * env
            out[i] = sample.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    /**
     * Pure deterministic gate honoring user toggle, ringer mode, and Do Not Disturb.
     */
    fun shouldPlayCue(
        soundCuesEnabled: Boolean,
        ringerMode: Int,
        interruptionFilter: Int
    ): Boolean {
        if (!soundCuesEnabled) return false
        if (ringerMode == AudioManager.RINGER_MODE_SILENT ||
            ringerMode == AudioManager.RINGER_MODE_VIBRATE
        ) {
            return false
        }
        if (interruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            interruptionFilter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        ) {
            return false
        }
        return true
    }
}
