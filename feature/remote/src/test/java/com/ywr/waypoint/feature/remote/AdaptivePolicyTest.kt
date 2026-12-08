package com.ywr.waypoint.feature.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AdaptivePolicyTest {
    private val tiers = listOf(RemoteQuality.Low, RemoteQuality.Medium, RemoteQuality.High)
    private val t = AdaptiveThresholds(downAfter = 3, upAfter = 5, holdAfterChange = 2, probationWindows = 20, maxUpPenalty = 4)
    private val bad = LinkSample(rttMs = 300, decodeMs = 5f, dropRate = 0f)
    private val good = LinkSample(rttMs = 20, decodeMs = 5f, dropRate = 0f)
    private val middling = LinkSample(rttMs = 120, decodeMs = 5f, dropRate = 0f) // 在两条线之间

    /** 连续喂 [n] 个样本，返回最后一次的结果，并把换档应用到 [q]。 */
    private class Run(val p: AdaptivePolicy, var q: RemoteQuality) {
        val changes = mutableListOf<RemoteQuality>()
        fun feed(s: LinkSample, n: Int = 1) = repeat(n) {
            p.onSample(q, s)?.let {
                q = it
                changes += it
            }
        }
    }

    @Test
    fun classifyUsesSeparateUpAndDownLines() {
        val p = AdaptivePolicy(tiers, t)
        assertEquals(AdaptivePolicy.Verdict.Bad, p.classify(bad))
        assertEquals(AdaptivePolicy.Verdict.Good, p.classify(good))
        assertEquals(AdaptivePolicy.Verdict.Neutral, p.classify(middling))
        // 任一指标越过降档线就是差
        assertEquals(AdaptivePolicy.Verdict.Bad, p.classify(LinkSample(10, 40f, 0f)))
        assertEquals(AdaptivePolicy.Verdict.Bad, p.classify(LinkSample(10, 1f, 0.2f)))
        // 拿不到的指标不参与；全都拿不到 = 中性
        assertEquals(AdaptivePolicy.Verdict.Good, p.classify(LinkSample(null, 3f, null)))
        assertEquals(AdaptivePolicy.Verdict.Neutral, p.classify(LinkSample(null, null, null)))
    }

    @Test
    fun downgradesAfterConsecutiveBadWindowsOnly() {
        val r = Run(AdaptivePolicy(tiers, t), RemoteQuality.High)
        r.feed(bad, 2)
        r.feed(good) // 打断：计数清零
        r.feed(bad, 2)
        assertEquals(RemoteQuality.High, r.q)
        r.feed(bad)
        assertEquals(RemoteQuality.Medium, r.q)
    }

    @Test
    fun holdPeriodAfterChange() {
        val r = Run(AdaptivePolicy(tiers, t), RemoteQuality.High)
        r.feed(bad, 3)
        assertEquals(RemoteQuality.Medium, r.q)
        // 保持期 2 个窗口不算数，之后再要 3 个差窗口
        r.feed(bad, 4)
        assertEquals(RemoteQuality.Medium, r.q)
        r.feed(bad)
        assertEquals(RemoteQuality.Low, r.q)
        // 到底了不再降
        r.feed(bad, 20)
        assertEquals(RemoteQuality.Low, r.q)
    }

    @Test
    fun hysteresisBandDoesNotMove() {
        val r = Run(AdaptivePolicy(tiers, t), RemoteQuality.Medium)
        r.feed(middling, 100)
        assertEquals(RemoteQuality.Medium, r.q)
        // 好坏交替（指标在两条线附近抖）：永远凑不够连续窗口
        repeat(50) {
            r.feed(good, 4)
            r.feed(bad, 2)
        }
        assertEquals(RemoteQuality.Medium, r.q)
    }

    @Test
    fun upgradesAfterLongGoodRunAndStopsAtTop() {
        val r = Run(AdaptivePolicy(tiers, t), RemoteQuality.Low)
        r.feed(good, 4)
        assertEquals(RemoteQuality.Low, r.q)
        r.feed(good)
        assertEquals(RemoteQuality.Medium, r.q)
        r.feed(good, 2 + 5)
        assertEquals(RemoteQuality.High, r.q)
        r.feed(good, 100)
        assertEquals(RemoteQuality.High, r.q)
        assertEquals(listOf(RemoteQuality.Medium, RemoteQuality.High), r.changes)
    }

    @Test
    fun prematureUpgradeDoublesNextRequirement() {
        val p = AdaptivePolicy(tiers, t)
        val r = Run(p, RemoteQuality.Low)
        r.feed(good, 5)
        assertEquals(RemoteQuality.Medium, r.q)
        // 刚升上来就变差 → 打回，惩罚翻倍
        r.feed(bad, 2 + 3)
        assertEquals(RemoteQuality.Low, r.q)
        assertEquals(2, p.upPenalty)
        // 现在要 2 + 10 个好窗口才升
        r.feed(good, 2 + 9)
        assertEquals(RemoteQuality.Low, r.q)
        r.feed(good)
        assertEquals(RemoteQuality.Medium, r.q)
        // 再被打回一次 → 4 倍（上限）
        r.feed(bad, 2 + 3)
        assertEquals(4, p.upPenalty)
        r.feed(bad, 2 + 3) // 已在最低档：不变
        assertEquals(RemoteQuality.Low, r.q)
    }

    @Test
    fun penaltyDecaysWhenUpgradeSurvivesProbation() {
        val p = AdaptivePolicy(tiers, t)
        val r = Run(p, RemoteQuality.Low)
        r.feed(good, 5)
        r.feed(bad, 5)
        assertEquals(2, p.upPenalty)
        r.feed(good, 2 + 10)
        assertEquals(RemoteQuality.Medium, r.q)
        assertEquals(2, p.upPenalty)
        // 中档稳定了整个观察期（20 个窗口，链路一般但不差）：惩罚减半
        r.feed(middling, 20)
        assertEquals(2, p.upPenalty)
        r.feed(middling)
        assertEquals(1, p.upPenalty)
        assertEquals(RemoteQuality.Medium, r.q)
    }

    @Test
    fun manualTierOutsideRangeOnlyComesDownIntoRange() {
        // RDP：自动范围只有 低 / 中；手动选了「高」时只会降回「中」，不会自动升到范围外
        val p = AdaptivePolicy(listOf(RemoteQuality.Low, RemoteQuality.Medium), t)
        assertNull(p.onSample(RemoteQuality.Ultra, good))
        val r = Run(p, RemoteQuality.High)
        r.feed(good, 50)
        assertEquals(RemoteQuality.High, r.q)
        r.feed(bad, 3)
        assertEquals(RemoteQuality.Medium, r.q)
    }

    @Test
    fun rdpThresholdsAreSlowerThanVnc() {
        val v = AdaptiveThresholds.VNC
        val d = AdaptiveThresholds.RDP
        assert(d.downAfter > v.downAfter && d.upAfter > v.upAfter && d.holdAfterChange > v.holdAfterChange)
        // 两组都满足滞回：升档线严格好于降档线
        for (x in listOf(v, d)) {
            assert(x.upRttMs < x.downRttMs && x.upDecodeMs < x.downDecodeMs && x.upDropRate < x.downDropRate)
        }
    }
}
