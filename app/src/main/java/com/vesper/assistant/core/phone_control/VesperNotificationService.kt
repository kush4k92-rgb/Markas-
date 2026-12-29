package com.vesper.assistant.core.phone_control

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class NotificationSnapshot(
    val id: String,
    val packageName: String,
    val appName: String,
    val sender: String,
    val message: String,
    val timestampMs: Long,
    val canReply: Boolean
)

/**
 * NotificationListenerService maintaining an in-memory rolling list of active notifications
 * with RemoteInput quick-reply and dismiss capabilities.
 */
class VesperNotificationService : NotificationListenerService() {

    private data class StoredNotification(
        val snapshot: NotificationSnapshot,
        val sbnKey: String,
        val replyAction: Notification.Action?,
        val remoteInput: RemoteInput?
    )

    override fun onListenerConnected() {
        super.onListenerConnected()
        _isConnected.value = true
        instance = this
        syncCurrentActive()
    }

    override fun onListenerDisconnected() {
        _isConnected.value = false
        if (instance === this) instance = null
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        _isConnected.value = false
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == packageName) return
        if (sbn.notification.flags and Notification.FLAG_ONGOING_EVENT != 0) return

        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
            ?.lastOrNull()
            .orEmpty()
        val messagingText = extractLatestMessagingStyleText(extras)
        val text = messagingText.ifEmpty {
            bigText.ifEmpty {
                textLines.ifEmpty {
                    extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
                }
            }
        }
        if (title.isEmpty() && text.isEmpty()) return

        val appLabel = try {
            val ai = packageManager.getApplicationInfo(sbn.packageName, 0)
            packageManager.getApplicationLabel(ai).toString()
        } catch (_: Exception) {
            sbn.packageName.substringAfterLast(".")
        }

        val conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim().orEmpty()
        val senderLabel = when {
            title.isNotEmpty() && conversationTitle.isNotEmpty() && !conversationTitle.equals(title, ignoreCase = true) ->
                "$title ($conversationTitle)"
            title.isNotEmpty() -> title
            conversationTitle.isNotEmpty() -> conversationTitle
            else -> appLabel
        }

        val (replyAction, remoteInput) = findQuickReply(sbn.notification)
        val snapshot = NotificationSnapshot(
            id = sbn.key,
            packageName = sbn.packageName,
            appName = appLabel,
            sender = senderLabel,
            message = text.take(400),
            timestampMs = sbn.postTime,
            canReply = replyAction != null && remoteInput != null
        )

        synchronized(storeLock) {
            storedItems.removeAll { it.sbnKey == sbn.key }
            storedItems.add(
                0,
                StoredNotification(
                    snapshot = snapshot,
                    sbnKey = sbn.key,
                    replyAction = replyAction,
                    remoteInput = remoteInput
                )
            )
            if (storedItems.size > MAX_ITEMS) {
                storedItems.subList(MAX_ITEMS, storedItems.size).clear()
            }
            _notifications.value = storedItems.map { it.snapshot }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        synchronized(storeLock) {
            storedItems.removeAll { it.sbnKey == sbn.key }
            _notifications.value = storedItems.map { it.snapshot }
        }
    }

    private fun syncCurrentActive() {
        try {
            activeNotifications?.forEach { onNotificationPosted(it) }
        } catch (_: Exception) {
            // Safe ignore if listener isn't fully bound yet
        }
    }

    @Suppress("DEPRECATION")
    private fun extractLatestMessagingStyleText(extras: Bundle): String {
        return try {
            val messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return ""
            val last = messages.lastOrNull() as? Bundle ?: return ""
            last.getCharSequence("text")?.toString()?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    private fun findQuickReply(notification: Notification): Pair<Notification.Action?, RemoteInput?> {
        val standard = notification.actions?.toList().orEmpty()
        val wearable = try {
            Notification.WearableExtender(notification).actions
        } catch (_: Exception) {
            emptyList()
        }
        val candidates = standard + wearable
        // Pass 1: Prefer explicit semantic Reply action (WhatsApp, Telegram, SMS, Instagram, Gmail)
        for (action in candidates) {
            val inputs = action.remoteInputs ?: continue
            val input = inputs.firstOrNull { it.allowFreeFormInput } ?: inputs.firstOrNull() ?: continue
            if (action.actionIntent == null) continue
            val isReplySemantic = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P &&
                action.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY
            val titleHint = action.title?.toString()?.lowercase().orEmpty()
            if (isReplySemantic || titleHint.contains("reply") || titleHint.contains("respond")) {
                return action to input
            }
        }
        // Pass 2: Any action exposing free-form RemoteInput
        for (action in candidates) {
            val inputs = action.remoteInputs ?: continue
            val input = inputs.firstOrNull { it.allowFreeFormInput } ?: continue
            if (action.actionIntent != null) return action to input
        }
        return null to null
    }

    private fun replyInternal(id: String, replyText: String): Boolean {
        val clean = replyText.trim()
        if (clean.isEmpty()) return false
        val entry = synchronized(storeLock) {
            storedItems.firstOrNull { it.snapshot.id == id }
        } ?: return false
        val action = entry.replyAction ?: return false
        val input = entry.remoteInput ?: return false
        val intent = Intent()
        val bundle = Bundle().apply { putCharSequence(input.resultKey, clean) }
        RemoteInput.addResultsToIntent(arrayOf(input), intent, bundle)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT)
        }
        return try {
            action.actionIntent.send(this, 0, intent)
            true
        } catch (_: PendingIntent.CanceledException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun dismissInternal(id: String): Boolean {
        return try {
            cancelNotification(id)
            synchronized(storeLock) {
                storedItems.removeAll { it.sbnKey == id }
                _notifications.value = storedItems.map { it.snapshot }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val MAX_ITEMS = 40
        private val storeLock = Any()
        private val storedItems = mutableListOf<StoredNotification>()

        @Volatile
        private var instance: VesperNotificationService? = null

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _notifications = MutableStateFlow<List<NotificationSnapshot>>(emptyList())
        val notifications: StateFlow<List<NotificationSnapshot>> = _notifications.asStateFlow()

        fun isServiceActive(): Boolean = instance != null && _isConnected.value

        fun readNotifications(
            appFilter: String? = null,
            isPackageBlocked: (String) -> Boolean = { false }
        ): List<NotificationSnapshot> {
            val list = _notifications.value.filterNot { isPackageBlocked(it.packageName) }
            val q = appFilter?.trim().orEmpty()
            return if (q.isEmpty()) list
            else list.filter {
                it.appName.contains(q, ignoreCase = true) ||
                    it.packageName.contains(q, ignoreCase = true) ||
                    it.sender.contains(q, ignoreCase = true)
            }
        }

        fun replyToNotification(id: String, text: String): Boolean {
            return instance?.replyInternal(id, text) ?: false
        }

        fun findLatestReplyable(
            appOrSenderQuery: String,
            isPackageBlocked: (String) -> Boolean = { false }
        ): NotificationSnapshot? {
            val q = appOrSenderQuery.trim()
            val allowed = _notifications.value.filterNot { isPackageBlocked(it.packageName) }
            if (q.isEmpty()) return allowed.firstOrNull { it.canReply }
            return allowed.firstOrNull {
                it.canReply && (
                    it.sender.contains(q, ignoreCase = true) ||
                        it.appName.contains(q, ignoreCase = true) ||
                        it.packageName.contains(q, ignoreCase = true)
                    )
            }
        }

        fun dismissNotification(id: String): Boolean {
            return instance?.dismissInternal(id) ?: false
        }
    }
}
