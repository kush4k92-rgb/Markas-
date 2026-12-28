package com.vesper.assistant.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.vesper.assistant.R
import com.vesper.assistant.core.voice_engine.VoiceCallState
import com.vesper.assistant.ui.theme.CallRed
import com.vesper.assistant.ui.theme.ElectricBlue
import com.vesper.assistant.ui.theme.NavyBackground
import com.vesper.assistant.ui.theme.NeonCyan
import com.vesper.assistant.ui.theme.SlateSurface
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Reactive Cyan-to-Blue Glowing Voice Orb matching the Deep Navy VESPER aesthetic.
 * Zero gold — strictly Neon Cyan (#32DFF5) to Electric Blue (#007BFF).
 */
@Composable
fun VoiceOrb(
    callState: VoiceCallState,
    inputAmplitude: Float,
    outputAmplitude: Float,
    isMuted: Boolean,
    bargeInPulse: Long,
    onTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isError = callState is VoiceCallState.Error
    val primaryColor = if (isError) CallRed else NeonCyan
    val secondaryColor = if (isError) Color(0xFF8C2A35) else ElectricBlue

    val rawLevel = when (callState) {
        VoiceCallState.Listening -> if (isMuted) 0.02f else inputAmplitude.coerceIn(0f, 1f)
        VoiceCallState.Speaking -> outputAmplitude.coerceIn(0f, 1f)
        else -> 0f
    }

    val smoothLevel by animateFloatAsState(
        targetValue = rawLevel,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "orb_level"
    )

    var bargeInRing by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(bargeInPulse) {
        if (bargeInPulse > 0L) {
            bargeInRing = 1f
            bargeInRing = 0f
        }
    }
    val animatedBargeIn by animateFloatAsState(
        targetValue = bargeInRing,
        animationSpec = tween(durationMillis = 480, easing = FastOutSlowInEasing),
        label = "barge_in_ring"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "orb_anim")
    val phase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_phase"
    )
    val breath by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_breath"
    )
    val spinDeg by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_spin"
    )

    val desc = stringResource(R.string.cd_voice_orb)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .sizeIn(maxWidth = 320.dp, maxHeight = 320.dp)
            .aspectRatio(1f)
            .semantics { contentDescription = desc }
            .testTag("voice_orb")
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTap
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val baseRadius = size.minDimension * 0.255f

            val scale = when (callState) {
                VoiceCallState.Idle -> 0.96f + 0.04f * breath
                VoiceCallState.Connecting, is VoiceCallState.Reconnecting -> 1.0f + 0.05f * breath
                VoiceCallState.Listening -> 1.0f + 0.03f * breath + smoothLevel * 0.22f
                VoiceCallState.Thinking -> 1.02f + 0.05f * breath
                VoiceCallState.Speaking -> 1.02f + 0.04f * breath + smoothLevel * 0.28f
                is VoiceCallState.Error -> 0.93f
            }
            val radius = baseRadius * scale

            // 1. Deep cyan-to-blue radial glow halo
            val haloRadius = radius * (1.92f + smoothLevel * 0.55f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        primaryColor.copy(alpha = 0.28f + smoothLevel * 0.22f),
                        secondaryColor.copy(alpha = 0.14f + smoothLevel * 0.10f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = haloRadius
                ),
                radius = haloRadius,
                center = center
            )

            // 2. Barge-in pulse ring
            if (animatedBargeIn > 0.01f) {
                drawCircle(
                    color = NeonCyan.copy(alpha = animatedBargeIn * 0.7f),
                    radius = radius * (1.05f + (1f - animatedBargeIn) * 0.95f),
                    center = center,
                    style = Stroke(width = 2.6.dp.toPx() * animatedBargeIn)
                )
            }

            // 3. Three organic harmonic wave rings
            val ringCount = if (callState == VoiceCallState.Idle) 2 else 3
            for (ring in 0 until ringCount) {
                val factor = 1.24f + ring * 0.21f
                val waveAmp = when (callState) {
                    VoiceCallState.Idle -> 2.5.dp.toPx()
                    VoiceCallState.Connecting, is VoiceCallState.Reconnecting -> 4.dp.toPx()
                    VoiceCallState.Thinking -> 6.dp.toPx()
                    VoiceCallState.Listening -> 4.dp.toPx() + smoothLevel * (12f + ring * 6f).dp.toPx()
                    VoiceCallState.Speaking -> 5.dp.toPx() + smoothLevel * (16f + ring * 7f).dp.toPx()
                    is VoiceCallState.Error -> 2.dp.toPx()
                }
                val freq = 3 + ring
                val dir = if (ring % 2 == 0) 1f else -1.15f
                val path = Path()
                val segments = 72
                for (i in 0..segments) {
                    val angle = (i.toFloat() / segments) * (2f * PI.toFloat())
                    val harmonic = sin(angle * freq + phase * dir + ring * 1.3f) *
                        cos(angle * 2f - phase * 0.75f)
                    val r = radius * factor + harmonic * waveAmp
                    val x = center.x + r * cos(angle)
                    val y = center.y + r * sin(angle)
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
                val alpha = (0.36f - ring * 0.09f + smoothLevel * 0.26f).coerceIn(0.08f, 0.78f)
                drawPath(
                    path = path,
                    color = (if (ring == 0) primaryColor else secondaryColor).copy(alpha = alpha),
                    style = Stroke(width = (1.6f - ring * 0.3f).dp.toPx())
                )
            }

            // 4. Orbital sweep arc while Connecting / Thinking / Speaking / Reconnecting
            if (callState == VoiceCallState.Connecting ||
                callState == VoiceCallState.Thinking ||
                callState == VoiceCallState.Speaking ||
                callState is VoiceCallState.Reconnecting
            ) {
                val arcR = radius * 1.13f
                val topLeft = Offset(center.x - arcR, center.y - arcR)
                val arcSize = Size(arcR * 2f, arcR * 2f)
                drawArc(
                    brush = Brush.sweepGradient(
                        0f to Color.Transparent,
                        0.5f to primaryColor.copy(alpha = 0.9f),
                        1f to Color.Transparent
                    ),
                    startAngle = spinDeg,
                    sweepAngle = if (callState == VoiceCallState.Thinking) 140f else 95f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            // 5. Glass cyan-to-blue core sphere
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        primaryColor.copy(alpha = 0.88f),
                        secondaryColor.copy(alpha = 0.74f),
                        SlateSurface,
                        NavyBackground
                    ),
                    center = Offset(center.x - radius * 0.24f, center.y - radius * 0.28f),
                    radius = radius * 1.28f
                ),
                radius = radius,
                center = center
            )

            // Specular highlight
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.28f + smoothLevel * 0.14f),
                        Color.Transparent
                    ),
                    center = Offset(center.x - radius * 0.28f, center.y - radius * 0.30f),
                    radius = radius * 0.6f
                ),
                radius = radius * 0.6f,
                center = Offset(center.x - radius * 0.28f, center.y - radius * 0.30f)
            )

            // Crisp metallic cyan-blue border
            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(primaryColor.copy(alpha = 0.9f), Color.White.copy(alpha = 0.18f), secondaryColor.copy(alpha = 0.7f)),
                    start = Offset(center.x - radius, center.y - radius),
                    end = Offset(center.x + radius, center.y + radius)
                ),
                radius = radius,
                center = center,
                style = Stroke(width = 1.6.dp.toPx())
            )

            // Inner 5-bar live equalizer glyph
            val barCount = 5
            val barWidth = 3.2.dp.toPx()
            val barSpacing = 9.dp.toPx()
            val startX = center.x - ((barCount - 1) * barSpacing) / 2f
            for (b in 0 until barCount) {
                val weight = 1f - abs(b - 2) * 0.22f
                val factor = when (callState) {
                    VoiceCallState.Idle -> 0.26f + 0.10f * sin(phase + b * 0.8f)
                    VoiceCallState.Listening -> (0.28f + smoothLevel * 0.95f * weight + 0.10f * sin(phase * 2.2f + b)).coerceIn(0.18f, 1.15f)
                    VoiceCallState.Speaking -> (0.34f + smoothLevel * 1.1f * weight + 0.16f * sin(phase * 2.8f + b * 1.1f)).coerceIn(0.22f, 1.2f)
                    VoiceCallState.Thinking, VoiceCallState.Connecting, is VoiceCallState.Reconnecting -> 0.34f + 0.24f * sin(phase * 2f + b * 0.9f)
                    is VoiceCallState.Error -> 0.2f
                }
                val halfH = (radius * 0.29f * weight * factor).coerceAtLeast(3.dp.toPx())
                val x = startX + b * barSpacing
                drawLine(
                    color = Color.White.copy(alpha = if (isMuted && callState == VoiceCallState.Listening) 0.4f else 0.96f),
                    start = Offset(x, center.y - halfH),
                    end = Offset(x, center.y + halfH),
                    strokeWidth = barWidth,
                    cap = StrokeCap.Round
                )
            }
        }
    }
}
