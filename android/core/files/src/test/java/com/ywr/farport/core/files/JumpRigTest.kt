package com.ywr.farport.core.files

import com.ywr.farport.core.session.SessionState
import com.ywr.farport.core.session.ShellOutput
import com.ywr.farport.core.ssh.HostKeyDecision
import com.ywr.farport.core.ssh.HostKeyRequest
import com.ywr.farport.core.ssh.KnownHosts
import com.ywr.farport.core.ssh.SshAuth
import com.ywr.farport.core.ssh.SshConnectException
import com.ywr.farport.core.ssh.SshConnection
import com.ywr.farport.core.ssh.SshInteraction
import com.ywr.farport.core.ssh.SshShellSession
import com.ywr.farport.core.ssh.SshTarget
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 跳板机对**真实 OpenSSH** 的集成验证（`docs/jump-host.md` 的证据来自这里）。默认跳过；设了环境变量才跑：
 *
 * ```
 * WAYPOINT_RIG=ywr@172.17.0.1:2232 WAYPOINT_RIG_KEY=~/.cache/waypoint-rig/m2_test_key \
 *   WAYPOINT_RIG_DIR=$HOME/.cache/waypoint-rig/home \
 *   FARPORT_JUMP_RIG=ywr@172.17.0.1:2242,ywr@127.0.0.1:2243 \
 *   ./gradlew :core:files:testDebugUnitTest --tests '*JumpRigTest*'
 * ```
 *
 * 链路：`本机 → 跳板 A → 跳板 B → 目标`，三台都是真 sshd，都只认 [WAYPOINT_RIG_KEY] 那把钥匙。
 * 终端、SFTP、端口转发、端口探测走的是 App 里同一套 [SshConnection] / [SftpBackend] / [SshShellSession]。
 */
class JumpRigTest {
    @get:Rule val tmp = TemporaryFolder()

    private data class Addr(val user: String, val host: String, val port: Int)

    private fun parse(s: String) = Addr(s.substringBefore('@'), s.substringAfter('@').substringBeforeLast(':'), s.substringAfterLast(':', "22").toInt())

    private class Recording : SshInteraction {
        val asked = CopyOnWriteArrayList<HostKeyRequest>()
        override fun confirmHostKey(request: HostKeyRequest): HostKeyDecision {
            asked += request
            return HostKeyDecision.TrustAndSave
        }
    }

    private fun env(): Triple<Addr, List<Addr>, ByteArray> {
        val rig = System.getenv("WAYPOINT_RIG")
        val keyPath = System.getenv("WAYPOINT_RIG_KEY")
        val jumps = System.getenv("FARPORT_JUMP_RIG")
        assumeTrue("未设置 WAYPOINT_RIG / WAYPOINT_RIG_KEY / FARPORT_JUMP_RIG，跳过", !rig.isNullOrBlank() && !keyPath.isNullOrBlank() && !jumps.isNullOrBlank())
        val key = File(keyPath!!.replaceFirst("~", System.getProperty("user.home").orEmpty())).readBytes()
        return Triple(parse(rig!!), jumps!!.split(',').map { parse(it.trim()) }, key)
    }

    private fun chain(target: Addr, jumps: List<Addr>, key: ByteArray, kh: KnownHosts, ui: SshInteraction): SshConnection {
        var prev: SshConnection? = null
        for ((i, j) in jumps.withIndex()) {
            prev = SshConnection(SshTarget(j.host, j.port, j.user), kh, ui, { SshAuth.PublicKey(key.copyOf()) }, jump = prev, label = "${'A' + i}")
        }
        return SshConnection(SshTarget(target.host, target.port, target.user), kh, ui, { SshAuth.PublicKey(key.copyOf()) }, jump = prev, label = "target")
    }

    @Test fun terminalSftpAndForwardingThroughTwoRealJumps() {
        val (target, jumps, key) = env()
        val khFile = tmp.newFile("known_hosts")
        val kh = KnownHosts(khFile)
        val ui = Recording()
        val conn = chain(target, jumps, key, kh, ui)
        try {
            // ── 终端：远端打印 SSH_CONNECTION，看目标眼里的来源地址 ──
            val out = StringBuffer()
            val shell = SshShellSession(conn)
            shell.connect(120, 40, object : ShellOutput {
                override fun onOutput(data: ByteArray, length: Int) { out.append(String(data, 0, length)) }
            })
            runBlocking { withTimeout(30_000) { shell.state.first { it == SessionState.Connected || it is SessionState.Disconnected } } }
            assertEquals(SessionState.Connected, shell.state.value)
            shell.write("echo JUMP-TERM \$SSH_CONNECTION\r".toByteArray())
            val end = System.currentTimeMillis() + 10_000
            val line = Regex("JUMP-TERM (\\S+ \\d+ \\S+ \\d+)")
            while (line.find(out) == null && System.currentTimeMillis() < end) Thread.sleep(50)
            val seen = line.find(out)?.groupValues?.get(1) ?: fail("终端没有回显：$out").let { "" }
            println("EVIDENCE terminal: SSH_CONNECTION on target = $seen")

            // ── SFTP：同一条连接上写、读、列 ──
            val sftp = SftpBackend(conn)
            val home = System.getenv("WAYPOINT_RIG_DIR")?.takeIf { it.isNotBlank() } ?: sftp.homePath()
            val dir = sftp.createDirectory(home, "fp-jump-${System.nanoTime()}")
            val data = ByteArray(2 * 1024 * 1024) { (it * 2654435761L ushr 11).toByte() }
            val t0 = System.nanoTime()
            sftp.openWrite("$dir/up.bin").use { it.write(data) }
            val upMs = (System.nanoTime() - t0) / 1_000_000
            assertArrayEquals(data, sftp.openRead("$dir/up.bin").use { it.readBytes() })
            assertEquals(listOf("up.bin"), sftp.list(dir).map { it.name })
            sftp.delete(dir)
            println("EVIDENCE sftp: wrote/read/listed/deleted 2 MiB in $dir (upload $upMs ms)")
            sftp.close()

            // ── 端口转发：从目标那一侧连最后一台跳板的 sshd（它只在目标所在机器的回环 / 网桥上可达），读 banner ──
            val last = jumps.last()
            conn.openTunnel(last.host, last.port).use { t ->
                Socket(InetAddress.getLoopbackAddress(), t.localPort).use { s ->
                    s.soTimeout = 10_000
                    val banner = s.getInputStream().bufferedReader().readLine()
                    println("EVIDENCE tunnel: 127.0.0.1:${t.localPort} → ${last.host}:${last.port} banner = $banner")
                    assertTrue(banner, banner.startsWith("SSH-2.0-"))
                }
            }

            // ── 远程开机用的端口探测 ──
            assertTrue(conn.probeTcp(target.host, target.port))
            assertFalse(conn.probeTcp("127.0.0.1", 1))
            println("EVIDENCE probeTcp: ${target.host}:${target.port}=open, 127.0.0.1:1=closed")

            // ── 逐跳确认与记录 ──
            println("EVIDENCE hostkeys asked: " + ui.asked.joinToString { "${it.target.knownHostsName} via=${it.via} ${it.fingerprint}" })
            assertEquals(jumps.size + 1, ui.asked.size)
            assertEquals(jumps.map { SshTarget(it.host, it.port, it.user).knownHostsName } + SshTarget(target.host, target.port, target.user).knownHostsName,
                kh.entries().map { it.hostName })
            println("EVIDENCE known_hosts:\n" + khFile.readText().lines().filter { it.isNotBlank() }.joinToString("\n") { "  " + it.take(60) + "…" })
            shell.close()
        } finally {
            conn.close()
        }
    }

    @Test fun unreachableHopIsNamed() {
        val (target, jumps, key) = env()
        // 第二台跳板的端口写错：应当说「跳板 A 连不到 …」
        val bad = jumps.toMutableList().also { it[it.lastIndex] = it.last().copy(port = 2299) }
        val conn = chain(target, bad, key, KnownHosts(tmp.newFile("kh")), Recording())
        try {
            conn.acquire().close()
            fail("应当失败")
        } catch (e: SshConnectException) {
            println("EVIDENCE error: hop=${e.hop} message=${e.message}")
            assertEquals("${'A' + bad.size - 2}", e.hop)
        } finally {
            conn.close()
        }
    }
}
