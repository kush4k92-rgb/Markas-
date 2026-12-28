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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vesper.assistant.R
import com.vesper.assistant.core.config.DailyUsageSnapshot
import com.vesper.assistant.ui.theme.CoolGrey
import com.vesper.assistant.ui.theme.CrispWhite
import com.vesper.assistant.ui.theme.CyanGlowWash
import com.vesper.assistant.ui.theme.NavyBackground
import com.vesper.assistant.ui.theme.NeonCyan
import com.vesper.assistant.ui.theme.SlateBorder
import com.vesper.assistant.ui.theme.SlateSurface
import com.vesper.assistant.ui.theme.SlateSurfaceAlt

/**
 * AI Hub screen inside Settings.
 * Houses AI Provider, Voice Studio, Personas, and the compact Usage & Vision Cap monitor.
 */
@Composable
fun AiHubScreen(
    usage: DailyUsageSnapshot = DailyUsageSnapshot(),
    visionDailyCap: Int = 40,
    onSelectVisionCap: (Int) -> Unit = {},
    onOpenAiProvider: () -> Unit,
    onOpenVoiceStudio: () -> Unit,
    onOpenPersonas: () -> Unit = {},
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
                modifier = Modifier.testTag("ai_hub_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.cd_back),
                    tint = CrispWhite
                )
            }
            Text(
                text = stringResource(R.string.ai_hub_title),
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
                icon = Icons.Rounded.Tune,
                title = stringResource(R.string.ai_hub_provider_title),
                subtitle = stringResource(R.string.ai_hub_provider_subtitle),
                onClick = onOpenAiProvider,
                testTag = "ai_hub_provider_card"
            )
            SettingsNavigationCard(
                icon = Icons.Rounded.GraphicEq,
                title = stringResource(R.string.ai_hub_voice_studio_title),
                subtitle = stringResource(R.string.ai_hub_voice_studio_subtitle),
                onClick = onOpenVoiceStudio,
                testTag = "ai_hub_voice_studio_card"
            )
            SettingsNavigationCard(
                icon = Icons.Rounded.Psychology,
                title = stringResource(R.string.ai_hub_personas_title),
                subtitle = stringResource(R.string.ai_hub_personas_subtitle),
                onClick = onOpenPersonas,
                testTag = "ai_hub_personas_card"
            )

            // Usage & Vision Cap Budget Card
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = SlateSurface,
                border = BorderStroke(1.dp, SlateBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_hub_usage_card")
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.usage_card_title),
                        color = CrispWhite,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        UsageMetricCell(
                            label = stringResource(R.string.usage_chat_today),
                            value = usage.chatRequestsToday.toString(),
                            modifier = Modifier.weight(1f)
                        )
                        UsageMetricCell(
                            label = stringResource(R.string.usage_voice_today),
                            value = "${usage.voiceMinutesToday}m",
                            modifier = Modifier.weight(1f)
                        )
                        UsageMetricCell(
                            label = stringResource(R.string.usage_vision_today),
                            value = if (visionDailyCap > 0) "${usage.visionScreenshotsToday}/$visionDailyCap"
                            else "${usage.visionScreenshotsToday}",
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text(
                        text = stringResource(R.string.usage_cap_label),
                        color = CoolGrey,
                        fontSize = 11.5.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val presets = listOf(10, 40, 100, 0)
                        presets.forEach { cap ->
                            val selected = visionDailyCap == cap
                            Surface(
                                onClick = { onSelectVisionCap(cap) },
                                shape = RoundedCornerShape(8.dp),
                                color = if (selected) CyanGlowWash else SlateSurfaceAlt,
                                border = BorderStroke(1.dp, if (selected) NeonCyan else SlateBorder),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = if (cap == 0) "∞" else "$cap",
                                        color = if (selected) NeonCyan else CoolGrey,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun UsageMetricCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = SlateSurfaceAlt,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(text = value, color = NeonCyan, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(
                text = label,
                color = CoolGrey,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

