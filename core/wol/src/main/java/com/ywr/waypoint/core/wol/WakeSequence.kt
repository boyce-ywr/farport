package com.ywr.waypoint.core.wol

import com.ywr.waypoint.core.base.tx

/** 一次唤醒的状态（界面照着显示）。时间都是 [WakeSequence] 注入时钟的毫秒。 */
sealed interface WakeState {
    data object Idle : WakeState

    /** 正在发魔术包。 */
    data object Sending : WakeState

    /**
     * 已发送，等待开机：每隔一段（1 s、2 s、4 s…封顶 60 s）探测一次主机端口。
     * [sentAt] 发完的时刻（界面据此自己走秒）；[probes] 已探测几次；[nextProbeAt] 下一次探测的时刻；[deadline] 超时时刻。
     */
    data class Waiting(val via: String, val sentAt: Long, val probes: Int, val nextProbeAt: Long, val deadline: Long) : WakeState

    /** 端口通了：从发完包到探测成功用了 [elapsedMs]。 */
    data class Online(val via: String, val elapsedMs: Long, val probes: Int) : WakeState

    /** 等到 [elapsedMs] 仍没上线。[nextSteps] 给用户的排查清单。 */
    data class TimedOut(val via: String, val elapsedMs: Long, val probes: Int, val nextSteps: List<String>) : WakeState

    /** 包没发出去（本机没网络、中继主机连不上 / 没有发包工具…）。 */
    data class SendFailed(val reason: String) : WakeState

    data object Cancelled : WakeState

    val finished: Boolean get() = this is Online || this is TimedOut || this is SendFailed || this is Cancelled
}

/**
 * 「发送中 → 已发送，等待开机（轮询主机端口，退避 1/2/4…60 s）→ 在线 / 超时」状态机。纯逻辑：发送方式、探测、时钟、睡眠都注入，单测覆盖各分支。
 *
 * [run] 阻塞到结束（在后台线程上调），每次状态变化回调 [onState]；[cancel] 任何线程都能调。
 * 探测抛异常按「不在线」处理。到了超时时刻会再做最后一次探测，免得刚好开机的那一刻被判超时。
 */
class WakeSequence(
    private val target: WolTarget,
    private val sender: WolSender,
    private val probe: () -> Boolean,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val onState: (WakeState) -> Unit,
) {
    @Volatile private var cancelled = false
    @Volatile private var thread: Thread? = null

    @Volatile var state: WakeState = WakeState.Idle
        private set

    private fun emit(s: WakeState) {
        state = s
        onState(s)
    }

    fun cancel() {
        cancelled = true
        thread?.interrupt()
    }

    fun run() {
        thread = Thread.currentThread()
        try {
            if (cancelled) return emit(WakeState.Cancelled)
            emit(WakeState.Sending)
            val via = try {
                sender.send(target)
            } catch (e: InterruptedException) {
                return emit(WakeState.Cancelled)
            } catch (e: Exception) {
                return emit(WakeState.SendFailed(e.message ?: e.javaClass.simpleName))
            }
            val t0 = clock()
            val deadline = t0 + timeoutMs
            var probes = 0
            while (true) {
                if (cancelled) return emit(WakeState.Cancelled)
                val now = clock()
                val wait = minOf(probeDelay(probes + 1), (deadline - now).coerceAtLeast(0))
                emit(WakeState.Waiting(via, t0, probes, now + wait, deadline))
                try {
                    if (wait > 0) sleep(wait)
                } catch (e: InterruptedException) {
                    return emit(WakeState.Cancelled)
                }
                if (cancelled) return emit(WakeState.Cancelled)
                probes++
                val up = try {
                    probe()
                } catch (e: InterruptedException) {
                    return emit(WakeState.Cancelled)
                } catch (e: Exception) {
                    false
                }
                val after = clock()
                if (up) return emit(WakeState.Online(via, after - t0, probes))
                if (after >= deadline) return emit(WakeState.TimedOut(via, after - t0, probes, NEXT_STEPS))
            }
        } finally {
            thread = null
        }
    }

    companion object {
        /** 默认等 3 分钟：台式机从 S5 冷启动到 SSH / RDP 可用通常 30–90 秒。 */
        const val DEFAULT_TIMEOUT_MS = 180_000L
        const val MAX_PROBE_DELAY_MS = 60_000L

        /** 第 [n] 次探测前等多久：1 s、2 s、4 s…封顶 60 s。 */
        fun probeDelay(n: Int): Long {
            require(n >= 1)
            if (n > 7) return MAX_PROBE_DELAY_MS
            return (1000L shl (n - 1)).coerceAtMost(MAX_PROBE_DELAY_MS)
        }

        val NEXT_STEPS: List<String> get() = listOf(R.string.wol_step_bios, R.string.wol_step_power, R.string.wol_step_domain, R.string.wol_step_address).map { tx(it) }

    }
}
