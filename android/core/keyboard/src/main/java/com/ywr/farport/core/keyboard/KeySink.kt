package com.ywr.farport.core.keyboard

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 面板把按键交给谁。终端的实现把它们编码成字节，输入框的实现把它们变成编辑动作。
 * 面板只说「按了什么 + 当时的修饰键」，不伪造 KeyEvent，也不关心字节。
 */
interface KeySink {
    /** 可打印的字（一个字符，或长按备选的一小段）。Shift 已经体现在 [text] 的大小写里。 */
    fun text(text: String, chord: Chord)

    fun key(fn: Fn, chord: Chord)

    /** Newline 键（按下那一刻由接收方决定发什么；置灰时也会调，好让接收方提示一句）。 */
    fun newline()

    /** Newline 长按菜单里选了第 [index] 项（[PanelOptions.newlineMenu] 的下标）。 */
    fun newlineMode(index: Int) {}

    fun paste()

    fun copy() {}

    /** ⌨：切到另一种键盘（面板 → 系统键盘），选择由接收方记住。 */
    fun ime()

    /** 收起键（功能行最右的下箭头）：把面板收起来，回到没有键盘的状态。 */
    fun hide()
}

/**
 * 面板上随外界变化的那几样：哪些键置灰、Newline 的长按菜单。
 * 值相等就算没变（宿主每次重组都会新建一个，内容一样时面板里的读屏节点不用跟着重组）。
 */
@Immutable
data class PanelOptions(
    /** 剪贴板里有东西。 */
    val pasteEnabled: Boolean = true,
    /** 有选区可复制。 */
    val copyEnabled: Boolean = false,
    val newlineEnabled: Boolean = true,
    /** Newline 长按菜单的各项（空 = 没有菜单）与当前选中的那项。 */
    val newlineMenu: List<String> = emptyList(),
    val newlineChoice: Int = 0,
    /** 读屏时 Newline 键后面跟的一句（现在会发什么 / 为什么置灰）。 */
    val newlineSpoken: String? = null,
) {
    fun enabled(key: PanelKey): Boolean = when (key.kind) {
        KeyKind.Paste -> pasteEnabled
        KeyKind.Copy -> copyEnabled
        KeyKind.Newline -> newlineEnabled
        else -> true
    }
}

/** 面板自己的状态：修饰键、符号行在第几页、是不是在 Sym 层。跟着会话 / 输入框走，跨重组保留。 */
@Stable
class KeyboardState(val mods: Modifiers = Modifiers()) {
    var page by mutableIntStateOf(0)
    var sym by mutableStateOf(false)

    /**
     * 一个键生效了（点按抬手、或连发的一次）。[held] 非空 = 连发中的后续几次，沿用第一次的组合，不再动修饰键。
     * 返回这次用的组合（连发的第一次拿它当后面几次的 [held]）。
     */
    fun fire(key: PanelKey, sink: KeySink, options: PanelOptions, nowMs: Long, held: Chord? = null): Chord {
        when (key.kind) {
            KeyKind.Mod -> key.mod?.let { mods.tap(it, nowMs) }
            KeyKind.Sym -> sym = !sym
            KeyKind.Ime -> sink.ime()
            // 收起不是「下一个键」：点亮的修饰键留着，下次打开还在
            KeyKind.Hide -> sink.hide()
            // 粘贴 / 复制不是「下一个键」：不消耗点亮的修饰键
            KeyKind.Paste -> if (options.pasteEnabled) sink.paste()
            KeyKind.Copy -> if (options.copyEnabled) sink.copy()
            KeyKind.Newline -> {
                mods.consume()
                sink.newline()
            }
            // Enter 恒为「提交」：修饰键点着也不改它发什么，只是照常熄灭
            KeyKind.Enter -> {
                mods.consume()
                sink.key(Fn.Enter, Chord.NONE)
            }
            KeyKind.Fn -> {
                val chord = held ?: mods.consume()
                key.fn?.let { sink.key(it, chord) }
                return chord
            }
            KeyKind.Letter, KeyKind.Symbol, KeyKind.Space, KeyKind.Raw -> {
                val chord = held ?: mods.consume()
                key.text?.let { sink.text(typed(key, chord), chord) }
                return chord
            }
        }
        return Chord.NONE
    }

    /** 长按备选里选中了一项：整段原样输入，点亮的修饰键照常熄灭但不叠加。 */
    fun fireAlternate(alt: Alternate, sink: KeySink) {
        mods.consume()
        sink.text(alt.text, Chord.NONE)
    }

    companion object {
        /** 这个键在 [chord] 下输入什么：Shift 把字母变大写，别的不变。 */
        fun typed(key: PanelKey, chord: Chord): String {
            val t = key.text.orEmpty()
            return if (chord.shift && key.kind == KeyKind.Letter) t.uppercase() else t
        }

        /**
         * 按下时预览气泡里显示什么：没有修饰键就是字本身（Shift = 大写）；Ctrl 点着显示 `^C`，Alt 点着显示 `M-c`。
         */
        fun preview(key: PanelKey, chord: Chord): String {
            val t = typed(key, chord)
            val base = if (chord.ctrl) "^" + t.uppercase() else t
            return if (chord.alt) "M-$base" else base
        }
    }
}
