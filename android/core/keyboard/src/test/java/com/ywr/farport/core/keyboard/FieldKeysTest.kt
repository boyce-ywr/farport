package com.ywr.farport.core.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 路径输入框复用面板：同一套键，「发字节」换成「编辑」；焦点与面板 / 系统键盘的互斥。 */
class FieldKeysTest {
    private fun buf(s: String): EditBuffer {
        // `|` 标光标，`[…]` 标选区
        val a = s.indexOf('[')
        if (a >= 0) {
            val b = s.indexOf(']')
            return EditBuffer(s.replace("[", "").replace("]", ""), a, b - 1)
        }
        val c = s.indexOf('|')
        return EditBuffer(s.replace("|", ""), c, c)
    }

    private fun show(b: EditBuffer) = if (b.hasSelection) b.text.substring(0, b.start) + "[" + b.selected + "]" + b.text.substring(b.end)
    else b.text.substring(0, b.start) + "|" + b.text.substring(b.start)

    private fun edit(s: String, f: (EditBuffer) -> FieldAction): String = when (val a = f(buf(s))) {
        is FieldAction.Edit -> show(a.buffer)
        else -> a.toString()
    }

    private val none = Chord.NONE

    @Test fun `输入：在光标处插入，有选区就替换（新建文件夹默认名字是全选的，直接打字就换掉）`() {
        assertEquals("/srv/|", edit("/srv|") { FieldKeys.text(it, "/", none) })
        assertEquals("src|", edit("[新建文件夹]") { FieldKeys.text(it, "src", none) })
        assertEquals("a../|b", edit("a|b") { FieldKeys.text(it, "../", none) })
    }

    @Test fun `符号行与长按备选打出来的就是路径里要的字`() {
        var b = EditBuffer("", 0, 0)
        for (t in listOf("~/", "d", "e", "v", "/", "a", "-", "b", "_", "c", ".", "t", "x", "t")) {
            b = (FieldKeys.text(b, t, none) as FieldAction.Edit).buffer
        }
        assertEquals("~/dev/a-b_c.txt", b.text)
        assertEquals(b.text.length, b.start)
    }

    @Test fun `退格与 Del：删一个字符，有选区删选区，到头不动；中文和表情整个删`() {
        assertEquals("ab|", edit("abc|") { FieldKeys.key(it, Fn.Backspace, none) })
        assertEquals("|", edit("|") { FieldKeys.key(it, Fn.Backspace, none) })
        assertEquals("a|d", edit("a[bc]d") { FieldKeys.key(it, Fn.Backspace, none) })
        assertEquals("a|c", edit("a|bc") { FieldKeys.key(it, Fn.Del, none) })
        assertEquals("abc|", edit("abc|") { FieldKeys.key(it, Fn.Del, none) })
        assertEquals("文|", edit("文件|") { FieldKeys.key(it, Fn.Backspace, none) })
        assertEquals("a|", edit("a😀|") { FieldKeys.key(it, Fn.Backspace, none) })
    }

    @Test fun `方向键挪光标，上下是行首行尾，Shift 加方向键扩展选区`() {
        assertEquals("a|bc", edit("ab|c") { FieldKeys.key(it, Fn.Left, none) })
        assertEquals("abc|", edit("ab|c") { FieldKeys.key(it, Fn.Right, none) })
        assertEquals("|abc", edit("|abc") { FieldKeys.key(it, Fn.Left, none) })
        assertEquals("a|bcd", edit("a[bc]d") { FieldKeys.key(it, Fn.Left, none) })
        assertEquals("abc|d", edit("a[bc]d") { FieldKeys.key(it, Fn.Right, none) })
        assertEquals("|abc", edit("ab|c") { FieldKeys.key(it, Fn.Up, none) })
        assertEquals("abc|", edit("a|bc") { FieldKeys.key(it, Fn.Down, none) })
        assertEquals("|abc", edit("ab|c") { FieldKeys.key(it, Fn.Home, none) })
        assertEquals("abc|", edit("a|bc") { FieldKeys.key(it, Fn.End, none) })
        assertEquals("a[b]c", edit("a|bc") { FieldKeys.key(it, Fn.Right, Chord(shift = true)) })
        assertEquals("a[b]cd", edit("a[bc]d") { FieldKeys.key(it, Fn.Left, Chord(shift = true)) })
    }

    @Test fun `Enter 是提交；Tab Esc 翻页 Ins 在输入框里不做事`() {
        assertEquals(FieldAction.Done, FieldKeys.key(buf("x|"), Fn.Enter, none))
        for (fn in listOf(Fn.Tab, Fn.Esc, Fn.PgUp, Fn.PgDn, Fn.Ins)) assertEquals(fn.name, FieldAction.None, FieldKeys.key(buf("x|"), fn, none))
    }

    @Test fun `Ctrl 组合是 readline 那一套：A E U K W；别的 Ctrl 组合和控制字符不会打进路径里`() {
        val ctrl = Chord(ctrl = true)
        assertEquals("|/a/b", edit("/a|/b") { FieldKeys.text(it, "a", ctrl) })
        assertEquals("/a/b|", edit("/a|/b") { FieldKeys.text(it, "e", ctrl) })
        assertEquals("|/b", edit("/a|/b") { FieldKeys.text(it, "u", ctrl) })
        assertEquals("/a|", edit("/a|/b") { FieldKeys.text(it, "k", ctrl) })
        assertEquals("/srv/|", edit("/srv/uploads|") { FieldKeys.text(it, "w", ctrl) })
        assertEquals("/srv/|", edit("/srv/uploads/|") { FieldKeys.text(it, "w", ctrl) })
        assertEquals(FieldAction.None, FieldKeys.text(buf("x|"), "c", ctrl))
        assertEquals(FieldAction.None, FieldKeys.text(buf("x|"), "\u0012", none))
        assertEquals(FieldAction.None, FieldKeys.text(buf("x|"), "x", Chord(alt = true)))
        assertEquals("/srv/|", edit("/srv/uploads|") { FieldKeys.key(it, Fn.Backspace, ctrl) })
    }

    @Test fun `粘贴去掉换行（单行输入框）；空内容不动；Copy 复制选区，没有选区不动`() {
        assertEquals("/tmp/a b|", edit("|") { FieldKeys.paste(it, "/tmp/a b\r\n") })
        assertEquals("x/y|z", edit("x|z") { FieldKeys.paste(it, "/\ny") })
        assertEquals(FieldAction.None, FieldKeys.paste(buf("x|"), "\n"))
        assertEquals(FieldAction.Copy("bc"), FieldKeys.copy(buf("a[bc]d")))
        assertEquals(FieldAction.None, FieldKeys.copy(buf("a|b")))
    }

    @Test fun `面板接到输入框上：整套键从同一个 KeyboardState 走，修饰键语义与终端里一样`() {
        var b = EditBuffer("", 0, 0)
        var done = 0
        val sink = object : KeySink {
            fun apply(a: FieldAction) {
                if (a is FieldAction.Edit) b = a.buffer else if (a == FieldAction.Done) done++
            }
            override fun text(text: String, chord: Chord) = apply(FieldKeys.text(b, text, chord))
            override fun key(fn: Fn, chord: Chord) = apply(FieldKeys.key(b, fn, chord))
            override fun newline() {}
            override fun paste() = apply(FieldKeys.paste(b, "pasted"))
            override fun ime() {}
            override fun hide() {}
        }
        val state = KeyboardState()
        // 输入框里没有换行：Newline 置灰
        val options = PanelOptions(newlineEnabled = false)
        fun tap(id: String) = state.fire((0 until PanelKeys.PAGES).flatMap { PanelKeys.all(it, false) }.first { it.id == id }, sink, options, 0)
        for (id in listOf("/", "t", "m", "p")) tap(id)
        tap("shift"); tap("a")
        tap("newline")
        assertEquals("/tmpA", b.text)
        tap("ctrl"); tap("u")
        assertEquals("", b.text)
        tap("paste")
        assertEquals("pasted", b.text)
        tap("left"); tap("backspace")
        assertEquals("pastd", b.text)
        tap("enter")
        assertEquals(1, done)
        assertFalse(options.enabled(PanelKeys.NEWLINE))
    }

    @Test fun `焦点与面板互斥：有焦点才出面板；切到系统键盘后不出面板；没有面板位置时用系统键盘`() {
        assertTrue(FieldKeys.showsPanel(hostAvailable = true, systemChosen = false, focused = true))
        assertFalse(FieldKeys.showsPanel(hostAvailable = true, systemChosen = false, focused = false))
        assertFalse(FieldKeys.showsPanel(hostAvailable = true, systemChosen = true, focused = true))
        assertFalse(FieldKeys.showsPanel(hostAvailable = false, systemChosen = false, focused = true))
        // 用面板时拦掉输入法会话（系统键盘弹不出来），反之放行
        assertTrue(FieldKeys.usesPanel(hostAvailable = true, systemChosen = false))
        assertFalse(FieldKeys.usesPanel(hostAvailable = true, systemChosen = true))
        assertFalse(FieldKeys.usesPanel(hostAvailable = false, systemChosen = false))
    }

    @Test fun `剪贴板为空时 Paste 禁用；有内容（文字或图片）才可用`() {
        assertFalse(ClipRule.pasteEnabled(hasClip = false, mimeTypes = 0))
        assertFalse(ClipRule.pasteEnabled(hasClip = true, mimeTypes = 0))
        assertTrue(ClipRule.pasteEnabled(hasClip = true, mimeTypes = 1))
    }
}
