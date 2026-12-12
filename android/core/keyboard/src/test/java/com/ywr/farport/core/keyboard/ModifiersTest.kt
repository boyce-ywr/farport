package com.ywr.farport.core.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ctrl / Alt / Shift 的状态机：单击只作用下一个键、再点取消、双击锁存、发完解除。 */
class ModifiersTest {
    private val m = Modifiers()

    @Test fun `单击点亮，下一个键发出后自动熄灭`() {
        m.tap(Mod.Ctrl, 1000)
        assertEquals(ModState.Armed, m.ctrl)
        assertEquals(Chord(ctrl = true), m.consume())
        assertEquals(ModState.Off, m.ctrl)
        assertEquals("第二个键不再带 Ctrl", Chord.NONE, m.consume())
    }

    @Test fun `点亮后隔一会儿再点一次是取消`() {
        m.tap(Mod.Alt, 1000)
        m.tap(Mod.Alt, 1000 + KeyTiming.DOUBLE_TAP_MS + 1)
        assertEquals(ModState.Off, m.alt)
        assertEquals(Chord.NONE, m.consume())
    }

    @Test fun `300 ms 内连点两次是锁存，发多少个键都不熄灭，再点一次才解除`() {
        m.tap(Mod.Ctrl, 1000)
        m.tap(Mod.Ctrl, 1000 + KeyTiming.DOUBLE_TAP_MS)
        assertEquals(ModState.Locked, m.ctrl)
        repeat(3) { assertEquals(Chord(ctrl = true), m.consume()) }
        assertEquals(ModState.Locked, m.ctrl)
        m.tap(Mod.Ctrl, 9000)
        assertEquals(ModState.Off, m.ctrl)
    }

    @Test fun `双击的时间从点亮那一下算起：301 ms 不算双击`() {
        m.tap(Mod.Shift, 0)
        m.tap(Mod.Shift, 301)
        assertEquals(ModState.Off, m.shift)
        // 取消之后再点是重新点亮，不会因为离上上次很近就锁存
        m.tap(Mod.Shift, 400)
        assertEquals(ModState.Armed, m.shift)
    }

    @Test fun `三个修饰键各管各的，可以同时点亮；一个锁存一个单击时只熄灭单击的`() {
        m.tap(Mod.Ctrl, 0)
        m.tap(Mod.Ctrl, 100)
        m.tap(Mod.Alt, 5000)
        m.tap(Mod.Shift, 5100)
        assertEquals(Chord(ctrl = true, alt = true, shift = true), m.chord())
        assertEquals(Chord(ctrl = true, alt = true, shift = true), m.consume())
        assertEquals(ModState.Locked, m.ctrl)
        assertEquals(ModState.Off, m.alt)
        assertEquals(ModState.Off, m.shift)
    }

    @Test fun `chord 只看不改；consume 可以只消耗 Ctrl Alt 或只消耗 Shift`() {
        m.tap(Mod.Ctrl, 0)
        m.tap(Mod.Shift, 0)
        assertEquals(Chord(ctrl = true, shift = true), m.chord())
        assertEquals(ModState.Armed, m.ctrl)
        assertEquals(Chord(ctrl = true), m.consume(shift = false))
        assertEquals("Shift 没被消耗", ModState.Armed, m.shift)
        assertEquals(Chord(shift = true), m.consume(ctrlAlt = false))
        assertEquals(ModState.Off, m.shift)
    }

    @Test fun `按住同按：手指不抬时对每个键都起作用，抬手后熄灭`() {
        m.down(Mod.Ctrl, 0)
        assertEquals(Chord(ctrl = true), m.consume())
        assertEquals("手指还按着，第二个键照样带 Ctrl", Chord(ctrl = true), m.consume())
        m.up(Mod.Ctrl)
        assertEquals(ModState.Off, m.ctrl)
    }

    @Test fun `只是点一下（按下抬起之间没有别的键）等于单击：抬手后仍然点亮`() {
        m.down(Mod.Ctrl, 0)
        m.up(Mod.Ctrl)
        assertEquals(ModState.Armed, m.ctrl)
        // 快速再点一下 = 双击锁存
        m.down(Mod.Ctrl, 200)
        m.up(Mod.Ctrl)
        assertEquals(ModState.Locked, m.ctrl)
        // 锁存时按住同按，抬手后还是锁存
        m.down(Mod.Alt, 1000)
        m.consume()
        m.up(Mod.Alt)
        assertEquals(ModState.Locked, m.ctrl)
        assertEquals(ModState.Off, m.alt)
    }

    @Test fun `clear 全部松开`() {
        m.tap(Mod.Ctrl, 0)
        m.tap(Mod.Ctrl, 1)
        m.tap(Mod.Alt, 0)
        m.clear()
        assertFalse(m.chord().any)
        assertTrue(Mod.entries.all { m[it] == ModState.Off })
    }
}
