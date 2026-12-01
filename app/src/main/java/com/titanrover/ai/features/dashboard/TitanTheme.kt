package com.titanrover.ai.features.dashboard

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color

object TitanColors {
    val SpaceBg = Color(0xFF060A14)
    val HeaderBg = Color(0xFF0B1221)
    val CardSurface = Color(0xFF111B30)
    val CardBorder = Color(0xFF1E3A5F)
    val CyberCyan = Color(0xFF00E5FF)
    val ElectricViolet = Color(0xFF7C3AED)
    val NeonEmerald = Color(0xFF10B981)
    val SolarAmber = Color(0xFFF59E0B)
    val SafetyRed = Color(0xFFFF2E55)
    val MutedText = Color(0xFF94A3B8)
}

val TitanDarkColorScheme = darkColorScheme(
    primary = TitanColors.CyberCyan,
    onPrimary = Color.Black,
    secondary = TitanColors.ElectricViolet,
    onSecondary = Color.White,
    tertiary = TitanColors.NeonEmerald,
    background = TitanColors.SpaceBg,
    surface = TitanColors.CardSurface,
    surfaceVariant = Color(0xFF17243F),
    onBackground = Color.White,
    onSurface = Color.White,
    error = TitanColors.SafetyRed
)
