package com.ywr.waypoint.ui

import android.net.Uri
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ywr.waypoint.core.session.SessionState
import com.ywr.waypoint.data.AuthMethod
import com.ywr.waypoint.data.HostProfile
import com.ywr.waypoint.data.Protocol
import com.ywr.waypoint.feature.files.FileTab
import com.ywr.waypoint.feature.files.StorageAccessCard
import com.ywr.waypoint.session.ActiveSession
import com.ywr.waypoint.ui.theme.MonoFamily
import com.ywr.waypoint.ui.theme.WpTheme

/** 一棵用户授权过的目录树（SAF）。 */
class GrantedTree(val uri: Uri, val label: String)

/**
 * 首页 = 连接列表：活动会话、本机（文件 / 授权目录 / 本地 shell）、保存的连接（SSH / VNC / RDP）。
 * 点 SSH 连接进终端会话；每台 SSH 主机右边的「文件」直接开它的 SFTP。
 */
@Composable
fun HomeScreen(
    sessions: List<ActiveSession>,
    fileTabs: List<FileTab>,
    hosts: List<HostProfile>,
    trees: List<GrantedTree>,
    showStoragePrompt: Boolean,
    onOpenSession: (ActiveSession) -> Unit,
    onCloseSession: (ActiveSession) -> Unit,
    onOpenFiles: () -> Unit,
    onCloseFiles: () -> Unit,
    onLocalFiles: () -> Unit,
    onLocalShell: () -> Unit,
    onOpenTree: (GrantedTree) -> Unit,
    onForgetTree: (GrantedTree) -> Unit,
    onConnect: (HostProfile) -> Unit,
    onSftp: (HostProfile) -> Unit,
    onEditHost: (HostProfile?) -> Unit,
    onKeys: () -> Unit,
    onSettings: () -> Unit,
    onStorageGranted: () -> Unit,
    onTreePicked: (Uri) -> Unit,
    onDismissStoragePrompt: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Waypoint 航点", style = MaterialTheme.typography.bodyLarge, color = scheme.onBackground)
                    Text("终端 · 文件 · 密钥", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                TextAction("密钥", onClick = onKeys)
                TextAction("设置", onClick = onSettings)
            }
        }
        if (showStoragePrompt) {
            item {
                StorageAccessCard(
                    onGranted = onStorageGranted,
                    onTreePicked = onTreePicked,
                    onLater = onDismissStoragePrompt,
                    modifier = Modifier.padding(top = 14.dp),
                )
            }
        }
        if (sessions.isNotEmpty() || fileTabs.isNotEmpty()) {
            item { SectionTitle("活动会话") }
            items(sessions, key = { it.id }) { s -> SessionRow(s, { onOpenSession(s) }, { onCloseSession(s) }) }
            if (fileTabs.isNotEmpty()) {
                item(key = "files-session") {
                    ListCard(onClick = onOpenFiles) {
                        StatusDot(WpTheme.extras.chrome.ok)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("文件管理", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
                            Text(
                                fileTabs.joinToString(" · ") { it.backend.displayName },
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextAction("关闭", onClick = onCloseFiles)
                    }
                }
            }
        }

        item { SectionTitle("本机") }
        item {
            ListCard(onClick = onLocalFiles) {
                ProtocolBadge("文件")
                Column(Modifier.weight(1f)) {
                    Text("本机文件", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
                    Text("内部存储 · 全盘浏览与预览", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
        }
        items(trees, key = { "tree:" + it.uri }) { t ->
            ListCard(onClick = { onOpenTree(t) }) {
                ProtocolBadge("目录")
                Column(Modifier.weight(1f)) {
                    Text(t.label, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("已授权的目录（SAF）", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                TextAction("移除") { onForgetTree(t) }
            }
        }
        item {
            ListCard(onClick = onLocalShell) {
                ProtocolBadge("终端")
                Column(Modifier.weight(1f)) {
                    Text("本地 shell", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
                    Text("/system/bin/sh", style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = scheme.onSurfaceVariant)
                }
            }
        }

        item { SectionTitle("连接") }
        items(hosts, key = { it.id }) { h ->
            ListCard(onClick = { onConnect(h) }) {
                ProtocolBadge(h.protocol.label, dimmed = !h.protocol.available)
                Column(Modifier.weight(1f)) {
                    Text(h.name.ifBlank { h.host }, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        h.address + when {
                            h.protocol != Protocol.Ssh -> "  · M3 提供"
                            h.auth == AuthMethod.PublicKey -> "  · 密钥"
                            else -> "  · 密码"
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (h.protocol == Protocol.Ssh) TextAction("文件") { onSftp(h) }
                TextAction("编辑") { onEditHost(h) }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.Center) {
                TextAction("+ 新建连接", emphasized = true) { onEditHost(null) }
            }
        }
    }
}

/** 列表行左边那个等宽的小标签（SSH / VNC / RDP / 文件…），替代图标：信息密度高、不占资源。 */
@Composable
private fun ProtocolBadge(text: String, dimmed: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Text(
        text,
        modifier = Modifier
            .padding(end = 12.dp)
            .width(40.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(scheme.surfaceVariant)
            .padding(vertical = 5.dp),
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
        color = if (dimmed) scheme.onSurfaceVariant else scheme.primary,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        maxLines = 1,
    )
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
