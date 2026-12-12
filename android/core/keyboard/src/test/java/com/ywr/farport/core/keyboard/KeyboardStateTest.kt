package com.ywr.farport.core.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 一个键生效时面板交给接收方什么：修饰键怎么叠、哪些键不消耗修饰键、置灰的键不动作。 */
class KeyboardStateTest {
    private class Rec : KeySink {
        val log = ArrayList<String>()
        override fun text(text: String, chord: Chord) { log += "text:$text:${flags(chord)}" }
        override fun key(fn: Fn, chord: Chord) { log += "key:$fn:${flags(chord)}" }
        override fun newline() { log += "newline" }
        override fun newlineMode(index: Int) { log += "mode:$index" }
        override fun paste() { log += "paste" }
        override fun copy() { log += "copy" }
        override fun ime() { log += "ime" }
        override fun hide() { log += "hide" }
        private fun flags(c: Chord) = (if (c.ctrl) "C" else "") + (if (c.alt) "A" else "") + (if (c.shift) "S" else "")
        fun take(): List<String> = log.toList().also { log.clear() }
    }

    private val sink = Rec()
    private val state = KeyboardState()
    private val on = PanelOptions(pasteEnabled = true, copyEnabled = true)
    private fun key(id: String) = (0 until PanelKeys.PAGES).flatMap { PanelKeys.all(it, false) + PanelKeys.all(it, true) }.first { it.id == id }
    private fun tap(id: String, at: Long = 0, options: PanelOptions = on) = state.fire(key(id), sink, options, at)

    @Test fun `字母、符号、空格：照键帽输入`() {
        tap("q"); tap("~"); tap("space"); tap(".")
        assertEquals(listOf("text:q:", "text:~:", "text: :", "text:.:"), sink.take())
    }

    @Test fun `Ctrl 单击后按 C：带 Ctrl 发出，Ctrl 自动熄灭，下一个 C 不带`() {
        tap("ctrl", 1000)
        tap("c")
        tap("c")
        assertEquals(listOf("text:c:C", "text:c:"), sink.take())
        assertEquals(ModState.Off, state.mods.ctrl)
    }

    @Test fun `Ctrl 双击锁存后连按 C D：都带 Ctrl，再点一次 Ctrl 解除`() {
        tap("ctrl", 1000)
        tap("ctrl", 1200)
        assertEquals(ModState.Locked, state.mods.ctrl)
        tap("c"); tap("d")
        assertEquals(listOf("text:c:C", "text:d:C"), sink.take())
        tap("ctrl", 5000)
        tap("c")
        assertEquals(listOf("text:c:"), sink.take())
    }

    @Test fun `Shift：字母变大写，符号不变，功能键带 Shift`() {
        tap("shift"); tap("a")
        tap("shift"); tap("/")
        tap("shift"); tap("tab")
        assertEquals(listOf("text:A:S", "text:/:S", "key:Tab:S"), sink.take())
        assertFalse(state.mods.shift.on)
    }

    @Test fun `功能键叠加修饰键：Ctrl 加方向键`() {
        tap("ctrl"); tap("left")
        tap("alt"); tap("esc")
        assertEquals(listOf("key:Left:C", "key:Esc:A"), sink.take())
    }

    @Test fun `Enter 恒为不带修饰键的提交：点着 Ctrl Alt Shift 也一样，并且照常熄灭`() {
        tap("ctrl"); tap("alt"); tap("shift")
        tap("enter")
        assertEquals(listOf("key:Enter:"), sink.take())
        assertFalse(state.mods.chord().any)
    }

    @Test fun `Newline 走自己的路，不变成 Enter，也不带修饰键`() {
        tap("shift")
        tap("newline")
        assertEquals(listOf("newline"), sink.take())
        assertFalse(state.mods.shift.on)
    }

    @Test fun `粘贴、切系统键盘不消耗点亮的修饰键`() {
        tap("ctrl")
        tap("paste")
        tap("ime")
        assertEquals(listOf("paste", "ime"), sink.take())
        assertEquals(ModState.Armed, state.mods.ctrl)
    }

    @Test fun `收起键：只告诉接收方收起，不发字，也不消耗点亮 · 锁存的修饰键`() {
        tap("ctrl")
        tap("shift", 1000); tap("shift", 1100)
        tap("hide", 5000)
        assertEquals(listOf("hide"), sink.take())
        assertEquals(ModState.Armed, state.mods.ctrl)
        assertEquals(ModState.Locked, state.mods.shift)
    }

    @Test fun `剪贴板为空时 Paste 禁用：点了什么都不发；没有选区时 Copy 同理`() {
        val off = PanelOptions(pasteEnabled = false, copyEnabled = false)
        assertFalse(off.enabled(key("paste")))
        assertFalse(off.enabled(key("copy")))
        assertTrue(off.enabled(key("q")))
        tap("paste", options = off)
        tap("copy", options = off)
        assertEquals(emptyList<String>(), sink.take())
        tap("paste"); tap("copy")
        assertEquals(listOf("paste", "copy"), sink.take())
    }

    @Test fun `置灰的 Newline 点了仍然通知接收方（由它提示长按可指定）`() {
        val grey = PanelOptions(newlineEnabled = false)
        assertFalse(grey.enabled(key("newline")))
        tap("newline", options = grey)
        assertEquals(listOf("newline"), sink.take())
    }

    @Test fun `Sym 切层：数字和符号照键帽输入，再点回字母层`() {
        tap("sym")
        assertTrue(state.sym)
        assertEquals("ABC", PanelGeometry.layout(411f, sym = true).keys.first { it.key.id == "sym" }.key.label)
        state.fire(PanelKeys.SYMBOLS[0][0], sink, on, 0)
        state.fire(PanelKeys.SYMBOLS[1][0], sink, on, 0)
        assertEquals(listOf("text:1:", "text:@:"), sink.take())
        tap("sym")
        assertFalse(state.sym)
    }

    @Test fun `第 3 页：Home End PgUp PgDn Ins Del 是功能键，^R 发 0x12`() {
        for (id in listOf("home", "end", "pgup", "pgdn", "ins", "del")) tap(id)
        tap("ctrl_r")
        assertEquals(listOf("key:Home:", "key:End:", "key:PgUp:", "key:PgDn:", "key:Ins:", "key:Del:", "text:\u0012:"), sink.take())
    }

    @Test fun `连发：后续几次沿用第一次的组合，单击的修饰键不会只管第一下`() {
        tap("ctrl")
        val chord = tap("left")
        assertEquals(Chord(ctrl = true), chord)
        repeat(3) { state.fire(key("left"), sink, on, 0, chord) }
        assertEquals(List(4) { "key:Left:C" }, sink.take())
        assertEquals(ModState.Off, state.mods.ctrl)
    }

    @Test fun `长按备选：整段原样输入，不叠加修饰键但让单击的熄灭`() {
        tap("ctrl")
        state.fireAlternate(Alternates.of(key("/"))[1], sink)
        state.fireAlternate(Alternates.of(key("$"))[0], sink)
        assertEquals(listOf("text:../:", "text:$(:"), sink.take())
        assertEquals(ModState.Off, state.mods.ctrl)
    }

    @Test fun `预览气泡：平时是字本身，Shift 是大写，Ctrl 点着是 ^C，Alt 点着是 M-x`() {
        val c = key("c")
        assertEquals("c", KeyboardState.preview(c, Chord.NONE))
        assertEquals("C", KeyboardState.preview(c, Chord(shift = true)))
        assertEquals("^C", KeyboardState.preview(c, Chord(ctrl = true)))
        assertEquals("M-c", KeyboardState.preview(c, Chord(alt = true)))
        assertEquals("M-^C", KeyboardState.preview(c, Chord(ctrl = true, alt = true)))
        assertEquals("^[", KeyboardState.preview(key("["), Chord(ctrl = true)))
    }
}
