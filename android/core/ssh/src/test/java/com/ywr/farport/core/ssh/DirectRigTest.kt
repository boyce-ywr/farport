package com.ywr.farport.core.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * **直连**（不经跳板、不经代理）一台真实 OpenSSH 的集成验证。默认跳过；设了环境变量才跑：
 *
 * ```
 * WAYPOINT_RIG=ywr@172.17.0.1:2232 WAYPOINT_RIG_KEY=~/.cache/waypoint-rig/m2_test_key \
 *   ./gradlew :core:ssh:testDebugUnitTest --tests '*DirectRigTest*'
 * ```
 *
 * v1.1.1 回归：主机地址带首尾空白 / 换行时照样连上（规范化后再连），多行地址在 MINA 之前被拦下。
 */
class DirectRigTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Rig(val user: String, val host: String, val port: Int, val key: ByteArray)

    private fun rig(): Rig {
        val rig = System.getenv("WAYPOINT_RIG")
        val keyPath = System.getenv("WAYPOINT_RIG_KEY")
        assumeTrue("未设置 WAYPOINT_RIG / WAYPOINT_RIG_KEY，跳过", !rig.isNullOrBlank() && !keyPath.isNullOrBlank())
        val user = rig!!.substringBefore('@')
        val hostPort = rig.substringAfter('@')
        val key = File(keyPath!!.replaceFirst("~", System.getProperty("user.home").orEmpty())).readBytes()
        return Rig(user, hostPort.substringBefore(':'), hostPort.substringAfter(':', "22").toInt(), key)
    }

    private fun connect(r: Rig, host: String) = SshConnection(
        SshTarget(host, r.port, r.user),
        KnownHosts(tmp.newFile()),
        object : SshInteraction {
            override fun confirmHostKey(request: HostKeyRequest) = HostKeyDecision.TrustOnce
        },
        authProvider = { SshAuth.PublicKey(r.key.copyOf()) },
    )

    @Test fun directConnectAndExec() {
        val r = rig()
        for (host in listOf(r.host, "  ${r.host}\n")) {
            val c = connect(r, host)
            try {
                val res = c.exec("echo farport-direct-ok")
                assertTrue(res.ok)
                assertEquals("farport-direct-ok", res.stdoutText().trim())
                assertTrue(c.jumps.isEmpty())
            } finally {
                c.close()
            }
        }
    }

    @Test fun multiLineAddressIsRejectedReadably() {
        val r = rig()
        val c = connect(r, "${r.host}\n8.133.163.209")
        val e = runCatching { c.exec("true") }.exceptionOrNull()
        assertTrue("$e", e is SshConnectException && "Invalid host pattern" !in e.message.orEmpty() && "编辑" in e.message.orEmpty())
        c.close()
    }
}
