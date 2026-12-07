package com.ywr.waypoint.session

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import com.ywr.waypoint.core.creds.CredentialStore
import com.ywr.waypoint.core.creds.getString
import com.ywr.waypoint.core.files.SftpBackend
import com.ywr.waypoint.core.ssh.KnownHosts
import com.ywr.waypoint.core.ssh.SshAuth
import com.ywr.waypoint.core.ssh.SshConnection
import com.ywr.waypoint.core.ssh.SshShellSession
import com.ywr.waypoint.core.ssh.SshTarget
import com.ywr.waypoint.data.AuthMethod
import com.ywr.waypoint.data.HostProfile
import com.ywr.waypoint.data.KeyRepository
import com.ywr.waypoint.data.Settings
import com.ywr.waypoint.feature.terminal.LocalShellSession
import com.ywr.waypoint.feature.terminal.TerminalController
import com.ywr.waypoint.feature.terminal.TerminalInput
import com.ywr.waypoint.feature.terminal.TerminalViewState
import java.io.File
import java.util.UUID

class ActiveSession(
    val id: String,
    val hostId: String?,
    val controller: TerminalController,
) {
    val input = TerminalInput(controller)
    val viewState = TerminalViewState()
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
    val sessions = mutableStateListOf<ActiveSession>()
    val knownHosts = KnownHosts(File(app.filesDir, "known_hosts"))

    private val connections = HashMap<String, Pair<HostProfile, SshConnection>>()

    /** 文件管理那边有几个 SFTP 位置开着（也算「有活动会话」，要保活）。 */
    private var sftpTabs = 0

    fun get(id: String) = sessions.firstOrNull { it.id == id }

    fun openLocal(): ActiveSession {
        val shell = LocalShellSession(File(app.filesDir, "home"))
        return add(null, TerminalController(shell, settings.scrollbackRows))
    }

    fun openSsh(host: HostProfile): ActiveSession =
        add(host.id, TerminalController(SshShellSession(connectionFor(host)), settings.scrollbackRows))

    /** 这台主机的 SFTP 后端：复用同一条 SSH 连接。 */
    fun openSftp(host: HostProfile): SftpBackend =
        SftpBackend(connectionFor(host), displayName = host.name.ifBlank { host.address })

    @Synchronized
    private fun connectionFor(host: HostProfile): SshConnection {
        connections[host.id]?.let { (profile, conn) ->
            // 主机配置没变就复用；改过地址/认证方式的话旧连接作废
            if (profile == host) return conn
            conn.close()
        }
        val target = SshTarget(host.host, host.port, host.username)
        val conn = SshConnection(target, knownHosts, interaction, authProvider = { authFor(host, target) })
        connections[host.id] = host to conn
        return conn
    }

    /** 主机被删除或改动：断开它的共享连接（上面的终端会显示断线，可重连到新配置）。 */
    @Synchronized
    fun forgetHost(hostId: String) {
        connections.remove(hostId)?.second?.close()
    }

    /** 在 SSH 后台线程上调用：从 CredentialStore 取凭据；没存密码/口令就弹框问；凭据上着锁就先验证身份。 */
    private fun authFor(host: HostProfile, target: SshTarget): SshAuth {
        val reason = "连接 $target 需要用到保存的凭据"
        return when (host.auth) {
            AuthMethod.Password -> {
                val saved = gate.unlocking(reason) { creds.getString(host.passwordCredId) }?.toCharArray()
                SshAuth.Password(
                    saved ?: interaction.promptPassword(target, "$target 的密码")
                        ?: throw IllegalArgumentException("已取消输入密码"),
                )
            }
            AuthMethod.PublicKey -> {
                val entry = host.keyId?.let { id ->
                    keys.get(id) ?: throw IllegalArgumentException("这台主机用的密钥已经从密钥库里删除了，请重新选择")
                }
                if (entry != null) {
                    val key = gate.unlocking(reason) { creds.get(entry.privateCredId) }
                        ?: throw IllegalArgumentException("密钥库里找不到「${entry.name}」的私钥")
                    val passphrase = if (!entry.encrypted) null else {
                        gate.unlocking(reason) { creds.getString(entry.passphraseCredId) }?.toCharArray()
                            ?: interaction.promptPassword(target, "密钥「${entry.name}」的口令")
                            ?: throw IllegalArgumentException("已取消输入密钥口令")
                    }
                    SshAuth.PublicKey(key, passphrase)
                } else {
                    val key = gate.unlocking(reason) { creds.get(host.keyCredId) }
                        ?: throw IllegalArgumentException("这台主机还没有配置私钥")
                    SshAuth.PublicKey(key, gate.unlocking(reason) { creds.getString(host.keyPassphraseCredId) }?.toCharArray())
                }
            }
        }
    }

    private fun add(hostId: String?, controller: TerminalController): ActiveSession {
        val s = ActiveSession(UUID.randomUUID().toString(), hostId, controller)
        sessions += s
        updateService()
        return s
    }

    fun close(id: String) {
        val s = get(id) ?: return
        sessions.remove(s)
        s.controller.close()
        updateService()
    }

    fun setSftpTabCount(count: Int) {
        if (count == sftpTabs) return
        sftpTabs = count
        updateService()
    }

    private fun updateService() = SessionService.update(app, sessions.size + sftpTabs)
}
