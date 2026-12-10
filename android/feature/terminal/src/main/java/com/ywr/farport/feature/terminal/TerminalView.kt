package com.ywr.farport.feature.terminal

import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.resolveAsTypeface
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import com.termux.terminal.TerminalEmulator
import kotlin.math.floor
import kotlin.math.hypot

/** 终端视图的 UI 状态：滚动位置与选区。跨重组保留，跟会话走。 */
@Stable
class TerminalViewState {
    /** 从底部往上卷的像素数，0 = 贴底跟随输出。 */
    var scrollPx by mutableFloatStateOf(0f)
    var selection by mutableStateOf<Selection?>(null)

    internal var requestKeyboard: (() -> Unit)? = null

    /** 弹出软键盘（快捷条上的「键盘」按钮调用）。 */
    fun showKeyboard() {
        requestKeyboard?.invoke()
    }

    fun selectedText(controller: TerminalController): String? {
        val s = selection ?: return null
        return synchronized(controller.lock) {
            controller.emulator.getSelectedText(s.startCol, s.startRow, s.endCol, s.endRow)
        }
    }
}

/**
 * 自绘终端：Compose Canvas + 原生 Paint 画字，手势滚动（含惯性），长按选区，点按弹键盘，双指捏合调字号。
 * 备用屏（vim/less）里滚动手势换成方向键；程序开了鼠标跟踪时换成滚轮事件。
 */
@Composable
fun TerminalView(
    controller: TerminalController,
    input: TerminalInput,
    palette: TerminalPalette,
    fontFamily: FontFamily,
    fontSize: TextUnit,
    state: TerminalViewState,
    modifier: Modifier = Modifier,
    /** 硬件/导航栏 Back 键。Compose 默认会把 Back 当成「焦点退出」吃掉第一次按键，所以这里自己处理。 */
    onBack: (() -> Unit)? = null,
    /** 双指捏合调出来的新字号（与 A−/A+ 同一套步进和上下界，见 [steppedFontSp]）；顶到上 / 下界还在捏时用同一个值再报一次。null = 不接捏合。 */
    onFontSize: ((Float) -> Unit)? = null,
) {
    val density = LocalDensity.current
    val resolver = LocalFontFamilyResolver.current
    val typeface by remember(fontFamily, resolver) { resolver.resolveAsTypeface(fontFamily) }
    val textPx = with(density) { fontSize.toPx() }
    val renderer = remember(typeface, textPx) { TerminalRenderer(typeface, textPx) }
    val view = LocalView.current
    val haptics = LocalHapticFeedback.current
    val focusRequester = remember { FocusRequester() }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }

    fun maxScrollPx(): Float = synchronized(controller.lock) {
        controller.emulator.screen.activeTranscriptRows * renderer.cellHeight
    }

    DisposableEffect(controller, input, renderer) {
        controller.onScreenUpdate = { scrolled ->
            if (state.scrollPx > 0f && scrolled > 0) {
                state.scrollPx = (state.scrollPx + scrolled * renderer.cellHeight).coerceAtMost(maxScrollPx())
            }
            state.selection?.let { sel ->
                if (scrolled > 0) state.selection = sel.copy(startRow = sel.startRow - scrolled, endRow = sel.endRow - scrolled)
            }
        }
        input.onUserInput = {
            state.scrollPx = 0f
            state.selection = null
        }
        state.requestKeyboard = {
            focusRequester.requestFocus()
            view.post {
                view.context.getSystemService(InputMethodManager::class.java)?.showSoftInput(view, 0)
            }
        }
        onDispose {
            controller.onScreenUpdate = null
            input.onUserInput = null
            state.requestKeyboard = null
        }
    }

    // controller 也是键：切到另一个会话（点标签、或关掉当前会话后自动切过去）时按现在的字号 / 屏幕重新对一次行列数，
    // 否则在别的会话里改过字号、转过屏之后，切过来的这个还按旧的行列数画
    LaunchedEffect(controller, renderer, viewSize) {
        if (viewSize.width > 0 && viewSize.height > 0) {
            val cols = (viewSize.width / renderer.cellWidth).toInt()
            val rows = (viewSize.height / renderer.cellHeight).toInt()
            controller.onViewSize(cols, rows, renderer.cellWidth.toInt(), renderer.cellHeight.toInt())
            state.scrollPx = state.scrollPx.coerceIn(0f, maxScrollPx())
        }
    }

    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    // 备用屏/鼠标模式下把滚动折算成按键的余量
    val altAccum = remember { floatArrayOf(0f) }
    // 两指手势：平行滑 = 滚动，间距明显变化 = 捏合调字号（判定与互斥见 PinchZoom）
    val pinch = remember(density) { PinchZoom(density.density) }
    // 两指落下、还没分出滚动 / 捏合的那一小段里已经滚出去的像素：判成捏合时退回去
    val undecidedScroll = remember { floatArrayOf(0f) }

    /** 把攒够整行的滚动量折成方向键 / 滚轮事件发出去。 */
    fun flushAltScroll(mouse: Boolean) {
        val h = renderer.cellHeight
        while (altAccum[0] >= h || altAccum[0] <= -h) {
            val up = altAccum[0] > 0
            altAccum[0] += if (up) -h else h
            if (mouse) {
                synchronized(controller.lock) {
                    controller.emulator.sendMouseEvent(
                        if (up) TerminalEmulator.MOUSE_WHEELUP_BUTTON else TerminalEmulator.MOUSE_WHEELDOWN_BUTTON,
                        controller.columns / 2 + 1, controller.rows / 2 + 1, true,
                    )
                }
            } else {
                input.sendKey(if (up) android.view.KeyEvent.KEYCODE_DPAD_UP else android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            }
        }
    }

    val scrollState = rememberScrollableState { delta ->
        val alt: Boolean
        val mouse: Boolean
        synchronized(controller.lock) {
            alt = controller.emulator.isAlternateBufferActive
            mouse = controller.emulator.isMouseTrackingActive
        }
        val undecided = pinch.mode == PinchZoom.Mode.Undecided
        if (alt || mouse) {
            altAccum[0] += delta
            // 按键发出去就收不回来：两指手势没分出滚动 / 捏合之前先攒着，判成滚动再发，判成捏合就丢掉
            if (!undecided) flushAltScroll(mouse)
            delta
        } else {
            val old = state.scrollPx
            val new = (old + delta).coerceIn(0f, maxScrollPx())
            state.scrollPx = new
            if (undecided) undecidedScroll[0] += new - old
            new - old
        }
    }
    val fontSp by rememberUpdatedState(fontSize.value)
    val fontSink by rememberUpdatedState(onFontSize)
    // 两指手势分出结果的那一刻。捏合：判定前漏出去的那一点滚动退回去，攒着没发的方向键丢掉；滚动：攒着的补发。
    // 捏合的 pointerInput 整个手势期间不能重启（字号一变 renderer 就换了），所以用到 renderer / controller 的都从这里走
    val onPinchDecided by rememberUpdatedState { zoom: Boolean ->
        if (zoom) {
            state.scrollPx = (state.scrollPx - undecidedScroll[0]).coerceIn(0f, maxScrollPx())
            altAccum[0] = 0f
        } else {
            val alt: Boolean
            val mouse: Boolean
            synchronized(controller.lock) {
                alt = controller.emulator.isAlternateBufferActive
                mouse = controller.emulator.isMouseTrackingActive
            }
            if (alt || mouse) flushAltScroll(mouse)
        }
    }

    fun cellAt(pos: Offset): Pair<Int, Int> {
        val col = (pos.x / renderer.cellWidth).toInt().coerceIn(0, controller.columns - 1)
        val transcript = synchronized(controller.lock) { controller.emulator.screen.activeTranscriptRows }
        val row = floor((pos.y - state.scrollPx) / renderer.cellHeight).toInt().coerceIn(-transcript, controller.rows - 1)
        return col to row
    }

    fun wordAt(col: Int, row: Int): Selection = synchronized(controller.lock) {
        val screen = controller.emulator.screen
        val line = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row))
        fun isWord(c: Int): Boolean {
            if (c < 0 || c >= controller.columns) return false
            val idx = line.findStartOfColumn(c)
            return idx < line.spaceUsed && line.mText[idx] != ' '
        }
        if (!isWord(col)) return@synchronized Selection(col, row, col, row)
        var a = col
        var b = col
        while (isWord(a - 1)) a--
        while (isWord(b + 1)) b++
        Selection(a, row, b, row)
    }

    val selectingFromLongPress = remember { booleanArrayOf(false) }
    val anchor = remember { intArrayOf(0, 0) }

    Box(
        modifier
            .onSizeChanged { viewSize = it }
            .onPreviewKeyEvent { ev ->
                val native = ev.nativeKeyEvent
                when {
                    native.keyCode == android.view.KeyEvent.KEYCODE_BACK && onBack != null -> {
                        if (ev.type == KeyEventType.KeyUp && !native.isCanceled) onBack()
                        true
                    }
                    ev.type == KeyEventType.KeyDown -> input.onKeyDown(native)
                    else -> false
                }
            }
            .terminalTextInput(input)
            .focusRequester(focusRequester)
            .focusable()
            // 排在 scrollable 前面、看 Initial 这一趟：比滚动 / 点按 / 长按都先看到事件。判成捏合后把事件吃掉，那三个就都停手
            .pointerInput(pinch) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val sink = fontSink ?: continue
                        var n = 0
                        var x0 = 0f
                        var y0 = 0f
                        var x1 = 0f
                        var y1 = 0f
                        for (c in event.changes) {
                            if (!c.pressed) continue
                            if (n == 0) {
                                x0 = c.position.x
                                y0 = c.position.y
                            } else if (n == 1) {
                                x1 = c.position.x
                                y1 = c.position.y
                            }
                            n++
                        }
                        val before = pinch.mode
                        if (n == 2) {
                            val span = hypot(x1 - x0, y1 - y0)
                            val cx = (x0 + x1) / 2
                            val cy = (y0 + y1) / 2
                            if (before == PinchZoom.Mode.Idle) {
                                pinch.down(span, cx, cy)
                                undecidedScroll[0] = 0f
                                // 第二根手指的落下吃掉：点按 / 长按选择就此作罢（两根手指不是长按），滚动只跟第一根手指、不受影响
                                for (c in event.changes) if (c.changedToDown()) c.consume()
                            } else {
                                val r = pinch.move(span, cx, cy, fontSp)
                                if (r != 0) sink(pinch.fontSp)
                                if (r and PinchZoom.EDGE != 0) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        } else {
                            pinch.pointers(n)
                        }
                        if (before == PinchZoom.Mode.Undecided && pinch.mode != before) onPinchDecided(pinch.mode == PinchZoom.Mode.Zoom)
                        if (pinch.consumes) for (c in event.changes) c.consume()
                    }
                }
            }
            .scrollable(scrollState, Orientation.Vertical)
            .pointerInput(renderer, controller) {
                detectTapGestures(
                    onTap = { pos ->
                        if (selectingFromLongPress[0]) {
                            selectingFromLongPress[0] = false
                            return@detectTapGestures
                        }
                        if (state.selection != null) {
                            state.selection = null
                            return@detectTapGestures
                        }
                        val mouse = synchronized(controller.lock) { controller.emulator.isMouseTrackingActive }
                        if (mouse) {
                            val (c, r) = cellAt(pos)
                            if (r >= 0) synchronized(controller.lock) {
                                controller.emulator.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, c + 1, r + 1, true)
                                controller.emulator.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, c + 1, r + 1, false)
                            }
                        }
                        state.showKeyboard()
                    },
                )
            }
            .pointerInput(renderer, controller) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { pos ->
                        // 长按选择开始了：这次手势不再判捏合（另一根手指落下来也不会把选择打断）
                        pinch.giveUp()
                        selectingFromLongPress[0] = true
                        val (c, r) = cellAt(pos)
                        val w = wordAt(c, r)
                        anchor[0] = w.startCol
                        anchor[1] = w.startRow
                        state.selection = w
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val (c, r) = cellAt(change.position)
                        state.selection = Selection.of(anchor[0], anchor[1], c, r)
                    },
                )
            }
            .drawBehind {
                // 读 version：输出变化只触发重绘，不触发重组
                // drawBehind 自己不裁剪；renderer.draw 把这一帧裁在 (0, 0)–size 里，卷到非整行时顶上半行不会画到状态条上
                controller.version
                val sp = state.scrollPx
                val sel = state.selection
                drawIntoCanvas { canvas ->
                    synchronized(controller.lock) {
                        renderer.draw(
                            canvas.nativeCanvas, controller.emulator, palette, sp,
                            size.width.toInt(), size.height.toInt(), sel, showCursor = true,
                        )
                    }
                }
                controller.onFrameDrawn()
            },
    )
}
