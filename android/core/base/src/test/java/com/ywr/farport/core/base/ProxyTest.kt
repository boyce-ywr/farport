package com.ywr.farport.core.base

import com.ywr.farport.testing.FakeProxy
import com.ywr.farport.testing.DeadPort
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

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

    /**
     * 记账的 [ProxyDial]：每次拨号记下「拨给谁、在哪个线程上拨的、拨出来的 Socket 的本地端口」，活交给 [delegate]。
     *
     * 转发器拨了几次要在这里数，不要去数代理 / 目标的监听口上来了几条连接。但注意**总数**仍然不由测试决定：
     * 转发器自己的监听口也在回环上，谁都能连（开发机上有常驻进程会对新出现的回环监听口发一个 `GET /`），每进来一条
     * 它都照规矩拨一次。只由我们自己决定的是 [byCaller]：调 `open` 的线程亲手拨的次数——别人连进来引发的拨号都在
     * 转发器自己的线程上。
     */
    private class RecordingDial(private val delegate: ProxyDial = ProxyDial.DEFAULT) : ProxyDial {
        class Call(val host: String, val port: Int, val thread: Thread, val localPort: Int)

        val calls = CopyOnWriteArrayList<Call>()
        val byCaller: Int get() = calls.count { it.thread === Thread.currentThread() }

        override fun dial(proxy: ProxyConfig, targetHost: String, targetPort: Int, timeoutMs: Int): Socket =
            delegate.dial(proxy, targetHost, targetPort, timeoutMs).also { calls += Call(targetHost, targetPort, Thread.currentThread(), it.localPort) }
    }

    /**
     * 给「不经代理、[ProxyDial] 直接连过来」的用例当目标：问候语里带上对端端口（= 那次拨号的 Socket 的本地端口），
     * 客户端读到问候就知道自己被接到了哪一次拨号上；之后原样回显。[touched] 是有过动静（收到字节或被对端关掉）的上游。
     */
    private inner class TaggedTarget {
        private val server = ServerSocket(0, 16, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).also { toClose += it }
        val touched: MutableSet<Int> = ConcurrentHashMap.newKeySet()

        /** 直接连到这个目标的拨号：代理配置和目标地址只是被原样带过来，不会真的去连。 */
        val dial = ProxyDial { _, _, _, _ -> Socket(server.inetAddress, server.localPort) }

        init {
            Thread({
                while (true) {
                    val c = try {
                        server.accept()
                    } catch (_: Exception) {
                        break
                    }
                    Thread({
                        runCatching {
                            c.getOutputStream().apply { write("UP-${c.port}\n".toByteArray()); flush() }
                            val buf = ByteArray(4096)
                            while (true) {
                                val n = runCatching { c.getInputStream().read(buf) }.getOrDefault(-1)
                                touched += c.port
                                if (n < 0) break
                                c.getOutputStream().apply { write(buf, 0, n); flush() }
                            }
                        }
                        runCatching { c.close() }
                    }).apply { isDaemon = true }.start()
                }
            }).apply { isDaemon = true }.start()
        }
    }

    /** 连上转发口做一次往返，返回这条连接被接到了第几次拨号上（从 0 数）。 */
    private fun upstreamIndex(f: ProxyForwarder, dial: RecordingDial): Int = Socket("127.0.0.1", f.localPort).use { s ->
        s.soTimeout = 5000
        val tag = s.readLine()
        assertTrue("没读到目标的问候：$tag", tag.startsWith("UP-"))
        s.getOutputStream().apply { write("ping-42\n".toByteArray()); flush() }
        assertEquals("ping-42", s.readLine())
        // 取最后一次：内核可能把已经关掉的上游的本地端口再分给后面的拨号，还开着的那条一定是最近的
        dial.calls.indexOfLast { it.localPort == tag.removePrefix("UP-").toInt() }.also { assertTrue("问候来自一条不是转发器拨出去的连接：$tag", it >= 0) }
    }

    private fun awaitTrue(what: String, timeoutMs: Long = 5000, cond: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (!cond()) {
            if (System.nanoTime() > deadline) fail(what)
            Thread.sleep(5)
        }
    }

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
        val dial = RecordingDial()
        val f = ProxyForwarder.open(ProxyConfig(ProxyType.Socks5, "127.0.0.1", p.port), "nas.example", target.localPort, dial = dial)
        toClose += f
        assertEquals("open 时就在调用方的线程上拨好第一条（拨不通才能当场抛给调用方）", 1, dial.byCaller)

        Socket("127.0.0.1", f.localPort).use(::roundTrip)
        Socket("127.0.0.1", f.localPort).use(::roundTrip)
        assertEquals("之后的拨号都在转发器自己的线程上", 1, dial.byCaller)
        // 两条连接、预拨的那条最多喂一条：至少还得再拨一次。不写「恰好 2 次」——转发口谁都能连，见 RecordingDial
        assertTrue("拨了 ${dial.calls.size} 次", dial.calls.size >= 2)
        assertEquals("每次拨的都是同一个目标", listOf("nas.example" to target.localPort), dial.calls.map { it.host to it.port }.distinct())
        assertEquals("代理收到的也都是它", listOf("nas.example"), p.requests.map { it.host }.distinct())
    }

    @Test
    fun `本机转发：预先拨好的那条不闲置，之后每条连接各占一条上游`() {
        val target = TaggedTarget()
        val dial = RecordingDial(target.dial)
        val f = ProxyForwarder.open(ProxyConfig(ProxyType.Socks5, "proxy.invalid", 1080), "nas.example", 22, dial = dial)
        toClose += f
        assertEquals(1, dial.byCaller)

        val first = upstreamIndex(f, dial)
        val second = upstreamIndex(f, dial)
        assertNotEquals("两条连接不能共用一条上游", first, second)
        // 预拨的那条（第 0 次拨号）给最先进来的连接：通常就是我们的第一条；要是别的进程抢先连了转发口，
        // 那就是它用掉的、我们拿到后面新拨的。无论哪种，第 0 条上都得有动静——没有就是白拨了一条、还一直占着
        awaitTrue("open 时预拨的那条一直没人用（我们的两条连接分别落在第 $first、$second 次拨号上）") { dial.calls[0].localPort in target.touched }
    }

    @Test
    fun `本机转发：后面某次拨不通只断开那一条连接，转发器还能用`() {
        val target = TaggedTarget()
        val broken = AtomicBoolean()
        val dial = RecordingDial { proxy, host, port, timeoutMs ->
            if (broken.get()) throw ProxyException("拨不通 $host:$port") else target.dial.dial(proxy, host, port, timeoutMs)
        }
        val f = ProxyForwarder.open(ProxyConfig(ProxyType.Http, "proxy.invalid", 8080), "nas.example", 22, dial = dial)
        toClose += f

        broken.set(true)
        // 预拨的那条最多喂一条连接，其余的都得新拨、都拨不通：两条里至少有一条没等到问候就被关掉
        val greetings = List(2) {
            Socket("127.0.0.1", f.localPort).use { s ->
                s.soTimeout = 5000
                runCatching { s.readLine() }.getOrDefault("")
            }
        }
        assertTrue("拨不通的那条连接应当被直接关掉：$greetings", greetings.any { it.isEmpty() })

        broken.set(false)
        upstreamIndex(f, dial)   // 之前的失败没有把监听口带走
        assertTrue(f.isListening)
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
        val dial = RecordingDial()
        val route = NetRoute.viaProxy(dial) { cfg }

        route.open("far.example", 22).use { assertEquals("far.example" to 22, it.host to it.port) }

        cfg = ProxyConfig(ProxyType.Socks5, "127.0.0.1", p.port)
        route.open("192.168.1.20", target.localPort).use { assertEquals("局域网地址直连", "192.168.1.20", it.host) }
        assertTrue("直连的两次都没有拨代理", dial.calls.isEmpty() && p.requests.isEmpty())

        route.open("far.example", target.localPort).use { link ->
            assertEquals("127.0.0.1", link.host)
            assertEquals("开链路时就经代理拨好了", 1, dial.byCaller)
            Socket(link.host, link.port).use(::roundTrip)
        }
        // 不写「恰好一条」：转发口谁都能连，每进来一条转发器都会再拨一次（见 RecordingDial）
        assertEquals(listOf("far.example" to target.localPort), dial.calls.map { it.host to it.port }.distinct())
        assertEquals(listOf("far.example"), p.requests.map { it.host }.distinct())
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
