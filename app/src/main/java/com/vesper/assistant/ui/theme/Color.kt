package com.vesper.assistant.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// Strict Deep Dark Navy + Neon Cyan / Electric Blue Design System
val NavyBackground = Color(0xFF080E1A)
val NavyNavBar = Color(0xFF0B1220)
val SlateSurface = Color(0xFF101828)
val SlateSurfaceAlt = Color(0xFF131C2E)
val SlateBorder = Color(0xFF24324A)

val NeonCyan = Color(0xFF32DFF5)
val ElectricBlue = Color(0xFF007BFF)
val CyanGlowWash = Color(0x1F32DFF5)
val CyanGlowBorder = Color(0x8832DFF5)

val CrispWhite = Color(0xFFFFFFFF)
val CoolGrey = Color(0xFF8A9BB2)
val MutedGrey = Color(0xFF5D6E85)

val CallRed = Color(0xFFE04F5F)
val DeleteRed = Color(0xFFEF4444)
val StatusGreen = Color(0xFF2DD4A0)
val EnabledGreen = Color(0xFF22C55E)
val AmberWarning = Color(0xFFF59E0B)

val CyanBlueBrush: Brush = Brush.linearGradient(
    colors = listOf(NeonCyan, ElectricBlue)
)
