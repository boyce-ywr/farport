package com.ywr.farport.feature.remote

import com.ywr.farport.core.base.fmt
import com.ywr.farport.core.base.tx

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt

/** 触摸怎么变成远端指针。 */
enum class PointerMode(private val labelRes: Int) {
    /** 单指滑动 = 相对移动指针（带加速），轻点 = 在指针处单击。手感接近笔记本触摸板 / 主流远控 App。默认。 */
    Trackpad(R.string.remote_pointer_trackpad),

    /** 点哪儿就点哪儿；单指拖动 = 按住左键拖。 */
    Direct(R.string.remote_pointer_direct),
    ;

    val label: String get() = tx(labelRes)
}

/**
 * 触摸板模式的换算：手指在屏幕上移动的像素 → 远端指针移动的像素。纯计算，单测覆盖。
 *
 * - 先把屏幕像素换成「屏幕上看起来移动了多少」的远端像素：除以视口缩放 [scale]（适应模式下 1080p 缩到 0.5 倍时，
 *   手指走 100 px，指针在屏幕上也走 100 px，即远端 200 px）
 * - 再乘加速增益 [gain]：慢速精确（1.0 倍）、快速长距离（最多 [MAX_GAIN] 倍），中间按速度线性过渡
 */
object TrackpadMath {
    /** 低于这个速度（dp/ms）不加速：精确点按小目标。 */
    const val SLOW_DP_PER_MS = 0.15f

    /** 高于这个速度达到最大增益。 */
    const val FAST_DP_PER_MS = 1.6f
    const val MAX_GAIN = 2.8f

    fun gain(speedDpPerMs: Float): Float = when {
        speedDpPerMs <= SLOW_DP_PER_MS -> 1f
        speedDpPerMs >= FAST_DP_PER_MS -> MAX_GAIN
        else -> 1f + (MAX_GAIN - 1f) * (speedDpPerMs - SLOW_DP_PER_MS) / (FAST_DP_PER_MS - SLOW_DP_PER_MS)
    }

    /**
     * 一次 MOVE 的换算：[dx]/[dy] 屏幕像素、[dtMs] 距上一次的毫秒数、[density] 屏幕密度、[scale] 视口缩放。
     * 返回远端像素的位移（浮点，由调用方累积，避免慢速时小数被截掉走不动）。
     */
    fun delta(dx: Float, dy: Float, dtMs: Float, density: Float, scale: Float): Pair<Float, Float> {
        val distDp = hypot(dx, dy) / density
        val speed = if (dtMs <= 0f) 0f else distDp / dtMs
        val g = gain(speed) / scale.coerceAtLeast(0.01f)
        return dx * g to dy * g
    }
}

/** 触摸板模式下的远端指针位置（远端像素，浮点累积；输出时取整并钳在帧缓冲内）。 */
class TrackpadCursor {
    var x = 0f
        private set
    var y = 0f
        private set
    private var w = 0
    private var h = 0

    /** 帧缓冲尺寸变了（连上 / 远端改分辨率）：第一次放在中间，之后按比例保持。 */
    fun setBounds(width: Int, height: Int) {
        if (width == w && height == h) return
        if (w <= 0 || h <= 0) {
            x = width / 2f
            y = height / 2f
        } else {
            x = x * width / w
            y = y * height / h
        }
        w = width
        h = height
        clamp()
    }

    fun moveBy(dx: Float, dy: Float) {
        x += dx
        y += dy
        clamp()
    }

    fun moveTo(nx: Float, ny: Float) {
        x = nx
        y = ny
        clamp()
    }

    val ix: Int get() = x.toInt().coerceIn(0, (w - 1).coerceAtLeast(0))
    val iy: Int get() = y.toInt().coerceIn(0, (h - 1).coerceAtLeast(0))

    private fun clamp() {
        x = x.coerceIn(0f, (w - 1).coerceAtLeast(0).toFloat())
        y = y.coerceIn(0f, (h - 1).coerceAtLeast(0).toFloat())
    }
}

/**
 * 滚动距离 → 滚轮格数。远端只认整格，累积不足一格的余数，方向反转时清掉余数（不然反向要先「还债」）。
 * 一格多少像素由调用方每次给（[Gestures.wheelStepPx]，跟视口缩放走），缺省用构造时的 [defaultStepPx]。
 */
class WheelAccumulator(private val defaultStepPx: Float = Gestures.FALLBACK_STEP_PX) {
    private var acc = 0f

    /**
     * 加 [d] 像素（正 = 手指向下 = 内容向下 = 滚轮向上，和触摸板「自然滚动」一致）；返回这次要发的格数（正 = 向上）。
     * [stepPx] = 一格对应的屏幕像素。
     */
    fun add(d: Float, stepPx: Float = defaultStepPx): Int {
        if (d != 0f && acc != 0f && (d > 0) != (acc > 0)) acc = 0f
        acc += d
        val n = (acc / stepPx).toInt()
        acc -= n * stepPx
        return n
    }

    fun reset() {
        acc = 0f
    }
}

/**
 * 滚轮格数的节流：手势 / 惯性回调里随时 [add]，[take] 最多每 [minIntervalMs] 交出一批（17 ms ≈ 不超过 60 批/秒），
 * 一批最多 [maxPerBatch] 格（多的留给下一批）。每批由调用方一次发出（VNC 是一次网络写）。纯逻辑，时间由调用方给。
 *
 * 为什么要它：macOS 一格只滚 1 像素，跟手时一秒要发上千格；高刷屏（120 Hz）每帧一批就是 120 次写，没必要。
 */
class WheelPacer(private val minIntervalMs: Long = 17, private val maxPerBatch: Int = 1000) {
    private var v = 0
    private var h = 0
    private var lastAt = 0L
    private var sentAny = false

    val pending: Boolean get() = v != 0 || h != 0

    /** 攒 [dv] 格竖向、[dh] 格横向（正 = 上 / 左，与 [RemoteDesktop.wheel] 同号）。 */
    fun add(dv: Int, dh: Int) {
        v += dv
        h += dh
    }

    /** [now] 时刻还要等多久才能发下一批（0 = 现在就能发）。 */
    fun waitMs(now: Long): Long = if (!sentAny) 0L else (lastAt + minIntervalMs - now).coerceAtLeast(0L)

    /** 取出这一批 (竖, 横)；没有攒下的或还不到时间返回 null。 */
    fun take(now: Long): Pair<Int, Int>? {
        if (!pending || waitMs(now) > 0L) return null
        val tv = v.coerceIn(-maxPerBatch, maxPerBatch)
        val th = h.coerceIn(-maxPerBatch, maxPerBatch)
        v -= tv
        h -= th
        lastAt = now
        sentAny = true
        return tv to th
    }

    fun clear() {
        v = 0
        h = 0
    }
}

/**
 * 滚动惯性：手指离开时的速度按指数衰减（摩擦），逐帧给出这一帧走过的距离。纯计算，单测覆盖。
 *
 * 速度 v(t) = v0·e^(-t/τ)；τ = [timeConstantMs]。速度低于 [stopPxPerMs] 停止。
 * 起始速度低于 [minStartPxPerMs] 不启动（慢慢拖完松手不该再滑）。
 */
class ScrollInertia(
    private val timeConstantMs: Float = 325f,
    private val stopPxPerMs: Float = 0.05f,
    private val minStartPxPerMs: Float = 0.3f,
    private val maxPxPerMs: Float = 8f,
) {
    private var vx = 0f
    private var vy = 0f

    val active: Boolean get() = vx != 0f || vy != 0f

    /** 用松手时的速度（px/ms）启动；返回是否真的启动了。 */
    fun start(velocityX: Float, velocityY: Float): Boolean {
        val v = hypot(velocityX, velocityY)
        if (v < minStartPxPerMs) {
            stop()
            return false
        }
        val k = if (v > maxPxPerMs) maxPxPerMs / v else 1f
        vx = velocityX * k
        vy = velocityY * k
        return true
    }

    fun stop() {
        vx = 0f
        vy = 0f
    }

    /** 过了 [dtMs]：返回这段时间走的距离（px），并衰减速度。 */
    fun step(dtMs: Float): Pair<Float, Float> {
        if (!active || dtMs <= 0f) return 0f to 0f
        // ∫ v0·e^(-t/τ) dt over [0, dt] = v0·τ·(1 - e^(-dt/τ))
        val decay = exp(-dtMs / timeConstantMs)
        val dist = timeConstantMs * (1f - decay)
        val dx = vx * dist
        val dy = vy * dist
        vx *= decay
        vy *= decay
        if (hypot(vx, vy) < stopPxPerMs) stop()
        return dx to dy
    }
}

/** 用最近一小段 MOVE 估算手指速度（px/ms）：只看最后 [windowMs] 内的点，避免松手前的停顿把速度拉成 0。 */
class VelocityTracker2(private val windowMs: Long = 80) {
    private val t = LongArray(16)
    private val xs = FloatArray(16)
    private val ys = FloatArray(16)
    private var n = 0
    private var head = 0

    fun clear() {
        n = 0
        head = 0
    }

    fun add(timeMs: Long, x: Float, y: Float) {
        t[head] = timeMs
        xs[head] = x
        ys[head] = y
        head = (head + 1) % t.size
        if (n < t.size) n++
    }

    /** 返回 (vx, vy)，点不够时为 (0, 0)。 */
    fun velocity(): Pair<Float, Float> {
        if (n < 2) return 0f to 0f
        val last = (head - 1 + t.size) % t.size
        var first = last
        for (i in 1 until n) {
            val idx = (last - i + t.size) % t.size
            if (t[last] - t[idx] > windowMs) break
            first = idx
        }
        val dt = (t[last] - t[first]).toFloat()
        if (dt <= 0f) return 0f to 0f
        return (xs[last] - xs[first]) / dt to (ys[last] - ys[first]) / dt
    }
}

/** 双指滚动的倍率（设置 → 远控 与 会话工具条）：1× = 内容跟着手指走；只影响双指滑动与它的惯性，不影响外接鼠标。 */
object ScrollSpeed {
    const val MIN = 0.5f
    const val MAX = 3f
    const val DEFAULT = 1f

    /** 设置与工具条里可选的档位（工具条上点一下换下一档）。 */
    val PRESETS = listOf(0.5f, 0.75f, 1f, 1.5f, 2f, 3f)

    fun clamp(v: Float): Float = if (v.isNaN()) DEFAULT else v.coerceIn(MIN, MAX)

    /** 下一档（到头回到最小）；不在档位上的值跳到比它大的第一档。 */
    fun next(v: Float): Float = PRESETS.firstOrNull { it > clamp(v) + 1e-3f } ?: PRESETS.first()

    fun label(v: Float): String {
        val c = clamp(v)
        return if (c == c.toInt().toFloat()) fmt("%d×", c.toInt()) else fmt("%s×", c.toString().trimEnd('0'))
    }
}

/** 三指手势。 */
enum class SwipeGesture { Up, Down, Left, Right }

object Gestures {
    /** 远端一格滚多少不知道时（按行滚的服务端），双指滑动多少 dp 算一格。 */
    const val FALLBACK_STEP_DP = 32f

    /** 没有屏幕密度时（单测）的缺省步长。 */
    const val FALLBACK_STEP_PX = 32f

    /** 一格最少对应多少屏幕像素（远端分辨率远大于屏幕、缩得很小时防止一次滑动算出天文数字）。 */
    const val MIN_STEP_PX = 0.1f

    /** 外接鼠标滚一下（一个刻度）在「一格 = 1 像素」的远端上折算成多少远端像素：约等于 Mac 上鼠标滚一下的距离。 */
    const val MOUSE_DETENT_REMOTE_PX = 40f

    /**
     * 双指滑动多少**屏幕像素**算一格滚轮。
     *
     * 远端一格滚多少像素已知（[remotePxPerNotch]，macOS 屏幕共享 = 1）时按视口缩放 [scale] 折算：手指移动 d 屏幕像素 →
     * 发 d / (remotePxPerNotch·scale) 格 → 远端内容滚 d/scale 像素 → 屏幕上正好也是 d，内容跟着手指走、滚动量与位移成正比。
     * 不知道时（Linux / Windows 的 VNC 按行滚，一格几十像素）沿用固定的 [FALLBACK_STEP_DP]。
     */
    fun wheelStepPx(remotePxPerNotch: Float?, scale: Float, density: Float, speed: Float = 1f): Float {
        val base = if (remotePxPerNotch != null && remotePxPerNotch > 0f) remotePxPerNotch * scale else FALLBACK_STEP_DP * density
        // 滚动倍率 k：同样的手指位移发 k 倍的格数（一格对应的屏幕像素除以 k）
        return (base / ScrollSpeed.clamp(speed)).coerceAtLeast(MIN_STEP_PX)
    }

    /** 外接鼠标滚轮的轴值 → 发给远端的格数：一格 = 固定像素的远端把一个刻度放大成 [MOUSE_DETENT_REMOTE_PX] 像素。 */
    fun mouseWheelNotches(axis: Float, remotePxPerNotch: Float?): Int {
        val n = mouseNotches(axis)
        if (n == 0 || remotePxPerNotch == null || remotePxPerNotch <= 0f) return n
        return (n * MOUSE_DETENT_REMOTE_PX / remotePxPerNotch).roundToInt()
    }

    /**
     * 三指滑动的方向：位移超过 [thresholdPx] 且主方向分量至少是另一方向的 1.5 倍才算，否则 null（还没确定）。
     */
    fun swipe(dx: Float, dy: Float, thresholdPx: Float): SwipeGesture? {
        val ax = abs(dx)
        val ay = abs(dy)
        if (maxOf(ax, ay) < thresholdPx) return null
        return when {
            ay >= ax * 1.5f -> if (dy < 0) SwipeGesture.Up else SwipeGesture.Down
            ax >= ay * 1.5f -> if (dx < 0) SwipeGesture.Left else SwipeGesture.Right
            else -> null
        }
    }

    /** 物理鼠标滚轮的轴值 → 格数（有的鼠标一格给 0.1~1.0 的小数，至少发 1 格）。 */
    fun mouseNotches(axis: Float): Int = when {
        axis == 0f -> 0
        axis > 0 -> maxOf(1, axis.roundToInt())
        else -> minOf(-1, axis.roundToInt())
    }
}
