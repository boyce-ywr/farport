package com.ywr.farport.core.keyboard

import android.graphics.Paint
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.ywr.farport.core.base.tx
import kotlin.math.roundToInt

/** 键帽上各种字的样式。字号按 dp 定（不跟系统字体缩放走）：键帽是定宽的，字放大了会顶出去。 */
private class KeyStyles(private val family: FontFamily, private val density: Density) {
    private fun style(dpSize: Float, weight: FontWeight = FontWeight.Normal) =
        TextStyle(fontFamily = family, fontSize = with(density) { dpSize.dp.toSp() }, fontWeight = weight)

    val letter = style(19f)
    val strip = style(15f)
    val fn = style(11f, FontWeight.Medium)
    val sym = style(12f, FontWeight.Medium)
    val hint = style(9f)
    val space = style(10f)
    val preview = style(22f)
    val alt = style(17f)
    val badge = style(12f, FontWeight.Medium)

    fun of(key: PanelKey): TextStyle = when (key.kind) {
        KeyKind.Letter -> letter
        KeyKind.Symbol -> strip
        KeyKind.Space -> space
        KeyKind.Sym -> sym
        else -> fn
    }
}

/**
 * 终端键盘面板（方案 C）：符号行（可翻页）+ 功能行 + QWERTY + 底排。尺寸、颜色、状态照
 * docs/design/terminal-keyboard/README.md；键位与几何在 [PanelGeometry]，触摸逻辑在 [PanelEngine]。
 *
 * 整块键盘是一次绘制（不是五十个可组合项），按下 / 点亮只触发重画。读屏另有一层：每个键一个看不见的节点，
 * 带可读描述和「点按」动作，TalkBack 能逐键读、双击输入；长按备选与 Newline 菜单做成了节点上的自定义操作。
 *
 * 气泡（按下预览、长按备选、连发计数）画在面板上沿之外，盖住上面终端的最下面两行，所以面板的祖先不能裁剪。
 *
 * @param availableHeight 面板加上它上面内容的总高度（dp）。横屏时按它把各排压扁；0 = 按规格尺寸画。
 */
@Composable
fun KeyboardPanel(
    state: KeyboardState,
    sink: KeySink,
    colors: KbColors,
    fontFamily: FontFamily,
    modifier: Modifier = Modifier,
    options: PanelOptions = PanelOptions(),
    availableHeight: Float = 0f,
) {
    val density = LocalDensity.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val measurer = rememberTextMeasurer(cacheSize = 128)
    val styles = remember(fontFamily, density) { KeyStyles(fontFamily, density) }
    val engine = remember(state) { PanelEngine(scope, state) }
    val shadowPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    // 面板贴着屏幕底：底色一直铺到导航条后面（规格：导航条与面板同色）。面板自己不占那块地方，只是往下多画一截
    val navBar = WindowInsets.navigationBars.getBottom(density)

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val width = maxWidth.value
        val scale = if (availableHeight > 0f) PanelGeometry.scaleFor(availableHeight) else 1f
        // 三页符号行各排一次：翻页跟手时要同时画相邻的那一页
        val pages = remember(width, state.sym, scale) { List(PanelKeys.PAGES) { PanelGeometry.layout(width, it, state.sym, scale) } }
        val layout = pages[state.page]
        engine.layout = layout
        engine.sink = sink
        engine.options = options
        engine.haptic = { view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
        engine.measure = { labels -> labels.map { measurer.measure(it, styles.alt).size.width / density.density } }

        val shift = state.mods.shift.on
        val slots = layout.strip + layout.keys
        Layout(
            content = {
                for (slot in slots) key(slot.key.id) { KeyNode(slot.key, state, options, engine, shift) }
                // 页码点：读屏时是一个「下一页」按钮
                val page = state.page
                Box(
                    Modifier.semantics {
                        contentDescription = tx(R.string.kb_a11y_strip_page, page + 1, PanelKeys.PAGES)
                        role = Role.Button
                        onClick {
                            engine.nextPage()
                            true
                        }
                    },
                )
            },
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = tx(R.string.kb_a11y_panel)
                    isTraversalGroup = true
                }
                .pointerInput(engine) {
                    val d = this.density
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            for (c in event.changes) {
                                val x = c.position.x / d
                                val y = c.position.y / d
                                when {
                                    c.changedToDown() -> engine.down(c.id.value, x, y)
                                    c.changedToUp() -> engine.up(c.id.value, x, d)
                                    c.pressed -> engine.move(c.id.value, x, y, c.uptimeMillis, c.position.x)
                                }
                                c.consume()
                            }
                        }
                    }
                }
                .drawBehind {
                    engine.tick
                    drawPanel(pages, state, options, engine, colors, styles, measurer, shadowPaint, navBar)
                },
        ) { measurables, constraints ->
            val d = this.density
            val placeables = measurables.mapIndexed { i, m ->
                if (i < slots.size) {
                    val s = slots[i]
                    m.measure(Constraints.fixed((s.w * d).roundToInt(), (s.h * d).roundToInt()))
                } else {
                    m.measure(Constraints.fixed((DOTS_NODE_W * d).roundToInt(), ((layout.dotsBottom - layout.dotsTop) * d).roundToInt()))
                }
            }
            layout(constraints.maxWidth, (layout.height * d).roundToInt()) {
                placeables.forEachIndexed { i, p ->
                    if (i < slots.size) p.place((slots[i].x * d).roundToInt(), (slots[i].y * d).roundToInt())
                    else p.place(((layout.width - DOTS_NODE_W) / 2 * d).roundToInt(), (layout.dotsTop * d).roundToInt())
                }
            }
        }
    }
}

/** 页码点的读屏节点宽度（dp）。 */
private const val DOTS_NODE_W = 48f

/** 一个键的读屏节点：不画东西、不接触摸（触摸在面板那一层统一判定），只有语义。 */
@Composable
private fun KeyNode(key: PanelKey, state: KeyboardState, options: PanelOptions, engine: PanelEngine, shift: Boolean) {
    val enabled = options.enabled(key)
    val mod = key.mod?.let { state.mods[it] }
    val alts = if (key.kind == KeyKind.Newline) options.newlineMenu else Alternates.of(key).map { it.label }
    Box(
        Modifier.semantics {
            contentDescription = KeySpeech.describe(key, shift, options)
            role = Role.Button
            if (!enabled) disabled()
            if (mod != null) stateDescription = KeySpeech.state(mod)
            // 置灰的 Newline 也能点：点了会提示「长按可指定」
            if (enabled || key.kind == KeyKind.Newline) onClick {
                engine.click(key)
                true
            }
            if (alts.isNotEmpty()) customActions = alts.mapIndexed { i, label ->
                CustomAccessibilityAction(KeySpeech.alternate(key, label)) {
                    engine.clickAlternate(key, i)
                    true
                }
            }
        },
    )
}

private fun DrawScope.drawPanel(
    pages: List<PanelLayout>,
    state: KeyboardState,
    options: PanelOptions,
    engine: PanelEngine,
    colors: KbColors,
    styles: KeyStyles,
    measurer: TextMeasurer,
    shadowPaint: Paint,
    navBar: Int,
) {
    val layout = pages[state.page]
    val d = density
    drawRect(colors.panel, size = Size(size.width, size.height + navBar))
    drawRect(colors.edge, size = Size(size.width, 1f * d))

    val shift = state.mods.shift.on
    for (slot in layout.keys) drawKey(slot, state, options, engine, colors, styles, measurer, shift, strip = false, small = false)

    // 符号行：裁在自己那一条里，翻页时当前页和相邻页一起横移
    val dx = engine.stripDx
    clipRect(0f, 0f, size.width, layout.dotsTop * d) {
        withTransform({ translate(dx * d, 0f) }) {
            for (slot in layout.strip) drawKey(slot, state, options, engine, colors, styles, measurer, shift, strip = true, small = state.page == 2)
        }
        val next = if (dx < 0f) state.page + 1 else if (dx > 0f) state.page - 1 else -1
        if (next in pages.indices) withTransform({ translate((dx + (if (dx < 0f) layout.width else -layout.width)) * d, 0f) }) {
            for (slot in pages[next].strip) drawKey(slot, state, options, engine, colors, styles, measurer, shift, strip = true, small = next == 2)
        }
    }

    // 页码点
    val cy = (layout.dotsTop + layout.dotsBottom) / 2 * d
    for (i in pages.indices) {
        val on = i == state.page
        val w = (if (on) PanelGeometry.DOT_ON else PanelGeometry.DOT) * d
        val h = PanelGeometry.DOT * d
        val cx = layout.dotCenter(i, state.page, pages.size) * d
        drawRoundRect(
            if (on) colors.enterBg else colors.keyHint.copy(alpha = 0.45f),
            Offset(cx - w / 2, cy - h / 2), Size(w, h), CornerRadius(h / 2),
        )
    }

    // ── 浮在键盘上的东西 ──
    engine.preview?.let { p ->
        val text = measurer.measure(p.label, styles.preview)
        val (x, y, w) = AltPopup.preview(p.slot, text.size.width / d, layout.width)
        bubble(x, y, w, AltPopup.PREVIEW_H, colors, shadowPaint)
        drawText(text, colors.keyFg, Offset((x + w / 2) * d - text.size.width / 2f, (y + AltPopup.PREVIEW_H / 2) * d - text.size.height / 2f))
    }
    engine.popup?.let { p ->
        val box = p.box ?: return@let
        bubble(box.x, box.y, box.width, box.height, colors, shadowPaint)
        for (i in p.labels.indices) {
            val on = i == p.selected
            val cx = box.cellX[i]
            val cw = box.cellW[i]
            val top = box.y + AltPopup.PAD
            if (on) drawRoundRect(colors.enterBg, Offset(cx * d, top * d), Size(cw * d, AltPopup.CELL_H * d), CornerRadius(PanelGeometry.RADIUS * d))
            val text = measurer.measure(p.labels[i], styles.alt)
            drawText(
                text, if (on) colors.enterFg else colors.keyFg,
                Offset((cx + cw / 2) * d - text.size.width / 2f, (top + AltPopup.CELL_H / 2) * d - text.size.height / 2f),
            )
        }
    }
    engine.badge?.let { b ->
        val text = measurer.measure(b.label, styles.badge)
        val w = text.size.width / d + 18f
        val x = (b.slot.centerX - w / 2).coerceIn(2f, layout.width - 2f - w)
        val y = b.slot.y - AltPopup.LIFT - BADGE_H
        bubble(x, y, w, BADGE_H, colors, shadowPaint, radius = 10f)
        drawText(text, colors.modFg, Offset((x + w / 2) * d - text.size.width / 2f, (y + BADGE_H / 2) * d - text.size.height / 2f))
    }
}

private const val BADGE_H = 26f

/** 气泡底：popBg + 1dp popEdge 描边 + 投影。坐标 dp。 */
private fun DrawScope.bubble(x: Float, y: Float, w: Float, h: Float, colors: KbColors, paint: Paint, radius: Float = PanelGeometry.POPUP_RADIUS) {
    val d = density
    val r = radius * d
    drawIntoCanvas {
        paint.color = colors.popBg.toArgb()
        paint.setShadowLayer(9f * d, 0f, 6f * d, colors.popShadow.toArgb())
        it.nativeCanvas.drawRoundRect(x * d, y * d, (x + w) * d, (y + h) * d, r, r, paint)
    }
    val half = 0.5f * d
    drawRoundRect(
        colors.popEdge, Offset(x * d + half, y * d + half), Size(w * d - d, h * d - d), CornerRadius(r - half),
        style = Stroke(1f * d),
    )
}

private fun DrawScope.drawKey(
    slot: Slot,
    state: KeyboardState,
    options: PanelOptions,
    engine: PanelEngine,
    colors: KbColors,
    styles: KeyStyles,
    measurer: TextMeasurer,
    shift: Boolean,
    /** 符号行上的键：圆角 6。 */
    strip: Boolean,
    /** 符号行第 3 页：字小一号（11sp Medium）。 */
    small: Boolean,
) {
    val key = slot.key
    val d = density
    val enabled = options.enabled(key)
    val pressed = enabled && engine.pressed(key)
    val mod = key.mod?.let { state.mods[it] } ?: ModState.Off
    val bg: Color
    val fg: Color
    when {
        !enabled -> {
            bg = colors.disabledBg
            fg = colors.disabledFg
        }
        key.kind == KeyKind.Enter -> {
            bg = if (pressed) colors.enterPressed else colors.enterBg
            fg = colors.enterFg
        }
        mod.on -> {
            bg = colors.modFill
            fg = colors.modFg
        }
        key.kind == KeyKind.Letter || key.kind == KeyKind.Space -> {
            bg = if (pressed) colors.keyLtrPressed else colors.keyLtr
            fg = colors.keyFg
        }
        key.kind == KeyKind.Ime -> {
            bg = if (pressed) colors.keyFnPressed else Color.Transparent
            fg = colors.keyFg
        }
        else -> {
            bg = if (pressed) colors.keyFnPressed else colors.keyFn
            fg = colors.keyFg
        }
    }
    val radius = CornerRadius((if (strip) PanelGeometry.STRIP_RADIUS else PanelGeometry.RADIUS) * d)
    // 按下：下沉 1dp，底边那条阴影线消失
    val sink = if (pressed) 1f * d else 0f
    val topLeft = Offset(slot.x * d, slot.y * d + sink)
    val sz = Size(slot.w * d, slot.h * d)
    if (!pressed && enabled && key.kind != KeyKind.Ime) drawRoundRect(colors.keyShadow, topLeft + Offset(0f, 1f * d), sz, radius)
    if (bg != Color.Transparent) drawRoundRect(bg, topLeft, sz, radius)
    if (key.kind == KeyKind.Ime) {
        // 全键盘唯一的空心键：1dp keyHint 描边
        val half = 0.5f * d
        drawRoundRect(colors.keyHint, topLeft + Offset(half, half), Size(sz.width - d, sz.height - d), CornerRadius(radius.x - half), style = Stroke(1f * d))
    }
    if (mod == ModState.Locked) {
        // 锁存：1.5dp 描边 + 底部 12 × 2 的短横（不靠颜色区分点亮和锁存）
        val half = 0.75f * d
        drawRoundRect(colors.modStroke, topLeft + Offset(half, half), Size(sz.width - 1.5f * d, sz.height - 1.5f * d), CornerRadius(radius.x - half), style = Stroke(1.5f * d))
        drawRoundRect(colors.modStroke, Offset(topLeft.x + sz.width / 2 - 6f * d, topLeft.y + sz.height - 6f * d), Size(12f * d, 2f * d), CornerRadius(1f * d))
    }

    val cx = topLeft.x + sz.width / 2
    val cy = topLeft.y + sz.height / 2
    val icon = key.icon
    if (icon != null) {
        val s = KeyIcons.size(icon) * d / KeyIcons.GRID
        withTransform({
            translate(cx - KeyIcons.GRID * s / 2, cy - KeyIcons.GRID * s / 2)
            scale(s, s, Offset.Zero)
        }) {
            drawPath(KeyIcons.path(icon), fg, style = Stroke(KeyIcons.STROKE, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    } else {
        val label = if (shift && key.kind == KeyKind.Letter) key.label.uppercase() else key.label
        val style = if (small) styles.fn else styles.of(key)
        val text = measurer.measure(label, style)
        drawText(text, if (key.kind == KeyKind.Space && enabled) colors.keyHint else fg, Offset(cx - text.size.width / 2f, cy - text.size.height / 2f))
    }
    key.hint?.let { hint ->
        // 角标：右上角，距顶 4、距右 5
        val text = measurer.measure(hint, styles.hint)
        drawText(text, if (enabled) colors.keyHint else colors.disabledFg, Offset(topLeft.x + sz.width - 5f * d - text.size.width, topLeft.y + 4f * d - text.size.height * 0.12f))
    }
}
