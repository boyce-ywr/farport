package com.ywr.farport.core.keyboard

import android.os.SystemClock
import androidx.compose.animation.core.animate
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 按下预览气泡。 */
internal class Preview(val slot: Slot, val label: String)

/** 长按备选 / Newline 菜单。 */
internal class Popup(val slot: Slot, val labels: List<String>, var selected: Int) {
    var box: AltPopup? = null
}

/** 连发计数气泡（`← ×14`）。 */
internal class Badge(val slot: Slot, val label: String)

/**
 * 面板的触摸逻辑：把手指的落下 / 移动 / 抬起变成「哪个键生效了」。坐标都是 dp（面板左上角为原点）。
 *
 * - 普通键：抬手生效；手指滑出键帽 12dp 以外就作废。另一根手指落下时，先按着的那个键立刻生效（双手快打不丢字、不乱序）。
 * - 修饰键：按下就算一次点击；手指不抬、另一根手指点别的键 = 按住同按。
 * - 会连发的键：按下立刻发一次，350 ms 后每 50 ms 一次，滑出键帽或抬手即停。
 * - 有备选的键、Newline：按住 300 ms 弹气泡，不抬手横滑选，松手才输入。
 * - 符号行：横滑翻页（跟手，松手吸附）；竖向先动了 12dp 就不算。
 */
internal class PanelEngine(
    private val scope: CoroutineScope,
    val state: KeyboardState,
    /** 单调时钟（毫秒）。 */
    private val now: () -> Long = SystemClock::uptimeMillis,
    /** 符号行松手后滑到位的动画：从第一个值到第二个值，每一帧回调一次。单测里换成一步到位的。 */
    private val glide: suspend (Float, Float, (Float) -> Unit) -> Unit = { from, to, step -> animate(from, to) { v, _ -> step(v) } },
) {
    lateinit var layout: PanelLayout
    var sink: KeySink? = null
    var options: PanelOptions = PanelOptions()
    var haptic: () -> Unit = {}

    /** 各格文字的宽度（dp），气泡排版用；由界面按实际字体量好给进来。 */
    var measure: (labels: List<String>) -> List<Float> = { l -> l.map { it.length * 10f } }

    /** 每次要重画时 +1（界面在 draw 阶段读它）。 */
    var tick by mutableIntStateOf(0)
        private set

    /** 符号行跟手 / 吸附时的横向位移（dp）。 */
    var stripDx by mutableFloatStateOf(0f)
        private set

    var preview: Preview? = null
        private set
    var popup: Popup? = null
        private set
    var badge: Badge? = null
        private set

    private enum class Mode { Press, Repeat, Popup, StripDrag, Dots, Dead }

    private class Touch(val slot: Slot?, val x0: Float, val y0: Float, var mode: Mode) {
        var job: Job? = null
        var popup: Popup? = null
        var popupX = 0f
        var moved = false
        var chord: Chord? = null
        var x = x0
        val velocity = VelocityTracker()
    }

    private val touches = HashMap<Long, Touch>()
    private var previewJob: Job? = null
    private var settleJob: Job? = null

    fun pressed(key: PanelKey): Boolean = touches.values.any { it.slot?.key === key && (it.mode == Mode.Press || it.mode == Mode.Repeat || it.mode == Mode.Popup) }

    fun down(id: Long, x: Float, y: Float) {
        val s = sink ?: return
        val onStrip = y < layout.dotsBottom
        // 符号行正在吸附的那一小段不接新的落指（位置对不上）
        if (onStrip && stripDx != 0f) return
        val slot = layout.hit(x, y)
        if (slot == null) {
            if (layout.hitsDots(y)) touches[id] = Touch(null, x, y, Mode.Dots)
            return
        }
        // 另一个键还按着：让它先生效，保证顺序
        for (o in touches.values) if (o.mode == Mode.Press && o.slot?.key?.kind != KeyKind.Mod) commit(o)
        val key = slot.key
        val t = Touch(slot, x, y, Mode.Press)
        touches[id] = t
        haptic()
        when {
            key.kind == KeyKind.Mod -> key.mod?.let { state.mods.down(it, now()) }
            // 符号行上会连发的键（第 3 页的 PgUp / PgDn / Del）：落指时还分不清是点它还是横滑翻页，
            // 所以不在按下时发——抬手发一次，或者按住不动到了连发的起点再开始发
            key.repeats && onStrip -> t.job = scope.launch {
                delay(KeyTiming.REPEAT_DELAY_MS)
                if (t.mode == Mode.Press) repeat(t, slot, s, firstNow = true)
            }
            key.repeats -> {
                t.job = scope.launch { repeat(t, slot, s, firstNow = false) }
                t.mode = Mode.Repeat
                t.chord = state.fire(key, s, options, now())
            }
            else -> {
                if (key.previews) showPreview(slot)
                val labels = when {
                    key.kind == KeyKind.Newline -> options.newlineMenu
                    else -> Alternates.of(key).map { it.label }
                }
                if (labels.isNotEmpty()) t.job = scope.launch {
                    delay(KeyTiming.LONG_PRESS_MS)
                    openPopup(t, slot, labels, if (key.kind == KeyKind.Newline) options.newlineChoice.coerceIn(labels.indices) else 0)
                }
            }
        }
        tick++
    }

    /** 连发循环。[firstNow]：进来先发一次（符号行上的键等到这时才发第一次），否则第一次已经在按下时发过了。 */
    private suspend fun repeat(t: Touch, slot: Slot, s: KeySink, firstNow: Boolean) {
        val key = slot.key
        var n = 1
        if (firstNow) {
            t.mode = Mode.Repeat
            t.chord = state.fire(key, s, options, now())
            tick++
            delay(KeyTiming.REPEAT_INTERVAL_MS)
        } else {
            delay(KeyRepeat.fireAt(1))
        }
        while (true) {
            state.fire(key, s, options, now(), t.chord)
            n++
            badge = Badge(slot, repeatLabel(key) + " ×" + n)
            tick++
            delay(KeyTiming.REPEAT_INTERVAL_MS)
        }
    }

    private fun showPreview(slot: Slot) {
        previewJob?.cancel()
        preview = Preview(slot, KeyboardState.preview(slot.key, state.mods.chord()))
    }

    private fun hidePreview(linger: Boolean) {
        previewJob?.cancel()
        if (!linger) {
            preview = null
            return
        }
        previewJob = scope.launch {
            delay(KeyTiming.PREVIEW_LINGER_MS)
            preview = null
            tick++
        }
    }

    private fun openPopup(t: Touch, slot: Slot, labels: List<String>, selected: Int) {
        if (t.mode != Mode.Press) return
        val p = Popup(slot, labels, selected)
        p.box = AltPopup.layout(slot, measure(labels), selected, layout.width)
        t.mode = Mode.Popup
        t.popup = p
        t.popupX = t.x
        t.moved = false
        popup = p
        hidePreview(linger = false)
        haptic()
        tick++
    }

    fun move(id: Long, x: Float, y: Float, uptimeMs: Long, xPx: Float) {
        val t = touches[id] ?: return
        t.x = x
        t.velocity.addPosition(uptimeMs, androidx.compose.ui.geometry.Offset(xPx, 0f))
        val slot = t.slot
        when (t.mode) {
            Mode.Press, Mode.Dots -> {
                val strip = slot == null || slot.y < layout.dotsTop
                if (strip) {
                    when (StripPager.classify(x - t.x0, y - t.y0)) {
                        StripPager.Gesture.Swipe -> {
                            t.job?.cancel()
                            hidePreview(linger = false)
                            t.mode = Mode.StripDrag
                            settleJob?.cancel()
                            stripDx = StripPager.dragOffset(state.page, PanelKeys.PAGES, x - t.x0)
                        }
                        StripPager.Gesture.NotSwipe -> kill(t)
                        StripPager.Gesture.Undecided -> {}
                    }
                } else if (slot.key.kind != KeyKind.Mod && slot.distance2(x, y) > CANCEL_DP * CANCEL_DP) {
                    kill(t)
                }
            }
            Mode.Repeat -> if (slot != null && !KeyRepeat.stillOn(slot, x, y)) kill(t)
            Mode.Popup -> t.popup?.let { p ->
                val box = p.box ?: return
                val (sel, moved) = AltPopup.selection(box, p.selected, t.moved, t.popupX, x)
                t.moved = moved
                p.selected = sel
            }
            Mode.StripDrag -> stripDx = StripPager.dragOffset(state.page, PanelKeys.PAGES, x - t.x0)
            Mode.Dead -> {}
        }
        tick++
    }

    fun up(id: Long, x: Float, density: Float) {
        val t = touches.remove(id) ?: return
        val s = sink
        when (t.mode) {
            Mode.Press -> if (t.slot?.key?.kind == KeyKind.Mod) t.slot.key.mod?.let(state.mods::up) else commit(t)
            Mode.Repeat -> {
                t.job?.cancel()
                badge = null
            }
            Mode.Popup -> {
                val p = t.popup
                val key = t.slot?.key
                if (p != null && key != null && s != null) {
                    if (key.kind == KeyKind.Newline) s.newlineMode(p.selected)
                    else Alternates.of(key).getOrNull(p.selected)?.let { state.fireAlternate(it, s) }
                }
                popup = null
            }
            Mode.StripDrag -> settle(x - t.x0, t.velocity.calculateVelocity().x / density)
            Mode.Dots -> state.page = StripPager.tapped(state.page, PanelKeys.PAGES, layout.dotAt(x, state.page, PanelKeys.PAGES))
            Mode.Dead -> {}
        }
        tick++
    }

    /** 系统把手势拿走了（比如边缘返回）：全部作废，什么都不发。 */
    fun cancel() {
        for (t in touches.values) {
            t.job?.cancel()
            if (t.slot?.key?.kind == KeyKind.Mod) t.slot.key.mod?.let(state.mods::up)
        }
        touches.clear()
        popup = null
        badge = null
        hidePreview(linger = false)
        if (stripDx != 0f) settle(0f, 0f)
        tick++
    }

    private fun commit(t: Touch) {
        t.job?.cancel()
        t.mode = Mode.Dead
        val slot = t.slot ?: return
        sink?.let { state.fire(slot.key, it, options, now()) }
        if (slot.key.previews) hidePreview(linger = true)
    }

    private fun kill(t: Touch) {
        t.job?.cancel()
        if (t.mode == Mode.Repeat) badge = null
        if (t.slot?.key?.previews == true) hidePreview(linger = false)
        t.mode = Mode.Dead
    }

    /** 符号行松手：吸到目标页。 */
    private fun settle(dx: Float, velocity: Float) {
        val from = state.page
        val to = StripPager.settle(from, PanelKeys.PAGES, dx, velocity)
        val end = if (to == from) 0f else if (to > from) -layout.width else layout.width
        settleJob?.cancel()
        settleJob = scope.launch {
            try {
                glide(stripDx, end) { stripDx = it }
            } finally {
                state.page = to
                stripDx = 0f
            }
        }
    }

    /** 读屏的「点按」动作（没有触摸事件）：这个键生效一次。 */
    fun click(key: PanelKey) {
        val s = sink ?: return
        state.fire(key, s, options, now())
    }

    fun clickAlternate(key: PanelKey, index: Int) {
        val s = sink ?: return
        if (key.kind == KeyKind.Newline) s.newlineMode(index) else Alternates.of(key).getOrNull(index)?.let { state.fireAlternate(it, s) }
    }

    fun nextPage() {
        state.page = (state.page + 1) % PanelKeys.PAGES
    }

    companion object {
        /** 手指滑出键帽这么远（dp）这次按键就作废。 */
        const val CANCEL_DP = 12f

        fun repeatLabel(key: PanelKey): String = when (key.fn) {
            Fn.Left -> "←"
            Fn.Right -> "→"
            Fn.Up -> "↑"
            Fn.Down -> "↓"
            Fn.Backspace -> "⌫"
            else -> key.label
        }
    }
}
