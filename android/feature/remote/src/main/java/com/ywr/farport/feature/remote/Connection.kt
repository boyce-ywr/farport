package com.ywr.farport.feature.remote

import com.ywr.farport.core.base.tx

import kotlin.math.pow

/**
 * 断线重连的指数退避。纯逻辑（随机数可注入），单测覆盖。
 *
 * 第 n 次（从 1 起）的等待 = min([maxMs], [baseMs]·[factor]^(n-1))，再乘 1 ± [jitter] 的随机抖动
 * （多台设备同时断网恢复时不要同一时刻一起打过去）。超过 [maxAttempts] 次放弃，交给用户点「重连」。
 * 网络恢复 / 回到前台时调用方会 [reset] 并立即重试一次。
 */
class Backoff(
    val baseMs: Long = 1_000,
    val factor: Double = 2.0,
    val maxMs: Long = 30_000,
    val jitter: Double = 0.2,
    val maxAttempts: Int = 10,
    private val random: () -> Double = Math::random,
) {
    init {
        require(baseMs > 0 && factor >= 1.0 && maxMs >= baseMs && jitter in 0.0..1.0 && maxAttempts > 0)
    }

    /** 已经安排过几次。 */
    var attempt = 0
        private set

    val exhausted: Boolean get() = attempt >= maxAttempts

    /** 下一次重连前等多久；null = 次数用完。 */
    fun next(): Long? {
        if (exhausted) return null
        attempt++
        val raw = (baseMs * factor.pow(attempt - 1)).coerceAtMost(maxMs.toDouble())
        val j = 1.0 + jitter * (random() * 2 - 1)
        return (raw * j).toLong().coerceIn(1, (maxMs * (1 + jitter)).toLong())
    }

    fun reset() {
        attempt = 0
    }
}

/** 连接的三段：协商（TCP + 版本 / 安全类型 / TLS）→ 认证 → 首帧（初始化到第一帧画面画出来）。 */
enum class ConnectPhase(private val labelRes: Int) {
    Negotiate(R.string.remote_phase_negotiate),
    Auth(R.string.remote_phase_auth),
    FirstFrame(R.string.remote_phase_first_frame),
    ;

    val label: String get() = tx(labelRes)
}

/**
 * 连接进度：当前在哪段、每段花了多久（毫秒）。[durations] 里只有已经完成的段；[current] 为 null = 三段都完成了。
 */
data class ConnectProgress(
    val current: ConnectPhase?,
    val durations: Map<ConnectPhase, Long>,
    /** 当前段开始的时间（elapsedRealtime 毫秒），界面上显示「已用 x 秒」。 */
    val currentStartedAt: Long,
    /** 补充说明（「经 SSH 隧道」「第 2 次重连」等）。 */
    val note: String = "",
) {
    val totalMs: Long get() = durations.values.sum()

    companion object {
        val IDLE = ConnectProgress(ConnectPhase.Negotiate, emptyMap(), 0)
    }
}

/** 记三段耗时。阶段只能往前走；跳过的段记 0（例如服务端不要密码，认证段为 0）。纯逻辑，时钟可注入。 */
class PhaseClock(private val now: () -> Long) {
    private var phase: ConnectPhase? = null
    private var startedAt = 0L
    private val done = LinkedHashMap<ConnectPhase, Long>()
    var note = ""

    fun begin() {
        done.clear()
        phase = ConnectPhase.Negotiate
        startedAt = now()
    }

    /** 进入 [p]：之前没结束的段一并结束。 */
    fun enter(p: ConnectPhase) {
        val cur = phase ?: return
        if (p.ordinal <= cur.ordinal) return
        val t = now()
        done[cur] = t - startedAt
        for (skipped in ConnectPhase.entries.filter { it.ordinal > cur.ordinal && it.ordinal < p.ordinal }) done[skipped] = 0
        phase = p
        startedAt = t
    }

    /** 首帧画出来了。 */
    fun finish() {
        val cur = phase ?: return
        done[cur] = now() - startedAt
        for (skipped in ConnectPhase.entries.filter { it.ordinal > cur.ordinal }) done[skipped] = 0
        phase = null
    }

    val finished: Boolean get() = phase == null && done.isNotEmpty()

    /**
     * 等用户的时间（输密码、确认证书）不算进当前段：把当前段的起点往后挪 [ms]。
     * 进度卡片显示的是「机器花了多久」，首帧红线也按这个口径。
     */
    fun excludeUserWait(ms: Long) {
        if (phase != null && ms > 0) startedAt += ms
    }

    /** 包一层：[block] 里等用户的时间不计入。 */
    inline fun <T> userWait(block: () -> T): T {
        val t0 = clockNow()
        try {
            return block()
        } finally {
            excludeUserWait(clockNow() - t0)
        }
    }

    fun clockNow(): Long = now()

    fun snapshot(): ConnectProgress = ConnectProgress(phase, LinkedHashMap(done), startedAt, note)
}

/** 连接失败的类别：决定界面上的标题与「下一步」。 */
enum class FailureKind(private val titleRes: Int, private val nextRes: Int, private val tunnelHint: Boolean = false) {
    WrongPassword(R.string.remote_fail_wrong_password, R.string.remote_fail_wrong_password_next),
    ArdRejected(R.string.remote_fail_ard, R.string.remote_fail_ard_next),
    TooManyAttempts(R.string.remote_fail_too_many, R.string.remote_fail_too_many_next),
    AccountProblem(R.string.remote_fail_account, R.string.remote_fail_account_next),
    // 网络类：「下一步」都追加「不在同一内网时用已保存的 SSH 主机做端口转发」（D15：不提供打洞 / 中继）
    PortClosed(R.string.remote_fail_port, R.string.remote_fail_port_next, tunnelHint = true),
    HostNotFound(R.string.remote_fail_host, R.string.remote_fail_host_next, tunnelHint = true),
    Timeout(R.string.remote_fail_timeout, R.string.remote_fail_timeout_next, tunnelHint = true),
    Unreachable(R.string.remote_fail_unreachable, R.string.remote_fail_unreachable_next, tunnelHint = true),
    CertUntrusted(R.string.remote_fail_cert, R.string.remote_fail_cert_next),
    Unsupported(R.string.remote_fail_unsupported, R.string.remote_fail_unsupported_next),
    NetworkLost(R.string.remote_fail_network_lost, R.string.remote_fail_network_lost_next),
    MissingComponent(R.string.remote_fail_missing_component, R.string.remote_fail_missing_component_next),

    /** so 在、但 JNI 接口和应用对不上（v1.2.0 的情形）：只能升级应用，导入组件包帮不上。 */
    OutdatedComponent(R.string.remote_fail_outdated_component, R.string.remote_fail_outdated_component_next),
    Cancelled(R.string.remote_fail_cancelled, R.string.remote_fail_cancelled_next),
    Refused(R.string.remote_fail_refused, R.string.remote_fail_refused_next),
    Other(R.string.remote_fail_other, R.string.remote_fail_other_next),
    ;

    val title: String get() = tx(titleRes)
    val nextStep: String get() = tx(nextRes) + if (tunnelHint) tx(R.string.remote_fail_tunnel_hint) else ""

    /** 认证类失败不自动重连（密码错再试只会被服务端锁）。 */
    val retryable: Boolean get() = this !in setOf(WrongPassword, ArdRejected, TooManyAttempts, AccountProblem, CertUntrusted, Unsupported, MissingComponent, OutdatedComponent, Cancelled, Refused)
}

/** 一次失败：类别 + 原始原因（协议层给的那句话）。 */
data class Failure(val kind: FailureKind, val reason: String)
