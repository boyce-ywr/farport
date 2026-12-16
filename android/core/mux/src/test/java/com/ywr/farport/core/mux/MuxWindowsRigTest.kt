package com.ywr.farport.core.mux

import com.ywr.farport.core.ssh.HostKeyDecision
import com.ywr.farport.core.ssh.HostKeyRequest
import com.ywr.farport.core.ssh.KnownHosts
import com.ywr.farport.core.ssh.SshAuth
import com.ywr.farport.core.ssh.SshConnection
import com.ywr.farport.core.ssh.SshInteraction
import com.ywr.farport.core.ssh.SshTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Duration

/**
 * 对**真 Windows OpenSSH** 跑远端会话探测（v1.6.1 真机「读不到会话」的回归）。**只读**：只跑版本与会话列表，不接入、不新建、
 * 不停任何会话。默认跳过；连法（跳板隧道、账号、私钥）不进仓库，设了环境变量才跑：
 *
 * ```
 * FARPORT_WIN_SSH=<用户>@<地址>:<端口> FARPORT_WIN_SSH_KEY=<私钥路径> \
 *   ./gradlew :core:mux:testDebugUnitTest --tests '*MuxWindowsRigTest*' -i
 * ```
 *
 * `FARPORT_WIN_EXPECT_HERDR=1`：这台机器上应当能找到 herdr（不设则只打印结果）。
 */
class MuxWindowsRigTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun probesOverRealWindowsOpenSsh() {
        val rig = System.getenv("FARPORT_WIN_SSH")
        val keyPath = System.getenv("FARPORT_WIN_SSH_KEY")
        assumeTrue("未设置 FARPORT_WIN_SSH / FARPORT_WIN_SSH_KEY，跳过", !rig.isNullOrBlank() && !keyPath.isNullOrBlank())
        val key = File(keyPath!!).readBytes()
        val conn = SshConnection(
            SshTarget(rig!!.substringAfter('@').substringBefore(':'), rig.substringAfter('@').substringAfter(':', "22").toInt(), rig.substringBefore('@')),
            KnownHosts(tmp.newFile("known_hosts")),
            object : SshInteraction {
                override fun confirmHostKey(request: HostKeyRequest) = HostKeyDecision.TrustOnce
            },
            authProvider = { SshAuth.PublicKey(key.copyOf()) },
        )
        val sent = ArrayList<String>()
        val exec = MuxExec { command, timeout ->
            sent += command
            val t0 = System.nanoTime()
            val r = conn.exec(command, Duration.ofMillis(timeout))
            println("[win-mux] ${if (MuxWinScripts.decode(command) != null) "PowerShell" else "POSIX"} 写法 → 退出码 ${r.exitCode}，${(System.nanoTime() - t0) / 1_000_000} ms")
            MuxResult(r.exitCode, r.stdoutText(), r.stderrText())
        }
        try {
            conn.acquire().use { lease ->
                val ident = lease.session.serverVersion
                println("[win-mux] 服务端标识 $ident")
                assertEquals(MuxShell.PowerShell, MuxShells.fromServerIdent(ident))

                // 修前的样子：POSIX 写法原样发过去，远端 shell 不认（v1.6.1 把这段 stderr 的最后一行显示给了用户）
                for (kind in MuxKind.entries) {
                    val raw = exec.run(MuxScripts.probe(kind), 20_000)
                    assertEquals(MuxFailure.ShellRejected, MuxShells.classify(kind, MuxShell.Posix, raw))
                    val shown = MuxService.failure(kind, raw.exitCode, raw.stderr).message.orEmpty()
                    assertFalse(shown, shown.contains("FullyQualifiedErrorId") || shown.contains("CategoryInfo") || shown.contains('\uFFFD'))
                    println("[win-mux] ${kind.id}：POSIX 探测被拒（${raw.stderr.lines().lastOrNull { "FullyQualifiedErrorId" in it }?.trim()}）")
                }

                // 修后：没有提示（最坏情况）也能自己换到 PowerShell，并记住
                sent.clear()
                val memo = MuxShellMemo()
                val tmux = MuxService(MuxKind.Tmux, exec, memo = memo).probe()
                assertEquals(MuxShell.PowerShell, memo.shell)
                assertEquals(2, sent.size)
                assertEquals(MuxShell.PowerShell, tmux.shell)
                println("[win-mux] tmux：${tmux.availability}")
                if (System.getenv("FARPORT_WIN_EXPECT_TMUX") != "1") assertEquals(MuxAvailability.Missing, tmux.availability)

                // 有提示（App 里的样子）：一次往返
                sent.clear()
                val herdr = MuxService(MuxKind.Herdr, exec, memo = memo, hint = { MuxShells.fromServerIdent(ident) }).probe()
                assertEquals(1, sent.size)
                println("[win-mux] herdr：${herdr.availability}，会话 ${herdr.listing?.sessions?.map { "${it.name}(${if (it.running) "running" else it.problem?.let { p -> "unreachable: $p" } ?: "stopped"})@${it.directory}" }}")
                if (System.getenv("FARPORT_WIN_EXPECT_HERDR") == "1") {
                    assertTrue(herdr.availability.toString(), herdr.availability is MuxAvailability.Available)
                    assertNotNull(herdr.listing)
                    assertNull("列出了会话就不算失败", MuxShells.classify(MuxKind.Herdr, MuxShell.PowerShell, exec.run(MuxWinScripts.probe(MuxKind.Herdr), 20_000)).takeIf { it != MuxFailure.NoSessions })
                }
            }
        } finally {
            conn.close()
        }
    }
}
