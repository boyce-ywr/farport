package com.ywr.farport.core.wol

import com.ywr.farport.core.ssh.HostKeyDecision
import com.ywr.farport.core.ssh.HostKeyRequest
import com.ywr.farport.core.ssh.KnownHosts
import com.ywr.farport.core.ssh.SshAuth
import com.ywr.farport.core.ssh.SshConnection
import com.ywr.farport.core.ssh.SshInteraction
import com.ywr.farport.core.ssh.SshTarget
import com.ywr.farport.testing.DeadPort
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.time.Duration

/**
 * 经**真实 OpenSSH**（本机 waypoint-rig 靶机）中继发魔术包，本机 UDP 监听收包逐字节比对。默认跳过；设了环境变量才跑：
 *
 * ```
 * WAYPOINT_RIG=ywr@172.17.0.1:2232 WAYPOINT_RIG_KEY=~/.cache/waypoint-rig/m2_test_key \
 *   ./gradlew :core:wol:testDebugUnitTest --tests '*WolRigTest*' -i
 * ```
 * 中继主机就是本机（同一台宿主上的 sshd），所以它发的广播本机的监听能收到；广播地址分别用 docker 网桥的子网定向广播与受限广播。
 * 也顺带验证 `SshConnection.probeTcp`（等待开机时经中继探测端口）。
 */
class WolRigTest {
    private fun connection(): SshConnection {
        val rig = System.getenv("WAYPOINT_RIG")
        val keyPath = System.getenv("WAYPOINT_RIG_KEY")
        assumeTrue("未设置 WAYPOINT_RIG / WAYPOINT_RIG_KEY，跳过", !rig.isNullOrBlank() && !keyPath.isNullOrBlank())
        val user = rig!!.substringBefore('@')
        val host = rig.substringAfter('@').substringBefore(':')
        val port = rig.substringAfter(':', "22").toInt()
        val key = File(keyPath!!.replaceFirst("~", System.getProperty("user.home").orEmpty())).readBytes()
        return SshConnection(
            SshTarget(host, port, user),
            KnownHosts(File.createTempFile("known_hosts", "")),
            object : SshInteraction {
                override fun confirmHostKey(request: HostKeyRequest) = HostKeyDecision.TrustOnce
            },
            authProvider = { SshAuth.PublicKey(key.copyOf()) },
        )
    }

    @Test
    fun relayThroughOpenSshDeliversExactBytes() {
        val conn = connection()
        val mac = WakeOnLan.parseMac("de:ad:be:ef:00:42")!!
        val lease = conn.acquire()
        try {
            for (broadcast in listOf(System.getenv("WAYPOINT_RIG_BROADCAST") ?: "172.17.255.255", "255.255.255.255")) {
                DatagramSocket(InetSocketAddress("0.0.0.0", 0)).use { rx ->
                    rx.soTimeout = 5000
                    val target = WolTarget(mac, broadcast, rx.localPort)
                    val sender = SshRelaySender("waypoint-rig") { cmd ->
                        val r = conn.exec(cmd, Duration.ofSeconds(20))
                        Triple(r.exitCode, r.stdoutText(), r.stderrText())
                    }
                    val via = sender.send(target)
                    println("relay: $via")
                    val expect = WakeOnLan.magicPacket(mac)
                    repeat(3) { i ->
                        val buf = ByteArray(1024)
                        val p = DatagramPacket(buf, buf.size)
                        rx.receive(p)
                        assertEquals(102, p.length)
                        assertArrayEquals(expect, buf.copyOf(p.length))
                        println("  #${i + 1} ← ${p.address.hostAddress}:${p.port} ${p.length} B，前 12 字节 ${WakeOnLan.toHex(buf.copyOf(12))}，逐字节一致")
                    }
                }
            }
            // 没有 python 的中继主机：远端 PATH 里只放 perl（中继就是本机，所以临时目录在两边是同一个），走 perl 分支
            val perl = File("/usr/bin/perl")
            if (perl.exists()) {
                val dir = java.nio.file.Files.createTempDirectory("wol-perl-only")
                java.nio.file.Files.createSymbolicLink(dir.resolve("perl"), perl.toPath())
                DatagramSocket(InetSocketAddress("0.0.0.0", 0)).use { rx ->
                    rx.soTimeout = 5000
                    val target = WolTarget(mac, "255.255.255.255", rx.localPort)
                    val via = SshRelaySender("waypoint-rig") { cmd ->
                        val r = conn.exec("PATH=$dir\n$cmd", Duration.ofSeconds(20))
                        Triple(r.exitCode, r.stdoutText(), r.stderrText())
                    }.send(target)
                    println("relay: $via")
                    assertTrue(via, via.contains("perl"))
                    val buf = ByteArray(1024)
                    val p = DatagramPacket(buf, buf.size)
                    rx.receive(p)
                    assertArrayEquals(WakeOnLan.magicPacket(mac), buf.copyOf(p.length))
                    println("  perl ← ${p.address.hostAddress}:${p.port} ${p.length} B，逐字节一致")
                }
                // 什么工具都没有：退出码 127，给出说人话的错误
                val empty = java.nio.file.Files.createTempDirectory("wol-no-tool")
                val err = runCatching {
                    SshRelaySender("waypoint-rig") { cmd ->
                        val r = conn.exec("PATH=$empty\n$cmd", Duration.ofSeconds(20))
                        Triple(r.exitCode, r.stdoutText(), r.stderrText())
                    }.send(WolTarget(mac))
                }.exceptionOrNull()
                println("  无工具：${err?.message}")
                assertTrue(err?.message.orEmpty().contains("python3"))
            }
            // 等待开机时经中继探测：开着的端口 true，关着的 false
            ServerSocket(0).use { open ->
                DeadPort().use { closed ->
                    assertTrue(conn.probeTcp("127.0.0.1", open.localPort))
                    assertTrue(!conn.probeTcp("127.0.0.1", closed.port))
                }
            }
        } finally {
            lease.close()
            conn.close()
        }
    }
}
