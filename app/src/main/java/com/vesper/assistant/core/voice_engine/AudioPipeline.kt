package com.vesper.assistant.core.voice_engine

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.PlaybackParams
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Full-duplex PCM audio pipeline with hardware AEC, NoiseSuppressor,
 * 16kHz/24kHz mic capture, 24kHz streaming playback, and zero-latency barge-in flush.
 */
class AudioPipeline(
    context: Context,
    private val inputSampleRate: Int,
    private val outputSampleRate: Int = 24000,
    private val onMicChunk: (pcm16Bytes: ByteArray, rms: Float) -> Unit,
    private val onOutputAmplitude: (rms: Float) -> Unit
) {
    private val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var audioTrack: AudioTrack? = null

    private var recordJob: Job? = null
    private var playbackJob: Job? = null
    private val playbackQueue = Channel<ByteArray>(capacity = 256)

    private val isMuted = AtomicBoolean(false)
    private val isCallPaused = AtomicBoolean(false)
    private val isReleased = AtomicBoolean(false)
    private val playbackGeneration = AtomicInteger(0)
    private val trackLock = Any()
    @Volatile private var currentVolume: Float = 1.0f
    @Volatile private var currentSpeed: Float = 1.0f
    @Volatile private var lastAppliedSpeed: Float = 1.0f
    private var previousAudioMode: Int = AudioManager.MODE_NORMAL
    private var previousSpeakerphone: Boolean = false
    private var audioModeConfigured = false
    private var bluetoothScoStarted = false
    private var deviceCallbackRegistered = false
    private var audioFocusRequest: AudioFocusRequest? = null
    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { _ -> }
    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            if (!isReleased.get() && !isCallPaused.get() && audioModeConfigured) {
                applyPreferredAudioRoute()
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            if (!isReleased.get() && !isCallPaused.get() && audioModeConfigured) {
                applyPreferredAudioRoute()
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (isReleased.get()) return false
        configureCommunicationAudioMode()

        val minRecordBuffer = AudioRecord.getMinBufferSize(
            inputSampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minRecordBuffer <= 0) {
            restoreAudioMode()
            return false
        }

        val recordBufferSize = maxOf(minRecordBuffer * 2, inputSampleRate / 5 * 2)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                inputSampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                recordBufferSize
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize AudioRecord", e)
            restoreAudioMode()
            return false
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            restoreAudioMode()
            return false
        }
        audioRecord = recorder
        attachAudioEffects(recorder.audioSessionId)

        val minTrackBuffer = AudioTrack.getMinBufferSize(
            outputSampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val trackBufferSize = maxOf(minTrackBuffer * 2, outputSampleRate / 4 * 2)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(outputSampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(trackBufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize AudioTrack", e)
            release()
            return false
        }

        synchronized(trackLock) {
            audioTrack = track
            applyTrackVolumeLocked(track, currentVolume)
            track.play()
            lastAppliedSpeed = 1.0f
            applyTrackSpeedLocked(track, currentSpeed)
        }
        recorder.startRecording()

        startPlaybackLoop(track)
        startRecordLoop(recorder)
        return true
    }

    private fun attachAudioEffects(sessionId: Int) {
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) {}
        try {
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) {}
    }

    @Suppress("DEPRECATION")
    private fun configureCommunicationAudioMode() {
        try {
            audioManager?.let { manager ->
                requestTransientCommunicationFocus(manager)
                previousAudioMode = manager.mode
                previousSpeakerphone = manager.isSpeakerphoneOn
                manager.mode = AudioManager.MODE_IN_COMMUNICATION
                audioModeConfigured = true
                if (!deviceCallbackRegistered) {
                    manager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
                    deviceCallbackRegistered = true
                }
                applyPreferredAudioRoute()
            }
        } catch (_: Exception) {}
    }

    @Suppress("DEPRECATION")
    private fun requestTransientCommunicationFocus(manager: AudioManager) {
        try {
            val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(audioFocusListener)
                    .build()
                audioFocusRequest = req
                manager.requestAudioFocus(req)
            } else {
                manager.requestAudioFocus(
                    audioFocusListener,
                    AudioManager.STREAM_VOICE_CALL,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                )
            }
            if (result == AudioManager.AUDIOFOCUS_REQUEST_FAILED) {
                Log.w(TAG, "AudioFocus request returned FAILED; continuing with hardware AEC routing.")
            }
        } catch (e: Exception) {
            Log.w(TAG, "AudioFocus request ignored: ${e.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun applyPreferredAudioRoute() {
        val manager = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val available = manager.availableCommunicationDevices
                val preferredType = pickPreferredCommunicationDeviceType(available.map { it.type })
                val target = available.firstOrNull { it.type == preferredType }
                if (target != null) {
                    manager.setCommunicationDevice(target)
                } else {
                    manager.clearCommunicationDevice()
                    manager.isSpeakerphoneOn = true
                }
            } else {
                val outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                val hasBt = outputs.any {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                }
                val hasWired = outputs.any {
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                        it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                }
                when {
                    hasBt -> {
                        if (!bluetoothScoStarted) {
                            manager.startBluetoothSco()
                            manager.isBluetoothScoOn = true
                            bluetoothScoStarted = true
                        }
                        manager.isSpeakerphoneOn = false
                    }
                    hasWired -> {
                        stopLegacySco(manager)
                        manager.isSpeakerphoneOn = false
                    }
                    else -> {
                        stopLegacySco(manager)
                        manager.isSpeakerphoneOn = true
                    }
                }
            }
        } catch (_: Exception) {}
    }

    @Suppress("DEPRECATION")
    private fun stopLegacySco(manager: AudioManager) {
        if (!bluetoothScoStarted) return
        try {
            manager.isBluetoothScoOn = false
            manager.stopBluetoothSco()
        } catch (_: Exception) {}
        bluetoothScoStarted = false
    }

    @Suppress("DEPRECATION")
    private fun restoreAudioMode() {
        if (!audioModeConfigured) return
        try {
            audioManager?.let { manager ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    audioFocusRequest?.let { req ->
                        try { manager.abandonAudioFocusRequest(req) } catch (_: Exception) {}
                    }
                    audioFocusRequest = null
                } else {
                    try { manager.abandonAudioFocus(audioFocusListener) } catch (_: Exception) {}
                }
                if (deviceCallbackRegistered) {
                    manager.unregisterAudioDeviceCallback(deviceCallback)
                    deviceCallbackRegistered = false
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    manager.clearCommunicationDevice()
                } else {
                    stopLegacySco(manager)
                }
                manager.isSpeakerphoneOn = previousSpeakerphone
                manager.mode = previousAudioMode
            }
        } catch (_: Exception) {
        } finally {
            audioModeConfigured = false
        }
    }

    private fun startRecordLoop(recorder: AudioRecord) {
        val chunkBytes = (inputSampleRate / 25) * 2
        recordJob = scope.launch {
            val buffer = ByteArray(chunkBytes)
            while (isActive && !isReleased.get()) {
                val read = try {
                    recorder.read(buffer, 0, buffer.size)
                } catch (_: Exception) {
                    break
                }
                if (read > 0) {
                    if (!shouldStreamMicChunk(isMuted.get(), isCallPaused.get())) {
                        onMicChunk(ByteArray(0), 0f)
                    } else {
                        val rms = computeNormalizedRms(buffer, read)
                        onMicChunk(buffer.copyOf(read), rms)
                    }
                }
            }
        }
    }

    private fun startPlaybackLoop(track: AudioTrack) {
        playbackJob = scope.launch {
            var currentGen = playbackGeneration.get()
            for (chunk in playbackQueue) {
                if (!isActive || isReleased.get()) break
                val latestGen = playbackGeneration.get()
                if (latestGen != currentGen) {
                    currentGen = latestGen
                    continue
                }
                onOutputAmplitude(computeNormalizedRms(chunk, chunk.size))
                try {
                    var offset = 0
                    while (offset < chunk.size && isActive && !isReleased.get()) {
                        if (playbackGeneration.get() != currentGen) {
                            currentGen = playbackGeneration.get()
                            break
                        }
                        val written = track.write(chunk, offset, chunk.size - offset)
                        if (written <= 0) break
                        offset += written
                    }
                } catch (_: Exception) {}
                if (playbackQueue.isEmpty) {
                    onOutputAmplitude(0f)
                }
            }
        }
    }

    fun enqueuePlayback(pcm16Bytes: ByteArray) {
        if (isReleased.get() || pcm16Bytes.isEmpty()) return
        if (playbackQueue.trySend(pcm16Bytes).isFailure) {
            playbackQueue.tryReceive()
            playbackQueue.trySend(pcm16Bytes)
        }
    }

    fun flushPlayback() {
        playbackGeneration.incrementAndGet()
        while (playbackQueue.tryReceive().isSuccess) {
            // Drain pending audio frames
        }
        synchronized(trackLock) {
            try {
                audioTrack?.let { track ->
                    if (track.state == AudioTrack.STATE_INITIALIZED) {
                        track.pause()
                        track.flush()
                        track.play()
                    }
                }
            } catch (_: Exception) {}
        }
        onOutputAmplitude(0f)
    }

    fun setMuted(muted: Boolean) {
        isMuted.set(muted)
    }

    fun setCallPaused(paused: Boolean) {
        isCallPaused.set(paused)
        if (paused) {
            flushPlayback()
            restoreAudioMode()
        } else if (!isReleased.get()) {
            configureCommunicationAudioMode()
        }
    }

    /**
     * Retained for interface compatibility. Live microphone streaming is never gated
     * by external media playback — hardware AEC handles echo cancellation while
     * OfflineCommandRouter independently pauses local auto-triggers during media playback.
     */
    fun setMediaEchoGuard(@Suppress("UNUSED_PARAMETER") enabled: Boolean) {
        // Intentionally no-op to prevent stuck "Listening..." during background audio.
    }

    fun setOutputVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        currentVolume = clamped
        synchronized(trackLock) {
            audioTrack?.let { applyTrackVolumeLocked(it, clamped) }
        }
    }

    fun setSpeechSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.75f, 1.50f)
        currentSpeed = clamped
        synchronized(trackLock) {
            audioTrack?.let { applyTrackSpeedLocked(it, clamped) }
        }
    }

    private fun applyTrackVolumeLocked(track: AudioTrack, volume: Float) {
        try {
            if (!isReleased.get() && track.state == AudioTrack.STATE_INITIALIZED) {
                track.setVolume(volume)
            }
        } catch (e: Exception) {
            Log.w(TAG, "AudioTrack volume update ignored: ${e.message}")
        }
    }

    private fun applyTrackSpeedLocked(track: AudioTrack, speed: Float) {
        if (kotlin.math.abs(speed - lastAppliedSpeed) < 0.005f) return
        try {
            if (!isReleased.get() &&
                track.state == AudioTrack.STATE_INITIALIZED &&
                track.playState == AudioTrack.PLAYSTATE_PLAYING
            ) {
                val params = PlaybackParams().apply {
                    this.speed = speed
                    this.pitch = 1.0f
                }
                track.playbackParams = params
                lastAppliedSpeed = speed
            }
        } catch (e: Exception) {
            Log.w(TAG, "AudioTrack speed update unsupported on device: ${e.message}")
        }
    }

    fun release() {
        if (!isReleased.compareAndSet(false, true)) return
        recordJob?.cancel()
        playbackJob?.cancel()
        playbackQueue.close()
        try { echoCanceler?.release() } catch (_: Exception) {}
        try { noiseSuppressor?.release() } catch (_: Exception) {}
        try {
            audioRecord?.apply {
                if (recordingState == AudioRecord.RECORDSTATE_RECORDING) stop()
                release()
            }
        } catch (_: Exception) {}
        synchronized(trackLock) {
            try {
                audioTrack?.apply {
                    if (playState == AudioTrack.PLAYSTATE_PLAYING) {
                        pause()
                        flush()
                        stop()
                    }
                    release()
                }
            } catch (_: Exception) {}
            audioTrack = null
        }
        echoCanceler = null
        noiseSuppressor = null
        audioRecord = null
        onOutputAmplitude(0f)
        restoreAudioMode()
        scope.cancel()
    }

    companion object {
        private const val TAG = "AudioPipeline"

        /**
         * Live voice mic streams continuously whenever the session is active,
         * unless manually muted or paused for an incoming/active cellular call.
         */
        fun shouldStreamMicChunk(isMuted: Boolean, isCallPaused: Boolean): Boolean =
            !isMuted && !isCallPaused

        /**
         * External media playback must never drop raw live voice mic frames.
         */
        fun shouldGateForExternalMedia(
            @Suppress("UNUSED_PARAMETER") externalMediaActive: Boolean,
            @Suppress("UNUSED_PARAMETER") rms: Float
        ): Boolean = false

        fun computeNormalizedRms(pcm16: ByteArray, length: Int): Float {
            val sampleCount = length / 2
            if (sampleCount <= 0) return 0f
            var sumSq = 0.0
            var i = 0
            while (i + 1 < length) {
                val sample = ((pcm16[i + 1].toInt() shl 8) or (pcm16[i].toInt() and 0xFF)).toShort()
                val normalized = sample / 32768.0
                sumSq += normalized * normalized
                i += 2
            }
            val rms = sqrt(sumSq / sampleCount).toFloat()
            return min(1f, rms * 3.8f)
        }

        /**
         * Pure priority selector for communication audio devices:
         * BLE Headset > Bluetooth SCO > USB Headset > Wired Headset > Speaker > Earpiece.
         */
        fun pickPreferredCommunicationDeviceType(availableTypes: List<Int>): Int? {
            if (availableTypes.isEmpty()) return null
            val priority = listOf(
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            )
            return priority.firstOrNull { it in availableTypes }
        }
    }
}
