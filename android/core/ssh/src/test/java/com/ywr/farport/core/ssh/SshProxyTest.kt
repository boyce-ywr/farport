package com.ywr.farport.core.ssh

import com.ywr.farport.core.base.NetRoute
import com.ywr.farport.testing.DeadPort
import com.ywr.farport.core.base.ProxyConfig
import com.ywr.farport.core.base.ProxyType
import com.ywr.farport.testing.FakeProxy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** SSH 经设置页的代理（SOCKS5 / HTTP CONNECT）连接：假代理 + 内嵌 MINA 服务端，全在回环上。 */
class SshProxyTest {
    @get:Rule val tmp = TemporaryFolder()

    private val closers = mutableListOf<() -> Unit>()

    /** [SshConnection] 自己开了几条链路（= 经代理拨了几次）。 */
    private val links = AtomicInteger()

    @After fun tearDown() = closers.forEach { runCatching(it) }

    private val trustAll = object : SshInteraction {
        override fun confirmHostKey(request: HostKeyRequest) = HostKeyDecision.TrustAndSave
    }

    private fun connect(kind: FakeProxy.Kind, type: ProxyType): Triple<SshConnection, FakeProxy, File> {
        val srv = TestSshServer().also { s -> closers += { s.close() } }
        // 目标用一个解析不了的假域名：只有代理知道它在哪，证明 DNS 也交给了代理
        val proxy = FakeProxy(kind, resolve = { if (it == "bastion.corp.invalid") "127.0.0.1" else it }).also { p -> closers += { p.close() } }
        val known = tmp.newFile()
        val viaProxy = NetRoute.viaProxy { ProxyConfig(type, "127.0.0.1", proxy.port) }
        val conn = SshConnection(
            SshTarget("bastion.corp.invalid", srv.port, "tester"),
            KnownHosts(known),
            trustAll,
            authProvider = { SshAuth.Password("s3cret".toCharArray()) },
            route = { host, port -> links.incrementAndGet(); viaProxy.open(host, port) },
        ).also { c -> closers += { c.close() } }
        return Triple(conn, proxy, known)
    }

    /**
     * 代理收到的请求（至少一条）指向的全是 [host]。
     *
     * 故意不断言「恰好 N 条」：经代理时 [SshConnection] 连的是本机回环上的转发端口，那个端口谁都能连——
     * 开发机上就有常驻进程会对新出现的回环监听口发一个 `GET /`——每进来一条，转发器都照规矩再向代理拨一次，
     * 所以代理收到几条不由我们决定。我们自己拨了几次看 [links]。
     */
    private fun assertAllRequestsFor(host: String, proxy: FakeProxy) =
        assertEquals(listOf(host), proxy.requests.map { it.host }.distinct())

    @Test fun `经 SOCKS5 代理连上、认证、跑命令`() {
        val (conn, proxy, known) = connect(FakeProxy.Kind.Socks5, ProxyType.Socks5)
        val r = conn.exec("echo via-socks")
        assertTrue(r.ok)
        assertEquals("echo via-socks", r.stdoutText().trim())
        assertAllRequestsFor("bastion.corp.invalid", proxy)
        // 主机指纹按真正的目标记，而不是本机转发端口
        val line = known.readText()
        assertTrue(line, line.contains("bastion.corp.invalid") && !line.contains("127.0.0.1"))
    }

    @Test fun `经 HTTP 代理连上、认证、跑命令`() {
        val (conn, proxy, _) = connect(FakeProxy.Kind.Http, ProxyType.Http)
        assertEquals("echo via-http", conn.exec("echo via-http").stdoutText().trim())
        assertAllRequestsFor("bastion.corp.invalid", proxy)
    }

    @Test fun `断开后重连会重新经代理拨一次`() {
        val (conn, proxy, _) = connect(FakeProxy.Kind.Socks5, ProxyType.Socks5)
        conn.exec("echo 1")
        conn.exec("echo 2")
        assertEquals("exec 之间连接已归还并关闭，各开一条链路", 2, links.get())
        assertTrue("每条链路都是经代理拨出去的", proxy.requests.size >= 2)
        assertAllRequestsFor("bastion.corp.invalid", proxy)
    }

    @Test fun `代理拒绝时给出代理那一段的原因`() {
        val (conn, proxy, _) = connect(FakeProxy.Kind.Socks5, ProxyType.Socks5)
        proxy.socksReply = 5
        try {
            conn.exec("echo x")
            fail("应当连接失败")
        } catch (e: SshConnectException) {
            assertTrue(e.message, e.message!!.contains("SOCKS5") && e.message!!.contains("bastion.corp.invalid"))
        }
    }

    @Test fun `代理本身连不上时说的是代理，不是目标主机`() {
        val srv = TestSshServer().also { s -> closers += { s.close() } }
        val dead = DeadPort().also { d -> closers += { d.close() } }.port
        val conn = SshConnection(
            SshTarget("bastion.corp.invalid", srv.port, "tester"), KnownHosts(tmp.newFile()), trustAll,
            authProvider = { SshAuth.Password("s3cret".toCharArray()) },
            route = NetRoute.viaProxy { ProxyConfig(ProxyType.Http, "127.0.0.1", dead) },
        ).also { c -> closers += { c.close() } }
        try {
            conn.exec("echo x")
            fail("应当连接失败")
        } catch (e: SshConnectException) {
            assertTrue(e.message, e.message!!.contains("连不上代理 127.0.0.1:$dead"))
        }
    }
}
