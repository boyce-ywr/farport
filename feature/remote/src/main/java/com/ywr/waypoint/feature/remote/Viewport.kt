package com.ywr.waypoint.feature.remote

import com.ywr.waypoint.core.base.tx

/** 画布的缩放方式。 */
enum class ZoomMode(private val labelRes: Int, private val fixedLabel: String? = null) {
    /** 整个远端桌面放进屏幕（留黑边）。 */
    Fit(R.string.remote_zoom_fit),

    /** 远端 1 像素 = 屏幕 1 像素。 */
    OneToOne(0, "1:1"),

    /** 双指缩放后的任意比例。 */
    Free(R.string.remote_zoom_free);

    /** 按当前语言现取（枚举只初始化一次，不能把文字存成字段）。 */
    val label: String get() = fixedLabel ?: tx(labelRes)
}

/**
 * 画布的视口：远端帧缓冲（[contentW]×[contentH]）怎么摆进视图（[viewW]×[viewH]）。
 * 纯计算，不依赖 Android，单测覆盖：缩放模式、锚点缩放、平移钳制、坐标互换。
 *
 * 屏幕坐标 = 内容坐标 × [scale] + ([offsetX], [offsetY])。
 */
class Viewport {
    var viewW = 0f
        private set
    var viewH = 0f
        private set
    var contentW = 0
        private set
    var contentH = 0
        private set
    var scale = 1f
        private set
    var offsetX = 0f
        private set
    var offsetY = 0f
        private set
    var mode = ZoomMode.Fit
        private set

    val fitScale: Float
        get() = if (contentW <= 0 || contentH <= 0 || viewW <= 0f || viewH <= 0f) 1f
        else minOf(viewW / contentW, viewH / contentH)

    /** 缩放范围：最小是「适应」与 1:1 里更小的那个（大屏上小桌面也能缩），最大 4 倍。 */
    val minScale: Float get() = minOf(fitScale, 1f)
    val maxScale: Float get() = maxOf(4f, fitScale)

    fun setView(w: Float, h: Float) {
        if (w == viewW && h == viewH) return
        // 视图尺寸变了（软键盘弹出、转屏）：自由模式保持视图中心对应的内容点不动
        val cx = if (viewW > 0) toContentX(viewW / 2) else 0f
        val cy = if (viewH > 0) toContentY(viewH / 2) else 0f
        viewW = w
        viewH = h
        relayout(cx, cy)
    }

    fun setContent(w: Int, h: Int) {
        if (w == contentW && h == contentH) return
        contentW = w
        contentH = h
        if (mode == ZoomMode.Free) mode = ZoomMode.Fit
        relayout(w / 2f, h / 2f)
    }

    fun setMode(m: ZoomMode, anchorContentX: Float = contentW / 2f, anchorContentY: Float = contentH / 2f) {
        mode = m
        relayout(anchorContentX, anchorContentY)
    }

    /** 以屏幕点 ([fx], [fy]) 为锚点乘以 [factor]（双指缩放）。进入自由模式。 */
    fun zoomBy(factor: Float, fx: Float, fy: Float) {
        val cx = toContentX(fx)
        val cy = toContentY(fy)
        mode = ZoomMode.Free
        scale = (scale * factor).coerceIn(minScale, maxScale)
        offsetX = fx - cx * scale
        offsetY = fy - cy * scale
        clamp()
    }

    /** 把内容矩形放满视图（多显示器切换：只看其中一块屏）。进入自由模式。 */
    fun fitRect(x: Int, y: Int, w: Int, h: Int) {
        if (w <= 0 || h <= 0 || viewW <= 0f || viewH <= 0f) return
        mode = ZoomMode.Free
        scale = minOf(viewW / w, viewH / h).coerceIn(minScale, maxScale)
        offsetX = viewW / 2 - (x + w / 2f) * scale
        offsetY = viewH / 2 - (y + h / 2f) * scale
        clamp()
    }

    /** 平移（屏幕像素）。返回实际移动了多少（内容放得下的方向不能动，用于「平移不了就当滚轮」）。 */
    fun panBy(dx: Float, dy: Float): Pair<Float, Float> {
        val ox = offsetX
        val oy = offsetY
        offsetX += dx
        offsetY += dy
        clamp()
        return (offsetX - ox) to (offsetY - oy)
    }

    /** 让内容点 ([cx], [cy]) 尽量出现在视图里（键盘弹出后跟随指针等）。 */
    fun ensureVisible(cx: Float, cy: Float, margin: Float = 48f) {
        val sx = toScreenX(cx)
        val sy = toScreenY(cy)
        if (sx < margin) offsetX += margin - sx
        if (sx > viewW - margin) offsetX -= sx - (viewW - margin)
        if (sy < margin) offsetY += margin - sy
        if (sy > viewH - margin) offsetY -= sy - (viewH - margin)
        clamp()
    }

    private fun relayout(anchorX: Float, anchorY: Float) {
        scale = when (mode) {
            ZoomMode.Fit -> fitScale
            ZoomMode.OneToOne -> 1f
            ZoomMode.Free -> scale.coerceIn(minScale, maxScale)
        }
        // 锚点内容放到视图中心，再钳制
        offsetX = viewW / 2 - anchorX * scale
        offsetY = viewH / 2 - anchorY * scale
        clamp()
    }

    /** 内容比视图小的方向居中；比视图大的方向不许露出边外的空白。 */
    private fun clamp() {
        val w = contentW * scale
        val h = contentH * scale
        offsetX = if (w <= viewW) (viewW - w) / 2 else offsetX.coerceIn(viewW - w, 0f)
        offsetY = if (h <= viewH) (viewH - h) / 2 else offsetY.coerceIn(viewH - h, 0f)
    }

    fun toContentX(sx: Float) = (sx - offsetX) / scale
    fun toContentY(sy: Float) = (sy - offsetY) / scale
    fun toScreenX(cx: Float) = cx * scale + offsetX
    fun toScreenY(cy: Float) = cy * scale + offsetY

    /** 屏幕点 → 远端像素（钳在帧缓冲内）。 */
    fun contentPoint(sx: Float, sy: Float): Pair<Int, Int> =
        toContentX(sx).toInt().coerceIn(0, (contentW - 1).coerceAtLeast(0)) to
            toContentY(sy).toInt().coerceIn(0, (contentH - 1).coerceAtLeast(0))
}
