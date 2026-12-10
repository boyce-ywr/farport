package com.ywr.farport.feature.terminal

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import com.termux.terminal.TerminalBuffer
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TextStyle
import com.termux.terminal.WcWidth
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** 选区，坐标是「外部行号」（屏幕 0..rows-1，scrollback 为负）和列号，闭区间、已规范化（start ≤ end）。 */
data class Selection(val startCol: Int, val startRow: Int, val endCol: Int, val endRow: Int) {
    fun contains(col: Int, row: Int): Boolean {
        if (row < startRow || row > endRow) return false
        if (row == startRow && col < startCol) return false
        if (row == endRow && col > endCol) return false
        return true
    }

    companion object {
        fun of(aCol: Int, aRow: Int, bCol: Int, bRow: Int): Selection =
            if (aRow < bRow || (aRow == bRow && aCol <= bCol)) Selection(aCol, aRow, bCol, bRow)
            else Selection(bCol, bRow, aCol, aRow)
    }
}

/**
 * 一帧要画的首行（外部行号）：行 r 占 `[r * cellHeight + scrollPx, 再往下 cellHeight)`，取与内容区 `[0, height)` 有交集的最上一行。
 * 卷到非整行时它的顶在内容区上方（y < 0）——这半行要显示，所以照画，越界的部分由 [TerminalRenderer.draw] 的裁剪切掉。
 */
internal fun firstVisibleRow(scrollPx: Float, cellHeight: Float, transcriptRows: Int): Int =
    maxOf(floor(-scrollPx / cellHeight).toInt(), -transcriptRows)

/** 一帧要画的末行：与内容区有交集的最下一行（顶正好落在 `height` 上的那一行整行在内容区外，不算）。 */
internal fun lastVisibleRow(scrollPx: Float, height: Int, cellHeight: Float, rows: Int): Int =
    minOf(ceil((height - scrollPx) / cellHeight).toInt() - 1, rows - 1)

/**
 * 把 [TerminalEmulator] 的屏幕/scrollback 画到 Android [Canvas] 上。
 *
 * 每帧只遍历可见行；同一行里样式相同、字宽相同的连续单元格合并成一次 `drawText`，
 * 绘制路径上不分配对象（10 万行 scrollback 滚动时帧耗时只和屏幕大小有关）。
 */
class TerminalRenderer(typeface: Typeface, textSizePx: Float) {

    private val regular = Typeface.create(typeface, Typeface.NORMAL)
    private val bold = Typeface.create(typeface, Typeface.BOLD)

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.typeface = regular
        textSize = textSizePx
        isSubpixelText = true
    }
    private val fillPaint = Paint()

    val cellWidth: Float
    val cellHeight: Float
    private val baseline: Float

    init {
        cellWidth = textPaint.measureText("M")
        val fm = textPaint.fontMetrics
        cellHeight = ceil(fm.descent - fm.ascent)
        baseline = -fm.ascent
    }

    /**
     * 只画在内容区 `(0, 0)–(width, height)` 里：卷到非整行时首行的上半截、末行的下半截落在内容区外，
     * 这里裁掉（调用方的 Compose 节点默认不裁剪，不裁的话上半截会盖到终端上方的状态条上）；内容区里的那半行照常显示。
     *
     * @param scrollPx 从底部往上卷了多少像素（0 = 贴底）。外部行 r 画在 `y = r * cellHeight + scrollPx`。
     */
    fun draw(
        canvas: Canvas,
        emulator: TerminalEmulator,
        palette: TerminalPalette,
        scrollPx: Float,
        width: Int,
        height: Int,
        selection: Selection?,
        showCursor: Boolean,
    ) {
        canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())
        fillPaint.color = palette.background
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fillPaint)

        val screen = emulator.screen
        val columns = emulator.columns
        val firstRow = firstVisibleRow(scrollPx, cellHeight, screen.activeTranscriptRows)
        val lastRow = lastVisibleRow(scrollPx, height, cellHeight, emulator.rows)
        val colors = emulator.mColors.mCurrentColors
        val reverseVideo = emulator.isReverseVideo

        val cursorRow = emulator.cursorRow
        val cursorCol = emulator.cursorCol
        val cursorVisible = showCursor && emulator.isCursorEnabled
        val cursorStyle = emulator.cursorStyle

        for (r in firstRow..lastRow) {
            val y = r * cellHeight + scrollPx
            drawRow(
                canvas, screen, r, columns, y, palette, colors, reverseVideo, selection,
                if (cursorVisible && r == cursorRow) cursorCol else -1, cursorStyle,
            )
        }
        canvas.restore()
    }

    private fun drawRow(
        canvas: Canvas,
        screen: TerminalBuffer,
        row: Int,
        columns: Int,
        y: Float,
        palette: TerminalPalette,
        colors: IntArray,
        reverseVideo: Boolean,
        selection: Selection?,
        cursorCol: Int,
        cursorStyle: Int,
    ) {
        val line = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row))
        val text = line.mText
        val charsUsed = line.spaceUsed

        var col = 0
        var charIndex = 0
        var runStartCol = 0
        var runStartChar = 0
        var runStyle = 0L
        var runWide = false
        var runSelected = false
        var runCursor = false

        while (col < columns) {
            // 当前单元格的码点
            val c = if (charIndex < charsUsed) text[charIndex] else ' '
            val hi = Character.isHighSurrogate(c) && charIndex + 1 < charsUsed
            val cp = if (hi) Character.toCodePoint(c, text[charIndex + 1]) else c.code
            val w = WcWidth.width(cp).coerceAtLeast(1)
            val style = line.getStyle(col)
            val selected = selection?.contains(col, row) == true
            val isCursor = col == cursorCol || (w == 2 && col + 1 == cursorCol)
            val wide = w == 2

            if (col > runStartCol &&
                (style != runStyle || wide != runWide || selected != runSelected || isCursor != runCursor || runCursor)
            ) {
                drawRun(canvas, text, runStartChar, charIndex - runStartChar, runStartCol, col - runStartCol, y,
                    runStyle, palette, colors, reverseVideo, runSelected, runCursor, cursorStyle)
                runStartCol = col
                runStartChar = charIndex
            }
            if (col == runStartCol) {
                runStyle = style
                runWide = wide
                runSelected = selected
                runCursor = isCursor
            }

            col += w
            if (charIndex < charsUsed) {
                charIndex += if (hi) 2 else 1
                // 组合字符（零宽）并入前一个单元格
                while (charIndex < charsUsed && WcWidth.width(text, charIndex) <= 0) {
                    charIndex += if (Character.isHighSurrogate(text[charIndex])) 2 else 1
                }
            }
        }
        if (col > runStartCol) {
            drawRun(canvas, text, runStartChar, minOf(charIndex, charsUsed) - runStartChar, runStartCol,
                minOf(col, columns) - runStartCol, y, runStyle, palette, colors, reverseVideo, runSelected, runCursor, cursorStyle)
        }
    }

    private fun resolve(index: Int, palette: TerminalPalette, colors: IntArray): Int = when {
        (index and 0xff000000.toInt()) == 0xff000000.toInt() -> index // 真色
        index < 16 -> palette.ansi[index]
        index < 256 -> colors[index]
        index == TextStyle.COLOR_INDEX_FOREGROUND -> palette.foreground
        index == TextStyle.COLOR_INDEX_BACKGROUND -> palette.background
        index == TextStyle.COLOR_INDEX_CURSOR -> palette.cursor
        else -> palette.foreground
    }

    private fun drawRun(
        canvas: Canvas,
        text: CharArray,
        start: Int,
        count: Int,
        col: Int,
        cols: Int,
        y: Float,
        style: Long,
        palette: TerminalPalette,
        colors: IntArray,
        reverseVideo: Boolean,
        selected: Boolean,
        cursor: Boolean,
        cursorStyle: Int,
    ) {
        if (cols <= 0) return
        val isBitmap = TextStyle.isTerminalBitmap(style)
        val effect = if (isBitmap) 0 else TextStyle.decodeEffect(style)
        var fgIndex = if (isBitmap) TextStyle.COLOR_INDEX_FOREGROUND else TextStyle.decodeForeColor(style)
        val bgIndex = if (isBitmap) TextStyle.COLOR_INDEX_BACKGROUND else TextStyle.decodeBackColor(style)
        val boldAttr = effect and TextStyle.CHARACTER_ATTRIBUTE_BOLD != 0
        // xterm 习惯：粗体 + 0-7 色 → 高亮色
        if (boldAttr && fgIndex in 0..7) fgIndex += 8
        var fg = resolve(fgIndex, palette, colors)
        var bg = resolve(bgIndex, palette, colors)

        var inverse = (effect and TextStyle.CHARACTER_ATTRIBUTE_INVERSE != 0) xor reverseVideo
        val blockCursor = cursor && cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK
        if (blockCursor) inverse = !inverse
        if (inverse) {
            val t = fg; fg = bg; bg = t
        }
        if (blockCursor) bg = palette.cursor
        if (selected) bg = palette.selection
        if (effect and TextStyle.CHARACTER_ATTRIBUTE_DIM != 0) fg = dim(fg)
        if (effect and TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE != 0) fg = bg

        val x = col * cellWidth
        val w = cols * cellWidth
        if (bg != palette.background) {
            fillPaint.color = bg
            canvas.drawRect(x, y, x + w, y + cellHeight, fillPaint)
        }
        if (cursor && !blockCursor) {
            fillPaint.color = palette.cursor
            if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE) {
                canvas.drawRect(x, y + cellHeight - cellHeight / 8f, x + w, y + cellHeight, fillPaint)
            } else {
                canvas.drawRect(x, y, x + maxOf(2f, cellWidth / 6f), y + cellHeight, fillPaint)
            }
        }
        if (count <= 0 || isBlank(text, start, count)) return

        textPaint.color = fg
        textPaint.typeface = if (boldAttr) bold else regular
        textPaint.isUnderlineText = effect and TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE != 0
        textPaint.isStrikeThruText = effect and TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH != 0
        textPaint.textSkewX = if (effect and TextStyle.CHARACTER_ATTRIBUTE_ITALIC != 0) -0.2f else 0f
        // 字体回退（CJK、符号）时字形宽度未必正好是 N 个单元格，水平缩放对齐网格
        val measured = textPaint.measureText(text, start, count)
        textPaint.textScaleX = if (measured > 0f && abs(measured - w) > 0.5f) w / measured else 1f
        canvas.drawText(text, start, count, x, y + baseline, textPaint)
        textPaint.textScaleX = 1f
    }

    private fun isBlank(text: CharArray, start: Int, count: Int): Boolean {
        for (i in start until start + count) if (text[i] != ' ') return false
        return true
    }

    private fun dim(color: Int): Int {
        val a = color ushr 24
        return (color and 0x00ffffff) or ((a * 2 / 3) shl 24)
    }
}
