package com.ywr.waypoint.feature.remote

import com.ywr.waypoint.core.base.tx
import android.graphics.Bitmap
import com.ywr.waypoint.core.rdp.RdpCertificate
import com.ywr.waypoint.core.rdp.RdpConfig
import com.ywr.waypoint.core.rdp.RdpLibrary
import com.ywr.waypoint.core.rdp.RdpListener
import com.ywr.waypoint.core.rdp.RdpSession
import com.ywr.waypoint.core.rdp.RdpState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

interface RdpSecrets {
    /** 已保存的密码；没有返回 null（FreeRDP 要凭据时再经 [RemotePrompts.credentials] 询问）。 */
    fun savedPassword(): CharArray?
}

/**
 * RDP 远程桌面：[RdpSession]（:core:rdp，FreeRDP JNI）。位图由 native 在回调里直接写，这里只转发状态与输入。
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
) : RemoteDesktop {
    override val protocolLabel = "RDP"
    private val _state = MutableStateFlow<RemoteState>(RemoteState.Connecting(tx(R.string.remote_preparing_to_connect)))
    override val state: StateFlow<RemoteState> = _state
    override val frame = RemoteFrame()
    override var onRemoteClipboard: ((String) -> Unit)? = null
    override val drawsLocalPointer = true
    override var quality = if (baseConfig.colorDepth <= 16) RemoteQuality.Low else RemoteQuality.High
        private set
    override val qualityChoices = listOf(RemoteQuality.Low, RemoteQuality.High)

    @Volatile private var session: RdpSession? = null
    @Volatile private var link: RemoteLink? = null
    @Volatile private var closed = false
    private var typed: Triple<String, String, CharArray>? = null
    private var worker: Thread? = null

    private val listener = object : RdpListener {
        override fun onState(state: RdpState) {
            // 换会话（重连 / 换画质）时旧会话会报 Closed：那不是用户关的，忽略；真正的关闭在 close() 里自己置状态
            if (state == RdpState.Closed) return
            _state.value = when (state) {
                is RdpState.Connecting -> RemoteState.Connecting(state.step)
                is RdpState.Connected -> RemoteState.Connected(
                    state.width, state.height,
                    "FreeRDP ${RdpLibrary.FREERDP_VERSION}" + (baseConfig.security.arg?.let { " · ${it.uppercase()}" } ?: ""),
                )
                is RdpState.Disconnected -> {
                    if (state.authFailed) {
                        typed?.third?.fill('\u0000')
                        typed = null
                    }
                    RemoteState.Disconnected(state.reason, canRetry = !state.authFailed)
                }
                RdpState.Closed -> RemoteState.Closed
            }
            if (state is RdpState.Disconnected) {
                link?.close()
                link = null
            }
        }

        override fun onBitmap(bitmap: Bitmap) {
            frame.bitmap = bitmap
            frame.generation++
            frame.invalidate()
        }

        override fun onFrame(x: Int, y: Int, w: Int, h: Int) = frame.invalidate()

        override fun onClipboard(text: String) {
            onRemoteClipboard?.invoke(text)
        }

        override fun authenticate(user: String?, domain: String?): Triple<String, String, CharArray>? {
            typed?.let { return Triple(it.first, it.second, it.third.copyOf()) }
            val r = prompts.credentials(tx(R.string.remote_sign_in_to, displayName), user, domain) ?: return null
            typed = Triple(r.first, r.second, r.third.copyOf())
            return r
        }

        override fun verifyCertificate(cert: RdpCertificate): Boolean = prompts.confirmCertificate(
            trustKey, tx(R.string.remote_rdp_server_certificate), cert.fingerprint, cert.previousFingerprint,
            tx(R.string.remote_rdp_cert_detail, cert.host, cert.port, cert.commonName, cert.subject, cert.issuer),
        )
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
            val st = library.load()
            if (st !is RdpLibrary.Status.Ready) {
                _state.value = RemoteState.Disconnected(
                    (st as? RdpLibrary.Status.Failed)?.reason ?: tx(R.string.remote_rdp_not_bundled),
                    canRetry = false,
                    missingComponent = st !is RdpLibrary.Status.Failed,
                )
                return
            }
            session?.close()
            link?.close()
            _state.value = RemoteState.Connecting(tx(R.string.remote_connecting_to, baseConfig.host, baseConfig.port))
            val l = route.open(baseConfig.host, baseConfig.port) { _state.value = RemoteState.Connecting(it) }
            link = l
            val cfg = baseConfig.copy(
                host = l.host, port = l.port,
                serverName = if (l.host != baseConfig.host) baseConfig.host else null,
                colorDepth = if (quality == RemoteQuality.Low) 16 else 32,
                graphicsPipeline = quality != RemoteQuality.Low,
            )
            val s = RdpSession(library, configDir, cfg, listener)
            session = s
            val pw = (typed?.third?.copyOf() ?: secrets.savedPassword())?.let { chars ->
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
            _state.value = RemoteState.Disconnected(e.message ?: e.javaClass.simpleName)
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
        return RemoteStats(null, s.updatesPerSecond, null)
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
}
