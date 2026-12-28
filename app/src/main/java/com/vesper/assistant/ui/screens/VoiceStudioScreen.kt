package com.vesper.assistant.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vesper.assistant.R
import com.vesper.assistant.core.voices.PreviewState
import com.vesper.assistant.core.voices.VoiceGender
import com.vesper.assistant.core.voices.VoiceProfile
import com.vesper.assistant.core.voices.VoiceRegistry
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

@Composable
fun VoiceStudioScreen(
    activeVoiceId: String,
    previewState: PreviewState,
    onSelectVoice: (VoiceProfile) -> Unit,
    onPreviewVoice: (VoiceProfile) -> Unit,
    onStopPreview: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedGender by remember { mutableStateOf(VoiceGender.MALE) }

    DisposableEffect(Unit) {
        onDispose { onStopPreview() }
    }

    val voices = remember(selectedGender) {
        if (selectedGender == VoiceGender.MALE) VoiceRegistry.maleVoices
        else VoiceRegistry.femaleVoices
    }

    val previewError = (previewState as? PreviewState.Error)?.message

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(NavyBackground)
            .statusBarsPadding()
    ) {
        // Minimal Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 20.dp, top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = {
                    onStopPreview()
                    onBack()
                },
                modifier = Modifier.testTag("voices_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.cd_back),
                    tint = CrispWhite
                )
            }
            Text(
                text = stringResource(R.string.studio_title),
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = FontWeight.SemiBold
                ),
                color = CrispWhite
            )
        }

        // Gender Tabs: Male / Female
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
        ) {
            GenderTab(
                label = stringResource(R.string.studio_male),
                selected = selectedGender == VoiceGender.MALE,
                onClick = { selectedGender = VoiceGender.MALE },
                testTag = "gender_tab_male",
                modifier = Modifier.weight(1f)
            )
            GenderTab(
                label = stringResource(R.string.studio_female),
                selected = selectedGender == VoiceGender.FEMALE,
                onClick = { selectedGender = VoiceGender.FEMALE },
                testTag = "gender_tab_female",
                modifier = Modifier.weight(1f)
            )
        }
        HorizontalDivider(thickness = 1.dp, color = SlateBorder)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Single clean dark rounded container holding 5 voice cards
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = SlateSurface,
                border = BorderStroke(1.dp, SlateBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    voices.forEach { voice ->
                        val isSelected = voice.id == activeVoiceId
                        val isLoading = previewState is PreviewState.Loading && previewState.voiceId == voice.id
                        val isPlaying = previewState is PreviewState.Playing && previewState.voiceId == voice.id

                        MinimalVoiceCard(
                            voice = voice,
                            isSelected = isSelected,
                            isLoading = isLoading,
                            isPlaying = isPlaying,
                            onSelect = { onSelectVoice(voice) },
                            onPreviewClick = { onPreviewVoice(voice) }
                        )
                    }
                }
            }

            AnimatedVisibility(visible = previewError != null) {
                previewError?.let { msg ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = CallRed.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, CallRed.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodyMedium,
                            color = CallRed,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GenderTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .height(50.dp)
            .testTag(testTag)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            ),
            color = if (selected) NeonCyan else CoolGrey
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.5.dp)
                .background(if (selected) NeonCyan else Color.Transparent)
        )
    }
}

@Composable
private fun MinimalVoiceCard(
    voice: VoiceProfile,
    isSelected: Boolean,
    isLoading: Boolean,
    isPlaying: Boolean,
    onSelect: () -> Unit,
    onPreviewClick: () -> Unit
) {
    Surface(
        onClick = onSelect,
        shape = RoundedCornerShape(16.dp),
        color = if (isSelected) CyanGlowWash else SlateSurfaceAlt,
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else 1.dp,
            color = if (isSelected) NeonCyan else SlateBorder
        ),
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (isSelected) {
                    Modifier.shadow(
                        elevation = 12.dp,
                        shape = RoundedCornerShape(16.dp),
                        ambientColor = NeonCyan.copy(alpha = 0.35f),
                        spotColor = NeonCyan.copy(alpha = 0.35f)
                    )
                } else Modifier
            )
            .testTag("voice_card_${voice.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Voice name ONLY — zero descriptions, zero tags, zero subtitles
            Text(
                text = voice.name,
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                ),
                color = if (isSelected) NeonCyan else CrispWhite
            )

            // Bright circular Neon Cyan Play/Stop preview button
            IconButton(
                onClick = onPreviewClick,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("preview_voice_${voice.id}")
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(CyanBlueBrush),
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        isLoading -> CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = NavyBackground
                        )
                        isPlaying -> Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = stringResource(R.string.cd_stop_preview),
                            tint = NavyBackground,
                            modifier = Modifier.size(20.dp)
                        )
                        else -> Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(R.string.cd_play_preview),
                            tint = NavyBackground,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
    }
}
