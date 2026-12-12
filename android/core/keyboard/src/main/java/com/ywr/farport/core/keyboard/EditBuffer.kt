package com.ywr.farport.core.keyboard

/**
 * 单行输入框里的文字与选区（[start] ≤ [end]，相等 = 只有光标）。面板接到普通输入框上时，
 * 按键先变成对它的编辑，再写回输入框——纯数据，好测。
 */
data class EditBuffer(val text: String, val start: Int, val end: Int) {
    init {
        require(start in 0..end && end <= text.length) { "bad selection $start..$end in ${text.length}" }
    }

    val hasSelection: Boolean get() = start != end
    val selected: String get() = text.substring(start, end)

    /** 在光标处输入（有选区就替换选区），光标落在输入内容之后。 */
    fun insert(s: String): EditBuffer {
        if (s.isEmpty()) return this
        val t = text.substring(0, start) + s + text.substring(end)
        return EditBuffer(t, start + s.length, start + s.length)
    }

    /** 退格：有选区删选区，否则删光标前一个字符（代理对整个删）。 */
    fun backspace(): EditBuffer = when {
        hasSelection -> cut()
        start == 0 -> this
        else -> {
            val from = text.offsetByCodePoints(start, -1)
            EditBuffer(text.removeRange(from, start), from, from)
        }
    }

    /** Del：有选区删选区，否则删光标后一个字符。 */
    fun delete(): EditBuffer = when {
        hasSelection -> cut()
        end == text.length -> this
        else -> EditBuffer(text.removeRange(end, text.offsetByCodePoints(end, 1)), start, start)
    }

    private fun cut() = EditBuffer(text.removeRange(start, end), start, start)

    /** ← / →：有选区时收拢到那一头，否则挪一个字符；[extend]（Shift）= 扩展选区的右端。 */
    fun left(extend: Boolean = false): EditBuffer = when {
        extend -> EditBuffer(text, start, if (end > start) text.offsetByCodePoints(end, -1) else end)
        hasSelection -> at(start)
        start == 0 -> this
        else -> at(text.offsetByCodePoints(start, -1))
    }

    fun right(extend: Boolean = false): EditBuffer = when {
        extend -> EditBuffer(text, start, if (end < text.length) text.offsetByCodePoints(end, 1) else end)
        hasSelection -> at(end)
        end == text.length -> this
        else -> at(text.offsetByCodePoints(end, 1))
    }

    fun home(): EditBuffer = at(0)
    fun end(): EditBuffer = at(text.length)
    fun selectAll(): EditBuffer = EditBuffer(text, 0, text.length)

    /** Ctrl-U：删到行首。 */
    fun killToStart(): EditBuffer = EditBuffer(text.substring(end), 0, 0)

    /** Ctrl-K：删到行尾。 */
    fun killToEnd(): EditBuffer = EditBuffer(text.substring(0, start), start, start)

    /** Ctrl-W：删光标前的一段（到上一个 `/` 或空格为止，路径里就是删一级目录名）。 */
    fun killWord(): EditBuffer {
        if (hasSelection) return cut()
        var i = start
        while (i > 0 && (text[i - 1] == '/' || text[i - 1] == ' ')) i--
        while (i > 0 && text[i - 1] != '/' && text[i - 1] != ' ') i--
        return EditBuffer(text.removeRange(i, start), i, i)
    }

    private fun at(i: Int) = EditBuffer(text, i, i)
}

/** 面板的一个键在输入框里做什么。 */
sealed interface FieldAction {
    /** 文字 / 选区变成这样。 */
    data class Edit(val buffer: EditBuffer) : FieldAction

    /** 提交（Enter）。 */
    data object Done : FieldAction

    /** 把这段文字放进剪贴板。 */
    data class Copy(val text: String) : FieldAction

    data object None : FieldAction
}

/**
 * 面板 → 单行输入框（路径、文件名）的按键语义。和终端里同一块面板、同一套修饰键，只是「发字节」换成了「编辑」：
 * 方向键挪光标（↑ ↓ = 行首 / 行尾），Enter = 提交，Ctrl-A / E / U / K / W 是 readline 那一套；
 * Tab、Esc、翻页、Ins、其它 Ctrl / Alt 组合在输入框里没有意义，不做事（也不会把控制字符打进路径里）。
 */
object FieldKeys {
    fun text(b: EditBuffer, text: String, chord: Chord): FieldAction {
        if (chord.alt) return FieldAction.None
        if (chord.ctrl) return when (text.lowercase()) {
            "a" -> FieldAction.Edit(b.home())
            "e" -> FieldAction.Edit(b.end())
            "u" -> FieldAction.Edit(b.killToStart())
            "k" -> FieldAction.Edit(b.killToEnd())
            "w" -> FieldAction.Edit(b.killWord())
            "h" -> FieldAction.Edit(b.backspace())
            "d" -> FieldAction.Edit(b.delete())
            "b" -> FieldAction.Edit(b.left())
            "f" -> FieldAction.Edit(b.right())
            else -> FieldAction.None
        }
        // 控制字符（^R 那个键）不进输入框
        if (text.any { it < ' ' }) return FieldAction.None
        return FieldAction.Edit(b.insert(text))
    }

    fun key(b: EditBuffer, fn: Fn, chord: Chord): FieldAction = when (fn) {
        Fn.Enter -> FieldAction.Done
        Fn.Backspace -> FieldAction.Edit(if (chord.ctrl || chord.alt) b.killWord() else b.backspace())
        Fn.Del -> FieldAction.Edit(b.delete())
        Fn.Left -> FieldAction.Edit(b.left(chord.shift))
        Fn.Right -> FieldAction.Edit(b.right(chord.shift))
        Fn.Home, Fn.Up -> FieldAction.Edit(b.home())
        Fn.End, Fn.Down -> FieldAction.Edit(b.end())
        else -> FieldAction.None
    }

    /** 粘贴：单行输入框不要换行（剪贴板里的路径末尾常带一个）。 */
    fun paste(b: EditBuffer, clip: String): FieldAction {
        val s = clip.replace("\r", "").replace("\n", "")
        return if (s.isEmpty()) FieldAction.None else FieldAction.Edit(b.insert(s))
    }

    fun copy(b: EditBuffer): FieldAction = if (b.hasSelection) FieldAction.Copy(b.selected) else FieldAction.None

    /**
     * 这个输入框用哪块键盘（纯函数）：有面板可用（[hostAvailable]）、用户没切到系统键盘（[systemChosen]）就用面板；
     * 面板只在输入框有焦点时出现。密码框、搜索框根本不接这一层，一直是系统键盘。
     */
    fun usesPanel(hostAvailable: Boolean, systemChosen: Boolean): Boolean = hostAvailable && !systemChosen

    fun showsPanel(hostAvailable: Boolean, systemChosen: Boolean, focused: Boolean): Boolean = usesPanel(hostAvailable, systemChosen) && focused
}

/** 剪贴板里有没有能粘贴的东西：只看「有没有」和类型数，不读内容（读内容会让系统弹「已粘贴」提示）。 */
object ClipRule {
    fun pasteEnabled(hasClip: Boolean, mimeTypes: Int): Boolean = hasClip && mimeTypes > 0
}
