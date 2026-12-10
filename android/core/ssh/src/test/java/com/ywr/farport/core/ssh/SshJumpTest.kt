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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 跳板机（ProxyJump）：本机起几台 MINA 靶机串成 `本机 → A → B → 目标`，验证所有通道都经跳板、
 * 每一跳各自确认并记录主机指纹、失败归到正确的那一跳。
 */
class SshJumpTest {
    @get:Rule val tmp = TemporaryFolder()

    private val servers = mutableListOf<TestSshServer>()
    private val closers = mutableListOf<() -> Unit>()
    private lateinit var knownHostsFile: File
    private lateinit var knownHosts: KnownHosts

    @After fun tearDown() {
        closers.asReversed().forEach { runCatching(it) }
        servers.forEach { runCatching { it.close() } }
    }

    /** 记下每一次指纹确认（按顺序），可指定在哪一跳拒绝。 */
    private class RecordingInteraction(private val rejectPort: Int? = null) : SshInteraction {
        val requests = CopyOnWriteArrayList<HostKeyRequest>()
        override fun confirmHostKey(request: HostKeyRequest): HostKeyDecision {
            requests += request
            return if (request.target.port == rejectPort) HostKeyDecision.Reject else HostKeyDecision.TrustAndSave
        }
    }

    private object Sink : ShellOutput {
        override fun onOutput(data: ByteArray, length: Int) {}
    }

    private fun server() = TestSshServer().also { servers += it }

    private fun hop(
        srv: TestSshServer,
        label: String,
        ui: SshInteraction,
        jump: SshConnection? = null,
        password: String = "s3cret",
        port: Int = srv.port,
    ): SshConnection {
        if (!::knownHosts.isInitialized) {
            knownHostsFile = tmp.newFile("known_hosts")
            knownHosts = KnownHosts(knownHostsFile)
        }
        return SshConnection(
            SshTarget("127.0.0.1", port, "tester"), knownHosts, ui,
            authProvider = { SshAuth.Password(password.toCharArray()) },
            jump = jump, label = label,
        ).also { c -> closers += { c.close() } }
    }

    private fun awaitTrue(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < end) {
            if (cond()) return
            Thread.sleep(10)
        }
        fail("超时：$what")
    }

    private fun expectConnectFailure(block: () -> Unit): SshConnectException {
        try {
            block()
        } catch (e: SshConnectException) {
            return e
        }
        fail("应当连接失败")
        throw AssertionError()
    }

    /** 回环上一个没人听的端口；占着不放直到用例结束，见 [DeadPort]。 */
    private fun deadPort(): Int = DeadPort().also { d -> closers += { d.close() } }.port

    /** 本机起一个「内网服务」：读 5 个字节、倒序写回。 */
    private fun echoService(): ServerSocket {
        val ss = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        closers += { ss.close() }
        Thread {
            while (!ss.isClosed) {
                val s = runCatching { ss.accept() }.getOrNull() ?: break
                s.use {
                    val b = ByteArray(5)
                    var n = 0
                    while (n < 5) n += it.getInputStream().read(b, n, 5 - n).also { r -> if (r < 0) return@use }
                    it.getOutputStream().write(b.reversedArray())
                    it.getOutputStream().flush()
                }
            }
        }.apply { isDaemon = true }.start()
        return ss
    }

    private fun roundTrip(port: Int): String = Socket(InetAddress.getLoopbackAddress(), port).use { s ->
        s.getOutputStream().write("hello".toByteArray())
        s.getOutputStream().flush()
        val back = ByteArray(5)
        var n = 0
        while (n < 5) n += s.getInputStream().read(back, n, 5 - n)
        String(back)
    }

    @Test fun everyChannelGoesThroughTwoJumps() {
        val a = server()
        val b = server()
        val t = server()
        val ui = RecordingInteraction()
        val ca = hop(a, "A", ui)
        val cb = hop(b, "B", ui, jump = ca)
        val ct = hop(t, "T", ui, jump = cb)
        assertEquals(listOf("A", "B"), ct.jumps.map { it.label })

        // 终端
        val shell = SshShellSession(ct, pingInterval = Duration.ofMillis(200)).also { s -> closers += { s.close() } }
        shell.connect(80, 24, Sink)
        runBlocking { withTimeout(15_000) { shell.state.first { it == SessionState.Connected } } }
        // 每一跳各一条会话（建链时用来试探的 direct-tcpip 连接会在服务端稍后才收掉，所以等一下）
        awaitTrue("每一跳各一条会话") {
            a.server.activeSessions.size == 1 && b.server.activeSessions.size == 1 && t.server.activeSessions.size == 1
        }

        // 辅助命令（SFTP 走同一个 acquire，见 :core:files 的 SftpJumpTest）
        assertEquals("printf ok", ct.exec("printf ok").stdoutText())

        // 端口转发（VNC / RDP 用）：从目标那一侧连到「内网服务」
        val echo = echoService()
        ct.openTunnel("127.0.0.1", echo.localPort).use { tunnel -> assertEquals("olleh", roundTrip(tunnel.localPort)) }

        // 远程开机的端口探测
        val closedPort = deadPort()
        assertTrue(ct.probeTcp("127.0.0.1", echo.localPort))
        assertFalse(ct.probeTcp("127.0.0.1", closedPort))

        // 整条链只连了一次：每一跳一条会话、每一跳只问一次指纹
        awaitTrue("仍是每一跳一条会话") {
            a.server.activeSessions.size == 1 && b.server.activeSessions.size == 1 && t.server.activeSessions.size == 1
        }
        assertEquals(3, ui.requests.size)

        // 最后一个使用方离开：整条链从里到外都断掉
        shell.close()
        awaitTrue("整条链关闭") {
            a.server.activeSessions.isEmpty() && b.server.activeSessions.isEmpty() && t.server.activeSessions.isEmpty()
        }
        assertFalse(ca.isConnected)
    }

    @Test fun hostKeysAreConfirmedAndRecordedPerHop() {
        val a = server()
        val b = server()
        val t = server()
        val ui = RecordingInteraction()
        val ct = hop(t, "T", ui, jump = hop(b, "B", ui, jump = hop(a, "A", ui)))

        ct.acquire().close()
        // 从本机这一侧逐跳确认：A、B、目标；每次都告诉用户这一跳经由谁
        assertEquals(listOf(a.port, b.port, t.port), ui.requests.map { it.target.port })
        assertEquals(listOf(emptyList(), listOf("A"), listOf("A", "B")), ui.requests.map { it.via })
        assertTrue(ui.requests.all { it.previousFingerprint == null })

        // known_hosts 里每一跳各一条，按各自的真实地址记（不是本机回环上的转发端口）
        val names = KnownHosts(knownHostsFile).entries().map { it.hostName }.toSet()
        assertEquals(setOf("[127.0.0.1]:${a.port}", "[127.0.0.1]:${b.port}", "[127.0.0.1]:${t.port}"), names)

        // 再连：全部已信任，不再问
        ct.acquire().close()
        assertEquals(3, ui.requests.size)
    }

    @Test fun changedKeyOnTheJumpHostIsFlaggedOnThatHop() {
        val a = server()
        val t = server()
        val ui = RecordingInteraction()
        // 预先给 A 的地址记一个别的指纹：像是 A 被换了机器 / 中间人
        val ca = hop(a, "A", ui)
        knownHosts.save(ca.target, org.apache.sshd.common.config.keys.KeyUtils.generateKeyPair("ssh-ed25519", 256).public)
        hop(t, "T", ui, jump = ca).acquire().close()
        assertEquals(a.port, ui.requests[0].target.port)
        assertTrue("A 那一跳应提示指纹变化", ui.requests[0].previousFingerprint != null)
        assertNull(ui.requests[1].previousFingerprint)
    }

    @Test fun failuresAreAttributedToTheRightHop() {
        val a = server()
        val b = server()
        val t = server()

        // 1) 第一台跳板认证失败
        run {
            val ui = RecordingInteraction()
            val ct = hop(t, "T", ui, jump = hop(b, "B", ui, jump = hop(a, "A", ui, password = "wrong")))
            val e = expectConnectFailure { ct.acquire() }
            assertEquals("A", e.hop)
            assertTrue(e.message, e.message!!.contains("跳板 A") && e.message!!.contains("认证失败"))
        }
        // 2) 第二台跳板的指纹被拒绝
        run {
            val ui = RecordingInteraction(rejectPort = b.port)
            val ct = hop(t, "T", ui, jump = hop(b, "B", ui, jump = hop(a, "A", ui)))
            val e = expectConnectFailure { ct.acquire() }
            assertEquals("B", e.hop)
            assertTrue(e.message, e.message!!.contains("跳板 B") && e.message!!.contains("指纹"))
        }
        // 3) 最后一台跳板够不着目标（目标端口没人听）
        run {
            val dead = deadPort()
            val ui = RecordingInteraction()
            val ct = hop(t, "T", ui, jump = hop(b, "B", ui, jump = hop(a, "A", ui)), port = dead)
            val e = expectConnectFailure { ct.acquire() }
            assertEquals("B", e.hop)
            assertTrue(e.message, e.message!!.contains("跳板 B 连不到 127.0.0.1:$dead"))
        }
        // 4) 跳板都好，目标自己认证失败：不归咎于跳板
        run {
            val ui = RecordingInteraction()
            val ct = hop(t, "T", ui, jump = hop(a, "A", ui), password = "wrong")
            val e = expectConnectFailure { ct.acquire() }
            assertNull(e.hop)
            assertTrue(e.message, e.message!!.contains("认证失败") && !e.message!!.contains("跳板"))
        }
        // 5) 第一台跳板连不上（端口没人听）
        run {
            val dead = deadPort()
            val ui = RecordingInteraction()
            val ct = hop(t, "T", ui, jump = hop(a, "A", ui, port = dead))
            val e = expectConnectFailure { ct.acquire() }
            assertEquals("A", e.hop)
            assertTrue(e.message, e.message!!.contains("跳板 A") && e.message!!.contains("连接被拒绝"))
        }
        // 失败之后什么都不留着
        awaitTrue("失败的链路全部拆掉") { servers.all { it.server.activeSessions.isEmpty() } }
    }

    @Test fun droppedJumpHostIsNamedInTheDisconnectReason() {
        val a = server()
        val t = server()
        val ui = RecordingInteraction()
        val ca = hop(a, "A", ui)
        val ct = hop(t, "T", ui, jump = ca)
        val shell = SshShellSession(ct, pingInterval = Duration.ofMillis(200)).also { s -> closers += { s.close() } }
        shell.connect(80, 24, Sink)
        runBlocking { withTimeout(15_000) { shell.state.first { it == SessionState.Connected } } }

        // 跳板那边断网
        a.server.activeSessions.forEach { it.close(true) }
        val st = runBlocking { withTimeout(15_000) { shell.state.first { it is SessionState.Disconnected } } }
        assertEquals("跳板 A 断开", (st as SessionState.Disconnected).reason)

        // 跳板恢复后重连能通（重新经 A 建链）
        shell.connect(80, 24, Sink)
        runBlocking { withTimeout(15_000) { shell.state.first { it == SessionState.Connected } } }
        assertNull(ct.disconnectReason())
    }

    @Test fun atMostThreeJumpsPerChain() {
        val ui = RecordingInteraction()
        val target = SshTarget("127.0.0.1", 1, "x")
        fun conn(jump: SshConnection?) = SshConnection(target, KnownHosts(tmp.newFile()), ui, { SshAuth.Password(CharArray(0)) }, jump = jump)
        val three = conn(conn(conn(conn(null))))
        assertEquals(3, three.jumps.size)
        try {
            conn(three)
            fail("第 4 台跳板应被拒绝")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message, e.message!!.contains("3"))
        }
    }
}
