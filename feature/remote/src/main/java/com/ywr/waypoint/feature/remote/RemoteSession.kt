package com.ywr.waypoint.feature.remote

import com.ywr.waypoint.core.base.tx

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** 会话内的提示条（画面顶上，不挡操作）。 */
sealed interface Banner {
    /** 断线，[atMs]（[nowMs] 时钟）后做第 [attempt] 次重连。 */
    data class Reconnecting(val attempt: Int, val maxAttempts: Int, val atMs: Long, val reason: String) : Banner

    /** 自动重连次数用完。 */
    data class GaveUp(val reason: String) : Banner

    /** 重连成功（2.5 秒后自己消失）。 */
    data object Restored : Banner

    /** 一般提示（自动换档等），几秒后消失。 */
    data class Info(val text: String) : Banner
}

/** 统计浮层的一行数据（每秒更新）。 */
data class LiveStats(
    /** 本机每秒实际画出来的帧数。 */
    val fps: Float,
    val updatesPerSecond: Float,
    val rttMs: Int?,
    val kilobytesPerSecond: Float?,
    val decodeMs: Float?,
    val dropRate: Float?,
    val inputLatencyMs: Int?,
    val quality: RemoteQuality,
    val auto: Boolean,
    val verdict: AdaptivePolicy.Verdict,
)

/**
 * 一个远程桌面会话的「管家」：包住 [RemoteDesktop]，负责
 * - **断线自动重连**：指数退避（[Backoff]）+ 提示条；重连后整屏刷新、把本机最后一次发过去的剪贴板再发一次
 * - **网络切换**（Wi-Fi ↔ 蜂窝）：断着的立即重连；连着的确认链路还活着（VNC 发探测看有没有回音，RDP 直接重连）
 * - **前后台**：后台降频保活，回前台整屏刷新；断着就立即重连（屏幕解锁后恢复）
 * - **自适应画质**：每秒取一次 RTT / 解码耗时 / 丢帧率喂给 [AdaptivePolicy]
 * - **看门狗**：VNC 连着但 8 秒没收到任何消息（探测每 2 秒一次）= 链路死了，主动断开重连
 */
class RemoteSession(
    val desktop: RemoteDesktop,
    val hostId: String?,
    private val prefs: RemotePrefs,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _banner = MutableStateFlow<Banner?>(null)
    val banner: StateFlow<Banner?> = _banner
    private val _live = MutableStateFlow<LiveStats?>(null)
    val live: StateFlow<LiveStats?> = _live
    private val _auto = MutableStateFlow(prefs.autoQuality)
    val autoQuality: StateFlow<Boolean> = _auto

    val backoff = Backoff()
    val policy = AdaptivePolicy(
        desktop.autoTiers,
        if (desktop.qualitySwitchReconnects) AdaptiveThresholds.RDP else AdaptiveThresholds.VNC,
    )

    @Volatile var everConnected = false
        private set
    @Volatile private var closed = false
    @Volatile private var foreground = true
    @Volatile private var reconnecting = false
    private var retryJob: Job? = null
    private var bannerJob: Job? = null

    /** 本机最后一次发给远端的剪贴板（重连后补发一次，远端粘贴不会丢）。 */
    @Volatile var lastSentClipboard: String? = null

    /** 会话创建的时刻：日志里的「首帧总耗时」从这里算（含取凭据、建隧道）。 */
    private var startedAt = 0L

    fun start() {
        startedAt = nowMs()
        desktop.frameRateCap = prefs.frameRateCap
        desktop.start()
        scope.launch { desktop.state.collect(::onState) }
        scope.launch {
            while (isActive) {
                delay(1000)
                runCatching { tick() }.onFailure { Log.w(TAG, "tick", it) }
            }
        }
    }

    private fun onState(s: RemoteState) {
        if (closed) return
        when (s) {
            is RemoteState.Connected -> {
                val wasReconnecting = reconnecting || _banner.value is Banner.Reconnecting || _banner.value is Banner.GaveUp
                everConnected = true
                reconnecting = false
                retryJob?.cancel()
                backoff.reset()
                if (wasReconnecting) {
                    showBanner(Banner.Restored, 2500)
                    lastSentClipboard?.let(desktop::sendClipboard)
                    desktop.refresh()
                }
                s.progress?.let { p ->
                    Log.i(
                        TAG,
                        "connected ${desktop.protocolLabel} first-frame total=${p.totalMs}ms since-start=${nowMs() - startedAt}ms " +
                            p.durations.entries.joinToString { "${it.key.label}=${it.value}" },
                    )
                    startedAt = nowMs() // 之后的重连从「上一次连上」算起没有意义，只记第一次
                }
            }
            is RemoteState.Disconnected -> {
                if (!everConnected) return // 第一次就没连上：界面给失败卡片与「下一步」，不自动重试
                if (s.canRetry) scheduleRetry(s.failure.kind.title) else _banner.value = null
            }
            else -> {}
        }
    }

    private fun scheduleRetry(reason: String) {
        retryJob?.cancel()
        val wait = backoff.next()
        if (wait == null) {
            reconnecting = false
            _banner.value = Banner.GaveUp(reason)
            return
        }
        reconnecting = true
        _banner.value = Banner.Reconnecting(backoff.attempt, backoff.maxAttempts, nowMs() + wait, reason)
        retryJob = scope.launch {
            delay(wait)
            if (!closed) desktop.reconnect()
        }
    }

    /** 用户点「立即重连」，或网络恢复 / 回到前台。 */
    fun reconnectNow(reason: String = tx(R.string.remote_reason_reconnecting)) {
        if (closed) return
        // 正在重连的过程中再点：不打断这次尝试
        if (desktop.state.value is RemoteState.Connecting && reconnecting) return
        retryJob?.cancel()
        backoff.reset()
        if (everConnected) {
            reconnecting = true
            backoff.next()
            _banner.value = Banner.Reconnecting(backoff.attempt, backoff.maxAttempts, nowMs(), reason)
        }
        desktop.reconnect()
    }

    /** 默认网络换了（Wi-Fi ↔ 蜂窝、断网后恢复）。 */
    fun onNetworkChanged() {
        if (closed || !everConnected) return
        when (val s = desktop.state.value) {
            is RemoteState.Disconnected -> if (s.canRetry) reconnectNow(tx(R.string.remote_reason_network_switched_reconnecting))
            is RemoteState.Connected -> scope.launch {
                // 旧网络上的 TCP 连接多半已经死了：VNC 发个探测看 3 秒内有没有回音；RDP 没有探测手段，直接断开重连
                if (desktop.idleMs() == null) {
                    dropAndReconnect(tx(R.string.remote_reason_network_switched))
                    return@launch
                }
                desktop.refresh()
                delay(3000)
                val idle = desktop.idleMs()
                if (idle != null && idle > 2900) dropAndReconnect(tx(R.string.remote_reason_network_switched))
            }
            else -> {}
        }
    }

    private fun dropAndReconnect(reason: String) {
        Log.i(TAG, "drop & reconnect: $reason")
        reconnecting = true
        backoff.reset()
        _banner.value = Banner.Reconnecting(1, backoff.maxAttempts, nowMs(), reason)
        // 断开后照常走 Disconnected → scheduleRetry（第一次约 1 秒后）
        desktop.dropConnection()
    }

    /** 回到前台 / 切到后台（屏幕锁定也会走到后台）。 */
    fun onForeground(fg: Boolean) {
        if (closed || foreground == fg) return
        foreground = fg
        desktop.setBackground(!fg)
        if (!fg) return
        val s = desktop.state.value
        if (s is RemoteState.Disconnected && s.canRetry && everConnected) reconnectNow(tx(R.string.remote_reason_foreground))
        else desktop.refresh()
    }

    fun setAutoQuality(on: Boolean) {
        _auto.value = on
        prefs.autoQuality = on
        policy.reset()
    }

    /** 手动选档：这个会话里关掉自动（不改全局偏好：下次连接仍按偏好自动）。 */
    fun setQualityManually(q: RemoteQuality) {
        _auto.value = false
        policy.reset()
        desktop.setQuality(q)
    }

    fun setFrameRateCap(fps: Int) {
        prefs.frameRateCap = fps
        desktop.frameRateCap = fps
    }

    private fun tick() {
        val s = desktop.state.value
        val (drawn, missed) = desktop.frame.stats.takeWindow()
        if (s !is RemoteState.Connected) {
            _live.value = null
            return
        }
        // 静止画面时 VNC 不会有任何消息：主动探测，既测 RTT 也给看门狗喂食
        desktop.probe()
        val st = desktop.stats()
        val drop = if (foreground) FrameStats.dropRate(drawn, missed) else null
        val sample = LinkSample(st?.latencyMs, st?.decodeMs, drop)
        if (_auto.value && foreground) {
            policy.onSample(desktop.quality, sample)?.let { q ->
                val down = q < desktop.quality
                Log.i(TAG, "adaptive ${desktop.quality} -> $q sample=$sample")
                desktop.setQuality(q)
                showBanner(Banner.Info(if (down) tx(R.string.remote_auto_quality_down, q.label) else tx(R.string.remote_auto_quality_up, q.label)), 3000)
            }
        } else {
            policy.classify(sample)
        }
        _live.value = LiveStats(
            fps = drawn.toFloat(), updatesPerSecond = st?.updatesPerSecond ?: 0f, rttMs = st?.latencyMs,
            kilobytesPerSecond = st?.kilobytesPerSecond, decodeMs = st?.decodeMs, dropRate = drop,
            inputLatencyMs = st?.inputLatencyMs, quality = desktop.quality, auto = _auto.value,
            verdict = policy.classify(sample),
        )
        if (prefs.statsOverlay) {
            Log.i(
                TAG,
                "stats fps=$drawn ups=%.1f rtt=%s kbps=%s decode=%s drop=%s input=%s last-input=%s q=%s".format(
                    st?.updatesPerSecond ?: 0f, st?.latencyMs, st?.kilobytesPerSecond?.toInt(), st?.decodeMs?.let { "%.1f".format(it) },
                    drop?.let { "%.3f".format(it) }, st?.inputLatencyMs, st?.lastInputLatencyMs, desktop.quality,
                ),
            )
        }
        // 看门狗
        val idle = desktop.idleMs()
        if (idle != null && idle > WATCHDOG_MS) dropAndReconnect(tx(R.string.remote_reason_stalled, (idle / 1000).toInt()))
    }

    private fun showBanner(b: Banner, ms: Long) {
        bannerJob?.cancel()
        _banner.value = b
        bannerJob = scope.launch {
            delay(ms)
            if (_banner.value == b) _banner.value = null
        }
    }

    fun dismissBanner() {
        if (_banner.value !is Banner.Reconnecting) _banner.value = null
    }

    /** 关闭：可能阻塞（等原生线程），不要在主线程调。 */
    fun close() {
        closed = true
        retryJob?.cancel()
        scope.cancel()
        desktop.close()
    }

    companion object {
        const val TAG = "WpRemote"
        const val WATCHDOG_MS = 8_000L
    }
}
