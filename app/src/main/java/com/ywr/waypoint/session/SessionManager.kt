package com.ywr.waypoint.session

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import com.ywr.waypoint.core.creds.CredentialStore
import com.ywr.waypoint.core.creds.getString
import com.ywr.waypoint.core.ssh.KnownHosts
import com.ywr.waypoint.core.ssh.SshAuth
import com.ywr.waypoint.core.ssh.SshShellSession
import com.ywr.waypoint.core.ssh.SshTarget
import com.ywr.waypoint.data.AuthMethod
import com.ywr.waypoint.data.HostProfile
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
 */
class SessionManager(
    private val app: Context,
    private val creds: CredentialStore,
    private val settings: Settings,
    val interaction: UiInteraction,
) {
    val sessions = mutableStateListOf<ActiveSession>()
    val knownHosts = KnownHosts(File(app.filesDir, "known_hosts"))

    fun get(id: String) = sessions.firstOrNull { it.id == id }

    fun openLocal(): ActiveSession {
        val shell = LocalShellSession(File(app.filesDir, "home"))
        return add(null, TerminalController(shell, settings.scrollbackRows))
    }

    fun openSsh(host: HostProfile): ActiveSession {
        val target = SshTarget(host.host, host.port, host.username)
        val ssh = SshShellSession(target, knownHosts, interaction, authProvider = { authFor(host, target) })
        return add(host.id, TerminalController(ssh, settings.scrollbackRows))
    }

    /** 在 SSH 后台线程上调用：从 CredentialStore 取凭据；没存密码就弹框问。 */
    private fun authFor(host: HostProfile, target: SshTarget): SshAuth = when (host.auth) {
        AuthMethod.Password -> {
            val saved = creds.getString(host.passwordCredId)?.toCharArray()
            SshAuth.Password(
                saved ?: interaction.promptPassword(target, "$target 的密码")
                    ?: throw IllegalArgumentException("已取消输入密码"),
            )
        }
        AuthMethod.PublicKey -> {
            val key = creds.get(host.keyCredId) ?: throw IllegalArgumentException("这台主机还没有配置私钥")
            SshAuth.PublicKey(key, creds.getString(host.keyPassphraseCredId)?.toCharArray())
        }
    }

    private fun add(hostId: String?, controller: TerminalController): ActiveSession {
        val s = ActiveSession(UUID.randomUUID().toString(), hostId, controller)
        sessions += s
        SessionService.update(app, sessions.size)
        return s
    }

    fun close(id: String) {
        val s = get(id) ?: return
        sessions.remove(s)
        s.controller.close()
        SessionService.update(app, sessions.size)
    }
}
