package com.ywr.farport.core.ssh

import com.ywr.farport.core.session.SessionState
import com.ywr.farport.core.session.ShellOutput
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

class SshShellSessionTest {
    @get:Rule val tmp = TemporaryFolder()

    private val servers = mutableListOf<TestSshServer>()
    private val sessions = mutableListOf<SshShellSession>()

    @After fun tearDown() {
        sessions.forEach { it.close() }
        servers.forEach { it.close() }
    }

    private class RecordingInteraction(var decision: HostKeyDecision = HostKeyDecision.TrustAndSave) : SshInteraction {
        val requests = CopyOnWriteArrayList<HostKeyRequest>()
        override fun confirmHostKey(request: HostKeyRequest): HostKeyDecision {
            requests += request
            return decision
        }
    }

    private class Collector : ShellOutput {
        private val buf = ByteArrayOutputStream()
        override fun onOutput(data: ByteArray, length: Int) { synchronized(buf) { buf.write(data, 0, length) } }
        fun text() = synchronized(buf) { buf.toString(Charsets.UTF_8) }
        fun awaitContains(s: String, timeoutMs: Long = 5000) {
            val end = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < end) {
                if (text().contains(s)) return
                Thread.sleep(10)
            }
            throw AssertionError("超时等待输出包含 \"$s\"，实际：${text()}")
        }
    }

    private fun server(vararg args: Any?): TestSshServer = TestSshServer().also { servers += it }

    private fun session(
        port: Int,
        knownHosts: KnownHosts,
        interaction: SshInteraction,
        auth: () -> SshAuth = { SshAuth.Password("s3cret".toCharArray()) },
    ) = SshShellSession(
        SshTarget("127.0.0.1", port, "tester"), knownHosts, interaction, auth,
        pingInterval = Duration.ofMillis(200),
    ).also { sessions += it }

    private fun awaitState(s: SshShellSession, timeoutMs: Long = 10_000, pred: (SessionState) -> Boolean): SessionState =
        runBlocking { withTimeout(timeoutMs) { s.state.first(pred) } }

    @Test fun passwordLoginEchoAndHostKeyRecorded() {
        val srv = server()
        val kh = KnownHosts(tmp.newFile("known_hosts"))
        val ui = RecordingInteraction()
        val s = session(srv.port, kh, ui)
        val out = Collector()
        s.connect(100, 30, out)
        awaitState(s) { it == SessionState.Connected }

        // 首次连接：问过一次、并且记下了
        assertEquals(1, ui.requests.size)
        assertNull(ui.requests[0].previousFingerprint)
        assertTrue(ui.requests[0].fingerprint.startsWith("SHA256:"))
        assertEquals("[127.0.0.1]:${srv.port}", kh.entries().single().hostName)

        // PTY 参数是服务端启动 shell 时记下的，Connected 并不等它：先等服务端
        srv.awaitShellStarted()
        assertEquals("xterm-256color", srv.ptyType)
        assertEquals(100 to 30, srv.sizes.first())

        out.awaitContains("ready")
        s.write("hello\r".toByteArray())
        out.awaitContains("hello\r")

        // window-change
        s.resize(120, 40)
        val end = System.currentTimeMillis() + 5000
        while (srv.sizes.last() != (120 to 40) && System.currentTimeMillis() < end) Thread.sleep(10)
        assertEquals(120 to 40, srv.sizes.last())

        // 延迟探测
        runBlocking { withTimeout(5000) { s.latencyMs.first { it != null } } }
    }

    @Test fun secondConnectionDoesNotAskAgain() {
        val srv = server()
        val kh = KnownHosts(tmp.newFile("known_hosts"))
        val ui = RecordingInteraction()
        session(srv.port, kh, ui).apply { connect(80, 24, Collector()); awaitState(this) { it == SessionState.Connected }; close() }
        val ui2 = RecordingInteraction(HostKeyDecision.Reject)
        val s2 = session(srv.port, kh, ui2)
        s2.connect(80, 24, Collector())
        awaitState(s2) { it == SessionState.Connected }
        assertEquals(0, ui2.requests.size)
    }

    @Test fun rejectedHostKeyDisconnects() {
        val srv = server()
        val kh = KnownHosts(tmp.newFile("known_hosts"))
        val s = session(srv.port, kh, RecordingInteraction(HostKeyDecision.Reject))
        s.connect(80, 24, Collector())
        val st = awaitState(s) { it is SessionState.Disconnected } as SessionState.Disconnected
        assertEquals("主机指纹未被信任，已断开", st.reason)
        assertTrue(kh.entries().isEmpty())
    }

    @Test fun changedHostKeyIsReportedWithPreviousFingerprint() {
        val kh = KnownHosts(tmp.newFile("known_hosts"))
        val srv1 = server()
        val port = srv1.port
        session(port, kh, RecordingInteraction()).apply { connect(80, 24, Collector()); awaitState(this) { it == SessionState.Connected }; close() }
        val oldFp = kh.entries().single().fingerprint
        srv1.close()

        // 同端口换一把主机密钥
        val srv2 = TestSshServer(hostKey = KeyUtils.generateKeyPair(KeyPairProvider.SSH_ED25519, 256)).also { servers += it }
        val kh2Entries = kh.entries().single().copy(hostName = "[127.0.0.1]:${srv2.port}")
        kh.save(SshTarget("127.0.0.1", srv2.port, "x"), kh2Entries.key)

        val ui = RecordingInteraction(HostKeyDecision.Reject)
        val s = session(srv2.port, kh, ui)
        s.connect(80, 24, Collector())
        awaitState(s) { it is SessionState.Disconnected }
        assertEquals(oldFp, ui.requests.single().previousFingerprint)
        assertTrue(ui.requests.single().fingerprint != oldFp)
    }

    @Test fun wrongPasswordFails() {
        val srv = server()
        val s = session(srv.port, KnownHosts(tmp.newFile("kh")), RecordingInteraction()) { SshAuth.Password("nope".toCharArray()) }
        s.connect(80, 24, Collector())
        val st = awaitState(s, 30_000) { it is SessionState.Disconnected } as SessionState.Disconnected
        assertTrue(st.reason, st.reason!!.contains("认证失败"))
    }

    @Test fun publicKeyLoginWithGeneratedEd25519() {
        val key = SshKeys.generateEd25519("waypoint-test")
        val kp = SshKeys.parsePrivateKey(key.privateKeyOpenSsh, null)
        assertTrue(key.publicKeyLine.startsWith("ssh-ed25519 "))
        val srv = TestSshServer(authorizedKey = kp.public).also { servers += it }
        val s = session(srv.port, KnownHosts(tmp.newFile("kh")), RecordingInteraction()) {
            SshAuth.PublicKey(key.privateKeyOpenSsh.copyOf())
        }
        val out = Collector()
        s.connect(80, 24, out)
        awaitState(s) { it == SessionState.Connected }
        out.awaitContains("ready")
    }

    @Test fun remoteExitThenReconnect() {
        val srv = server()
        val s = session(srv.port, KnownHosts(tmp.newFile("kh")), RecordingInteraction())
        val out = Collector()
        s.connect(80, 24, out)
        awaitState(s) { it == SessionState.Connected }
        s.write("exit\r".toByteArray())
        val st = awaitState(s) { it is SessionState.Disconnected } as SessionState.Disconnected
        assertNull(st.reason)
        assertTrue(st.canReconnect)
        s.connect(80, 24, out)
        awaitState(s) { it == SessionState.Connected }
        s.write("again\r".toByteArray())
        out.awaitContains("again")
    }

    @Test fun connectionRefused() {
        val s = session(1, KnownHosts(tmp.newFile("kh")), RecordingInteraction())
        s.connect(80, 24, Collector())
        val st = awaitState(s) { it is SessionState.Disconnected } as SessionState.Disconnected
        assertNotNull(st.reason)
    }
}
