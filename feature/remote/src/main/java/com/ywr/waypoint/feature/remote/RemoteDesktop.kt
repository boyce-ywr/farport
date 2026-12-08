package com.ywr.waypoint.feature.remote

import com.ywr.waypoint.core.base.tx
import android.graphics.Bitmap
import kotlinx.coroutines.flow.StateFlow

sealed interface RemoteState {
    data class Connecting(val step: String) : RemoteState

    /** [detail]：协议细节（「RFB 3.8 · VNC 密码」「RDP · NLA」），状态条上显示。 */
    data class Connected(val width: Int, val height: Int, val detail: String) : RemoteState

    /** [canRetry] 为 false 时（认证失败等）界面不自动重连，只给「重连」按钮。 */
    /** [missingComponent]：RDP 组件（so）没有随包带上，界面上多给一个「导入」的出路。 */
    data class Disconnected(val reason: String, val canRetry: Boolean = true, val missingComponent: Boolean = false) : RemoteState

    data object Closed : RemoteState
}

data class RemoteStats(
    /** 往返延迟估算；拿不到为 null。 */
    val latencyMs: Int?,
    /** 每秒画面更新次数（≈ 帧率上限）。 */
    val updatesPerSecond: Float,
    /** 下行带宽（KB/s）；拿不到为 null。 */
    val kilobytesPerSecond: Float?,
)

/** 画质档位：VNC 四档；RDP 只有「高」（32 位色）与「低」（16 位色）。 */
enum class RemoteQuality(private val labelRes: Int) {
    Lossless(R.string.remote_quality_lossless), High(R.string.remote_quality_high), Medium(R.string.remote_quality_medium), Low(R.string.remote_quality_low);

    val label: String get() = tx(labelRes)
}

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

    fun invalidate() {
        onInvalidate?.invoke()
    }
}

/**
 * 一个远程桌面会话（VNC 或 RDP）。界面层只认这个接口。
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

    fun start()
    fun reconnect()
    fun close()

    /** 换画质：需要重连的协议会自动重连。 */
    fun setQuality(q: RemoteQuality)

    fun stats(): RemoteStats?

    /** [buttons]：bit0 左、bit1 中、bit2 右。坐标是远端帧缓冲像素。 */
    fun pointer(x: Int, y: Int, buttons: Int)

    /** [notches] > 0 向上。 */
    fun wheel(x: Int, y: Int, notches: Int, horizontal: Boolean = false)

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
