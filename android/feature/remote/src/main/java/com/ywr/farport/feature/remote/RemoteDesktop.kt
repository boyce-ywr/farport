package com.ywr.farport.feature.remote

import com.ywr.farport.core.base.tx
import android.graphics.Bitmap
import kotlinx.coroutines.flow.StateFlow

sealed interface RemoteState {
    /** [step]：这一刻在做什么（「打开 SSH 隧道」「等待证书确认」）；[progress]：三段进度与耗时。 */
    data class Connecting(val step: String, val progress: ConnectProgress = ConnectProgress.IDLE) : RemoteState

    /** [detail]：协议细节（「RFB 3.8 · VNC 密码」「RDP · NLA」），状态条上显示。[progress]：这次连接三段各花了多久。 */
    data class Connected(
        val width: Int,
        val height: Int,
        val detail: String,
        val progress: ConnectProgress? = null,
    ) : RemoteState

    /** [failure]：分了类的原因（决定标题与「下一步」）；认证类失败不自动重连。 */
    data class Disconnected(val failure: Failure) : RemoteState {
        val reason: String get() = failure.reason
        val canRetry: Boolean get() = failure.kind.retryable
    }

    data object Closed : RemoteState
}

data class RemoteStats(
    /** 往返延迟估算；拿不到为 null。 */
    val latencyMs: Int?,
    /** 每秒画面更新次数（≈ 帧率上限）。 */
    val updatesPerSecond: Float,
    /** 下行带宽（KB/s）；拿不到为 null。 */
    val kilobytesPerSecond: Float?,
    /** 单次画面更新的解码（RDP：拷贝进位图）耗时，毫秒。 */
    val decodeMs: Float? = null,
    /** 输入（按键 / 点击）→ 下一次画面变化，EWMA 毫秒。 */
    val inputLatencyMs: Int? = null,
    /** 最近一次「输入 → 画面变化」的原始值。 */
    val lastInputLatencyMs: Int? = null,
)

/**
 * 画质档位，从低到高（自适应按这个顺序升降）。VNC 与 RDP 各自的含义见 [qualityHint]。
 * `Ultra`（「4K」）：VNC = 无损 ZRLE；RDP = 32 位 + RDPGFX（Progressive、完整缓存）。
 */
enum class RemoteQuality(private val labelRes: Int) {
    Low(R.string.remote_quality_low), Medium(R.string.remote_quality_medium), High(R.string.remote_quality_high), Ultra(R.string.remote_quality_ultra);

    val label: String get() = tx(labelRes)

    companion object {
        /** 兼容旧配置：M3 的「无损」= 现在的 4K 档。 */
        fun parse(name: String?, default: RemoteQuality): RemoteQuality = when (name) {
            null, "" -> default
            "Lossless" -> Ultra
            else -> entries.firstOrNull { it.name == name } ?: default
        }
    }
}

/** 见 [RemoteFrame.snapshot]。[confirmedScroll]：远端像素，正 = 内容向下（[ScrollConfirmer.confirmed]）。 */
class FrameSnapshot(val bitmap: Bitmap, val confirmedScroll: Long)

/** 预测滚动在协议这一侧的开关与提示（VNC 连的是 macOS 时才有，见 [RemoteDesktop.scrollPrediction]）。 */
interface ScrollPrediction {
    /** 打开后解码线程改成双缓冲并逐帧确认滚动量；关闭后与没有这个功能完全一样。 */
    var active: Boolean

    /** 发出滚轮时调（主线程）：[remoteX] = 滚轮落点；[envLo]..[envHi] = 远端滚动位置可能的范围（见 [PredictiveScroll.envLo]）。 */
    fun armed(remoteX: Int, envLo: Long, envHi: Long)
}

/** 远端的一块显示器（远端帧缓冲里的矩形）。 */
data class Monitor(val x: Int, val y: Int, val w: Int, val h: Int)

/** 远端指针形状（VNC 的 Cursor 伪编码给的）。 */
class CursorImage(val bitmap: Bitmap, val hotX: Int, val hotY: Int)

/**
 * 解码线程 ↔ 画布之间的「一块位图 + 失效通知」。解码线程写完一批脏矩形就 [invalidate]，
 * 画布在主线程上只重绘，不经过 Compose 重组（和终端一样）。
 */
class RemoteFrame {
    @Volatile var bitmap: Bitmap? = null
        internal set

    @Volatile var cursor: CursorImage? = null
        internal set

    /** 每次换位图（连接 / 远端改分辨率）+1，画布据此重新适配缩放。 */
    @Volatile var generation = 0
        internal set

    @Volatile var onInvalidate: (() -> Unit)? = null

    /**
     * 预测滚动打开时的显示快照：位图与「这张位图里已经看到的滚动累计」**一起**换（一次 volatile 写），
     * 画布据此算平移，帧到达的那一瞬间不会出现「新画面 + 旧平移」的重复滚动。没开预测时为 null，画布用 [bitmap]。
     */
    @Volatile var snapshot: FrameSnapshot? = null
        internal set

    /** 画布记的出帧 / 丢帧统计（自适应与统计浮层用）。 */
    val stats = FrameStats()

    fun invalidate() {
        stats.onContent()
        onInvalidate?.invoke()
    }
}

/**
 * 一个远程桌面会话（VNC 或 RDP）。界面层只认这个接口；重连、自适应、看门狗在 [RemoteSession] 里。
 *
 * 线程约定：所有输入方法任何线程都能调、不阻塞调用方；[start]/[reconnect] 立即返回，连接在后台进行；
 * [close] 可能阻塞（等待原生线程退出），不要在主线程调。
 */
interface RemoteDesktop {
    val displayName: String
    val protocolLabel: String
    val state: StateFlow<RemoteState>
    val frame: RemoteFrame

    /** 远端剪贴板变了（解码线程上回调）。 */
    var onRemoteClipboard: ((String) -> Unit)?

    /** 远端不给指针形状时（RDP v1、或 VNC 服务端不支持 Cursor 伪编码），画布在点击位置画一个本地指针。 */
    val drawsLocalPointer: Boolean

    val quality: RemoteQuality
    val qualityChoices: List<RemoteQuality>

    /** 自动画质在哪几档之间移动（从低到高）。 */
    val autoTiers: List<RemoteQuality>

    /** 换档要不要重连（RDP 要；VNC 在线换）。决定自适应用哪组阈值。 */
    val qualitySwitchReconnects: Boolean

    fun start()
    fun reconnect()
    fun close()

    /** 换画质：需要重连的协议会自动重连。 */
    fun setQuality(q: RemoteQuality)

    /** 帧率上限（30 / 60）。VNC 限制请求频率（省流量）；RDP 只限制重绘。 */
    var frameRateCap: Int

    /** 切到后台：VNC 降到每秒一次请求（连接保活）；回前台恢复并整屏刷新。 */
    fun setBackground(background: Boolean) {}

    /** 距离上一次收到服务端消息多久（毫秒）；协议没有周期性消息时返回 null（不做看门狗）。 */
    fun idleMs(): Long? = null

    fun monitors(): List<Monitor> = emptyList()

    fun stats(): RemoteStats?

    /** [buttons]：bit0 左、bit1 中、bit2 右。坐标是远端帧缓冲像素。 */
    fun pointer(x: Int, y: Int, buttons: Int)

    /** [notches] > 0 向上。 */
    fun wheel(x: Int, y: Int, notches: Int, horizontal: Boolean = false)

    /**
     * 远端一格滚轮滚多少像素——已知且固定时给出，双指滑动据此做到「内容跟着手指走」（见 [Gestures.wheelStepPx]）；
     * 不知道（按行滚、各应用不一）返回 null，按固定步长折算。连上之后才准。
     */
    val wheelPixelsPerNotch: Float? get() = null

    /** 预测滚动（跟手）的协议侧支持；远端一格滚多少不固定时为 null（不预测）。连上之后才准。 */
    val scrollPrediction: ScrollPrediction? get() = null

    fun key(keysym: Int, down: Boolean)
    fun sendClipboard(text: String)

    /**
     * 剪贴板能不能双向自动同步。macOS 屏幕共享不行：它不发 ServerCutText，收到 ClientCutText 反而会清空 Mac 的剪贴板；
     * 这时只能「逐字键入」。连上之后才准。
     */
    val clipboardSync: Boolean get() = true

    /** 远端是 Mac（扩展键行的 Alt / Win 显示成 Option / ⌘）。连上之后才准。 */
    val remoteIsMac: Boolean get() = false

    /** 请求整屏重发。 */
    fun refresh() {}

    /** 静止画面时也要有来有回：VNC 发一个 1×1 的探测请求（测 RTT、给看门狗喂食）。 */
    fun probe() {}

    /** 主动掐断当前连接（链路已死 / 网络切换）：随后照常报 Disconnected，由 [RemoteSession] 按退避重连。 */
    fun dropConnection()
}

/** 连接过程中要用户参与的决定。都在后台线程上调用，实现方阻塞等待 UI；返回 null / false 表示取消 / 拒绝。 */
interface RemotePrompts {
    fun password(title: String, prompt: String): CharArray?

    /** RDP：用户名 / 域 / 密码一起问。 */
    fun credentials(title: String, user: String?, domain: String?): Triple<String, String, CharArray>?

    /**
     * TLS 证书（VNC 的 VeNCrypt X509、RDP）。[previousFingerprint] 非空 = 证书变了。
     * 返回 true 表示信任；实现方负责记住（按 [trustKey]）。
     */
    fun confirmCertificate(trustKey: String, title: String, fingerprint: String, previousFingerprint: String?, detail: String): Boolean
}
