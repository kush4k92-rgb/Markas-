package com.vesper.assistant.core.phone_control

import android.Manifest
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import androidx.core.content.ContextCompat

enum class PermissionCategory { CORE_SPECIAL, RUNTIME }

enum class PermissionId {
    ACCESSIBILITY,
    OVERLAY,
    NOTIFICATION_ACCESS,
    WRITE_SETTINGS,
    USAGE_ACCESS,
    IGNORE_BATTERY,
    DND_ACCESS,
    MICROPHONE,
    CONTACTS,
    PHONE_CALLS,
    SMS,
    BLUETOOTH,
    CAMERA,
    ALARMS_CALENDAR,
    FILES_MEDIA,
    NOTIFICATIONS
}

data class PermissionItemState(
    val id: PermissionId,
    val title: String,
    val purpose: String,
    val category: PermissionCategory,
    val isGranted: Boolean,
    val runtimePermissions: List<String> = emptyList()
)

data class PermissionsSummary(
    val items: List<PermissionItemState>,
    val grantedCount: Int,
    val totalCount: Int
) {
    val coreItems: List<PermissionItemState>
        get() = items.filter { it.category == PermissionCategory.CORE_SPECIAL }

    val runtimeItems: List<PermissionItemState>
        get() = items.filter { it.category == PermissionCategory.RUNTIME }

    val needsRestrictedSettingsTip: Boolean
        get() = items.any {
            (it.id == PermissionId.ACCESSIBILITY || it.id == PermissionId.NOTIFICATION_ACCESS) && !it.isGranted
        }

    val progressFraction: Float
        get() = if (totalCount == 0) 0f else grantedCount.toFloat() / totalCount.toFloat()
}

/**
 * Checks live grant status across API 24–37 for all 15 VESPER phone & app control permissions
 * and builds direct Android System Settings intents with safe fallbacks.
 */
object PermissionManager {

    fun loadSummary(context: Context): PermissionsSummary {
        val items = listOf(
            // Section 1: Core Control Permissions (System Special Access)
            PermissionItemState(
                id = PermissionId.ACCESSIBILITY,
                title = "Accessibility Service",
                purpose = "Read screen, tap, swipe, scroll & type inside any app.",
                category = PermissionCategory.CORE_SPECIAL,
                isGranted = isAccessibilityEnabled(context)
            ),
            PermissionItemState(
                id = PermissionId.OVERLAY,
                title = "Display Over Other Apps",
                purpose = "Floating live status overlay & confirmation popups.",
                category = PermissionCategory.CORE_SPECIAL,
                isGranted = Settings.canDrawOverlays(context)
            ),
            PermissionItemState(
                id = PermissionId.NOTIFICATION_ACCESS,
                title = "Notification Access",
                purpose = "Read & reply to WhatsApp, SMS & app notifications.",
                category = PermissionCategory.CORE_SPECIAL,
                isGranted = isNotificationAccessEnabled(context)
            ),
            PermissionItemState(
                id = PermissionId.WRITE_SETTINGS,
                title = "Modify System Settings",
                purpose = "Brightness, auto-rotate & screen timeout.",
                category = PermissionCategory.CORE_SPECIAL,
                isGranted = Settings.System.canWrite(context)
            ),
            PermissionItemState(
                id = PermissionId.USAGE_ACCESS,
                title = "Usage Access",
                purpose = "Detect active foreground app.",
                category = PermissionCategory.CORE_SPECIAL,
                isGranted = isUsageAccessEnabled(context)
            ),
            PermissionItemState(
                id = PermissionId.IGNORE_BATTERY,
                title = "Unrestricted Battery",
                purpose = "Keep voice & automation running in background.",
                category = PermissionCategory.CORE_SPECIAL,
                isGranted = isIgnoringBatteryOptimizations(context)
            ),
            PermissionItemState(
                id = PermissionId.DND_ACCESS,
                title = "Do Not Disturb Access",
                purpose = "Switch silent, vibrate, ring & DND.",
                category = PermissionCategory.CORE_SPECIAL,
                isGranted = isDndAccessGranted(context)
            ),

            // Section 2: Direct Action & Hardware Permissions (Runtime)
            runtimeItem(
                context = context,
                id = PermissionId.MICROPHONE,
                title = "Microphone",
                purpose = "Real-time voice commands.",
                permissions = listOf(Manifest.permission.RECORD_AUDIO)
            ),
            runtimeItem(
                context = context,
                id = PermissionId.CONTACTS,
                title = "Contacts",
                purpose = "Find & save contacts by name.",
                permissions = listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
            ),
            runtimeItem(
                context = context,
                id = PermissionId.PHONE_CALLS,
                title = "Phone & Calls",
                purpose = "Place calls & manage call state.",
                permissions = listOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE)
            ),
            runtimeItem(
                context = context,
                id = PermissionId.SMS,
                title = "SMS Messages",
                purpose = "Read & send text messages directly.",
                permissions = listOf(Manifest.permission.SEND_SMS, Manifest.permission.READ_SMS)
            ),
            runtimeItem(
                context = context,
                id = PermissionId.BLUETOOTH,
                title = "Bluetooth & Nearby",
                purpose = "Connect/toggle Bluetooth devices.",
                permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    listOf(Manifest.permission.BLUETOOTH_CONNECT)
                } else {
                    emptyList()
                }
            ),
            runtimeItem(
                context = context,
                id = PermissionId.CAMERA,
                title = "Camera & Flashlight",
                purpose = "Torch ON/OFF & camera actions.",
                permissions = listOf(Manifest.permission.CAMERA)
            ),
            runtimeItem(
                context = context,
                id = PermissionId.ALARMS_CALENDAR,
                title = "Alarms & Calendar",
                purpose = "Set alarms, timers & calendar events.",
                permissions = listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
            ),
            runtimeItem(
                context = context,
                id = PermissionId.FILES_MEDIA,
                title = "Files & Media",
                purpose = "Access media for sharing.",
                permissions = mediaPermissionsForSdk()
            ),
            runtimeItem(
                context = context,
                id = PermissionId.NOTIFICATIONS,
                title = "Notifications",
                purpose = "Voice call controls, status alerts & handoff notices.",
                permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    listOf(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    emptyList()
                }
            )
        )

        return summarize(items)
    }

    fun summarize(items: List<PermissionItemState>): PermissionsSummary =
        PermissionsSummary(
            items = items,
            grantedCount = items.count { it.isGranted },
            totalCount = items.size
        )

    fun mediaPermissionsForSdk(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.READ_MEDIA_IMAGES)
        } else {
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    fun standardRuntimePermissions(context: Context): Array<String> {
        val list = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list += Manifest.permission.POST_NOTIFICATIONS
        }
        loadSummary(context).runtimeItems
            .filterNot { it.isGranted }
            .forEach { item ->
                list += item.runtimePermissions
            }
        return list.distinct().toTypedArray()
    }

    fun arePermissionsGranted(context: Context, permissions: List<String>): Boolean {
        if (permissions.isEmpty()) return true
        return permissions.all { perm ->
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun isAccessibilityEnabled(context: Context): Boolean {
        if (VesperAccessibilityService.isServiceActive()) return true
        return try {
            val expected = ComponentName(context, VesperAccessibilityService::class.java).flattenToString()
            val expectedShort = ComponentName(context, VesperAccessibilityService::class.java).flattenToShortString()
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            enabled.split(':').any {
                it.equals(expected, ignoreCase = true) || it.equals(expectedShort, ignoreCase = true)
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isNotificationAccessEnabled(context: Context): Boolean {
        if (VesperNotificationService.isServiceActive()) return true
        return try {
            val component = ComponentName(context, VesperNotificationService::class.java)
            val expected = component.flattenToString()
            val expectedShort = component.flattenToShortString()
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ).orEmpty()
            flat.split(':').any {
                matchesNotificationListenerEntry(it, expected, expectedShort)
            }
        } catch (_: Exception) {
            false
        }
    }

    fun matchesNotificationListenerEntry(
        entry: String,
        expectedFlat: String,
        expectedShort: String
    ): Boolean {
        val clean = entry.trim()
        if (clean.isEmpty()) return false
        return clean.equals(expectedFlat, ignoreCase = true) ||
            clean.equals(expectedShort, ignoreCase = true)
    }

    fun isUsageAccessEnabled(context: Context): Boolean = try {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        mode == AppOpsManager.MODE_ALLOWED
    } catch (_: Exception) {
        false
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean = try {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.isIgnoringBatteryOptimizations(context.packageName)
    } catch (_: Exception) {
        false
    }

    fun isDndAccessGranted(context: Context): Boolean = try {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.isNotificationPolicyAccessGranted
    } catch (_: Exception) {
        false
    }

    fun openSpecialPermissionSettings(context: Context, id: PermissionId) {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val intent = when (id) {
            PermissionId.ACCESSIBILITY -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            PermissionId.OVERLAY -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri)
            PermissionId.NOTIFICATION_ACCESS -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            PermissionId.WRITE_SETTINGS -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkgUri)
            PermissionId.USAGE_ACCESS -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            PermissionId.IGNORE_BATTERY -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri)
            PermissionId.DND_ACCESS -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
            else -> appDetailsIntent(context)
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        startActivitySafely(context, intent, fallback = appDetailsIntent(context))
    }

    fun openAppInfo(context: Context) {
        startActivitySafely(context, appDetailsIntent(context), fallback = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun appDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun startActivitySafely(context: Context, intent: Intent, fallback: Intent) {
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            try {
                context.startActivity(fallback)
            } catch (_: Exception) {
                // Ignore if device has no settings handler
            }
        }
    }

    private fun runtimeItem(
        context: Context,
        id: PermissionId,
        title: String,
        purpose: String,
        permissions: List<String>
    ): PermissionItemState = PermissionItemState(
        id = id,
        title = title,
        purpose = purpose,
        category = PermissionCategory.RUNTIME,
        isGranted = arePermissionsGranted(context, permissions),
        runtimePermissions = permissions
    )
}
