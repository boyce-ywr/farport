package com.ywr.farport.core.ssh

import com.ywr.farport.core.base.NetErrors
import com.ywr.farport.core.base.tx
import com.ywr.farport.core.base.NetLink
import com.ywr.farport.core.base.NetRoute
import com.ywr.farport.core.base.ProxyException
import com.ywr.farport.core.base.WpLog
import org.apache.sshd.client.channel.ClientChannelEvent
import org.apache.sshd.common.kex.KexProposalOption
import org.apache.sshd.client.keyverifier.ServerKeyVerifier
import org.apache.sshd.client.session.ClientSession
import org.apache.sshd.common.AttributeRepository
import org.apache.sshd.common.SshException
import org.apache.sshd.common.channel.exception.SshChannelOpenException
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.util.net.SshdSocketAddress
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.security.PublicKey
import java.time.Duration
import java.util.EnumSet
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 一条到某台主机的、已认证的 SSH 连接，可被多个使用方共享：终端（shell 通道）、
 * 文件管理（SFTP 子系统）、辅助命令（exec 通道）都在同一条 TCP 连接上各开各的通道。
 *
 * - 使用方通过 [acquire] 拿到一个 [Lease]，用完 `close()`；最后一个 Lease 归还时连接才真正关闭
 * - 连接断了之后再 [acquire] 会重新连接并认证（旧 Lease 归还时不影响新连接）
 * - 主机指纹确认、认证材料获取与 M1 的 [SshShellSession] 行为一致，只是从它里面搬到了这里
 * - **跳板机（ProxyJump）**：给了 [jump] 就不直连 [target]，而是先拿到上一跳的使用权，在它上面开到
 *   [target] 的 `direct-tcpip` 通道再在里面跑这一跳的 SSH（与 MINA 自带 ProxyJump 同法：上一跳会话上起一个
 *   只绑回环的本地转发，每条 TCP 连接底下就是一个 direct-tcpip 通道）。终端、SFTP、[exec]、[openTunnel]、
 *   [probeTcp] 全都经 [acquire] 拿连接，所以不会有人绕过跳板；每一跳各自校验并记录主机指纹
 */
class SshConnection(
    val target: SshTarget,
    private val knownHosts: KnownHosts,
    private val interaction: SshInteraction,
    private val authProvider: () -> SshAuth,
    private val connectTimeout: Duration = Duration.ofSeconds(15),
    /**
     * 实际去连哪里：直连，或经代理的本机转发端口（设置页的代理）。主机指纹始终按 [target] 记，不受它影响。
     * 有 [jump] 时不用它（代理只作用在链路的第一跳上，由第一跳自己的 route 决定）。
     */
    private val route: NetRoute = NetRoute.DIRECT,
    /** 上一跳（跳板）：经它的连接到 [target]。null = 本机直连。 */
    val jump: SshConnection? = null,
    /** 给用户看的名字（一般是主机配置的名字）；「跳板 xxx 断开」这类提示用它。 */
    val label: String = target.toString(),
) {
    /** 本机到 [target] 之间的全部跳板，**从本机这一侧开始**；直连为空。 */
    val jumps: List<SshConnection> = generateSequence(jump) { it.jump }.toList().asReversed()

    init {
        require(jumps.size <= JumpChain.MAX_JUMPS) { tx(R.string.ssh_jump_too_many, JumpChain.MAX_JUMPS) }
    }

    private class Holder(val session: ClientSession, val link: NetLink) {
        var users = 0
    }

    /** 一次使用权。[close] 幂等。 */
    inner class Lease internal constructor(private val holder: Any, val session: ClientSession) : Closeable {
        private val released = AtomicBoolean()
        override fun close() {
            if (released.compareAndSet(false, true)) release(holder as Holder)
        }
    }

    private val connectLock = Any()
    private val stateLock = Any()
    private var current: Holder? = null
    @Volatile private var closed = false
    private var hostKeyRejected = false
    private var onStep: (String) -> Unit = {}

    /** 当前是否有一条活着的连接（不触发连接）。 */
    val isConnected: Boolean
        get() = synchronized(stateLock) { current?.session?.isOpen == true }

    /**
     * 当前连接上服务端自报的标识（`SSH-2.0-OpenSSH_for_Windows_9.5`）；没连着为 null（不触发连接）。
     * 用来猜对面是不是 Windows（远端会话的探测命令要换成 PowerShell 写法）。
     */
    val serverIdent: String?
        get() = synchronized(stateLock) { current?.session?.takeIf { it.isOpen }?.serverVersion }

    /**
     * 阻塞直到拿到一条已认证的连接；已有活连接时直接复用，不会再弹指纹/密码。
     * @param onStep 连接过程中的阶段文案（「认证 xxx」「等待确认主机指纹」），在调用线程上回调
     * @throws SshConnectException 连接或认证失败，[SshConnectException.message] 是可直接展示的中文原因
     */
    fun acquire(onStep: (String) -> Unit = {}): Lease {
        synchronized(connectLock) {
            if (closed) throw SshConnectException(tx(R.string.ssh_the_connection_is_closed))
            synchronized(stateLock) {
                val h = current
                if (h != null && h.session.isOpen && h.session.isAuthenticated) {
                    h.users++
                    return Lease(h, h.session)
                }
                if (h != null && h.users == 0) current = null
            }
            this.onStep = onStep
            hostKeyRejected = false
            var session: ClientSession? = null
            var link: NetLink? = null
            val timer = WpLog.timer()
            try {
                // 地址不合法（多行粘贴、夹空格……）就不往下走：MINA 会把它当 Host 模式校验，报一句用户看不懂的英文
                val host = HostAddress.forConnect(target.host)
                onStep(tx(R.string.ssh_connecting_to, host, target.port))
                link = openLink(host, onStep)
                val verifier = ServerKeyVerifier { _, _, key -> verifyHostKey(key) }
                session = SshEnvironment.client()
                    .connect(
                        target.username, link.host, link.port,
                        AttributeRepository.ofKeyValuePair(SshEnvironment.SESSION_VERIFIER, verifier),
                    )
                    .verify(connectTimeout)
                    .session
                val tcpMs = timer.ms()

                onStep(tx(R.string.ssh_authenticating, target.username))
                val auth = authProvider()
                try {
                    when (auth) {
                        is SshAuth.Password -> session.addPasswordIdentity(String(auth.password))
                        is SshAuth.PublicKey ->
                            session.addPublicKeyIdentity(SshKeys.parsePrivateKey(auth.privateKey, auth.passphrase))
                    }
                } finally {
                    auth.wipe()
                }
                session.auth().verify(Duration.ofSeconds(30))
                if (closed) throw SshConnectException(tx(R.string.ssh_the_connection_is_closed))
                val holder = Holder(session, link).apply { users = 1 }
                synchronized(stateLock) { current = holder }
                WpLog.event(
                    "ssh", "connect",
                    "host" to target.host, "port" to target.port, "user" to target.username,
                    "via" to when {
                        jump != null -> "jump"
                        link.host == dialHost -> "direct"
                        else -> "proxy"
                    },
                    "jumps" to jumps.size,
                    "ms" to timer.ms(), "tcp_ms" to tcpMs,
                    "auth" to if (auth is SshAuth.Password) "password" else "publickey",
                    "kex" to session.getNegotiatedKexParameter(KexProposalOption.ALGORITHMS),
                    "hostkey" to session.getNegotiatedKexParameter(KexProposalOption.SERVERKEYS),
                    "cipher" to session.getNegotiatedKexParameter(KexProposalOption.C2SENC),
                    "mac" to session.getNegotiatedKexParameter(KexProposalOption.C2SMAC),
                    "server" to session.serverVersion,
                )
                return Lease(holder, session)
            } catch (e: Exception) {
                // 先定原因再拆链路：拆链路会归还跳板的使用权，跳板随之关掉，就分不清是不是跳板先断的了
                // 经跳板时目标够不着，表现只是握手读到 EOF；这时再从跳板上单开一个通道问清原因（只在失败时多花这一下）
                val unreachable = if (e is SshConnectException || hostKeyRejected) null else jumpCannotReach()
                val reason = when {
                    e is SshConnectException -> e.message.orEmpty()
                    unreachable != null -> unreachable
                    else -> describe(e, hostKeyRejected)
                }
                val hop = (e as? SshConnectException)?.hop ?: brokenHop() ?: jump?.label?.takeIf { unreachable != null }
                runCatching { session?.close(true) }
                runCatching { link?.close() }
                WpLog.event(
                    "ssh", "connect.failed",
                    "host" to target.host, "port" to target.port, "user" to target.username, "ms" to timer.ms(),
                    "error" to generateSequence<Throwable>(e) { it.cause }.last().javaClass.simpleName, "reason" to reason,
                    "hop" to (hop ?: "-"),
                )
                if (e is SshConnectException) throw e
                throw SshConnectException(reason, e, hop)
            } finally {
                this.onStep = {}
                jumpLease = null
            }
        }
    }

    /** 实际去连的主机名：[target] 的地址规范化后（去首尾空白、IPv6 去方括号）；不合法时原样（[acquire] 会先拦下）。 */
    private val dialHost: String
        get() = (HostAddress.parse(target.host) as? HostAddress.Ok)?.host ?: target.host

    /** 建链过程中借着的上一跳使用权（只在 [acquire] 里、持 connectLock 时读写）；失败时诊断用。 */
    private var jumpLease: Lease? = null

    /**
     * 到 [target] 的 TCP 链路：没有跳板走 [route]；有跳板就借上一跳的连接，在它上面起一个只绑回环的本地转发——
     * 本机这一跳的 SSH 连上去时，上一跳替它开 `direct-tcpip` 通道到 [target]。
     * 上一跳自己连不上时抛 [SshConnectException]，[SshConnectException.hop] 指明是哪一跳。
     */
    private fun openLink(host: String, onStep: (String) -> Unit): NetLink {
        val j = jump ?: return route.open(host, target.port)
        val lease = try {
            j.acquire(onStep)
        } catch (e: SshConnectException) {
            // 更靠近本机的那一跳已经认领了失败（hop 非空）就原样上抛，不要再套一层
            if (e.hop != null) throw e
            throw SshConnectException(tx(R.string.ssh_jump_failed, j.label, e.message.orEmpty()), e, j.label)
        }
        try {
            onStep(tx(R.string.ssh_jump_via, j.label, host, target.port))
            val local = lease.session.startLocalPortForwarding(LOOPBACK_ANY, SshdSocketAddress(host, target.port))
            jumpLease = lease
            return NetLink("127.0.0.1", local.port) {
                runCatching { lease.session.stopLocalPortForwarding(local) }
                lease.close()
            }
        } catch (e: Exception) {
            val why = if (!lease.session.isOpen) tx(R.string.ssh_jump_disconnected, j.label)
            else tx(R.string.ssh_jump_failed, j.label, e.message ?: e.javaClass.simpleName)
            lease.close()
            throw SshConnectException(why, e, j.label)
        }
    }

    /**
     * 经跳板建链失败后的诊断：上一跳还在的话，单开一个 `direct-tcpip` 通道到 [target]，打不开就说明是跳板够不着目标，
     * 返回「跳板 X 连不到 host:port（原因）」；能打开（问题不在这一段）或上一跳已断返回 null。
     */
    private fun jumpCannotReach(): String? {
        val j = jump ?: return null
        val session = jumpLease?.session?.takeIf { it.isOpen } ?: return null
        return try {
            session.createDirectTcpipChannel(LOOPBACK_ANY, SshdSocketAddress(dialHost, target.port))
                .use { it.open().verify(connectTimeout) }
            null
        } catch (e: Exception) {
            // 跳板回的原因在 SshChannelOpenException 里（「Connection refused」「No route to host」之类），外面那层只是 future 的套话
            val why = generateSequence<Throwable>(e) { it.cause }.firstOrNull { it is SshChannelOpenException }
                ?: generateSequence<Throwable>(e) { it.cause }.last()
            if (!session.isOpen) null
            else tx(R.string.ssh_jump_cannot_reach, j.label, dialHost, target.port, why.message ?: why.javaClass.simpleName)
        }
    }

    /**
     * 链路上从本机这一侧数第一台已经断开的跳板（它的名字）；都在或没有跳板返回 null。
     * 用来把「目标连接断了」归到真正断掉的那一跳上。
     */
    fun brokenHop(): String? = jumps.firstOrNull { !it.isConnected }?.label

    /** 断线时给用户看的原因：跳板断了就说是哪台跳板断了；否则 null（由调用方说它自己的）。 */
    fun disconnectReason(): String? = brokenHop()?.let { tx(R.string.ssh_jump_disconnected, it) }

    private fun release(holder: Holder) {
        val toClose = synchronized(stateLock) {
            holder.users--
            if (holder.users > 0) return
            if (current === holder) current = null
            holder
        }
        runCatching { toClose.session.close(true) }
        runCatching { toClose.link.close() }
        WpLog.event("ssh", "disconnect", "host" to target.host, "port" to target.port)
    }

    /** 彻底关闭：断开当前连接，之后 [acquire] 一律失败。 */
    fun close() {
        closed = true
        val h = synchronized(stateLock) { current.also { current = null } }
        runCatching { h?.session?.close(true) }
        runCatching { h?.link?.close() }
    }

    private fun verifyHostKey(key: PublicKey): Boolean {
        val match = knownHosts.check(target, key)
        if (match == KnownHosts.Match.Trusted) return true
        val previous = (match as? KnownHosts.Match.Changed)?.previous?.fingerprint
        onStep(tx(R.string.ssh_waiting_for_host_fingerprint_confirmation))
        val decision = interaction.confirmHostKey(
            HostKeyRequest(target, KeyUtils.getKeyType(key), KnownHosts.fingerprintOf(key), previous, jumps.map { it.label }),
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

    /** 把异常翻译成给用户看的一句话。 */
    fun describe(e: Throwable): String = describe(e, false)

    private fun describe(e: Throwable, hostKeyRejected: Boolean): String {
        if (hostKeyRejected) return tx(R.string.ssh_the_host_fingerprint_wasn_t_trusted)
        if (e is SshConnectException) return e.message ?: tx(R.string.ssh_connection_failed)
        disconnectReason()?.let { return it }
        // 代理那一段的失败（代理连不上 / 代理拒绝）有自己的说法，别被下面按根因归成「连接被拒绝（目标主机）」
        generateSequence(e) { it.cause }.firstOrNull { it is ProxyException }?.message?.let { return it }
        val root = generateSequence(e) { it.cause }.last()
        val kind = NetErrors.kind(e)
        return when {
            kind == NetErrors.Kind.UnknownHost -> tx(R.string.ssh_host_not_found, target.host)
            kind == NetErrors.Kind.Refused -> tx(R.string.ssh_connection_refused, target.host, target.port)
            kind == NetErrors.Kind.Unreachable -> tx(R.string.ssh_network_unreachable)
            kind == NetErrors.Kind.Timeout ||
                (e is SshException && e.message?.contains("timeout", true) == true) -> tx(R.string.ssh_connection_timed_out)
            e is IllegalArgumentException -> e.message ?: tx(R.string.ssh_invalid_private_key)
            e.message?.contains("No more authentication methods", true) == true -> tx(R.string.ssh_authentication_failed_wrong_username_passwor)
            else -> e.message ?: root.javaClass.simpleName
        }
    }

    /**
     * 本地端口转发（`ssh -L 127.0.0.1:随机端口:[remoteHost]:[remotePort]`）：VNC / RDP 经这台 SSH 主机进内网用。
     * 返回的 [SshTunnel] 持有一个使用权；关闭隧道即归还（最后一个使用方归还时连接才断）。
     * 只绑定回环地址，本机其它应用也看不到外网。
     */
    fun openTunnel(remoteHost: String, remotePort: Int, onStep: (String) -> Unit = {}): SshTunnel {
        val lease = acquire(onStep)
        try {
            onStep(tx(R.string.ssh_opening_tunnel, remoteHost, remotePort))
            val local = lease.session.startLocalPortForwarding(
                SshdSocketAddress("127.0.0.1", 0),
                SshdSocketAddress(remoteHost, remotePort),
            )
            return SshTunnel(local.port, remoteHost, remotePort) {
                runCatching { lease.session.stopLocalPortForwarding(local) }
                lease.close()
            }
        } catch (e: Exception) {
            lease.close()
            throw SshConnectException(tx(R.string.ssh_failed_to_open_the_tunnel, e.message ?: e.javaClass.simpleName), e)
        }
    }

    /**
     * 经这条连接探测「SSH 主机那一侧」的 [host]:[port] 能不能连上（开一个 direct-tcpip 通道，开成功就立即关掉）。
     * 给 Wake-on-LAN 用：目标在内网、本机够不着时，由网关替我们敲门。连不上 / 超时返回 false；SSH 本身连不上照常抛异常。
     */
    fun probeTcp(host: String, port: Int, timeout: Duration = Duration.ofSeconds(3)): Boolean = acquire().use { lease ->
        try {
            lease.session.createDirectTcpipChannel(SshdSocketAddress("127.0.0.1", 0), SshdSocketAddress(host, port)).use { ch ->
                ch.open().verify(timeout)
                true
            }
        } catch (e: IOException) {
            if (!lease.session.isOpen) throw e
            false
        }
    }

    class ExecResult(val exitCode: Int?, val stdout: ByteArray, val stderr: ByteArray) {
        val ok: Boolean get() = exitCode == 0
        fun stdoutText(): String = String(stdout, Charsets.UTF_8)
        fun stderrText(): String = String(stderr, Charsets.UTF_8)
    }

    /**
     * D8 的「SSH 执行」辅助通道：在同一条连接上开一个 exec 通道跑一条命令，等它结束。
     * 输出各自最多保留 [maxOutputBytes] 字节（超出部分丢弃），避免意外的大输出撑爆内存。
     */
    fun exec(
        command: String,
        timeout: Duration = Duration.ofSeconds(30),
        maxOutputBytes: Int = 1 shl 20,
    ): ExecResult = acquire().use { lease ->
        val out = BoundedOutput(maxOutputBytes)
        val err = BoundedOutput(maxOutputBytes)
        lease.session.createExecChannel(command).use { ch ->
            ch.setOut(out)
            ch.setErr(err)
            ch.open().verify(connectTimeout)
            val events = ch.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), timeout)
            if (ClientChannelEvent.TIMEOUT in events) throw IOException(tx(R.string.ssh_remote_command_timed_out, command))
            ExecResult(ch.exitStatus, out.toByteArray(), err.toByteArray())
        }
    }

    private class BoundedOutput(private val limit: Int) : OutputStream() {
        private val buf = ByteArrayOutputStream()

        @Synchronized
        override fun write(b: Int) {
            if (buf.size() < limit) buf.write(b)
        }

        @Synchronized
        override fun write(b: ByteArray, off: Int, len: Int) {
            val room = limit - buf.size()
            if (room > 0) buf.write(b, off, minOf(len, room))
        }

        @Synchronized
        fun toByteArray(): ByteArray = buf.toByteArray()
    }

    companion object {
        private val LOOPBACK_ANY = SshdSocketAddress("127.0.0.1", 0)

        /** 把任意字符串变成 POSIX shell 里的一个安全参数（单引号包裹）。 */
        fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
    }
}

/** 一条本地端口转发。连到 `127.0.0.1:[localPort]` 就等于连到远端的 [remoteHost]:[remotePort]。[close] 幂等。 */
class SshTunnel internal constructor(
    val localPort: Int,
    val remoteHost: String,
    val remotePort: Int,
    private val onClose: () -> Unit,
) : Closeable {
    private val closed = AtomicBoolean()
    override fun close() {
        if (closed.compareAndSet(false, true)) onClose()
    }
}

/**
 * 连接/认证失败；[message] 可直接给用户看。
 * [hop] = 出问题的那台**跳板**的名字（[SshConnection.label]）；null 表示问题在目标本身（或没有跳板）。
 */
class SshConnectException(message: String, cause: Throwable? = null, val hop: String? = null) : IOException(message, cause)
