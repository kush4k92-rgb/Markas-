package com.vesper.assistant.ui.screens

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vesper.assistant.R
import com.vesper.assistant.core.config.ExecutionMode
import com.vesper.assistant.core.voice_engine.VoiceCallState
import com.vesper.assistant.ui.components.DarkGridBackground
import com.vesper.assistant.ui.components.VoiceOrb
import com.vesper.assistant.ui.components.VolumeSpeedSheet
import com.vesper.assistant.ui.theme.CallRed
import com.vesper.assistant.ui.theme.CoolGrey
import com.vesper.assistant.ui.theme.CrispWhite
import com.vesper.assistant.ui.theme.CyanBlueBrush
import com.vesper.assistant.ui.theme.CyanGlowBorder
import com.vesper.assistant.ui.theme.NavyBackground
import com.vesper.assistant.ui.theme.NeonCyan
import com.vesper.assistant.ui.theme.SlateBorder
import com.vesper.assistant.ui.theme.SlateSurface

/**
 * Screen 3: Active Voice Mode.
 * Minimal top bar: VESPER + glowing cyan dot + LIVE.
 * Center: reactive Voice Orb + clean status text.
 * Bottom floating dock: STRICTLY 3 controls — Mute, Voice Off, Volume & Speed. No Settings icon.
 */
@Composable
fun ActiveVoiceScreen(
    callState: VoiceCallState,
    inputAmplitude: Float,
    outputAmplitude: Float,
    isMuted: Boolean,
    bargeInPulse: Long,
    outputVolume: Float,
    speechSpeed: Float,
    onToggleMute: () -> Unit,
    onVoiceOff: () -> Unit,
    onRetry: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onSpeedChange: (Float) -> Unit,
    failoverNotice: String? = null,
    toolsWarning: String? = null,
    executionMode: ExecutionMode = ExecutionMode.FAST,
    onToggleExecutionMode: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var showAudioSheet by remember { mutableStateOf(false) }

    val badgeLabel = when (callState) {
        VoiceCallState.Connecting -> stringResource(R.string.voice_badge_connecting)
        is VoiceCallState.Reconnecting -> stringResource(R.string.voice_badge_reconnecting)
        is VoiceCallState.Error -> stringResource(R.string.voice_badge_offline)
        else -> stringResource(R.string.voice_badge_live)
    }
    val badgeColor = if (callState is VoiceCallState.Error) CallRed else NeonCyan

    val statusText = when {
        callState is VoiceCallState.Error -> ""
        callState is VoiceCallState.Reconnecting -> stringResource(R.string.call_reconnecting)
        callState == VoiceCallState.Connecting -> stringResource(R.string.call_connecting)
        isMuted && callState == VoiceCallState.Listening -> stringResource(R.string.call_muted)
        callState == VoiceCallState.Listening -> stringResource(R.string.call_listening)
        callState == VoiceCallState.Thinking -> stringResource(R.string.call_thinking)
        callState == VoiceCallState.Speaking -> stringResource(R.string.call_speaking)
        else -> stringResource(R.string.call_connecting)
    }

    DarkGridBackground(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Minimal Top Bar: VESPER + dot + LIVE
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier.padding(top = 6.dp)
            ) {
                Text(
                    text = stringResource(R.string.brand_wordmark),
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.4.sp
                    ),
                    color = CrispWhite
                )
                Spacer(modifier = Modifier.width(12.dp))
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = SlateSurface,
                    border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.6f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(badgeColor)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = badgeLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 1.2.sp
                            ),
                            color = badgeColor
                        )
                    }
                }
                if (onToggleExecutionMode != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        onClick = onToggleExecutionMode,
                        shape = RoundedCornerShape(999.dp),
                        color = SlateSurface,
                        border = BorderStroke(
                            1.dp,
                            if (executionMode == ExecutionMode.FAST) CyanGlowBorder else SlateBorder
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("voice_mode_chip")
                    ) {
                        Text(
                            text = executionMode.label.uppercase(),
                            color = if (executionMode == ExecutionMode.FAST) NeonCyan else CoolGrey,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.8.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            // Center Reactive Orb + Status
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                VoiceOrb(
                    callState = callState,
                    inputAmplitude = inputAmplitude,
                    outputAmplitude = outputAmplitude,
                    isMuted = isMuted,
                    bargeInPulse = bargeInPulse,
                    onTap = {
                        if (callState is VoiceCallState.Error) onRetry()
                    },
                    modifier = Modifier.padding(horizontal = 12.dp)
                )

                Spacer(modifier = Modifier.height(22.dp))

                if (statusText.isNotEmpty()) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontWeight = FontWeight.Medium
                        ),
                        color = if (callState == VoiceCallState.Speaking) NeonCyan else CrispWhite,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("active_voice_status")
                    )
                }

                AnimatedVisibility(visible = !failoverNotice.isNullOrBlank() && callState !is VoiceCallState.Error) {
                    failoverNotice?.let { notice ->
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = SlateSurface,
                            border = BorderStroke(1.dp, CyanGlowBorder.copy(alpha = 0.7f)),
                            modifier = Modifier
                                .padding(top = 12.dp)
                                .testTag("voice_failover_notice")
                        ) {
                            Text(
                                text = notice,
                                style = MaterialTheme.typography.labelSmall,
                                color = NeonCyan,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = !toolsWarning.isNullOrBlank() && callState !is VoiceCallState.Error) {
                    toolsWarning?.let { warning ->
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = SlateSurface,
                            border = BorderStroke(1.dp, SlateBorder),
                            modifier = Modifier
                                .padding(top = 8.dp)
                                .testTag("voice_tools_warning_badge")
                        ) {
                            Text(
                                text = warning,
                                style = MaterialTheme.typography.labelSmall,
                                color = CoolGrey,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = callState is VoiceCallState.Error) {
                    (callState as? VoiceCallState.Error)?.let { err ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = CallRed.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, CallRed.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                        ) {
                            Text(
                                text = err.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = CallRed,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                            )
                        }
                    }
                }
            }

            // Bottom Floating Dark Pill Dock — STRICTLY 3 controls: Mute | Voice Off | Volume & Speed
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = SlateSurface,
                border = BorderStroke(1.dp, CyanGlowBorder.copy(alpha = 0.55f)),
                modifier = Modifier
                    .padding(bottom = 14.dp)
                    .shadow(
                        elevation = 16.dp,
                        shape = RoundedCornerShape(999.dp),
                        ambientColor = NeonCyan.copy(alpha = 0.2f),
                        spotColor = NeonCyan.copy(alpha = 0.2f)
                    )
                    .testTag("active_voice_dock")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(24.dp)
                ) {
                    // 1. Mute
                    IconButton(
                        onClick = onToggleMute,
                        modifier = Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .background(if (isMuted) CallRed.copy(alpha = 0.2f) else NavyBackground)
                            .testTag("voice_mute_button")
                    ) {
                        Icon(
                            imageVector = if (isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                            contentDescription = stringResource(R.string.cd_mute),
                            tint = if (isMuted) CallRed else CrispWhite,
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    // 2. Center glowing circular cyan-to-blue Voice Off button
                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .shadow(
                                elevation = 14.dp,
                                shape = CircleShape,
                                ambientColor = NeonCyan.copy(alpha = 0.5f),
                                spotColor = NeonCyan.copy(alpha = 0.5f)
                            )
                            .clip(CircleShape)
                            .background(CyanBlueBrush)
                            .clickable(onClick = onVoiceOff)
                            .testTag("voice_off_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CallEnd,
                            contentDescription = stringResource(R.string.cd_end_call),
                            tint = NavyBackground,
                            modifier = Modifier.size(28.dp)
                        )
                    }

                    // 3. Volume & Speed popover trigger
                    IconButton(
                        onClick = { showAudioSheet = true },
                        modifier = Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .background(NavyBackground)
                            .testTag("voice_volume_speed_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.VolumeUp,
                            contentDescription = stringResource(R.string.cd_volume_speed),
                            tint = if (showAudioSheet) NeonCyan else CoolGrey,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }
        }
    }

    if (showAudioSheet) {
        VolumeSpeedSheet(
            volume = outputVolume,
            speed = speechSpeed,
            onVolumeChange = onVolumeChange,
            onSpeedChange = onSpeedChange,
            onDismiss = { showAudioSheet = false }
        )
    }
}
