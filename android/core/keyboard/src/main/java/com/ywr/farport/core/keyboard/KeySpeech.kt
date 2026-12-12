package com.ywr.farport.core.keyboard

import com.ywr.farport.core.base.tx

/** 读屏说法。字母和单个符号直接交给 TalkBack 念（它自己会把 `~` 念成 tilde）；图标键、缩写键说人话。 */
internal object KeySpeech {
    fun describe(key: PanelKey, shift: Boolean, options: PanelOptions): String = when (key.kind) {
        KeyKind.Letter -> if (shift && key.label.any { it.isLetter() }) tx(R.string.kb_a11y_capital, key.label.uppercase()) else key.label
        KeyKind.Symbol -> key.label
        KeyKind.Raw -> tx(R.string.kb_a11y_ctrl_r)
        KeyKind.Space -> tx(R.string.kb_a11y_space)
        KeyKind.Enter -> tx(R.string.kb_a11y_enter)
        KeyKind.Newline -> listOfNotNull(tx(R.string.kb_a11y_newline), options.newlineSpoken).joinToString(", ")
        KeyKind.Paste -> tx(R.string.kb_a11y_paste)
        KeyKind.Copy -> tx(R.string.kb_a11y_copy)
        KeyKind.Ime -> tx(R.string.kb_a11y_ime)
        KeyKind.Hide -> tx(R.string.kb_a11y_hide)
        KeyKind.Sym -> tx(if (key.label == "ABC") R.string.kb_a11y_letters else R.string.kb_a11y_symbols)
        KeyKind.Mod -> when (key.mod) {
            Mod.Ctrl -> tx(R.string.kb_a11y_ctrl)
            Mod.Alt -> tx(R.string.kb_a11y_alt)
            else -> tx(R.string.kb_a11y_shift)
        }
        KeyKind.Fn -> tx(
            when (key.fn) {
                Fn.Esc -> R.string.kb_a11y_esc
                Fn.Tab -> R.string.kb_a11y_tab
                Fn.Left -> R.string.kb_a11y_left
                Fn.Up -> R.string.kb_a11y_up
                Fn.Down -> R.string.kb_a11y_down
                Fn.Right -> R.string.kb_a11y_right
                Fn.Home -> R.string.kb_a11y_home
                Fn.End -> R.string.kb_a11y_end
                Fn.PgUp -> R.string.kb_a11y_pgup
                Fn.PgDn -> R.string.kb_a11y_pgdn
                Fn.Ins -> R.string.kb_a11y_ins
                Fn.Del -> R.string.kb_a11y_del
                Fn.Backspace -> R.string.kb_a11y_backspace
                else -> R.string.kb_a11y_enter
            },
        )
    }

    /** 修饰键现在的状态（读屏在名字后面报）。 */
    fun state(s: ModState): String = tx(
        when (s) {
            ModState.Off -> R.string.kb_a11y_mod_off
            ModState.Armed -> R.string.kb_a11y_mod_armed
            ModState.Locked -> R.string.kb_a11y_mod_locked
        },
    )

    /** 长按备选 / Newline 菜单在读屏里是键上的自定义操作。 */
    fun alternate(key: PanelKey, label: String): String =
        tx(if (key.kind == KeyKind.Newline) R.string.kb_a11y_newline_mode else R.string.kb_a11y_insert, label)
}
