package com.ywr.farport.core.ssh

import com.ywr.farport.core.session.SessionState
import com.ywr.farport.core.session.ShellOutput
import com.ywr.farport.testing.DeadPort
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

class SshConnectionTest {
    @get:Rule val tmp = TemporaryFolder()

    private val servers = mutableListOf<TestSshServer>()
    private val closers = mutableListOf<() -> Unit>()

    @After fun tearDown() {
        closers.forEach { runCatching(it) }
        servers.forEach { it.close() }
    }

    private class CountingInteraction : SshInteraction {
        val asked = AtomicInteger()
        override fun confirmHostKey(request: HostKeyRequest): HostKeyDecision {
            asked.incrementAndGet()
            return HostKeyDecision.TrustAndSave
        }
    }

    private object Sink : ShellOutput {
        override fun onOutput(data: ByteArray, length: Int) {}
    }

    private fun connection(
        srv: TestSshServer,
        ui: SshInteraction = CountingInteraction(),
        auths: AtomicInteger = AtomicInteger(),
        password: String = "s3cret",
    ) = SshConnection(
        SshTarget("127.0.0.1", srv.port, "tester"),
        KnownHosts(tmp.newFile()),
        ui,
        authProvider = {
            auths.incrementAndGet()
            SshAuth.Password(password.toCharArray())
        },
    ).also { c -> closers += { c.close() } }

    private fun awaitState(s: SshShellSession, pred: (SessionState) -> Boolean) =
        runBlocking { withTimeout(10_000) { s.state.first(pred) } }

    private fun awaitTrue(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < end) {
            if (cond()) return
            Thread.sleep(10)
        }
        fail("超时：$what")
    }

    @Test fun leasesShareOneSessionAndCloseWithTheLastOne() {
        val srv = TestSshServer().also { servers += it }
        val ui = CountingInteraction()
        val auths = AtomicInteger()
        val c = connection(srv, ui, auths)

        val a = c.acquire()
        val b = c.acquire()
        assertSame(a.session, b.session)
        assertEquals("只连一次、只认证一次、只问一次指纹", 1, auths.get())
        assertEquals(1, ui.asked.get())
        assertEquals(1, srv.server.activeSessions.size)

        a.close()
        a.close() // 幂等
        assertTrue(c.isConnected)
        assertTrue(b.session.isOpen)

        b.close()
        assertFalse(c.isConnected)
        awaitTrue("服务端会话关闭") { srv.server.activeSessions.isEmpty() }
    }

    @Test fun reacquireAfterAllReleasedReconnects() {
        val srv = TestSshServer().also { servers += it }
        val auths = AtomicInteger()
        val c = connection(srv, auths = auths)
        val first = c.acquire().also { it.close() }.session
        val second = c.acquire()
        assertNotSame(first, second.session)
        assertEquals(2, auths.get())
        second.close()
    }

    @Test fun droppedConnectionIsReplacedOnNextAcquire() {
        val srv = TestSshServer().also { servers += it }
        val c = connection(srv)
        val stale = c.acquire()
        stale.session.close(true) // 模拟网络断开
        awaitTrue("旧会话关闭") { !stale.session.isOpen }

        val fresh = c.acquire()
        assertNotSame(stale.session, fresh.session)
        assertTrue(fresh.session.isOpen)
        stale.close() // 旧 Lease 归还不能影响新连接
        assertTrue(c.isConnected)
        fresh.close()
    }

    @Test fun shellAndSecondShellShareTheConnection() {
        val srv = TestSshServer().also { servers += it }
        val ui = CountingInteraction()
        val c = connection(srv, ui)
        val s1 = SshShellSession(c, pingInterval = Duration.ofMillis(200)).also { s -> closers += { s.close() } }
        val s2 = SshShellSession(c, pingInterval = Duration.ofMillis(200)).also { s -> closers += { s.close() } }
        s1.connect(80, 24, Sink)
        s2.connect(80, 24, Sink)
        awaitState(s1) { it == SessionState.Connected }
        awaitState(s2) { it == SessionState.Connected }
        assertEquals("两个终端共用一条连接", 1, srv.server.activeSessions.size)
        assertEquals(1, ui.asked.get())

        // 关掉一个终端，另一个不受影响；第三方（如 SFTP）拿到的还是同一条连接
        s1.close()
        val lease = c.acquire()
        assertEquals(1, srv.server.activeSessions.size)
        assertEquals(SessionState.Connected, s2.state.value)

        // 终端全关了，连接因为还有 Lease 而保持
        s2.close()
        assertTrue(lease.session.isOpen)
        lease.close()
        awaitTrue("连接随最后一个使用方关闭") { srv.server.activeSessions.isEmpty() }
    }

    @Test fun execRunsOnTheSharedConnection() {
        val srv = TestSshServer().also { servers += it }
        val c = connection(srv)
        val keep = c.acquire()
        val ok = c.exec("echo 'hi there'")
        assertTrue(ok.ok)
        assertEquals("echo 'hi there'", ok.stdoutText())
        val bad = c.exec("fail")
        assertEquals(3, bad.exitCode)
        assertFalse(bad.ok)
        assertEquals(1, srv.server.activeSessions.size)
        keep.close()
    }

    @Test fun failedAuthIsDescribed() {
        val srv = TestSshServer().also { servers += it }
        val c = connection(srv, password = "wrong")
        try {
            c.acquire()
            fail("应当认证失败")
        } catch (e: SshConnectException) {
            assertTrue(e.message, e.message!!.contains("认证失败"))
        }
        assertFalse(c.isConnected)
    }

    @Test fun closedConnectionRefusesAcquire() {
        val srv = TestSshServer().also { servers += it }
        val c = connection(srv)
        val lease = c.acquire()
        c.close()
        awaitTrue("会话关闭") { !lease.session.isOpen }
        try {
            c.acquire()
            fail("关闭后不应再连")
        } catch (e: SshConnectException) {
            assertEquals("连接已关闭", e.message)
        }
    }

    @Test fun shellQuoteEscapesSingleQuotes() {
        assertEquals("'a b'", SshConnection.shellQuote("a b"))
        assertEquals("'it'\\''s'", SshConnection.shellQuote("it's"))
        assertEquals("'\$(rm -rf /)'", SshConnection.shellQuote("\$(rm -rf /)"))
    }

    /** 本地端口转发：经 SSH 连到「内网」里的一个回显服务，隧道和终端共用一条连接。 */
    @Test fun tunnelForwardsToRemoteServiceAndSharesConnection() {
        val srv = TestSshServer().also { servers += it }
        val echo = java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())
        closers += { echo.close() }
        Thread {
            // 来一条服务一条、互不阻塞：回环端口谁都能连（开发机上有常驻进程会探测新出现的监听口），
            // 只 accept 一次的话，被别人抢先，隧道那条连接就永远等不到回显
            while (true) {
                val s = runCatching { echo.accept() }.getOrNull() ?: break
                Thread {
                    runCatching {
                        s.use {
                            val b = ByteArray(5)
                            var n = 0
                            while (n < 5) n += it.getInputStream().read(b, n, 5 - n).also { r -> if (r < 0) return@use }
                            it.getOutputStream().write(b.reversedArray())
                            it.getOutputStream().flush()
                        }
                    }
                }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
        val auths = AtomicInteger()
        val conn = connection(srv, auths = auths)
        val lease = conn.acquire()
        val tunnel = conn.openTunnel("127.0.0.1", echo.localPort)
        assertTrue(tunnel.localPort > 0)
        java.net.Socket(java.net.InetAddress.getLoopbackAddress(), tunnel.localPort).use { s ->
            s.getOutputStream().write("hello".toByteArray())
            s.getOutputStream().flush()
            val back = ByteArray(5)
            var n = 0
            while (n < 5) n += s.getInputStream().read(back, n, 5 - n)
            assertEquals("olleh", String(back))
        }
        assertEquals(1, auths.get()) // 隧道复用了已有连接
        tunnel.close()
        tunnel.close() // 幂等
        assertTrue(conn.isConnected) // 终端那份使用权还在
        lease.close()
        assertFalse(conn.isConnected)
    }

    @Test fun probeTcpReportsRemoteSideReachability() {
        val srv = TestSshServer().also { servers += it }
        val open = java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())
        closers += { open.close() }
        val closedPort = DeadPort().also { d -> closers += { d.close() } }.port
        val auths = AtomicInteger()
        val conn = connection(srv, auths = auths)
        // 没有别人用这条连接时：每次探测临时连一下、用完就断
        assertTrue(conn.probeTcp("127.0.0.1", open.localPort))
        assertFalse(conn.probeTcp("127.0.0.1", closedPort))
        assertFalse(conn.isConnected)
        // 终端 / 隧道开着时：复用同一条连接，失败的探测也不会把连接弄断
        val lease = conn.acquire()
        val before = auths.get()
        assertFalse(conn.probeTcp("127.0.0.1", closedPort))
        assertTrue(conn.probeTcp("127.0.0.1", open.localPort))
        assertEquals(before, auths.get())
        assertTrue(conn.isConnected)
        lease.close()
    }
}
