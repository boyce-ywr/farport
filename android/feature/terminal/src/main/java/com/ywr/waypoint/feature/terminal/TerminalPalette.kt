package com.ywr.waypoint.feature.terminal

import androidx.compose.runtime.Immutable

/**
 * 终端配色（ARGB int）。前 16 色是主题化的 ANSI 色，16–255 用标准 xterm 表，真色直接用。
 * 具体取值由 App 的主题 token 提供（`ui/theme/Theme.kt`），深浅两套。
 */
@Immutable
data class TerminalPalette(
    val foreground: Int,
    val background: Int,
    val cursor: Int,
    val selection: Int,
    /** 16 个 ANSI 色：0-7 普通，8-15 高亮。 */
    val ansi: IntArray,
) {
    init {
        require(ansi.size == 16)
    }

    override fun equals(other: Any?) = other is TerminalPalette && foreground == other.foreground &&
        background == other.background && cursor == other.cursor && selection == other.selection &&
        ansi.contentEquals(other.ansi)

    override fun hashCode() = ((foreground * 31 + background) * 31 + cursor) * 31 + ansi.contentHashCode()
}
