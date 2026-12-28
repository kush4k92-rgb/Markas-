package com.vesper.assistant.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.BubbleChart
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vesper.assistant.R
import com.vesper.assistant.core.config.BrandConfig
import com.vesper.assistant.core.config.CrashLogEntry
import com.vesper.assistant.core.config.CrashLogStore
import com.vesper.assistant.core.config.ExecutionMode
import com.vesper.assistant.core.phone_control.DiagnosticsSnapshot
import com.vesper.assistant.core.phone_control.PermissionManager
import com.vesper.assistant.core.phone_control.PermissionsSummary
import com.vesper.assistant.ui.theme.CallRed
import com.vesper.assistant.ui.theme.CoolGrey
import com.vesper.assistant.ui.theme.CrispWhite
import com.vesper.assistant.ui.theme.CyanBlueBrush
import com.vesper.assistant.ui.theme.CyanGlowWash
import com.vesper.assistant.ui.theme.NavyBackground
import com.vesper.assistant.ui.theme.NeonCyan
import com.vesper.assistant.ui.theme.SlateBorder
import com.vesper.assistant.ui.theme.SlateSurface
import com.vesper.assistant.ui.theme.SlateSurfaceAlt
import java.util.Locale

/**
 * Custom App settings screen for Phone & App Control.
 * Displays Permissions card plus a slim live Diagnostics card (service status,
 * automation state, last 10 trace steps, exact error reason, and OEM Battery/AutoStart helper).
 */
@Composable
fun CustomAppScreen(
    permissionsSummary: PermissionsSummary,
    diagnostics: DiagnosticsSnapshot = DiagnosticsSnapshot(),
    latestCrashReport: CrashLogEntry? = null,
    executionMode: ExecutionMode = ExecutionMode.FAST,
    protectedAppsCount: Int = 0,
    floatingTriggerEnabled: Boolean = false,
    soundCuesEnabled: Boolean = true,
    onSelectExecutionMode: (ExecutionMode) -> Unit = {},
    onOpenPrivacyShield: () -> Unit = {},
    onToggleFloatingTrigger: (Boolean) -> Unit = {},
    onToggleSoundCues: (Boolean) -> Unit = {},
    onRefreshDiagnostics: () -> Unit = {},
    onOpenPermissions: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        onRefreshDiagnostics()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(NavyBackground)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 16.dp, top = 6.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("custom_app_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.cd_back),
                    tint = CrispWhite
                )
            }
            Text(
                text = stringResource(R.string.custom_app_title),
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 20.sp
                ),
                color = CrispWhite,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Slim Fast | BG segmented mode toggle
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = SlateSurface,
                border = BorderStroke(1.dp, SlateBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(SlateSurfaceAlt)
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ExecutionMode.entries.forEach { mode ->
                            val active = executionMode == mode
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(8.dp))
                                    .then(
                                        if (active) Modifier.background(CyanBlueBrush)
                                        else Modifier
                                    )
                                    .clickable { onSelectExecutionMode(mode) }
                                    .testTag("custom_app_mode_${mode.id}"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = mode.label,
                                    color = if (active) NavyBackground else CoolGrey,
                                    fontSize = 13.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }
                    Text(
                        text = if (executionMode == ExecutionMode.FAST) {
                            stringResource(R.string.mode_fast_hint)
                        } else {
                            stringResource(R.string.mode_bg_hint)
                        },
                        color = CoolGrey,
                        fontSize = 11.5.sp,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            }

            SettingsNavigationCard(
                icon = Icons.Rounded.Security,
                title = stringResource(R.string.permissions_title),
                subtitle = stringResource(
                    R.string.permissions_counter_format,
                    permissionsSummary.grantedCount,
                    permissionsSummary.totalCount
                ),
                onClick = onOpenPermissions,
                testTag = "custom_app_permissions_card"
            )

            SettingsNavigationCard(
                icon = Icons.Rounded.Shield,
                title = stringResource(R.string.privacy_shield_title),
                subtitle = stringResource(R.string.privacy_shield_subtitle_format, protectedAppsCount),
                onClick = onOpenPrivacyShield,
                testTag = "custom_app_privacy_shield_card"
            )

            SettingsNavigationCard(
                icon = Icons.Rounded.Mic,
                title = stringResource(R.string.default_assistant_title),
                subtitle = stringResource(R.string.default_assistant_subtitle),
                onClick = { openDefaultAssistantSettings(context) },
                testTag = "custom_app_default_assistant_card"
            )

            // Floating Quick Trigger Toggle (OFF by default)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = SlateSurface,
                border = BorderStroke(1.dp, SlateBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(CyanGlowWash),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BubbleChart,
                            contentDescription = null,
                            tint = NeonCyan,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.floating_trigger_title),
                            color = CrispWhite,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.floating_trigger_subtitle),
                            color = CoolGrey,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Switch(
                        checked = floatingTriggerEnabled,
                        onCheckedChange = onToggleFloatingTrigger,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = NavyBackground,
                            checkedTrackColor = NeonCyan,
                            uncheckedThumbColor = CoolGrey,
                            uncheckedTrackColor = SlateSurfaceAlt,
                            uncheckedBorderColor = SlateBorder
                        ),
                        modifier = Modifier.testTag("custom_app_floating_trigger_switch")
                    )
                }
            }

            // Sound Cues Toggle (ON by default, honors Silent/Vibrate/DND)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = SlateSurface,
                border = BorderStroke(1.dp, SlateBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(CyanGlowWash),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = NeonCyan,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.sound_cues_title),
                            color = CrispWhite,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.sound_cues_subtitle),
                            color = CoolGrey,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Switch(
                        checked = soundCuesEnabled,
                        onCheckedChange = onToggleSoundCues,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = NavyBackground,
                            checkedTrackColor = NeonCyan,
                            uncheckedThumbColor = CoolGrey,
                            uncheckedTrackColor = SlateSurfaceAlt,
                            uncheckedBorderColor = SlateBorder
                        ),
                        modifier = Modifier.testTag("custom_app_sound_cues_switch")
                    )
                }
            }

            DiagnosticsCard(
                diagnostics = diagnostics,
                latestCrashReport = latestCrashReport,
                onCopyDiagnostics = {
                    val report = buildSanitizedDiagnosticsReport(diagnostics, latestCrashReport)
                    val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cb?.setPrimaryClip(ClipData.newPlainText("VESPER Diagnostics", report))
                },
                onOpenOemHelper = { openOemAutoStartHelper(context) }
            )
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

private fun openDefaultAssistantSettings(context: Context) {
    val intent = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(intent)
    } catch (_: Exception) {
        PermissionManager.openAppInfo(context)
    }
}

@Composable
private fun DiagnosticsCard(
    diagnostics: DiagnosticsSnapshot,
    latestCrashReport: CrashLogEntry?,
    onCopyDiagnostics: () -> Unit,
    onOpenOemHelper: () -> Unit
) {
    var copiedFeedback by remember { mutableStateOf(false) }
    LaunchedEffect(copiedFeedback) {
        if (copiedFeedback) {
            kotlinx.coroutines.delay(2_000L)
            copiedFeedback = false
        }
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SlateSurface,
        border = BorderStroke(1.dp, SlateBorder),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("custom_app_diagnostics_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(SlateSurfaceAlt),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MonitorHeart,
                        contentDescription = stringResource(R.string.diagnostics_title),
                        tint = NeonCyan,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.diagnostics_title),
                        color = CrispWhite,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(R.string.diagnostics_subtitle),
                        color = CoolGrey,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = diagnostics.state.name,
                    color = if (diagnostics.state.name == "IDLE") CoolGrey else NeonCyan,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            // Live status pills
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DiagnosticStatusPill(
                    label = stringResource(R.string.diagnostics_accessibility),
                    active = diagnostics.accessibilityConnected,
                    activeText = stringResource(R.string.diagnostics_connected),
                    inactiveText = stringResource(R.string.diagnostics_disconnected),
                    modifier = Modifier.weight(1f)
                )
                DiagnosticStatusPill(
                    label = stringResource(R.string.diagnostics_overlay),
                    active = diagnostics.overlayActive,
                    activeText = stringResource(R.string.diagnostics_active),
                    inactiveText = stringResource(R.string.diagnostics_off),
                    modifier = Modifier.weight(1f)
                )
                DiagnosticStatusPill(
                    label = stringResource(R.string.diagnostics_notifications),
                    active = diagnostics.notificationsConnected,
                    activeText = stringResource(R.string.diagnostics_connected),
                    inactiveText = stringResource(R.string.diagnostics_off),
                    modifier = Modifier.weight(1f)
                )
            }

            HorizontalDivider(thickness = 1.dp, color = SlateBorder)

            // Last Task Trace (rolling last 10 steps + exact error reason)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.diagnostics_trace_title),
                    color = CrispWhite,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (!diagnostics.lastError.isNullOrBlank()) {
                    Text(
                        text = "Error: ${diagnostics.lastError}",
                        color = CallRed,
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (diagnostics.lastTrace.isEmpty()) {
                    Text(
                        text = stringResource(R.string.diagnostics_trace_empty),
                        color = CoolGrey,
                        fontSize = 11.5.sp
                    )
                } else {
                    diagnostics.lastTrace.takeLast(10).reversed().forEach { entry ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(top = 5.dp)
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(if (entry.success) NeonCyan else CallRed)
                            )
                            Text(
                                text = "S${entry.step} ${entry.action}: ${entry.detail}",
                                color = if (entry.success) CoolGrey else CallRed,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = SlateBorder)

            // Latest Crash Report + 1-tap Copy Diagnostics
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.diagnostics_crash_title),
                    color = CrispWhite,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (latestCrashReport == null) {
                    Text(
                        text = stringResource(R.string.diagnostics_no_crashes),
                        color = CoolGrey,
                        fontSize = 11.5.sp
                    )
                } else {
                    val sanitizedMsg = CrashLogStore.sanitizeSensitiveText(
                        latestCrashReport.message.ifBlank { latestCrashReport.stackTop.lineSequence().firstOrNull().orEmpty() }
                    )
                    Text(
                        text = "${latestCrashReport.exceptionType}: ${sanitizedMsg.ifBlank { "Captured uncaught exception" }}",
                        color = CallRed,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(SlateSurfaceAlt)
                    .clickable {
                        onCopyDiagnostics()
                        copiedFeedback = true
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag("diagnostics_copy_button"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = stringResource(R.string.diagnostics_copy_button),
                    tint = NeonCyan,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (copiedFeedback) {
                        stringResource(R.string.diagnostics_copied_msg)
                    } else {
                        stringResource(R.string.diagnostics_copy_button)
                    },
                    color = if (copiedFeedback) NeonCyan else CrispWhite,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            // OEM Battery & AutoStart helper link (min 48.dp touch target)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(SlateSurfaceAlt)
                    .clickable(onClick = onOpenOemHelper)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag("diagnostics_oem_helper_button"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.BatterySaver,
                    contentDescription = stringResource(R.string.diagnostics_oem_helper),
                    tint = NeonCyan,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.diagnostics_oem_helper),
                    color = CrispWhite,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = CoolGrey,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

private fun buildSanitizedDiagnosticsReport(
    diagnostics: DiagnosticsSnapshot,
    crash: CrashLogEntry?
): String = CrashLogStore.sanitizeSensitiveText(
    buildString {
        appendLine("${BrandConfig.BRAND_WORDMARK} Diagnostics v${BrandConfig.versionName} (${BrandConfig.versionCode}) | SDK ${Build.VERSION.SDK_INT}")
        appendLine("Accessibility=${diagnostics.accessibilityConnected}, Overlay=${diagnostics.overlayActive}, Notifications=${diagnostics.notificationsConnected}, State=${diagnostics.state.name}")
        diagnostics.lastError?.takeIf { it.isNotBlank() }?.let { appendLine("LastError: $it") }
        if (diagnostics.lastTrace.isNotEmpty()) {
            appendLine("Trace:")
            diagnostics.lastTrace.takeLast(10).forEach { entry ->
                appendLine("  S${entry.step} [${if (entry.success) "OK" else "ERR"}] ${entry.action}: ${entry.detail}")
            }
        }
        if (crash != null) {
            appendLine("LastCrash (${crash.appVersion}, SDK ${crash.androidSdk}): ${crash.exceptionType}: ${crash.message}")
            if (crash.stackTop.isNotBlank()) appendLine(crash.stackTop)
        } else {
            appendLine("LastCrash: None")
        }
    }
)

@Composable
private fun DiagnosticStatusPill(
    label: String,
    active: Boolean,
    activeText: String,
    inactiveText: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(SlateSurfaceAlt)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            color = CoolGrey,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (active) NeonCyan else CoolGrey)
            )
            Text(
                text = if (active) activeText else inactiveText,
                color = if (active) CrispWhite else CoolGrey,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun openOemAutoStartHelper(context: Context) {
    val manufacturer = Build.MANUFACTURER.orEmpty().lowercase(Locale.ROOT)
    val oemIntents = when {
        manufacturer.contains("xiaomi") || manufacturer.contains("redmi") || manufacturer.contains("poco") -> listOf(
            Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
            Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.powercenter.PowerSettings"))
        )
        manufacturer.contains("vivo") || manufacturer.contains("iqoo") -> listOf(
            Intent().setComponent(ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity")),
            Intent().setComponent(ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"))
        )
        manufacturer.contains("oppo") || manufacturer.contains("oneplus") || manufacturer.contains("realme") -> listOf(
            Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")),
            Intent().setComponent(ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity")),
            Intent().setComponent(ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"))
        )
        manufacturer.contains("samsung") -> listOf(
            Intent().setComponent(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")),
            Intent().setComponent(ComponentName("com.samsung.android.sm", "com.samsung.android.sm.ui.battery.BatteryActivity"))
        )
        else -> emptyList()
    }

    for (intent in oemIntents) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return
        } catch (_: Exception) {
        }
    }

    try {
        context.startActivity(
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: Exception) {
        PermissionManager.openAppInfo(context)
    }
}
