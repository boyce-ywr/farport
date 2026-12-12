package com.ywr.farport.core.keyboard

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * 键盘的取色（README「取色」表，深 / 浅两套）。名字与表里一一对应；
 * [panel]、[edge]、[keyFg]、[keyHint]、[enterBg] 等与应用主题里的 surface / outline / onSurface / onSurfaceVariant / primary 同值，
 * 其余是这块键盘新增的派生色。
 */
@Immutable
class KbColors(
    val panel: Color,
    val edge: Color,
    val keyLtr: Color,
    val keyLtrPressed: Color,
    val keyFn: Color,
    val keyFnPressed: Color,
    val keyFg: Color,
    val keyHint: Color,
    val modFill: Color,
    val modFg: Color,
    val modStroke: Color,
    val enterBg: Color,
    val enterFg: Color,
    val enterPressed: Color,
    val disabledBg: Color,
    val disabledFg: Color,
    val popBg: Color,
    val popEdge: Color,
    /** 键帽底边那条 1dp 的阴影线。 */
    val keyShadow: Color,
    val popShadow: Color,
) {
    companion object {
        val Dark = KbColors(
            panel = Color(0xFF12161B),
            edge = Color(0xFF1E252D),
            keyLtr = Color(0xFF222A33),
            keyLtrPressed = Color(0xFF33404D),
            keyFn = Color(0xFF181D24),
            keyFnPressed = Color(0xFF27313B),
            keyFg = Color(0xFFE6EDF3),
            keyHint = Color(0xFF8B98A5),
            modFill = Color(0xFF40352C),
            modFg = Color(0xFFE0964A),
            modStroke = Color(0xFFE0964A),
            enterBg = Color(0xFFE0964A),
            enterFg = Color(0xFF1A1206),
            enterPressed = Color(0xFFC27F3A),
            disabledBg = Color(0xFF151A20),
            disabledFg = Color(0xFF4A5561),
            popBg = Color(0xFF2B343E),
            popEdge = Color(0xFF3B4753),
            keyShadow = Color(0x6B000000),
            popShadow = Color(0x8C000000),
        )

        val Light = KbColors(
            panel = Color(0xFFEFEBE4),
            edge = Color(0xFFE3DED6),
            keyLtr = Color(0xFFFFFFFF),
            keyLtrPressed = Color(0xFFE3DCD0),
            keyFn = Color(0xFFDCD6CC),
            keyFnPressed = Color(0xFFC9C2B6),
            keyFg = Color(0xFF1C1A17),
            keyHint = Color(0xFF7C736A),
            modFill = Color(0xFFF6D5C3),
            modFg = Color(0xFF8F3F1F),
            modStroke = Color(0xFFB4552D),
            enterBg = Color(0xFFB4552D),
            enterFg = Color(0xFFFFFFFF),
            enterPressed = Color(0xFF9A4623),
            disabledBg = Color(0xFFE6E1D9),
            disabledFg = Color(0xFFB5AEA3),
            popBg = Color(0xFFFFFFFF),
            popEdge = Color(0xFFD8D2C8),
            keyShadow = Color(0x293C301E),
            popShadow = Color(0x473C301E),
        )

        fun of(dark: Boolean): KbColors = if (dark) Dark else Light
    }
}
