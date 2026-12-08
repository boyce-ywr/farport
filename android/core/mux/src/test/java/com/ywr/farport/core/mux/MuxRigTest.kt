package com.ywr.farport.core.mux

import com.ywr.farport.core.session.SessionState
import com.ywr.farport.core.session.ShellOutput
import com.ywr.farport.core.ssh.HostKeyDecision
import com.ywr.farport.core.ssh.HostKeyRequest
import com.ywr.farport.core.ssh.KnownHosts
import com.ywr.farport.core.ssh.SshAuth
import com.ywr.farport.core.ssh.SshConnection
import com.ywr.farport.core.ssh.SshInteraction
import com.ywr.farport.core.ssh.SshShellSession
import com.ywr.farport.core.ssh.SshTarget
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.util.UUID

/**
 * 经**真实 OpenSSH**（本机 waypoint-rig 靶机，`docs/m1-terminal.md` 里的起法）跑 tmux / herdr 的整条链路：
 * 列会话（含空态）、新建、接入（带 PTY 的 exec 通道，用 App 同一个 [SshShellSession]）、断线重连回到同一会话、
 * 重命名、结束。默认跳过；设了环境变量才跑：
 *
 * ```
 * WAYPOINT_RIG=ywr@172.17.0.1:2232 WAYPOINT_RIG_KEY=~/.cache/waypoint-rig/m2_test_key \
 *   ./gradlew :core:mux:testDebugUnitTest --tests '*MuxRigTest*' -i
 * ```
 *
 * 不碰机器上已有的会话：tmux 用独立的 `-L farport-it-*` 服务器（结束时 kill-server）；herdr 用临时 HOME
 * （它的会话数据都在 `$HOME/.config/herdr` 下）。herdr 二进制取 `FARPORT_HERDR`（默认 `~/.local/bin/herdr`），没有就跳过 herdr 那一项。
 */
class MuxRigTest {
    private lateinit var conn: SshConnection
    private val tag = UUID.randomUUID().toString().take(6)
    private val socket = "farport-it-$tag"
    private var herdrHome: File? = null

    @Before
    fun connect() {
        val rig = System.getenv("WAYPOINT_RIG")
        val keyPath = System.getenv("WAYPOINT_RIG_KEY")
        assumeTrue("未设置 WAYPOINT_RIG / WAYPOINT_RIG_KEY，跳过", !rig.isNullOrBlank() && !keyPath.isNullOrBlank())
        val user = rig!!.substringBefore('@')
        val host = rig.substringAfter('@').substringBefore(':')
        val port = rig.substringAfter(':', "22").toInt()
        val key = File(keyPath!!.replaceFirst("~", System.getProperty("user.home").orEmpty())).readBytes()
        conn = SshConnection(
            SshTarget(host, port, user),
            KnownHosts(File.createTempFile("known_hosts", "")),
            object : SshInteraction {
                override fun confirmHostKey(request: HostKeyRequest) = HostKeyDecision.TrustOnce
            },
            authProvider = { SshAuth.PublicKey(key.copyOf()) },
        )
    }

    @After
    fun cleanUp() {
        if (!::conn.isInitialized) return
        // kill-server 不删 socket 文件：一并删掉，不在 /tmp/tmux-<uid>/ 里留下测试的痕迹
        runCatching { conn.exec("tmux -L $socket kill-server; rm -f \"\${TMUX_TMPDIR:-/tmp}/tmux-\$(id -u)/$socket\"", Duration.ofSeconds(10)) }
        herdrHome?.let { home ->
            runCatching { conn.exec("HOME=${home.path} ${herdrBinary()} server stop", Duration.ofSeconds(10)) }
            home.deleteRecursively()
        }
        conn.close()
    }

    private fun exec(prefix: String = ""): MuxExec = MuxExec { command, timeout ->
        val r = conn.exec(prefix + command, Duration.ofSeconds(timeout))
        MuxResult(r.exitCode, r.stdoutText(), r.stderrText())
    }

    /** 收集终端输出（PTY 画面上的字符流）。 */
    private class Screen : ShellOutput {
        private val buf = ByteArrayOutputStream()
        override fun onOutput(data: ByteArray, length: Int) = synchronized(buf) { buf.write(data, 0, length) }
        fun text(): String = synchronized(buf) { buf.toString(Charsets.UTF_8.name()) }
        fun clear() = synchronized(buf) { buf.reset() }
    }

    private fun waitFor(what: String, timeoutMs: Long = 15_000, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > deadline) fail("超时：$what")
            Thread.sleep(150)
        }
    }

    private fun MuxService.session(name: String): MuxSession? = list().sessions.firstOrNull { it.name == name }

    @Test
    fun tmuxFullCycleOverRealOpenSsh() {
        val tmux = MuxService(MuxKind.Tmux, exec(), socket)

        // 空态：独立服务器还没起 → 「no server running」→ 空列表，不报错
        val empty = tmux.probe()
        assertTrue(empty.availability.toString(), empty.availability is MuxAvailability.Available)
        assertEquals(emptyList<MuxSession>(), empty.listing!!.sessions)
        println("PASS · 空态：${(empty.availability as MuxAvailability.Available).version}，no server running → 0 个会话")

        // 新建：名字校验在本地拦下；重名由远端拒绝
        try {
            tmux.create("工作")
            fail("非 ASCII 名应被拒绝")
        } catch (e: MuxException) {
            println("PASS · 非 ASCII 名本地拒绝：${e.message}")
        }
        val a = "fp-it-a-$tag"
        val b = "fp-it-b-$tag"
        tmux.create(a)
        tmux.create(b)
        try {
            tmux.create(a)
            fail("重名应被拒绝")
        } catch (e: MuxException) {
            assertTrue(e.message!!, e.message!!.contains(a))
        }
        val created = tmux.session(a)!!
        assertEquals(1, created.windows)
        assertEquals(0, created.attached)
        assertTrue(created.createdAt > 1_700_000_000)
        println("PASS · 新建 $a、$b；重名拒绝；列表：${tmux.list().sessions.map { "${it.name}(${it.windows}窗口,附着${it.attached})" }}")

        // 接入：App 同一个 SshShellSession，带 PTY 的 exec 通道跑接入命令
        val screen = Screen()
        val shell = SshShellSession(conn, command = { tmux.attachCommand(a) })
        shell.connect(100, 30, screen)
        waitFor("接入 $a") { shell.state.value == SessionState.Connected && tmux.session(a)?.attached == 1 }
        // 一次性 send-keys：分别往 a、b 敲一行带标记的 echo；画面上只应出现 a 的标记（证明进的是 a）
        val markA = "MARK_A_$tag"
        val markB = "MARK_B_$tag"
        conn.exec("tmux -L $socket send-keys -t '=$a:' 'echo $markA-\$((40+2))' Enter", Duration.ofSeconds(10))
        conn.exec("tmux -L $socket send-keys -t '=$b:' 'echo $markB-\$((40+2))' Enter", Duration.ofSeconds(10))
        try {
            waitFor("画面出现 $markA-42") { screen.text().contains("$markA-42") }
        } catch (e: AssertionError) {
            System.err.println("SCREEN: " + screen.text().replace("\u001b", "\\e"))
            System.err.println("PANE: " + conn.exec("tmux -L $socket capture-pane -p -t '=$a:'", Duration.ofSeconds(5)).stdoutText())
            throw e
        }
        Thread.sleep(500)
        assertFalse("画面不该出现 b 会话的输出", screen.text().contains("$markB-42"))
        assertEquals(0, tmux.session(b)!!.attached)
        println("PASS · 接入 $a：附着客户端 1；send-keys 的输出 $markA-42 出现在 PTY 画面上，$b 的没有")

        // 断线（模拟网络中断：直接掐掉底下的 SSH 连接）→ 会话还在、客户端离开
        conn.acquire().use { it.session.close(true) }
        waitFor("断线") { shell.state.value is SessionState.Disconnected }
        waitFor("断线后客户端离开") { tmux.session(a)?.attached == 0 }
        println("PASS · 断线：终端 ${shell.state.value}；会话 $a 仍在，附着 0（断开不会结束会话）")

        // 重连：同一条接入命令再跑一次，回到同一个会话（画面里还能看到之前的输出）
        screen.clear()
        shell.connect(100, 30, screen)
        waitFor("重连") { shell.state.value == SessionState.Connected && tmux.session(a)?.attached == 1 }
        waitFor("重连后画面是 $a（之前的输出还在）") { screen.text().contains("$markA-42") }
        println("PASS · 重连回到同一会话 $a：附着 1，之前的 $markA-42 仍在画面上")

        // 独占接入（-d）：第二个客户端接入时把第一个踢掉
        val screen2 = Screen()
        val shell2 = SshShellSession(conn, command = { tmux.attachCommand(a, detachOthers = true) })
        shell2.connect(80, 24, screen2)
        waitFor("独占接入后第一个客户端被断开") { shell.state.value is SessionState.Disconnected }
        waitFor("独占接入后只剩 1 个客户端") { tmux.session(a)?.attached == 1 }
        println("PASS · 独占接入（-d）：原客户端退出（${shell.state.value}），会话附着 1")
        shell2.close()
        shell.close()
        waitFor("关闭标签后客户端离开") { tmux.session(a)?.attached == 0 }

        // 重命名：改名后旧名消失，接入命令用新名
        val renamed = "fp-it-r-$tag"
        try {
            tmux.rename(a, b)
            fail("改成已有的名字应被拒绝")
        } catch (e: MuxException) {
            assertTrue(e.message!!.contains(b))
        }
        tmux.rename(a, renamed)
        assertEquals(null, tmux.session(a))
        assertTrue(tmux.exists(renamed))
        assertFalse(tmux.exists(a))
        println("PASS · 重命名 $a → $renamed")

        // 接入已不存在的会话：以 GONE_EXIT 退出、画面上有说明（界面据此给「新建同名 / 选别的」）
        val gone = Screen()
        val shell3 = SshShellSession(conn, command = { tmux.attachCommand(a) })
        shell3.connect(80, 24, gone)
        waitFor("接入不存在的会话后结束") { shell3.state.value is SessionState.Disconnected }
        assertTrue(gone.text(), gone.text().contains(a))
        assertTrue(shell3.state.value.toString(), shell3.state.value.toString().contains(MuxScripts.GONE_EXIT.toString()))
        shell3.close()
        println("PASS · 接入已消失的会话：退出码 ${MuxScripts.GONE_EXIT}，画面提示「${gone.text().trim()}」")

        // 结束：会话被删掉；全部结束后回到空态
        tmux.kill(tmux.session(renamed)!!)
        tmux.kill(tmux.session(b)!!)
        val after = tmux.probe()
        assertEquals(emptyList<MuxSession>(), after.listing!!.sessions)
        println("PASS · 结束 $renamed、$b；列表回到空态（${after.listing.sessions.size} 个）")
    }

    @Test
    fun missingToolIsReportedNotThrown() {
        // 远端 PATH 换成一个空目录（env -i）：发现脚本只会再追加 Homebrew、/usr/local/bin、~/.local/bin 等目录，
        // 本机的 tmux 在 /usr/bin、herdr 在真 HOME 下，都找不到 → 与「这台机器没装」同一条路径
        val home = Files.createTempDirectory("fpmux").toFile()
        try {
            val prefix = "env -i HOME=${home.path} PATH=${home.path} "
            for (kind in MuxKind.entries) {
                assumeTrue("/usr/local/bin 下有 ${kind.executable}，跳过", !File("/usr/local/bin/${kind.executable}").exists())
                val p = MuxService(kind, exec(prefix)).probe()
                assertEquals(MuxAvailability.Missing, p.availability)
                assertEquals(null, p.listing)
                try {
                    MuxService(kind, exec(prefix)).list()
                    fail()
                } catch (e: MuxException) {
                    println("PASS · 没装 ${kind.title}：probe 报 Missing（不抛异常，界面给安装提示并回退普通 shell）；list 报「${e.message}」")
                }
            }
        } finally {
            home.deleteRecursively()
        }
    }

    private fun herdrBinary(): String = System.getenv("FARPORT_HERDR") ?: (System.getProperty("user.home").orEmpty() + "/.local/bin/herdr")

    @Test
    fun herdrFullCycleOverRealOpenSsh() {
        val bin = File(herdrBinary())
        assumeTrue("本机没有 herdr 二进制（$bin），跳过", bin.canExecute())
        // herdr 的 socket 路径在 $HOME/.config/herdr/sessions/<名>/ 下，unix socket 路径有 108 字节上限：临时 HOME 放短路径
        val home = File("/tmp/fph-$tag").apply { mkdirs() }
        herdrHome = home
        val prefix = "env HOME=${home.path} PATH=/usr/bin:/bin:${bin.parent} "
        val herdr = MuxService(MuxKind.Herdr, exec(prefix))

        val first = herdr.probe()
        assertTrue(first.availability.toString(), first.availability is MuxAvailability.Available)
        println("PASS · 探测：${(first.availability as MuxAvailability.Available).version}，会话 ${first.listing!!.sessions.map { "${it.name}(${if (it.running) "running" else "stopped"})" }}")
        try {
            herdr.create("x")
            fail("herdr 不能后台创建")
        } catch (e: MuxException) {
            println("PASS · 后台新建被拒：${e.message}")
        }

        // 终端里新建并进入
        val name = "fp-it-h-$tag"
        val screen = Screen()
        val shell = SshShellSession(conn, command = { prefix + herdr.attachCommand(name, create = true) })
        shell.connect(120, 40, screen)
        waitFor("herdr 在终端里新建 $name", 20_000) { herdr.session(name)?.running == true }
        val s = herdr.session(name)!!
        assertTrue(s.directory!!.endsWith("/sessions/$name"))
        assertFalse("运行中的 herdr 会话不能改名", s.renamable)
        println("PASS · 终端内新建 $name：running，session_dir=${s.directory}")

        // 关闭终端只断开客户端，会话继续运行
        shell.close()
        Thread.sleep(1000)
        assertTrue(herdr.session(name)!!.running)
        println("PASS · 关闭终端后 $name 仍在运行")

        // 停止 → 已停止的可以改名 → 恢复（接入）→ 结束
        herdr.stop(name)
        assertTrue(herdr.session(name)!!.renamable)
        val renamed = "fp-it-hr-$tag"
        herdr.rename(name, renamed)
        assertEquals(null, herdr.session(name))
        assertFalse(herdr.session(renamed)!!.running)
        println("PASS · 停止后重命名 $name → $renamed")
        try {
            herdr.rename("default", "x")
            fail("default 不能改名")
        } catch (e: MuxException) {
            println("PASS · default 会话不可重命名：${e.message}")
        }

        val resume = SshShellSession(conn, command = { prefix + herdr.attachCommand(renamed) })
        resume.connect(120, 40, Screen())
        waitFor("恢复 $renamed", 20_000) { herdr.session(renamed)?.running == true }
        resume.close()
        println("PASS · 接入已停止的 $renamed：恢复为 running")

        herdr.kill(herdr.session(renamed)!!)
        assertEquals(null, herdr.session(renamed))
        println("PASS · 结束 $renamed（stop + delete），列表里已没有")
    }
}
