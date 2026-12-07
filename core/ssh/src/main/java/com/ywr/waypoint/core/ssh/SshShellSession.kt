package com.ywr.waypoint.core.ssh

import com.ywr.waypoint.core.session.SessionState
import com.ywr.waypoint.core.session.ShellOutput
import com.ywr.waypoint.core.session.ShellSession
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
import org.apache.sshd.client.channel.ChannelShell
import org.apache.sshd.client.keyverifier.ServerKeyVerifier
import org.apache.sshd.client.session.ClientSession
import org.apache.sshd.common.AttributeRepository
import org.apache.sshd.common.SshConstants
import org.apache.sshd.common.SshException
import org.apache.sshd.common.config.keys.KeyUtils
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.PublicKey
import java.time.Duration
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * 一个 SSH 交互式 shell（带 PTY）会话。
 *
 * - 主机指纹：首次连接交给 [SshInteraction.confirmHostKey]，确认后写进 [KnownHosts]；指纹变化同样弹出（附旧指纹）
 * - 认证材料每次 connect 时通过 [authProvider] 现取，用完即清
 * - 终端尺寸变化通过 SSH `window-change` 发给远端
 * - 每 [pingInterval] 发一次 `keepalive@openssh.com`，顺带测往返延迟
 */
class SshShellSession(
    private val target: SshTarget,
    private val knownHosts: KnownHosts,
    private val interaction: SshInteraction,
    private val authProvider: () -> SshAuth,
    private val connectTimeout: Duration = Duration.ofSeconds(15),
    private val pingInterval: Duration = Duration.ofSeconds(5),
    private val termType: String = "xterm-256color",
) : ShellSession {

    override val displayName: String = target.toString()

    private val _state = MutableStateFlow<SessionState>(SessionState.Idle)
    override val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _latency = MutableStateFlow<Int?>(null)
    override val latencyMs: StateFlow<Int?> = _latency.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writer: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ssh-writer-${target.host}").apply { isDaemon = true }
    }

    private class Connection(val session: ClientSession, @Volatile var channel: ChannelShell? = null)

    @Volatile private var conn: Connection? = null
    private val generation = AtomicInteger()
    @Volatile private var columns = 80
    @Volatile private var rows = 24
    @Volatile private var closed = false
    @Volatile private var hostKeyRejected = false

    override fun connect(columns: Int, rows: Int, output: ShellOutput) {
        if (closed) return
        val s = _state.value
        if (s is SessionState.Connecting || s == SessionState.Connected) return
        this.columns = columns
        this.rows = rows
        val gen = generation.incrementAndGet()
        tearDown()
        _state.value = SessionState.Connecting("连接 ${target.host}:${target.port}")
        scope.launch { runConnection(gen, output) }
    }

    private fun current(gen: Int) = gen == generation.get() && !closed

    private fun runConnection(gen: Int, output: ShellOutput) {
        hostKeyRejected = false
        try {
            val verifier = ServerKeyVerifier { _, _, key -> verifyHostKey(key) }
            val session = SshEnvironment.client()
                .connect(
                    target.username, target.host, target.port,
                    AttributeRepository.ofKeyValuePair(SshEnvironment.SESSION_VERIFIER, verifier),
                )
                .verify(connectTimeout)
                .session
            if (!current(gen)) {
                session.close(true)
                return
            }
            conn = Connection(session)

            _state.value = SessionState.Connecting("认证 ${target.username}")
            val auth = authProvider()
            try {
                when (auth) {
                    is SshAuth.Password -> session.addPasswordIdentity(String(auth.password))
                    is SshAuth.PublicKey -> session.addPublicKeyIdentity(SshKeys.parsePrivateKey(auth.privateKey, auth.passphrase))
                }
            } finally {
                auth.wipe()
            }
            session.auth().verify(Duration.ofSeconds(30))
            if (!current(gen)) return

            _state.value = SessionState.Connecting("打开终端")
            val channel = session.createShellChannel().apply {
                ptyType = termType
                ptyColumns = columns
                ptyLines = rows
                isRedirectErrorStream = true
            }
            channel.open().verify(connectTimeout)
            conn?.channel = channel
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
                        exit == null -> if (session.isOpen) "远端关闭了终端" else "网络中断或服务端断开"
                        exit == 0 -> null
                        else -> "远端 shell 退出（code $exit）"
                    },
                )
            }
        } catch (e: Exception) {
            if (current(gen)) _state.value = SessionState.Disconnected(describe(e))
        } finally {
            if (current(gen)) tearDown()
        }
    }

    private fun verifyHostKey(key: PublicKey): Boolean {
        val match = knownHosts.check(target, key)
        if (match == KnownHosts.Match.Trusted) return true
        val previous = (match as? KnownHosts.Match.Changed)?.previous?.fingerprint
        _state.value = SessionState.Connecting("等待确认主机指纹")
        val decision = interaction.confirmHostKey(
            HostKeyRequest(target, KeyUtils.getKeyType(key), KnownHosts.fingerprintOf(key), previous),
        )
        return when (decision) {
            HostKeyDecision.TrustAndSave -> {
                knownHosts.save(target, key)
                true
            }
            HostKeyDecision.TrustOnce -> true
            HostKeyDecision.Reject -> {
                hostKeyRejected = true
                false
            }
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
        val c = conn ?: return
        conn = null
        _latency.value = null
        runCatching { c.channel?.close(true) }
        runCatching { c.session.close(true) }
    }

    private fun describe(e: Throwable): String {
        if (hostKeyRejected) return "主机指纹未被信任，已断开"
        val root = generateSequence(e) { it.cause }.last()
        return when {
            root is UnknownHostException -> "找不到主机 ${target.host}"
            root is ConnectException -> "连接被拒绝（${target.host}:${target.port}）"
            root is NoRouteToHostException -> "网络不可达"
            root is SocketTimeoutException || root is TimeoutException ||
                (e is SshException && e.message?.contains("timeout", true) == true) -> "连接超时"
            e is IllegalArgumentException -> e.message ?: "私钥无效"
            e.message?.contains("No more authentication methods", true) == true -> "认证失败（用户名、密码或密钥不对）"
            else -> e.message ?: root.javaClass.simpleName
        }
    }

    private companion object {
        const val KEEPALIVE = "keepalive@openssh.com"
        const val PING_TIMEOUT_MS = 10_000L
    }
}
