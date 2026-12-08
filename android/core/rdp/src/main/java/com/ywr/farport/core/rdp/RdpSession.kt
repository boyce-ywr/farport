package com.ywr.farport.core.rdp

import com.ywr.farport.core.base.WpLog
import com.ywr.farport.core.base.tx
import com.ywr.waypoint.core.rdp.RdpNative
import android.graphics.Bitmap
import java.io.File

sealed interface RdpState {
    data class Connecting(val step: String) : RdpState
    data class Connected(val width: Int, val height: Int) : RdpState
    /** [code]：FreeRDP 的错误码（0 = 正常断开 / 不是 FreeRDP 报的），界面按它分类。 */
    data class Disconnected(val reason: String, val authFailed: Boolean = false, val code: Int = 0) : RdpState
    data object Closed : RdpState
}

data class RdpCertificate(
    val host: String,
    val port: Int,
    val commonName: String,
    val subject: String,
    val issuer: String,
    val fingerprint: String,
    /** 非空 = 这台主机以前的证书指纹（证书变了）。 */
    val previousFingerprint: String?,
)

/** 会话 → 界面。除注明外都在 FreeRDP 会话线程上调用。 */
interface RdpListener {
    fun onState(state: RdpState)

    /** 帧缓冲换了一张新位图（连接成功 / 远端改分辨率）。 */
    fun onBitmap(bitmap: Bitmap)

    /** [bitmap] 的这块已经更新好了。 */
    fun onFrame(x: Int, y: Int, w: Int, h: Int)

    fun onClipboard(text: String)

    /** 阻塞：问用户要凭据；返回 (用户名, 域, 密码) 或 null。 */
    fun authenticate(user: String?, domain: String?): Triple<String, String, CharArray>?

    /** 阻塞：证书确认。返回 true 表示（本次）信任。 */
    fun verifyCertificate(cert: RdpCertificate): Boolean
}

/**
 * 一个 RDP 会话：包住 native 句柄，负责位图、输入编码与状态。
 * 输入方法任何线程都能调（native 侧入队）。断开后可以再 [connect]（会建一个新的 native 实例）。
 */
class RdpSession(
    private val library: RdpLibrary,
    private val configDir: File,
    val config: RdpConfig,
    private val listener: RdpListener,
) {
    @Volatile private var handle = 0L
    @Volatile var bitmap: Bitmap? = null
        private set
    @Volatile var state: RdpState = RdpState.Disconnected(tx(R.string.rdp_not_connected))
        private set
    private var buttons = 0
    /** 连上之后第一次按键时查一次（能力交换之后才有意义）；重连会重置。 */
    @Volatile private var unicodeSupported: Boolean? = null
    private var lastX = -1
    private var lastY = -1
    private val heldModifiers = HashSet<Int>()
    @Volatile private var closed = false

    /** 帧统计：每秒更新次数。 */
    @Volatile var updatesPerSecond = 0f
        private set
    private var statStart = 0L
    private var statCount = 0

    private var connectTimer: WpLog.Timer? = null
    /** 把一块更新拷进位图的耗时（EWMA，毫秒）。FreeRDP 的解码在 native 里、拿不到，这是 Kotlin 侧能量到的那部分。 */
    @Volatile var copyMs = 0f
        private set

    /** 输入（按键 / 点击）→ 下一次画面更新（EWMA，毫秒）。RDP 拿不到协议层 RTT，用它近似。 */
    @Volatile var inputLatencyMs: Int? = null
        private set
    @Volatile var lastInputLatencyMs: Int? = null
        private set
    @Volatile private var inputAt = 0L

    /** 最近一次画面更新的时间（System.nanoTime）。 */
    @Volatile var lastUpdateAt = 0L
        private set

    private fun setState(s: RdpState) {
        state = s
        // 关键路径打点：连接建立耗时与结果（协商细节在 native 那边，这里记得到的参数与结果）
        when (s) {
            is RdpState.Connected -> connectTimer?.let { t ->
                connectTimer = null
                WpLog.event(
                    "rdp", "connect",
                    "host" to config.host, "port" to config.port, "ms" to t.ms(), "size" to "${s.width}x${s.height}",
                    "security" to config.security.name, "bpp" to config.colorDepth, "lib" to RdpLibrary.FREERDP_VERSION,
                )
            }
            is RdpState.Disconnected -> {
                val t = connectTimer
                connectTimer = null
                WpLog.event(
                    "rdp", if (t != null) "connect.failed" else "disconnect",
                    "host" to config.host, "port" to config.port, "ms" to t?.ms(), "auth_failed" to s.authFailed, "reason" to s.reason,
                )
            }
            else -> {}
        }
        listener.onState(s)
    }

    private val callback = object : RdpNative.Callback {
        override fun onConnected(width: Int, height: Int) {
            newBitmap(width, height)
            setState(RdpState.Connected(width, height))
        }

        override fun onResize(width: Int, height: Int) {
            newBitmap(width, height)
            setState(RdpState.Connected(width, height))
        }

        override fun onUpdate(x: Int, y: Int, w: Int, h: Int) {
            val b = bitmap ?: return
            val hd = handle
            val t0 = System.nanoTime()
            if (hd == 0L || !RdpNative.nativeCopy(hd, b, x, y, w, h)) return
            val now = System.nanoTime()
            val cost = (now - t0) / 1e6f
            copyMs = if (copyMs == 0f) cost else copyMs * 0.8f + cost * 0.2f
            lastUpdateAt = now
            val ia = inputAt
            if (ia != 0L) {
                inputAt = 0L
                val lat = ((now - ia) / 1_000_000).toInt()
                if (lat < 1500) {
                    lastInputLatencyMs = lat
                    inputLatencyMs = inputLatencyMs?.let { (it * 3 + lat) / 4 } ?: lat
                }
            }
            listener.onFrame(x, y, w, h)
            statCount++
            if (statStart == 0L) statStart = now
            if (now - statStart > 1_000_000_000L) {
                updatesPerSecond = statCount * 1e9f / (now - statStart)
                statCount = 0
                statStart = now
            }
        }

        override fun onAuthenticate(user: String?, domain: String?, reason: Int): Array<String?>? {
            val r = listener.authenticate(user, domain) ?: return null
            return try {
                arrayOf(r.first, r.second, String(r.third))
            } finally {
                r.third.fill('\u0000')
            }
        }

        override fun onVerifyCertificate(
            host: String?, port: Int, commonName: String?, subject: String?, issuer: String?,
            fingerprint: String?, oldFingerprint: String?, flags: Int,
        ): Int {
            val cert = RdpCertificate(
                config.serverName ?: host.orEmpty(), port, commonName.orEmpty(), subject.orEmpty(), issuer.orEmpty(),
                fingerprint.orEmpty(), oldFingerprint,
            )
            // 2 = 仅本次接受：信任记录由上层按主机自己保存（走 SSH 隧道时本地端口每次都不同，FreeRDP 的记录对不上）
            return if (listener.verifyCertificate(cert)) 2 else 0
        }

        override fun onClipboard(text: String) = listener.onClipboard(text.replace("\r\n", "\n"))

        override fun onDisconnected(error: Int, message: String?) {
            if (closed) return
            setState(RdpState.Disconnected(RdpErrors.describe(error, message), RdpErrors.isAuthFailure(error), error))
        }
    }

    private fun newBitmap(w: Int, h: Int) {
        val old = bitmap
        if (old != null && old.width == w && old.height == h) return
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        b.setHasAlpha(false)
        bitmap = b
        handle.takeIf { it != 0L }?.let { RdpNative.nativeCopy(it, b, 0, 0, w, h) }
        listener.onBitmap(b)
    }

    /**
     * 开始连接（非阻塞，状态经 [RdpListener.onState] 回报）。[password] 用 UTF-8 字节传入，本方法用完清零。
     * 返回 false 表示 so 没装好或参数不对（原因已经通过 onState 报告）。
     */
    @Synchronized
    fun connect(password: ByteArray?): Boolean {
        try {
            if (closed) return false
            val st = library.load()
            if (st !is RdpLibrary.Status.Ready) {
                setState(RdpState.Disconnected((st as? RdpLibrary.Status.Failed)?.reason ?: tx(R.string.rdp_problem_load_error)))
                return false
            }
            release()
            connectTimer = WpLog.timer()
            setState(RdpState.Connecting(tx(R.string.rdp_connecting_to, config.serverName ?: config.host, config.port)))
            configDir.mkdirs()
            val h = RdpNative.nativeNew(callback, configDir.absolutePath)
            if (h == 0L) {
                setState(RdpState.Disconnected(tx(R.string.rdp_rdp_initialisation_failed)))
                return false
            }
            handle = h
            buttons = 0
            unicodeSupported = null
            heldModifiers.clear()
            val rc = RdpNative.nativeConnect(h, RdpArgs.build(config).toTypedArray(), password)
            if (rc != 0) {
                setState(RdpState.Disconnected(tx(R.string.rdp_invalid_connection_parameters, rc)))
                release()
                return false
            }
            return true
        } finally {
            password?.fill(0)
        }
    }

    private fun release() {
        val h = handle
        if (h == 0L) return
        handle = 0L
        // nativeFree 会等会话线程结束；断开状态下它很快返回
        RdpNative.nativeFree(h)
    }

    fun disconnect() {
        handle.takeIf { it != 0L }?.let(RdpNative::nativeDisconnect)
    }

    /** 彻底关闭（释放 native 资源，可能阻塞到会话线程退出，不要在主线程调）。 */
    @Synchronized
    fun close() {
        closed = true
        release()
        setState(RdpState.Closed)
    }

    // ---- 输入 ----

    /** [buttons]：bit0 左、bit1 中、bit2 右（与 VNC 一致）。 */
    fun pointer(x: Int, y: Int, buttons: Int) {
        val h = handle.takeIf { it != 0L } ?: return
        val b = bitmap ?: return
        val cx = x.coerceIn(0, b.width - 1)
        val cy = y.coerceIn(0, b.height - 1)
        val moved = cx != lastX || cy != lastY
        if (buttons and 0x7 != 0 && buttons != this.buttons) inputAt = System.nanoTime()
        for (f in RdpInput.pointerEvents(this.buttons, buttons, moved)) RdpNative.nativeMouse(h, f, cx, cy)
        this.buttons = buttons
        lastX = cx
        lastY = cy
    }

    fun wheel(notches: Int, horizontal: Boolean = false) {
        val h = handle.takeIf { it != 0L } ?: return
        for (f in RdpInput.wheel(notches, horizontal)) RdpNative.nativeMouse(h, f, lastX.coerceAtLeast(0), lastY.coerceAtLeast(0))
    }

    fun keysym(keysym: Int, down: Boolean) {
        val h = handle.takeIf { it != 0L } ?: return
        if (down && keysym !in 0xFFE1..0xFFEE) inputAt = System.nanoTime()
        if (RdpInput.isShortcutModifier(keysym)) {
            if (down) heldModifiers += keysym else heldModifiers -= keysym
        }
        val shiftHeld = SHIFT_L in heldModifiers || SHIFT_R in heldModifiers
        if (keysym == SHIFT_L || keysym == SHIFT_R) {
            if (down) heldModifiers += keysym else heldModifiers -= keysym
        }
        // 服务端不收 Unicode 键盘事件时，ASCII 一律按 US 布局发扫描码（其余字符发不了，丢弃）
        val unicode = unicodeSupported ?: RdpNative.nativeUnicodeSupported(h).also { unicodeSupported = it }
        when (val k = RdpInput.key(keysym, !unicode || heldModifiers.any(RdpInput::isShortcutModifier))) {
            null -> {}
            is RdpInput.Key.Scancode -> {
                val wrapShift = k.needsShift && !shiftHeld && down
                if (wrapShift) RdpNative.nativeKey(h, 0x2A, true)
                RdpNative.nativeKey(h, k.code, down)
                if (wrapShift) RdpNative.nativeKey(h, 0x2A, false)
            }
            is RdpInput.Key.Unicode -> if (unicode) for (unit in RdpInput.utf16(k.codepoint)) RdpNative.nativeUnicode(h, unit, down)
        }
    }

    fun clipboard(text: String) {
        handle.takeIf { it != 0L }?.let { RdpNative.nativeClipboard(it, text.replace("\n", "\r\n")) }
    }

    private companion object {
        const val SHIFT_L = 0xFFE1
        const val SHIFT_R = 0xFFE2
    }
}
