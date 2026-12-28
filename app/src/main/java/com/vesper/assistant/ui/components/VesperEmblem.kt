package com.vesper.assistant.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vesper.assistant.ui.theme.ElectricBlue
import com.vesper.assistant.ui.theme.NeonCyan

/**
 * Minimal glowing cyan-to-blue 'V' brand emblem drawn cleanly in Compose Canvas.
 */
@Composable
fun VesperEmblem(
    size: Dp = 28.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height

        // Subtle outer glow
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(NeonCyan.copy(alpha = 0.24f), ElectricBlue.copy(alpha = 0f)),
                center = Offset(w * 0.5f, h * 0.5f),
                radius = w * 0.65f
            ),
            radius = w * 0.65f,
            center = Offset(w * 0.5f, h * 0.5f)
        )

        val outerV = Path().apply {
            moveTo(w * 0.14f, h * 0.22f)
            lineTo(w * 0.50f, h * 0.84f)
            lineTo(w * 0.86f, h * 0.22f)
        }
        drawPath(
            path = outerV,
            brush = Brush.linearGradient(
                colors = listOf(NeonCyan, ElectricBlue),
                start = Offset(w * 0.15f, h * 0.20f),
                end = Offset(w * 0.85f, h * 0.85f)
            ),
            style = Stroke(width = w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )

        // Delicate inner chevron accent matching the sleek reference emblem
        val innerV = Path().apply {
            moveTo(w * 0.34f, h * 0.24f)
            lineTo(w * 0.50f, h * 0.52f)
            lineTo(w * 0.66f, h * 0.24f)
        }
        drawPath(
            path = innerV,
            color = NeonCyan.copy(alpha = 0.72f),
            style = Stroke(width = w * 0.055f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}
