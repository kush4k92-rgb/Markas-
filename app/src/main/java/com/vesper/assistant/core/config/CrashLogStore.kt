package com.vesper.assistant.core.config

import android.content.Context
import android.os.Build
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class CrashLogEntry(
    val timestampMs: Long,
    val threadName: String,
    val exceptionType: String,
    val message: String,
    val stackTop: String,
    val appVersion: String,
    val androidSdk: Int
)

/**
 * Thread-safe, ring-buffered local crash logger for commercial diagnostics.
 * Automatically sanitizes API keys, Bearer tokens, and query secrets before writing.
 * Always chains to Android's previous UncaughtExceptionHandler so system behavior is preserved.
 */
object CrashLogStore {
    private const val TAG = "CrashLogStore"
    private val fileLock = Any()
    @Volatile
    private var installed = false

    private val SECRET_PATTERNS = listOf(
        Regex("""(?i)(bearer\s+)[A-Za-z0-9._\-+=/]{8,}"""),
        Regex("""(?i)(key|api[_-]?key|token|secret)=([^&\s]+)"""),
        Regex("""\b(sk-[A-Za-z0-9_\-]{12,}|AIza[0-9A-Za-z_\-]{16,}|gsk_[A-Za-z0-9_\-]{12,})\b""")
    )

    fun install(context: Context) {
        if (installed) return
        val appContext = context.applicationContext
        synchronized(this) {
            if (installed) return
            val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                try {
                    recordThrowable(appContext, thread.name, throwable)
                } catch (_: Exception) {
                    // Never mask original crash
                } finally {
                    previousHandler?.uncaughtException(thread, throwable)
                }
            }
            installed = true
        }
    }

    fun sanitizeSensitiveText(raw: String): String {
        var clean = raw
        clean = SECRET_PATTERNS[0].replace(clean) { "${it.groupValues[1]}[REDACTED]" }
        clean = SECRET_PATTERNS[1].replace(clean) { "${it.groupValues[1]}=[REDACTED]" }
        clean = SECRET_PATTERNS[2].replace(clean, "[REDACTED_KEY]")
        return clean
    }

    fun recordThrowable(
        context: Context,
        threadName: String,
        throwable: Throwable,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val stackLines = Log.getStackTraceString(throwable)
            .lineSequence()
            .take(16)
            .joinToString("\n")
        val entry = CrashLogEntry(
            timestampMs = nowMs,
            threadName = threadName.ifBlank { "unknown" }.take(64),
            exceptionType = throwable::class.java.simpleName.ifBlank { "Throwable" },
            message = sanitizeSensitiveText(throwable.message.orEmpty()).take(400),
            stackTop = sanitizeSensitiveText(stackLines).take(1600),
            appVersion = "${BrandConfig.versionName} (${BrandConfig.versionCode})",
            androidSdk = Build.VERSION.SDK_INT
        )
        appendEntry(crashFile(context), entry)
    }

    internal fun appendEntry(
        file: File,
        entry: CrashLogEntry,
        maxEntries: Int = BrandConfig.CRASH_LOG_MAX_ENTRIES
    ) {
        synchronized(fileLock) {
            val existing = readAllFromFile(file).toMutableList()
            existing.add(0, entry)
            val trimmed = existing.take(maxEntries.coerceAtLeast(1))
            val arr = JSONArray()
            trimmed.forEach { item ->
                arr.put(
                    JSONObject()
                        .put("timestampMs", item.timestampMs)
                        .put("threadName", item.threadName)
                        .put("exceptionType", item.exceptionType)
                        .put("message", item.message)
                        .put("stackTop", item.stackTop)
                        .put("appVersion", item.appVersion)
                        .put("androidSdk", item.androidSdk)
                )
            }
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(arr.toString())
                tmp.delete()
            }
        }
    }

    fun readAll(context: Context): List<CrashLogEntry> = synchronized(fileLock) {
        readAllFromFile(crashFile(context))
    }

    fun readLatest(context: Context): CrashLogEntry? = readAll(context).firstOrNull()

    fun clear(context: Context) {
        synchronized(fileLock) {
            runCatching { crashFile(context).delete() }
        }
    }

    internal fun readAllFromFile(file: File): List<CrashLogEntry> {
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(
                        CrashLogEntry(
                            timestampMs = obj.optLong("timestampMs", 0L),
                            threadName = obj.optString("threadName", "unknown"),
                            exceptionType = obj.optString("exceptionType", "Throwable"),
                            message = obj.optString("message", ""),
                            stackTop = obj.optString("stackTop", ""),
                            appVersion = obj.optString("appVersion", ""),
                            androidSdk = obj.optInt("androidSdk", 0)
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Ignoring corrupted crash log file: ${e.message}")
            emptyList()
        }
    }

    private fun crashFile(context: Context): File =
        File(context.applicationContext.filesDir, BrandConfig.CRASH_LOG_FILE_NAME)
}
