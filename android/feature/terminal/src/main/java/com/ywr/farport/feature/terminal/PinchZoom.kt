package com.ywr.farport.feature.terminal

import kotlin.math.abs
import kotlin.math.hypot

const val MIN_FONT_SP = 8f
const val MAX_FONT_SP = 28f

/** 终端字号的一步：A−/A+ 与双指捏合共用。每步 1 sp，钳在 [MIN_FONT_SP]..[MAX_FONT_SP]。 */
fun steppedFontSp(sp: Float, steps: Int): Float = (sp + steps).coerceIn(MIN_FONT_SP, MAX_FONT_SP)

/**
 * 终端上两根手指在干什么：平行滑动 = 滚动（原有行为），间距明显变化 = 捏合调字号。纯逻辑，坐标单位是像素，[dp] = 每 dp 多少像素。
 *
 * 判定（都相对第二根手指落下的那一刻）：
 * - 间距变化 ≥ [ZOOM_SLOP_DP]，而且 ≥ 两指中点位移的 [ZOOM_DOMINANCE] 倍 → 捏合；
 * - 否则中点位移 ≥ [SCROLL_LOCK_DP] → 滚动。
 *
 * 滞回有两层：判成哪一种就锁到手指全部抬起，中途不换（滚动里间距再怎么变也不调字号，捏合里怎么移也不滚动）；
 * 字号跟着间距的比例走（间距变成 1.5 倍，字号也朝 1.5 倍去），但只按 [steppedFontSp] 一步一步落，攒够一整步才走，
 * 所以往回要退满一步才会反向，手指停在两档之间抖不会来回跳。
 */
class PinchZoom(private val dp: Float) {
    enum class Mode {
        Idle,

        /** 两指刚落下，还没分出是滚动还是捏合：滚动照常放行。 */
        Undecided,

        /** 这次手势是滚动（或者中途换了手指数 / 让给了长按选择）：到全部抬起都不再调字号。 */
        Scroll,

        /** 这次手势是捏合：指针事件全吃掉，滚动、点按、长按都收不到。 */
        Zoom,

        /** 捏合后抬了一根手指：不再调字号，但剩下那根也不许滚动 / 点按，直到全部抬起。 */
        Spent,
    }

    var mode = Mode.Idle
        private set

    /** 捏合中的当前字号（已经报出去的那个）。 */
    var fontSp = 0f
        private set

    val consumes: Boolean get() = mode == Mode.Zoom || mode == Mode.Spent

    private var span0 = 0f
    private var cx0 = 0f
    private var cy0 = 0f

    // 比例的参照点：间距 anchorSpan 时字号（连续值）是 anchorSp
    private var anchorSpan = 1f
    private var anchorSp = 0f
    private var atEdge = false

    /** 第二根手指落下。 */
    fun down(span: Float, cx: Float, cy: Float) {
        if (mode != Mode.Idle) return
        mode = Mode.Undecided
        span0 = span
        cx0 = cx
        cy0 = cy
    }

    /** 屏幕上的手指数不是两根了（抬起、或落下第三根）。 */
    fun pointers(count: Int) {
        mode = when {
            count == 0 -> Mode.Idle
            consumes -> Mode.Spent
            count > 2 || mode != Mode.Idle -> Mode.Scroll
            else -> Mode.Idle
        }
    }

    /** 这次手势让给别人（长按选择已经开始）：到手指全部抬起都不判捏合。 */
    fun giveUp() {
        if (!consumes) mode = Mode.Scroll
    }

    /**
     * 两指移动。[sp] 是现在的字号（只在判成捏合的那一刻用来起步）。
     * 返回 [STEP]（字号变了，新值在 [fontSp]）、[EDGE]（已经在上 / 下界还在往外捏，一次手势每次顶到头只报一回）或 0。
     */
    fun move(span: Float, cx: Float, cy: Float, sp: Float): Int {
        if (mode == Mode.Undecided) {
            val spread = abs(span - span0)
            val pan = hypot(cx - cx0, cy - cy0)
            if (spread >= ZOOM_SLOP_DP * dp && spread >= pan * ZOOM_DOMINANCE) {
                mode = Mode.Zoom
                // 从判定这一刻的间距起算：不会一进捏合就跳一下
                anchorSpan = span.coerceAtLeast(1f)
                anchorSp = sp
                fontSp = sp
                atEdge = false
            } else if (pan >= SCROLL_LOCK_DP * dp) {
                mode = Mode.Scroll
            }
            return 0
        }
        if (mode != Mode.Zoom) return 0
        val raw = anchorSp * span / anchorSpan
        val target = raw.coerceIn(MIN_FONT_SP, MAX_FONT_SP)
        val beyond = raw != target
        if (beyond) {
            // 顶到头了：参照点跟着手指走，往回捏马上有反应，不用先把多捏的那段退回来
            anchorSp = target
            anchorSpan = span.coerceAtLeast(1f)
        }
        // 攒够一整步才走（toInt 向零取整）；顶到头时直接落在界上（字号不是整数时最后不足一步也要到）
        val next = if (beyond) target else steppedFontSp(fontSp, (target - fontSp).toInt())
        val stepped = next != fontSp
        fontSp = next
        val edge = beyond && !atEdge
        atEdge = beyond || (atEdge && !stepped)
        return (if (stepped) STEP else 0) or (if (edge) EDGE else 0)
    }

    companion object {
        const val STEP = 1
        const val EDGE = 2

        /** 两指间距（相对落下时）变了这么多才可能是捏合：3 倍触摸判定距离（8 dp），约 3.8 mm。 */
        const val ZOOM_SLOP_DP = 24f

        /** 间距变化还得是两指中点位移的这么多倍以上：平行滑动时间距只有零头的漂移，捏合时中点基本不动（一指不动另一指走是 2 倍）。 */
        const val ZOOM_DOMINANCE = 1.25f

        /** 没判成捏合时，两指中点走了这么远就锁成滚动，之后间距再怎么变都不调字号。 */
        const val SCROLL_LOCK_DP = 24f
    }
}
