package com.vesper.assistant.core.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.vesper.assistant.BuildConfig
import com.vesper.assistant.core.config.VesperHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

data class UpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val changelog: String,
    val isMandatory: Boolean = false
)

sealed class UpdateCheckResult {
    data class UpdateAvailable(val manifest: UpdateManifest) : UpdateCheckResult()
    data object UpToDate : UpdateCheckResult()
    data class NotConfigured(val currentVersion: String) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

/**
 * Self-hosted APK update checker for sideloaded / white-label commercial builds.
 * Reads `BuildConfig.UPDATE_MANIFEST_URL`, downloads APKs via VesperHttpClient, verifies
 * SHA-256 checksum strictly before launch, and opens Android's installer via FileProvider.
 */
class AppUpdateChecker(context: Context) {
    private val appContext = context.applicationContext

    suspend fun checkForUpdates(
        manifestUrl: String = BuildConfig.UPDATE_MANIFEST_URL,
        currentVersionCode: Int = BuildConfig.VERSION_CODE
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val url = manifestUrl.trim()
        if (url.isEmpty()) {
            return@withContext UpdateCheckResult.NotConfigured(BuildConfig.VERSION_NAME)
        }
        if (!url.startsWith("https://")) {
            return@withContext UpdateCheckResult.Error("Update URL must use HTTPS.")
        }
        try {
            val request = Request.Builder().url(url).get().build()
            VesperHttpClient.fastFailover.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext UpdateCheckResult.Error("Update server returned HTTP ${response.code}.")
                }
                val body = response.body?.string().orEmpty()
                val manifest = parseManifest(body)
                    ?: return@withContext UpdateCheckResult.Error("Invalid update manifest format.")
                if (manifest.versionCode > currentVersionCode) {
                    UpdateCheckResult.UpdateAvailable(manifest)
                } else {
                    UpdateCheckResult.UpToDate
                }
            }
        } catch (e: Exception) {
            UpdateCheckResult.Error(e.message ?: "Unable to check for updates.")
        }
    }

    suspend fun downloadAndVerifyApk(
        manifest: UpdateManifest,
        onProgress: (Float) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        if (!manifest.apkUrl.startsWith("https://")) {
            return@withContext Result.failure(IllegalArgumentException("APK URL must use HTTPS."))
        }
        if (manifest.sha256.length < 32) {
            return@withContext Result.failure(IllegalArgumentException("Missing SHA-256 checksum in manifest."))
        }
        try {
            val updatesDir = File(appContext.cacheDir, "updates").apply { mkdirs() }
            val targetFile = File(updatesDir, "vesper-${manifest.versionCode}.apk")
            if (targetFile.exists()) targetFile.delete()

            val request = Request.Builder().url(manifest.apkUrl).get().build()
            VesperHttpClient.withReadTimeout(120).newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(IllegalStateException("Download failed (HTTP ${response.code})."))
                }
                val body = response.body ?: return@withContext Result.failure(IllegalStateException("Empty APK response."))
                val totalBytes = body.contentLength()
                var downloaded = 0L
                val buffer = ByteArray(16 * 1024)
                body.byteStream().use { input ->
                    FileOutputStream(targetFile).use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0) {
                                onProgress((downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
            }

            if (!verifyFileSha256(targetFile, manifest.sha256)) {
                targetFile.delete()
                return@withContext Result.failure(SecurityException("Downloaded APK failed SHA-256 integrity check."))
            }
            Result.success(targetFile)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun launchInstaller(apkFile: File): Result<Unit> {
        return try {
            val authority = "${appContext.packageName}.fileprovider"
            val apkUri: Uri = FileProvider.getUriForFile(appContext, authority, apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !appContext.packageManager.canRequestPackageInstalls()
            ) {
                val permIntent = Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${appContext.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(permIntent)
                return Result.failure(IllegalStateException("Allow installing updates from VESPER, then tap Install again."))
            }
            appContext.startActivity(intent)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        fun parseManifest(rawJson: String): UpdateManifest? {
            return try {
                val obj = JSONObject(rawJson)
                val versionCode = obj.optInt("versionCode", 0)
                val versionName = obj.optString("versionName", "").trim()
                val apkUrl = obj.optString("apkUrl", "").trim()
                val sha256 = obj.optString("sha256", "").trim().lowercase()
                if (versionCode <= 0 || versionName.isEmpty() || apkUrl.isEmpty()) return null
                UpdateManifest(
                    versionCode = versionCode,
                    versionName = versionName,
                    apkUrl = apkUrl,
                    sha256 = sha256,
                    changelog = obj.optString("changelog", "Bug fixes and performance improvements.").trim(),
                    isMandatory = obj.optBoolean("isMandatory", false)
                )
            } catch (_: Exception) {
                null
            }
        }

        fun verifyFileSha256(file: File, expectedHex: String): Boolean {
            if (!file.exists() || expectedHex.isBlank()) return false
            val actual = sha256Hex(file.readBytes())
            return actual.equals(expectedHex.trim(), ignoreCase = true)
        }

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
