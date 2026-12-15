package com.ywr.farport.feature.terminal

import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.resolveAsTypeface
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.ywr.farport.core.base.tx
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/** 终端视图的 UI 状态：滚动位置与选区。跨重组保留，跟会话走。 */
@Stable
class TerminalViewState {
    /** 从底部往上卷的像素数，0 = 贴底跟随输出。 */
    var scrollPx by mutableFloatStateOf(0f)
    var selection by mutableStateOf<Selection?>(null)

    internal var requestKeyboard: (() -> Unit)? = null

    /** 让终端拿焦点并弹出系统键盘（键盘开着、用的是系统键盘时由 [TerminalScreen] 调；终端不收输入法时只拿焦点）。 */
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
 * 选区浮层上要出门的三个动作，由外层（管剪贴板的那一层）给。「全选」视图自己做。
 * 「复制」「分享」拿到的是选区里的文字，返回成没成：成了退出选择态，没成（选区太大）选区留着，好让用户缩小了再试。
 */
class SelectionActions(val copy: (String) -> Boolean, val paste: () -> Unit, val share: (String) -> Boolean)

/** 一次选区拖动：长按选词后不抬手接着拖（[end] 为 null，定点是 [word] 那个词），或者拖一个手柄（[end]）。 */
private class SelectionDrag {
    var end: SelectionEnd? = null
    var word: Selection? = null

    /** 手指现在在哪（内容区坐标）。 */
    var x = 0f
    var y = 0f

    /** 手指到它指的那一格中心的偏移：手柄挂在行外面，抓住它的手指并不在字上。 */
    var dx = 0f
    var dy = 0f

    /** 手指动过了才自动滚动：选区的一头贴着边时，按住手柄不动不该自己滚起来。 */
    var moved = false
}

/**
 * 自绘终端：Compose Canvas + 原生 Paint 画字，手势滚动（含惯性），长按选区，点一下开 / 关键盘（[TerminalTap]），双指捏合调字号。
 * 竖着拖是滚动，去向看前台程序（[TerminalScroller]）：正常屏翻 scrollback；程序要鼠标事件（tmux 开了 mouse、herdr、vim…）时发滚轮，
 * 指针位置报落指的那一格；备用屏里程序没要鼠标（vim / less / htop 的默认）时换成方向键。
 * 程序要鼠标、键盘又开着时，触摸当鼠标用：点一下 = 左键点击，横着起手的拖动 = 左键按下 / 按住移动 / 抬起（[MouseReporter]，
 * 按下必有抬起）。键盘关着时这两样都不发：点一下只是打开键盘。
 *
 * 选择态（Canvas 是自己画的，系统的文字选择 ActionMode 管不到这里，手柄和浮层都得自己出）：
 * - 长按 = 选中落点的词，进入选择态；不抬手接着拖 = 以这个词为定点扩展选区。抬手后选区两端各有一个手柄，旁边出浮层。
 * - 选择态里：拖手柄 = 调那一头（两头不交叉）；单指拖别处 = 滚动（选区跟着内容走）；双指 = 滚动 / 捏合，和平时一样；
 *   拖选区时手指贴到上 / 下边自动滚动，一屏装不下的也能选。
 * - 退出：点空白、返回键、复制 / 分享完成、粘贴或任何键盘输入、列数变了（转屏 / 调字号，内容要重排）。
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
    /** 选区浮层（复制 / 全选 / 粘贴 / 分享）；null = 只有高亮和手柄，不出浮层。 */
    selectionActions: SelectionActions? = null,
    /**
     * 这块终端收不收系统输入法。false（键盘关着，或应用内的终端键盘面板在用）：不建输入连接、已经弹着的收起来——
     * 面板与系统键盘互斥。硬件键盘不受影响（按键事件走 onPreviewKeyEvent，不经过输入法）。
     */
    softKeyboard: Boolean = true,
    /** 键盘现在开没开：决定点一下是开键盘、关键盘还是鼠标点击（见 [TerminalTap.decide]）。 */
    keyboard: KeyboardPhase = KeyboardPhase.Closed,
    /** 点了一下、该开 / 关键盘了。 */
    onKeyboardTap: () -> Unit = {},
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
    val handleRadius = with(density) { HANDLE_RADIUS.toPx() }
    val handleTouch = with(density) { HANDLE_TOUCH.toPx() }
    val edgeZone = with(density) { EDGE_ZONE.toPx() }
    val handleColor = Color(palette.cursor)

    // 正在拖选区（长按后接着拖 / 拖手柄）：浮层先收起来，手指贴边时自动滚动
    var dragging by remember { mutableStateOf(false) }
    val drag = remember { SelectionDrag() }

    // 竖向滚动的去向（scrollback / 滚轮 / 方向键）与折算
    val scroller = remember(controller, input, state) { TerminalScroller(controller, input, state) }
    scroller.cellHeight = renderer.cellHeight

    fun maxScrollPx(): Float = synchronized(controller.lock) {
        controller.emulator.screen.activeTranscriptRows * renderer.cellHeight
    }

    /** 最老的一行 scrollback 的外部行号（≤ 0）。 */
    fun topRow(): Int = synchronized(controller.lock) { -controller.emulator.screen.activeTranscriptRows }

    /** 选区生效前先收进缓冲区、两端对齐到整字（见 [fit]）。 */
    fun select(sel: Selection) {
        state.selection = synchronized(controller.lock) { controller.emulator.screen.fit(sel, controller.columns, controller.rows) }
    }

    /** 按手指现在的位置更新选区。 */
    fun dragSelection() {
        val sel = state.selection ?: return
        val x = pointedX(drag.x, drag.dx, viewSize.width, handleRadius / 2)
        val col = cellCol(x, renderer.cellWidth, controller.columns)
        val row = cellRow(drag.y - drag.dy, state.scrollPx, renderer.cellHeight, topRow(), controller.rows - 1)
        val end = drag.end
        select(if (end != null) sel.withEnd(end, col, row) else (drag.word ?: sel).extendedTo(col, row))
    }

    fun handle(sel: Selection, end: SelectionEnd): SelectionHandle? = selectionHandle(
        sel, end, state.scrollPx, renderer.cellWidth, renderer.cellHeight, viewSize.width, viewSize.height, handleRadius,
    )

    // 拖选区时手指贴着上 / 下边：一帧一帧地滚，选区那一头跟着手指底下新露出来的行走
    LaunchedEffect(dragging, renderer, controller) {
        if (!dragging) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dt = (now - last) / 1e9f
            last = now
            if (!drag.moved) continue
            val old = state.scrollPx
            val new = autoScrolled(old, maxScrollPx(), drag.y, viewSize.height, edgeZone, renderer.cellHeight, dt)
            if (new != old) {
                state.scrollPx = new
                dragSelection()
            }
        }
    }

    // 系统返回（手势导航 / Android 16 起不再发 KEYCODE_BACK 的那条路）：选择态里先退出选择态
    BackHandler(enabled = state.selection != null) { state.selection = null }

    val softKeyboardNow by rememberUpdatedState(softKeyboard)
    val keyboardNow by rememberUpdatedState(keyboard)
    val keyboardTap by rememberUpdatedState(onKeyboardTap)
    // 键盘关了 / 切到面板：把系统键盘收起来（输入连接随下面的 terminalTextInput 一起拆掉）
    LaunchedEffect(softKeyboard) {
        if (!softKeyboard) view.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    DisposableEffect(controller, input, renderer, scroller) {
        controller.onScreenUpdate = { scrolled ->
            if (state.scrollPx > 0f && scrolled > 0) {
                state.scrollPx = (state.scrollPx + scrolled * renderer.cellHeight).coerceAtMost(maxScrollPx())
            }
            scroller.clamp()
            // 选区跟着内容走；被挤出 scrollback（或被 clear 清掉）的部分截掉，整个没了就退出选择态
            val sel = state.selection
            if (sel != null) {
                val top = topRow()
                state.selection = sel.shifted(-scrolled, top, controller.rows - 1, controller.columns)
                drag.word = drag.word?.shifted(-scrolled, top, controller.rows - 1, controller.columns)
            }
        }
        input.onUserInput = {
            state.scrollPx = 0f
            state.selection = null
        }
        state.requestKeyboard = {
            focusRequester.requestFocus()
            if (softKeyboardNow) view.post {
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
            val sel = state.selection
            val oldColumns = controller.columns
            val oldCursorRow = synchronized(controller.lock) { controller.emulator.cursorRow }
            controller.onViewSize(cols, rows, renderer.cellWidth.toInt(), renderer.cellHeight.toInt())
            if (sel != null) {
                // 软键盘弹出 / 收起选区跟着内容挪，转屏 / 调字号退出选择态（见 resized）
                state.selection = synchronized(controller.lock) {
                    sel.resized(
                        controller.columns != oldColumns, controller.emulator.cursorRow - oldCursorRow,
                        -controller.emulator.screen.activeTranscriptRows, controller.rows - 1, controller.columns,
                    )
                }
            }
            state.scrollPx = state.scrollPx.coerceIn(0f, maxScrollPx())
        }
    }

    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    // 两指手势：平行滑 = 滚动，间距明显变化 = 捏合调字号（判定与互斥见 PinchZoom）
    val pinch = remember(density) { PinchZoom(density.density) }
    // 捏合的 pointerInput 整个手势期间不能重启（字号一变 renderer 就换了），所以它用到的都经 rememberUpdatedState 现取
    val scrollerNow by rememberUpdatedState(scroller)

    // 两指手势没分出滚动 / 捏合之前，滚轮 / 方向键先攒着（发出去就收不回来）
    val scrollState = rememberScrollableState { delta -> scrollerNow.scrollBy(delta, hold = pinch.mode == PinchZoom.Mode.Undecided) }
    val fontSp by rememberUpdatedState(fontSize.value)
    val fontSink by rememberUpdatedState(onFontSize)

    fun cellAt(pos: Offset): Pair<Int, Int> =
        cellCol(pos.x, renderer.cellWidth, controller.columns) to
            cellRow(pos.y, state.scrollPx, renderer.cellHeight, topRow(), controller.rows - 1)

    val selectingFromLongPress = remember { booleanArrayOf(false) }
    // 这次落指的位置：抬手时离它太远就不算点按
    val pressAt = remember { floatArrayOf(0f, 0f) }

    Box(modifier) {
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { viewSize = it }
            .onPreviewKeyEvent { ev ->
                val native = ev.nativeKeyEvent
                when {
                    native.keyCode == android.view.KeyEvent.KEYCODE_BACK && (onBack != null || state.selection != null) -> {
                        // 选择态里返回键先退出选择态
                        if (ev.type == KeyEventType.KeyUp && !native.isCanceled) {
                            if (state.selection != null) state.selection = null else onBack?.invoke()
                        }
                        true
                    }
                    ev.type == KeyEventType.KeyDown -> input.onKeyDown(native)
                    else -> false
                }
            }
            .then(if (softKeyboard) Modifier.terminalTextInput(input) else Modifier)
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
                                scrollerNow.pinchBegan()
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
                        if (before == PinchZoom.Mode.Undecided && pinch.mode != before) scrollerNow.pinchDecided(pinch.mode == PinchZoom.Mode.Zoom)
                        if (pinch.consumes) for (c in event.changes) c.consume()
                    }
                }
            }
            // 手柄：也排在 scrollable 前面、看 Initial 这一趟。手指落在手柄上就把这次手势整个吃掉——
            // 按住手柄只调选区，滚动 / 点按 / 长按选词都收不到
            .pointerInput(renderer, controller) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val sel = state.selection ?: return@awaitEachGesture
                    val end = handleHit(
                        handle(sel, SelectionEnd.Start), handle(sel, SelectionEnd.End), down.position.x, down.position.y, handleTouch,
                    ) ?: return@awaitEachGesture
                    down.consume()
                    pinch.giveUp()
                    val start = end == SelectionEnd.Start
                    drag.end = end
                    drag.x = down.position.x
                    drag.y = down.position.y
                    drag.dx = drag.x - ((if (start) sel.startCol else sel.endCol) + 0.5f) * renderer.cellWidth
                    drag.dy = drag.y - (((if (start) sel.startRow else sel.endRow) + 0.5f) * renderer.cellHeight + state.scrollPx)
                    drag.moved = false
                    dragging = true
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            var held = false
                            for (c in event.changes) {
                                if (c.id == down.id && c.pressed) {
                                    held = true
                                    if (c.position.x != drag.x || c.position.y != drag.y) {
                                        drag.x = c.position.x
                                        drag.y = c.position.y
                                        drag.moved = true
                                        dragSelection()
                                    }
                                }
                                c.consume()
                            }
                            if (!held) break
                        }
                    } finally {
                        dragging = false
                        drag.end = null
                    }
                }
            }
            .scrollable(scrollState, Orientation.Vertical)
            // 排在 scrollable 后面：Main 这一趟比它先看到事件。两件事——
            // 1. 记下落指的那一格：这次手势要是成了滚动，滚轮事件的指针位置报这里；
            // 2. 横着起手的拖动（竖着的归 scrollable）在「程序要鼠标 + 键盘开着」时当鼠标拖动发给程序，认领后把事件吃掉，
            //    滚动 / 点按 / 长按就都不再响应。按下发出去之后，不管手势怎么结束（抬手、被捏合 / 选区抢走、视图重启），finally 里都补抬起。
            .pointerInput(renderer, controller, scroller) {
                val mouse = controller.mouse
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val (downCol, downRow) = cellAt(down.position)
                    scroller.anchorCol = downCol
                    scroller.anchorRow = downRow
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            val dx = change.position.x - down.position.x
                            val dy = change.position.y - down.position.y
                            if (!mouse.pressed) {
                                // 抬手了、别人（手柄 / 捏合 / 滚动 / 长按选词）认领了、竖着走了：这次不是鼠标拖动
                                if (!change.pressed || change.isConsumed || dragging) break
                                if (abs(dy) > viewConfiguration.touchSlop && abs(dy) >= abs(dx)) break
                                if (abs(dx) <= viewConfiguration.touchSlop) continue
                                if (keyboardNow != KeyboardPhase.Open || state.selection != null || downRow < 0) break
                                if (!mouse.press(downCol, downRow)) break
                                // 这次手势不再判捏合
                                pinch.giveUp()
                            }
                            val (c, r) = cellAt(change.position)
                            mouse.move(c, r)
                            // 被捏合整个吃掉了（另一根手指落下前就在判）：到此为止
                            val taken = change.isConsumed
                            change.consume()
                            if (!change.pressed || taken) break
                        }
                    } finally {
                        mouse.release()
                    }
                }
            }
            .pointerInput(renderer, controller) {
                detectTapGestures(
                    // 每次落指先清掉上一次留下的标记：长按后拖过的那次抬手不算点按，标记没人清，会把下一次点按吞掉
                    onPress = {
                        selectingFromLongPress[0] = false
                        pressAt[0] = it.x
                        pressAt[1] = it.y
                    },
                    onTap = { pos ->
                        // 点一下：退出选择态 / 开关键盘 / 鼠标点击，三选一（键盘关着时只会是打开键盘，不向会话写字节）
                        val mouse = controller.mouse.reporting
                        val (c, r) = cellAt(pos)
                        // detectTapGestures 只在手指出了终端区才作废：横着划一下（竖着划被滚动吃掉了）也会走到这里，按「挪开了」处理
                        val moved = hypot(pos.x - pressAt[0], pos.y - pressAt[1]) > viewConfiguration.touchSlop
                        val action = TerminalTap.decide(selectingFromLongPress[0], moved, state.selection != null, keyboardNow, mouse)
                        TerminalTap.perform(action, state, controller, c, r, keyboardTap)
                    },
                )
            }
            .pointerInput(renderer, controller) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { pos ->
                        // 手指按在手柄上不动，这里也会等到长按：那是在拖手柄，不重新选词
                        if (!dragging) {
                            // 长按选择开始了：这次手势不再判捏合（另一根手指落下来也不会把选择打断）
                            pinch.giveUp()
                            selectingFromLongPress[0] = true
                            val (c, r) = cellAt(pos)
                            val word = synchronized(controller.lock) {
                                controller.emulator.screen.wordAt(c, r, controller.columns, controller.rows)
                            }
                            drag.end = null
                            drag.word = word
                            drag.x = pos.x
                            drag.y = pos.y
                            drag.dx = 0f
                            drag.dy = 0f
                            drag.moved = false
                            select(word)
                            dragging = true
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                    },
                    onDrag = { change, _ ->
                        if (dragging && drag.end == null) {
                            change.consume()
                            drag.x = change.position.x
                            drag.y = change.position.y
                            drag.moved = true
                            dragSelection()
                        }
                    },
                    onDragEnd = { if (drag.end == null) dragging = false },
                    onDragCancel = { if (drag.end == null) dragging = false },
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
                if (sel != null) for (end in SelectionEnd.entries) {
                    val h = selectionHandle(
                        sel, end, sp, renderer.cellWidth, renderer.cellHeight, size.width.toInt(), size.height.toInt(), handleRadius,
                    ) ?: continue
                    drawCircle(handleColor, handleRadius, Offset(h.cx, h.cy))
                    drawRect(handleColor, Offset(min(h.cx, h.tipX), min(h.cy, h.tipY)), Size(handleRadius, handleRadius))
                }
                controller.onFrameDrawn()
            },
    )
    val shown = state.selection
    if (selectionActions != null && shown != null && !dragging) {
        // 只选了一格空白（长按在空地方）：没有可复制的东西，浮层上只留「全选」「粘贴」
        val hasText = remember(shown) { shown.startRow != shown.endRow || !state.selectedText(controller).isNullOrBlank() }
        val gap = with(density) { BAR_GAP.roundToPx() }
        SelectionToolbar(
            hasText = hasText,
            onCopy = { if (state.selectedText(controller)?.let(selectionActions.copy) != false) state.selection = null },
            onSelectAll = {
                state.selection = synchronized(controller.lock) {
                    controller.emulator.screen.selectAll(controller.columns, controller.rows)
                }
            },
            onPaste = selectionActions.paste,
            onShare = { if (state.selectedText(controller)?.let(selectionActions.share) != false) state.selection = null },
            // 位置在摆放阶段算：滚动 / 选区变化只重新摆放，不重组
            modifier = Modifier.layout { measurable, constraints ->
                val bar = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    val at = state.selection?.let {
                        toolbarPosition(
                            it, state.scrollPx, renderer.cellWidth, renderer.cellHeight, constraints.maxWidth, constraints.maxHeight,
                            bar.width, bar.height, gap.toFloat(), handleRadius,
                        )
                    }
                    if (at != null) bar.place(at)
                }
            },
        )
    }
    }
}

/**
 * 选区旁边的浮层。用反色（深色主题下是浅底、浅色主题下是深底），压在终端上一眼能看见；
 * 自己是一个指针节点，按在按钮之间的缝上也不会漏到下面的终端去。按钮带文字和 Button 角色，读屏逐个能读到。
 */
@Composable
private fun SelectionToolbar(
    hasText: Boolean,
    onCopy: () -> Unit,
    onSelectAll: () -> Unit,
    onPaste: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier
            .shadow(6.dp, shape)
            .clip(shape)
            .background(MaterialTheme.colorScheme.inverseSurface)
            .pointerInput(Unit) {},
    ) {
        if (hasText) ToolbarButton(R.string.term_copy, onCopy)
        ToolbarButton(R.string.term_select_all, onSelectAll)
        ToolbarButton(R.string.term_paste, onPaste)
        if (hasText) ToolbarButton(R.string.term_share, onShare)
    }
}

@Composable
private fun ToolbarButton(label: Int, onClick: () -> Unit) {
    Box(
        Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            tx(label),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.inverseOnSurface,
            maxLines = 1,
        )
    }
}

/** 手柄画出来的半径（直径 20dp）。 */
private val HANDLE_RADIUS = 10.dp

/** 手柄的触摸热区边长：比画出来的大，好抓。 */
private val HANDLE_TOUCH = 48.dp

/** 拖选区时，手指离内容区上 / 下边这么近就开始自动滚动。 */
private val EDGE_ZONE = 32.dp

/** 浮层与选区之间的空隙。 */
private val BAR_GAP = 8.dp
