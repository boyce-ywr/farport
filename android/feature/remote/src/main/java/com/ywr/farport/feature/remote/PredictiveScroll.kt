package com.ywr.farport.feature.remote

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/*
 * 预测滚动（跟手）：双指滑动时先把本地已有的画面按手指位移 1:1 平移，不等远端出帧；远端的帧到了以真实帧为准。
 * 只对「一格滚多少像素已知」的远端开（macOS 屏幕共享：一格 = 1 像素），见 docs/vnc-scroll/README.md「预测滚动」。
 * 默认关（owner 真机反馈：适应模式下整屏平移 + 上一帧填条带，看起来是「整个页面被拖着走、底下还多一份」）；
 * 打开后也只在放大时用屏幕外本来就有的位图平移，适应模式不平移，见 [PredictiveScroll.active] / [PredictiveScroll.limits]。
 *
 * 单位一律是**远端像素**，正 = 内容向下移（手指向下、滚轮向上 / 按钮 4）。三个累计量：
 *   sent       已经发出（含排队）的滚动量            —— 主线程（手势 / 惯性）
 *   confirmed  远端画面里已经看到的滚动量            —— 解码线程每帧检测（ScrollShiftDetector），随位图一起发布
 *   writtenOff 远端迟迟不认、本地认账放弃的部分      —— 主线程（到页顶 / 页底时远端根本不会滚）
 * 未确认量（文档里的 pendingShift）U = sent − confirmed − writtenOff，画面平移 D = clamp(U, 下限, 上限)。
 *
 * 为什么不会「滚两倍」：显示位置 = 帧里的位置 + D。帧到了、里面多滚了 c，U 同时少 c，D 少 c（没撞上限时），
 * 显示位置不变；U 归零那一帧 D 也正好归零。
 */

/**
 * 远端一帧里内容上下移了多少：比较前后两帧在同几列上的像素，投票找位移。纯计算，单测覆盖。
 *
 * 不按单个像素比（低画质 16 位色下文字只有几种颜色，同一列里同色像素几十上百个，没有位置信息），
 * 而是按「竖直方向连续 [WINDOW] 个像素」这一小段的指纹比：一段里只要有文字笔画，指纹在整列里基本唯一。
 */
object ScrollShiftDetector {
    /** 一段多长（像素）。 */
    const val WINDOW = 16

    /** 同一个指纹在旧列里出现太多次（重复的背景条纹）就不拿来投票。 */
    private const val MAX_SAME = 3

    /**
     * [old] / [new]：同几列（x 相同）的像素，每列一个 IntArray（从上到下）。返回内容向下移了几像素
     * （new[y] = old[y − s]）；这几列根本没变返回 0；变了但认不出是平移（动画、换画质的整屏重发……）返回 null。
     * 只在 ±[maxShift] 里找。
     */
    fun detect(old: Array<IntArray>, new: Array<IntArray>, maxShift: Int): Int? {
        require(old.size == new.size)
        if (old.isEmpty() || maxShift <= 0) return null
        val votes = IntArray(2 * maxShift + 1)
        var changed = 0
        for (c in old.indices) {
            val o = old[c]
            val n = new[c]
            val h = min(o.size, n.size)
            if (h < WINDOW) continue
            val ho = hashes(o, h)
            val hn = hashes(n, h)
            // 旧列里「有内容」（不是一整段纯色）的段按指纹建索引
            val index = HashMap<Long, IntArrayList>()
            for (y in ho.indices) if (ho[y] != FLAT) index.getOrPut(ho[y]) { IntArrayList() }.add(y)
            for (y in hn.indices) {
                if (hn[y] == FLAT || hn[y] == ho[y]) continue
                changed++
                val ys = index[hn[y]] ?: continue
                if (ys.size > MAX_SAME) continue
                for (i in 0 until ys.size) {
                    val s = y - ys[i]
                    if (s != 0 && s in -maxShift..maxShift) votes[s + maxShift]++
                }
            }
        }
        if (changed < MIN_CHANGED) return 0
        var best = 0
        for (i in votes.indices) if (votes[i] > votes[best]) best = i
        val top = votes[best]
        var second = 0
        for (i in votes.indices) if (abs(i - best) > 1 && votes[i] > second) second = votes[i]
        // 真平移：变了的段里相当一部分投给同一个位移（新露出来的那几行没处投），且远多于别的位移
        if (top < MIN_VOTES || top * 5 < changed || top < second * 3) return null
        return best - maxShift
    }

    /** 每个起点 y 的一段（y..y+WINDOW）的指纹；整段纯色记作 [FLAT]。 */
    private fun hashes(a: IntArray, h: Int): LongArray {
        val out = LongArray(h - WINDOW + 1)
        for (y in out.indices) {
            var flat = true
            var v = 1125899906842597L
            val first = a[y]
            for (k in 0 until WINDOW) {
                val p = a[y + k]
                if (p != first) flat = false
                v = v * 1099511628211L + p
            }
            out[y] = if (flat) FLAT else v
        }
        return out
    }

    private const val FLAT = Long.MIN_VALUE
    private const val MIN_CHANGED = 8
    private const val MIN_VOTES = 12
}

/** 不装箱的 int 列表（检测器的颜色索引用）。 */
internal class IntArrayList {
    private var a = IntArray(4)
    var size = 0
        private set

    fun add(v: Int) {
        if (size == a.size) a = a.copyOf(size * 2)
        a[size++] = v
    }

    operator fun get(i: Int): Int = a[i]
}

/**
 * 解码线程这一侧：每帧取几列像素和上一帧比，算出这一帧确认了多少滚动，累加进 [confirmed]。纯逻辑（像素由调用方取），单测覆盖。
 *
 * 取样列围绕滚轮落点（[columnX]，主线程在发滚轮时设），一次滑动里不变；上一帧的列缓存着，落点变了就由调用方从上一帧的位图里补取。
 */
class ScrollConfirmer(
    private val columns: Int = 12,
    private val spacing: Int = 28,
) {
    /** 滚轮落点（远端 x）；主线程写。 */
    @Volatile var columnX = -1

    /** 这个时刻之前发过滚轮（System.nanoTime）；之后的一小段时间里才做检测，平时不花这份 CPU。主线程写。 */
    @Volatile var armedUntilNanos = 0L

    /**
     * 远端滚动位置只可能落在「发出过的累计量」的范围里（到边时更少）：检测结果超出 [envLo, envHi] 一律不认，
     * 防止画面里别的动画被误当成滚动。主线程写。
     */
    @Volatile var envLo = 0L
    @Volatile var envHi = 0L

    /** 远端画面里已经看到的滚动累计（解码线程写，随帧快照发布）。 */
    var confirmed = 0L
        private set

    private var cacheX = -1
    private var cache: Array<IntArray>? = null

    /** 围绕 [x] 的取样列（钳在 [0, width)，去重）。 */
    fun columnsFor(x: Int, width: Int): IntArray {
        val half = columns / 2
        return (0 until columns).map { (x + (it - half) * spacing).coerceIn(0, width - 1) }.distinct().toIntArray()
    }

    /**
     * 每帧（解码线程，帧缓冲锁内）调一次。[sampleNew] 从这一帧取列，[sampleOld] 从上一帧（还没被覆盖的显示位图）取列。
     * 返回这一帧确认的位移（没在预测 / 认不出时为 null），并已累加进 [confirmed]。
     */
    fun onFrame(
        width: Int,
        height: Int,
        nowNanos: Long,
        sampleNew: (IntArray) -> Array<IntArray>,
        sampleOld: (IntArray) -> Array<IntArray>,
    ): Int? {
        val x = columnX
        if (x < 0 || width <= 0 || height <= 0) return null
        val xs = columnsFor(x, width)
        val fresh = sampleNew(xs)
        val armed = nowNanos - armedUntilNanos < 0
        var result: Int? = null
        if (armed) {
            val old = if (cacheX == x && cache?.size == xs.size && cache?.firstOrNull()?.size == height) cache else sampleOld(xs)
            if (old != null) {
                val s = ScrollShiftDetector.detect(old, fresh, (height * 6 / 10).coerceAtLeast(1))
                if (s != null && s != 0) {
                    val after = confirmed + s
                    if (after in (envLo - SLACK)..(envHi + SLACK)) {
                        confirmed = after
                        result = s
                    }
                } else if (s == 0) {
                    result = 0
                }
            }
        }
        cacheX = x
        cache = fresh
        return result
    }

    /** 换了帧缓冲（改分辨率 / 重连）：缓存作废；已确认的累计量保留（与主线程的 sent 对账）。 */
    fun resetCache() {
        cacheX = -1
        cache = null
    }

    private companion object {
        const val SLACK = 2L
    }
}

/**
 * 主线程这一侧：手势发了多少、远端认了多少，算出这一帧画面该平移多少。纯逻辑（时间由调用方给），单测覆盖。
 *
 * - [onSent]：手势 / 惯性每发一批滚轮调一次（与发出去的格数同一个数，惯性也走这里，手上和远端不会对不上）
 * - [shift]：画每一帧时调，[confirmed] 必须来自**与这一帧位图同一份快照**，否则会在帧到达那一瞬间重复滚动或回弹
 * - 平移不超过 [lower]..[upper]（由 [limits] 按「只用屏外位图；允许上一帧填充时再加不超过可见高度 20% 的空条」算）；超出部分照样记账，
 *   反向滑动先抵消它
 * - 远端 [settleMs] 内既没有新的确认、我们也没再发：认为它不会滚了（到页顶 / 页底），未确认的部分认账，平移在 [fadeMs] 内淡回 0；
 *   之后迟到的确认先抵掉认账的部分，不会让画面反向
 */
class PredictiveScroll(
    private val settleMs: Long = 600,
    private val fadeMs: Long = 120,
) {
    var sent = 0L
        private set
    private var writtenOff = 0L

    /**
     * 不是我们发的滚动（外接鼠标、远端页面自己在动……）被确认进来的部分：只跟着挪坐标，不算进未确认量，
     * 否则会凭空出现一个反向平移，把远端真实的滚动「拽回去」。
     */
    private var foreign = 0L
    private var seenConfirmed = 0L
    private var lastActivity = Long.MIN_VALUE / 4
    private var fadeFrom = 0f
    private var fadeAt = Long.MIN_VALUE / 4

    /** 远端位置（[ScrollConfirmer.confirmed] 的坐标）可能落到的范围，交给解码线程过滤误检。 */
    var envLo = 0L
        private set
    var envHi = 0L
        private set

    /** 发出了 [px]（远端像素，带方向）。 */
    fun onSent(px: Long, nowMs: Long, confirmed: Long) {
        if (px == 0L) return
        if (unconfirmed(confirmed) == 0L) {
            // 上一段已经对平了：范围从远端当前位置重新起算
            envLo = confirmed
            envHi = confirmed
        }
        sent += px
        // 远端位置（confirmed 的坐标）= 发出的累计 − 认账掉的
        val at = sent + foreign - writtenOff
        envLo = min(envLo, at)
        envHi = max(envHi, at)
        lastActivity = nowMs
    }

    fun unconfirmed(confirmed: Long): Long = sent + foreign - confirmed - writtenOff

    /** 这一帧的平移（远端像素）。 */
    fun shift(confirmed: Long, nowMs: Long, lower: Float, upper: Float): Float {
        if (confirmed != seenConfirmed) {
            seenConfirmed = confirmed
            lastActivity = max(lastActivity, nowMs)
        }
        // 远端位置跑出了「我们发过的范围」：多出来的是别人滚的，整体平移坐标
        val inside = confirmed.coerceIn(envLo, envHi)
        if (inside != confirmed) {
            val f = confirmed - inside
            foreign += f
            envLo += f
            envHi += f
        }
        var u = sent + foreign - confirmed - writtenOff
        // 认账之后迟到的确认：先抵掉认账的那部分
        if (writtenOff != 0L && u != 0L && (u > 0) != (writtenOff > 0)) {
            val k = min(abs(u), abs(writtenOff))
            writtenOff -= if (writtenOff > 0) k else -k
            u = sent + foreign - confirmed - writtenOff
        }
        if (u != 0L && nowMs - lastActivity >= settleMs) {
            fadeFrom = clamp(u, lower, upper) + fade(nowMs)
            fadeAt = nowMs
            writtenOff += u
            u = 0L
        }
        return clamp(u, lower, upper) + fade(nowMs)
    }

    /** 认账后的平移正在淡回 0（要逐帧重绘）。 */
    fun fading(nowMs: Long): Boolean = fadeFrom != 0f && nowMs - fadeAt < fadeMs

    /** 还要多久做一次「远端是不是不滚了」的检查（毫秒）；没有未确认量时为 null。 */
    fun settleCheckInMs(confirmed: Long, nowMs: Long): Long? =
        if (unconfirmed(confirmed) == 0L) null else (lastActivity + settleMs - nowMs).coerceAtLeast(1L)

    /** 换了连接 / 帧缓冲：从对齐状态重新开始（[confirmed] = 快照里当前的确认累计）。 */
    fun reset(confirmed: Long) {
        sent = confirmed
        writtenOff = 0L
        foreign = 0L
        seenConfirmed = confirmed
        envLo = confirmed
        envHi = confirmed
        fadeFrom = 0f
        fadeAt = Long.MIN_VALUE / 4
    }

    private fun fade(nowMs: Long): Float {
        val dt = nowMs - fadeAt
        if (dt >= fadeMs || fadeFrom == 0f) return 0f
        val k = 1f - dt.toFloat() / fadeMs
        return fadeFrom * k * k
    }

    private fun clamp(u: Long, lower: Float, upper: Float): Float = u.toFloat().coerceIn(min(lower, 0f), max(upper, 0f))

    companion object {
        /** 「预测滚动（跟手）」的默认值：关（滚动量 1:1 修好后主诉已解决，预测滚动留给延迟特别高的链路自己开）。 */
        const val DEFAULT_ENABLED = false

        /** 「允许用上一帧填充」的默认值：关（填出来的就是重复内容）。 */
        const val DEFAULT_STALE_FILL = false

        /** 「允许用上一帧填充」打开时，空出来的条带最多占可见画面高度的比例。 */
        const val MAX_STRIP = 0.2f

        /**
         * 此刻该不该预测：设置打开 + 一格多少像素已知（macOS）+ **不是适应模式**。
         * 适应模式下整幅远端桌面都在屏幕里、位图没有屏幕外的部分，平移只能拿上一帧伪造内容（owner 真机反馈「整个页面被拖着走、底下还多一份」），
         * 所以不管两个开关怎么设都不预测，账上也不记。
         */
        fun active(enabled: Boolean, wheelKnown: Boolean, mode: ZoomMode): Boolean =
            enabled && wheelKnown && mode != ZoomMode.Fit

        /**
         * 平移的上下限（远端像素）：画面在屏幕上从 [offsetY] 起、高 [contentH]·[scale]，屏幕（视图）高 [viewH]。
         * 只用位图里本来就有、但在屏幕外的部分（放大时有）；[staleFill]（「允许用上一帧填充」）打开时，
         * 用完之后再允许空出最多 [MAX_STRIP] × 可见高度的条带（由上一帧填）。返回 (下限 ≤ 0, 上限 ≥ 0)。
         */
        fun limits(offsetY: Float, contentH: Int, scale: Float, viewH: Float, staleFill: Boolean): Pair<Float, Float> {
            if (scale <= 0f || contentH <= 0 || viewH <= 0f) return 0f to 0f
            val top = offsetY
            val bottom = offsetY + contentH * scale
            val visTop = max(top, 0f)
            val visBottom = min(bottom, viewH)
            val visH = visBottom - visTop
            if (visH <= 0f) return 0f to 0f
            val strip = if (staleFill) MAX_STRIP * visH else 0f
            val up = (visTop - top + strip) / scale          // 内容向下移：上面空出来
            val down = (bottom - visBottom + strip) / scale  // 内容向上移：下面空出来
            return -down to up
        }

        /** 平移 [shiftScreen]（屏幕像素）后空出来的条带高度（屏幕像素）。 */
        fun stripPx(offsetY: Float, contentH: Int, scale: Float, viewH: Float, shiftScreen: Float): Float {
            val top = offsetY
            val bottom = offsetY + contentH * scale
            val visTop = max(top, 0f)
            val visBottom = min(bottom, viewH)
            return when {
                shiftScreen > 0f -> max(0f, top + shiftScreen - visTop)
                shiftScreen < 0f -> max(0f, visBottom - (bottom + shiftScreen))
                else -> 0f
            }.coerceAtMost(max(0f, visBottom - visTop))
        }

        /**
         * 平移 [shiftScreen]（屏幕像素）时这一帧怎么合成：只在远端画面原来占的那段屏幕 [visTop, visBottom) 里画，
         * 平移后的位图盖不到的条带——[staleFill] 打开时用上一帧（不平移的位图）原样填，否则留空（底色）。
         * 画布按这个画，单测按这个逐行合成断言「没有重复内容」。按顺序回调 [layer]（后画的盖前面的）：
         * 屏幕上 [top, bottom) 这一段画「整幅位图向下平移 dy 屏幕像素」后的样子，stale = 上一帧填的条带。
         * inline：画每一帧都走这里，不分配对象。
         */
        inline fun bands(
            offsetY: Float, contentH: Int, scale: Float, viewH: Float, shiftScreen: Float, staleFill: Boolean,
            layer: (top: Float, bottom: Float, dy: Float, stale: Boolean) -> Unit,
        ) {
            val top = offsetY
            val bottom = offsetY + contentH * scale
            val visTop = max(top, 0f)
            val visBottom = min(bottom, viewH)
            if (visBottom <= visTop) return
            val strip = if (staleFill) stripPx(offsetY, contentH, scale, viewH, shiftScreen) else 0f
            if (strip > 0f) {
                val sTop = if (shiftScreen > 0f) visTop else visBottom - strip
                layer(sTop, sTop + strip, 0f, true)
            }
            val mainTop = max(visTop, top + shiftScreen)
            val mainBottom = min(visBottom, bottom + shiftScreen)
            if (mainBottom > mainTop) layer(mainTop, mainBottom, shiftScreen, false)
        }
    }
}
