package com.ywr.farport.feature.terminal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TextStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.floor

/**
 * 设备上的渲染断言（真 Canvas、真字体）：[TerminalRenderer.draw] 只动内容区里的像素。
 *
 * 做法：位图比内容区大一圈、先整张刷成哨兵色，把画布原点挪到内容区左上角再画一帧——
 * - 内容区外（上面是状态条、下面是快捷键条的位置）必须还全是哨兵色；
 * - 内容区里每一条像素行都得是「卷到这个位置时该在这里的那一行」的底色：
 *   卷到非整行时，顶上那半行从内容区第一条像素行就开始显示，没有被整行丢掉。
 *
 * 每行带不同的底色、用空格铺满整行，所以越界哪怕一个像素、或者显示错了行都能看出来。
 * 字号 8 / 13 / 28 sp（420 dpi 下的像素值）× 软键盘收起 / 弹出两种内容区高度 × 一组卷动位置。
 *
 * 跑法（redroid 上 `connectedDebugAndroidTest` 会误报失败，用 `am instrument`）：
 * ```
 * ./gradlew :feature:terminal:assembleDebugAndroidTest
 * adb install -r -t feature/terminal/build/outputs/apk/androidTest/debug/terminal-debug-androidTest.apk
 * adb shell am instrument -w com.ywr.farport.feature.terminal.test/androidx.test.runner.AndroidJUnitRunner
 * ```
 */
@RunWith(AndroidJUnit4::class)
class TerminalRendererClipTest {

    private class Out : TerminalOutput() {
        override fun write(data: ByteArray, offset: Int, count: Int) {}
        override fun titleChanged(oldTitle: String?, newTitle: String?) {}
        override fun onCopyTextToClipboard(text: String?) {}
        override fun onPasteTextFromClipboard() {}
        override fun onBell() {}
        override fun onColorsChanged() {}
    }

    private val palette = TerminalPalette(
        foreground = 0xFF1C1B1A.toInt(),
        background = 0xFFF6F4F0.toInt(),
        cursor = 0xFF2A9D8F.toInt(),
        selection = 0xFF99C2FF.toInt(),
        ansi = IntArray(16) { 0xFF000000.toInt() or (0x30 + it * 0x0C shl 16) or (0xE0 - it * 0x0B shl 8) or (it * 0x0F) },
    )

    @Test fun font8sp() = allScrollPositions(textPx = 21f)

    @Test fun font13sp() = allScrollPositions(textPx = 34.125f)

    @Test fun font28sp() = allScrollPositions(textPx = 73.5f)

    @Test fun selectionOnTheHalfRowStaysInside() {
        val renderer = TerminalRenderer(Typeface.MONOSPACE, 73.5f)
        val ch = renderer.cellHeight
        val emulator = filled(renderer, KEYBOARD_HIDDEN)
        // 卷半行：最上面露出半行，选区正好盖住它（选区是整行高的色块，越界最显眼）
        val scrollPx = 4 * ch + floor(ch / 2)
        val top = floor(-scrollPx / ch).toInt()
        val pixels = render(renderer, emulator, KEYBOARD_HIDDEN, scrollPx, Selection(0, top, emulator.columns - 1, top))
        assertNothingOutside(pixels, KEYBOARD_HIDDEN, "选区")
        val textW = (emulator.columns * renderer.cellWidth).toInt()
        assertRowColor(pixels, y = 0, textW, palette.selection, "内容区第一条像素行应是选中的那半行")
    }

    /**
     * 裁剪不改内容区里的任何像素：同一帧画在「正好等于内容区的位图」上（越界部分本来就落不到位图上，等于没有这次裁剪）
     * 和画在带一圈边距的位图上，内容区里逐像素相同——半行、行尾、光标都没有被多裁掉一个像素。
     */
    @Test fun clipChangesNoPixelInsideTheContentArea() {
        for (textPx in floatArrayOf(21f, 34.125f, 73.5f)) {
            val renderer = TerminalRenderer(Typeface.MONOSPACE, textPx)
            val ch = renderer.cellHeight
            val emulator = filled(renderer, KEYBOARD_SHOWN)
            for (scrollPx in floatArrayOf(0f, floor(ch / 2), 3 * ch + floor(ch / 3), 10.4f * ch)) {
                val exact = render(renderer, emulator, KEYBOARD_SHOWN, scrollPx, null, marginX = 0, marginY = 0)
                val padded = render(renderer, emulator, KEYBOARD_SHOWN, scrollPx, null)
                val bw = WIDTH + 2 * MARGIN_X
                for (y in 0 until KEYBOARD_SHOWN) for (x in 0 until WIDTH) {
                    val a = exact[y * WIDTH + x]
                    val b = padded[(y + MARGIN_Y) * bw + x + MARGIN_X]
                    if (a != b) fail("内容区里 ($x, $y) 不一样：#${Integer.toHexString(a)} / #${Integer.toHexString(b)}，textPx=$textPx scrollPx=$scrollPx")
                }
            }
        }
    }

    private fun allScrollPositions(textPx: Float) {
        val renderer = TerminalRenderer(Typeface.MONOSPACE, textPx)
        val ch = renderer.cellHeight
        for (height in intArrayOf(KEYBOARD_HIDDEN, KEYBOARD_SHOWN)) {
            val emulator = filled(renderer, height)
            val max = emulator.screen.activeTranscriptRows * ch
            assertTrue("scrollback 不够：$max", max > 30 * ch)
            val scrolls = floatArrayOf(
                0f, 1f, floor(ch / 2), ch - 1, 3 * ch, 3 * ch + floor(ch / 3), 10.4f * ch, max - floor(ch / 2), max,
            )
            for (scrollPx in scrolls) {
                val what = "textPx=$textPx cellHeight=$ch height=$height scrollPx=$scrollPx"
                val pixels = render(renderer, emulator, height, scrollPx, null)
                assertNothingOutside(pixels, height, what)
                assertEveryPixelRowShowsItsRow(pixels, renderer, emulator, height, scrollPx, what)
            }
        }
    }

    /** 屏幕 + scrollback 填满：每行开头几个字、后面空格铺到行尾，底色逐行轮换。行列数的算法与 TerminalView 一致。 */
    private fun filled(renderer: TerminalRenderer, height: Int): TerminalEmulator {
        val cols = (WIDTH / renderer.cellWidth).toInt()
        val rows = (height / renderer.cellHeight).toInt()
        val emulator = TerminalEmulator(Out(), cols, rows, 0, 0, 1000, null)
        val sb = StringBuilder()
        for (n in 1..LINES) {
            sb.append("\u001b[4").append(1 + n % 6).append('m')
            sb.append("L$n-XX".padEnd(cols, ' '))
            sb.append("\u001b[0m\r\n")
        }
        val bytes = sb.toString().toByteArray(Charsets.UTF_8)
        emulator.append(bytes, bytes.size)
        return emulator
    }

    /** 画一帧，返回整张位图的像素（含内容区外的一圈；边距给 0 就是位图正好等于内容区）。 */
    private fun render(
        renderer: TerminalRenderer, emulator: TerminalEmulator, height: Int, scrollPx: Float, selection: Selection?,
        marginX: Int = MARGIN_X, marginY: Int = MARGIN_Y,
    ): IntArray {
        val bw = WIDTH + 2 * marginX
        val bh = height + 2 * marginY
        val bitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(SENTINEL)
        val canvas = Canvas(bitmap)
        canvas.translate(marginX.toFloat(), marginY.toFloat())
        val saves = canvas.saveCount
        renderer.draw(canvas, emulator, palette, scrollPx, WIDTH, height, selection, showCursor = false)
        assertEquals("draw 之后画布的 save 层数要还原（裁剪不能漏给后面画的东西）", saves, canvas.saveCount)
        val pixels = IntArray(bw * bh)
        bitmap.getPixels(pixels, 0, bw, 0, 0, bw, bh)
        bitmap.recycle()
        return pixels
    }

    private fun assertNothingOutside(pixels: IntArray, height: Int, what: String) {
        val bw = WIDTH + 2 * MARGIN_X
        var touched = 0
        var first = ""
        for (i in pixels.indices) {
            val x = i % bw - MARGIN_X
            val y = i / bw - MARGIN_Y
            val inside = x in 0 until WIDTH && y in 0 until height
            if (inside) {
                if (pixels[i] == SENTINEL) fail("内容区里 ($x, $y) 没画到（裁多了）：$what")
            } else if (pixels[i] != SENTINEL) {
                if (touched++ == 0) first = "($x, $y)"
            }
        }
        if (touched > 0) fail("内容区外被画了 $touched 个像素，第一个在 $first（坐标相对内容区左上角）：$what")
    }

    /** 内容区里每条像素行的底色 = 卷到这里时落在这条像素行上的那一行文字的底色。 */
    private fun assertEveryPixelRowShowsItsRow(
        pixels: IntArray, renderer: TerminalRenderer, emulator: TerminalEmulator, height: Int, scrollPx: Float, what: String,
    ) {
        val ch = renderer.cellHeight
        val textW = (emulator.columns * renderer.cellWidth).toInt()
        val topRow = floor(-scrollPx / ch).toInt()
        if (scrollPx % ch != 0f) {
            // 非整行：最上面那一行的顶在内容区上方，露在内容区里的只有它的下半截
            val visible = topRow * ch + scrollPx + ch
            assertTrue("首行应只露出一部分：露出 $visible / $ch：$what", visible > 0f && visible < ch)
        }
        for (y in 0 until height) {
            val rel = (y - scrollPx) / ch
            val row = floor(rel).toInt()
            // 行与行交界的那条像素行（卷动量带小数时）可能归上也可能归下，不查
            val frac = (rel - row) * ch
            if (frac < 1f || frac > ch - 1f) continue
            val expected = if (row > emulator.rows - 1) palette.background else rowBackground(emulator, row)
            assertRowColor(pixels, y, textW, expected, "像素行 y=$y 应显示外部行 $row（首行 $topRow）：$what")
        }
    }

    private fun rowBackground(emulator: TerminalEmulator, row: Int): Int {
        val index = TextStyle.decodeBackColor(emulator.screen.getStyleAt(row, 0))
        return if (index in 0..15) palette.ansi[index] else palette.background
    }

    /** 像素行 y 上 [0, textW) 里过半是 color（字只占行首一小段）。 */
    private fun assertRowColor(pixels: IntArray, y: Int, textW: Int, color: Int, what: String) {
        val bw = WIDTH + 2 * MARGIN_X
        val base = (y + MARGIN_Y) * bw + MARGIN_X
        var hit = 0
        for (x in 0 until textW) if (pixels[base + x] == color) hit++
        assertTrue("$what —— 只有 $hit / $textW 个像素是 #${Integer.toHexString(color)}", hit * 2 > textW)
    }

    private companion object {
        const val SENTINEL = 0xFFFF00FF.toInt()
        const val WIDTH = 540
        /** 1080×2400@420dpi 靶机上终端内容区的实测高度：软键盘收起 / 弹出（都不是 25 / 40 / 87 px 行高的整数倍）。 */
        const val KEYBOARD_HIDDEN = 1939
        const val KEYBOARD_SHOWN = 1269
        const val MARGIN_X = 24
        /** 上下各留出比最大行高（28 sp ≈ 87 px）还多的一圈，整行越界也落在位图里。 */
        const val MARGIN_Y = 120
        const val LINES = 300
    }
}
