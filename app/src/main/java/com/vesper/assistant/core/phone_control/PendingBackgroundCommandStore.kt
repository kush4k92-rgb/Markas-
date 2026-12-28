package com.vesper.assistant.core.phone_control

import android.content.Context
import android.content.Intent
import com.vesper.assistant.core.config.ExecutionMode
import java.util.UUID

data class PendingBackgroundCommand(
    val id: String,
    val originalCommand: String,
    val targetApp: String,
    val returnPackage: String,
    val executionMode: ExecutionMode,
    val createdAtMs: Long,
    val consumed: Boolean = false
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs - createdAtMs > TTL_MS

    companion object {
        const val TTL_MS = 120_000L // 2 minutes
    }
}

/**
 * Serializes background-to-foreground "Run & Return" handoff commands across notifications,
 * overlay pills, and MainActivity launches with strict 2-minute TTL and single-consume guards.
 */
object PendingBackgroundCommandStore {

    const val EXTRA_PENDING_COMMAND_ID = "vesper_pending_command_id"
    const val EXTRA_ORIGINAL_COMMAND = "vesper_original_command"
    const val EXTRA_TARGET_APP = "vesper_target_app"
    const val EXTRA_RETURN_PACKAGE = "vesper_return_package"
    const val EXTRA_EXECUTION_MODE = "vesper_execution_mode"

    private const val PREFS_NAME = "vesper_pending_bg_cmd"
    private const val KEY_ID = "id"
    private const val KEY_CMD = "cmd"
    private const val KEY_TARGET = "target"
    private const val KEY_RETURN_PKG = "return_pkg"
    private const val KEY_MODE = "mode"
    private const val KEY_TS = "ts"
    private const val KEY_CONSUMED = "consumed"

    @Volatile
    private var memoryPending: PendingBackgroundCommand? = null

    fun createAndSave(
        context: Context,
        originalCommand: String,
        targetApp: String,
        returnPackage: String,
        executionMode: ExecutionMode = ExecutionMode.FAST
    ): PendingBackgroundCommand {
        val pending = PendingBackgroundCommand(
            id = UUID.randomUUID().toString(),
            originalCommand = originalCommand.trim(),
            targetApp = targetApp.trim(),
            returnPackage = returnPackage.trim(),
            executionMode = executionMode,
            createdAtMs = System.currentTimeMillis(),
            consumed = false
        )
        memoryPending = pending
        try {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ID, pending.id)
                .putString(KEY_CMD, pending.originalCommand)
                .putString(KEY_TARGET, pending.targetApp)
                .putString(KEY_RETURN_PKG, pending.returnPackage)
                .putString(KEY_MODE, pending.executionMode.name)
                .putLong(KEY_TS, pending.createdAtMs)
                .putBoolean(KEY_CONSUMED, false)
                .apply()
        } catch (_: Exception) {
        }
        return pending
    }

    fun attachToIntent(intent: Intent, pending: PendingBackgroundCommand): Intent = intent.apply {
        putExtra(EXTRA_PENDING_COMMAND_ID, pending.id)
        putExtra(EXTRA_ORIGINAL_COMMAND, pending.originalCommand)
        putExtra(EXTRA_TARGET_APP, pending.targetApp)
        putExtra(EXTRA_RETURN_PACKAGE, pending.returnPackage)
        putExtra(EXTRA_EXECUTION_MODE, pending.executionMode.name)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

    fun extractFromIntent(context: Context, intent: Intent?): PendingBackgroundCommand? {
        if (intent == null) return null
        val id = intent.getStringExtra(EXTRA_PENDING_COMMAND_ID).orEmpty().trim()
        val cmd = intent.getStringExtra(EXTRA_ORIGINAL_COMMAND).orEmpty().trim()
        if (id.isEmpty() && cmd.isEmpty()) return null

        val stored = load(context)
        if (stored != null && (id.isEmpty() || stored.id == id)) {
            if (stored.consumed || stored.isExpired()) return null
            return stored
        }

        if (cmd.isEmpty()) return null
        val modeRaw = intent.getStringExtra(EXTRA_EXECUTION_MODE).orEmpty()
        val mode = if (modeRaw.equals(ExecutionMode.BG.name, ignoreCase = true)) {
            ExecutionMode.BG
        } else {
            ExecutionMode.FAST
        }
        return PendingBackgroundCommand(
            id = id.ifEmpty { UUID.randomUUID().toString() },
            originalCommand = cmd,
            targetApp = intent.getStringExtra(EXTRA_TARGET_APP).orEmpty(),
            returnPackage = intent.getStringExtra(EXTRA_RETURN_PACKAGE).orEmpty(),
            executionMode = mode,
            createdAtMs = System.currentTimeMillis(),
            consumed = false
        )
    }

    fun markConsumed(context: Context, id: String) {
        if (id.isBlank()) return
        val mem = memoryPending
        if (mem != null && mem.id == id) {
            memoryPending = mem.copy(consumed = true)
        }
        try {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getString(KEY_ID, null) == id) {
                prefs.edit().putBoolean(KEY_CONSUMED, true).apply()
            }
        } catch (_: Exception) {
        }
    }

    fun load(context: Context): PendingBackgroundCommand? {
        memoryPending?.let { return it }
        return try {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val id = prefs.getString(KEY_ID, null) ?: return null
            val cmd = prefs.getString(KEY_CMD, "").orEmpty()
            if (cmd.isBlank()) return null
            val modeRaw = prefs.getString(KEY_MODE, ExecutionMode.FAST.name).orEmpty()
            val mode = if (modeRaw.equals(ExecutionMode.BG.name, ignoreCase = true)) {
                ExecutionMode.BG
            } else {
                ExecutionMode.FAST
            }
            PendingBackgroundCommand(
                id = id,
                originalCommand = cmd,
                targetApp = prefs.getString(KEY_TARGET, "").orEmpty(),
                returnPackage = prefs.getString(KEY_RETURN_PKG, "").orEmpty(),
                executionMode = mode,
                createdAtMs = prefs.getLong(KEY_TS, 0L),
                consumed = prefs.getBoolean(KEY_CONSUMED, false)
            ).also { memoryPending = it }
        } catch (_: Exception) {
            null
        }
    }

    /** Pure helper: returns true only when intent carries a fresh, non-consumed command. */
    fun shouldConsume(pending: PendingBackgroundCommand?, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (pending == null) return false
        return !pending.consumed && !pending.isExpired(nowMs) && pending.originalCommand.isNotBlank()
    }
}
