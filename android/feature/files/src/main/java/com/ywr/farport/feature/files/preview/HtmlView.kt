package com.ywr.farport.feature.files.preview

import kotlin.math.roundToInt

/**
 * HTML 预览的「显示模式」纯逻辑（可单测）：PC 模式的 UA 与视口改写、缩放档位。
 *
 * PC 模式 = 桌面 UA + 1280 px 宽的布局视口 + 自动缩放到可用宽度：
 * - UA：把 WebView 默认 UA 里的移动平台段换成桌面 Linux、去掉 `Mobile` 与 WebView 的 `Version/4.0` 标记
 *   （与 Chrome「请求桌面版网站」同一思路，浏览器内核版本号保持真实）
 * - 视口：页面自己的 `<meta name=viewport>` 往往写死了 `width=device-width`，光换 UA 拦不住；
 *   主文档本来就由拦截器答复，所以直接在送给 WebView 的 HTML 里换成 `width=1280`，
 *   再配合 `useWideViewPort + loadWithOverviewMode` 让引擎把 1280 px 的版面缩放到屏幕宽
 */
internal object HtmlView {
    const val DESKTOP_WIDTH = 1280

    /** 缩放档位（百分比，相对「适应宽度」）。 */
    val ZOOM_STEPS = intArrayOf(25, 33, 50, 67, 75, 90, 100, 110, 125, 150, 175, 200, 250, 300, 400, 500)

    private val PLATFORM = Regex("\\(Linux; Android[^)]*\\)")
    private val MOBILE = Regex("\\s+Mobile(?=\\s|$)")
    private val WV_VERSION = Regex("\\s*Version/[\\d.]+")
    private val WV_TOKEN = Regex(";\\s*wv\\)")
    private val VIEWPORT_META = Regex("<meta\\b[^>]*\\bname\\s*=\\s*[\"']?viewport[\"']?[^>]*>", RegexOption.IGNORE_CASE)
    private val HEAD_OPEN = Regex("<head\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val HTML_OPEN = Regex("<html\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val DOCTYPE = Regex("^\\s*<!doctype[^>]*>", RegexOption.IGNORE_CASE)

    fun desktopUserAgent(mobileUa: String): String {
        var ua = mobileUa.replace(WV_TOKEN, ")")
        ua = if (PLATFORM.containsMatchIn(ua)) ua.replaceFirst(PLATFORM, "(X11; Linux x86_64)") else ua
        ua = ua.replace(WV_VERSION, "").replace(MOBILE, "")
        return ua.replace(Regex("\\s{2,}"), " ").trim()
    }

    fun userAgent(desktop: Boolean, defaultUa: String): String = if (desktop) desktopUserAgent(defaultUa) else defaultUa

    /** 去掉页面自带的 viewport 声明，换成固定宽度的；插在 `<head>` 后（没有就插在 doctype / `<html>` 后，保持标准模式）。 */
    fun forceViewport(html: String, width: Int = DESKTOP_WIDTH): String {
        val meta = "<meta name=\"viewport\" content=\"width=$width\">"
        val cleaned = html.replace(VIEWPORT_META, "")
        HEAD_OPEN.find(cleaned)?.let { return cleaned.substring(0, it.range.last + 1) + meta + cleaned.substring(it.range.last + 1) }
        HTML_OPEN.find(cleaned)?.let { return cleaned.substring(0, it.range.last + 1) + meta + cleaned.substring(it.range.last + 1) }
        DOCTYPE.find(cleaned)?.let { return cleaned.substring(0, it.range.last + 1) + meta + cleaned.substring(it.range.last + 1) }
        return meta + cleaned
    }

    /** 送给 WebView 的主文档。 */
    fun page(html: String, desktop: Boolean): String = if (desktop) forceViewport(html) else html

    /** 当前倍数相对「适应宽度」的百分比。 */
    fun percent(scale: Float, fitScale: Float): Int = if (fitScale <= 0f) 100 else (scale / fitScale * 100f).roundToInt()

    /** 下一档（[up] = 放大）。 */
    fun nextStep(percent: Int, up: Boolean): Int =
        if (up) ZOOM_STEPS.firstOrNull { it > percent } ?: ZOOM_STEPS.last()
        else ZOOM_STEPS.lastOrNull { it < percent } ?: ZOOM_STEPS.first()

    /** WebView.zoomBy 要的倍数（引擎只接受 0.01..100）。 */
    fun zoomFactor(fromPercent: Int, toPercent: Int): Float =
        (toPercent.toFloat() / fromPercent.coerceAtLeast(1)).coerceIn(0.01f, 100f)
}
