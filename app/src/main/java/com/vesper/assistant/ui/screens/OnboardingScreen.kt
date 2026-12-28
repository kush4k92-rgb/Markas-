package com.vesper.assistant.ui.screens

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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vesper.assistant.R
import com.vesper.assistant.core.config.AppConfig
import com.vesper.assistant.core.config.ExecutionMode
import com.vesper.assistant.core.phone_control.PermissionsSummary
import com.vesper.assistant.core.voices.PreviewState
import com.vesper.assistant.core.voices.VoiceProfile
import com.vesper.assistant.core.voices.VoiceRegistry
import com.vesper.assistant.ui.theme.CoolGrey
import com.vesper.assistant.ui.theme.CrispWhite
import com.vesper.assistant.ui.theme.CyanBlueBrush
import com.vesper.assistant.ui.theme.CyanGlowWash
import com.vesper.assistant.ui.theme.EnabledGreen
import com.vesper.assistant.ui.theme.NavyBackground
import com.vesper.assistant.ui.theme.NeonCyan
import com.vesper.assistant.ui.theme.SlateBorder
import com.vesper.assistant.ui.theme.SlateSurface
import com.vesper.assistant.ui.theme.SlateSurfaceAlt

@Composable
fun OnboardingScreen(
    config: AppConfig,
    permissionsSummary: PermissionsSummary,
    previewState: PreviewState,
    onOpenAiProvider: () -> Unit,
    onSelectVoice: (VoiceProfile) -> Unit,
    onPreviewVoice: (VoiceProfile) -> Unit,
    onStopPreview: () -> Unit,
    onSelectExecutionMode: (ExecutionMode) -> Unit,
    onOpenPermissions: () -> Unit,
    onComplete: () -> Unit,
    modifier: Modifier = Modifier
) {
    var step by remember { mutableIntStateOf(0) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(NavyBackground)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "VESPER",
                color = CrispWhite,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.5.sp
            )
            TextButton(
                onClick = {
                    onStopPreview()
                    onComplete()
                },
                modifier = Modifier.testTag("onboarding_skip_button")
            ) {
                Text(
                    text = stringResource(R.string.onboarding_skip),
                    color = CoolGrey,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Progress dots
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            repeat(3) { idx ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(4.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (idx <= step) NeonCyan else SlateBorder)
                )
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (step) {
                0 -> {
                    StepHeader(
                        icon = Icons.Rounded.AutoAwesome,
                        title = "Connect Your AI",
                        subtitle = "Add a Direct API key (Gemini, OpenAI, Anthropic, OpenRouter) or any OpenAI-compatible Custom endpoint."
                    )
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = SlateSurface,
                        border = BorderStroke(1.dp, if (config.isConfigured) EnabledGreen.copy(alpha = 0.6f) else SlateBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = if (config.isConfigured) EnabledGreen else CoolGrey,
                                modifier = Modifier.size(22.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (config.isConfigured) "Provider Connected" else "No Provider Configured Yet",
                                    color = CrispWhite,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = if (config.isConfigured) "${config.savedProviders.size.coerceAtLeast(1)} ready • Failover supported" else "You can connect now or skip and configure later.",
                                    color = CoolGrey,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = onOpenAiProvider,
                        border = BorderStroke(1.dp, NeonCyan),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .testTag("onboarding_open_provider_button")
                    ) {
                        Text("Open AI Provider Setup", color = NeonCyan, fontWeight = FontWeight.SemiBold)
                    }
                }

                1 -> {
                    StepHeader(
                        icon = Icons.Rounded.GraphicEq,
                        title = "Pick Your Voice",
                        subtitle = "Choose the voice personality VESPER speaks with across Live Voice mode."
                    )
                    VoiceRegistry.voices.take(6).forEach { voice ->
                        val selected = voice.id == config.selectedVoiceId
                        val isPlaying = (previewState as? PreviewState.Playing)?.voiceId == voice.id ||
                            (previewState as? PreviewState.Loading)?.voiceId == voice.id
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = SlateSurface,
                            border = BorderStroke(1.dp, if (selected) NeonCyan else SlateBorder),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectVoice(voice) }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(if (selected) CyanGlowWash else SlateSurfaceAlt),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = voice.name.take(1),
                                        color = if (selected) NeonCyan else CoolGrey,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = voice.name,
                                        color = CrispWhite,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = voice.gender.label,
                                        color = CoolGrey,
                                        fontSize = 11.5.sp
                                    )
                                }
                                IconButton(
                                    onClick = { if (isPlaying) onStopPreview() else onPreviewVoice(voice) }
                                ) {
                                    Icon(
                                        imageVector = if (isPlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                        contentDescription = if (isPlaying) stringResource(R.string.cd_stop_preview) else stringResource(R.string.cd_play_preview),
                                        tint = NeonCyan
                                    )
                                }
                            }
                        }
                    }
                }

                else -> {
                    StepHeader(
                        icon = Icons.Rounded.Security,
                        title = "Permissions & Mode",
                        subtitle = "Choose how VESPER controls your device and grant permissions anytime."
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ExecutionMode.entries.forEach { mode ->
                            val active = config.executionMode == mode
                            Surface(
                                onClick = { onSelectExecutionMode(mode) },
                                shape = RoundedCornerShape(12.dp),
                                color = SlateSurface,
                                border = BorderStroke(1.dp, if (active) NeonCyan else SlateBorder),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("onboarding_mode_${mode.id}")
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = mode.label,
                                        color = if (active) NeonCyan else CrispWhite,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = if (mode == ExecutionMode.FAST) {
                                            stringResource(R.string.mode_fast_hint)
                                        } else {
                                            stringResource(R.string.mode_bg_hint)
                                        },
                                        color = CoolGrey,
                                        fontSize = 11.sp,
                                        lineHeight = 14.sp
                                    )
                                }
                            }
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = SlateSurface,
                        border = BorderStroke(1.dp, SlateBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Device Permissions",
                                    color = CrispWhite,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${permissionsSummary.grantedCount} / ${permissionsSummary.totalCount} Granted",
                                    color = NeonCyan,
                                    fontSize = 12.sp
                                )
                            }
                            OutlinedButton(
                                onClick = onOpenPermissions,
                                border = BorderStroke(1.dp, SlateBorder),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("Review", color = CrispWhite, fontSize = 12.5.sp)
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (step > 0) {
                OutlinedButton(
                    onClick = { step -= 1 },
                    border = BorderStroke(1.dp, SlateBorder),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                ) {
                    Text("Back", color = CoolGrey, fontWeight = FontWeight.Medium)
                }
            }
            Button(
                onClick = {
                    if (step < 2) {
                        onStopPreview()
                        step += 1
                    } else {
                        onStopPreview()
                        onComplete()
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = NeonCyan, contentColor = NavyBackground),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(if (step > 0) 2f else 1f)
                    .height(46.dp)
                    .background(CyanBlueBrush, RoundedCornerShape(12.dp))
                    .testTag("onboarding_primary_button")
            ) {
                Text(
                    text = if (step < 2) stringResource(R.string.onboarding_next) else stringResource(R.string.onboarding_finish),
                    fontWeight = FontWeight.Bold,
                    color = NavyBackground
                )
            }
        }
    }
}

@Composable
private fun StepHeader(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(CyanGlowWash),
            contentAlignment = Alignment.Center
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = NeonCyan, modifier = Modifier.size(24.dp))
        }
        Text(text = title, color = CrispWhite, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(text = subtitle, color = CoolGrey, fontSize = 13.5.sp, lineHeight = 19.sp)
    }
}
