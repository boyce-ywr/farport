package com.ywr.farport.feature.remote

import com.ywr.farport.core.base.tx
import android.graphics.Bitmap
import android.net.TrafficStats
import android.os.Process
import com.ywr.farport.core.rdp.RdpCertificate
import com.ywr.farport.core.rdp.RdpConfig
import com.ywr.farport.core.rdp.RdpLibrary
import com.ywr.farport.core.rdp.RdpListener
import com.ywr.farport.core.rdp.RdpSession
import com.ywr.farport.core.rdp.RdpState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

interface RdpSecrets {
    /** 已保存的密码；没有返回 null（FreeRDP 要凭据时再经 [RemotePrompts.credentials] 询问）。 */
    fun savedPassword(): CharArray?
}

/**
 * RDP 远程桌面：[RdpSession]（:core:rdp，FreeRDP JNI）。位图由 native 在回调里直接写，这里只转发状态与输入。
 *
 * 画质四档（换档 = 重连一次，FreeRDP 的色深与图形管线在连接时协商）：
 * 低 = 16 位色、无 GFX（D14 默认）；中 = 32 位色、无 GFX；高 = 32 位 + RDPGFX（小缓存）；4K = 32 位 + RDPGFX 完整缓存。
 * 三段进度：开始 → 证书确认 / 要凭据 = 协商结束、进入认证；FreeRDP 报「已连接」= 进入首帧；第一块画面拷进位图 = 完成。
 */
class RdpRemote(
    override val displayName: String,
    private val library: RdpLibrary,
    private val configDir: File,
    /** 真实目标（经隧道时 [RdpConfig.host] 会被换成 127.0.0.1）。 */
    private val baseConfig: RdpConfig,
    private val route: RemoteRoute,
    private val secrets: RdpSecrets,
    private val prompts: RemotePrompts,
    private val trustKey: String,
    initialQuality: RemoteQuality = RemoteQuality.Low,
) : RemoteDesktop {
    override val protocolLabel = "RDP"
    private val clock = PhaseClock(::nowMs)
    private val _state = MutableStateFlow<RemoteState>(RemoteState.Connecting(tx(R.string.remote_preparing_to_connect), ConnectProgress.IDLE))
    override val state: StateFlow<RemoteState> = _state
    override val frame = RemoteFrame()
    override var onRemoteClipboard: ((String) -> Unit)? = null
    override val drawsLocalPointer = true
    @Volatile override var quality = initialQuality
        private set
    override val qualityChoices = RemoteQuality.entries

    /** D14：高画质（GFX）1080p 内存超过 300 MB，必须用户明确选；自动只在 低 / 中 之间。 */
    override val autoTiers = listOf(RemoteQuality.Low, RemoteQuality.Medium)
    override val qualitySwitchReconnects = true
    override var frameRateCap: Int = 60

    @Volatile private var session: RdpSession? = null
    @Volatile private var link: RemoteLink? = null
    @Volatile private var closed = false
    @Volatile private var everConnected = false
    @Volatile private var certRejected = false
    @Volatile private var firstFrame = false
    private var typed: Triple<String, String, CharArray>? = null
    private var worker: Thread? = null
    private var rxBase = -1L
    private var rxAt = 0L

    private fun publishConnecting(step: String) {
        if (closed) return
        _state.value = RemoteState.Connecting(step, clock.snapshot())
    }

    private val listener = object : RdpListener {
        override fun onState(state: RdpState) {
            // 换会话（重连 / 换画质）时旧会话会报 Closed：那不是用户关的，忽略；真正的关闭在 close() 里自己置状态
            if (state == RdpState.Closed || closed) return
            when (state) {
                is RdpState.Connecting -> publishConnecting(state.step)
                is RdpState.Connected -> {
                    everConnected = true
                    clock.enter(ConnectPhase.FirstFrame)
                    _state.value = RemoteState.Connected(
                        state.width, state.height,
                        "FreeRDP ${RdpLibrary.FREERDP_VERSION} · ${quality.label}" + (baseConfig.security.arg?.let { " · ${it.uppercase()}" } ?: ""),
                        clock.snapshot().takeIf { clock.finished },
                    )
                }
                is RdpState.Disconnected -> {
                    if (state.authFailed) {
                        typed?.third?.fill('\u0000')
                        typed = null
                    }
                    link?.close()
                    link = null
                    _state.value = RemoteState.Disconnected(Failures.rdp(state.code, state.reason, everConnected, certRejected))
                }
                RdpState.Closed -> {}
            }
        }

        override fun onBitmap(bitmap: Bitmap) {
            frame.bitmap = bitmap
            frame.generation++
            frame.invalidate()
        }

        override fun onFrame(x: Int, y: Int, w: Int, h: Int) {
            if (!firstFrame) {
                firstFrame = true
                clock.finish()
                val s = _state.value
                if (s is RemoteState.Connected) _state.value = s.copy(progress = clock.snapshot())
            }
            frame.invalidate()
        }

        override fun onClipboard(text: String) {
            onRemoteClipboard?.invoke(text)
        }

        override fun authenticate(user: String?, domain: String?): Triple<String, String, CharArray>? {
            clock.enter(ConnectPhase.Auth)
            publishConnecting(tx(R.string.remote_step_needs_credentials))
            typed?.let { return Triple(it.first, it.second, it.third.copyOf()) }
            val r = clock.userWait { prompts.credentials(tx(R.string.remote_sign_in_to, displayName), user, domain) } ?: return null
            typed = Triple(r.first, r.second, r.third.copyOf())
            return r
        }

        override fun verifyCertificate(cert: RdpCertificate): Boolean {
            publishConnecting(tx(R.string.remote_step_checking_certificate))
            val ok = clock.userWait {
                prompts.confirmCertificate(
                    trustKey, tx(R.string.remote_rdp_server_certificate), cert.fingerprint, cert.previousFingerprint,
                    tx(R.string.remote_rdp_cert_detail, cert.host, cert.port, cert.commonName, cert.subject, cert.issuer),
                )
            }
            if (!ok) certRejected = true
            // TLS 握手到这里结束，接下来是 NLA / 登录
            clock.enter(ConnectPhase.Auth)
            publishConnecting(tx(if (ok) R.string.remote_step_authenticating else R.string.remote_step_cert_not_trusted))
            return ok
        }
    }

    @Synchronized
    override fun start() {
        if (closed || worker?.isAlive == true) return
        worker = Thread({ connectBlocking() }, "rdp-start").apply {
            isDaemon = true
            start()
        }
    }

    private fun connectBlocking() {
        try {
            certRejected = false
            firstFrame = false
            clock.begin()
            val st = library.load()
            if (st !is RdpLibrary.Status.Ready) {
                // load() 只会返回 Ready / Failed：失败时给人话原因（dlopen 原文在 WpLog 里）；不再把「没加载过」当成「要用户导入」
                val f = st as? RdpLibrary.Status.Failed
                val kind = if (f?.problem == RdpLibrary.Problem.Incompatible) FailureKind.OutdatedComponent else FailureKind.MissingComponent
                _state.value = RemoteState.Disconnected(Failure(kind, f?.reason ?: tx(R.string.remote_fail_missing_component)))
                return
            }
            session?.close()
            link?.close()
            clock.begin()
            clock.note = ""
            publishConnecting(tx(R.string.remote_connecting_to, baseConfig.host, baseConfig.port))
            val l = route.open(baseConfig.host, baseConfig.port) { publishConnecting(it) }
            if (l.host != baseConfig.host) clock.note = tx(R.string.remote_note_via_ssh_tunnel)
            link = l
            val q = quality
            val cfg = baseConfig.copy(
                host = l.host, port = l.port,
                serverName = if (l.host != baseConfig.host) baseConfig.host else null,
                colorDepth = if (q == RemoteQuality.Low) 16 else 32,
                graphicsPipeline = q >= RemoteQuality.High,
                gfxSmallCache = q != RemoteQuality.Ultra,
            )
            val s = RdpSession(library, configDir, cfg, listener)
            session = s
            val pw = (typed?.third?.copyOf() ?: clock.userWait { secrets.savedPassword() })?.let { chars ->
                try {
                    String(chars).toByteArray(Charsets.UTF_8)
                } finally {
                    chars.fill('\u0000')
                }
            }
            s.connect(pw)
        } catch (e: Exception) {
            link?.close()
            link = null
            if (!closed) _state.value = RemoteState.Disconnected(Failures.fromException(e, e.message ?: e.javaClass.simpleName, everConnected))
        }
    }

    override fun reconnect() {
        start()
    }

    override fun close() {
        closed = true
        session?.close()
        link?.close()
        typed?.third?.fill('\u0000')
        typed = null
        _state.value = RemoteState.Closed
    }

    override fun setQuality(q: RemoteQuality) {
        if (q == quality || q !in qualityChoices) return
        quality = q
        session?.disconnect()
        Thread({
            Thread.sleep(300)
            start()
        }, "rdp-quality").apply { isDaemon = true }.start()
    }

    override fun stats(): RemoteStats? {
        val s = session ?: return null
        if (_state.value !is RemoteState.Connected) return null
        // FreeRDP 不把收发字节数交给 Kotlin：用本应用的下行流量近似（会话期间其它流量很少）
        val rx = TrafficStats.getUidRxBytes(Process.myUid())
        val now = System.nanoTime()
        var kbps: Float? = null
        if (rx >= 0 && rxBase >= 0 && now > rxAt) kbps = (rx - rxBase) * 1e9f / (now - rxAt) / 1024f
        rxBase = rx
        rxAt = now
        return RemoteStats(s.inputLatencyMs, s.updatesPerSecond, kbps, s.copyMs, s.inputLatencyMs, s.lastInputLatencyMs)
    }

    override fun pointer(x: Int, y: Int, buttons: Int) {
        session?.pointer(x, y, buttons)
    }

    override fun wheel(x: Int, y: Int, notches: Int, horizontal: Boolean) {
        session?.let {
            it.pointer(x, y, 0)
            it.wheel(notches, horizontal)
        }
    }

    override fun key(keysym: Int, down: Boolean) {
        session?.keysym(keysym, down)
    }

    override fun sendClipboard(text: String) {
        session?.clipboard(text)
    }

    override fun dropConnection() {
        session?.disconnect()
    }
}
