package com.ywr.waypoint.testing

import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 离线测试用的假代理（回环上监听）：SOCKS5（无认证）或 HTTP CONNECT。
 * 记录每次请求的目标（原样的主机名 / 地址），再真的连过去并对拷，所以可以端到端地测「经代理连 SSH」。
 *
 * - [resolve]：把请求里的主机名映射到真实地址（测试里用假域名，证明主机名是交给代理解析的）
 * - [socksReply] / [httpStatus]：非 0 / 非 200 时不去连目标，直接回这个错误
 */
class FakeProxy(
    private val kind: Kind,
    private val resolve: (String) -> String = { it },
    var socksReply: Int = 0,
    var socksMethod: Int = 0,
    var httpStatus: String = "200 Connection established",
) : Closeable {
    enum class Kind { Socks5, Http }

    class Request(val host: String, val port: Int, val addressType: Int)

    private val server = ServerSocket(0, 16, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    val port: Int get() = server.localPort
    val requests = CopyOnWriteArrayList<Request>()

    init {
        Thread({
            while (true) {
                val c = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                Thread({ runCatching { serve(c) }; runCatching { c.close() } }, "fake-proxy").apply { isDaemon = true }.start()
            }
        }, "fake-proxy-accept").apply { isDaemon = true }.start()
    }

    private fun serve(c: Socket) {
        val input = c.getInputStream()
        val out = c.getOutputStream()
        val (host, port) = if (kind == Kind.Socks5) {
            check(input.read() == 5)
            repeat(input.read()) { input.read() }
            out.write(byteArrayOf(5, socksMethod.toByte()))
            out.flush()
            if (socksMethod != 0) return
            check(input.read() == 5 && input.read() == 1)
            input.read()
            val atyp = input.read()
            val host = when (atyp) {
                1 -> InetAddress.getByAddress(input.readN(4)).hostAddress!!
                4 -> InetAddress.getByAddress(input.readN(16)).hostAddress!!
                3 -> String(input.readN(input.read()), Charsets.US_ASCII)
                else -> error("atyp $atyp")
            }
            val port = (input.read() shl 8) or input.read()
            requests += Request(host, port, atyp)
            if (socksReply != 0) {
                out.write(byteArrayOf(5, socksReply.toByte(), 0, 1, 0, 0, 0, 0, 0, 0))
                out.flush()
                return
            }
            host to port
        } else {
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) head.append(input.read().also { check(it >= 0) }.toChar())
            val authority = head.lineSequence().first().split(' ')[1]
            val host = authority.substringBeforeLast(':').trim('[', ']')
            val port = authority.substringAfterLast(':').toInt()
            requests += Request(host, port, 0)
            if (!httpStatus.startsWith("200")) {
                out.write("HTTP/1.1 $httpStatus\r\nContent-Length: 0\r\n\r\n".toByteArray())
                out.flush()
                return
            }
            host to port
        }
        val target = Socket()
        try {
            target.connect(InetSocketAddress(resolve(host), port), 5000)
        } catch (e: Exception) {
            if (kind == Kind.Socks5) out.write(byteArrayOf(5, 5, 0, 1, 0, 0, 0, 0, 0, 0)) else out.write("HTTP/1.1 502 Bad Gateway\r\n\r\n".toByteArray())
            out.flush()
            return
        }
        if (kind == Kind.Socks5) out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0)) else out.write("HTTP/1.1 $httpStatus\r\nX-Fake: 1\r\n\r\n".toByteArray())
        out.flush()
        val t = Thread({ pipe(input, target) }, "fake-proxy-up").apply { isDaemon = true }
        t.start()
        pipe(target.getInputStream(), c)
        runCatching { target.close() }
    }

    private fun pipe(from: InputStream, to: Socket) {
        val buf = ByteArray(8192)
        try {
            val out = to.getOutputStream()
            while (true) {
                val n = from.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                out.flush()
            }
        } catch (_: Exception) {
        } finally {
            runCatching { to.close() }
        }
    }

    private fun InputStream.readN(n: Int): ByteArray = ByteArray(n).also { b ->
        var off = 0
        while (off < n) off += read(b, off, n - off).also { check(it > 0) }
    }

    override fun close() {
        runCatching { server.close() }
    }
}
