package com.ywr.waypoint.core.vnc

import com.ywr.waypoint.core.base.ProxyException
import com.ywr.waypoint.core.base.NetErrors
import com.ywr.waypoint.core.base.WpLog
import com.ywr.waypoint.core.base.tx
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

sealed interface VncState {
    data class Connecting(val step: String, val attempt: Int = 0) : VncState
    data class Connected(val info: RfbServerInfo) : VncState

    /**
     * [authFailed] 时不会自动重连（密码错再试只会被锁）。[cause] 是原始异常（界面按类型给「下一步」），
     * [securityType] 是断开时已经协商出的安全类型（-1 = 还没到那一步）。
     */
    data class Disconnected(
        val reason: String,
        val authFailed: Boolean = false,
        val cause: Throwable? = null,
        val securityType: Int = -1,
    ) : VncState
    data object Closed : VncState
}

/**
 * 一个 VNC 会话：自己的连接线程 + 断线自动重连（连上过、且不是认证失败时，退避 1/2/4/8 秒最多 4 次）。
 * 每次（重）连都向 [transport] 要一个新的 Socket——直连，或 SSH 隧道的本地端口。
 */
class VncSession(
    private val config: RfbConfig,
    private val creds: RfbCredentials,
    private val listener: RfbListener,
    private val images: ImageDecoder?,
    private val transport: (onStep: (String) -> Unit) -> Socket,
    private val onState: (VncState) -> Unit,
    /** 自动重连次数；0 = 不自己重连（由上层的重连策略接管，见 :feature:remote 的 RemoteSession）。 */
    private val maxRetries: Int = MAX_RETRIES,
) {
    @Volatile var client: RfbClient? = null
        private set
    @Volatile private var closed = false
    private val generation = AtomicInteger()

    /** 下一次（重）连用的画质（在线换档后，重连也保持新档位）。 */
    @Volatile var quality: RfbQuality = config.quality
    private var thread: Thread? = null

    @Synchronized
    fun start() {
        if (closed) return
        thread?.takeIf { it.isAlive }?.let { return }
        val gen = generation.incrementAndGet()
        thread = Thread({ run(gen) }, "vnc-${config.host}").apply { isDaemon = true; start() }
    }

    /** 手动重连（断开状态下点「重连」）。 */
    fun reconnect() {
        client?.close()
        thread?.join(2000)
        start()
    }

    fun close() {
        closed = true
        generation.incrementAndGet()
        client?.close()
        thread?.interrupt()
        onState(VncState.Closed)
    }

    private fun run(gen: Int) {
        var attempt = 0
        var everConnected = false
        while (!closed && gen == generation.get()) {
            val c = RfbClient(config.copy(quality = quality), creds, listener, images)
            val timer = WpLog.timer()
            try {
                onState(VncState.Connecting(tx(R.string.vnc_connecting_to, config.host, config.port), attempt))
                val socket = transport { onState(VncState.Connecting(it, attempt)) }
                socket.soTimeout = 0
                client = c
                onState(VncState.Connecting(tx(R.string.vnc_handshake), attempt))
                val info = c.handshake(socket)
                WpLog.event(
                    "vnc", "connect",
                    "host" to config.host, "port" to config.port, "ms" to timer.ms(), "attempt" to attempt,
                    "rfb" to info.version, "security" to info.securityType, "size" to "${info.width}x${info.height}",
                    "bpp" to info.serverFormat.bitsPerPixel, "quality" to config.quality.name, "tunnelled" to config.tunnelled,
                )
                listener.onResize(c.framebuffer)
                everConnected = true
                attempt = 0
                onState(VncState.Connected(info))
                c.runLoop()
                if (closed) return
                onState(VncState.Disconnected(tx(R.string.vnc_err_disconnected), securityType = c.securityType))
            } catch (e: RfbAuthException) {
                c.close()
                WpLog.event("vnc", "connect.failed", "host" to config.host, "port" to config.port, "ms" to timer.ms(), "error" to "auth")
                if (!closed) onState(VncState.Disconnected(e.message ?: tx(R.string.vnc_authentication_failed), authFailed = true, cause = e, securityType = c.securityType))
                return
            } catch (e: Exception) {
                c.close()
                if (closed) return
                val reason = describe(e)
                WpLog.event(
                    "vnc", if (everConnected) "disconnect" else "connect.failed",
                    "host" to config.host, "port" to config.port, "ms" to timer.ms(), "attempt" to attempt,
                    "error" to generateSequence<Throwable>(e) { it.cause }.last().javaClass.simpleName, "reason" to reason,
                )
                onState(VncState.Disconnected(reason, cause = e, securityType = c.securityType))
                if (!everConnected || attempt >= maxRetries) return
            }
            if (!everConnected) return
            attempt++
            if (attempt > maxRetries) return
            try {
                Thread.sleep(1000L shl (attempt - 1))
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    companion object {
        const val MAX_RETRIES = 4

        fun tcp(host: String, port: Int, timeoutMs: Int = 10_000): Socket {
            // 注意别写成 Socket().apply { connect(…port…) }：apply 里的 port 会解析成 Socket.getPort()（未连接时是 0）
            val address = InetSocketAddress(host, port)
            return Socket().also { it.connect(address, timeoutMs) }
        }

        fun describe(e: Throwable): String {
            if (e is RfbProtocolException) return e.message ?: tx(R.string.vnc_protocol_error)
            // 代理 / SSH 隧道那一段的失败有自己的说法（消息本来就是给用户看的）
            generateSequence(e) { it.cause }.firstOrNull { it is ProxyException }?.message?.let { return it }
            return when (NetErrors.kind(e)) {
                NetErrors.Kind.UnknownHost -> tx(R.string.vnc_host_not_found)
                NetErrors.Kind.Refused -> tx(R.string.vnc_connection_refused)
                NetErrors.Kind.Unreachable -> tx(R.string.vnc_network_unreachable)
                NetErrors.Kind.Timeout -> tx(R.string.vnc_connection_timed_out)
                NetErrors.Kind.Other -> if (e is IOException) e.message ?: tx(R.string.vnc_connection_lost) else e.message ?: e.javaClass.simpleName
            }
        }
    }
}
