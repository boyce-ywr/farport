package com.ywr.farport.core.keyboard

import kotlin.math.abs
import kotlin.math.max

/** 一个键在面板里的位置（dp，面板左上角为原点）。 */
class Slot(val key: PanelKey, val x: Float, val y: Float, val w: Float, val h: Float) {
    val right: Float get() = x + w
    val bottom: Float get() = y + h
    val centerX: Float get() = x + w / 2

    /** 点 ([px], [py]) 到这个键的距离的平方（在键里 = 0）。 */
    fun distance2(px: Float, py: Float): Float {
        val dx = max(0f, max(x - px, px - right))
        val dy = max(0f, max(y - py, py - bottom))
        return dx * dx + dy * dy
    }
}

/**
 * 一次排版的结果：符号行（当前页）、页码点那一条、其余四排半。
 * 符号行单独放（[strip]），因为翻页时它整行横移，按键判定要减掉位移。
 */
class PanelLayout(
    val width: Float,
    val height: Float,
    val strip: List<Slot>,
    val keys: List<Slot>,
    /** 页码点所在的那一条（8dp 高）：点它翻页。 */
    val dotsTop: Float,
    val dotsBottom: Float,
) {
    val stripTop: Float get() = strip.first().y
    val stripBottom: Float get() = strip.first().bottom

    /**
     * 手指落在 ([x], [y])：按到了哪个键。
     * 每个键的热区向四周扩到相邻键的中线（键间距 3–4dp、行间距 5–6dp，即各扩 1.5–3dp，规格写的是 2dp），
     * 行与行之间、键与键之间都没有死区；第二排（a–l）两头的空当归 a 和 l。
     * 例外是页码点那一条（8dp）：整条都归翻页，符号行不往下扩、功能行不往上扩——只留中间 4dp 的话点不中。
     */
    fun hit(x: Float, y: Float): Slot? {
        if (x < 0f || x > width || y < 0f || y > height) return null
        if (hitsDots(y)) return null
        // 先定行（竖直方向最近的那一排），再在那一排里找水平方向最近的
        val all = strip + keys
        val row = all.minBy { rowDistance(it, y) }
        return all.filter { it.y == row.y }.minBy { max(0f, max(it.x - x, x - it.right)) }
    }

    private fun rowDistance(s: Slot, y: Float): Float = max(0f, max(s.y - y, y - s.bottom))

    /** 落在页码点那一条上。 */
    fun hitsDots(y: Float): Boolean = y > dotsTop && y < dotsBottom

    /** 第 [page] 页的页码点中心的 x（共 [pages] 个点）。当前页的点是 10dp 宽的短横，其余 4dp 圆点，间距 5dp。 */
    fun dotCenter(page: Int, current: Int, pages: Int): Float {
        val total = (pages - 1) * PanelGeometry.DOT + PanelGeometry.DOT_ON + (pages - 1) * PanelGeometry.DOT_GAP
        var x = (width - total) / 2
        for (i in 0 until page) x += (if (i == current) PanelGeometry.DOT_ON else PanelGeometry.DOT) + PanelGeometry.DOT_GAP
        return x + (if (page == current) PanelGeometry.DOT_ON else PanelGeometry.DOT) / 2
    }

    /** 点在页码点那一条上的 [x] 处：离哪一页的点最近。 */
    fun dotAt(x: Float, current: Int, pages: Int): Int = (0 until pages).minBy { abs(dotCenter(it, current, pages) - x) }
}

/**
 * 方案 C 的尺寸（README「规格」）。全部是 dp；[layout] 按面板宽度算出每个键的位置。
 * 在 411.43dp 宽（1080 px @ 420dpi）上：字母键 36.7 × 50、符号行键 28.3 × 36、功能行键 33.0 × 40、总高 316。
 */
object PanelGeometry {
    const val PAD_H = 4f
    const val PAD_TOP = 5f
    const val PAD_BOTTOM = 6f

    /** 键间距（符号行 [STRIP_GAP]）。 */
    const val GAP = 4f
    const val STRIP_GAP = 3f

    const val STRIP_H = 36f

    /** 符号行下面页码点占的高度。 */
    const val DOTS_H = 8f
    const val FN_H = 40f
    const val LETTER_H = 50f

    /** 字母各排之间。 */
    const val ROW_GAP = 5f

    /** 功能行与字母区之间。 */
    const val FN_GAP = 6f

    const val RADIUS = 8f
    const val STRIP_RADIUS = 6f
    const val POPUP_RADIUS = 12f

    const val DOT = 4f
    const val DOT_ON = 10f
    const val DOT_GAP = 5f

    /** 底排四个定宽键相对字母键宽的倍数（含跨过的间距）：Sym 1.45、Newline 1.25、Enter 1.9。 */
    const val SYM_UNITS = 1.45f
    const val NEWLINE_UNITS = 1.25f
    const val ENTER_UNITS = 1.9f

    /** 标准总高：5 + 36 + 8 + 40 + 6 + 50 × 4 + 5 × 3 + 6 = 316。 */
    const val HEIGHT = PAD_TOP + STRIP_H + DOTS_H + FN_H + FN_GAP + LETTER_H * 4 + ROW_GAP * 3 + PAD_BOTTOM

    /** 屏幕矮（横屏）时整体压扁的下限：再矮键就点不准了。 */
    const val MIN_SCALE = 0.62f

    /**
     * 面板最多占可用高度的这么多（竖屏 411 × 914 上不触发：316 / 838 = 38%）。
     * 横屏手机上可用高度只有 330dp 左右，按它把各排等比压扁，终端至少留四成。
     */
    const val MAX_SHARE = 0.58f

    /** 可用高度 [available]dp 时各排高度的缩放系数（1 = 规格尺寸）。 */
    fun scaleFor(available: Float): Float = (available * MAX_SHARE / HEIGHT).coerceIn(MIN_SCALE, 1f)

    fun keyWidth(width: Float): Float = (width - PAD_H * 2 - GAP * 9) / 10

    private fun units(kw: Float, n: Float): Float = n * kw + (n - 1) * GAP

    /**
     * 排版。[page] 符号行第几页；[sym] 是否在 Sym 层；[scale] 竖直方向的缩放（只压高度和行距，宽度不变）。
     */
    fun layout(width: Float, page: Int = 0, sym: Boolean = false, scale: Float = 1f): PanelLayout {
        val area = width - PAD_H * 2
        val kw = keyWidth(width)
        var y = PAD_TOP * scale

        // 符号行：等分
        val stripKeys = PanelKeys.STRIP[page]
        val sw = (area - STRIP_GAP * (stripKeys.size - 1)) / stripKeys.size
        val strip = stripKeys.mapIndexed { i, k -> Slot(k, PAD_H + i * (sw + STRIP_GAP), y, sw, STRIP_H * scale) }
        y += STRIP_H * scale
        val dotsTop = y
        y += DOTS_H * scale
        val dotsBottom = y

        val keys = ArrayList<Slot>(40)
        fun row(list: List<PanelKey>, h: Float, startX: Float = PAD_H, w: (PanelKey) -> Float = { kw }) {
            var x = startX
            for (k in list) {
                val kwid = w(k)
                keys += Slot(k, x, y, kwid, h)
                x += kwid + GAP
            }
        }

        // 功能行：11 个键等分（比字母键窄一点；最右是「收起」）
        val fw = (area - GAP * (PanelKeys.FUNCTION.size - 1)) / PanelKeys.FUNCTION.size
        row(PanelKeys.FUNCTION, FN_H * scale) { fw }
        y += (FN_H + FN_GAP) * scale

        val layer = if (sym) PanelKeys.SYMBOLS else PanelKeys.LETTERS
        val lh = LETTER_H * scale
        row(layer[0], lh)
        y += (LETTER_H + ROW_GAP) * scale
        // 第二排 9 个键居中
        row(layer[1], lh, startX = PAD_H + (area - units(kw, 9f)) / 2)
        y += (LETTER_H + ROW_GAP) * scale
        // 第三排：⇧ 和 ⌫ 平分字母以外的宽度
        val side = (area - units(kw, 7f) - GAP * 2) / 2
        row(listOf(PanelKeys.SHIFT) + layer[2] + PanelKeys.BACKSPACE, lh) { if (it.kind == KeyKind.Letter) kw else side }
        y += (LETTER_H + ROW_GAP) * scale
        // 底排：Sym / Newline / 空格（吃掉剩下的）/ . / Enter
        val symW = units(kw, SYM_UNITS)
        val nlW = units(kw, NEWLINE_UNITS)
        val enterW = units(kw, ENTER_UNITS)
        val spaceW = area - symW - nlW - kw - enterW - GAP * 4
        row(listOf(if (sym) PanelKeys.ABC else PanelKeys.SYM, PanelKeys.NEWLINE, PanelKeys.SPACE, PanelKeys.DOT, PanelKeys.ENTER), lh) {
            when (it.kind) {
                KeyKind.Sym -> symW
                KeyKind.Newline -> nlW
                KeyKind.Space -> spaceW
                KeyKind.Enter -> enterW
                else -> kw
            }
        }
        y += lh + PAD_BOTTOM * scale
        return PanelLayout(width, y, strip, keys, dotsTop, dotsBottom)
    }
}
