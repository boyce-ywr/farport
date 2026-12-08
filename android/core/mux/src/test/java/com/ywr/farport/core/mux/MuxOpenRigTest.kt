package com.ywr.farport.core.mux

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
import org.junit.After
import org.junit.Assert.assertEquals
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
 * 「打开方式」的集成测试：经**真实 OpenSSH**（waypoint-rig，`172.17.0.1:2232`）在独立的 tmux 服务器上造出 0 / 1 / 多个会话，
 * 逐条走点主机的判定（限时 1.5 秒的探测 → [MuxOpenFlow.decide]），新建用 `tmux new -As`（App 同一个 [SshShellSession]、46 列 PTY），
 * 并检查 46 列下状态栏左右都完整。默认跳过；设了环境变量才跑：
 *
 * ```
 * WAYPOINT_RIG=ywr@172.17.0.1:2232 WAYPOINT_RIG_KEY=~/.cache/waypoint-rig/m2_test_key \
 *   ./gradlew :core:mux:testDebugUnitTest --tests '*MuxOpenRigTest*' -i
 * ```
 *
 * tmux 用 `-L farport-open-*` 独立服务器，不碰机器上已有的会话；结束时 kill-server。
 */
class MuxOpenRigTest {
    private lateinit var conn: SshConnection
    private lateinit var rigHost: String
    private lateinit var rigUser: String
    private lateinit var key: ByteArray
    private val tag = UUID.randomUUID().toString().take(6)
    private val socket = "farport-open-$tag"
    private val host = "devbox"
    private val shells = ArrayList<SshShellSession>()

    @Before
    fun connect() {
        val rig = System.getenv("WAYPOINT_RIG")
        val keyPath = System.getenv("WAYPOINT_RIG_KEY")
        assumeTrue("未设置 WAYPOINT_RIG / WAYPOINT_RIG_KEY，跳过", !rig.isNullOrBlank() && !keyPath.isNullOrBlank())
        rigUser = rig!!.substringBefore('@')
        rigHost = rig.substringAfter('@').substringBefore(':')
        val port = rig.substringAfter(':', "22").toInt()
        key = File(keyPath!!.replaceFirst("~", System.getProperty("user.home").orEmpty())).readBytes()
        conn = connection(rigHost, port)
    }

    private fun connection(h: String, port: Int) = SshConnection(
        SshTarget(h, port, rigUser),
        KnownHosts(File.createTempFile("known_hosts", "")),
        object : SshInteraction {
            override fun confirmHostKey(request: HostKeyRequest) = HostKeyDecision.TrustOnce
        },
        authProvider = { SshAuth.PublicKey(key.copyOf()) },
        connectTimeout = Duration.ofSeconds(5),
    )

    @After
    fun cleanUp() {
        if (!::conn.isInitialized) return
        shells.forEach { it.close() }
        runCatching { conn.exec("tmux -L $socket kill-server; rm -f \"\${TMUX_TMPDIR:-/tmp}/tmux-\$(id -u)/$socket\"", Duration.ofSeconds(10)) }
        conn.close()
    }

    private fun exec(prefix: String = ""): MuxExec = MuxExec { command, timeout ->
        val r = conn.exec(prefix + command, Duration.ofMillis(timeout))
        MuxResult(r.exitCode, r.stdoutText(), r.stderrText())
    }

    private fun sh(cmd: String): String = conn.exec(cmd, Duration.ofSeconds(10)).stdoutText().trim()

    private class Screen : ShellOutput {
        private val buf = ByteArrayOutputStream()
        override fun onOutput(data: ByteArray, length: Int) = synchronized(buf) { buf.write(data, 0, length) }
        fun text(): String = synchronized(buf) { buf.toString(Charsets.UTF_8.name()) }
    }

    private fun waitFor(what: String, timeoutMs: Long = 15_000, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > deadline) fail("超时：$what")
            Thread.sleep(150)
        }
    }

    /** App 点主机时的那一步：限时 1.5 秒探测，归类成 [MuxOpenProbe]（与 SessionManager.probeForOpen 同一套归类）。 */
    private fun probeForOpen(service: MuxService, c: SshConnection = conn): MuxOpenProbe {
        try {
            c.acquire().close()
        } catch (e: SshConnectException) {
            return MuxOpenProbe.Unreachable(e.message.orEmpty())
        }
        return try {
            MuxOpenProbe.of(service.probe(MuxOpenFlow.PROBE_TIMEOUT_MS))
        } catch (e: MuxException) {
            MuxOpenProbe.Failed(e.message.orEmpty())
        } catch (e: Exception) {
            MuxOpenProbe.Failed(e.javaClass.simpleName)
        }
    }

    private fun attach(service: MuxService, name: String, create: Boolean, detachOthers: Boolean = false, cols: Int = 46, rows: Int = 20): Pair<SshShellSession, Screen> {
        val screen = Screen()
        val shell = SshShellSession(conn, command = { service.attachCommand(name, create, detachOthers) })
        shells += shell
        shell.connect(cols, rows, screen)
        waitFor("接入 $name") { shell.state.value == SessionState.Connected }
        return shell to screen
    }

    private fun attachedCount(name: String): Int =
        sh("tmux -L $socket list-sessions -F '#{session_name} #{session_attached}' 2>/dev/null").lineSequence()
            .firstOrNull { it.substringBefore(' ') == name }?.substringAfter(' ')?.toIntOrNull() ?: -1

    @Test
    fun openFlowOverRealOpenSsh() {
        val tmux = MuxService(MuxKind.Tmux, exec(), socket)
        val cache = MuxListCache()

        // ── 0 个：问要不要新建，默认名 <主机名>-1 ──
        val t0 = System.currentTimeMillis()
        val empty = probeForOpen(tmux)
        val probeMs = System.currentTimeMillis() - t0
        val ask = MuxOpenFlow.decide(MuxKind.Tmux, empty, null, host)
        assertEquals(MuxOpenStep.AskCreate("$host-1"), ask)
        println("PASS · 0 个会话（${probeMs} ms）：AskCreate(${(ask as MuxOpenStep.AskCreate).suggested})")

        // ── 新建：tmux new -As，46 列 PTY ──
        val name = ask.suggested
        val (first, screen) = attach(tmux, name, create = true)
        waitFor("会话 $name 建出来并附着") { attachedCount(name) == 1 }
        val clients = sh("tmux -L $socket list-clients -F '#{client_width}x#{client_height}'")
        assertEquals("tmux 看到的客户端尺寸 = 我们上报的 46×20", "46x20", clients)
        // pane 里 stty 看到的尺寸：20 行减去状态栏 1 行
        sh("tmux -L $socket send-keys -t '=$name:' 'stty size' Enter")
        waitFor("stty size 输出 19 46") { screen.text().contains("19 46") }
        val left = sh("tmux -L $socket show-options -v -t '=$name:' status-left-length")
        val right = sh("tmux -L $socket show-options -v -t '=$name:' status-right")
        assertEquals("${MuxScripts.STATUS_LEFT_LENGTH}", left)
        assertEquals(MuxScripts.NARROW_STATUS_RIGHT, right)
        waitFor("46 列状态栏左侧完整显示 [$name]") { screen.text().contains("[$name] ") }
        println("PASS · 新建 $name（new -As）：client 46x20、pane stty 19 46；会话级 status-left-length=$left、窄屏 status-right；画面上 [$name] 完整")

        // ── 1 个：直接接入（缓存命中，不再探测）──
        cache.put("h", MuxKind.Tmux, probeForOpen(tmux))
        val one = MuxOpenFlow.decide(MuxKind.Tmux, cache.get("h", MuxKind.Tmux)!!, null, host)
        assertEquals(MuxOpenStep.Attach.Why.Only, (one as MuxOpenStep.Attach).why)
        assertEquals(name, one.session.name)
        println("PASS · 1 个会话：Attach(${one.session.name}, Only)；缓存 30 秒内命中")

        // ── new -As 遇到同名：接入而不是重复建；默认不踢 ──
        val (_, _) = attach(tmux, name, create = true)
        waitFor("同名 new -As 变成第二个客户端") { attachedCount(name) == 2 }
        assertEquals(SessionState.Connected, first.state.value)
        assertEquals(1, tmux.list().sessions.size)
        println("PASS · 同名 new -As：会话仍 1 个、附着 2，原客户端仍在线（默认不踢）")

        // ── 多个 ──
        tmux.create("build")
        tmux.create("logs")
        val many = probeForOpen(tmux)
        val choose = MuxOpenFlow.decide(MuxKind.Tmux, many, MuxMemo(MuxKind.Tmux, "gone", 0), host)
        assertTrue(choose.toString(), choose is MuxOpenStep.Choose)
        choose as MuxOpenStep.Choose
        assertEquals(setOf(name, "build", "logs"), choose.sessions.map { it.name }.toSet())
        assertEquals("$host-2", choose.suggested)
        println("PASS · 多个会话：Choose(${choose.sessions.map { it.name }})，新建默认名 ${choose.suggested}")

        // ── 上次的还在：多个也直接接入 ──
        val lastStep = MuxOpenFlow.decide(MuxKind.Tmux, many, MuxMemo(MuxKind.Tmux, "logs", 0), host)
        assertEquals(MuxOpenStep.Attach.Why.Last, (lastStep as MuxOpenStep.Attach).why)
        assertEquals("logs", lastStep.session.name)
        println("PASS · 上次的 logs 还在：Attach(logs, Last)")

        // ── 接管会话（-d）：其他客户端被踢 ──
        attach(tmux, name, create = false, detachOthers = true)
        waitFor("接管后只剩 1 个客户端") { attachedCount(name) == 1 }
        waitFor("原客户端被断开") { first.state.value is SessionState.Disconnected }
        println("PASS · 接管会话（attach -d）：附着 2 → 1，原客户端 ${first.state.value}")

        // ── 宽屏客户端看到的仍是默认状态栏 ──
        val (_, wide) = attach(tmux, "build", create = false, cols = 120, rows = 20)
        waitFor("120 列客户端是默认右侧格式（带日期）") { Regex("\\d{2}-[A-Z][a-z]{2}-\\d{2}").containsMatchIn(wide.text()) }
        println("PASS · 120 列客户端：右侧仍是 tmux 默认格式（\"主机名\" 时间 日期）")

        // ── 没装 ──
        val home = Files.createTempDirectory("fpopen").toFile()
        try {
            val missing = probeForOpen(MuxService(MuxKind.Tmux, exec("env -i HOME=${home.path} PATH=${home.path} ")))
            assertEquals(MuxOpenStep.Fallback(MuxOpenStep.Fallback.Why.NotInstalled, null), MuxOpenFlow.decide(MuxKind.Tmux, missing, null, host))
            println("PASS · 没装 tmux：Fallback(NotInstalled) → 回退普通 shell")
        } finally {
            home.deleteRecursively()
        }

        // ── 列举失败：远端卡住超过 1.5 秒 ──
        val s0 = System.currentTimeMillis()
        val slow = probeForOpen(MuxService(MuxKind.Tmux, exec("sleep 5; "), socket))
        val slowMs = System.currentTimeMillis() - s0
        val failed = MuxOpenFlow.decide(MuxKind.Tmux, slow, null, host)
        assertEquals(MuxOpenStep.Fallback.Why.ListFailed, (failed as MuxOpenStep.Fallback).why)
        assertTrue("限时 1.5 秒（实际 $slowMs ms）", slowMs < 3_000)
        println("PASS · 列举超时：${slowMs} ms 后 Fallback(ListFailed: ${failed.detail}) → 回退普通 shell")

        // ── 连不上 ──
        val dead = connection(rigHost, 1)
        val unreachable = probeForOpen(MuxService(MuxKind.Tmux, exec(), socket), dead)
        dead.close()
        val un = MuxOpenFlow.decide(MuxKind.Tmux, unreachable, null, host)
        assertEquals(MuxOpenStep.Fallback.Why.Unreachable, (un as MuxOpenStep.Fallback).why)
        println("PASS · 连不上（$rigHost:1）：Fallback(Unreachable: ${un.detail})")
    }
}
