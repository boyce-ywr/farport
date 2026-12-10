package com.ywr.farport.data

import com.ywr.farport.feature.terminal.MAX_FONT_SP
import com.ywr.farport.feature.terminal.MIN_FONT_SP
import com.ywr.farport.feature.terminal.PinchZoom
import com.ywr.farport.feature.terminal.steppedFontSp
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 终端字号只有一份：设置里的 `font_size`。会话页的 A−/A+、双指捏合、设置页的 A−/A+ 改的都是它，
 * 走的是同一个步进函数；这里把三条路串起来验证互相看得见、重开后还在。
 */
class TerminalFontSizeTest {
    private val store = MemoryStore()
    private val settings = Settings(store)

    /** 会话页交给终端的那个回调（MainActivity：`onFontSize = { app.settings.fontSizeSp = it }`）。 */
    private val onFontSize: (Float) -> Unit = { settings.fontSizeSp = it }

    private fun reopen() = Settings(store)

    /** 一次捏合：两指间距从 [from] 到 [to]（dp），每 2 dp 一个事件，字号变了就写回设置；最后全部抬起。 */
    private fun pinch(from: Float, to: Float) {
        val p = PinchZoom(1f)
        p.down(from, 0f, 0f)
        var span = from
        val step = if (to > from) 2f else -2f
        while (span != to) {
            span += step
            if (p.move(span, 0f, 0f, settings.fontSizeSp) and PinchZoom.STEP != 0) onFontSize(p.fontSp)
        }
        p.pointers(0)
    }

    @Test fun `设置里的上下界就是终端的上下界`() {
        assertEquals(MIN_FONT_SP, Settings.MIN_FONT_SP, 0f)
        assertEquals(MAX_FONT_SP, Settings.MAX_FONT_SP, 0f)
    }

    @Test fun `捏合改的是设置里的字号，松手时已经落盘`() {
        pinch(100f, 200f) // 过了 124 才开始算：13 × 200 / 124 = 20.9
        assertEquals(20f, settings.fontSizeSp, 0f)
        assertEquals("20.0", store.map["font_size"])
        assertEquals("重开后还在", 20f, reopen().fontSizeSp, 0f)
    }

    @Test fun `捏合之后按 A+，从捏出来的字号接着走`() {
        pinch(100f, 200f)
        onFontSize(steppedFontSp(settings.fontSizeSp, 1))
        assertEquals(21f, settings.fontSizeSp, 0f)
        assertEquals(21f, reopen().fontSizeSp, 0f)
    }

    @Test fun `按过 A− 之后捏合，从按出来的字号起步`() {
        repeat(3) { onFontSize(steppedFontSp(settings.fontSizeSp, -1)) }
        assertEquals(10f, settings.fontSizeSp, 0f)
        pinch(100f, 186f) // 10 × 186 / 124 = 15
        assertEquals(15f, settings.fontSizeSp, 0f)
        assertEquals(15f, reopen().fontSizeSp, 0f)
    }

    @Test fun `设置页改的字号，捏合也从它起步`() {
        settings.fontSizeSp = 18f
        pinch(248f, 100f) // 往里捏，过了 224 开始算：18 × 100 / 224 = 8.04
        assertEquals(9f, settings.fontSizeSp, 0f)
        assertEquals(9f, reopen().fontSizeSp, 0f)
    }

    @Test fun `捏到头：设置里也只到上下界`() {
        pinch(60f, 600f)
        assertEquals(Settings.MAX_FONT_SP, settings.fontSizeSp, 0f)
        assertEquals(Settings.MAX_FONT_SP, reopen().fontSizeSp, 0f)
        pinch(600f, 60f)
        assertEquals(Settings.MIN_FONT_SP, settings.fontSizeSp, 0f)
        assertEquals(Settings.MIN_FONT_SP, reopen().fontSizeSp, 0f)
    }

    @Test fun `双指平行滑动不碰设置`() {
        val p = PinchZoom(1f)
        p.down(84f, 0f, 0f)
        for (i in 1..200) {
            if (p.move(84f + (i % 3) * 6f, 0f, i * 4f, settings.fontSizeSp) != 0) onFontSize(p.fontSp)
        }
        p.pointers(0)
        assertEquals(13f, settings.fontSizeSp, 0f)
        assertEquals("没改过就不落盘", null, store.map["font_size"])
    }

    @Test fun `恢复默认设置后，A+ 与捏合都从 13 起步`() {
        pinch(100f, 200f)
        settings.resetToDefaults()
        assertEquals(13f, settings.fontSizeSp, 0f)
        onFontSize(steppedFontSp(settings.fontSizeSp, 1))
        assertEquals(14f, settings.fontSizeSp, 0f)
    }
}
