package com.vesper.assistant.core.voice_engine

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.vesper.assistant.MainActivity
import com.vesper.assistant.R

/**
 * Dedicated microphone ForegroundService keeping VESPER's live voice WebSocket
 * and AudioRecord/AudioTrack pipeline alive when VESPER launches or operates
 * other apps in the background.
 *
 * API 34+ safety: verifies RECORD_AUDIO grant BEFORE starting with FOREGROUND_SERVICE_TYPE_MICROPHONE.
 * Call coexistence: observes TelephonyCallback (API 31+) / PhoneStateListener (<31) and pauses
 * voice automatically during incoming/active GSM calls, resuming when the call ends.
 */
class VesperVoiceForegroundService : Service() {

    private var telephonyManager: TelephonyManager? = null
    private var telephonyCallback: Any? = null
    @Suppress("DEPRECATION")
    private var legacyPhoneListener: PhoneStateListener? = null
    private var lastInCallState: Boolean = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        ensureNotificationChannel()
        registerCallStateObserver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_END_CALL -> {
                endCallListener?.invoke()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val statusText = intent?.getStringExtra(EXTRA_STATUS_TEXT)
                    ?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.call_listening)
                startForegroundCompat(statusText)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        unregisterCallStateObserver()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun startForegroundCompat(statusText: String) {
        val notification = buildNotification(statusText)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                if (hasRecordAudioPermission()) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    )
                } else {
                    // API 34+ throws SecurityException if FOREGROUND_SERVICE_TYPE_MICROPHONE is used without RECORD_AUDIO.
                    stopSelf()
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (hasRecordAudioPermission()) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Exception) {
            // Keep app responsive even if OS denies background FGS promotion
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerCallStateObserver() {
        val hasPhonePerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPhonePerm) return

        val tm = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
        telephonyManager = tm

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) {
                        handleCallState(state)
                    }
                }
                tm.registerTelephonyCallback(mainExecutor, cb)
                telephonyCallback = cb
            } else {
                @Suppress("DEPRECATION")
                val listener = object : PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                        handleCallState(state)
                    }
                }
                @Suppress("DEPRECATION")
                tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
                legacyPhoneListener = listener
            }
        } catch (_: Exception) {
        }
    }

    private fun unregisterCallStateObserver() {
        val tm = telephonyManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (telephonyCallback as? TelephonyCallback)?.let { tm.unregisterTelephonyCallback(it) }
                telephonyCallback = null
            } else {
                @Suppress("DEPRECATION")
                legacyPhoneListener?.let { tm.listen(it, PhoneStateListener.LISTEN_NONE) }
                legacyPhoneListener = null
            }
        } catch (_: Exception) {
        }
    }

    private fun handleCallState(telephonyState: Int) {
        val audio = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val inCall = telephonyState != TelephonyManager.CALL_STATE_IDLE ||
            audio?.mode == AudioManager.MODE_IN_CALL ||
            audio?.mode == AudioManager.MODE_RINGTONE
        if (inCall != lastInCallState) {
            lastInCallState = inCall
            phoneCallStateListener?.invoke(inCall)
            if (inCall) {
                startForegroundCompat(getString(R.string.voice_fgs_in_call))
            }
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val endCallIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, VesperVoiceForegroundService::class.java).apply {
                action = ACTION_END_CALL
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle(getString(R.string.voice_fgs_title))
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent)
            .addAction(0, getString(R.string.voice_fgs_end_call), endCallIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.voice_fgs_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }
    }

    companion object {
        private const val CHANNEL_ID = "vesper_live_voice"
        private const val NOTIFICATION_ID = 4202
        private const val ACTION_START_OR_UPDATE = "com.vesper.assistant.action.VOICE_FGS_START"
        private const val ACTION_END_CALL = "com.vesper.assistant.action.VOICE_FGS_END_CALL"
        private const val ACTION_STOP = "com.vesper.assistant.action.VOICE_FGS_STOP"
        private const val EXTRA_STATUS_TEXT = "extra_status_text"

        @Volatile
        private var instance: VesperVoiceForegroundService? = null

        @Volatile
        private var endCallListener: (() -> Unit)? = null

        @Volatile
        private var phoneCallStateListener: ((inCall: Boolean) -> Unit)? = null

        fun setOnEndCallRequested(listener: (() -> Unit)?) {
            endCallListener = listener
        }

        fun setOnPhoneCallStateChanged(listener: ((inCall: Boolean) -> Unit)?) {
            phoneCallStateListener = listener
        }

        /**
         * Kept as a safe no-op for caller compatibility. External media must never gate live mic capture;
         * only OfflineCommandRouter pauses local auto-triggers while isExternalMediaPlaying(context) is true.
         */
        fun setOnExternalMediaPlaybackChanged(@Suppress("UNUSED_PARAMETER") listener: ((playing: Boolean) -> Unit)?) {
            // No-op by design.
        }

        fun isExternalMediaPlaying(context: Context): Boolean = try {
            val audio = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            audio?.isMusicActive == true
        } catch (_: Exception) {
            false
        }

        /**
         * Pure helper classifying external media playback usages (YouTube, Spotify, Reels, Chrome video).
         * Ignores USAGE_VOICE_COMMUNICATION so VESPER's own voice track does not self-trigger.
         */
        fun isExternalMediaUsage(usage: Int?): Boolean = when (usage) {
            AudioAttributes.USAGE_MEDIA,
            AudioAttributes.USAGE_GAME,
            AudioAttributes.USAGE_UNKNOWN -> true
            else -> false
        }

        fun isRunning(): Boolean = instance != null

        /**
         * Android 15+ FGS microphone eligibility guard: requires RECORD_AUDIO AND
         * either foreground activity state, SYSTEM_ALERT_WINDOW overlay exemption, or an already running FGS.
         */
        fun canStartMicrophoneFgs(
            hasRecordAudio: Boolean,
            isAppInForeground: Boolean,
            hasOverlayPermission: Boolean,
            isServiceAlreadyRunning: Boolean
        ): Boolean = hasRecordAudio && (isAppInForeground || hasOverlayPermission || isServiceAlreadyRunning)

        fun startOrUpdate(
            context: Context,
            statusText: String,
            isAppInForeground: Boolean = true
        ) {
            val appCtx = context.applicationContext
            val hasRecordAudio = ContextCompat.checkSelfPermission(
                appCtx,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val hasOverlay = android.provider.Settings.canDrawOverlays(appCtx)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                !canStartMicrophoneFgs(
                    hasRecordAudio = hasRecordAudio,
                    isAppInForeground = isAppInForeground,
                    hasOverlayPermission = hasOverlay,
                    isServiceAlreadyRunning = instance != null
                )
            ) {
                return
            }
            val intent = Intent(appCtx, VesperVoiceForegroundService::class.java).apply {
                action = ACTION_START_OR_UPDATE
                putExtra(EXTRA_STATUS_TEXT, statusText)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(intent)
                } else {
                    appCtx.startService(intent)
                }
            } catch (_: Exception) {
                // Non-fatal fallback if OS blocks service start
            }
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            if (instance != null) {
                val intent = Intent(appCtx, VesperVoiceForegroundService::class.java).apply {
                    action = ACTION_STOP
                }
                try {
                    appCtx.startService(intent)
                } catch (_: Exception) {
                    try {
                        appCtx.stopService(Intent(appCtx, VesperVoiceForegroundService::class.java))
                    } catch (_: Exception) {
                    }
                }
            } else {
                try {
                    appCtx.stopService(Intent(appCtx, VesperVoiceForegroundService::class.java))
                } catch (_: Exception) {
                }
            }
        }
    }
}
