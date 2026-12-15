package com.ywr.farport.feature.terminal

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 鼠标模式的判定、三种写法的编码、「按下必有抬起」的状态机。 */
@OptIn(ExperimentalCoroutinesApi::class)
class TerminalMouseTest {
    private val session = ByteSink()
    private val controller by lazy {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        TerminalController(session)
    }
    private val mouse get() = controller.mouse

    @After fun tearDown() = Dispatchers.resetMain()

    private fun modes(): MouseModes = synchronized(controller.lock) { MouseModes.of(controller.emulator) }

    private fun enc(protocol: Int, button: Int, col: Int, row: Int, pressed: Boolean = true): String =
        MouseEncoder.encode(protocol, button, col, row, pressed).toString(Charsets.ISO_8859_1).replace("\u001b", "^[")

    // ── 判定 ──

    @Test fun `没开鼠标：不上报`() {
        controller.feedLocal("$ ")
        assertFalse(mouse.reporting)
        controller.feedLocal(TuiFixtures.NO_MOUSE)
        assertFalse(mouse.reporting)
        controller.feedLocal(TuiFixtures.VIM)
        assertFalse(mouse.reporting)
    }

    @Test fun `Linux herdr 的完整序列：上报按住移动，SGR 写法`() {
        controller.feedLocal(TuiFixtures.LINUX_HERDR)
        assertEquals(MouseModes.DRAG, modes().tracking)
        assertEquals(MouseModes.SGR, modes().protocol)
    }

    @Test fun `ConPTY 只发 1003 和 1006：1003 单独出现也算鼠标跟踪`() {
        controller.feedLocal(TuiFixtures.CONPTY)
        assertTrue(mouse.reporting)
        assertEquals(MouseModes.DRAG, modes().tracking)
        assertEquals(MouseModes.SGR, modes().protocol)
        assertTrue(controller.foreground().mouse)
        controller.feedLocal(TuiFixtures.CONPTY_LEAVE)
        assertFalse(mouse.reporting)
        assertEquals(MouseModes.X10, modes().protocol)
    }

    @Test fun `只透传了一部分：1003 · 1006 · 1000 各自单独出现都算`() {
        controller.feedLocal(TuiFixtures.ONLY_1003)
        assertEquals(MouseModes.DRAG, modes().tracking)
        assertEquals(MouseModes.X10, modes().protocol)
        controller.feedLocal("\u001b[?1003l")
        assertFalse(mouse.reporting)

        controller.feedLocal("\u001b[?1006h")
        assertEquals("备用屏里只有 1006：当程序要鼠标", MouseModes.DRAG, modes().tracking)
        assertEquals(MouseModes.SGR, modes().protocol)
        controller.feedLocal("\u001b[?1006l")
        assertFalse(mouse.reporting)

        controller.feedLocal("\u001b[?1000h")
        assertEquals(MouseModes.CLICK, modes().tracking)
        assertEquals(MouseModes.X10, modes().protocol)
    }

    @Test fun `正常屏上只有 1006 不算：那里滚的是 scrollback`() {
        controller.feedLocal("\u001b[?1006h")
        assertFalse(mouse.reporting)
        controller.feedLocal("\u001b[?1049h")
        assertTrue(mouse.reporting)
        controller.feedLocal("\u001b[?1049l")
        assertFalse(mouse.reporting)
    }

    @Test fun `1000 · 1002 · 1003 互斥，后开的算数；关掉最后开的那个就没有了`() {
        controller.feedLocal("\u001b[?1003h\u001b[?1000h")
        assertEquals(MouseModes.CLICK, modes().tracking)
        controller.feedLocal("\u001b[?1002h")
        assertEquals(MouseModes.DRAG, modes().tracking)
        controller.feedLocal("\u001b[?1000l")
        assertEquals(MouseModes.DRAG, modes().tracking)
        controller.feedLocal("\u001b[?1002l")
        assertFalse(mouse.reporting)
    }

    @Test fun `写法：1006 优先于 1015，都没有是 X10`() {
        controller.feedLocal("\u001b[?1000h")
        assertEquals(MouseModes.X10, modes().protocol)
        controller.feedLocal("\u001b[?1015h")
        assertEquals(MouseModes.URXVT, modes().protocol)
        controller.feedLocal("\u001b[?1006h")
        assertEquals(MouseModes.SGR, modes().protocol)
        controller.feedLocal("\u001b[?1006l")
        assertEquals(MouseModes.URXVT, modes().protocol)
    }

    @Test fun `程序问 1003 开没开（DECRQM）：如实回答`() {
        controller.feedLocal("\u001b[?1003\$p")
        assertEquals("^[[?1003;2\$y", session.take())
        controller.feedLocal("\u001b[?1003h\u001b[?1003\$p")
        assertEquals("^[[?1003;1\$y", session.take())
    }

    // ── 编码 ──

    @Test fun `SGR：按下 M、抬起 m，键号 0 · 32 · 64 · 65，坐标是从 1 起的列和行`() {
        assertEquals("^[[<0;12;5M", enc(MouseModes.SGR, MouseEncoder.LEFT, 12, 5))
        assertEquals("^[[<32;13;5M", enc(MouseModes.SGR, MouseEncoder.MOTION, 13, 5))
        assertEquals("^[[<0;13;5m", enc(MouseModes.SGR, MouseEncoder.LEFT, 13, 5, pressed = false))
        assertEquals("^[[<64;300;120M", enc(MouseModes.SGR, MouseEncoder.WHEEL_UP, 300, 120))
        assertEquals("^[[<65;1;1M", enc(MouseModes.SGR, MouseEncoder.WHEEL_DOWN, 0, -3))
    }

    @Test fun `urxvt：键号加 32 写成十进制，抬起是 35`() {
        assertEquals("^[[32;12;5M", enc(MouseModes.URXVT, MouseEncoder.LEFT, 12, 5))
        assertEquals("^[[64;13;5M", enc(MouseModes.URXVT, MouseEncoder.MOTION, 13, 5))
        assertEquals("^[[35;13;5M", enc(MouseModes.URXVT, MouseEncoder.LEFT, 13, 5, pressed = false))
        assertEquals("^[[96;300;120M", enc(MouseModes.URXVT, MouseEncoder.WHEEL_UP, 300, 120))
        assertEquals("^[[97;1;1M", enc(MouseModes.URXVT, MouseEncoder.WHEEL_DOWN, 1, 1))
    }

    @Test fun `X10：三个字节各加 32，抬起的键号是 3；超过 223 的行列钳住而不是丢掉`() {
        assertEquals("^[[M ,%", enc(MouseModes.X10, MouseEncoder.LEFT, 12, 5))
        assertEquals("^[[M@-%", enc(MouseModes.X10, MouseEncoder.MOTION, 13, 5))
        assertEquals("^[[M#-%", enc(MouseModes.X10, MouseEncoder.LEFT, 13, 5, pressed = false))
        assertEquals("^[[M`,%", enc(MouseModes.X10, MouseEncoder.WHEEL_UP, 12, 5))
        assertEquals("^[[Ma,%", enc(MouseModes.X10, MouseEncoder.WHEEL_DOWN, 12, 5))
        val far = MouseEncoder.encode(MouseModes.X10, MouseEncoder.LEFT, 300, 250, false)
        assertEquals(listOf(0x1b, '['.code, 'M'.code, 35, 255, 255), far.map { it.toInt() and 0xff })
    }

    // ── 状态机 ──

    @Test fun `拖动：按下、每换一格一个移动、抬起落在最后一格`() {
        controller.feedLocal(TuiFixtures.CONPTY)
        assertTrue(mouse.press(4, 9))
        mouse.move(4, 9)
        mouse.move(5, 9)
        mouse.move(5, 9)
        mouse.move(7, 10)
        assertTrue(mouse.pressed)
        mouse.release()
        assertFalse(mouse.pressed)
        assertEquals("^[[<0;5;10M^[[<32;6;10M^[[<32;8;11M^[[<0;8;11m", session.take())
    }

    @Test fun `每一种鼠标前台：拖动都是成对的按下和抬起`() {
        for ((name, seq, protocol) in TuiFixtures.MOUSE) {
            controller.feedLocal(TuiFixtures.LEAVE + seq)
            session.take()
            assertTrue(name, mouse.press(2, 3))
            mouse.move(6, 3)
            mouse.release()
            val motion = modes().tracking == MouseModes.DRAG
            val expected = enc(protocol, MouseEncoder.LEFT, 3, 4) +
                (if (motion) enc(protocol, MouseEncoder.MOTION, 7, 4) else "") +
                enc(protocol, MouseEncoder.LEFT, 7, 4, pressed = false)
            assertEquals(name, expected, session.take())
        }
    }

    @Test fun `只要了按下和抬起（1000）：不发移动，抬起仍落在手指最后那一格`() {
        controller.feedLocal(TuiFixtures.ONLY_1000 + "\u001b[?1006h")
        mouse.press(0, 0)
        mouse.move(9, 4)
        mouse.release()
        assertEquals("^[[<0;1;1M^[[<0;10;5m", session.take())
    }

    @Test fun `抬起只发一次；没按下就抬起什么都不发`() {
        controller.feedLocal(TuiFixtures.LINUX_HERDR)
        mouse.release()
        mouse.move(3, 3)
        assertEquals("", session.take())
        mouse.press(1, 1)
        mouse.release()
        mouse.release()
        mouse.release()
        assertEquals("^[[<0;2;2M^[[<0;2;2m", session.take())
    }

    @Test fun `上一次按下还没抬起就又按下：先补抬起`() {
        controller.feedLocal(TuiFixtures.LINUX_HERDR)
        mouse.press(1, 1)
        mouse.move(2, 1)
        mouse.press(8, 8)
        mouse.release()
        assertEquals("^[[<0;2;2M^[[<32;3;2M^[[<0;3;2m^[[<0;9;9M^[[<0;9;9m", session.take())
    }

    @Test fun `点一下 = 按下加抬起，同一格`() {
        controller.feedLocal(TuiFixtures.CONPTY)
        mouse.click(2, 1)
        assertEquals("^[[<0;3;2M^[[<0;3;2m", session.take())
        assertFalse(mouse.pressed)
    }

    @Test fun `程序没要鼠标：按下 · 移动 · 抬起 · 滚轮 · 点击一个字节都不发`() {
        for (seq in listOf("$ ", TuiFixtures.NO_MOUSE, TuiFixtures.VIM)) {
            controller.feedLocal(seq)
            assertFalse(mouse.press(1, 1))
            assertFalse(mouse.pressed)
            mouse.move(2, 2)
            mouse.release()
            mouse.click(3, 3)
            assertFalse(mouse.wheel(true, 1, 1))
            assertEquals("", session.take())
        }
    }

    @Test fun `拖到一半程序把鼠标关了（退出了）：不再往 shell 里发任何字节，状态清掉`() {
        controller.feedLocal(TuiFixtures.CONPTY)
        mouse.press(1, 1)
        mouse.move(2, 1)
        session.take()
        controller.feedLocal(TuiFixtures.CONPTY_LEAVE)
        mouse.move(5, 1)
        assertFalse(mouse.pressed)
        mouse.release()
        assertEquals("", session.take())

        controller.feedLocal(TuiFixtures.CONPTY)
        mouse.press(1, 1)
        session.take()
        controller.feedLocal(TuiFixtures.CONPTY_LEAVE)
        mouse.release()
        assertFalse(mouse.pressed)
        assertEquals("", session.take())
    }

    @Test fun `拖到一半程序换了写法：抬起按新的写法发`() {
        controller.feedLocal(TuiFixtures.ONLY_1000)
        mouse.press(1, 1)
        controller.feedLocal("\u001b[?1006h")
        mouse.release()
        assertEquals("^[[M \"\"^[[<0;2;2m", session.take())
    }

    @Test fun `事件钳在屏幕里：拖出边界报最边上那一格`() {
        controller.feedLocal(TuiFixtures.LINUX_HERDR)
        mouse.press(-5, -1)
        mouse.move(500, 500)
        mouse.release()
        assertEquals("^[[<0;1;1M^[[<32;80;24M^[[<0;80;24m", session.take())
        mouse.wheel(false, 999, -7)
        assertEquals("^[[<65;80;1M", session.take())
    }

    @Test fun `滚轮：没有抬起，也不动按键状态`() {
        controller.feedLocal(TuiFixtures.CONPTY)
        assertTrue(mouse.wheel(true, 9, 4))
        assertTrue(mouse.wheel(false, 9, 4))
        assertFalse(mouse.pressed)
        assertEquals("^[[<64;10;5M^[[<65;10;5M", session.take())
        mouse.press(1, 1)
        mouse.wheel(true, 9, 4)
        assertTrue(mouse.pressed)
        mouse.release()
        assertEquals("^[[<0;2;2M^[[<64;10;5M^[[<0;2;2m", session.take())
    }

    @Test fun `任意顺序乱调两千步：发出去的按下和抬起始终配对，中间不会连着两个按下`() {
        controller.feedLocal(TuiFixtures.LINUX_HERDR)
        val rnd = Random(20261215)
        repeat(2000) {
            when (rnd.nextInt(6)) {
                0 -> mouse.press(rnd.nextInt(-2, 90), rnd.nextInt(-2, 30))
                1, 2 -> mouse.move(rnd.nextInt(-2, 90), rnd.nextInt(-2, 30))
                3 -> mouse.release()
                4 -> mouse.wheel(rnd.nextBoolean(), rnd.nextInt(80), rnd.nextInt(24))
                else -> mouse.click(rnd.nextInt(80), rnd.nextInt(24))
            }
        }
        mouse.release()
        var down = false
        var presses = 0
        for (m in Regex("""\^\[\[<(\d+);\d+;\d+([Mm])""").findAll(session.take())) {
            val button = m.groupValues[1].toInt()
            val press = m.groupValues[2] == "M"
            when {
                button == MouseEncoder.LEFT && press -> {
                    assertFalse("连着两个按下", down)
                    down = true
                    presses++
                }
                button == MouseEncoder.LEFT -> {
                    assertTrue("没有按下的抬起", down)
                    down = false
                }
                button == MouseEncoder.MOTION -> assertTrue("没按着的移动", down)
            }
        }
        assertFalse("最后一个按下没有抬起", down)
        assertTrue(presses > 100)
    }
}
