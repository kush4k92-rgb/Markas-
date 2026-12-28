package com.vesper.assistant.core.phone_control

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import kotlinx.coroutines.delay
import java.util.Calendar
import java.util.Locale

data class GalleryPhotoMatch(
    val uri: Uri,
    val displayName: String,
    val bucketName: String,
    val dateTakenMs: Long,
    val mimeType: String
)

data class PhotoToolResult(
    val success: Boolean,
    val verified: Boolean,
    val status: String,
    val message: String,
    val missingPermission: String? = null,
    val matches: List<GalleryPhotoMatch> = emptyList()
)

/**
 * Dedicated Photo, Camera & Gallery Control Suite.
 * Zero stubs: uses real MediaStore queries, explicit camera lens intents,
 * Accessibility shutter/flip fallback, URI permission grants, and post-action verification.
 */
object PhotoCameraTools {

    private const val CAMERA_FACING_FRONT = 1
    private const val CAMERA_FACING_BACK = 0

    private val SHUTTER_LABELS = listOf(
        "take photo", "take picture", "shutter", "capture", "camera button", "snap"
    )
    private val FLIP_CAMERA_LABELS = listOf(
        "switch camera", "flip camera", "front camera", "rear camera", "back camera",
        "switch to front", "switch to back", "switch to rear", "toggle camera"
    )

    /**
     * Launches Camera on the requested lens ("front" | "back") and optionally taps shutter
     * via Accessibility, verifying a brand-new image appears in MediaStore.Images.Media.
     */
    suspend fun capturePhoto(
        context: Context,
        lens: String = "back",
        autoShutter: Boolean = false
    ): PhotoToolResult {
        val wantFront = normalizeLens(lens) == "front"
        val baselineMs = System.currentTimeMillis()
        val baselineTopId = queryLatestImageId(context)

        val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            applyLensExtras(this, wantFront)
        }
        val launched = PhoneControlTools.launchIntentSafely(context, intent)
        if (!launched) {
            return PhotoToolResult(
                success = false,
                verified = false,
                status = "camera_launch_failed",
                message = "Unable to open the Camera app on this device."
            )
        }

        val lensLabel = if (wantFront) "front" else "back"
        val cameraInForeground = awaitCameraForeground(timeoutMs = 2500L)
        if (!autoShutter) {
            return PhotoToolResult(
                success = cameraInForeground,
                verified = cameraInForeground,
                status = if (cameraInForeground) "camera_ready" else "camera_unverified",
                message = if (cameraInForeground) {
                    "Opened the $lensLabel camera. Ready to capture."
                } else {
                    "Sent camera launch request, but couldn't confirm it reached the foreground."
                }
            )
        }

        if (!VesperAccessibilityService.isServiceHealthy()) {
            return PhotoToolResult(
                success = false,
                verified = false,
                status = "accessibility_required",
                message = "Opened the $lensLabel camera, but Accessibility is off so I couldn't press the shutter."
            )
        }

        delay(900L)
        val a11y = VesperAccessibilityService.instance
        if (wantFront) {
            tryEnsureLensViaAccessibility(a11y, wantFront = true)
            delay(500L)
        }

        val tappedShutter = tapShutterButton(a11y)
        if (!tappedShutter) {
            return PhotoToolResult(
                success = false,
                verified = false,
                status = "shutter_not_found",
                message = "Opened the $lensLabel camera, but couldn't locate the shutter button to take the photo."
            )
        }

        // Verify a new photo was actually written to MediaStore
        val newPhoto = awaitNewMediaStoreImage(context, baselineTopId, baselineMs, timeoutMs = 4500L)
        return if (newPhoto != null) {
            PhotoToolResult(
                success = true,
                verified = true,
                status = "photo_captured",
                message = "Captured a new $lensLabel camera photo (${newPhoto.displayName}).",
                matches = listOf(newPhoto)
            )
        } else {
            PhotoToolResult(
                success = false,
                verified = false,
                status = "capture_unverified",
                message = "Tapped the shutter button, but no new photo appeared in MediaStore yet."
            )
        }
    }

    /**
     * Switches between front/back camera lens. If Camera is already foreground, taps the
     * flip button via Accessibility; otherwise launches Camera with the requested lens extra.
     */
    suspend fun switchCameraLens(context: Context, lens: String): PhotoToolResult {
        val normalizedLens = normalizeLens(lens)
        val wantFront = normalizedLens == "front"
        val currentPkg = VesperAccessibilityService.currentPackageName.value.orEmpty().lowercase(Locale.ROOT)
        val isCameraOpen = isCameraPackage(currentPkg)

        if (isCameraOpen && VesperAccessibilityService.isServiceHealthy()) {
            val a11y = VesperAccessibilityService.instance
            val flipped = tryEnsureLensViaAccessibility(a11y, wantFront)
            if (flipped) {
                return PhotoToolResult(
                    success = true,
                    verified = true,
                    status = "lens_switched",
                    message = "Switched camera to the $normalizedLens lens."
                )
            }
        }

        val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            applyLensExtras(this, wantFront)
        }
        val launched = PhoneControlTools.launchIntentSafely(context, intent)
        val verified = launched && awaitCameraForeground(timeoutMs = 2500L)
        return if (verified) {
            PhotoToolResult(
                success = true,
                verified = true,
                status = "lens_opened",
                message = "Opened Camera on the $normalizedLens lens."
            )
        } else {
            PhotoToolResult(
                success = false,
                verified = false,
                status = "lens_switch_failed",
                message = "Couldn't confirm switching to the $normalizedLens camera."
            )
        }
    }

    /**
     * Queries MediaStore.Images.Media for real gallery photos matching query keywords:
     * supports "latest", "aaj ki photo", "today", "screenshot", "whatsapp", "camera", or filename/folder match.
     */
    fun searchGalleryPhotos(
        context: Context,
        query: String = "latest",
        limit: Int = 5
    ): PhotoToolResult {
        val mediaPerms = PermissionManager.mediaPermissionsForSdk()
        if (!PermissionManager.arePermissionsGranted(context, mediaPerms)) {
            return PhotoToolResult(
                success = false,
                verified = false,
                status = "permission_missing",
                message = "Files & Media permission is off. Enable it in Settings → Custom App → Permissions to search photos.",
                missingPermission = "Files & Media"
            )
        }

        val safeLimit = limit.coerceIn(1, 20)
        val q = SpeechNormalizer.normalizeForIntent(query).ifBlank { query.trim().lowercase(Locale.ROOT) }
        val wantsToday = q.contains("aaj") || q.contains("today")
        val wantsScreenshots = q.contains("screenshot") || q.contains("screen shot")
        val wantsWhatsApp = q.contains("whatsapp")
        val wantsCamera = q.contains("camera") || q.contains("dcim") || q.contains("selfie")
        val wantsLatest = q.isBlank() || q.contains("latest") || q.contains("last") ||
            q.contains("recent") || q.contains("newest") || q == "photo" || q == "photos"

        val startOfTodayMs = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val keywordTokens = q.split(Regex("\\s+"))
            .filter {
                it.length >= 2 && it !in setOf(
                    "photo", "photos", "gallery", "me", "ki", "ka", "ke", "show", "find",
                    "search", "dikhao", "latest", "last", "recent", "aaj", "today", "the", "my"
                )
            }

        val matches = mutableListOf<GalleryPhotoMatch>()
        try {
            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
            val projection = buildList {
                add(MediaStore.Images.Media._ID)
                add(MediaStore.Images.Media.DISPLAY_NAME)
                add(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                add(MediaStore.Images.Media.DATE_TAKEN)
                add(MediaStore.Images.Media.DATE_ADDED)
                add(MediaStore.Images.Media.MIME_TYPE)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    add(MediaStore.Images.Media.RELATIVE_PATH)
                }
            }.toTypedArray()

            val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"
            val cursor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val bundle = Bundle().apply {
                    putString(android.content.ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sortOrder)
                }
                context.contentResolver.query(collection, projection, bundle, null)
            } else {
                context.contentResolver.query(collection, projection, null, null, sortOrder)
            }

            cursor?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameIdx = c.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                val bucketIdx = c.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val takenIdx = c.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN)
                val addedIdx = c.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)
                val mimeIdx = c.getColumnIndex(MediaStore.Images.Media.MIME_TYPE)
                val relIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    c.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                } else -1

                var scanned = 0
                while (c.moveToNext() && scanned < 250 && matches.size < safeLimit) {
                    scanned++
                    val id = c.getLong(idIdx)
                    val displayName = if (nameIdx >= 0) c.getString(nameIdx).orEmpty() else "IMG_$id"
                    val bucket = if (bucketIdx >= 0) c.getString(bucketIdx).orEmpty() else ""
                    val relPath = if (relIdx >= 0) c.getString(relIdx).orEmpty() else ""
                    val takenMs = if (takenIdx >= 0) c.getLong(takenIdx) else 0L
                    val addedSec = if (addedIdx >= 0) c.getLong(addedIdx) else 0L
                    val dateMs = if (takenMs > 0L) takenMs else addedSec * 1000L
                    val mime = if (mimeIdx >= 0) c.getString(mimeIdx).orEmpty().ifBlank { "image/*" } else "image/*"

                    val meta = "$displayName $bucket $relPath".lowercase(Locale.ROOT)
                    if (wantsToday && dateMs < startOfTodayMs) continue
                    if (wantsScreenshots && !meta.contains("screenshot")) continue
                    if (wantsWhatsApp && !meta.contains("whatsapp")) continue
                    if (wantsCamera && !meta.contains("camera") && !meta.contains("dcim") && !displayName.lowercase(Locale.ROOT).startsWith("img_")) continue
                    if (!wantsLatest && !wantsToday && !wantsScreenshots && !wantsWhatsApp && !wantsCamera && keywordTokens.isNotEmpty()) {
                        if (keywordTokens.none { meta.contains(it) }) continue
                    }

                    matches += GalleryPhotoMatch(
                        uri = ContentUris.withAppendedId(collection, id),
                        displayName = displayName,
                        bucketName = bucket.ifBlank { "Gallery" },
                        dateTakenMs = dateMs,
                        mimeType = mime
                    )
                }
            }
        } catch (e: Exception) {
            return PhotoToolResult(
                success = false,
                verified = false,
                status = "gallery_query_error",
                message = "Couldn't read gallery photos: ${e.message ?: "unknown error"}"
            )
        }

        return if (matches.isNotEmpty()) {
            val summary = matches.joinToString("\n") { "• ${it.displayName} (${it.bucketName})" }
            PhotoToolResult(
                success = true,
                verified = true,
                status = "photos_found",
                message = "Found ${matches.size} photo(s):\n$summary",
                matches = matches
            )
        } else {
            PhotoToolResult(
                success = false,
                verified = false,
                status = "no_photos_found",
                message = "I couldn't find any gallery photos matching \"$query\"."
            )
        }
    }

    /**
     * Shares an attached or searched gallery photo to a target app (explicit package targeting)
     * with mandatory Allow/Cancel confirmation gate and FLAG_GRANT_READ_URI_PERMISSION.
     */
    suspend fun selectAndSharePhoto(
        context: Context,
        query: String = "latest",
        targetApp: String = "",
        recipient: String = "",
        attachedUri: Uri? = null,
        confirmFn: suspend (title: String, detail: String) -> Boolean
    ): PhotoToolResult {
        val resolvedUri: Uri
        val resolvedLabel: String
        val resolvedMime: String

        if (attachedUri != null) {
            resolvedUri = attachedUri
            resolvedLabel = "attached photo"
            resolvedMime = context.contentResolver.getType(attachedUri)?.takeIf { it.startsWith("image/") } ?: "image/*"
        } else {
            val searchRes = searchGalleryPhotos(context, query = query, limit = 3)
            if (!searchRes.success || searchRes.matches.isEmpty()) {
                return searchRes
            }
            val qLower = query.lowercase(Locale.ROOT)
            val isExplicitLatest = qLower.contains("latest") || qLower.contains("last") || qLower.contains("recent")
            if (searchRes.matches.size > 1 && !isExplicitLatest && !qLower.contains("aaj") && !qLower.contains("today")) {
                val names = searchRes.matches.mapIndexed { idx, m -> "${idx + 1}. ${m.displayName} (${m.bucketName})" }
                    .joinToString("\n")
                return PhotoToolResult(
                    success = false,
                    verified = false,
                    status = "ambiguous_photo",
                    message = "Found multiple photos matching \"$query\". Please specify which one:\n$names",
                    matches = searchRes.matches
                )
            }
            val pick = searchRes.matches.first()
            resolvedUri = pick.uri
            resolvedLabel = pick.displayName
            resolvedMime = pick.mimeType
        }

        val targetPkg = if (targetApp.isNotBlank()) PhoneControlTools.resolveAppPackage(context, targetApp) else null
        val targetDisplay = when {
            recipient.isNotBlank() && targetApp.isNotBlank() -> "$recipient on $targetApp"
            targetApp.isNotBlank() -> targetApp
            recipient.isNotBlank() -> recipient
            else -> "Share Sheet"
        }

        val allowed = confirmFn(
            "Share Photo?",
            "Share \"$resolvedLabel\" to $targetDisplay?"
        )
        if (!allowed) {
            return PhotoToolResult(
                success = false,
                verified = false,
                status = "cancelled",
                message = "Photo share cancelled."
            )
        }

        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = resolvedMime
            putExtra(Intent.EXTRA_STREAM, resolvedUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            if (!targetPkg.isNullOrBlank()) {
                setPackage(targetPkg)
            }
        }
        val finalIntent = if (!targetPkg.isNullOrBlank()) {
            sendIntent
        } else {
            Intent.createChooser(sendIntent, "Share Photo").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val launched = PhoneControlTools.launchIntentSafely(context, finalIntent)
        if (!launched) {
            return PhotoToolResult(
                success = false,
                verified = false,
                status = "share_launch_failed",
                message = "Couldn't open $targetDisplay to share \"$resolvedLabel\"."
            )
        }

        val verified = if (!targetPkg.isNullOrBlank()) {
            awaitPackageForeground(targetPkg, timeoutMs = 2500L)
        } else {
            delay(500L)
            true
        }

        return if (verified) {
            PhotoToolResult(
                success = true,
                verified = true,
                status = "photo_share_opened",
                message = "Opened $targetDisplay with \"$resolvedLabel\" ready to send."
            )
        } else {
            PhotoToolResult(
                success = false,
                verified = false,
                status = "share_unverified",
                message = "Launched share intent for \"$resolvedLabel\", but couldn't confirm $targetDisplay opened."
            )
        }
    }

    /**
     * Opens an attached or searched gallery photo inside the system image editor using ACTION_EDIT
     * with read/write URI permission grants and post-launch foreground verification.
     */
    suspend fun openPhotoForEditing(
        context: Context,
        query: String = "latest",
        attachedUri: Uri? = null
    ): PhotoToolResult {
        val targetUri: Uri
        val label: String
        val mime: String

        if (attachedUri != null) {
            targetUri = attachedUri
            label = "attached photo"
            mime = context.contentResolver.getType(attachedUri)?.takeIf { it.startsWith("image/") } ?: "image/*"
        } else {
            val found = searchGalleryPhotos(context, query = query, limit = 1)
            if (!found.success || found.matches.isEmpty()) return found
            val first = found.matches.first()
            targetUri = first.uri
            label = first.displayName
            mime = first.mimeType
        }

        val editIntent = Intent(Intent.ACTION_EDIT).apply {
            setDataAndType(targetUri, mime)
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_ACTIVITY_NEW_TASK
            )
        }

        val beforePkg = VesperAccessibilityService.currentPackageName.value.orEmpty()
        val launched = PhoneControlTools.launchIntentSafely(context, editIntent)
        if (!launched) {
            return PhotoToolResult(
                success = false,
                verified = false,
                status = "no_editor",
                message = "No compatible photo editor app was found to edit \"$label\"."
            )
        }

        val leftOwnApp = awaitForegroundChange(previousPkg = beforePkg, ownPkg = context.packageName, timeoutMs = 2500L)
        return if (leftOwnApp) {
            PhotoToolResult(
                success = true,
                verified = true,
                status = "editor_opened",
                message = "Opened \"$label\" in the photo editor."
            )
        } else {
            PhotoToolResult(
                success = false,
                verified = false,
                status = "editor_unverified",
                message = "Sent edit request for \"$label\", but couldn't confirm the photo editor opened."
            )
        }
    }

    fun normalizeLens(raw: String): String {
        val lower = raw.trim().lowercase(Locale.ROOT)
        return when {
            lower.contains("front") || lower.contains("selfie") || lower.contains("aage") || lower.contains("samne") -> "front"
            else -> "back"
        }
    }

    private fun applyLensExtras(intent: Intent, wantFront: Boolean) {
        val facing = if (wantFront) CAMERA_FACING_FRONT else CAMERA_FACING_BACK
        intent.putExtra("android.intent.extras.CAMERA_FACING", facing)
        intent.putExtra("android.intent.extra.USE_FRONT_CAMERA", wantFront)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            intent.putExtra("android.intent.extras.LENS_FACING_FRONT", if (wantFront) 1 else 0)
            intent.putExtra("android.intent.extras.LENS_FACING_BACK", if (wantFront) 0 else 1)
        }
    }

    private fun isCameraPackage(pkg: String): Boolean =
        pkg.contains("camera") || pkg.contains("opencamera") || pkg.contains("gcam") || pkg.contains("cam")

    private suspend fun awaitCameraForeground(timeoutMs: Long): Boolean {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            val pkg = VesperAccessibilityService.currentPackageName.value.orEmpty().lowercase(Locale.ROOT)
            if (isCameraPackage(pkg)) return true
            delay(200L)
        }
        return false
    }

    private suspend fun awaitPackageForeground(expectedPkg: String, timeoutMs: Long): Boolean {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            val current = VesperAccessibilityService.currentPackageName.value.orEmpty()
            if (current.equals(expectedPkg, ignoreCase = true)) return true
            delay(200L)
        }
        return false
    }

    private suspend fun awaitForegroundChange(previousPkg: String, ownPkg: String, timeoutMs: Long): Boolean {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            val current = VesperAccessibilityService.currentPackageName.value.orEmpty()
            if (current.isNotBlank() && current != ownPkg && current != previousPkg) return true
            delay(200L)
        }
        return false
    }

    private suspend fun tapShutterButton(a11y: VesperAccessibilityService?): Boolean {
        if (a11y == null) return false
        for (label in SHUTTER_LABELS) {
            if (a11y.clickByTextOrId(label)) return true
        }
        return a11y.clickByTextOrId("shutter_button") ||
            a11y.clickByTextOrId("camera_shutter_button")
    }

    private suspend fun tryEnsureLensViaAccessibility(a11y: VesperAccessibilityService?, wantFront: Boolean): Boolean {
        if (a11y == null) return false
        val targetHint = if (wantFront) "front" else "back"
        val currentSnapshot = a11y.perceiveScreen().compactText.lowercase(Locale.ROOT)
        val alreadyOnRequested = if (wantFront) {
            currentSnapshot.contains("switch to back") || currentSnapshot.contains("switch to rear")
        } else {
            currentSnapshot.contains("switch to front")
        }
        if (alreadyOnRequested) return true

        val preferred = if (wantFront) {
            listOf("switch to front", "front camera", "switch camera", "flip camera", "toggle camera")
        } else {
            listOf("switch to back", "switch to rear", "rear camera", "back camera", "switch camera", "flip camera")
        }
        for (label in preferred + FLIP_CAMERA_LABELS) {
            if (a11y.clickByTextOrId(label)) return true
        }
        return a11y.clickByTextOrId("camera_switch_button") ||
            a11y.clickByTextOrId(targetHint)
    }

    private fun queryLatestImageId(context: Context): Long {
        return try {
            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
            val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"
            context.contentResolver.query(
                collection,
                arrayOf(MediaStore.Images.Media._ID),
                null,
                null,
                sortOrder
            )?.use { c ->
                if (c.moveToFirst()) c.getLong(0) else -1L
            } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    private suspend fun awaitNewMediaStoreImage(
        context: Context,
        baselineTopId: Long,
        baselineMs: Long,
        timeoutMs: Long
    ): GalleryPhotoMatch? {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            val found = searchGalleryPhotos(context, query = "latest", limit = 1).matches.firstOrNull()
            if (found != null) {
                val id = try {
                    ContentUris.parseId(found.uri)
                } catch (_: Exception) {
                    -1L
                }
                if ((baselineTopId >= 0L && id > baselineTopId) || found.dateTakenMs >= baselineMs - 2000L) {
                    return found
                }
            }
            delay(350L)
        }
        return null
    }

    /** Utility exposed for Intent builders checking permission status cleanly. */
    fun canOpenAppSettingsForMedia(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
