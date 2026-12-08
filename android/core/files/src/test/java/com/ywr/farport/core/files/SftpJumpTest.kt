package com.ywr.farport.core.files

import com.ywr.farport.core.ssh.HostKeyDecision
import com.ywr.farport.core.ssh.HostKeyRequest
import com.ywr.farport.core.ssh.KnownHosts
import com.ywr.farport.core.ssh.SshAuth
import com.ywr.farport.core.ssh.SshConnection
import com.ywr.farport.core.ssh.SshInteraction
import com.ywr.farport.core.ssh.SshTarget
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.forward.AcceptAllForwardingFilter
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** SFTP 经跳板机：`本机 → 跳板 → 目标(SFTP)`，后端与终端一样从 SshConnection.acquire 拿连接，不会绕过跳板。 */
class SftpJumpTest {
    @get:Rule val tmp = TemporaryFolder()
    private val servers = mutableListOf<SshServer>()
    private val closers = mutableListOf<() -> Unit>()

    @After fun tearDown() {
        closers.asReversed().forEach { runCatching(it) }
        servers.forEach { runCatching { it.stop(true) } }
    }

    private fun server(name: String, root: File? = null): SshServer = SshServer.setUpDefaultServer().apply {
        host = "127.0.0.1"
        port = 0
        keyPairProvider = SimpleGeneratorHostKeyProvider(tmp.newFile("$name.key").apply { delete() }.toPath())
        setPasswordAuthenticator { _, pw, _ -> pw == "s3cret" }
        forwardingFilter = AcceptAllForwardingFilter.INSTANCE
        if (root != null) {
            fileSystemFactory = VirtualFileSystemFactory(root.toPath())
            subsystemFactories = listOf(SftpSubsystemFactory())
        }
        start()
    }.also { servers += it }

    private fun conn(srv: SshServer, label: String, kh: KnownHosts, jump: SshConnection? = null) = SshConnection(
        SshTarget("127.0.0.1", srv.port, "tester"), kh,
        object : SshInteraction {
            override fun confirmHostKey(request: HostKeyRequest) = HostKeyDecision.TrustAndSave
        },
        authProvider = { SshAuth.Password("s3cret".toCharArray()) },
        jump = jump, label = label,
    ).also { c -> closers += { c.close() } }

    @Test fun sftpThroughJumpHost() {
        val root = tmp.newFolder("remote")
        File(root, "hello.txt").writeText("from target")
        val jumpSrv = server("jump")
        val targetSrv = server("target", root)
        val kh = KnownHosts(tmp.newFile("known_hosts"))
        val jump = conn(jumpSrv, "J", kh)
        val target = conn(targetSrv, "T", kh, jump)
        val b = SftpBackend(target).also { closers += { it.close() } }

        assertEquals(listOf("hello.txt"), b.list("/").map { it.name })
        val data = ByteArray(300_000) { (it * 31).toByte() }
        b.openWrite("/up.bin").use { it.write(data) }
        assertArrayEquals(data, File(root, "up.bin").readBytes())
        assertArrayEquals(data, b.openRead("/up.bin").use { it.readBytes() })
        // 跳板与目标各一条会话：SFTP 确实经跳板
        assertEquals(1, jumpSrv.activeSessions.size)
        assertEquals(1, targetSrv.activeSessions.size)
        assertEquals(2, kh.entries().size)

        // 跳板断开（且起不来）：文件操作的报错要点名跳板 J，而不是笼统的连接中断。
        // SFTP 通道先察觉断线就是「跳板 J 断开」；若后端已自动重连，则是重连时的「跳板 J：连接被拒绝…」
        jumpSrv.stop(true)
        val end = System.currentTimeMillis() + 5000
        while (jump.isConnected && System.currentTimeMillis() < end) Thread.sleep(10)
        try {
            b.list("/")
            fail("跳板断开后应当报断线")
        } catch (e: FileBackendException.Disconnected) {
            assertTrue(e.message, e.message!!.contains("跳板 J"))
        }
    }
}
