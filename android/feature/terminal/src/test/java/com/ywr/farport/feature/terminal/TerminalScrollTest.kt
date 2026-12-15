package com.ywr.farport.feature.terminal

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 竖向滚动手势在三种前台下的去向：正常屏翻 scrollback（不写字节）、程序要鼠标时发滚轮、备用屏没有鼠标时退成方向键。
 * 前台用 [TuiFixtures] 里的模式序列装出来；「手势」直接喂像素（一行 [H] 像素），与视图里 scrollable 回调走的是同一个 [TerminalScroller]。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TerminalScrollTest {
    private val session = ByteSink()
    private val controller by lazy {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        TerminalController(session)
    }
    private val input by lazy { TerminalInput(controller) }
    private val view = TerminalViewState()
    private val scroller by lazy {
        TerminalScroller(controller, input, view).apply {
            cellHeight = H
            anchorCol = 9
            anchorRow = 4
        }
    }

    @After fun tearDown() = Dispatchers.resetMain()

    /** 往正常屏里灌 [n] 行输出（屏幕 24 行，多出来的进 scrollback）。 */
    private fun lines(n: Int) = controller.feedLocal((1..n).joinToString("") { "line $it\r\n" })

    private fun wheel(protocol: Int, up: Boolean, n: Int = 1): String = MouseEncoder
        .encode(protocol, if (up) MouseEncoder.WHEEL_UP else MouseEncoder.WHEEL_DOWN, 10, 5, true)
        .toString(Charsets.ISO_8859_1).replace("\u001b", "^[").repeat(n)

    // ── 正常屏：scrollback，与 v1.5.x 一样 ──

    @Test fun `正常屏：逐像素翻 scrollback，两头钳住，一个字节都不写`() {
        lines(100)
        assertEquals(ScrollRoute.Scrollback, scroller.route())
        val max = scroller.maxScrollPx()
        assertEquals(77 * H, max)

        assertEquals(10f, scroller.scrollBy(10f, hold = false))
        assertEquals(10f, view.scrollPx)
        assertEquals(7.5f, scroller.scrollBy(7.5f, hold = false))
        assertEquals(17.5f, view.scrollPx)
        assertEquals(-17.5f, scroller.scrollBy(-30f, hold = false))
        assertEquals(0f, view.scrollPx)
        assertEquals(max, scroller.scrollBy(1e6f, hold = false))
        assertEquals(max, view.scrollPx)
        assertEquals("到顶了：没用掉的量还给惯性", 0f, scroller.scrollBy(50f, hold = false))
        assertEquals("", session.take())
    }

    @Test fun `正常屏没有 scrollback：滚不动，也不写字节`() {
        controller.feedLocal("$ ")
        assertEquals(0f, scroller.scrollBy(300f, hold = false))
        assertEquals(0f, scroller.scrollBy(-300f, hold = false))
        assertEquals(0f, view.scrollPx)
        assertEquals("", session.take())
    }

    @Test fun `正常屏两指还没分出滚动和捏合：先跟着滚，判成捏合退回去，判成滚动留着`() {
        lines(100)
        scroller.scrollBy(40f, hold = false)
        scroller.pinchBegan()
        scroller.scrollBy(25f, hold = true)
        assertEquals(65f, view.scrollPx)
        scroller.pinchDecided(zoom = true)
        assertEquals(40f, view.scrollPx)

        scroller.pinchBegan()
        scroller.scrollBy(25f, hold = true)
        scroller.pinchDecided(zoom = false)
        assertEquals(65f, view.scrollPx)
        assertEquals("", session.take())
    }

    // ── 程序要鼠标：滚轮 ──

    @Test fun `每一种鼠标前台：滚动手势发滚轮，写法跟程序声明的走，指针报落指那一格；scrollback 不动、不发方向键`() {
        lines(100)
        for ((name, seq, protocol) in TuiFixtures.MOUSE) {
            controller.feedLocal(TuiFixtures.LEAVE + seq)
            session.take()
            assertEquals(name, ScrollRoute.Wheel, scroller.route())
            assertEquals("$name：用掉全部", 3 * H, scroller.scrollBy(3 * H, hold = false))
            assertEquals(name, wheel(protocol, up = true, n = 3), session.take())
            scroller.scrollBy(-2 * H, hold = false)
            assertEquals(name, wheel(protocol, up = false, n = 2), session.take())
            assertEquals(name, 0f, view.scrollPx)
        }
    }

    @Test fun `ConPTY 的 1003 加 1006：滚轮是 SGR 的 64 和 65，不是方向键`() {
        controller.feedLocal(TuiFixtures.CONPTY)
        scroller.scrollBy(H, hold = false)
        scroller.scrollBy(-H, hold = false)
        assertEquals("^[[<64;10;5M^[[<65;10;5M", session.take())
    }

    @Test fun `正常屏上开了鼠标的程序：也发滚轮，不翻 scrollback`() {
        lines(100)
        controller.feedLocal(TuiFixtures.MAIN_SCREEN_MOUSE)
        scroller.scrollBy(2 * H, hold = false)
        assertEquals("^[[<64;10;5M^[[<64;10;5M", session.take())
        assertEquals(0f, view.scrollPx)
    }

    @Test fun `不足一行的攒着，攒够一行发一个；反向先抵掉攒着的`() {
        controller.feedLocal(TuiFixtures.LINUX_HERDR)
        scroller.scrollBy(H * 0.6f, hold = false)
        assertEquals("", session.take())
        scroller.scrollBy(H * 0.6f, hold = false)
        assertEquals("^[[<64;10;5M", session.take())
        scroller.scrollBy(-H * 0.4f, hold = false)
        assertEquals("", session.take())
        scroller.scrollBy(-H * 0.9f, hold = false)
        assertEquals("^[[<65;10;5M", session.take())
    }

    @Test fun `两指还没分出滚动和捏合：滚轮先攒着；判成滚动补发，判成捏合丢掉`() {
        controller.feedLocal(TuiFixtures.CONPTY)
        scroller.pinchBegan()
        scroller.scrollBy(2.5f * H, hold = true)
        assertEquals("", session.take())
        scroller.pinchDecided(zoom = false)
        assertEquals("^[[<64;10;5M^[[<64;10;5M", session.take())

        scroller.pinchBegan()
        scroller.scrollBy(3 * H, hold = true)
        scroller.pinchDecided(zoom = true)
        scroller.scrollBy(H * 0.4f, hold = false)
        assertEquals("", session.take())
    }

    // ── 备用屏、没有鼠标：方向键 ──

    @Test fun `全屏但没有鼠标模式：退成上下方向键，一行一个`() {
        controller.feedLocal(TuiFixtures.NO_MOUSE)
        assertEquals(ScrollRoute.Keys, scroller.route())
        assertEquals(3 * H, scroller.scrollBy(3 * H, hold = false))
        assertEquals("^[[A^[[A^[[A", session.take())
        scroller.scrollBy(-2 * H, hold = false)
        assertEquals("^[[B^[[B", session.take())
        assertEquals(0f, view.scrollPx)
    }

    @Test fun `vim 开了应用光标键：方向键按它要的写法发`() {
        controller.feedLocal(TuiFixtures.VIM)
        scroller.scrollBy(H, hold = false)
        scroller.scrollBy(-H, hold = false)
        assertEquals("^[OA^[OB", session.take())
    }

    @Test fun `方向键也是攒够一行才发；两指没判定时先攒着`() {
        controller.feedLocal(TuiFixtures.NO_MOUSE)
        scroller.scrollBy(H * 0.5f, hold = false)
        assertEquals("", session.take())
        scroller.scrollBy(H * 0.5f, hold = false)
        assertEquals("^[[A", session.take())
        scroller.pinchBegan()
        scroller.scrollBy(-2 * H, hold = true)
        assertEquals("", session.take())
        scroller.pinchDecided(zoom = false)
        assertEquals("^[[B^[[B", session.take())
    }

    // ── 换前台 ──

    @Test fun `程序进出备用屏、开关鼠标：下一段滚动就换路`() {
        lines(100)
        scroller.scrollBy(H, hold = false)
        assertEquals(H, view.scrollPx)
        assertEquals("", session.take())

        controller.feedLocal(TuiFixtures.NO_MOUSE)
        scroller.scrollBy(H, hold = false)
        assertEquals("^[[A", session.take())

        controller.feedLocal("\u001b[?1003;1006h")
        scroller.scrollBy(H, hold = false)
        assertEquals("^[[<64;10;5M", session.take())

        controller.feedLocal(TuiFixtures.CONPTY_LEAVE)
        assertEquals(ScrollRoute.Scrollback, scroller.route())
        scroller.scrollBy(H, hold = false)
        assertEquals("", session.take())
        assertEquals(2 * H, view.scrollPx)
    }

    @Test fun `滚轮那条路上攒着的半行不会带到 scrollback 回来之后的下一次`() {
        lines(100)
        controller.feedLocal(TuiFixtures.CONPTY)
        scroller.scrollBy(H * 0.9f, hold = false)
        controller.feedLocal(TuiFixtures.CONPTY_LEAVE)
        scroller.scrollBy(1f, hold = false)
        controller.feedLocal(TuiFixtures.CONPTY)
        scroller.scrollBy(H * 0.2f, hold = false)
        assertEquals("", session.take())
    }

    @Test fun `卷着 scrollback 时程序自己进了备用屏：卷的位置收回来，备用屏不会被画偏`() {
        lines(100)
        scroller.scrollBy(10 * H, hold = false)
        assertEquals(10 * H, view.scrollPx)
        scroller.clamp()
        assertEquals("正常屏上不动", 10 * H, view.scrollPx)
        controller.feedLocal(TuiFixtures.CONPTY)
        assertEquals(0f, scroller.maxScrollPx())
        scroller.clamp()
        assertEquals(0f, view.scrollPx)
        assertTrue(session.take().isEmpty())
    }

    private companion object {
        /** 一行高 40 像素（靶机上 13sp 的样子）。 */
        const val H = 40f
    }
}
