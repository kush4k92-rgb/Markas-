package com.vesper.assistant.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vesper.assistant.R
import android.os.Build
import com.vesper.assistant.core.phone_control.PermissionCategory
import com.vesper.assistant.core.phone_control.PermissionId
import com.vesper.assistant.core.phone_control.PermissionItemState
import com.vesper.assistant.core.phone_control.PermissionManager
import com.vesper.assistant.core.phone_control.PermissionsSummary
import com.vesper.assistant.ui.theme.AmberWarning
import com.vesper.assistant.ui.theme.CoolGrey
import com.vesper.assistant.ui.theme.CrispWhite
import com.vesper.assistant.ui.theme.CyanBlueBrush
import com.vesper.assistant.ui.theme.CyanGlowBorder
import com.vesper.assistant.ui.theme.CyanGlowWash
import com.vesper.assistant.ui.theme.EnabledGreen
import com.vesper.assistant.ui.theme.NavyBackground
import com.vesper.assistant.ui.theme.NeonCyan
import com.vesper.assistant.ui.theme.SlateBorder
import com.vesper.assistant.ui.theme.SlateSurface
import com.vesper.assistant.ui.theme.SlateSurfaceAlt

/**
 * Slim, compact PermissionsScreen with live ON_RESUME refresh, progress summary bar,
 * one-tap standard runtime permission request, Android 13+ restricted settings tip,
 * and direct System Settings shortcuts for all 16 phone & app control permissions.
 */
@Composable
fun PermissionsScreen(
    summary: PermissionsSummary,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var tipDismissed by remember { mutableStateOf(false) }

    val multiPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        onRefresh()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onRefresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(NavyBackground)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Slim Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("permissions_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.cd_back),
                    tint = CrispWhite
                )
            }
            Text(
                text = stringResource(R.string.permissions_title),
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 20.sp
                ),
                color = CrispWhite,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Top Summary Bar
            item(key = "summary_card") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = SlateSurface,
                    border = BorderStroke(1.dp, SlateBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("permissions_summary_card")
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.permissions_summary_format,
                                    summary.grantedCount,
                                    summary.totalCount
                                ),
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp
                                ),
                                color = CrispWhite
                            )
                            Text(
                                text = "${(summary.progressFraction * 100).toInt()}%",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp
                                ),
                                color = if (summary.grantedCount == summary.totalCount) EnabledGreen else NeonCyan
                            )
                        }

                        LinearProgressIndicator(
                            progress = { summary.progressFraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = NeonCyan,
                            trackColor = SlateSurfaceAlt
                        )

                        val missingRuntime = PermissionManager.standardRuntimePermissions(context)
                        if (missingRuntime.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .height(40.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(CyanBlueBrush)
                                    .clickable { multiPermissionLauncher.launch(missingRuntime) }
                                    .testTag("grant_standard_permissions_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = stringResource(R.string.permissions_grant_standard),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 13.sp
                                    ),
                                    color = NavyBackground
                                )
                            }
                        }
                    }
                }
            }

            // Android 13+ Restricted Settings & Xiaomi/Redmi/POCO (MIUI 14 / HyperOS) Helper Banner
            item(key = "restricted_tip") {
                val missingNotificationsApi33 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    summary.runtimeItems.any { it.id == PermissionId.NOTIFICATIONS && !it.isGranted }
                AnimatedVisibility(
                    visible = (summary.needsRestrictedSettingsTip || missingNotificationsApi33) && !tipDismissed,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = AmberWarning.copy(alpha = 0.10f),
                        border = BorderStroke(1.dp, AmberWarning.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("restricted_settings_banner")
                    ) {
                        Column(
                            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Info,
                                    contentDescription = null,
                                    tint = AmberWarning,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.permissions_restricted_tip),
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                    color = CrispWhite,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = { tipDismissed = true },
                                    modifier = Modifier.testTag("dismiss_restricted_tip_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.cd_dismiss),
                                        tint = CoolGrey,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = { PermissionManager.openAppInfo(context) },
                                shape = RoundedCornerShape(9.dp),
                                border = BorderStroke(1.dp, AmberWarning.copy(alpha = 0.7f)),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = AmberWarning),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .height(34.dp)
                                    .testTag("open_app_info_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.permissions_open_app_info),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }

            // Section 1: Core Control Permissions (System Special Access)
            item(key = "section_core") {
                PermissionSectionHeader(stringResource(R.string.permissions_section_core))
            }

            items(summary.coreItems, key = { it.id.name }) { item ->
                SlimPermissionCard(
                    item = item,
                    onAction = { PermissionManager.openSpecialPermissionSettings(context, item.id) }
                )
            }

            // Section 2: Direct Action & Hardware Permissions (Runtime)
            item(key = "section_runtime") {
                PermissionSectionHeader(
                    text = stringResource(R.string.permissions_section_runtime),
                    topPadding = 6
                )
            }

            items(summary.runtimeItems, key = { it.id.name }) { item ->
                SlimPermissionCard(
                    item = item,
                    onAction = {
                        if (!item.isGranted && item.runtimePermissions.isNotEmpty()) {
                            multiPermissionLauncher.launch(item.runtimePermissions.toTypedArray())
                        } else {
                            PermissionManager.openAppInfo(context)
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun PermissionSectionHeader(
    text: String,
    topPadding: Int = 2
) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall.copy(
            fontWeight = FontWeight.SemiBold,
            fontSize = 11.sp,
            letterSpacing = 1.0.sp
        ),
        color = NeonCyan,
        modifier = Modifier.padding(start = 4.dp, top = topPadding.dp, bottom = 2.dp)
    )
}

@Composable
private fun SlimPermissionCard(
    item: PermissionItemState,
    onAction: () -> Unit
) {
    val isCore = item.category == PermissionCategory.CORE_SPECIAL
    val badgeColor = if (item.isGranted) EnabledGreen else CoolGrey
    val badgeText = when {
        item.isGranted -> stringResource(R.string.permissions_status_granted)
        isCore -> stringResource(R.string.permissions_status_off)
        else -> stringResource(R.string.permissions_status_allow)
    }

    val isNotificationsRequired = item.id == PermissionId.NOTIFICATIONS &&
        !item.isGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    Surface(
        onClick = onAction,
        shape = RoundedCornerShape(12.dp),
        color = SlateSurface,
        border = BorderStroke(
            width = 1.dp,
            color = when {
                item.isGranted -> EnabledGreen.copy(alpha = 0.28f)
                isNotificationsRequired -> AmberWarning.copy(alpha = 0.55f)
                else -> SlateBorder
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("permission_card_${item.id.name.lowercase()}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.5.sp
                    ),
                    color = CrispWhite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = item.purpose,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                    color = CoolGrey,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = if (item.isGranted) EnabledGreen.copy(alpha = 0.14f) else CyanGlowWash,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (item.isGranted) EnabledGreen.copy(alpha = 0.55f) else CyanGlowBorder
                )
            ) {
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.sp
                    ),
                    color = if (item.isGranted) badgeColor else NeonCyan,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
    }
}
