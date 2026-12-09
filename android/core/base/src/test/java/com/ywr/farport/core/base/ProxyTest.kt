package com.ywr.farport.core.base

import com.ywr.farport.testing.FakeProxy
import com.ywr.farport.testing.DeadPort
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID

/** 代理拨号与本机转发：全部在回环上跑，不碰外网。 */
class ProxyTest {
    private val toClose = ArrayList<Closeable>()

    @After
    fun tearDown() = toClose.forEach { runCatching { it.close() } }

    /** 「服务端先说话」的目标（像 SSH / RFB 那样）：连上就发一行问候，然后把收到的原样回显。 */
    private fun greetingEchoServer(greeting: String = "HELLO-1.0\n"): ServerSocket {
        val s = ServerSocket(0, 8, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        toClose += s
        Thread({
            while (true) {
                val c = try {
                    s.accept()
                } catch (_: Exception) {
                    break
                }
                Thread({
                    runCatching {
                        c.getOutputStream().apply { write(greeting.toByteArray()); flush() }
                        val buf = ByteArray(4096)
                        while (true) {
                            val n = c.getInputStream().read(buf)
                            if (n < 0) break
                            c.getOutputStream().apply { write(buf, 0, n); flush() }
                        }
                    }
                    runCatching { c.close() }
                }).apply { isDaemon = true }.start()
            }
        }).apply { isDaemon = true }.start()
        return s
    }

    private fun proxy(kind: FakeProxy.Kind, resolve: (String) -> String = { it }) = FakeProxy(kind, resolve).also { toClose += it }

    private fun Socket.readLine(): String {
        val sb = StringBuilder()
        while (true) {
            val b = getInputStream().read()
            if (b < 0 || b == '\n'.code) break
            sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun roundTrip(s: Socket) {
        s.soTimeout = 5000
        assertEquals("对端先发的问候不能被握手吃掉", "HELLO-1.0", s.readLine())
        s.getOutputStream().apply { write("ping-42\n".toByteArray()); flush() }
        assertEquals("ping-42", s.readLine())
    }

    @Test
    fun `SOCKS5：主机名原样交给代理解析，接通后透明传输`() {
        val target = greetingEchoServer()
        val p = proxy(FakeProxy.Kind.Socks5) { if (it == "devbox.internal.example") "127.0.0.1" else it }
        val cfg = ProxyConfig(ProxyType.Socks5, "127.0.0.1", p.port)

        ProxyDialer.connect(cfg, "devbox.internal.example", target.localPort).use(::roundTrip)

        val req = p.requests.single()
        assertEquals("devbox.internal.example", req.host)
        assertEquals(target.localPort, req.port)
        assertEquals("域名用 ATYP=3，本机不解析", 3, req.addressType)
    }

    @Test
    fun `SOCKS5：IPv4 和 IPv6 字面量各用自己的地址类型`() {
        val target = greetingEchoServer()
        val p = proxy(FakeProxy.Kind.Socks5) { "127.0.0.1" }
        val cfg = ProxyConfig(ProxyType.Socks5, "127.0.0.1", p.port, bypassLocal = false)
        ProxyDialer.connect(cfg, "127.0.0.1", target.localPort).use(::roundTrip)
        ProxyDialer.connect(cfg, "[::1]", target.localPort).use(::roundTrip)
        assertEquals(listOf(1, 4), p.requests.map { it.addressType })
        assertArrayEquals(byteArrayOf(127, 0, 0, 1), ProxyDialer.ipLiteral("127.0.0.1"))
        assertEquals(16, ProxyDialer.ipLiteral("::1")!!.size)
        assertNull("主机名不能触发 DNS", ProxyDialer.ipLiteral("example.com"))
        assertNull(ProxyDialer.ipLiteral("999.1.1.1"))
    }

    @Test
    fun `SOCKS5：代理回的错误码翻成人话`() {
        val p = proxy(FakeProxy.Kind.Socks5)
        val cfg = ProxyConfig(ProxyType.Socks5, "127.0.0.1", p.port)
        p.socksReply = 5
        val refused = expectProxyError { ProxyDialer.connect(cfg, "a.example", 22) }
        assertTrue(refused, refused.contains("a.example:22") && refused.contains("连接被拒绝"))
        p.socksReply = 4
        assertTrue(expectProxyError { ProxyDialer.connect(cfg, "a.example", 22) }.contains("主机不可达"))
        p.socksReply = 0x55
        assertTrue(expectProxyError { ProxyDialer.connect(cfg, "a.example", 22) }.contains("85"))
    }

    @Test
    fun `SOCKS5：代理要求认证时明确报不支持`() {
        val p = proxy(FakeProxy.Kind.Socks5)
        p.socksMethod = 0xFF
        val msg = expectProxyError { ProxyDialer.connect(ProxyConfig(ProxyType.Socks5, "127.0.0.1", p.port), "a.example", 22) }
        assertTrue(msg, msg.contains("认证"))
    }

    @Test
    fun `SOCKS5：对面根本不是 SOCKS 代理`() {
        val notSocks = greetingEchoServer("HTTP/1.1 400 Bad Request\r\n\r\n")
        val msg = expectProxyError { ProxyDialer.connect(ProxyConfig(ProxyType.Socks5, "127.0.0.1", notSocks.localPort), "a.example", 22) }
        assertTrue(msg, msg.contains("不是 SOCKS5 代理"))
    }

    @Test
    fun `HTTP CONNECT：接通后透明传输，不多读隧道里的数据`() {
        val target = greetingEchoServer()
        val p = proxy(FakeProxy.Kind.Http) { "127.0.0.1" }
        ProxyDialer.connect(ProxyConfig(ProxyType.Http, "127.0.0.1", p.port), "win.corp.example", target.localPort).use(::roundTrip)
        assertEquals("win.corp.example", p.requests.single().host)
        assertEquals(target.localPort, p.requests.single().port)
    }

    @Test
    fun `HTTP CONNECT：403 和 407 给出各自的原因`() {
        val p = proxy(FakeProxy.Kind.Http)
        val cfg = ProxyConfig(ProxyType.Http, "127.0.0.1", p.port)
        p.httpStatus = "403 Forbidden"
        val forbidden = expectProxyError { ProxyDialer.connect(cfg, "a.example", 3389) }
        assertTrue(forbidden, forbidden.contains("a.example:3389") && forbidden.contains("403 Forbidden"))
        p.httpStatus = "407 Proxy Authentication Required"
        assertTrue(expectProxyError { ProxyDialer.connect(cfg, "a.example", 3389) }.contains("认证"))
    }

    @Test
    fun `代理本身连不上`() {
        val dead = DeadPort().also { toClose += it }.port
        val msg = expectProxyError { ProxyDialer.connect(ProxyConfig(ProxyType.Socks5, "127.0.0.1", dead), "a.example", 22, timeoutMs = 2000) }
        assertTrue(msg, msg.contains("连不上代理 127.0.0.1:$dead"))
    }

    @Test
    fun `本机转发：只会连 host+port 的客户端经它走代理，可以连多次`() {
        val target = greetingEchoServer()
        val p = proxy(FakeProxy.Kind.Socks5) { "127.0.0.1" }
        val f = ProxyForwarder.open(ProxyConfig(ProxyType.Socks5, "127.0.0.1", p.port), "nas.example", target.localPort)
        toClose += f
        assertEquals("open 时就拨好第一条", 1, p.requests.size)

        Socket("127.0.0.1", f.localPort).use(::roundTrip)
        assertEquals("第一条连接用的是预先拨好的那条", 1, p.requests.size)
        Socket("127.0.0.1", f.localPort).use(::roundTrip)
        assertEquals(2, p.requests.size)
        assertTrue(p.requests.all { it.host == "nas.example" })
    }

    @Test
    fun `本机转发：目标不通时 open 直接抛出带原因的错误`() {
        val p = proxy(FakeProxy.Kind.Socks5)
        p.socksReply = 3
        val msg = expectProxyError { ProxyForwarder.open(ProxyConfig(ProxyType.Socks5, "127.0.0.1", p.port), "x.example", 5900) }
        assertTrue(msg, msg.contains("x.example:5900") && msg.contains("网络不可达"))
    }

    @Test
    fun `本机转发：关闭后端口不再接受连接，已有连接被断开`() {
        // 问候语独一无二：全量并行跑时 debug / release 两个测试进程同时在回环上开关端口，别的进程的问候语可能串过来
        val hello = "HELLO-" + UUID.randomUUID()
        val target = greetingEchoServer("$hello\n")
        val p = proxy(FakeProxy.Kind.Http) { "127.0.0.1" }
        val f = ProxyForwarder.open(ProxyConfig(ProxyType.Http, "127.0.0.1", p.port), "h.example", target.localPort)
        val port = f.localPort
        val s = Socket("127.0.0.1", port)
        s.soTimeout = 5000
        assertEquals(hello, s.readLine())
        s.getOutputStream().apply { write("ping-42\n".toByteArray()); flush() }
        assertEquals("ping-42", s.readLine())
        f.close()
        f.close()   // 幂等
        s.soTimeout = 3000
        assertEquals("已有连接读到 EOF", -1, runCatching { s.getInputStream().read() }.getOrDefault(-1))
        // 端口不再接受连接：直接看监听口。不能靠「再连这个端口会失败」——端口一释放就可能被并行跑的其它测试进程
        // （debug / release 两个进程在同时跑这条用例）拿去监听，全量并行跑时偶发红
        assertFalse("关闭后还在监听", f.isListening)
        // 再连一次：连不上最好；连上了（那是别人的端口）也绝不能读到我们目标的问候语
        runCatching { Socket("127.0.0.1", port) }.getOrNull()?.use { other ->
            other.soTimeout = 2000
            val line = runCatching { other.readLine() }.getOrNull()
            assertTrue("关闭后的端口还在转发到目标：$line", line != hello)
        }
    }

    @Test
    fun `路由：代理不适用时直连，适用时给回环上的转发端口`() {
        val target = greetingEchoServer()
        val p = proxy(FakeProxy.Kind.Socks5) { "127.0.0.1" }
        var cfg = ProxyConfig.NONE
        val route = NetRoute.viaProxy { cfg }

        route.open("far.example", 22).use { assertEquals("far.example" to 22, it.host to it.port) }

        cfg = ProxyConfig(ProxyType.Socks5, "127.0.0.1", p.port)
        route.open("192.168.1.20", target.localPort).use { assertEquals("局域网地址直连", "192.168.1.20", it.host) }
        assertTrue(p.requests.isEmpty())

        route.open("far.example", target.localPort).use { link ->
            assertEquals("127.0.0.1", link.host)
            Socket(link.host, link.port).use(::roundTrip)
        }
        assertEquals("far.example", p.requests.single().host)
    }

    @Test
    fun `哪些地址算本地`() {
        for (h in listOf("localhost", "127.0.0.1", "10.0.0.5", "172.16.3.4", "172.31.255.1", "192.168.1.1", "169.254.1.1", "100.100.1.2", "nas.local", "::1", "[::1]", "fe80::1", "fd12:3456::1")) {
            assertTrue(h, ProxyConfig.isLocalAddress(h))
        }
        for (h in listOf("8.8.8.8", "172.32.0.1", "172.15.0.1", "192.169.1.1", "example.com", "local.example.com", "2001:db8::1", "100.63.0.1", "100.128.0.1", "1.2.3", "")) {
            assertFalse(h, ProxyConfig.isLocalAddress(h))
        }
    }

    @Test
    fun `配置是否生效`() {
        assertFalse(ProxyConfig.NONE.enabled)
        assertFalse(ProxyConfig(ProxyType.Socks5, "", 1080).enabled)
        assertFalse(ProxyConfig(ProxyType.Socks5, "p.example", 0).enabled)
        assertFalse(ProxyConfig(ProxyType.Http, "p.example", 70000).enabled)
        val on = ProxyConfig(ProxyType.Http, "p.example", 8080)
        assertTrue(on.enabled)
        assertTrue(on.appliesTo("far.example"))
        assertFalse(on.appliesTo("192.168.0.9"))
        assertTrue(on.copy(bypassLocal = false).appliesTo("192.168.0.9"))
        assertFalse(ProxyConfig.NONE.appliesTo("far.example"))
    }

    private fun expectProxyError(block: () -> Closeable): String {
        try {
            block().close()
        } catch (e: ProxyException) {
            return e.message!!
        }
        fail("应当抛 ProxyException")
        throw AssertionError()
    }
}
