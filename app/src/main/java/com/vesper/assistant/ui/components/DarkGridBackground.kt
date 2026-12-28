package com.vesper.assistant.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.vesper.assistant.ui.theme.ElectricBlue
import com.vesper.assistant.ui.theme.NavyBackground
import com.vesper.assistant.ui.theme.NeonCyan
import com.vesper.assistant.ui.theme.SlateBorder

/**
 * Deep Dark Navy (#080E1A) canvas with an ultra-subtle thin slate-blue grid texture
 * and soft ambient center glow used across Home, Chat, and Active Voice screens.
 */
@Composable
fun DarkGridBackground(
    modifier: Modifier = Modifier,
    showAmbientGlow: Boolean = true,
    content: @Composable BoxScope.() -> Unit
) {
    val gridColor = SlateBorder.copy(alpha = 0.22f)
    val glowCyan = NeonCyan.copy(alpha = 0.055f)
    val glowBlue = ElectricBlue.copy(alpha = 0.04f)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(NavyBackground)
            .drawBehind {
                val stepPx = 38.dp.toPx()
                var x = 0f
                while (x <= size.width) {
                    drawLine(
                        color = gridColor,
                        start = Offset(x, 0f),
                        end = Offset(x, size.height),
                        strokeWidth = 0.7.dp.toPx()
                    )
                    x += stepPx
                }
                var y = 0f
                while (y <= size.height) {
                    drawLine(
                        color = gridColor,
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = 0.7.dp.toPx()
                    )
                    y += stepPx
                }
                if (showAmbientGlow) {
                    val center = Offset(size.width * 0.5f, size.height * 0.42f)
                    val radius = size.minDimension * 0.85f
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(glowCyan, glowBlue, Color.Transparent),
                            center = center,
                            radius = radius
                        ),
                        radius = radius,
                        center = center
                    )
                }
            },
        content = content
    )
}
