package com.vesper.assistant.ui.theme

import android.app.Activity
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

private val VesperDarkColorScheme = darkColorScheme(
    primary = NeonCyan,
    onPrimary = NavyBackground,
    primaryContainer = CyanGlowWash,
    onPrimaryContainer = CrispWhite,
    secondary = ElectricBlue,
    onSecondary = CrispWhite,
    secondaryContainer = SlateSurfaceAlt,
    onSecondaryContainer = CrispWhite,
    background = NavyBackground,
    onBackground = CrispWhite,
    surface = SlateSurface,
    onSurface = CrispWhite,
    surfaceVariant = SlateSurfaceAlt,
    onSurfaceVariant = CoolGrey,
    outline = SlateBorder,
    outlineVariant = CyanGlowBorder,
    error = CallRed,
    onError = CrispWhite
)

val VesperShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun VesperTheme(content: @Composable () -> Unit) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            @Suppress("DEPRECATION")
            window.statusBarColor = NavyBackground.toArgb()
            @Suppress("DEPRECATION")
            window.navigationBarColor = NavyBackground.toArgb()
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
                window.isStatusBarContrastEnforced = false
            }
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
        }
    }
    MaterialTheme(
        colorScheme = VesperDarkColorScheme,
        typography = VesperTypography,
        shapes = VesperShapes,
        content = content
    )
}
