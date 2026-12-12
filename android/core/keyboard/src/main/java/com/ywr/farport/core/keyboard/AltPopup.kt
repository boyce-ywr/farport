package com.ywr.farport.core.keyboard

import kotlin.math.abs

/** 长按备选气泡 / Newline 菜单的位置（dp，面板坐标；[y] 为负 = 伸到面板上方，盖在终端最下面两行上）。 */
class AltPopup(val x: Float, val y: Float, val width: Float, val height: Float, val cellX: List<Float>, val cellW: List<Float>) {
    /** 手指在 [px] 处：选中哪一格（滑出气泡两头就停在第一 / 最后一格）。 */
    fun pick(px: Float): Int {
        for (i in cellX.indices) if (px < cellX[i] + cellW[i] + GAP / 2) return i
        return cellX.lastIndex
    }

    companion object {
        /** 每格最小 40 × 44，气泡内边距 4，格间距 2，与键帽之间留 6。 */
        const val CELL_MIN_W = 40f
        const val CELL_H = 44f
        const val CELL_PAD_H = 8f
        const val PAD = 4f
        const val GAP = 2f
        const val LIFT = 6f

        /** 离面板左右边至少这么远。 */
        const val MARGIN = 6f

        /** 气泡弹出后手指横向动了这么远（dp）才开始按位置选格——之前一直是弹出时的那一格。 */
        const val PICK_SLOP = 6f

        /** 按下预览气泡：54 × 56（字多了加宽），底边在键帽上方 6dp。 */
        const val PREVIEW_W = 54f
        const val PREVIEW_H = 56f

        /**
         * 摆放：[anchor] 那一格的中心对着键的中心（= 手指正上方），整体放不下就往里收。
         * [textWidths] 是各项文字的宽度（dp），每格 = max(40, 文字 + 左右各 8)。
         */
        fun layout(slot: Slot, textWidths: List<Float>, anchor: Int, panelWidth: Float): AltPopup {
            val w = textWidths.map { maxOf(CELL_MIN_W, it + CELL_PAD_H * 2) }
            val total = PAD * 2 + w.sum() + GAP * (w.size - 1)
            var before = PAD
            for (i in 0 until anchor) before += w[i] + GAP
            val wanted = slot.centerX - before - w[anchor] / 2
            val x = if (total + MARGIN * 2 >= panelWidth) (panelWidth - total) / 2 else wanted.coerceIn(MARGIN, panelWidth - MARGIN - total)
            val xs = ArrayList<Float>(w.size)
            var cx = x + PAD
            for (cw in w) {
                xs += cx
                cx += cw + GAP
            }
            val h = CELL_H + PAD * 2
            return AltPopup(x, slot.y - LIFT - h, total, h, xs, w)
        }

        /** 手指从弹出时的 [startX] 移到 [px]：选哪一格（没滑过 [PICK_SLOP] 之前保持 [current]）。 */
        fun selection(popup: AltPopup, current: Int, moved: Boolean, startX: Float, px: Float): Pair<Int, Boolean> {
            val nowMoved = moved || abs(px - startX) > PICK_SLOP
            return (if (nowMoved) popup.pick(px) else current) to nowMoved
        }

        /** 预览气泡的左上角与宽度：居中在键上方，贴边时往里收。 */
        fun preview(slot: Slot, textWidth: Float, panelWidth: Float): Triple<Float, Float, Float> {
            val w = maxOf(PREVIEW_W, textWidth + 16f)
            val x = (slot.centerX - w / 2).coerceIn(2f, maxOf(2f, panelWidth - 2f - w))
            return Triple(x, slot.y - LIFT - PREVIEW_H, w)
        }
    }
}
