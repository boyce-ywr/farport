package com.ywr.farport.core.keyboard

import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.PathParser

/**
 * 键帽图标：24 × 24 网格的线框，描边 1.8、圆头圆角。路径与效果图（docs/design/terminal-keyboard/kb.js）同一份，
 * 那边的 `<rect rx>` 在这里展开成了等价的路径。
 */
internal object KeyIcons {
    /** 图标画多大（dp）：方向 18，粘贴 / Newline 19，⇧ ⌫ 收起 20，键盘 21，Enter 22。 */
    fun size(icon: KeyIcon): Float = when (icon) {
        KeyIcon.Left, KeyIcon.Right, KeyIcon.Up, KeyIcon.Down -> 18f
        KeyIcon.Paste, KeyIcon.Newline -> 19f
        KeyIcon.Hide -> 20f
        KeyIcon.Shift, KeyIcon.Backspace -> 20f
        KeyIcon.Keyboard -> 21f
        KeyIcon.Enter -> 22f
    }

    const val GRID = 24f
    const val STROKE = 1.8f

    private fun data(icon: KeyIcon): String = when (icon) {
        KeyIcon.Shift -> "M12 4.5 4.5 12.5H9V19h6v-6.5h4.5z"
        KeyIcon.Backspace -> "M9.2 5.5H19a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H9.2L3 12zm3 4.1 4.8 4.8m0-4.8-4.8 4.8"
        KeyIcon.Enter -> "M19 5.5V11a3 3 0 0 1-3 3H6M10 9.8 5.8 14l4.2 4.2"
        KeyIcon.Newline -> "M4 6.5h16M4 12h11.8a3 3 0 0 1 0 6H11M13 15.6 10.6 18l2.4 2.4M4 17.5h3"
        KeyIcon.Keyboard -> "M4.7 5.5h14.6a2.2 2.2 0 0 1 2.2 2.2v8.6a2.2 2.2 0 0 1-2.2 2.2H4.7a2.2 2.2 0 0 1-2.2-2.2V7.7a2.2 2.2 0 0 1 2.2-2.2z" +
            "M6.2 9.6h.01M9.1 9.6h.01M12 9.6h.01M14.9 9.6h.01M17.8 9.6h.01M6.2 12.4h.01M9.1 12.4h.01M12 12.4h.01M14.9 12.4h.01M17.8 12.4h.01M8.2 15.3h7.6"
        KeyIcon.Paste -> "M9 5H7a2 2 0 0 0-2 2v11.5a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2h-2" +
            "M10.2 3.2h3.6a1.2 1.2 0 0 1 1.2 1.2v1.2a1.2 1.2 0 0 1-1.2 1.2h-3.6A1.2 1.2 0 0 1 9 5.6V4.4a1.2 1.2 0 0 1 1.2-1.2zM9 12h6M9 15.5h4"
        KeyIcon.Left -> "M19 12H5.5M11 6.5 5.5 12l5.5 5.5"
        KeyIcon.Right -> "M5 12h13.5M13 6.5l5.5 5.5-5.5 5.5"
        KeyIcon.Up -> "M12 19V5.5M6.5 11 12 5.5l5.5 5.5"
        KeyIcon.Down -> "M12 5v13.5M6.5 13l5.5 5.5 5.5-5.5"
        // 收起：下箭头（V 形）落在一条底线上，和「↓ 方向键」区分开
        KeyIcon.Hide -> "M6 7.5l6 6 6-6M6 18.5h12"
    }

    private val cache = arrayOfNulls<Path>(KeyIcon.entries.size)

    fun path(icon: KeyIcon): Path =
        cache[icon.ordinal] ?: PathParser().parsePathString(data(icon)).toPath().also { cache[icon.ordinal] = it }
}
