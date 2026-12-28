package com.vesper.assistant.core.config

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DailyUsageSnapshot(
    val dateKey: String = "",
    val chatRequestsToday: Int = 0,
    val voiceSecondsToday: Long = 0L,
    val visionScreenshotsToday: Int = 0
) {
    val voiceMinutesToday: Int
        get() = ((voiceSecondsToday + 59L) / 60L).toInt()
}

/**
 * Tracks lightweight daily local usage counters (resetting automatically at local midnight)
 * and enforces the configurable Daily Vision Screenshot Cap to protect API credit budgets.
 */
class UsageTracker private constructor(
    context: Context,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _usage = MutableStateFlow(loadOrReset())
    val usage: StateFlow<DailyUsageSnapshot> = _usage.asStateFlow()

    private fun todayKey(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(clockMs()))

    private fun loadOrReset(): DailyUsageSnapshot {
        val today = todayKey()
        val storedDate = prefs.getString(KEY_DATE, null)
        if (storedDate != today) {
            val fresh = DailyUsageSnapshot(dateKey = today)
            persist(fresh)
            return fresh
        }
        return DailyUsageSnapshot(
            dateKey = today,
            chatRequestsToday = prefs.getInt(KEY_CHAT_COUNT, 0),
            voiceSecondsToday = prefs.getLong(KEY_VOICE_SECONDS, 0L),
            visionScreenshotsToday = prefs.getInt(KEY_VISION_COUNT, 0)
        )
    }

    private fun persist(snapshot: DailyUsageSnapshot) {
        prefs.edit()
            .putString(KEY_DATE, snapshot.dateKey)
            .putInt(KEY_CHAT_COUNT, snapshot.chatRequestsToday)
            .putLong(KEY_VOICE_SECONDS, snapshot.voiceSecondsToday)
            .putInt(KEY_VISION_COUNT, snapshot.visionScreenshotsToday)
            .apply()
    }

    @Synchronized
    fun recordChatRequest() {
        val cur = loadOrReset()
        val next = cur.copy(chatRequestsToday = cur.chatRequestsToday + 1)
        persist(next)
        _usage.value = next
    }

    @Synchronized
    fun recordVoiceDurationSeconds(seconds: Long) {
        if (seconds <= 0L) return
        val cur = loadOrReset()
        val next = cur.copy(voiceSecondsToday = cur.voiceSecondsToday + seconds)
        persist(next)
        _usage.value = next
    }

    @Synchronized
    fun canCaptureVisionScreenshot(dailyCap: Int): Boolean {
        val cur = loadOrReset()
        return isWithinVisionCap(cur.visionScreenshotsToday, dailyCap)
    }

    @Synchronized
    fun recordVisionScreenshot() {
        val cur = loadOrReset()
        val next = cur.copy(visionScreenshotsToday = cur.visionScreenshotsToday + 1)
        persist(next)
        _usage.value = next
    }

    @Synchronized
    fun refreshIfNewDay() {
        _usage.value = loadOrReset()
    }

    @Synchronized
    fun resetToday() {
        val fresh = DailyUsageSnapshot(dateKey = todayKey())
        persist(fresh)
        _usage.value = fresh
    }

    companion object {
        private const val PREFS_NAME = "vesper_usage_tracker_v1"
        private const val KEY_DATE = "date_key"
        private const val KEY_CHAT_COUNT = "chat_requests"
        private const val KEY_VOICE_SECONDS = "voice_seconds"
        private const val KEY_VISION_COUNT = "vision_screenshots"

        /** dailyCap <= 0 means Unlimited. */
        fun isWithinVisionCap(usedToday: Int, dailyCap: Int): Boolean =
            dailyCap <= 0 || usedToday < dailyCap

        @Volatile
        private var instance: UsageTracker? = null

        fun getInstance(context: Context): UsageTracker {
            return instance ?: synchronized(this) {
                instance ?: UsageTracker(context.applicationContext).also { instance = it }
            }
        }
    }
}
