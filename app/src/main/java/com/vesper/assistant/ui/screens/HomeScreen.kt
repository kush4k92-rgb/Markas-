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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.vesper.assistant.core.chat_engine.ChatAttachment
import com.vesper.assistant.core.config.ExecutionMode
import com.vesper.assistant.core.voice_engine.VoiceCallState
import com.vesper.assistant.ui.components.DarkGridBackground
import com.vesper.assistant.ui.components.UnifiedInputBar
import com.vesper.assistant.ui.components.UnifiedTopBar
import com.vesper.assistant.ui.components.VoiceOrb
import com.vesper.assistant.ui.theme.CoolGrey
import com.vesper.assistant.ui.theme.CrispWhite
import com.vesper.assistant.ui.theme.CyanGlowBorder
import com.vesper.assistant.ui.theme.NeonCyan
import com.vesper.assistant.ui.theme.SlateSurface

/**
 * Screen 1: Unified Home Screen (Voice & Chat Hub).
 * Zero bottom nav bar, large interactive Cyan Orb, READY pill, prompt heading, and morphing composer.
 */
@Composable
fun HomeScreen(
    inputText: String,
    onInputChange: (String) -> Unit,
    attachment: ChatAttachment?,
    onAttachClick: () -> Unit,
    onRemoveAttachment: () -> Unit,
    onOpenMenu: () -> Unit,
    onOpenAiHub: () -> Unit,
    onStartVoice: () -> Unit,
    onSendMessage: () -> Unit,
    executionMode: ExecutionMode = ExecutionMode.FAST,
    onToggleExecutionMode: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    DarkGridBackground(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
        ) {
            UnifiedTopBar(
                onOpenMenu = onOpenMenu,
                onOpenAiHub = onOpenAiHub,
                executionMode = executionMode,
                onToggleExecutionMode = onToggleExecutionMode
            )

            // Center Stage: Interactive Neon Cyan Orb + READY pill + greeting
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                VoiceOrb(
                    callState = VoiceCallState.Idle,
                    inputAmplitude = 0f,
                    outputAmplitude = 0f,
                    isMuted = false,
                    bargeInPulse = 0L,
                    onTap = onStartVoice,
                    modifier = Modifier.padding(horizontal = 18.dp)
                )

                Spacer(modifier = Modifier.height(14.dp))

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = SlateSurface,
                    border = BorderStroke(1.dp, CyanGlowBorder),
                    modifier = Modifier
                        .shadow(
                            elevation = 8.dp,
                            shape = RoundedCornerShape(999.dp),
                            ambientColor = NeonCyan.copy(alpha = 0.28f),
                            spotColor = NeonCyan.copy(alpha = 0.28f)
                        )
                        .testTag("home_ready_pill")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(NeonCyan)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.home_status_ready),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 1.6.sp
                            ),
                            color = NeonCyan
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                Text(
                    text = stringResource(R.string.home_prompt_heading),
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontWeight = FontWeight.Medium
                    ),
                    color = CrispWhite,
                    textAlign = TextAlign.Center
                )
            }

            UnifiedInputBar(
                value = inputText,
                onValueChange = onInputChange,
                attachment = attachment,
                onAttachClick = onAttachClick,
                onRemoveAttachment = onRemoveAttachment,
                onMicClick = onStartVoice,
                onSendClick = onSendMessage
            )
        }
    }
}
