package com.vesper.assistant.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vesper.assistant.R
import com.vesper.assistant.core.config.BrandConfig
import com.vesper.assistant.ui.theme.CoolGrey
import com.vesper.assistant.ui.theme.CrispWhite
import com.vesper.assistant.ui.theme.CyanGlowWash
import com.vesper.assistant.ui.theme.NavyBackground
import com.vesper.assistant.ui.theme.NeonCyan
import com.vesper.assistant.ui.theme.SlateBorder
import com.vesper.assistant.ui.theme.SlateSurface

/**
 * Top-level Settings screen.
 * Clean, modular scrollable container designed so future sections (Memory, License/Plan, About)
 * can be added cleanly below AI Hub and Custom App without refactoring navigation or card styling.
 */
@Composable
fun SettingsScreen(
    memoryCount: Int = 0,
    memoryEnabled: Boolean = true,
    licenseLabel: String = "Free / Trial",
    appVersionName: String = "2.0.0",
    onOpenAiHub: () -> Unit,
    onOpenCustomApp: () -> Unit,
    onOpenMemory: () -> Unit = {},
    onOpenBackupRestore: () -> Unit = {},
    onOpenLicense: () -> Unit = {},
    onCheckForUpdates: () -> Unit = {},
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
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
                modifier = Modifier.testTag("settings_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.cd_back),
                    tint = CrispWhite
                )
            }
            Text(
                text = stringResource(R.string.settings_title),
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
            SettingsNavigationCard(
                icon = Icons.Rounded.AutoAwesome,
                title = stringResource(R.string.ai_hub_title),
                subtitle = stringResource(R.string.settings_ai_hub_subtitle),
                onClick = onOpenAiHub,
                testTag = "settings_ai_hub_card"
            )
            SettingsNavigationCard(
                icon = Icons.Rounded.Tune,
                title = stringResource(R.string.custom_app_title),
                subtitle = stringResource(R.string.settings_custom_app_subtitle),
                onClick = onOpenCustomApp,
                testTag = "settings_custom_app_card"
            )
            SettingsNavigationCard(
                icon = Icons.Rounded.Memory,
                title = stringResource(R.string.settings_memory_title),
                subtitle = if (memoryEnabled) {
                    stringResource(R.string.settings_memory_subtitle_on, memoryCount)
                } else {
                    stringResource(R.string.settings_memory_subtitle_off)
                },
                onClick = onOpenMemory,
                testTag = "settings_memory_card"
            )
            SettingsNavigationCard(
                icon = Icons.Rounded.Backup,
                title = stringResource(R.string.settings_backup_title),
                subtitle = stringResource(R.string.settings_backup_subtitle),
                onClick = onOpenBackupRestore,
                testTag = "settings_backup_card"
            )
            SettingsNavigationCard(
                icon = Icons.Rounded.VerifiedUser,
                title = stringResource(R.string.settings_license_title),
                subtitle = licenseLabel,
                onClick = onOpenLicense,
                testTag = "settings_license_card"
            )
            SettingsNavigationCard(
                icon = Icons.Rounded.SystemUpdate,
                title = stringResource(R.string.settings_about_title),
                subtitle = stringResource(R.string.settings_about_subtitle, appVersionName),
                onClick = onCheckForUpdates,
                testTag = "settings_about_card"
            )
            Text(
                text = "${BrandConfig.BRAND_WORDMARK} • ${BrandConfig.DEFAULT_TAGLINE}",
                color = CoolGrey,
                fontSize = 11.5.sp,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)
            )
        }
    }
}

/**
 * Shared slim dark-slate navigation card used across SettingsScreen and AiHubScreen.
 */
@Composable
internal fun SettingsNavigationCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = SlateSurface,
        border = BorderStroke(1.dp, SlateBorder),
        modifier = modifier
            .fillMaxWidth()
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 13.dp),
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
                    imageVector = icon,
                    contentDescription = null,
                    tint = NeonCyan,
                    modifier = Modifier.size(21.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp
                    ),
                    color = CrispWhite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = CoolGrey,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = CoolGrey,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}
