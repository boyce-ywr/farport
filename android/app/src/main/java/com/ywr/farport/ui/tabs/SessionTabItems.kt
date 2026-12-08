package com.ywr.farport.ui.tabs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import com.ywr.farport.R
import com.ywr.farport.core.base.tx
import com.ywr.farport.core.session.SessionState
import com.ywr.farport.data.HostProfile
import com.ywr.farport.feature.remote.RemoteState
import com.ywr.farport.session.ActiveSession

/** 「user@host[:port]」：只在面板元信息、复制地址里用，不进标签。端口是协议默认值时省略。 */
fun hostAddress(h: HostProfile): String {
    val user = h.username.trim()
    val base = if (user.isEmpty()) h.host else "$user@${h.host}"
    return if (h.port == h.protocol.defaultPort) base else "$base:${h.port}"
}

/**
 * 把开着的会话变成标签：类型、名字（别名 → 主机名 → 本机终端，同名加序号）、状态（跟着会话的状态流变）。
 * 顺序同 [sessions]（打开的先后）。
 */
@Composable
fun sessionTabItems(sessions: List<ActiveSession>, hostOf: (String) -> HostProfile?): List<TabItem> {
    val raw = sessions.map { s ->
        key(s.id) {
            val host = s.hostId?.let(hostOf)
            val (status, text) = liveStatus(s)
            val kind = if (s is ActiveSession.Remote) SessionKind.Remote else SessionKind.Terminal
            // 主机已被删 / 临时连接：退回到会话自己的名字；本机 shell（没有 hostId 的终端）用「本地 shell」
            val fallback = when (s) {
                is ActiveSession.Remote -> s.desktop.displayName
                is ActiveSession.Terminal -> if (s.hostId == null) null else s.displayName
            }
            TabItem(
                id = s.id,
                kind = kind,
                // 接在 tmux / herdr 会话上的终端：名字后面带会话名（「devbox · work」），同一台机器的几个会话分得清
                name = SessionLabels.base(host?.name, host?.host, tx(R.string.local_shell), fallback) +
                    ((s as? ActiveSession.Terminal)?.mux?.let { " · " + it.session }.orEmpty()),
                status = status,
                statusText = text,
                address = host?.let { h ->
                    if (s is ActiveSession.Remote) h.protocol.label + " · " + hostAddress(h) else hostAddress(h)
                },
                hasHost = host != null,
            )
        }
    }
    val names = SessionLabels.disambiguate(raw.map { it.name })
    return raw.mapIndexed { i, t -> if (t.name == names[i]) t else t.copy(name = names[i]) }
}

@Composable
private fun liveStatus(s: ActiveSession): Pair<SessionStatus, String> = when (s) {
    is ActiveSession.Terminal -> {
        val state by s.controller.session.state.collectAsState()
        SessionStatuses.of(state) to when (val st = state) {
            SessionState.Connected -> tx(R.string.state_connected)
            is SessionState.Connecting -> st.step
            SessionState.Idle -> tx(R.string.state_preparing)
            is SessionState.Disconnected -> st.reason ?: tx(R.string.state_ended)
            SessionState.Closed -> tx(R.string.state_closed)
        }
    }
    is ActiveSession.Remote -> {
        val state by s.desktop.state.collectAsState()
        SessionStatuses.of(state) to when (val st = state) {
            is RemoteState.Connected -> tx(R.string.state_connected)
            is RemoteState.Connecting -> st.step
            is RemoteState.Disconnected -> st.reason
            RemoteState.Closed -> tx(R.string.state_closed)
        }
    }
}
