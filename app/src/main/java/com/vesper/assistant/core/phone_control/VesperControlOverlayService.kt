package com.vesper.assistant.core.phone_control

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.vesper.assistant.MainActivity
import com.vesper.assistant.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

data class PendingConfirmation(
    val id: Long = System.currentTimeMillis(),
    val title: String,
    val detail: String,
    val actionLabel: String = "Allow"
)

/**
 * Foreground overlay service displaying:
 * 1. A non-focusable, non-touch-modal Deep Navy + Neon Cyan status pill with red STOP button
 *    (plus FLAG_KEEP_SCREEN_ON so display never dims/locks mid-workflow).
 * 2. Mandatory Allow / Cancel confirmation dialog before any sensitive/irreversible action.
 * 3. User Handover (Resume / Cancel) dialog on FLAG_SECURE / banking PIN / OTP screens.
 *
 * When Overlay permission is unavailable, both confirmation & handover safely fall back to
 * Compose in-app dialogs so safety gates are NEVER bypassed.
 */
class VesperControlOverlayService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var pillView: View? = null
    private var pillTextView: TextView? = null
    private var pillMuteBtn: TextView? = null
    private var modalOverlayView: View? = null
    private var quickTriggerView: View? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        instance = this
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                triggerStopFromUser()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_HIDE -> {
                removePill()
                removeModalOverlay()
                _isOverlayActive.value = false
                if (quickTriggerView == null) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_SHOW_TRIGGER -> {
                startForegroundCompat("Quick trigger ready")
                showQuickTriggerBubble()
            }
            ACTION_HIDE_TRIGGER -> {
                removeQuickTriggerBubble()
                if (pillView == null) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_CONFIRM_ALLOW -> {
                dismissConfirmationNotification(this)
                resolvePendingConfirmation(true)
                return START_NOT_STICKY
            }
            ACTION_CONFIRM_CANCEL -> {
                dismissConfirmationNotification(this)
                resolvePendingConfirmation(false)
                return START_NOT_STICKY
            }
            ACTION_SHOW_CONFIRMATION -> {
                val title = intent.getStringExtra(EXTRA_CONFIRM_TITLE) ?: getString(R.string.overlay_confirm_title)
                val detail = intent.getStringExtra(EXTRA_CONFIRM_DETAIL).orEmpty()
                val positiveLabel = intent.getStringExtra(EXTRA_POSITIVE_LABEL) ?: getString(R.string.overlay_action_allow)
                val negativeLabel = intent.getStringExtra(EXTRA_NEGATIVE_LABEL) ?: getString(R.string.overlay_action_cancel)
                val isHandover = intent.getBooleanExtra(EXTRA_IS_HANDOVER, false)
                startForegroundCompat(_activeStatusText.value ?: title)
                showOrUpdatePill(_activeStatusText.value ?: title)
                showFloatingDecisionCard(
                    title = title,
                    detail = detail,
                    positiveLabel = positiveLabel,
                    negativeLabel = negativeLabel,
                    onResult = { ok ->
                        if (isHandover) resolvePendingHandover(ok) else resolvePendingConfirmation(ok)
                    }
                )
            }
            else -> {
                val status = intent?.getStringExtra(EXTRA_STATUS_TEXT) ?: "Running..."
                startForegroundCompat(status)
                showOrUpdatePill(status)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        removePill()
        removeModalOverlay()
        removeQuickTriggerBubble()
        _isOverlayActive.value = false
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun startForegroundCompat(statusText: String) {
        val notification = buildNotification(statusText)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Exception) {
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, VesperControlOverlayService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(statusText)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.overlay_stop_button), stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.overlay_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }
    }

    private fun showOrUpdatePill(statusText: String) {
        mainHandler.post {
            _activeStatusText.value = statusText
            if (!Settings.canDrawOverlays(this)) return@post
            val wm = windowManager ?: return@post

            val existing = pillTextView
            if (pillView != null && existing != null) {
                existing.text = "VESPER • $statusText"
                applyMuteButtonStyle(pillMuteBtn, _isMicMuted.value)
                _isOverlayActive.value = true
                return@post
            }

            val container = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(24).toFloat()
                    setColor(Color.parseColor("#EE080E1A"))
                    setStroke(dp(1), Color.parseColor("#8832DFF5"))
                }
                elevation = dp(8).toFloat()
            }

            val dot = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#32DFF5"))
                }
            }

            val label = TextView(this).apply {
                text = "VESPER • $statusText"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(10)
                }
            }

            val muteBtn = TextView(this).apply {
                textSize = 11f
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
                applyMuteButtonStyle(this, _isMicMuted.value)
                setOnClickListener { muteToggleListener?.invoke() }
            }

            val stopBtn = TextView(this).apply {
                text = getString(R.string.overlay_stop_button)
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(Color.parseColor("#EF4444"))
                }
                setOnClickListener { triggerStopFromUser() }
            }

            container.addView(dot)
            container.addView(label)
            if (muteToggleListener != null) {
                container.addView(muteBtn)
            }
            container.addView(stopBtn)

            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val params = WindowManager.LayoutParams(
                resources.displayMetrics.widthPixels - dp(32),
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(42)
            }

            try {
                wm.addView(container, params)
                pillView = container
                pillTextView = label
                pillMuteBtn = muteBtn
                _isOverlayActive.value = true
            } catch (_: Exception) {
                pillView = null
                pillTextView = null
                pillMuteBtn = null
                _isOverlayActive.value = false
            }
        }
    }

    private fun showFloatingDecisionCard(
        title: String,
        detail: String,
        positiveLabel: String,
        negativeLabel: String,
        onResult: (Boolean) -> Unit
    ) {
        mainHandler.post {
            if (!Settings.canDrawOverlays(this)) {
                postConfirmationFallbackNotification(this, title, detail, positiveLabel, negativeLabel)
                return@post
            }
            val wm = windowManager ?: run {
                postConfirmationFallbackNotification(this, title, detail, positiveLabel, negativeLabel)
                return@post
            }
            removeModalOverlay()

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(14), dp(18), dp(14))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(18).toFloat()
                    setColor(Color.parseColor("#F5101828"))
                    setStroke(dp(2), Color.parseColor("#32DFF5"))
                }
                elevation = dp(12).toFloat()
            }

            val titleTv = TextView(this).apply {
                text = title
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }

            val detailTv = TextView(this).apply {
                text = detail
                setTextColor(Color.parseColor("#B8C6DA"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, dp(6), 0, dp(14))
            }

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
            }

            val cancelBtn = TextView(this).apply {
                text = negativeLabel
                setTextColor(Color.parseColor("#CBD5E1"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setPadding(dp(16), dp(10), dp(16), dp(10))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(12).toFloat()
                    setColor(Color.parseColor("#18253A"))
                    setStroke(dp(1), Color.parseColor("#24324A"))
                }
                setOnClickListener { onResult(false) }
            }

            val allowBtn = TextView(this).apply {
                text = positiveLabel
                setTextColor(Color.parseColor("#080E1A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setPadding(dp(20), dp(10), dp(20), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(10) }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(12).toFloat()
                    setColor(Color.parseColor("#32DFF5"))
                }
                setOnClickListener { onResult(true) }
            }

            btnRow.addView(cancelBtn)
            btnRow.addView(allowBtn)
            card.addView(titleTv)
            card.addView(detailTv)
            card.addView(btnRow)

            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val params = WindowManager.LayoutParams(
                resources.displayMetrics.widthPixels - dp(32),
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(98)
            }

            try {
                wm.addView(card, params)
                modalOverlayView = card
                card.bringToFront()
            } catch (_: Exception) {
                modalOverlayView = null
                postConfirmationFallbackNotification(this, title, detail, positiveLabel, negativeLabel)
            }
        }
    }

    private fun removePill() {
        mainHandler.post {
            pillView?.let {
                try { windowManager?.removeView(it) } catch (_: Exception) {}
            }
            pillView = null
            pillTextView = null
            pillMuteBtn = null
            _activeStatusText.value = null
            _isOverlayActive.value = false
        }
    }

    private fun applyMuteButtonStyle(btn: TextView?, muted: Boolean) {
        btn ?: return
        btn.text = if (muted) "Muted" else "Mute"
        btn.setTextColor(if (muted) Color.WHITE else Color.parseColor("#32DFF5"))
        btn.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(16).toFloat()
            setColor(if (muted) Color.parseColor("#33EF4444") else Color.parseColor("#18253A"))
            setStroke(dp(1), if (muted) Color.parseColor("#EF4444") else Color.parseColor("#6632DFF5"))
        }
    }

    private fun removeModalOverlay() {
        mainHandler.post {
            modalOverlayView?.let {
                try { windowManager?.removeView(it) } catch (_: Exception) {}
            }
            modalOverlayView = null
        }
    }

    private fun showQuickTriggerBubble() {
        mainHandler.post {
            if (!Settings.canDrawOverlays(this)) return@post
            val wm = windowManager ?: return@post
            if (quickTriggerView != null) return@post

            val sizePx = dp(48)
            val bubble = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#E6080E1A"))
                    setStroke(dp(2), Color.parseColor("#32DFF5"))
                }
                elevation = dp(8).toFloat()
                contentDescription = "Launch VESPER Voice"
            }
            val dot = TextView(this).apply {
                text = "V"
                setTextColor(Color.parseColor("#32DFF5"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            bubble.addView(dot)

            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val params = WindowManager.LayoutParams(
                sizePx,
                sizePx,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = dp(12)
                y = resources.displayMetrics.heightPixels / 3
            }

            var downX = 0f
            var downY = 0f
            var startX = 0
            var startY = 0
            var moved = false
            bubble.setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        startX = params.x
                        startY = params.y
                        moved = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downX
                        val dy = event.rawY - downY
                        if (kotlin.math.abs(dx) > dp(6) || kotlin.math.abs(dy) > dp(6)) {
                            moved = true
                            params.x = (startX - dx.toInt()).coerceAtLeast(0)
                            params.y = (startY + dy.toInt()).coerceAtLeast(dp(36))
                            try { wm.updateViewLayout(view, params) } catch (_: Exception) {}
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            view.performClick()
                            val launch = Intent(this, MainActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                                putExtra(com.vesper.assistant.core.triggers.VesperAssistActivity.EXTRA_START_VOICE_DIRECT, true)
                            }
                            try { startActivity(launch) } catch (_: Exception) {}
                        }
                        true
                    }
                    else -> false
                }
            }

            try {
                wm.addView(bubble, params)
                quickTriggerView = bubble
            } catch (_: Exception) {
                quickTriggerView = null
            }
        }
    }

    private fun removeQuickTriggerBubble() {
        mainHandler.post {
            quickTriggerView?.let {
                try { windowManager?.removeView(it) } catch (_: Exception) {}
            }
            quickTriggerView = null
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    companion object {
        private const val CHANNEL_ID = "vesper_control_overlay"
        private const val NOTIFICATION_ID = 4201
        private const val CONFIRM_NOTIFICATION_ID = 4202
        const val CONFIRMATION_TIMEOUT_MS = 30_000L
        private const val ACTION_STOP = "com.vesper.assistant.action.STOP_CONTROL"
        private const val ACTION_HIDE = "com.vesper.assistant.action.HIDE_OVERLAY"
        private const val ACTION_SHOW_TRIGGER = "com.vesper.assistant.action.SHOW_QUICK_TRIGGER"
        private const val ACTION_HIDE_TRIGGER = "com.vesper.assistant.action.HIDE_QUICK_TRIGGER"
        private const val ACTION_SHOW_CONFIRMATION = "com.vesper.assistant.action.SHOW_CONFIRMATION"
        private const val ACTION_CONFIRM_ALLOW = "com.vesper.assistant.action.CONFIRM_ALLOW"
        private const val ACTION_CONFIRM_CANCEL = "com.vesper.assistant.action.CONFIRM_CANCEL"
        private const val EXTRA_STATUS_TEXT = "status_text"
        private const val EXTRA_CONFIRM_TITLE = "confirm_title"
        private const val EXTRA_CONFIRM_DETAIL = "confirm_detail"
        private const val EXTRA_POSITIVE_LABEL = "confirm_positive"
        private const val EXTRA_NEGATIVE_LABEL = "confirm_negative"
        private const val EXTRA_IS_HANDOVER = "confirm_is_handover"

        @Volatile
        private var instance: VesperControlOverlayService? = null

        @Volatile
        private var stopListener: (() -> Unit)? = null

        @Volatile
        private var muteToggleListener: (() -> Unit)? = null

        private val _isMicMuted = MutableStateFlow(false)

        private var pendingConfirmDeferred: CompletableDeferred<Boolean>? = null
        private var pendingHandoverDeferred: CompletableDeferred<Boolean>? = null

        private val _isOverlayActive = MutableStateFlow(false)
        val isOverlayActive: StateFlow<Boolean> = _isOverlayActive.asStateFlow()

        private val _activeStatusText = MutableStateFlow<String?>(null)
        val activeStatusText: StateFlow<String?> = _activeStatusText.asStateFlow()

        private val _inAppConfirmation = MutableStateFlow<PendingConfirmation?>(null)
        val inAppConfirmation: StateFlow<PendingConfirmation?> = _inAppConfirmation.asStateFlow()

        private val _inAppHandover = MutableStateFlow<HandoverRequest?>(null)
        val inAppHandover: StateFlow<HandoverRequest?> = _inAppHandover.asStateFlow()

        fun setOnStopRequested(listener: (() -> Unit)?) {
            stopListener = listener
        }

        fun setOnMuteToggleRequested(listener: (() -> Unit)?) {
            muteToggleListener = listener
        }

        fun updateMicMutedState(muted: Boolean) {
            _isMicMuted.value = muted
            instance?.let { svc ->
                svc.mainHandler.post {
                    svc.applyMuteButtonStyle(svc.pillMuteBtn, muted)
                }
            }
        }

        fun showStatus(context: Context, stepText: String) {
            _activeStatusText.value = stepText
            val intent = Intent(context.applicationContext, VesperControlOverlayService::class.java).apply {
                putExtra(EXTRA_STATUS_TEXT, stepText)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.applicationContext.startForegroundService(intent)
                } else {
                    context.applicationContext.startService(intent)
                }
            } catch (_: Exception) {
            }
            instance?.showOrUpdatePill(stepText)
        }

        fun hide(context: Context) {
            _activeStatusText.value = null
            _inAppConfirmation.value = null
            _inAppHandover.value = null
            _isOverlayActive.value = false
            dismissConfirmationNotification(context)
            val svc = instance
            if (svc != null) {
                val intent = Intent(context.applicationContext, VesperControlOverlayService::class.java).apply {
                    action = ACTION_HIDE
                }
                try {
                    context.applicationContext.startService(intent)
                } catch (_: Exception) {
                    svc.removePill()
                    svc.removeModalOverlay()
                }
            }
        }

        fun setQuickTriggerEnabled(context: Context, enabled: Boolean) {
            val appCtx = context.applicationContext
            if (enabled && !Settings.canDrawOverlays(appCtx)) return
            val intent = Intent(appCtx, VesperControlOverlayService::class.java).apply {
                action = if (enabled) ACTION_SHOW_TRIGGER else ACTION_HIDE_TRIGGER
            }
            try {
                if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(intent)
                } else {
                    appCtx.startService(intent)
                }
            } catch (_: Exception) {
            }
        }

        suspend fun requestConfirmation(
            context: Context,
            title: String,
            detail: String,
            timeoutMs: Long = CONFIRMATION_TIMEOUT_MS
        ): Boolean {
            pendingConfirmDeferred?.cancel()
            val deferred = CompletableDeferred<Boolean>()
            pendingConfirmDeferred = deferred

            val positiveLabel = context.getString(R.string.overlay_action_allow)
            val negativeLabel = context.getString(R.string.overlay_action_cancel)
            val canOverlay = Settings.canDrawOverlays(context)
            val svc = instance
            if (canOverlay && svc != null) {
                svc.showFloatingDecisionCard(
                    title = title,
                    detail = detail,
                    positiveLabel = positiveLabel,
                    negativeLabel = negativeLabel,
                    onResult = ::resolvePendingConfirmation
                )
            } else if (canOverlay) {
                val launchConfirm = Intent(context.applicationContext, VesperControlOverlayService::class.java).apply {
                    action = ACTION_SHOW_CONFIRMATION
                    putExtra(EXTRA_CONFIRM_TITLE, title)
                    putExtra(EXTRA_CONFIRM_DETAIL, detail)
                    putExtra(EXTRA_POSITIVE_LABEL, positiveLabel)
                    putExtra(EXTRA_NEGATIVE_LABEL, negativeLabel)
                    putExtra(EXTRA_IS_HANDOVER, false)
                }
                val started = try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.applicationContext.startForegroundService(launchConfirm)
                    } else {
                        context.applicationContext.startService(launchConfirm)
                    }
                    true
                } catch (_: Exception) {
                    false
                }
                if (!started) {
                    postConfirmationFallbackNotification(context, title, detail, positiveLabel, negativeLabel)
                    _inAppConfirmation.value = PendingConfirmation(title = title, detail = detail)
                }
            } else {
                postConfirmationFallbackNotification(context, title, detail, positiveLabel, negativeLabel)
                _inAppConfirmation.value = PendingConfirmation(title = title, detail = detail)
            }

            return try {
                withTimeoutOrNull(timeoutMs.coerceAtLeast(3_000L)) {
                    deferred.await()
                } ?: false
            } finally {
                _inAppConfirmation.value = null
                instance?.removeModalOverlay()
                dismissConfirmationNotification(context)
                if (pendingConfirmDeferred === deferred) pendingConfirmDeferred = null
            }
        }

        fun resolvePendingConfirmation(allowed: Boolean) {
            _inAppConfirmation.value = null
            instance?.let {
                it.removeModalOverlay()
                dismissConfirmationNotification(it)
            }
            pendingConfirmDeferred?.complete(allowed)
            pendingConfirmDeferred = null
        }

        /**
         * Requests user handover (e.g., FLAG_SECURE banking/PIN screen or OTP entry).
         * Returns true if user tapped Resume, false if user tapped Cancel or timed out.
         */
        suspend fun requestHandover(
            context: Context,
            title: String,
            detail: String,
            isSecureScreen: Boolean = false,
            timeoutMs: Long = CONFIRMATION_TIMEOUT_MS
        ): Boolean {
            pendingHandoverDeferred?.cancel()
            val deferred = CompletableDeferred<Boolean>()
            pendingHandoverDeferred = deferred

            val positiveLabel = context.getString(R.string.overlay_action_resume)
            val negativeLabel = context.getString(R.string.overlay_action_cancel)
            val canOverlay = Settings.canDrawOverlays(context)
            val svc = instance
            if (canOverlay && svc != null) {
                svc.showFloatingDecisionCard(
                    title = title,
                    detail = detail,
                    positiveLabel = positiveLabel,
                    negativeLabel = negativeLabel,
                    onResult = ::resolvePendingHandover
                )
            } else {
                postConfirmationFallbackNotification(context, title, detail, positiveLabel, negativeLabel)
                _inAppHandover.value = HandoverRequest(
                    title = title,
                    detail = detail,
                    isSecureScreen = isSecureScreen
                )
            }

            return try {
                withTimeoutOrNull(timeoutMs.coerceAtLeast(5_000L)) {
                    deferred.await()
                } ?: false
            } finally {
                _inAppHandover.value = null
                instance?.removeModalOverlay()
                dismissConfirmationNotification(context)
                if (pendingHandoverDeferred === deferred) pendingHandoverDeferred = null
            }
        }

        fun resolvePendingHandover(resume: Boolean) {
            _inAppHandover.value = null
            instance?.let {
                it.removeModalOverlay()
                dismissConfirmationNotification(it)
            }
            pendingHandoverDeferred?.complete(resume)
            pendingHandoverDeferred = null
        }

        private fun postConfirmationFallbackNotification(
            context: Context,
            title: String,
            detail: String,
            positiveLabel: String,
            negativeLabel: String
        ) {
            val appCtx = context.applicationContext
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    BG_HANDOFF_CHANNEL_ID,
                    "VESPER Foreground Handoff",
                    NotificationManager.IMPORTANCE_HIGH
                )
                nm.createNotificationChannel(channel)
            }
            val allowPi = PendingIntent.getService(
                appCtx,
                4203,
                Intent(appCtx, VesperControlOverlayService::class.java).apply { action = ACTION_CONFIRM_ALLOW },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val cancelPi = PendingIntent.getService(
                appCtx,
                4204,
                Intent(appCtx, VesperControlOverlayService::class.java).apply { action = ACTION_CONFIRM_CANCEL },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notification = NotificationCompat.Builder(appCtx, BG_HANDOFF_CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher_round)
                .setContentTitle(title)
                .setContentText(detail)
                .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .addAction(0, positiveLabel, allowPi)
                .addAction(0, negativeLabel, cancelPi)
                .build()
            try {
                nm.notify(CONFIRM_NOTIFICATION_ID, notification)
            } catch (_: Exception) {
            }
        }

        private fun dismissConfirmationNotification(context: Context) {
            try {
                val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.cancel(CONFIRM_NOTIFICATION_ID)
            } catch (_: Exception) {
            }
        }

        /**
         * OEM-safe BG mode escalation: posts a high-priority notification with a "Run & Return"
         * action button whenever overlay permission is unavailable or blocked on Xiaomi/Vivo/Oppo/Realme.
         */
        fun postBgForegroundHandoffNotification(
            context: Context,
            title: String,
            detail: String,
            runIntent: Intent
        ) {
            val appCtx = context.applicationContext
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    BG_HANDOFF_CHANNEL_ID,
                    "VESPER Foreground Handoff",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Prompts before switching to foreground during BG mode tasks."
                }
                nm.createNotificationChannel(channel)
            }
            val cmdId = runIntent.getStringExtra(PendingBackgroundCommandStore.EXTRA_PENDING_COMMAND_ID).orEmpty()
            val reqCode = if (cmdId.isNotBlank()) (cmdId.hashCode() and 0x7FFFFFFF) else BG_HANDOFF_NOTIFICATION_ID
            val safeRunIntent = Intent(runIntent).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val pendingRun = PendingIntent.getActivity(
                appCtx,
                reqCode,
                safeRunIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notification = NotificationCompat.Builder(appCtx, BG_HANDOFF_CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher_round)
                .setContentTitle(title)
                .setContentText(detail)
                .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pendingRun)
                .addAction(0, "Run & Return", pendingRun)
                .build()
            try {
                nm.notify(BG_HANDOFF_NOTIFICATION_ID, notification)
            } catch (_: Exception) {
            }
        }

        private const val BG_HANDOFF_CHANNEL_ID = "vesper_bg_handoff"
        private const val BG_HANDOFF_NOTIFICATION_ID = 4301

        private fun triggerStopFromUser() {
            resolvePendingConfirmation(false)
            resolvePendingHandover(false)
            _activeStatusText.value = null
            stopListener?.invoke()
        }
    }
}
