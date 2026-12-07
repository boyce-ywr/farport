package com.ywr.waypoint.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import com.ywr.waypoint.feature.terminal.TerminalChromeColors
import com.ywr.waypoint.feature.terminal.TerminalPalette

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

// ── 终端 token（深/浅两套）。ANSI 16 色按各自底色调过对比度；选区用强调色半透明。 ──

private val TermDark = TerminalPalette(
    foreground = 0xFFE6EDF3.toInt(),
    background = 0xFF0A0C0F.toInt(),
    cursor = 0xFFE0964A.toInt(),
    selection = 0x59E0964A,
    ansi = intArrayOf(
        0xFF1C2128.toInt(), 0xFFE5484D.toInt(), 0xFF3FB950.toInt(), 0xFFD29922.toInt(),
        0xFF58A6FF.toInt(), 0xFFBC8CFF.toInt(), 0xFF39C5CF.toInt(), 0xFFB1BAC4.toInt(),
        0xFF6E7681.toInt(), 0xFFFF7B72.toInt(), 0xFF56D364.toInt(), 0xFFE3B341.toInt(),
        0xFF79C0FF.toInt(), 0xFFD2A8FF.toInt(), 0xFF56D4DD.toInt(), 0xFFF0F6FC.toInt(),
    ),
)

private val TermLight = TerminalPalette(
    foreground = 0xFF1C1A17.toInt(),
    background = 0xFFF6F4F0.toInt(),
    cursor = 0xFFB4552D.toInt(),
    selection = 0x40B4552D,
    ansi = intArrayOf(
        0xFF24292F.toInt(), 0xFFCF222E.toInt(), 0xFF116329.toInt(), 0xFF7D4E00.toInt(),
        0xFF0969DA.toInt(), 0xFF8250DF.toInt(), 0xFF1B7C83.toInt(), 0xFF6E7781.toInt(),
        0xFF57606A.toInt(), 0xFFA40E26.toInt(), 0xFF1A7F37.toInt(), 0xFF633C01.toInt(),
        0xFF218BFF.toInt(), 0xFFA475F9.toInt(), 0xFF3192AA.toInt(), 0xFF8C959F.toInt(),
    ),
)

private val ChromeDark = TerminalChromeColors(ok = Color(0xFF3FB950), busy = Amber, error = Color(0xFFE5484D))
private val ChromeLight = TerminalChromeColors(ok = Color(0xFF1A7F37), busy = Color(0xFFB4552D), error = Color(0xFFB3261E))

@Immutable
data class WpExtras(
    val terminal: TerminalPalette,
    val chrome: TerminalChromeColors,
    val isDark: Boolean,
)

private val LocalWpExtras = staticCompositionLocalOf { WpExtras(TermDark, ChromeDark, true) }

object WpTheme {
    val extras: WpExtras
        @Composable @ReadOnlyComposable get() = LocalWpExtras.current
}

@Composable
fun WaypointTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val extras = if (darkTheme) WpExtras(TermDark, ChromeDark, true) else WpExtras(TermLight, ChromeLight, false)
    CompositionLocalProvider(LocalWpExtras provides extras) {
        MaterialTheme(
            colorScheme = if (darkTheme) WpDark else WpLight,
            typography = WpTypography,
            content = content,
        )
    }
}