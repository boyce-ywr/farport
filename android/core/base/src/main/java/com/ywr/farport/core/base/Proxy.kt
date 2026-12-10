package com.ywr.farport.core.base

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

enum class ProxyType { None, Socks5, Http }

/**
 * 出站代理（设置页配置，SSH 与远程桌面共用）。只有主机和端口：不支持带用户名密码的代理。
 *
 * [bypassLocal] 为真时，回环、局域网私有地址、链路本地地址和 `.local` 名字直连，不走代理——
 * 否则一开全局代理，家里的机器反而连不上。
 */
data class ProxyConfig(
    val type: ProxyType = ProxyType.None,
    val host: String = "",
    val port: Int = 0,
    val bypassLocal: Boolean = true,
) {
    val enabled: Boolean get() = type != ProxyType.None && host.isNotBlank() && port in 1..65535

    /** 连 [targetHost] 要不要走这个代理。 */
    fun appliesTo(targetHost: String): Boolean = enabled && !(bypassLocal && isLocalAddress(targetHost))

    companion object {
        val NONE = ProxyConfig()

        /** 回环 / 私有网段 / 链路本地 / `.local`。只看字面量，不做 DNS 解析（解析本身就可能要走代理）。 */
        fun isLocalAddress(host: String): Boolean {
            val h = host.trim().trim('[', ']').lowercase()
            if (h.isEmpty()) return false
            if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local")) return true
            val v4 = h.split('.')
            if (v4.size == 4 && v4.all { p -> p.isNotEmpty() && p.length <= 3 && p.all(Char::isDigit) }) {
                val o = v4.map(String::toInt)
                if (o.any { it > 255 }) return false
                return o[0] == 10 || o[0] == 127 ||
                    (o[0] == 172 && o[1] in 16..31) ||
                    (o[0] == 192 && o[1] == 168) ||
                    (o[0] == 169 && o[1] == 254) ||
                    (o[0] == 100 && o[1] in 64..127)   // CGNAT / Tailscale 这类内网
            }
            if (':' in h) {
                return h == "::1" || h.startsWith("fe8") || h.startsWith("fe9") || h.startsWith("fea") || h.startsWith("feb") ||
                    h.startsWith("fc") || h.startsWith("fd")
            }
            return false
        }
    }
}

/** 代理握手失败；[message] 可直接给用户看。 */
class ProxyException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** 一条「连到哪里」的链路：直连就是原地址；经代理则是本机回环上的转发端口。[close] 拆掉转发。 */
class NetLink(val host: String, val port: Int, private val onClose: () -> Unit = {}) : Closeable {
    private val closed = AtomicBoolean()
    override fun close() {
        if (closed.compareAndSet(false, true)) onClose()
    }
}

/** 每次（重）连都开一条新链路。阻塞；失败抛异常（消息给用户看）。 */
fun interface NetRoute {
    fun open(host: String, port: Int): NetLink

    companion object {
        val DIRECT = NetRoute { host, port -> NetLink(host, port) }

        /**
         * 按 [proxy] 的当前值决定：不适用就直连，否则经本机转发端口走代理。[proxy] 每次连接时现取，改设置不用重启。
         * [dial] 是「经代理接通目标」的做法，原样交给 [ProxyForwarder]。
         */
        fun viaProxy(dial: ProxyDial = ProxyDial.DEFAULT, proxy: () -> ProxyConfig): NetRoute = NetRoute { host, port ->
            val p = proxy()
            if (!p.appliesTo(host)) {
                NetLink(host, port)
            } else {
                val f = ProxyForwarder.open(p, host, port, dial = dial)
                NetLink("127.0.0.1", f.localPort) { f.close() }
            }
        }
    }
}

/**
 * 「经代理接通目标」这一个动作：[ProxyForwarder] 每需要一条到目标的连接就调一次。
 *
 * 单独成一个接口是为了能换掉它：转发器拨了几次、某一次拨不通会怎样，换一个会记账 / 会失败的实现就能直接看到，
 * 不必去数代理那头的监听口上来了几条连接。
 */
fun interface ProxyDial {
    /** 返回到 [targetHost]:[targetPort] 的透明字节流；拨不通抛 [IOException]（消息给用户看）。 */
    fun dial(proxy: ProxyConfig, targetHost: String, targetPort: Int, timeoutMs: Int): Socket

    companion object {
        /** 真的去连代理并握手：[ProxyDialer.connect]。 */
        val DEFAULT = ProxyDial { proxy, targetHost, targetPort, timeoutMs -> ProxyDialer.connect(proxy, targetHost, targetPort, timeoutMs) }
    }
}

/** SOCKS5（RFC 1928，不带认证）与 HTTP CONNECT 的客户端握手。 */
object ProxyDialer {
    /**
     * 连上代理并让它接通 [targetHost]:[targetPort]；返回的 Socket 之后就是到目标的透明字节流。
     * 主机名原样交给代理解析（远端 DNS），本机不解析。
     */
    fun connect(proxy: ProxyConfig, targetHost: String, targetPort: Int, timeoutMs: Int = 15_000): Socket {
        require(proxy.enabled) { "proxy is not enabled" }
        val timer = WpLog.timer()
        val socket = Socket()
        try {
            try {
                socket.connect(InetSocketAddress(proxy.host, proxy.port), timeoutMs)
            } catch (e: IOException) {
                throw ProxyException(tx(R.string.base_proxy_unreachable, proxy.host, proxy.port, e.message ?: e.javaClass.simpleName), e)
            }
            socket.tcpNoDelay = true
            socket.soTimeout = timeoutMs
            try {
                when (proxy.type) {
                    ProxyType.Socks5 -> socks5(socket, proxy, targetHost, targetPort)
                    ProxyType.Http -> httpConnect(socket, proxy, targetHost, targetPort)
                    ProxyType.None -> error("unreachable")
                }
            } catch (e: EOFException) {
                throw ProxyException(tx(R.string.base_proxy_closed, proxy.host, proxy.port), e)
            }
            socket.soTimeout = 0
            WpLog.event("proxy", "connect", "type" to proxy.type, "proxy" to "${proxy.host}:${proxy.port}", "target" to "$targetHost:$targetPort", "ms" to timer.ms())
            return socket
        } catch (e: Exception) {
            runCatching { socket.close() }
            WpLog.w("proxy", "connect failed type=${proxy.type} proxy=${proxy.host}:${proxy.port} target=$targetHost:$targetPort: ${e.message}")
            throw e
        }
    }

    private fun socks5(s: Socket, proxy: ProxyConfig, host: String, port: Int) {
        val out = s.getOutputStream()
        val input = s.getInputStream()
        out.write(byteArrayOf(5, 1, 0))   // VER=5，1 种方法：无认证
        out.flush()
        val ver = input.readOrEof()
        val method = input.readOrEof()
        if (ver != 5) throw ProxyException(tx(R.string.base_proxy_not_socks5, proxy.host, proxy.port))
        if (method != 0) throw ProxyException(tx(R.string.base_proxy_auth_required))

        val req = ByteArrayOutputStream()
        req.write(byteArrayOf(5, 1, 0))   // CONNECT
        val literal = ipLiteral(host)
        when {
            literal != null && literal.size == 4 -> {
                req.write(1)
                req.write(literal)
            }
            literal != null -> {
                req.write(4)
                req.write(literal)
            }
            else -> {
                val name = host.toByteArray(Charsets.US_ASCII)
                if (name.size > 255) throw ProxyException(tx(R.string.base_proxy_host_too_long))
                req.write(3)
                req.write(name.size)
                req.write(name)
            }
        }
        req.write(port ushr 8)
        req.write(port and 0xFF)
        out.write(req.toByteArray())
        out.flush()

        if (input.readOrEof() != 5) throw ProxyException(tx(R.string.base_proxy_not_socks5, proxy.host, proxy.port))
        val rep = input.readOrEof()
        input.readOrEof()   // RSV
        val skip = when (input.readOrEof()) {   // BND.ADDR：读掉不用
            1 -> 4
            4 -> 16
            3 -> input.readOrEof()
            else -> throw ProxyException(tx(R.string.base_proxy_not_socks5, proxy.host, proxy.port))
        }
        repeat(skip + 2) { input.readOrEof() }
        if (rep != 0) throw ProxyException(tx(R.string.base_proxy_socks_failed, host, port, socksReply(rep)))
    }

    private fun socksReply(rep: Int): String = when (rep) {
        1 -> tx(R.string.base_socks_general_failure)
        2 -> tx(R.string.base_socks_not_allowed)
        3 -> tx(R.string.base_socks_network_unreachable)
        4 -> tx(R.string.base_socks_host_unreachable)
        5 -> tx(R.string.base_socks_refused)
        6 -> tx(R.string.base_socks_ttl_expired)
        7 -> tx(R.string.base_socks_command_unsupported)
        8 -> tx(R.string.base_socks_address_unsupported)
        else -> tx(R.string.base_socks_unknown, rep)
    }

    private fun httpConnect(s: Socket, proxy: ProxyConfig, host: String, port: Int) {
        val authority = (if (':' in host) "[$host]" else host) + ":" + port
        s.getOutputStream().apply {
            write("CONNECT $authority HTTP/1.1\r\nHost: $authority\r\nProxy-Connection: keep-alive\r\n\r\n".toByteArray(Charsets.US_ASCII))
            flush()
        }
        // 一个字节一个字节读到空行为止：多读一个字节都会吃掉隧道里对端先发的数据（SSH/RFB 都是服务端先说话）
        val input = s.getInputStream()
        val head = ByteArrayOutputStream()
        var tail = 0
        while (tail != 0x0D0A0D0A) {
            val b = input.readOrEof()
            head.write(b)
            tail = (tail shl 8) or b
            if (head.size() > 16 * 1024) throw ProxyException(tx(R.string.base_proxy_not_http, proxy.host, proxy.port))
        }
        val status = head.toString("ISO-8859-1").lineSequence().first().trim()
        val parts = status.split(' ', limit = 3)
        if (parts.size < 2 || !parts[0].startsWith("HTTP/")) throw ProxyException(tx(R.string.base_proxy_not_http, proxy.host, proxy.port))
        when (parts[1]) {
            "200" -> return
            "407" -> throw ProxyException(tx(R.string.base_proxy_auth_required))
            else -> throw ProxyException(tx(R.string.base_proxy_http_failed, host, port, status.substringAfter(' ')))
        }
    }

    private fun InputStream.readOrEof(): Int = read().also { if (it < 0) throw EOFException() }

    /** IPv4 / IPv6 字面量 → 字节；主机名返回 null（不触发 DNS）。 */
    internal fun ipLiteral(host: String): ByteArray? {
        val h = host.trim('[', ']')
        val v4 = h.split('.')
        val isV4 = v4.size == 4 && v4.all { p -> p.isNotEmpty() && p.length <= 3 && p.all(Char::isDigit) && p.toInt() <= 255 }
        val isV6 = ':' in h && h.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
        return if (isV4 || isV6) runCatching { InetAddress.getByName(h).address }.getOrNull() else null
    }
}

/**
 * 给「只会连主机名:端口」的客户端（MINA 的 SSH、FreeRDP、我们的 RFB）用的本机转发：
 * 在 `127.0.0.1:随机端口` 上监听，每进来一条连接就经代理接通目标，然后两头对拷。只绑回环地址。
 *
 * [open] 时就先把第一条到目标的连接拨好——代理不通、目标被拒这类错误在这里直接抛出来（带原因），
 * 而不是等客户端连上回环端口后只看到一句「连接被对方关闭」。
 */
class ProxyForwarder private constructor(
    private val proxy: ProxyConfig,
    private val targetHost: String,
    private val targetPort: Int,
    private val dial: ProxyDial,
    private val server: ServerSocket,
    first: Socket,
) : Closeable {
    val localPort: Int get() = server.localPort

    /** 监听口还开着没有（[close] 之后为 false）。测试用：关掉后的端口号可能马上被别的进程复用，不能靠「再连一次」判断。 */
    internal val isListening: Boolean get() = !server.isClosed
    private val closed = AtomicBoolean()
    private val lock = Any()
    private var ready: Socket? = first
    private val sockets = HashSet<Socket>()

    private fun start() {
        Thread({
            while (!closed.get()) {
                val client = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                Thread({ serve(client) }, "proxy-pipe").apply { isDaemon = true }.start()
            }
        }, "proxy-accept").apply { isDaemon = true }.start()
    }

    private fun serve(client: Socket) {
        val upstream = try {
            synchronized(lock) { ready.also { ready = null } } ?: dial.dial(proxy, targetHost, targetPort, DIAL_TIMEOUT_MS)
        } catch (_: Exception) {
            runCatching { client.close() }
            return
        }
        synchronized(lock) {
            sockets += client
            sockets += upstream
        }
        if (closed.get()) {
            closePair(client, upstream)
            return
        }
        runCatching { client.tcpNoDelay = true }
        val up = Thread({ pump(client, upstream) }, "proxy-up").apply { isDaemon = true }
        up.start()
        pump(upstream, client)
        closePair(client, upstream)
        up.join(1000)
    }

    private fun pump(from: Socket, to: Socket) {
        val buf = ByteArray(16 * 1024)
        try {
            val input = from.getInputStream()
            val out = to.getOutputStream()
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                out.flush()
            }
        } catch (_: IOException) {
        } finally {
            // 一头读完就把两头都关掉：这里的协议都没有半关闭的用法
            closePair(from, to)
        }
    }

    private fun closePair(a: Socket, b: Socket) {
        runCatching { a.close() }
        runCatching { b.close() }
        synchronized(lock) {
            sockets -= a
            sockets -= b
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { server.close() }
        val all = synchronized(lock) { (sockets + listOfNotNull(ready)).also { sockets.clear(); ready = null } }
        all.forEach { s -> runCatching { s.close() } }
    }

    companion object {
        private const val DIAL_TIMEOUT_MS = 15_000

        /** [timeoutMs] 只管这里的第一次拨号；[dial] 是每次拨号的做法（默认真的去连代理）。 */
        fun open(
            proxy: ProxyConfig,
            targetHost: String,
            targetPort: Int,
            timeoutMs: Int = DIAL_TIMEOUT_MS,
            dial: ProxyDial = ProxyDial.DEFAULT,
        ): ProxyForwarder {
            val first = dial.dial(proxy, targetHost, targetPort, timeoutMs)
            val server = try {
                ServerSocket(0, 8, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
            } catch (e: IOException) {
                runCatching { first.close() }
                throw e
            }
            return ProxyForwarder(proxy, targetHost, targetPort, dial, server, first).also { it.start() }
        }
    }
}
