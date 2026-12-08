package com.ywr.waypoint.feature.remote

/**
 * 一个统计窗口（1 秒）里量到的链路与渲染状况。拿不到的项为 null，不参与判断。
 *
 * - [rttMs]：往返延迟（VNC 是 1×1 探测请求；RDP 拿不到时用「输入 → 画面」近似）
 * - [decodeMs]：单次画面更新的解码耗时（平均）
 * - [dropRate]：丢帧率 = 有新画面却没赶上的 vsync 数 / 应出帧数（见 [FrameStats]）
 */
data class LinkSample(
    val rttMs: Int?,
    val decodeMs: Float?,
    val dropRate: Float?,
)

/**
 * 自适应画质的阈值与滞回。单位：毫秒 / 比例 / 统计窗口个数（1 窗口 = 1 秒）。
 *
 * 判定（每个窗口一次）：
 * - **差**：任一指标超过「降档线」（[downRttMs] / [downDecodeMs] / [downDropRate]）
 * - **好**：所有拿得到的指标都低于「升档线」（[upRttMs] / [upDecodeMs] / [upDropRate]）
 * - 介于两条线之间 = 中性：两个计数都清零（这就是滞回带，指标在中间抖动时不动档）
 *
 * 连续 [downAfter] 个差窗口降一档；连续 [upAfter] 个好窗口升一档；换档后 [holdAfterChange] 个窗口内不再换档。
 * 升档后 [probationWindows] 个窗口内又被迫降档 = 「升早了」：下次升档要求翻倍（最多 [maxUpPenalty] 倍），
 * 防止在两档之间来回振荡；升上去的档撑过了观察期，惩罚减半。
 */
data class AdaptiveThresholds(
    val downRttMs: Int = 180,
    val upRttMs: Int = 80,
    val downDecodeMs: Float = 28f,
    val upDecodeMs: Float = 14f,
    val downDropRate: Float = 0.10f,
    val upDropRate: Float = 0.03f,
    val downAfter: Int = 3,
    val upAfter: Int = 10,
    val holdAfterChange: Int = 5,
    val probationWindows: Int = 30,
    val maxUpPenalty: Int = 4,
) {
    companion object {
        /** VNC：换档不用重连（握手后可以改像素格式与编码），反应快一点。 */
        val VNC = AdaptiveThresholds()

        /** RDP：换档 = 重连一次（会黑屏 1–2 秒），只在持续变差时降、长时间稳定才升。 */
        val RDP = AdaptiveThresholds(downAfter = 8, upAfter = 45, holdAfterChange = 30, probationWindows = 120)
    }
}

/**
 * 自适应画质策略：纯逻辑、无时钟（每喂一个 [LinkSample] 视为过了一个窗口），单测覆盖阈值与滞回。
 *
 * [tiers] 从低到高；自动模式只在 [tiers] 里移动（上限由调用方按协议给：RDP 不会自动升到 GFX 档，见 docs/ux-remote.md）。
 */
class AdaptivePolicy(
    val tiers: List<RemoteQuality>,
    val t: AdaptiveThresholds = AdaptiveThresholds.VNC,
) {
    init {
        require(tiers.isNotEmpty())
    }

    private var bad = 0
    private var good = 0
    private var hold = 0
    private var sinceUp = Int.MAX_VALUE
    private var sinceDown = Int.MAX_VALUE
    var upPenalty = 1
        private set

    /** 上一个窗口的判定（给统计浮层显示「链路 好/中/差」）。 */
    var lastVerdict = Verdict.Neutral
        private set

    enum class Verdict { Good, Neutral, Bad }

    fun classify(s: LinkSample): Verdict {
        val isBad = (s.rttMs != null && s.rttMs > t.downRttMs) ||
            (s.decodeMs != null && s.decodeMs > t.downDecodeMs) ||
            (s.dropRate != null && s.dropRate > t.downDropRate)
        if (isBad) return Verdict.Bad
        val known = listOfNotNull(s.rttMs, s.decodeMs, s.dropRate)
        if (known.isEmpty()) return Verdict.Neutral
        val isGood = (s.rttMs == null || s.rttMs < t.upRttMs) &&
            (s.decodeMs == null || s.decodeMs < t.upDecodeMs) &&
            (s.dropRate == null || s.dropRate < t.upDropRate)
        return if (isGood) Verdict.Good else Verdict.Neutral
    }

    /** 换档（手动或自动）之后调用：清计数并进入保持期。 */
    fun reset() {
        bad = 0
        good = 0
        hold = t.holdAfterChange
    }

    /** 喂一个窗口；需要换档时返回新档位，否则 null。[current] 不在 [tiers] 里时按最近的较低档处理。 */
    fun onSample(current: RemoteQuality, s: LinkSample): RemoteQuality? {
        val v = classify(s)
        lastVerdict = v
        if (sinceUp != Int.MAX_VALUE) {
            sinceUp++
            // 升上来的档撑过了观察期：说明这次没升早，惩罚减半
            if (sinceUp == t.probationWindows + 1 && upPenalty > 1) upPenalty /= 2
        }
        if (sinceDown != Int.MAX_VALUE) sinceDown++
        if (hold > 0) {
            hold--
            return null
        }
        when (v) {
            Verdict.Bad -> {
                bad++
                good = 0
            }
            Verdict.Good -> {
                good++
                bad = 0
            }
            Verdict.Neutral -> {
                bad = 0
                good = 0
            }
        }
        val idx = indexOf(current)
        val inRange = current in tiers
        // 不在自动范围里（手动选了更高档）：降档先落到范围内的最高档
        val down = if (inRange) tiers.getOrNull(idx - 1) else tiers[idx].takeIf { it.ordinal < current.ordinal }
        if (bad >= t.downAfter && down != null) {
            // 刚升上来就被打回：升早了，下次升档要求加倍
            if (sinceUp <= t.probationWindows) upPenalty = (upPenalty * 2).coerceAtMost(t.maxUpPenalty)
            sinceDown = 0
            sinceUp = Int.MAX_VALUE
            reset()
            return down
        }
        if (good >= t.upAfter * upPenalty && inRange && idx < tiers.lastIndex) {
            sinceUp = 0
            reset()
            return tiers[idx + 1]
        }
        return null
    }

    private fun indexOf(q: RemoteQuality): Int {
        val i = tiers.indexOf(q)
        if (i >= 0) return i
        // 手动选了自动范围之外的档：比它低的最高一档
        return tiers.indexOfLast { it.ordinal <= q.ordinal }.coerceAtLeast(0)
    }
}
