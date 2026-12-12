package com.ywr.farport.feature.terminal

import androidx.compose.ui.unit.IntOffset
import com.termux.terminal.TerminalBuffer
import com.termux.terminal.TerminalRow
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// 选择态的模型：选区怎么来（长按选词、全选）、怎么变（拖手柄、接着拖、跟着内容走）、
// 手柄和浮层摆在哪、贴边时怎么自动滚动。全是纯函数，界面（TerminalView）只负责把触摸点喂进来、把结果画出去。

/** 选区的两端，各挂一个手柄。 */
internal enum class SelectionEnd { Start, End }

private fun before(aCol: Int, aRow: Int, bCol: Int, bRow: Int) = aRow < bRow || (aRow == bRow && aCol < bCol)

/** 拖手柄：[end] 这一头挪到 (col, row)，另一头不动。两头不交叉——拖过了头就停在另一头那一格（选区至少一格）。 */
internal fun Selection.withEnd(end: SelectionEnd, col: Int, row: Int): Selection = when (end) {
    SelectionEnd.Start ->
        if (before(endCol, endRow, col, row)) Selection(endCol, endRow, endCol, endRow) else Selection(col, row, endCol, endRow)
    SelectionEnd.End ->
        if (before(col, row, startCol, startRow)) Selection(startCol, startRow, startCol, startRow) else Selection(startCol, startRow, col, row)
}

/** 长按选中一个词之后不抬手接着拖：这个词（this）整个留在选区里，往哪边拖选区就往哪边长。 */
internal fun Selection.extendedTo(col: Int, row: Int): Selection = when {
    before(col, row, startCol, startRow) -> Selection(col, row, endCol, endRow)
    before(endCol, endRow, col, row) -> Selection(startCol, startRow, col, row)
    else -> this
}

/**
 * 内容挪了 [rows] 行（负 = 往上：新输出把屏幕顶上去了）之后选区该在哪。行号范围是 [topRow]（最老的一行 scrollback，≤ 0）
 * 到 [bottomRow]（屏幕最后一行）：出了范围的部分截掉，整个都出去了（scrollback 满了被挤掉、或被 clear 清掉）返回 null = 退出选择态。
 */
internal fun Selection.shifted(rows: Int, topRow: Int, bottomRow: Int, columns: Int): Selection? {
    val s = startRow + rows
    val e = endRow + rows
    if (e < topRow || s > bottomRow) return null
    if (rows == 0 && s >= topRow && e <= bottomRow) return this
    return Selection(
        if (s < topRow) 0 else startCol, max(s, topRow),
        if (e > bottomRow) columns - 1 else endCol, min(e, bottomRow),
    )
}

/**
 * 内容区尺寸变了之后选区怎么办。只是行数变了（软键盘弹出 / 收起）：内容整块上下挪，挪了几行光标就跟着挪了几行
 * （[cursorRowDelta]），选区照着挪。列数变了（转屏 / 调字号）内容要重排，原来的格子对不上了：返回 null = 退出选择态。
 */
internal fun Selection.resized(columnsChanged: Boolean, cursorRowDelta: Int, topRow: Int, bottomRow: Int, columns: Int): Selection? =
    if (columnsChanged) null else shifted(cursorRowDelta, topRow, bottomRow, columns)

/** 触摸点的 x → 列。点在内容区左 / 右外面的钳到第一列 / 最后一列（手柄拖过行首、行尾就停在那）。 */
internal fun cellCol(x: Float, cellWidth: Float, columns: Int): Int =
    floor(x / cellWidth).toInt().coerceIn(0, columns - 1)

/**
 * 拖手柄时，手指的 x → 它指的那一点的 x。手柄挂在选区外侧，抓着它的手指比它指的那一格偏出去 [dx]（手指 − 格子中心）；
 * 平时照这个偏移走。但手指到了屏幕边就没法再往外了：照原样算，起点手柄永远够不着第一列、终点手柄够不着最后一列。
 * 所以离边不到 |dx| 的那一小段里走得快一点，手指离边还有 [margin] 时指的那一点正好到边。
 */
internal fun pointedX(x: Float, dx: Float, width: Int, margin: Float): Float {
    val reach = abs(dx)
    if (reach <= margin) return x - dx
    val toEdge = if (dx < 0f) x else width - x
    if (toEdge >= reach) return x - dx
    val inward = (toEdge - margin) * 2 * reach / (reach - margin)
    return if (dx < 0f) inward else width - inward
}

/** 触摸点的 y → 外部行号（[scrollPx] 是往回卷的像素数）。钳在 [topRow]..[bottomRow]。 */
internal fun cellRow(y: Float, scrollPx: Float, cellHeight: Float, topRow: Int, bottomRow: Int): Int =
    floor((y - scrollPx) / cellHeight).toInt().coerceIn(topRow, bottomRow)

private fun TerminalBuffer.line(row: Int): TerminalRow = allocateFullLineIfNecessary(externalToInternalRow(row))

/** [col] 是不是一个宽字符（中文等，占两格）的后半格。 */
private fun TerminalRow.isSecondHalf(col: Int): Boolean = col > 0 && findStartOfColumn(col) == findStartOfColumn(col - 1)

private fun TerminalRow.filled(col: Int): Boolean {
    val i = findStartOfColumn(col)
    return i < spaceUsed && mText[i] != ' '
}

private fun TerminalRow.blank(): Boolean {
    for (i in 0 until spaceUsed) if (mText[i] != ' ') return false
    return true
}

/**
 * 把选区收进当前缓冲区（[rows] 是屏幕行数），两端对齐到整字：起点落在宽字符后半格的退到前半格，终点落在前半格的进到后半格。
 * 不对齐的话，高亮按「字的第一格在不在选区里」画、文字按列截，半个中文字上两边会差一个字。整个选区都不在缓冲区里了返回 null。
 */
internal fun TerminalBuffer.fit(sel: Selection, columns: Int, rows: Int): Selection? {
    val s = sel.shifted(0, -activeTranscriptRows, rows - 1, columns) ?: return null
    var a = s.startCol.coerceIn(0, columns - 1)
    var b = s.endCol.coerceIn(0, columns - 1)
    if (line(s.startRow).isSecondHalf(a)) a--
    if (b + 1 < columns && line(s.endRow).isSecondHalf(b + 1)) b++
    return if (a == s.startCol && b == s.endCol) s else Selection(a, s.startRow, b, s.endRow)
}

/**
 * 长按落点所在的「词」：一串连续的非空白。折行（软换行）的长路径 / URL 跨行还是同一个词，最多往两边各接 [WORD_MAX_ROWS] 行。
 * 落在空白上只选那一格（浮层上这时没有「复制」，用来粘贴 / 全选）。
 */
internal fun TerminalBuffer.wordAt(col: Int, row: Int, columns: Int, rows: Int): Selection {
    if (!line(row).filled(col)) return Selection(col, row, col, row)
    var ac = col
    var ar = row
    while (true) {
        if (ac > 0) {
            if (!line(ar).filled(ac - 1)) break
            ac--
        } else if (ar > -activeTranscriptRows && row - ar < WORD_MAX_ROWS && getLineWrap(ar - 1) && line(ar - 1).filled(columns - 1)) {
            ar--
            ac = columns - 1
        } else break
    }
    var bc = col
    var br = row
    while (true) {
        if (bc < columns - 1) {
            if (!line(br).filled(bc + 1)) break
            bc++
        } else if (br < rows - 1 && br - row < WORD_MAX_ROWS && getLineWrap(br) && line(br + 1).filled(0)) {
            br++
            bc = 0
        } else break
    }
    return Selection(ac, ar, bc, br)
}

/** 全选：当前缓冲区里的全部内容——主屏是整段 scrollback 加当前这一屏，备用屏（vim / less / tmux）只有这一屏。末尾的空行不算。 */
internal fun TerminalBuffer.selectAll(columns: Int, rows: Int): Selection {
    val top = -activeTranscriptRows
    var last = rows - 1
    while (last > top && line(last).blank()) last--
    return Selection(0, top, columns - 1, last)
}

/**
 * 一个手柄：水滴 = 圆心 ([cx], [cy])、半径 r 的圆，加上朝着 ([tipX], [tipY]) 的那个直角（尖正好顶在选区那一头的边界上）。
 */
internal class SelectionHandle(val cx: Float, val cy: Float, val tipX: Float, val tipY: Float)

/**
 * 选区 [end] 这一头的手柄画在哪（内容区坐标）；那一行卷到内容区外面了返回 null（不画，也抓不到）。
 *
 * 平时挂在行的下面：起点的往左下、终点的往右下。挂不下就换边——
 * 行下面不够一个手柄高（最后一两行：再往下是快捷键条 / 软键盘，画过去会被盖住）翻到行的上面；
 * 贴着左 / 右边（第一列的起点、最后一列的终点）往里翻，不画到屏幕外面去。
 */
internal fun selectionHandle(
    sel: Selection, end: SelectionEnd, scrollPx: Float, cellWidth: Float, cellHeight: Float, width: Int, height: Int, radius: Float,
): SelectionHandle? {
    val start = end == SelectionEnd.Start
    val rowTop = (if (start) sel.startRow else sel.endRow) * cellHeight + scrollPx
    val rowBottom = rowTop + cellHeight
    if (rowBottom <= 0f || rowTop >= height) return null
    val tipX = if (start) sel.startCol * cellWidth else (sel.endCol + 1) * cellWidth
    val below = rowBottom + 2 * radius <= height
    val outward = if (start) tipX - 2 * radius >= 0f else tipX + 2 * radius <= width
    val dx = if (start == outward) -radius else radius
    return SelectionHandle(tipX + dx, if (below) rowBottom + radius else rowTop - radius, tipX, if (below) rowBottom else rowTop)
}

/**
 * (x, y) 按在哪个手柄上：以手柄圆心为中心、边长 [touch] 的方块（比画出来的大，不小于 48dp）。两个都按得到（选区很短）取圆心近的那个。
 */
internal fun handleHit(start: SelectionHandle?, end: SelectionHandle?, x: Float, y: Float, touch: Float): SelectionEnd? {
    fun reach(h: SelectionHandle?): Float {
        if (h == null) return Float.MAX_VALUE
        val d = max(abs(x - h.cx), abs(y - h.cy))
        return if (d <= touch / 2) d else Float.MAX_VALUE
    }
    val a = reach(start)
    val b = reach(end)
    return when {
        a == Float.MAX_VALUE && b == Float.MAX_VALUE -> null
        a <= b -> SelectionEnd.Start
        else -> SelectionEnd.End
    }
}

/**
 * 浮层（复制 / 全选 / 粘贴 / 分享）的左上角；选区整个卷到内容区外面了返回 null（不显示，卷回来再出现）。
 *
 * 默认贴在选区上方；上方放不下（选区靠近顶边）换到下方，让开挂在行下面的手柄；上下都放不下（全选、选区占满整屏）压在内容区顶上。
 * 水平方向对着选区的中点（跨行的选区对着内容区中线），再钳进内容区。内容区已经是软键盘上方剩下的那一块，所以浮层不会被键盘挡住。
 */
internal fun toolbarPosition(
    sel: Selection, scrollPx: Float, cellWidth: Float, cellHeight: Float, width: Int, height: Int,
    barWidth: Int, barHeight: Int, gap: Float, handleRadius: Float,
): IntOffset? {
    val top = sel.startRow * cellHeight + scrollPx
    val bottom = (sel.endRow + 1) * cellHeight + scrollPx
    if (bottom <= 0f || top >= height) return null
    val handle = 2 * handleRadius
    // 只有一行、而且手柄翻到了行的上面：浮层再往上让一个手柄
    val flipped = sel.startRow == sel.endRow && bottom + handle > height
    val above = top - (if (flipped) handle else 0f) - gap - barHeight
    val below = bottom + handle + gap
    val y = when {
        above >= 0f -> above
        below + barHeight <= height -> below
        else -> min(gap, (height - barHeight).toFloat()).coerceAtLeast(0f)
    }
    val center = if (sel.startRow == sel.endRow) (sel.startCol + sel.endCol + 1) * cellWidth / 2 else width / 2f
    val x = (center - barWidth / 2f).coerceIn(0f, max(0, width - barWidth).toFloat())
    return IntOffset(x.roundToInt(), y.roundToInt())
}

/**
 * 拖选区时手指贴近内容区的上 / 下边（[zone] 以内，或者已经拖出去了）：自动滚动，[dtSec] 秒之后的 scrollPx。
 * 贴上边往回卷（scrollPx 变大）、贴下边往新内容卷，越靠边越快，最快每秒 [AUTO_SCROLL_ROWS_PER_SEC] 行；卷到头（0 或 [maxScrollPx]）就停。
 */
internal fun autoScrolled(
    scrollPx: Float, maxScrollPx: Float, y: Float, height: Int, zone: Float, cellHeight: Float, dtSec: Float,
): Float {
    val depth = when {
        y < zone -> (zone - y) / zone
        y > height - zone -> (height - zone - y) / zone
        else -> return scrollPx
    }.coerceIn(-1f, 1f)
    return (scrollPx + depth * AUTO_SCROLL_ROWS_PER_SEC * cellHeight * dtSec).coerceIn(0f, maxScrollPx)
}

/** 长按选词时，折行的词最多往上 / 往下各接多少行。 */
internal const val WORD_MAX_ROWS = 20

/** 贴边自动滚动的最高速度（行 / 秒）。 */
internal const val AUTO_SCROLL_ROWS_PER_SEC = 24f
