package com.ywr.farport.ui.theme

import android.graphics.Typeface
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.mutableStateOf
import com.ywr.farport.data.MonoFont
import java.io.File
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
import com.ywr.farport.core.keyboard.KbColors
import com.ywr.farport.core.keyboard.KbStyle
import com.ywr.farport.core.keyboard.LocalKbStyle
import com.ywr.farport.feature.files.FilesColors
import com.ywr.farport.feature.files.FilesStyle
import com.ywr.farport.feature.files.LocalFilesStyle
import com.ywr.farport.feature.files.SyntaxColors
import com.ywr.farport.feature.terminal.TerminalChromeColors
import com.ywr.farport.feature.terminal.TerminalPalette

/**
 * Farport 设计基线：A「矿物」的密度 + C「纸感」的排版温度。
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
    inverseSurface = Color(0xFFE6EDF3),
    inverseOnSurface = Color(0xFF12161B),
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
    inverseSurface = Color(0xFF1C1A17),
    inverseOnSurface = Color(0xFFF6F4F0),
)

private val WpTypography = Typography(
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 13.5.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 11.5.sp, lineHeight = 16.sp),
)

private val monoFamilyState = mutableStateOf<FontFamily>(FontFamily.Monospace)

/**
 * 终端、代码、地址统一用的等宽字体——全应用只有这一个出口。
 * 设置页可以换（系统等宽 / 衬线等宽 / 导入的字体文件），由 [applyMonoFont] 写进来；读它的界面会自动重组。
 */
val MonoFamily: FontFamily get() = monoFamilyState.value

/**
 * 按设置换等宽字体。[customFile] 是用户导入的字体文件（只在 [MonoFont.Custom] 时用）；
 * 文件坏了或不见了就退回系统等宽，不让界面因为一个字体崩掉。
 */
fun applyMonoFont(font: MonoFont, customFile: File?) {
    monoFamilyState.value = when (font) {
        MonoFont.System -> FontFamily.Monospace
        MonoFont.Serif -> FontFamily(Typeface.create("serif-monospace", Typeface.NORMAL))
        MonoFont.Custom -> loadFontFile(customFile)?.let(::FontFamily) ?: FontFamily.Monospace
    }
}

/** 字体文件能不能用；不能返回 null（不抛异常）。 */
fun loadFontFile(file: File?): Typeface? {
    if (file == null || !file.isFile) return null
    return runCatching { Typeface.Builder(file).build() }.getOrNull()?.takeIf { it != Typeface.DEFAULT }
}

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

// ── 文件管理 token（深/浅两套）。文件类型色相与终端 ANSI 色同源，保证整个 App 的蓝/绿/紫是同一组；
//    文件夹用强调色（琥珀 / 赭红），其余类型只在图标的小面积上出现，不抢列表的阅读。 ──

private val FilesDark = FilesColors(
    folder = Amber,
    document = Color(0xFFB1BAC4),
    code = Color(0xFF58A6FF),
    image = Color(0xFF56D364),
    media = Color(0xFFBC8CFF),
    archive = Color(0xFFD29922),
    pdf = Color(0xFFFF7B72),
    apk = Color(0xFF39C5CF),
    unknown = Color(0xFF6E7681),
    ok = Color(0xFF3FB950),
    busy = Amber,
    error = Color(0xFFE5484D),
    syntax = SyntaxColors(
        keyword = Color(0xFFFF7B72),
        string = Color(0xFFA5D6FF),
        number = Color(0xFF79C0FF),
        comment = Color(0xFF8B949E),
        type = Color(0xFFE3B341),
        annotation = Color(0xFFD2A8FF),
        tag = Color(0xFF7EE787),
        attribute = Color(0xFF79C0FF),
        heading = Amber,
        link = Color(0xFF58A6FF),
        punctuation = Color(0xFF8B98A5),
    ),
)

private val FilesLight = FilesColors(
    folder = Color(0xFFB4552D),
    document = Color(0xFF6E7781),
    code = Color(0xFF0969DA),
    image = Color(0xFF1A7F37),
    media = Color(0xFF8250DF),
    archive = Color(0xFF7D4E00),
    pdf = Color(0xFFCF222E),
    apk = Color(0xFF1B7C83),
    unknown = Color(0xFF8C959F),
    ok = Color(0xFF1A7F37),
    busy = Color(0xFFB4552D),
    error = Color(0xFFB3261E),
    syntax = SyntaxColors(
        keyword = Color(0xFFCF222E),
        string = Color(0xFF0A3069),
        number = Color(0xFF0550AE),
        comment = Color(0xFF6E7781),
        type = Color(0xFF953800),
        annotation = Color(0xFF8250DF),
        tag = Color(0xFF116329),
        attribute = Color(0xFF0550AE),
        heading = Color(0xFFB4552D),
        link = Color(0xFF0969DA),
        punctuation = Color(0xFF7C736A),
    ),
)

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
fun FarportTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val extras = if (darkTheme) WpExtras(TermDark, ChromeDark, true) else WpExtras(TermLight, ChromeLight, false)
    val files = FilesStyle(if (darkTheme) FilesDark else FilesLight, MonoFamily)
    // 终端键盘面板（终端页、路径类输入框共用）的取色与字体
    val keyboard = KbStyle(KbColors.of(darkTheme), MonoFamily)
    CompositionLocalProvider(LocalWpExtras provides extras, LocalFilesStyle provides files, LocalKbStyle provides keyboard) {
        MaterialTheme(
            colorScheme = if (darkTheme) WpDark else WpLight,
            typography = WpTypography,
            content = content,
        )
    }
}