package com.ywr.farport.ui

import androidx.compose.ui.geometry.Offset

/**
 * Farport 标记（与应用图标、macOS 版同一个图形）的几何，坐标按图标可见区（圆角板）归一到 0..1。
 * 由 docs/design/icon/gen_icon.py 生成（python3 gen_icon.py res），几何从 scripts/icon.swift 换算，别手改。
 *
 * 应用图标的 vector drawable 与这里出自同一组数字：改图形只改 gen_icon.py，再重新生成。
 */
internal object MarkGeometry {
    /** prompt「>」的三个点（圆头、圆角拐点）。 */
    val prompt = listOf(Offset(0.2170f, 0.3250f), Offset(0.4305f, 0.5025f), Offset(0.2170f, 0.6800f))
    /** 光标横线的两端（圆头）。 */
    val cursor = listOf(Offset(0.5546f, 0.6750f), Offset(0.7880f, 0.6750f))
    const val PROMPT_WIDTH = 0.0894f
    const val CURSOR_WIDTH = 0.0794f
    /** 圆角板的圆角半径（macOS 版 190 / 854）。 */
    const val CORNER = 0.2225f
    /** 底色渐变线的起止点（-70°，两端落在板的两个角上；可以超出 0..1）。 */
    val gradientStart = Offset(0.2808f, -0.1022f)
    val gradientEnd = Offset(0.7192f, 1.1022f)
}
