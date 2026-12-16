package com.ywr.farport.session

import com.ywr.farport.core.base.tx
import com.ywr.farport.R
import android.content.Context
import com.ywr.farport.core.creds.CredentialStore
import com.ywr.farport.core.creds.getString
import com.ywr.farport.core.files.SftpBackend
import com.ywr.farport.core.ssh.KnownHosts
import com.ywr.farport.core.ssh.SshAuth
import com.ywr.farport.core.ssh.SshConnection
import com.ywr.farport.core.ssh.SshShellSession
import com.ywr.farport.core.ssh.HostAddress
import com.ywr.farport.core.ssh.SshTarget
import com.ywr.farport.data.AuthMethod
import com.ywr.farport.data.HostProfile
import com.ywr.farport.data.Protocol
import com.ywr.farport.data.KeyRepository
import com.ywr.farport.data.Settings
import com.ywr.farport.data.routeOf
import com.ywr.farport.feature.terminal.LocalShellSession
import com.ywr.farport.feature.terminal.TerminalController
import com.ywr.farport.feature.terminal.TerminalInput
import com.ywr.farport.feature.terminal.TerminalViewState
import com.ywr.farport.core.rdp.RdpConfig
import com.ywr.farport.core.rdp.RdpLibrary
import com.ywr.farport.core.rdp.RdpSecurity
import com.ywr.farport.feature.remote.RdpRemote
import com.ywr.farport.feature.remote.RdpSecrets
import com.ywr.farport.feature.remote.RemoteDesktop
import com.ywr.farport.feature.remote.RemoteLink
import com.ywr.farport.feature.remote.RemotePrefs
import com.ywr.farport.feature.remote.RemoteQuality
import com.ywr.farport.feature.remote.RemoteRoute
import com.ywr.farport.feature.remote.RemoteSession
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.ywr.farport.feature.remote.VncRemote
import com.ywr.farport.feature.remote.VncSecrets
import android.os.Build
import com.ywr.farport.core.base.NetRoute
import com.ywr.farport.core.base.WpLog
import com.ywr.farport.core.mux.MuxAttachment
import com.ywr.farport.core.mux.MuxExec
import com.ywr.farport.core.mux.MuxException
import com.ywr.farport.core.mux.MuxKind
import com.ywr.farport.core.mux.MuxOpenFlow
import com.ywr.farport.core.mux.MuxOpenProbe
import com.ywr.farport.core.mux.MuxResult
import com.ywr.farport.core.ssh.SshConnectException
import com.ywr.farport.core.mux.MuxService
import com.ywr.farport.core.mux.MuxShellMemo
import com.ywr.farport.core.mux.MuxShells
import java.time.Duration
import java.io.File
import java.util.UUID

/** 一个开着的会话：终端，或远程桌面（VNC / RDP）。会话标签条与首页按同一个列表展示。 */
sealed class ActiveSession(val id: String, val hostId: String?) {
    abstract val displayName: String

    /** [mux] 非空 = 这个终端接在远端的 tmux / herdr 会话上（重连时回到同一个会话）。 */
    class Terminal(id: String, hostId: String?, val controller: TerminalController, mux: MuxAttachment? = null) : ActiveSession(id, hostId) {
        /** 会话在 App 里被改名时跟着改（重连接的是新名字）。 */
        @Volatile var mux: MuxAttachment? = mux
            internal set
        val input = TerminalInput(controller)
        val viewState = TerminalViewState()

        /** 回形针 / 粘贴图片的上传（经这个会话那条 SSH 连接的 SFTP）。 */
        val uploads = TerminalUploads()
        override val displayName: String get() = controller.session.displayName
    }

    class Remote(id: String, hostId: String?, val session: RemoteSession) : ActiveSession(id, hostId) {
        val desktop: RemoteDesktop get() = session.desktop
        override val displayName: String get() = desktop.protocolLabel + " · " + desktop.displayName
    }
}

/**
 * 进程级的会话表。会话不跟 Activity 走：退到后台时由 [SessionService] 前台服务保活。
 *
 * M2 起每台主机只有**一条共享的 SSH 连接**（[SshConnection]）：这台主机上开的所有终端、
 * 文件管理里的 SFTP 都在它上面各开各的通道，谁都不另外连一次。
 */
class SessionManager(
    private val app: Context,
    private val creds: CredentialStore,
    private val settings: Settings,
    private val keys: KeyRepository,
    val interaction: UiInteraction,
    private val gate: BiometricGate,
) {
    /** 开着的会话 + 谁最近用过（关掉一个之后切到哪个，由它说）。 */
    private val roster = SessionRoster<ActiveSession> { it.id }
    val sessions: List<ActiveSession> get() = roster.open
    val knownHosts = KnownHosts(File(app.filesDir, "known_hosts"))

    private val connections = HashMap<String, Pair<HostProfile, SshConnection>>()

    /** 由 App 注入：当前保存的全部主机（解析跳板链用）。 */
    var allHosts: () -> List<HostProfile> = { emptyList() }

    /** 文件管理那边有几个 SFTP 位置开着（也算「有活动会话」，要保活）。 */
    private var sftpTabs = 0

    fun get(id: String) = roster.get(id)

    /** 切到这个会话看了：记成最近用过的。 */
    fun markViewed(id: String) = roster.touch(id)

    /** 用过的先后名次（越大越近，没记过为 null）：「全部会话」面板组内排序用。 */
    fun recency(id: String): Int? = roster.recency(id)

    /** [hostId] 这台主机（null = 本机 shell）开着的终端里最近用过的那个：列表页「进行中」点一下回到它。 */
    fun latestTerminal(hostId: String?): ActiveSession? = roster.latest { it is ActiveSession.Terminal && it.hostId == hostId }

    /** 远控偏好（指针模式、统计浮层、自动画质、帧率上限、按键映射…）。 */
    val remotePrefs = RemotePrefs(app)

    /** 这台主机开着的远程桌面会话（首页卡片的状态点用）。 */
    fun remoteFor(hostId: String): ActiveSession.Remote? =
        sessions.lastOrNull { it.hostId == hostId && it is ActiveSession.Remote } as? ActiveSession.Remote

    // ── 网络切换（Wi-Fi ↔ 蜂窝、断网恢复）：通知所有远程桌面会话 ──
    private val main = Handler(Looper.getMainLooper())
    private var defaultNetwork: Network? = null
    private var networkLost = false

    init {
        runCatching {
            app.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        main.post {
                            val changed = (defaultNetwork != null && network != defaultNetwork) || networkLost
                            defaultNetwork = network
                            networkLost = false
                            if (changed) {
                                Log.i("WpRemote", "default network changed -> $network")
                                sessions.filterIsInstance<ActiveSession.Remote>().forEach { it.session.onNetworkChanged() }
                            }
                        }
                    }

                    override fun onLost(network: Network) {
                        main.post { if (network == defaultNetwork) networkLost = true }
                    }
                },
            )
        }
    }

    /**
     * 会话内传文件用哪台 SSH 主机：隧道走的那台；否则地址相同的已保存 SSH 主机。没有返回 null。
     */
    fun sshFor(host: HostProfile, all: List<HostProfile>): HostProfile? =
        host.remote.viaHostId?.let(hostLookup) ?: all.firstOrNull { it.protocol == Protocol.Ssh && it.host.equals(host.host, ignoreCase = true) }

    /** RDP 组件（libwaypoint-rdp.so）：APK 内置（正常就用它），或设置里导入的覆盖包。 */
    val rdpLibrary = RdpLibrary(
        baseDir = File(app.filesDir, "rdp"),
        abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a",
        deviceAbis = Build.SUPPORTED_ABIS.toList(),
        // 只在加载失败、要解释原因时才扫 APK（区分「没带 so」和「架构不符」）
        bundledAbis = {
            val info = app.applicationInfo
            RdpLibrary.bundledAbisIn(listOfNotNull(info.sourceDir).plus(info.splitSourceDirs.orEmpty()).map(::File))
        },
    )

    /** 设置页的代理：每次连接时现取当前配置（改了设置不用重启应用）。SSH 与远程桌面共用。 */
    private val proxyRoute = NetRoute.viaProxy { settings.proxy }

    /** 经 [via] 这台 SSH 主机的隧道；[via] 为 null 时直连（开了代理就经代理）。 */
    private fun routeFor(via: HostProfile?): RemoteRoute {
        if (via == null) {
            return RemoteRoute { host, port, _ ->
                val link = proxyRoute.open(host, port)
                RemoteLink(link.host, link.port) { link.close() }
            }
        }
        val conn = connectionFor(via)
        return RemoteRoute { host, port, onStep ->
            val t = conn.openTunnel(host, port, onStep)
            RemoteLink("127.0.0.1", t.localPort) { t.close() }
        }
    }

    private fun via(host: HostProfile): HostProfile? {
        val id = host.remote.viaHostId ?: return null
        val via = hostLookup(id) ?: throw IllegalArgumentException(tx(R.string.the_ssh_host_used_for_the))
        routeOf(host, allHosts()) // 隧道主机的跳板链有问题（成环 / 超长 / 被删）在打开会话前就报
        return via
    }

    /** 由 App 注入：按 id 找主机配置（SessionManager 不持有主机列表）。 */
    var hostLookup: (String) -> HostProfile? = { null }

    private fun savedPassword(host: HostProfile): CharArray? =
        gate.unlocking(tx(R.string.connecting_to_needs_the_saved_password, host.name.ifBlank { host.host })) { creds.getString(host.passwordCredId) }?.toCharArray()

    /**
     * 地址不合法（多行粘贴、夹空格……）就在打开会话之前拦下，弹人话（[IllegalArgumentException] 由调用方弹框），
     * 不让它走到协议层变成「Invalid host pattern char」这种原文。
     */
    private fun checkAddress(host: HostProfile) {
        val bad = HostAddress.parse(host.host) as? HostAddress.Bad ?: return
        throw IllegalArgumentException(tx(R.string.host_address_invalid, host.displayName, bad.message))
    }

    fun openVnc(host: HostProfile): ActiveSession {
        checkAddress(host)
        val via = via(host)
        val desktop = VncRemote(
            displayName = host.name.ifBlank { host.address },
            host = host.host,
            port = host.port,
            ardUser = host.username.ifBlank { null },
            initialQuality = RemoteQuality.parse(host.remote.effectiveQuality(host.protocol), RemoteQuality.High),
            // 经 SSH 隧道时代理用在 SSH 那一段上，隧道里面不再套代理
            route = routeFor(via),
            tunnelled = via != null,
            secrets = object : VncSecrets {
                override fun savedPassword(): CharArray? = savedPassword(host)
            },
            prompts = interaction,
            trustKey = "vnc:${host.id}",
        )
        return addRemote(host.id, desktop)
    }

    /** [screenW]×[screenH]：本机屏幕像素，RDP 分辨率设为「跟随屏幕」时用。 */
    fun openRdp(host: HostProfile, screenW: Int, screenH: Int): ActiveSession {
        checkAddress(host)
        val via = via(host)
        val r = host.remote
        val (w, h) = if (r.width > 0 && r.height > 0) r.width to r.height else maxOf(screenW, screenH) to minOf(screenW, screenH)
        val config = RdpConfig(
            host = host.host, port = host.port, username = host.username, domain = r.domain,
            width = w, height = h, scalePercent = r.scalePercent,
            security = runCatching { RdpSecurity.valueOf(r.security) }.getOrDefault(RdpSecurity.Auto),
        )
        val desktop = RdpRemote(
            displayName = host.name.ifBlank { host.address },
            library = rdpLibrary,
            configDir = File(app.filesDir, "rdp/config"),
            baseConfig = config,
            route = routeFor(via),
            secrets = object : RdpSecrets {
                override fun savedPassword(): CharArray? = savedPassword(host)
            },
            prompts = interaction,
            trustKey = "rdp:${host.id}",
            // D14：RDP 默认「低」（16 位色、不开 GFX）；色深与图形管线由 RdpRemote 按档位换算
            initialQuality = RemoteQuality.parse(r.effectiveQuality(Protocol.Rdp, settings.rdpDefaultQuality), RemoteQuality.Low),
        )
        return addRemote(host.id, desktop)
    }

    private fun addRemote(hostId: String, desktop: RemoteDesktop): ActiveSession {
        val rs = RemoteSession(desktop, hostId, remotePrefs)
        val s = ActiveSession.Remote(UUID.randomUUID().toString(), hostId, rs)
        WpLog.event("session", "open", "kind" to desktop.protocolLabel, "sessions" to sessions.size + 1)
        roster.add(s)
        updateService()
        rs.start()
        return s
    }

    fun openLocal(): ActiveSession {
        val shell = LocalShellSession(File(app.filesDir, "home"), shell = settings.localShell)
        return add(null, TerminalController(shell, settings.scrollbackRows))
    }

    fun openSsh(host: HostProfile): ActiveSession =
        add(host.id, TerminalController(SshShellSession(connectionFor(host)), settings.scrollbackRows))

    /**
     * 接入这台主机上的 tmux / herdr 会话：在共享连接上开一个带 PTY 的 exec 通道跑接入命令（`:core:mux` 生成）。
     * [create] = 新建（tmux `new -As`：有就接入、没有就建；herdr 在终端里跑 `herdr --session`）；
     * [detachOthers] = 接管会话（tmux `attach -d` / `new -AD`，断开其它已附着的客户端）。
     * 关掉标签 / 断线只是这个客户端离开，**会话不会被结束**；重连时同一条命令再跑一次，回到同一个会话。
     * tmux 的「新建」只在第一次连接时用：之后重连用普通接入，会话被别处结束了能报「已不存在」而不是悄悄建一个空的。
     */
    fun openMux(host: HostProfile, kind: MuxKind, name: String, create: Boolean = false, detachOthers: Boolean = false): ActiveSession {
        kind.requireValidName(name)
        var term: ActiveSession.Terminal? = null
        var first = true
        // 每次（重）连时现取：会话被改名后重连接的是新名字；「断开其它客户端」只在第一次接入时用
        val command = {
            val target = term?.mux ?: MuxAttachment(kind, name)
            val creating = create && (first || kind == MuxKind.Herdr)
            muxService(host, kind).attachCommand(target.session, creating, detachOthers && first).also { first = false }
        }
        val shell = SshShellSession(connectionFor(host), command = command)
        return add(host.id, TerminalController(shell, settings.scrollbackRows), MuxAttachment(kind, name)).also { term = it as ActiveSession.Terminal }
    }

    /** 会话页里把 [from] 改名成了 [to]：这台主机上接着它的终端跟着改（标签名、以后重连的目标）。 */
    fun muxRenamed(hostId: String, kind: MuxKind, from: String, to: String) {
        sessions.filterIsInstance<ActiveSession.Terminal>()
            .filter { it.hostId == hostId && it.mux == MuxAttachment(kind, from) }
            .forEach { it.mux = MuxAttachment(kind, to) }
    }

    /**
     * 这台主机上 [kind] 的会话层操作（列、建、改名、结束），命令走共享连接的 exec 通道。阻塞，在后台线程调。
     * 远端是 POSIX sh 还是 Windows PowerShell 由探测定下来，按主机记着（[muxShells]）；还没探过时先看 SSH 服务端标识像不像 Windows。
     */
    fun muxService(host: HostProfile, kind: MuxKind): MuxService {
        val conn = connectionFor(host)
        return MuxService(
            kind,
            MuxExec { command, timeout ->
                // 连接多留一小会儿：换另一种 shell 写法重试、「改名 → 再列一遍」这类连着的几条命令不用每条重新握手
                val lease = conn.acquire()
                try {
                    val r = conn.exec(command, Duration.ofMillis(timeout))
                    MuxResult(r.exitCode, r.stdoutText(), r.stderrText())
                } finally {
                    main.postDelayed({ lease.close() }, MUX_LINGER_MS)
                }
            },
            memo = muxShellFor(host.id),
            hint = { MuxShells.fromServerIdent(conn.serverIdent) },
        )
    }

    /** 每台主机探出来的远端 shell 方言；主机的连接配置变了 / 主机被删就忘掉，下次重新探。 */
    private val muxShells = HashMap<String, MuxShellMemo>()

    @Synchronized
    private fun muxShellFor(hostId: String): MuxShellMemo = muxShells.getOrPut(hostId) { MuxShellMemo() }

    /**
     * 点主机（打开方式是 tmux / herdr）时列会话：复用这台主机已建立的共享连接；没有就建一条，并多留 [WARM_MS]
     * 给随后的接入用（不然列完没人用，连接立刻断开，接入又要重新握手）。列举限时 [MuxOpenFlow.PROBE_TIMEOUT_MS]。
     * 连不上 → [MuxOpenProbe.Unreachable]；超时 / 远端报错 → [MuxOpenProbe.Failed]。阻塞，在后台线程调。
     */
    fun probeForOpen(host: HostProfile, kind: MuxKind): MuxOpenProbe {
        val conn = try {
            connectionFor(host)
        } catch (e: IllegalArgumentException) {
            return MuxOpenProbe.Unreachable(e.message ?: tx(R.string.can_t_connect))
        }
        val lease = try {
            conn.acquire()
        } catch (e: SshConnectException) {
            return MuxOpenProbe.Unreachable(e.message ?: tx(R.string.can_t_connect))
        } catch (e: Exception) {
            return MuxOpenProbe.Unreachable(conn.describe(e))
        }
        main.postDelayed({ lease.close() }, WARM_MS)
        val t0 = android.os.SystemClock.elapsedRealtime()
        return try {
            MuxOpenProbe.of(muxService(host, kind).probe(MuxOpenFlow.PROBE_TIMEOUT_MS))
        } catch (e: MuxException) {
            MuxOpenProbe.Failed(e.message ?: kind.title)
        } catch (e: Exception) {
            val ms = android.os.SystemClock.elapsedRealtime() - t0
            WpLog.event("mux", "open.probe_failed", "kind" to kind.id, "ms" to ms, "error" to e.javaClass.simpleName)
            when {
                !conn.isConnected -> MuxOpenProbe.Unreachable(conn.describe(e))
                ms >= MuxOpenFlow.PROBE_TIMEOUT_MS - 100 -> MuxOpenProbe.Failed(tx(R.string.open_probe_timeout, kind.title, MuxOpenFlow.PROBE_TIMEOUT_MS / 1000.0))
                else -> MuxOpenProbe.Failed(conn.describe(e))
            }
        }
    }

    /** 这台主机上开着的、接在 [kind] 会话 [name] 上的终端（会话页点同一个会话时回到它，不重复开）。 */
    fun muxTerminal(hostId: String, kind: MuxKind, name: String): ActiveSession.Terminal? =
        roster.latest { it is ActiveSession.Terminal && it.hostId == hostId && it.mux == MuxAttachment(kind, name) } as? ActiveSession.Terminal

    private companion object {
        /** 点主机列完会话后，共享连接再留多久给接入用。 */
        const val WARM_MS = 30_000L

        /** 每条会话层命令（列、改名、结束……）跑完后，共享连接再留多久给紧跟着的下一条。 */
        const val MUX_LINGER_MS = 2_000L
    }

    /** 这台主机的 SFTP 后端：复用同一条 SSH 连接。 */
    fun openSftp(host: HostProfile): SftpBackend =
        SftpBackend(connectionFor(host), displayName = host.name.ifBlank { host.address })

    /** 这台 SSH 主机的共享连接（远程开机经它中继发包 / 探测端口时用）。 */
    fun sshConnection(host: HostProfile): SshConnection = connectionFor(host)

    /**
     * 这台 SSH 主机的共享连接。**所有 SSH 连接都从这里建**（终端、SFTP、VNC / RDP 隧道、远程开机的中继与探测），
     * 所以跳板机在这里统一接上：先按配置解析整条跳板链（成环 / 超长 / 跳板被删在这里就报），再从本机这一侧
     * 逐台拿到（或复用）各跳的共享连接，把上一跳交给下一跳。跳板本身也是一台普通的已保存主机，它的连接与
     * 直接打开它的终端 / 文件管理共用。
     *
     * @throws IllegalArgumentException 跳板配置有问题（[com.ywr.farport.core.ssh.JumpChainException] 也是它的子类），消息可直接展示
     */
    @Synchronized
    private fun connectionFor(host: HostProfile): SshConnection {
        checkAddress(host)
        val chain = routeOf(host, allHosts())
        // 递归：跳板的连接同样走这里（同一把锁，可重入），它自己的跳板链也就一并接好了
        val jump = chain.lastOrNull()?.let(::connectionFor)
        connections[host.id]?.let { (profile, conn) ->
            // 主机配置没变、上一跳还是同一条连接就复用；改过地址/认证方式/跳板，或跳板的连接换了，旧连接作废
            // （远程开机配置、打开方式不影响 SSH 连接）
            if (profile.sameConnection(host) && conn.jump === jump) return conn
            conn.close()
            muxShells.remove(host.id)
        }
        val target = SshTarget(host.host, host.port, host.username)
        val conn = SshConnection(
            target, knownHosts, interaction, authProvider = { authFor(host, target) },
            // 有跳板时代理只作用在第一跳上（SshConnection 有 jump 就不用 route）
            route = proxyRoute, jump = jump, label = host.displayName,
        )
        connections[host.id] = host to conn
        return conn
    }

    /** 主机被删除或改动：断开它的共享连接（上面的终端会显示断线，可重连到新配置）。 */
    @Synchronized
    fun forgetHost(hostId: String) {
        connections.remove(hostId)?.second?.close()
        muxShells.remove(hostId)
    }

    /** 在 SSH 后台线程上调用：从 CredentialStore 取凭据；没存密码/口令就弹框问；凭据上着锁就先验证身份。 */
    private fun authFor(host: HostProfile, target: SshTarget): SshAuth {
        val reason = tx(R.string.connecting_to_needs_the_saved_credentials, target)
        return when (host.auth) {
            AuthMethod.Password -> {
                val saved = gate.unlocking(reason) { creds.getString(host.passwordCredId) }?.toCharArray()
                SshAuth.Password(
                    saved ?: interaction.promptPassword(target, tx(R.string.password_for, target))
                        ?: throw IllegalArgumentException(tx(R.string.password_entry_cancelled)),
                )
            }
            AuthMethod.PublicKey -> {
                val entry = host.keyId?.let { id ->
                    keys.get(id) ?: throw IllegalArgumentException(tx(R.string.the_key_this_host_uses_has))
                }
                if (entry != null) {
                    val key = gate.unlocking(reason) { creds.get(entry.privateCredId) }
                        ?: throw IllegalArgumentException(tx(R.string.the_private_key_of_is_missing, entry.name))
                    val passphrase = if (!entry.encrypted) null else {
                        gate.unlocking(reason) { creds.getString(entry.passphraseCredId) }?.toCharArray()
                            ?: interaction.promptPassword(target, tx(R.string.passphrase_for_key, entry.name))
                            ?: throw IllegalArgumentException(tx(R.string.passphrase_entry_cancelled))
                    }
                    SshAuth.PublicKey(key, passphrase)
                } else {
                    val key = gate.unlocking(reason) { creds.get(host.keyCredId) }
                        ?: throw IllegalArgumentException(tx(R.string.no_private_key_has_been_set))
                    SshAuth.PublicKey(key, gate.unlocking(reason) { creds.getString(host.keyPassphraseCredId) }?.toCharArray())
                }
            }
        }
    }

    private fun add(hostId: String?, controller: TerminalController, mux: MuxAttachment? = null): ActiveSession {
        val s = ActiveSession.Terminal(UUID.randomUUID().toString(), hostId, controller, mux)
        WpLog.event("session", "open", "kind" to (mux?.kind?.id ?: if (hostId == null) "local" else "ssh"), "sessions" to sessions.size + 1)
        roster.add(s)
        updateService()
        return s
    }

    /**
     * 关闭一个会话：从列表里拿掉（标签条随之收缩）、断开并释放（还在连接中的一并取消）。
     * 返回关掉的会话与「接下来该看哪个」（剩下的里面最近用过的，没有就是 null）。
     * 幂等：[id] 已经关过了返回 null，什么也不做——连点两次关闭不会多关一个，也不会重复释放。
     */
    fun close(id: String): SessionRoster.Removed<ActiveSession>? {
        val removed = roster.remove(id) ?: return null
        WpLog.event("session", "close", "sessions" to sessions.size)
        when (val s = removed.session) {
            is ActiveSession.Terminal -> s.controller.close()
            // 远程桌面的关闭要等原生线程退出，不放在主线程
            is ActiveSession.Remote -> Thread({ s.session.close() }, "remote-close").start()
        }
        updateService()
        return removed
    }

    fun setSftpTabCount(count: Int) {
        if (count == sftpTabs) return
        sftpTabs = count
        updateService()
    }

    private fun updateService() = SessionService.update(app, sessions.size + sftpTabs)
}
