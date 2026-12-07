package com.ywr.waypoint.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp

/**
 * Waypoint 设计基线：A「矿物」的密度 + C「纸感」的排版温度。
 * 深色为主；单一强调色（琥珀）；等宽字体只用于地址、代码、终端。
 */
private val Amber = Color(0xFFE0964A)

private val WpDark = darkColorScheme(
    primary = Amber,
    onPrimary = Color(0xFF1A1206),
    background = Color(0xFF0A0C0F),
    onBackground = Color(0xFFE6EDF3),
    surface = Color(0xFF12161B),
    onSurface = Color(0xFFE6EDF3),
    surfaceVariant = Color(0xFF181D24),
    onSurfaceVariant = Color(0xFF8B98A5),
    outline = Color(0xFF1E252D),
    error = Color(0xFFE5484D),
)

private val WpLight = lightColorScheme(
    primary = Color(0xFFB4552D),
    onPrimary = Color(0xFFFFFFFF),
    background = Color(0xFFF6F4F0),
    onBackground = Color(0xFF1C1A17),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1C1A17),
    surfaceVariant = Color(0xFFEFEBE4),
    onSurfaceVariant = Color(0xFF7C736A),
    outline = Color(0xFFE3DED6),
    error = Color(0xFFB3261E),
)

private val WpTypography = Typography(
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 13.5.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 11.5.sp, lineHeight = 16.sp),
)

/** 终端与代码统一用等宽；后续换成内置 JetBrains Mono 时只改这里。 */
val MonoFamily: FontFamily = FontFamily.Monospace

@Composable
fun WaypointTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) WpDark else WpLight,
        typography = WpTypography,
        content = content,
    )
}