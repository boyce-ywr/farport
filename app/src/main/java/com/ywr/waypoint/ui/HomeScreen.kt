package com.ywr.waypoint.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ywr.waypoint.core.session.SessionState
import com.ywr.waypoint.data.AuthMethod
import com.ywr.waypoint.data.HostProfile
import com.ywr.waypoint.session.ActiveSession
import com.ywr.waypoint.ui.theme.MonoFamily
import com.ywr.waypoint.ui.theme.WpTheme

@Composable
fun HomeScreen(
    sessions: List<ActiveSession>,
    hosts: List<HostProfile>,
    onOpenSession: (ActiveSession) -> Unit,
    onCloseSession: (ActiveSession) -> Unit,
    onLocalShell: () -> Unit,
    onConnect: (HostProfile) -> Unit,
    onEditHost: (HostProfile?) -> Unit,
    onSettings: () -> Unit,
) {
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Waypoint 航点", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                    Text("终端 · M1", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextAction("设置", onClick = onSettings)
            }
        }
        if (sessions.isNotEmpty()) {
            item { SectionTitle("活动会话") }
            items(sessions, key = { it.id }) { s -> SessionRow(s, { onOpenSession(s) }, { onCloseSession(s) }) }
        }
        item { SectionTitle("主机") }
        item {
            ListCard(onClick = onLocalShell) {
                Column(Modifier.weight(1f)) {
                    Text("本地 shell", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                    Text("/system/bin/sh", style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        items(hosts, key = { it.id }) { h ->
            ListCard(onClick = { onConnect(h) }) {
                Column(Modifier.weight(1f)) {
                    Text(h.name.ifBlank { h.host }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        h.address + if (h.auth == AuthMethod.PublicKey) "  · 密钥" else "  · 密码",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextAction("编辑") { onEditHost(h) }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.Center) {
                TextAction("+ 新建 SSH 主机", emphasized = true) { onEditHost(null) }
            }
        }
    }
}

@Composable
private fun SessionRow(s: ActiveSession, onOpen: () -> Unit, onClose: () -> Unit) {
    val state by s.controller.session.state.collectAsState()
    val chrome = WpTheme.extras.chrome
    ListCard(onClick = onOpen) {
        StatusDot(
            when (state) {
                SessionState.Connected -> chrome.ok
                is SessionState.Connecting, SessionState.Idle -> chrome.busy
                else -> chrome.error
            },
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(s.controller.session.displayName, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(
                when (val st = state) {
                    SessionState.Connected -> "已连接"
                    is SessionState.Connecting -> st.step
                    is SessionState.Disconnected -> st.reason ?: "已结束"
                    SessionState.Idle -> "准备中"
                    SessionState.Closed -> "已关闭"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextAction("关闭", onClick = onClose)
    }
}
