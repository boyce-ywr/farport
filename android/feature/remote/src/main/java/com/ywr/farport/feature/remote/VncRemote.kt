package com.ywr.farport.feature.remote

import com.ywr.farport.core.base.tx
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.ywr.farport.core.vnc.CertificateInfo
import com.ywr.farport.core.vnc.Framebuffer
import com.ywr.farport.core.vnc.ImageDecoder
import com.ywr.farport.core.vnc.Rect
import com.ywr.farport.core.vnc.RemoteCursor
import com.ywr.farport.core.vnc.RfbConfig
import com.ywr.farport.core.vnc.RfbCredentials
import com.ywr.farport.core.vnc.RfbListener
import com.ywr.farport.core.vnc.RfbPhase
import com.ywr.farport.core.vnc.RfbQuality
import com.ywr.farport.core.vnc.SecurityType
import com.ywr.farport.core.vnc.VncSession
import com.ywr.farport.core.vnc.VncState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable

/** 连到哪里：直连就是原地址；经 SSH 隧道则是 `127.0.0.1:本地端口`。[close] 拆掉隧道。 */
class RemoteLink(val host: String, val port: Int, private val onClose: () -> Unit = {}) : Closeable {
    override fun close() = onClose()
}

/** 每次（重）连都开一条新链路。直连实现见 [DIRECT]；SSH 隧道由 App 用 SshConnection.openTunnel 实现。 */
fun interface RemoteRoute {
    /** 阻塞；失败抛异常（消息给用户看）。 */
    fun open(host: String, port: Int, onStep: (String) -> Unit): RemoteLink

    companion object {
        val DIRECT = RemoteRoute { host, port, _ -> RemoteLink(host, port) }
    }
}

/** VNC 会话需要的凭据来源（App 从凭据库取，取不到就经 [RemotePrompts] 现场问）。 */
interface VncSecrets {
    /** 已保存的密码；没有返回 null（会转而询问用户）。 */
    fun savedPassword(): CharArray?
}

internal fun nowMs(): Long = System.nanoTime() / 1_000_000

/**
 * VNC 远程桌面：[VncSession]（:core:vnc）+ 位图。解码线程每处理完一次 FramebufferUpdate，
 * 把脏矩形 `setPixels` 进 [RemoteFrame.bitmap]，再通知画布重绘。
 *
 * 断线重连交给上层的 [RemoteSession]（这里 VncSession 不自己重试）；画质在线切换不重连。
 */
class VncRemote(
    override val displayName: String,
    private val host: String,
    private val port: Int,
    /** ARD（macOS）用户名；空 = 只用 VNC 密码。 */
    private val ardUser: String?,
    initialQuality: RemoteQuality,
    private val route: RemoteRoute,
    private val tunnelled: Boolean,
    private val secrets: VncSecrets,
    private val prompts: RemotePrompts,
    /** 证书信任记录的键（一般是主机配置 id）。 */
    private val trustKey: String,
) : RemoteDesktop {
    override val protocolLabel = "VNC"
    private val clock = PhaseClock(::nowMs)
    private val _state = MutableStateFlow<RemoteState>(RemoteState.Connecting(tx(R.string.remote_preparing_to_connect), ConnectProgress.IDLE))
    override val state: StateFlow<RemoteState> = _state
    override val frame = RemoteFrame()
    override var onRemoteClipboard: ((String) -> Unit)? = null
    @Volatile override var drawsLocalPointer = true
        private set
    @Volatile override var quality = initialQuality
        private set
    override val qualityChoices = RemoteQuality.entries
    override val autoTiers = listOf(RemoteQuality.Low, RemoteQuality.Medium, RemoteQuality.High)
    override val qualitySwitchReconnects = false

    override var frameRateCap: Int = 60
        set(v) {
            field = v
            session?.client?.minFrameIntervalMs = intervalFor(v)
        }

    @Volatile private var background = false
    private var session: VncSession? = null
    @Volatile private var link: RemoteLink? = null
    @Volatile private var closed = false
    @Volatile private var everConnected = false
    @Volatile private var connectedInfo: String = ""
    /** 用户这次会话里输入过的密码：重连时不用再问（内存里，关闭会话时清零）。 */
    private var typedPassword: CharArray? = null

    private val images = ImageDecoder { data, len, w, h, out ->
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val b = BitmapFactory.decodeByteArray(data, 0, len, opts) ?: return@ImageDecoder false
        try {
            if (b.width != w || b.height != h) return@ImageDecoder false
            b.getPixels(out, 0, w, 0, 0, w, h)
            true
        } finally {
            b.recycle()
        }
    }

    private val credentials = object : RfbCredentials {
        override fun password(kind: Int): CharArray? {
            typedPassword?.let { return it.copyOf() }
            // 取保存的密码可能要先过生物识别：等用户的时间不计入连接耗时
            clock.userWait { secrets.savedPassword() }?.let { return it }
            val what = if (kind == SecurityType.ARD) tx(R.string.remote_macos_password_for, ardUser) else tx(R.string.remote_vnc_password)
            val pw = clock.userWait { prompts.password(tx(R.string.remote_connect_to, displayName), what) } ?: return null
            typedPassword = pw.copyOf()
            return pw
        }

        override fun username(): String? = ardUser?.takeIf { it.isNotBlank() }

        override fun confirmCertificate(info: CertificateInfo): Boolean = clock.userWait {
            prompts.confirmCertificate(
                trustKey, tx(R.string.remote_vnc_server_certificate), info.sha256, null,
                tx(R.string.remote_vnc_cert_detail, info.host, info.port, info.subject, info.issuer) + if (info.selfSigned) tx(R.string.remote_cert_self_signed) else "",
            )
        }
    }

    private val listener = object : RfbListener {
        override fun onPhase(phase: RfbPhase) {
            when (phase) {
                RfbPhase.Auth -> {
                    clock.enter(ConnectPhase.Auth)
                    publishConnecting(tx(R.string.remote_step_authenticating))
                }
                RfbPhase.Init -> {
                    clock.enter(ConnectPhase.FirstFrame)
                    publishConnecting(tx(R.string.remote_step_waiting_first_frame))
                }
                RfbPhase.FirstUpdate -> {
                    clock.finish()
                    val s = _state.value
                    if (s is RemoteState.Connected) _state.value = s.copy(progress = clock.snapshot())
                }
            }
        }

        override fun onResize(fb: Framebuffer) {
            synchronized(fb.lock) {
                val old = frame.bitmap
                if (old == null || old.width != fb.width || old.height != fb.height) {
                    frame.bitmap = Bitmap.createBitmap(fb.width, fb.height, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) }
                    frame.generation++
                }
                frame.bitmap?.setPixels(fb.pixels, 0, fb.width, 0, 0, fb.width, fb.height)
                prediction.onResized()
            }
            frame.invalidate()
        }

        override fun onUpdate(fb: Framebuffer, dirty: List<Rect>) {
            val b = frame.bitmap ?: return
            if (b.width != fb.width || b.height != fb.height) {
                onResize(fb)
                return
            }
            if (prediction.active && session?.client?.appleServer == true) {
                prediction.onUpdate(fb, dirty)
            } else {
                frame.snapshot = null
                for (r in dirty) b.setPixels(fb.pixels, r.y * fb.width + r.x, fb.width, r.x, r.y, r.w, r.h)
            }
            frame.invalidate()
        }

        override fun onCursor(cursor: RemoteCursor?) {
            drawsLocalPointer = false
            frame.cursor = cursor?.let {
                CursorImage(Bitmap.createBitmap(it.argb, it.width, it.height, Bitmap.Config.ARGB_8888), it.hotX, it.hotY)
            }
            frame.invalidate()
        }

        override fun onClipboard(text: String) {
            onRemoteClipboard?.invoke(text)
        }
    }

    private fun publishConnecting(step: String) {
        if (closed) return
        _state.value = RemoteState.Connecting(step, clock.snapshot())
    }

    private fun rfbQuality(q: RemoteQuality) = when (q) {
        RemoteQuality.Ultra -> RfbQuality.Lossless
        RemoteQuality.High -> RfbQuality.High
        RemoteQuality.Medium -> RfbQuality.Medium
        RemoteQuality.Low -> RfbQuality.Low
    }

    @Synchronized
    override fun start() {
        if (closed) return
        session?.let {
            it.start()
            return
        }
        clock.begin()
        clock.note = if (tunnelled) tx(R.string.remote_note_via_ssh_tunnel) else ""
        val s = VncSession(
            RfbConfig(host, port, rfbQuality(quality), tunnelled = tunnelled),
            credentials,
            listener,
            images,
            transport = { onStep ->
                link?.close()
                clock.begin()
                publishConnecting(tx(R.string.remote_connecting_to, host, port))
                val l = route.open(host, port) { publishConnecting(it) }
                link = l
                VncSession.tcp(l.host, l.port)
            },
            onState = ::onVncState,
            maxRetries = 0,
        )
        s.quality = rfbQuality(quality)
        session = s
        s.start()
    }

    private fun onVncState(s: VncState) {
        if (closed && s !is VncState.Closed) return
        when (s) {
            is VncState.Connecting -> {
                // 「连接 host:port」由 transport 自己报；这里只转发别的步骤（如「握手」）
                if (s.step == tx(com.ywr.farport.core.vnc.R.string.vnc_handshake)) publishConnecting(tx(R.string.remote_step_negotiating))
            }
            is VncState.Connected -> {
                everConnected = true
                val c = session?.client
                c?.minFrameIntervalMs = intervalFor(frameRateCap)
                c?.paused = background
                val i = s.info
                connectedInfo = "RFB ${i.version} · ${SecurityType.name(i.securityType)}"
                _state.value = RemoteState.Connected(i.width, i.height, connectedInfo, clock.snapshot().takeIf { clock.finished })
            }
            is VncState.Disconnected -> {
                if (s.authFailed) {
                    typedPassword?.fill('\u0000')
                    typedPassword = null
                }
                link?.close()
                link = null
                _state.value = RemoteState.Disconnected(Failures.vnc(s.cause, s.reason, s.securityType, everConnected))
            }
            VncState.Closed -> _state.value = RemoteState.Closed
        }
    }

    override fun reconnect() {
        Thread({ session?.reconnect() ?: start() }, "vnc-reconnect").apply { isDaemon = true }.start()
    }

    override fun close() {
        closed = true
        session?.close()
        link?.close()
        typedPassword?.fill('\u0000')
        typedPassword = null
        _state.value = RemoteState.Closed
    }

    override fun setQuality(q: RemoteQuality) {
        if (q == quality) return
        quality = q
        // 在线换档：RFB 允许握手后改像素格式与编码；在下一次请求画面前生效，不重连
        session?.quality = rfbQuality(q)
        session?.client?.setQuality(rfbQuality(q))
    }

    override fun setBackground(background: Boolean) {
        this.background = background
        session?.client?.paused = background
        if (!background) refresh()
    }

    override fun idleMs(): Long? {
        val c = session?.client ?: return null
        if (_state.value !is RemoteState.Connected) return null
        val t = c.lastMessageAt
        return if (t == 0L) null else (System.nanoTime() - t) / 1_000_000
    }

    override fun monitors(): List<Monitor> = session?.client?.screens.orEmpty().map { Monitor(it.x, it.y, it.w, it.h) }

    override fun stats(): RemoteStats? {
        val c = session?.client ?: return null
        if (_state.value !is RemoteState.Connected) return null
        return RemoteStats(c.latencyMs, c.updatesPerSecond, c.kilobytesPerSecond, c.decodeMs, c.inputLatencyMs, c.lastInputLatencyMs)
    }

    override fun pointer(x: Int, y: Int, buttons: Int) {
        session?.client?.pointer(x, y, buttons)
    }

    override fun wheel(x: Int, y: Int, notches: Int, horizontal: Boolean) {
        val c = session?.client ?: return
        // RFB 的滚轮 = 按钮 4/5（横向 6/7）按下再抬起，一格一对；一批拼成一次写
        val bit = when {
            horizontal && notches > 0 -> 1 shl 5
            horizontal -> 1 shl 6
            notches > 0 -> 1 shl 3
            else -> 1 shl 4
        }
        c.wheel(x, y, bit, kotlin.math.abs(notches))
    }

    /**
     * 预测滚动的解码线程一侧：双缓冲（写后台位图，写完连同确认的滚动量一起换上去），逐帧确认远端滚了多少。
     * 只在 [active] 且连的是 macOS 时生效；关掉就走原来的单缓冲路径。
     */
    private inner class Prediction : ScrollPrediction {
        @Volatile override var active = false
            set(v) {
                if (v != field) stale = true
                field = v
                // 立即发布当前画面：静止画面下远端可能很久不发帧，不能等下一帧才开始预测
                val bm = frame.bitmap
                frame.snapshot = if (v && bm != null) FrameSnapshot(bm, confirmer.confirmed) else null
            }

        /** 刚打开 / 关过：后台位图的内容不可信，下一帧整张重写。 */
        @Volatile private var stale = true
        private val confirmer = ScrollConfirmer()
        /** 上一帧显示的位图之外的那一张（内容停在两帧以前）。 */
        private var back: Bitmap? = null
        private var prevDirty: List<Rect> = emptyList()

        override fun armed(remoteX: Int, envLo: Long, envHi: Long) {
            // 一次滑动里取样列不动（直接触摸时焦点会微微漂）：上一段没对平之前不换列
            val now = System.nanoTime()
            if (confirmer.columnX < 0 || now - confirmer.armedUntilNanos > 0) confirmer.columnX = remoteX
            confirmer.envLo = envLo
            confirmer.envHi = envHi
            confirmer.armedUntilNanos = now + ARM_NANOS
        }

        /** 帧缓冲锁内、解码线程。 */
        fun onUpdate(fb: Framebuffer, dirty: List<Rect>) {
            val front = frame.snapshot?.bitmap ?: frame.bitmap ?: return
            var b = back
            if (b == null || stale || b === front || b.width != fb.width || b.height != fb.height) {
                stale = false
                b = Bitmap.createBitmap(fb.width, fb.height, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) }
                b.setPixels(fb.pixels, 0, fb.width, 0, 0, fb.width, fb.height)
            } else {
                // 后台位图停在两帧以前：补上一帧和这一帧的脏矩形
                for (r in prevDirty) b.setPixels(fb.pixels, r.y * fb.width + r.x, fb.width, r.x, r.y, r.w, r.h)
                for (r in dirty) b.setPixels(fb.pixels, r.y * fb.width + r.x, fb.width, r.x, r.y, r.w, r.h)
            }
            val w = fb.width
            val h = fb.height
            confirmer.onFrame(
                w, h, System.nanoTime(),
                sampleNew = { xs -> Array(xs.size) { i -> IntArray(h) { y -> fb.pixels[y * w + xs[i]] } } },
                sampleOld = { xs -> Array(xs.size) { i -> IntArray(h).also { front.getPixels(it, 0, 1, xs[i], 0, 1, h) } } },
            )
            frame.snapshot = FrameSnapshot(b, confirmer.confirmed)
            frame.bitmap = b
            back = front
            prevDirty = dirty
        }

        /** 帧缓冲锁内：新位图已经整张写好。 */
        fun onResized() {
            back = null
            prevDirty = emptyList()
            confirmer.resetCache()
            val bm = frame.bitmap
            frame.snapshot = if (active && bm != null) FrameSnapshot(bm, confirmer.confirmed) else null
        }
    }

    private val prediction = Prediction()

    override val scrollPrediction: ScrollPrediction?
        get() = if (session?.client?.appleServer == true) prediction else null

    /** macOS 屏幕共享把一格滚轮当成 1 像素的滚动（真机实测：1～392 格都是 n 格 = n 像素）；别的服务端按行滚，不定。 */
    override val wheelPixelsPerNotch: Float?
        get() = if (session?.client?.appleServer == true) APPLE_PX_PER_NOTCH else null

    override fun key(keysym: Int, down: Boolean) {
        session?.client?.key(keysym, down)
    }

    override fun sendClipboard(text: String) {
        session?.client?.clipboard(text)
    }

    override val clipboardSync: Boolean get() = session?.client?.clipboardSupported ?: true

    override val remoteIsMac: Boolean get() = session?.client?.appleServer ?: false

    override fun refresh() {
        session?.client?.refresh()
    }

    override fun probe() {
        session?.client?.probe()
    }

    override fun dropConnection() {
        session?.client?.close()
    }

    private companion object {
        const val APPLE_PX_PER_NOTCH = 1f

        /** 发出滚轮后多久之内逐帧检测滚动（远端出帧 150～250 ms，留足余量）。 */
        const val ARM_NANOS = 3_000_000_000L

        fun intervalFor(fps: Int): Long = if (fps <= 0) 0 else 1000L / fps
    }
}
