package com.ywr.farport.core.keyboard

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 面板的触摸逻辑（虚拟时间）：点按、滑出作废、双指交替、长按连发、长按备选、按住同按、符号行翻页。 */
@OptIn(ExperimentalCoroutinesApi::class)
class PanelEngineTest {
    private class Rec : KeySink {
        val log = ArrayList<String>()
        override fun text(text: String, chord: Chord) { log += text + if (chord.ctrl) "^" else "" }
        override fun key(fn: Fn, chord: Chord) { log += "<$fn>" + if (chord.ctrl) "^" else "" }
        override fun newline() { log += "<NL>" }
        override fun newlineMode(index: Int) { log += "<mode $index>" }
        override fun paste() { log += "<paste>" }
        override fun ime() { log += "<ime>" }
        override fun hide() { log += "<hide>" }
        fun take(): List<String> = log.toList().also { log.clear() }
    }

    private val w = 411.43f
    private val scope = TestScope()
    private val state = KeyboardState()
    private val sink = Rec()
    private val engine = PanelEngine(scope, state, now = { scope.currentTime }, glide = { _, to, step -> step(to) }).also {
        it.layout = PanelGeometry.layout(w)
        it.sink = sink
        it.options = PanelOptions(newlineMenu = listOf("Auto", "AI CLI", "Shell", "Off"), newlineChoice = 0)
    }

    private fun relayout() {
        engine.layout = PanelGeometry.layout(w, state.page, state.sym)
    }

    private fun slot(id: String) = (engine.layout.strip + engine.layout.keys).first { it.key.id == id }
    private fun down(id: String, pointer: Long = 1) = slot(id).let { engine.down(pointer, it.centerX, it.y + it.h / 2) }
    private fun up(id: String, pointer: Long = 1, dx: Float = 0f) = engine.up(pointer, slot(id).centerX + dx, 1f).also { relayout() }
    private fun move(id: String, dx: Float, dy: Float, pointer: Long = 1) =
        slot(id).let { engine.move(pointer, it.centerX + dx, it.y + it.h / 2 + dy, scope.currentTime, it.centerX + dx) }
    private fun pass(ms: Long) {
        scope.advanceTimeBy(ms)
        scope.runCurrent()
    }

    // ── 点按 ──

    @Test fun `点按：抬手才输入；按下即出预览气泡，抬手后 60 ms 消失`() {
        down("q")
        assertEquals(emptyList<String>(), sink.take())
        assertTrue(engine.pressed(slot("q").key))
        assertEquals("q", engine.preview?.label)
        up("q")
        assertEquals(listOf("q"), sink.take())
        assertFalse(engine.pressed(slot("q").key))
        pass(59)
        assertNotNull(engine.preview)
        pass(1)
        assertNull(engine.preview)
    }

    @Test fun `功能键和修饰键没有预览气泡；修饰键点亮时字母的预览是组合`() {
        down("esc")
        assertNull(engine.preview)
        up("esc")
        down("ctrl"); up("ctrl")
        down("c")
        assertEquals("^C", engine.preview?.label)
        up("c")
        assertEquals(listOf("<Esc>", "c^"), sink.take())
    }

    @Test fun `手指滑出键帽 12dp 以外：这次按键作废；在键上轻微滑动照常输入`() {
        down("g"); move("g", 8f, -6f); up("g")
        assertEquals(listOf("g"), sink.take())
        down("g"); move("g", 0f, -45f); up("g")
        assertEquals(emptyList<String>(), sink.take())
        assertNull(engine.preview)
    }

    @Test fun `双手交替：第二根手指落下时先按着的键立刻生效，顺序不乱、不丢字`() {
        down("h", pointer = 1)
        down("i", pointer = 2)
        assertEquals("先按的先出", listOf("h"), sink.take())
        up("h", pointer = 1)
        assertEquals("h 不会再出一次", emptyList<String>(), sink.take())
        up("i", pointer = 2)
        assertEquals(listOf("i"), sink.take())
    }

    // ── 长按连发 ──

    @Test fun `方向键长按连发：按下立刻 1 次，350 ms 后每 50 ms 一次，抬手即停`() {
        down("left")
        assertEquals(1, sink.take().size)
        pass(349)
        assertEquals(0, sink.take().size)
        pass(1)
        assertEquals(listOf("<Left>"), sink.take())
        pass(49)
        assertEquals(0, sink.take().size)
        pass(1)
        assertEquals(1, sink.take().size)
        pass(600)
        assertEquals(12, sink.take().size)
        assertEquals("← ×15", engine.badge?.label)
        up("left")
        assertNull(engine.badge)
        pass(1000)
        assertEquals("抬手后不再发，抬手本身也不多发一次", emptyList<String>(), sink.take())
    }

    @Test fun `按住 2 秒一共 35 次；退格同样连发`() {
        down("backspace")
        pass(2000)
        up("backspace")
        assertEquals(35, sink.take().size)
        assertEquals(KeyRepeat.count(2000), 35)
    }

    @Test fun `连发：手指滑出键帽即停`() {
        down("left")
        pass(500)
        // 0、350、400、450、500 ms 各一次
        assertEquals(5, sink.take().size)
        move("left", 0f, -40f)
        pass(1000)
        assertEquals(emptyList<String>(), sink.take())
        assertNull(engine.badge)
    }

    @Test fun `连发时单击的 Ctrl 管整串，不是只管第一下`() {
        down("ctrl"); up("ctrl")
        down("right")
        pass(450)
        up("right")
        assertEquals(List(KeyRepeat.count(450)) { "<Right>^" }, sink.take())
        assertEquals(ModState.Off, state.mods.ctrl)
    }

    // ── 长按备选 ──

    @Test fun `长按 300 ms 弹备选，不抬手横滑选，松手才输入选中项`() {
        down("/")
        pass(299)
        assertNull(engine.popup)
        pass(1)
        val p = engine.popup
        assertNotNull(p)
        assertEquals(listOf("./", "../", "~/", "//"), p!!.labels)
        assertEquals(0, p.selected)
        assertNull("备选弹出后预览气泡收起", engine.preview)
        assertEquals("还没松手，什么都没输入", emptyList<String>(), sink.take())
        val box = p.box!!
        move("/", box.cellX[1] + box.cellW[1] / 2 - slot("/").centerX, -30f)
        assertEquals(1, engine.popup?.selected)
        up("/")
        assertEquals(listOf("../"), sink.take())
        assertNull(engine.popup)
    }

    @Test fun `长按后不滑就松手：输入第一个备选（q 长按出 1）；不到 300 ms 松手是普通点按`() {
        down("q"); pass(300); up("q")
        assertEquals(listOf("1"), sink.take())
        down("q"); pass(250); up("q")
        assertEquals(listOf("q"), sink.take())
        // 没有备选的键长按多久都只是它自己
        down("a"); pass(900); up("a")
        assertEquals(listOf("a"), sink.take())
    }

    @Test fun `Newline 长按弹菜单：不滑保持当前方式，滑到哪项选哪项；短按是 Newline 本身`() {
        engine.options = engine.options.copy(newlineChoice = 2)
        down("newline"); pass(300)
        assertEquals(listOf("Auto", "AI CLI", "Shell", "Off"), engine.popup?.labels)
        assertEquals(2, engine.popup?.selected)
        up("newline")
        assertEquals(listOf("<mode 2>"), sink.take())
        down("newline"); pass(300)
        val box = engine.popup!!.box!!
        move("newline", box.cellX[3] + box.cellW[3] / 2 - slot("newline").centerX, -40f)
        up("newline")
        assertEquals(listOf("<mode 3>"), sink.take())
        down("newline"); pass(100); up("newline")
        assertEquals(listOf("<NL>"), sink.take())
    }

    // ── 修饰键 ──

    @Test fun `修饰键按下就生效；按住 Ctrl 另一指连点 C V：都带 Ctrl，抬手后熄灭`() {
        down("ctrl", pointer = 1)
        assertEquals(ModState.Armed, state.mods.ctrl)
        down("c", pointer = 2); up("c", pointer = 2)
        down("v", pointer = 2); up("v", pointer = 2)
        up("ctrl", pointer = 1)
        assertEquals(listOf("c^", "v^"), sink.take())
        assertEquals(ModState.Off, state.mods.ctrl)
    }

    @Test fun `双击 Ctrl 锁存：之后每个键都带 Ctrl，再点一次解除`() {
        down("ctrl"); up("ctrl")
        pass(200)
        down("ctrl"); up("ctrl")
        assertEquals(ModState.Locked, state.mods.ctrl)
        down("c"); up("c"); down("d"); up("d")
        assertEquals(listOf("c^", "d^"), sink.take())
        pass(1000)
        down("ctrl"); up("ctrl")
        assertEquals(ModState.Off, state.mods.ctrl)
    }

    // ── 符号行 ──

    @Test fun `符号行：点一下输入符号；横滑 24dp 翻页且不输入；竖向先动的不翻页也不输入`() {
        down("("); up("(")
        assertEquals(listOf("("), sink.take())
        down("("); move("(", -12f, 2f); move("(", -30f, 3f)
        assertNull("开始横滑后预览气泡收起", engine.preview)
        up("(", dx = -30f)
        scope.runCurrent()
        assertEquals(1, state.page)
        assertEquals(emptyList<String>(), sink.take())
        relayout()
        down("#"); move("#", 3f, -20f); move("#", 60f, -20f); up("#", dx = 60f)
        scope.runCurrent()
        assertEquals("竖向先超过 12dp：不算翻页", 1, state.page)
        assertEquals(emptyList<String>(), sink.take())
    }

    @Test fun `符号行第 2 页有单双引号；向右滑回上一页，到头不循环`() {
        state.page = 1
        relayout()
        down("'"); up("'"); down("\""); up("\"")
        assertEquals(listOf("'", "\""), sink.take())
        down("'"); move("'", 40f, 0f); up("'", dx = 40f)
        scope.runCurrent()
        assertEquals(0, state.page)
        relayout()
        down("~"); move("~", 80f, 0f); up("~", dx = 80f)
        scope.runCurrent()
        assertEquals(0, state.page)
    }

    @Test fun `第 3 页上会连发的键（PgDn）：点一下发一次，从它上面横滑照样翻页，按住到 350 ms 才开始连发`() {
        state.page = 2
        relayout()
        down("pgdn")
        assertEquals("落指时还不发（可能是要翻页）", emptyList<String>(), sink.take())
        up("pgdn")
        assertEquals(listOf("<PgDn>"), sink.take())
        down("pgdn"); move("pgdn", 20f, 0f); move("pgdn", 40f, 0f); up("pgdn", dx = 40f)
        scope.runCurrent()
        assertEquals(1, state.page)
        assertEquals(emptyList<String>(), sink.take())
        state.page = 2
        relayout()
        down("pgdn"); pass(350)
        assertEquals(1, sink.take().size)
        pass(100)
        assertEquals(2, sink.take().size)
        up("pgdn")
        assertEquals(emptyList<String>(), sink.take())
    }

    @Test fun `点页码点翻页：点当前页的点去下一页，最后一页回到第一页`() {
        val l = engine.layout
        val y = (l.dotsTop + l.dotsBottom) / 2
        fun tapDot(x: Float) {
            engine.down(9, x, y)
            engine.up(9, x, 1f)
            relayout()
        }
        tapDot(engine.layout.dotCenter(0, 0, 3))
        assertEquals(1, state.page)
        tapDot(engine.layout.dotCenter(2, 1, 3))
        assertEquals(2, state.page)
        tapDot(engine.layout.dotCenter(2, 2, 3))
        assertEquals(0, state.page)
        assertEquals(emptyList<String>(), sink.take())
    }

    @Test fun `手势被系统拿走：全部作废，什么都不发，按住的修饰键松开`() {
        down("left", pointer = 1)
        sink.take()
        down("ctrl", pointer = 2)
        down("/", pointer = 3)
        pass(300)
        engine.cancel()
        pass(1000)
        assertEquals(emptyList<String>(), sink.take())
        assertNull(engine.popup)
        assertNull(engine.badge)
        assertNull(engine.preview)
        assertFalse(engine.pressed(slot("left").key))
    }
}
