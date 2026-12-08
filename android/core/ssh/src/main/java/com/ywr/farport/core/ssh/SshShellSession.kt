package com.ywr.farport.core.ssh

import com.ywr.farport.core.base.tx
import com.ywr.farport.core.session.SessionState
import com.ywr.farport.core.session.ShellOutput
import com.ywr.farport.core.session.ShellSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.apache.sshd.client.channel.PtyCapableChannelSession
import org.apache.sshd.client.session.ClientSession
import org.apache.sshd.common.SshConstants
import java.io.IOException
import java.time.Duration
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * 一个 SSH 交互式 shell（带 PTY）会话。
 *
 * - 连接、主机指纹确认、认证都在 [SshConnection] 里（M2 起可与 SFTP 共用一条连接）
 * - 终端尺寸变化通过 SSH `window-change` 发给远端
 * - 每 [pingInterval] 发一次 `keepalive@openssh.com`，顺带测往返延迟
 */
class SshShellSession(
    private val connection: SshConnection,
    private val pingInterval: Duration = Duration.ofSeconds(5),
    private val termType: String = "xterm-256color",
    /**
     * 非空：不开登录 shell，而是在带 PTY 的 exec 通道里跑它给出的命令（等同 `ssh -t host 命令`），比如接入远端的
     * tmux / herdr 会话（命令由 `:core:mux` 生成）。每次连接 / 重连时现取（会话被改名后重连接的是新名字）；命令退出即会话结束。
     */
    private val command: (() -> String)? = null,
) : ShellSession {

    /** M1 的用法：会话独占一条连接。 */
    constructor(
        target: SshTarget,
        knownHosts: KnownHosts,
        interaction: SshInteraction,
        authProvider: () -> SshAuth,
        connectTimeout: Duration = Duration.ofSeconds(15),
        pingInterval: Duration = Duration.ofSeconds(5),
        termType: String = "xterm-256color",
    ) : this(SshConnection(target, knownHosts, interaction, authProvider, connectTimeout), pingInterval, termType)

    private val target: SshTarget = connection.target
    private val connectTimeout: Duration = Duration.ofSeconds(15)

    override val displayName: String = target.toString()

    private val _state = MutableStateFlow<SessionState>(SessionState.Idle)
    override val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _latency = MutableStateFlow<Int?>(null)
    override val latencyMs: StateFlow<Int?> = _latency.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writer: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ssh-writer-${target.host}").apply { isDaemon = true }
    }

    private class Connection(val lease: SshConnection.Lease, @Volatile var channel: PtyCapableChannelSession? = null) {
        val session: ClientSession get() = lease.session
    }

    @Volatile private var conn: Connection? = null
    private val generation = AtomicInteger()
    @Volatile private var columns = 80
    @Volatile private var rows = 24
    @Volatile private var closed = false

    override fun connect(columns: Int, rows: Int, output: ShellOutput) {
        if (closed) return
        val s = _state.value
        if (s is SessionState.Connecting || s == SessionState.Connected) return
        this.columns = columns
        this.rows = rows
        val gen = generation.incrementAndGet()
        tearDown()
        _state.value = SessionState.Connecting(tx(R.string.ssh_connecting_to, target.host, target.port))
        scope.launch { runConnection(gen, output) }
    }

    private fun current(gen: Int) = gen == generation.get() && !closed

    private fun runConnection(gen: Int, output: ShellOutput) {
        var mine: Connection? = null
        try {
            // 连接与认证交给共享的 SshConnection：已有活连接（比如文件管理正开着 SFTP）就直接复用
            val lease = connection.acquire { step -> if (current(gen)) _state.value = SessionState.Connecting(step) }
            if (!current(gen)) {
                lease.close()
                return
            }
            val session = lease.session
            mine = Connection(lease)
            conn = mine

            _state.value = SessionState.Connecting(tx(R.string.ssh_opening_terminal))
            val cmd = command?.invoke()
            val channel = (if (cmd == null) session.createShellChannel() else session.createExecChannel(cmd).apply { isUsePty = true }).apply {
                ptyType = termType
                ptyColumns = columns
                ptyLines = rows
                isRedirectErrorStream = true
            }
            channel.open().verify(connectTimeout)
            mine.channel = channel
            if (!current(gen)) return
            // 打开期间如果尺寸变了，补发一次
            if (channel.ptyColumns != columns || channel.ptyLines != rows) {
                runCatching { channel.sendWindowChange(columns, rows) }
            }
            _state.value = SessionState.Connected
            startPing(gen, session)

            val input = channel.invertedOut
            val buf = ByteArray(32 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0 || !current(gen)) break
                if (n > 0) output.onOutput(buf, n)
            }
            if (current(gen)) {
                val exit = channel.exitStatus
                _state.value = SessionState.Disconnected(
                    when {
                        exit == null -> if (session.isOpen) tx(R.string.ssh_the_remote_side_closed_the_terminal)
                        // 经跳板时，先看是不是哪台跳板断了（「跳板 A 断开」比「网络中断」有用得多）
                        else connection.disconnectReason() ?: tx(R.string.ssh_network_interrupted_or_the_server_disconnect)
                        exit == 0 -> null
                        else -> tx(R.string.ssh_remote_shell_exited_code, exit)
                    },
                )
            }
        } catch (e: Exception) {
            if (current(gen)) _state.value = SessionState.Disconnected(describe(e))
        } finally {
            // 这一轮的通道和使用权无论如何都要收掉（即使期间已经被新一轮 connect 顶替）
            mine?.let(::closeConnection)
        }
    }

    private fun startPing(gen: Int, session: ClientSession) {
        scope.launch {
            while (isActive && current(gen) && session.isOpen) {
                val t0 = System.nanoTime()
                try {
                    val buf = session.createBuffer(SshConstants.SSH_MSG_GLOBAL_REQUEST)
                    buf.putString(KEEPALIVE)
                    buf.putBoolean(true)
                    // OpenSSH 对未知全局请求回 REQUEST_FAILURE（MINA 返回 null），同样算一次往返
                    session.request(KEEPALIVE, buf, PING_TIMEOUT_MS)
                    if (current(gen)) _latency.value = ((System.nanoTime() - t0) / 1_000_000).toInt()
                } catch (e: Exception) {
                    if (current(gen)) _latency.value = null
                }
                delay(pingInterval.toMillis())
            }
        }
    }

    override fun write(data: ByteArray, offset: Int, length: Int) {
        val channel = conn?.channel ?: return
        if (length <= 0) return
        val copy = data.copyOfRange(offset, offset + length)
        writer.execute {
            try {
                val out = channel.invertedIn
                out.write(copy)
                out.flush()
            } catch (_: IOException) {
                // 断线由读循环负责上报
            }
        }
    }

    override fun resize(columns: Int, rows: Int) {
        if (columns == this.columns && rows == this.rows) return
        this.columns = columns
        this.rows = rows
        val channel = conn?.channel ?: return
        writer.execute { runCatching { channel.sendWindowChange(columns, rows) } }
    }

    override fun close() {
        if (closed) return
        closed = true
        generation.incrementAndGet()
        tearDown()
        _state.value = SessionState.Closed
        scope.cancel()
        writer.shutdown()
    }

    private fun tearDown() {
        conn?.let(::closeConnection)
    }

    private fun closeConnection(c: Connection) {
        if (conn === c) {
            conn = null
            _latency.value = null
        }
        runCatching { c.channel?.close(true) }
        // 归还使用权；没有别的使用方（SFTP 等）时连接随之关闭
        c.lease.close()
    }

    private fun describe(e: Throwable): String = connection.describe(e)

    private companion object {
        const val KEEPALIVE = "keepalive@openssh.com"
        const val PING_TIMEOUT_MS = 10_000L
    }
}
