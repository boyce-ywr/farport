package com.ywr.farport.feature.terminal

import androidx.compose.ui.unit.IntOffset
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.WcWidth
import com.ywr.farport.core.session.SessionState
import com.ywr.farport.core.session.ShellOutput
import com.ywr.farport.core.session.ShellSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * 终端的选择态：选区模型（长按选词、拖手柄、接着拖、跟着内容走、全选）、复制出去的文字与高亮一致、
 * 手柄与浮层的摆放、贴边自动滚动、粘贴不回车、退出选择态的边界。
 *
 * 模型全是纯函数（[TerminalSelection.kt]），这里拿真的 [TerminalEmulator] 喂内容，不碰界面。
 * 手势与画面在靶机上验（PR 里的截图）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SelectionTest {

    private class Out : TerminalOutput() {
        override fun write(data: ByteArray, offset: Int, count: Int) {}
        override fun titleChanged(oldTitle: String?, newTitle: String?) {}
        override fun onCopyTextToClipboard(text: String?) {}
        override fun onPasteTextFromClipboard() {}
        override fun onBell() {}
        override fun onColorsChanged() {}
    }

    private fun emu(cols: Int = 20, rows: Int = 5, transcript: Int = 1000) =
        TerminalEmulator(Out(), cols, rows, 0, 0, transcript, null)

    private fun TerminalEmulator.feed(s: String): TerminalEmulator {
        val b = s.toByteArray(Charsets.UTF_8)
        append(b, b.size)
        return this
    }

    private fun l(i: Int) = "L" + "$i".padStart(2, '0')

    /** 30 行 `L01`…`L30`：5 行的屏上是 L27…L30 加一行空的（光标所在），前 26 行在 scrollback 里（行号 −26…−1）。 */
    private fun thirtyLines() = emu().apply { for (i in 1..30) feed(l(i) + "\r\n") }

    private fun TerminalEmulator.text(sel: Selection) = screen.getSelectedText(sel.startCol, sel.startRow, sel.endCol, sel.endRow)

    private fun TerminalEmulator.word(col: Int, row: Int) = screen.wordAt(col, row, columns, rows)

    private fun TerminalEmulator.fit(sel: Selection) = screen.fit(sel, columns, rows)

    /**
     * 画面上高亮的字，按渲染层的规则拼出来（[TerminalRenderer] 逐字走，一个字的第一格在选区里就整字高亮）：
     * 行尾的空白不算，硬换行处接 `\n`，折行处直接接上。
     */
    private fun TerminalEmulator.highlighted(sel: Selection): String {
        val sb = StringBuilder()
        for (row in sel.startRow..sel.endRow) {
            val line = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row))
            val text = line.mText
            val used = line.spaceUsed
            val part = StringBuilder()
            var col = 0
            var i = 0
            while (col < columns && i < used) {
                val start = i
                val cp = Character.codePointAt(text, i)
                i += Character.charCount(cp)
                while (i < used && WcWidth.width(text, i) <= 0) i += if (Character.isHighSurrogate(text[i])) 2 else 1
                if (sel.contains(col, row)) part.append(text, start, i - start)
                col += WcWidth.width(cp).coerceAtLeast(1)
            }
            val wrapped = screen.getLineWrap(row)
            sb.append(if (wrapped) part else part.trimEnd())
            if (!wrapped && row < sel.endRow) sb.append('\n')
        }
        return sb.toString()
    }

    // ── 选区怎么来：长按选词 ──

    @Test fun `长按落在词上选中整个词，落在空白上只选那一格`() {
        val e = emu().feed("ls  /sdcard/a.txt x\r\n")
        assertEquals(Selection(0, 0, 1, 0), e.word(1, 0))
        assertEquals("/sdcard/a.txt", e.text(e.word(9, 0)))
        assertEquals("词的第一格", Selection(4, 0, 16, 0), e.word(4, 0))
        assertEquals("词的最后一格", Selection(4, 0, 16, 0), e.word(16, 0))
        assertEquals("行尾的单个字", Selection(18, 0, 18, 0), e.word(18, 0))
        assertEquals("空白", Selection(2, 0, 2, 0), e.word(2, 0))
        assertEquals("行尾后面的空地方", Selection(19, 0, 19, 0), e.word(19, 0))
        assertEquals("空行", Selection(7, 3, 7, 3), e.word(7, 3))
    }

    @Test fun `折行的长路径是同一个词，硬换行的上下两行不是`() {
        // 20 列：46 个字的路径折成 3 行（14 + 20 + 12）
        val path = "/data/app/com.ywr.farport/files/home/notes.txt"
        val e = emu(rows = 8).feed("cat $path ok\r\n").feed("AAAAAAAAAAAAAAAAAAAA\r\nBBBB\r\n")
        val w = e.word(3, 1)
        assertEquals(Selection(4, 0, 9, 2), w)
        assertEquals("跨了三行、中间没有换行", path, e.text(w))
        assertEquals("从第一行、最后一行点进去是同一个词", w, e.word(5, 0))
        assertEquals(w, e.word(0, 2))
        // 第 3 行正好 20 个 A 写满，后面是硬换行：不接到下一行的 BBBB
        assertEquals(Selection(0, 3, 19, 3), e.word(19, 3))
        assertEquals(Selection(0, 4, 3, 4), e.word(0, 4))
    }

    @Test fun `折行的词最多往两边各接 20 行`() {
        val e = emu(cols = 10, rows = 60).feed("x".repeat(10 * 50))
        val w = e.word(5, 25)
        assertEquals(Selection(0, 25 - WORD_MAX_ROWS, 9, 25 + WORD_MAX_ROWS), w)
    }

    // ── 选区怎么变：拖手柄 ──

    @Test fun `拖右手柄扩展与收缩，可以跨行`() {
        val sel = Selection(4, 1, 8, 1)
        assertEquals(Selection(4, 1, 15, 1), sel.withEnd(SelectionEnd.End, 15, 1))
        assertEquals(Selection(4, 1, 5, 1), sel.withEnd(SelectionEnd.End, 5, 1))
        assertEquals("往下拖到别的行", Selection(4, 1, 2, 3), sel.withEnd(SelectionEnd.End, 2, 3))
        assertEquals("多行的再收回一行", Selection(4, 1, 6, 1), Selection(4, 1, 2, 3).withEnd(SelectionEnd.End, 6, 1))
    }

    @Test fun `拖左手柄扩展与收缩，可以跨行`() {
        val sel = Selection(4, 1, 8, 1)
        assertEquals(Selection(0, 1, 8, 1), sel.withEnd(SelectionEnd.Start, 0, 1))
        assertEquals(Selection(7, 1, 8, 1), sel.withEnd(SelectionEnd.Start, 7, 1))
        assertEquals("往上拖到别的行", Selection(12, -3, 8, 1), sel.withEnd(SelectionEnd.Start, 12, -3))
    }

    @Test fun `拖左手柄不超过右端，拖右手柄不超过左端：停在另一头那一格`() {
        val sel = Selection(4, 1, 8, 1)
        assertEquals("正好拖到右端", Selection(8, 1, 8, 1), sel.withEnd(SelectionEnd.Start, 8, 1))
        assertEquals("同一行拖过右端", Selection(8, 1, 8, 1), sel.withEnd(SelectionEnd.Start, 15, 1))
        assertEquals("拖到下面的行", Selection(8, 1, 8, 1), sel.withEnd(SelectionEnd.Start, 0, 3))
        assertEquals("正好拖到左端", Selection(4, 1, 4, 1), sel.withEnd(SelectionEnd.End, 4, 1))
        assertEquals("同一行拖过左端", Selection(4, 1, 4, 1), sel.withEnd(SelectionEnd.End, 0, 1))
        assertEquals("拖到上面的行", Selection(4, 1, 4, 1), sel.withEnd(SelectionEnd.End, 19, -2))
        // 多行选区：右端在第 3 行第 2 列，左手柄拖到第 3 行第 5 列（列号比起点大、但已经过了右端）
        assertEquals(Selection(2, 3, 2, 3), Selection(4, 1, 2, 3).withEnd(SelectionEnd.Start, 5, 3))
        // 拖过头之后往回拖，选区还能再张开（另一头一直没动）
        assertEquals(Selection(6, 1, 8, 1), sel.withEnd(SelectionEnd.Start, 15, 1).withEnd(SelectionEnd.Start, 6, 1))
    }

    @Test fun `触摸点换成格子：拖到行首、行尾外面停在第一列、最后一列，上下出了缓冲区停在首行、末行`() {
        val cw = 12f
        val ch = 30f
        assertEquals(0, cellCol(0f, cw, 80))
        assertEquals(0, cellCol(11.9f, cw, 80))
        assertEquals(1, cellCol(12f, cw, 80))
        assertEquals("行首外面", 0, cellCol(-40f, cw, 80))
        assertEquals("最后一列", 79, cellCol(79 * cw + 1, cw, 80))
        assertEquals("行尾外面（内容区比 80 列宽出来的零头、或者拖出了屏幕）", 79, cellCol(5000f, cw, 80))

        assertEquals(0, cellRow(0f, 0f, ch, -100, 23))
        assertEquals(2, cellRow(89f, 0f, ch, -100, 23))
        assertEquals("往回卷了 3 行半：内容区顶上是第 −4 行的下半截", -4, cellRow(0f, 105f, ch, -100, 23))
        assertEquals(-3, cellRow(15f, 105f, ch, -100, 23))
        assertEquals("拖到内容区上面去：最多到最老的一行", -100, cellRow(-99999f, 0f, ch, -100, 23))
        assertEquals("拖到内容区下面去：最多到屏幕最后一行", 23, cellRow(99999f, 0f, ch, -100, 23))
    }

    @Test fun `手柄挂在选区外侧：手指到了屏幕边，起点手柄够得着第一列、终点手柄够得着最后一列`() {
        // 41 列 × 26 px = 1066，内容区宽 1070；手柄半径 26，抓在圆心上：手指比它指的格子中心偏出去 26 + 13 = 39 px
        val cw = 26f
        val width = 1070
        val margin = 13f
        fun col(x: Float, dx: Float) = cellCol(pointedX(x, dx, width, margin), cw, 41)

        // 起点手柄往左挂（dx < 0）。离边远的时候就是减掉偏移
        assertEquals(500f + 39f, pointedX(500f, -39f, width, margin), 0f)
        assertEquals("照原样算，手指贴到最左边也只指到第 1 列", 1, cellCol(0f + 39f, cw, 41))
        assertEquals("手指到边：第一列", 0, col(0f, -39f))
        assertEquals("离边还有 13 px 就已经是第一列", 0, col(13f, -39f))
        assertEquals(0, col(17f, -39f))
        assertEquals(1, col(22f, -39f))
        assertEquals("接上的地方不跳", 78f, pointedX(39f, -39f, width, margin), 0.001f)
        // 一路往左拖，指到的列只减不增、一列都不跳过
        var last = 41
        var x = 300f
        while (x >= 0f) {
            val c = col(x, -39f)
            assertTrue("x=$x: $last → $c", c == last || c == last - 1 || last == 41)
            last = c
            x -= 1f
        }
        assertEquals(0, last)

        // 终点手柄往右挂（dx > 0）
        assertEquals(500f - 39f, pointedX(500f, 39f, width, margin), 0f)
        assertEquals("照原样算，手指贴到最右边只指到第 39 列", 39, cellCol(width - 39f, cw, 41))
        assertEquals("手指到边：最后一列", 40, col(width.toFloat(), 39f))
        assertEquals(40, col(width - 13f, 39f))
        assertEquals("接上的地方不跳", width - 78f, pointedX(width - 39f, 39f, width, margin), 0.001f)
        last = -1
        x = 700f
        while (x <= width) {
            val c = col(x, 39f)
            assertTrue("x=$x: $last → $c", c == last || c == last + 1 || last == -1)
            last = c
            x += 1f
        }
        assertEquals(40, last)

        // 长按后接着拖没有偏移（手指就在字上）；抓在手柄尖上偏移很小：原样
        assertEquals(5f, pointedX(5f, 0f, width, margin), 0f)
        assertEquals(5f + 10f, pointedX(5f, -10f, width, margin), 0f)
        // 贴边翻到里面的手柄（第一列的起点往右挂）：往里拖不受影响
        assertEquals(3, col(39f + 3.5f * cw, 39f))
    }

    @Test fun `长按选词后接着拖：词一直留在选区里，往哪边拖就往哪边长`() {
        val word = Selection(4, 1, 8, 1)
        assertEquals("还在词里", word, word.extendedTo(6, 1))
        assertEquals("往右", Selection(4, 1, 15, 1), word.extendedTo(15, 1))
        assertEquals("往下", Selection(4, 1, 0, 2), word.extendedTo(0, 2))
        assertEquals("往左", Selection(1, 1, 8, 1), word.extendedTo(1, 1))
        assertEquals("往上", Selection(19, 0, 8, 1), word.extendedTo(19, 0))
        assertEquals("先往右再拖回词的左边：右边收回去，词还在", Selection(2, 1, 8, 1), word.extendedTo(2, 1))
    }

    // ── 复制出去的文字 ──

    @Test fun `按行列取值：首行从起点列起、末行到终点列止、中间整行，换行保留`() {
        val e = emu().feed("alpha beta\r\ngamma\r\ndelta epsilon\r\n")
        assertEquals("beta", e.text(Selection(6, 0, 9, 0)))
        assertEquals("单个字", "g", e.text(Selection(0, 1, 0, 1)))
        assertEquals("beta\ngamma\ndelta", e.text(Selection(6, 0, 4, 2)))
        assertEquals("末行只取到第 2 列", "ha beta\ngamma\ndel", e.text(Selection(3, 0, 2, 2)))
        assertEquals("行尾的空白不带出去，空行还是一行", "gamma\ndelta epsilon\n", e.text(Selection(0, 1, 19, 3)))
    }

    @Test fun `折行处不加换行，硬换行处保留`() {
        val e = emu(cols = 10).feed("0123456789abcdef\r\nnext\r\n")
        assertEquals("自动折到第二行的是同一行字", "0123456789abcdef\nnext", e.text(Selection(0, 0, 3, 2)))
        assertEquals("789abc", e.text(Selection(7, 0, 2, 1)))
    }

    @Test fun `复制内容与高亮一致：单行、跨行、折行、scrollback`() {
        val e = emu(cols = 10).feed("0123456789abcdef\r\nnext one\r\n\r\nlast\r\n")
        val t = thirtyLines()
        for ((emulator, sel) in listOf(
            e to Selection(2, 0, 5, 0),
            e to Selection(7, 0, 2, 1),
            e to Selection(0, 0, 9, 3),
            e to Selection(5, 2, 3, 3),
            e to Selection(3, 1, 7, 2),
            t to Selection(1, -26, 1, 3),
            t to Selection(0, -3, 2, 0),
        )) {
            assertEquals("选区 $sel", emulator.highlighted(sel), emulator.text(sel))
        }
    }

    @Test fun `中文占两格：两端对齐到整字之后，复制内容与高亮一致`() {
        // 列：a0 b1 中2-3 文4-5 c6 d7
        val e = emu().feed("ab中文cd\r\n")
        // 起点落在「中」的后半格、终点落在「文」的前半格：不对齐的话高亮是「文」、复制出去的是「中」
        val raw = Selection(3, 0, 4, 0)
        assertEquals("文", e.highlighted(raw))
        assertEquals("中", e.text(raw))

        val fitted = e.fit(raw)
        assertEquals(Selection(2, 0, 5, 0), fitted)
        assertEquals("中文", e.text(fitted!!))
        assertEquals("中文", e.highlighted(fitted))

        // 每一种落点都一致
        for (a in 0..9) for (b in a..9) {
            val sel = e.fit(Selection(a, 0, b, 0))!!
            assertEquals("选区 $a..$b → $sel", e.highlighted(sel), e.text(sel))
        }
        assertEquals("长按在后半格上也选中整个词", Selection(0, 0, 7, 0), e.word(3, 0))
        assertEquals("已经对齐的原样返回", Selection(0, 0, 1, 0), e.fit(Selection(0, 0, 1, 0)))
    }

    // ── 选区跟着内容走 ──

    @Test fun `新输出把屏幕顶上去：选区跟着走，选中的还是那些字`() {
        val e = thirtyLines()
        val sel = e.word(0, 1)
        assertEquals("L28", e.text(sel))
        e.clearScrollCounter()
        e.feed("more\r\nand more\r\n")
        val moved = sel.shifted(-e.scrollCounter, -e.screen.activeTranscriptRows, e.rows - 1, e.columns)
        assertEquals(Selection(0, -1, 2, -1), moved)
        assertEquals("L28", e.text(moved!!))
    }

    @Test fun `软键盘弹出、收起（只有行数变）：选区跟着内容上下挪`() {
        val e = thirtyLines()
        val sel = e.word(0, 1)
        fun resize(rows: Int): Selection? {
            val before = e.cursorRow
            e.resize(e.columns, rows, 10, 20)
            return sel.resized(false, e.cursorRow - before, -e.screen.activeTranscriptRows, e.rows - 1, e.columns)
        }
        val shrunk = resize(3)
        assertEquals("屏幕矮了 2 行，内容往上挪 2 行", Selection(0, -1, 2, -1), shrunk)
        assertEquals("L28", e.text(shrunk!!))
        val before = e.cursorRow
        e.resize(e.columns, 5, 10, 20)
        val back = shrunk.resized(false, e.cursorRow - before, -e.screen.activeTranscriptRows, e.rows - 1, e.columns)
        assertEquals(sel, back)
        assertEquals("L28", e.text(back!!))
    }

    // ── 全选 ──

    @Test fun `全选是整段 scrollback 加当前屏，末尾的空行不算`() {
        val e = thirtyLines()
        val all = e.screen.selectAll(e.columns, e.rows)
        assertEquals(Selection(0, -26, 19, 3), all)
        assertEquals((1..30).joinToString("\n") { l(it) }, e.text(all))
    }

    @Test fun `备用屏里全选只有这一屏`() {
        val e = thirtyLines().feed("\u001b[?1049h\u001b[Hvim line 1\r\nvim line 2")
        val all = e.screen.selectAll(e.columns, e.rows)
        assertEquals(Selection(0, 0, 19, 1), all)
        assertEquals("vim line 1\nvim line 2", e.text(all))
    }

    @Test fun `空屏全选是第一行，不会算出反着的选区`() {
        val e = emu()
        assertEquals(Selection(0, 0, 19, 0), e.screen.selectAll(e.columns, e.rows))
    }

    // ── 退出选择态的边界 ──

    @Test fun `被挤出 scrollback 的部分截掉，整个出去了就退出选择态`() {
        // 最老的一行是 −26
        val sel = Selection(5, -20, 7, -18)
        assertEquals("还在里面：原样挪", Selection(5, -25, 7, -23), sel.shifted(-5, -26, 4, 20))
        assertEquals("起点出去了：从最老一行的行首起", Selection(0, -26, 7, -25), sel.shifted(-7, -26, 4, 20))
        assertEquals("只剩最后一行", Selection(0, -26, 7, -26), sel.shifted(-8, -26, 4, 20))
        assertNull("整个出去了", sel.shifted(-9, -26, 4, 20))
        assertEquals("没动、也没出界：还是同一个对象", sel, sel.shifted(0, -26, 4, 20))
    }

    @Test fun `scrollback 被清掉（clear）之后，原来选在 scrollback 里的选区退出`() {
        val e = thirtyLines()
        val sel = e.fit(Selection(0, -10, 2, -8))
        assertNotNull(sel)
        e.feed("\u001b[3J")
        assertEquals(0, e.screen.activeTranscriptRows)
        assertNull(e.fit(sel!!))
        assertEquals("跨到屏幕上的只留屏幕上那一段", Selection(0, 0, 2, 1), e.fit(Selection(1, -10, 2, 1)))
    }

    @Test fun `列数变了（转屏、调字号）退出选择态；只有行数变不退出`() {
        val sel = Selection(4, 1, 8, 1)
        assertNull(sel.resized(true, 0, -26, 4, 30))
        assertEquals(sel, sel.resized(false, 0, -26, 4, 20))
        assertEquals(Selection(4, -1, 8, -1), sel.resized(false, -2, -28, 2, 20))
    }

    @Test fun `粘贴、键盘输入会回调 onUserInput（界面在这里滚回底部、退出选择态）`() {
        val sink = Sink()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val input = TerminalInput(TerminalController(sink))
            var exits = 0
            input.onUserInput = { exits++ }
            input.paste("ls")
            input.commitText("a")
            assertEquals(2, exits)
            input.paste("\n")
            assertEquals("什么都没粘进去：不算输入", 2, exits)
        } finally {
            Dispatchers.resetMain()
        }
    }

    // ── 粘贴不回车 ──

    private class Sink : ShellSession {
        val out = ByteArrayOutputStream()
        override val displayName = "t"
        override val state = MutableStateFlow<SessionState>(SessionState.Connected)
        override val latencyMs = MutableStateFlow<Int?>(null)
        override fun connect(columns: Int, rows: Int, output: ShellOutput) {}
        override fun write(data: ByteArray, offset: Int, length: Int) { out.write(data, offset, length) }
        override fun resize(columns: Int, rows: Int) {}
        override fun close() {}
        fun take(): String = out.toString(Charsets.UTF_8).also { out.reset() }
    }

    @Test fun `粘贴只把字放到光标处，不替用户按回车`() {
        val sink = Sink()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val controller = TerminalController(sink)
            val input = TerminalInput(controller)
            input.paste("ls -la"); assertEquals("ls -la", sink.take())
            input.paste("rm -rf build\n"); assertEquals("末尾的换行不发", "rm -rf build", sink.take())
            input.paste("echo hi\r\n\n\n"); assertEquals("echo hi", sink.take())
            input.paste("a\nb\r\nc\n"); assertEquals("中间的换行照旧（多行内容），只去掉末尾的", "a\rb\rc", sink.take())
            input.paste("  indented  "); assertEquals("空格不动", "  indented  ", sink.take())
            input.paste("\n"); assertEquals("", sink.take())
            input.paste(""); assertEquals("", sink.take())

            // 程序开了括号粘贴（bash / zsh / vim）：包在 200~ / 201~ 里，里面同样没有末尾的回车
            controller.feedLocal("\u001b[?2004h")
            input.paste("make test\n"); assertEquals("\u001b[200~make test\u001b[201~", sink.take())
        } finally {
            Dispatchers.resetMain()
        }
    }

    // ── 手柄 ──

    // 40 列 × 20 行，格子 20 × 40 px，内容区 800 × 820（底下有 20 px 放不下一行的零头），手柄半径 26 px
    private val cw = 20f
    private val ch = 40f
    private val w = 800
    private val h = 820
    private val r = 26f

    private fun handle(sel: Selection, end: SelectionEnd, scrollPx: Float = 0f, height: Int = h) =
        selectionHandle(sel, end, scrollPx, cw, ch, w, height, r)

    @Test fun `手柄挂在行的下面：起点的往左下，终点的往右下，尖顶在选区边界上`() {
        val sel = Selection(10, 3, 14, 5)
        val a = handle(sel, SelectionEnd.Start)!!
        assertEquals("尖在起点那一格的左边界", 200f, a.tipX, 0f)
        assertEquals("起点行的下沿", 160f, a.tipY, 0f)
        assertEquals(200f - r, a.cx, 0f)
        assertEquals(160f + r, a.cy, 0f)
        val b = handle(sel, SelectionEnd.End)!!
        assertEquals("尖在终点那一格的右边界", 300f, b.tipX, 0f)
        assertEquals("终点行的下沿", 240f, b.tipY, 0f)
        assertEquals(300f + r, b.cx, 0f)
        assertEquals(240f + r, b.cy, 0f)
    }

    @Test fun `贴着左右边往里翻，最后一两行下面放不下就翻到行的上面：手柄整个留在内容区里`() {
        val a = handle(Selection(0, 3, 39, 3), SelectionEnd.Start)!!
        assertEquals("第一列的起点：往右翻", r, a.cx, 0f)
        val b = handle(Selection(0, 3, 39, 3), SelectionEnd.End)!!
        assertEquals("最后一列的终点：往左翻", 800f - r, b.cx, 0f)

        // 最后一行（第 19 行，下沿 800）：下面只剩 20 px，放不下 52 px 的手柄
        val last = Selection(5, 19, 9, 19)
        val c = handle(last, SelectionEnd.Start)!!
        assertEquals("尖顶在行的上沿", 760f, c.tipY, 0f)
        assertEquals(760f - r, c.cy, 0f)
        // 倒数第二行（下沿 760）：760 + 52 ≤ 820，还放得下
        assertEquals(760f + r, handle(Selection(5, 18, 9, 18), SelectionEnd.End)!!.cy, 0f)

        // 软键盘弹出，内容区只剩 420 px（10 行多一点）：第 9 行成了最后一行，同样翻上去
        val kb = handle(Selection(5, 9, 9, 9), SelectionEnd.End, height = 420)!!
        assertEquals(360f - r, kb.cy, 0f)

        // 任何位置的手柄都整个在内容区里（不会画到键盘 / 快捷键条上、也不会画到屏幕外）
        for (height in intArrayOf(820, 420)) for (row in 0 until height / 40) for (col in intArrayOf(0, 1, 2, 20, 37, 38, 39)) {
            for (end in SelectionEnd.entries) {
                val g = handle(Selection(col, row, col, row), end, height = height)!!
                val what = "h=$height row=$row col=$col $end"
                assertTrue(what, g.cx - r >= 0f && g.cx + r <= w)
                // 第 0 行的手柄不会往上翻（下面放得下）
                assertTrue(what, g.cy - r >= 0f && g.cy + r <= height)
            }
        }
    }

    @Test fun `那一头卷到内容区外面：不画手柄；卷回来再出现`() {
        val sel = Selection(3, -30, 8, 2)
        assertNull("起点在 scrollback 里，没卷回去", handle(sel, SelectionEnd.Start))
        assertNotNull(handle(sel, SelectionEnd.End))
        // 往回卷 30 行：起点行回到内容区顶上，终点行（第 2 行）卷到了下面
        val a = handle(sel, SelectionEnd.Start, scrollPx = 30 * ch)
        assertEquals(40f + r, a!!.cy, 0f)
        assertNull(handle(sel, SelectionEnd.End, scrollPx = 30 * ch))
        // 行只露出一条边也算在内容区里
        assertNotNull(handle(sel, SelectionEnd.Start, scrollPx = 29 * ch + 1))
        assertNull(handle(sel, SelectionEnd.Start, scrollPx = 29 * ch))
    }

    @Test fun `手柄的热区比画出来的大（边长 126 px = 48dp）；两个都按得到取近的`() {
        val touch = 126f
        val sel = Selection(10, 3, 30, 3)
        val a = handle(sel, SelectionEnd.Start)
        val b = handle(sel, SelectionEnd.End)
        fun hit(x: Float, y: Float) = handleHit(a, b, x, y, touch)
        assertEquals(SelectionEnd.Start, hit(174f, 186f))
        assertEquals("画出来的圆外面、热区里面", SelectionEnd.Start, hit(174f - 60, 186f + 60))
        assertEquals(SelectionEnd.End, hit(646f, 186f))
        assertEquals(SelectionEnd.End, hit(646f + 63, 186f - 63))
        assertNull("热区外面", hit(646f + 64, 186f))
        assertNull(hit(400f, 186f))
        assertNull("终端别的地方", hit(400f, 600f))

        // 只选了一格：两个手柄挨着，热区重叠，按哪边算哪边
        val one = Selection(20, 3, 20, 3)
        val c = handle(one, SelectionEnd.Start)
        val d = handle(one, SelectionEnd.End)
        assertEquals(SelectionEnd.Start, handleHit(c, d, 380f, 190f, touch))
        assertEquals(SelectionEnd.End, handleHit(c, d, 440f, 190f, touch))
        assertNull("没有手柄（都卷出去了）", handleHit(null, null, 100f, 100f, touch))
        assertEquals(SelectionEnd.End, handleHit(null, d, 440f, 190f, touch))
    }

    // ── 浮层 ──

    private val barW = 560
    private val barH = 126
    private val gap = 21f

    private fun bar(sel: Selection, scrollPx: Float = 0f, height: Int = h) =
        toolbarPosition(sel, scrollPx, cw, ch, w, height, barW, barH, gap, r)

    @Test fun `浮层贴在选区上方，水平对着选区中点`() {
        val at = bar(Selection(15, 10, 24, 10))
        // 选区上沿 400，中点 x = 400
        assertEquals(IntOffset(400 - barW / 2, 400 - 21 - barH), at)
    }

    @Test fun `靠近顶边放不下：换到选区下方，让开挂在下面的手柄`() {
        val at = bar(Selection(15, 1, 24, 1))!!
        // 选区下沿 80，手柄 52，再空 21
        assertEquals(80 + 52 + 21, at.y)
        // 第 3 行上方有 120 px，还差一点（要 147）；第 4 行就放得下了
        assertEquals(160 + 52 + 21, bar(Selection(15, 3, 24, 3))!!.y)
        assertEquals(160 - 21 - barH, bar(Selection(15, 4, 24, 4))!!.y)
    }

    @Test fun `靠近左右边：钳在内容区里，不出屏幕`() {
        assertEquals(0, bar(Selection(0, 10, 1, 10))!!.x)
        assertEquals(w - barW, bar(Selection(38, 10, 39, 10))!!.x)
        assertEquals("跨行的选区对着内容区中线", (w - barW) / 2, bar(Selection(30, 8, 2, 10))!!.x)
        assertEquals("内容区比浮层还窄：贴左边", 0, toolbarPosition(Selection(5, 10, 9, 10), 0f, cw, ch, 400, h, barW, barH, gap, r)!!.x)
    }

    @Test fun `全选、选区占满整屏：压在内容区顶上`() {
        assertEquals(IntOffset((w - barW) / 2, 21), bar(Selection(0, -26, 39, 19)))
    }

    @Test fun `只有一行、手柄翻到了行的上面：浮层再往上让一个手柄`() {
        // 最后一行（上沿 760）：手柄占 708..760，浮层底边在 708 − 21
        assertEquals(760 - 52 - 21 - barH, bar(Selection(5, 19, 9, 19))!!.y)
    }

    @Test fun `软键盘弹出后内容区变矮：浮层和手柄都还在内容区里`() {
        // 内容区只剩 420 px；光标所在的最后一行（第 9 行）上选一个词
        val sel = Selection(5, 9, 9, 9)
        val at = bar(sel, height = 420)!!
        assertEquals(360 - 52 - 21 - barH, at.y)
        // 各种高度、各种位置：浮层整个在内容区里（内容区已经是键盘上方剩下的那一块）
        for (height in intArrayOf(820, 420, 300)) for (top in -30..19) for (span in intArrayOf(0, 1, 5, 40)) {
            for (scroll in floatArrayOf(0f, 13f, 400f, 1200f)) {
                val s = Selection(3, top, 20, top + span)
                val p = bar(s, scroll, height) ?: continue
                val what = "h=$height sel=$s scroll=$scroll → $p"
                assertTrue(what, p.x >= 0 && p.x + barW <= w)
                assertTrue(what, p.y >= 0 && p.y + barH <= height)
            }
        }
    }

    @Test fun `选区整个卷到内容区外面：浮层不显示`() {
        val sel = Selection(3, -30, 8, -28)
        assertNull(bar(sel))
        assertNotNull(bar(sel, scrollPx = 30 * ch))
        assertNull("卷过头，到了下面", bar(Selection(3, 2, 8, 2), scrollPx = 30 * ch))
    }

    // ── 贴边自动滚动 ──

    @Test fun `手指在中间不滚；贴上边往回卷、贴下边往新内容卷，越靠边越快`() {
        val zone = 80f
        fun step(y: Float, scrollPx: Float = 400f) = autoScrolled(scrollPx, 1000f, y, h, zone, ch, 0.1f) - scrollPx
        assertEquals(0f, step(400f), 0f)
        assertEquals("正好在边界带的边上", 0f, step(80f), 0f)
        assertEquals(0f, step(h - 80f), 0f)
        // 最快每秒 24 行 = 960 px，0.1 s 是 96 px
        assertEquals("贴到上边", 96f, step(0f), 0.01f)
        assertEquals("拖出了上边", 96f, step(-300f), 0.01f)
        assertEquals("边界带的一半深", 48f, step(40f), 0.01f)
        assertEquals("贴到下边", -96f, step(h.toFloat()), 0.01f)
        assertEquals("拖出了下边（到了键盘上）", -96f, step(h + 500f), 0.01f)
        assertEquals(-48f, step(h - 40f), 0.01f)
        // 卷到头就停
        assertEquals(0f, autoScrolled(30f, 1000f, h.toFloat(), h, zone, ch, 0.1f), 0f)
        assertEquals(1000f, autoScrolled(990f, 1000f, 0f, h, zone, ch, 0.1f), 0f)
        assertEquals("没有 scrollback（备用屏）：不滚", 0f, autoScrolled(0f, 0f, 0f, h, zone, ch, 0.1f), 0f)
    }

    @Test fun `跨屏自动滚动：右手柄按在下边不动，选区一直长到最后一行`() {
        val e = thirtyLines()
        val chPx = 10f
        val height = 50 // 5 行
        val top = -e.screen.activeTranscriptRows
        val max = e.screen.activeTranscriptRows * chPx
        var scrollPx = 20 * chPx // 往回卷了 20 行：内容区里是 L07…L11
        var sel = e.word(0, cellRow(5f, scrollPx, chPx, top, e.rows - 1))
        assertEquals("L07", e.text(sel))

        // 手指按着右手柄拖到内容区下沿，然后不动
        val y = 49f
        var frames = 0
        while (true) {
            val next = autoScrolled(scrollPx, max, y, height, 10f, chPx, 1 / 60f)
            assertTrue("只往新内容那边滚", next <= scrollPx)
            assertTrue("一帧最多 24 行 / 60", scrollPx - next <= 24 * chPx / 60 + 0.001f)
            val moved = next != scrollPx
            scrollPx = next
            sel = e.fit(sel.withEnd(SelectionEnd.End, 2, cellRow(y, scrollPx, chPx, top, e.rows - 1)))!!
            if (!moved) break
            frames++
        }
        assertEquals("滚到底了", 0f, scrollPx, 0f)
        assertEquals("终点到了屏幕最后一行", e.rows - 1, sel.endRow)
        assertEquals("起点没动", -20, sel.startRow)
        val lines = e.text(sel).lines()
        assertEquals("选了 24 行（L07…L30），内容区一屏只有 5 行", (7..30).map { l(it) }, lines.dropLast(1))
        assertTrue("20 行大约滚 1 秒：$frames 帧", frames in 50..70)
    }

    @Test fun `跨屏自动滚动：左手柄拖到上边外面，选区一直长到最老的一行`() {
        val e = thirtyLines()
        val chPx = 10f
        val height = 50
        val top = -e.screen.activeTranscriptRows
        val max = e.screen.activeTranscriptRows * chPx
        var scrollPx = 0f
        var sel = e.word(0, 3)
        assertEquals("L30", e.text(sel))
        val y = -15f
        while (true) {
            val next = autoScrolled(scrollPx, max, y, height, 10f, chPx, 1 / 60f)
            val moved = next != scrollPx
            scrollPx = next
            sel = e.fit(sel.withEnd(SelectionEnd.Start, 0, cellRow(y, scrollPx, chPx, top, e.rows - 1)))!!
            if (!moved) break
        }
        assertEquals("卷到最老的一行", max, scrollPx, 0f)
        assertEquals(Selection(0, -26, 2, 3), sel)
        assertEquals((1..30).joinToString("\n") { l(it) }, e.text(sel))
    }
}
