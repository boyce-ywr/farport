package com.ywr.waypoint.ui

import com.ywr.waypoint.core.base.tx
import com.ywr.waypoint.R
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
    localShell: String,
) {
    val scheme = MaterialTheme.colorScheme
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tx(R.string.home_title), style = MaterialTheme.typography.bodyLarge, color = scheme.onBackground)
                    Text(tx(R.string.terminal_remote_desktop_files_keys), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                TextAction(tx(R.string.keys), onClick = onKeys)
                TextAction(tx(R.string.settings), onClick = onSettings)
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
            item { SectionTitle(tx(R.string.active_sessions)) }
            items(sessions, key = { it.id }) { s -> SessionRow(s, { onOpenSession(s) }, { onCloseSession(s) }) }
            if (fileTabs.isNotEmpty()) {
                item(key = "files-session") {
                    ListCard(onClick = onOpenFiles) {
                        StatusDot(WpTheme.extras.chrome.ok)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(tx(R.string.file_manager), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
                            Text(
                                fileTabs.joinToString(" · ") { it.backend.displayName },
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextAction(tx(R.string.close), description = tx(R.string.a11y_close_files), onClick = onCloseFiles)
                    }
                }
            }
        }

        item { SectionTitle(tx(R.string.this_device)) }
        item {
            ListCard(onClick = onLocalFiles) {
                ProtocolBadge(tx(R.string.badge_files))
                Column(Modifier.weight(1f)) {
                    Text(tx(R.string.device_files), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
                    Text(tx(R.string.internal_storage_browse_and_preview_everythi), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
        }
        items(trees, key = { "tree:" + it.uri }) { t ->
            ListCard(onClick = { onOpenTree(t) }, clickLabel = tx(R.string.a11y_open)) {
                ProtocolBadge(tx(R.string.badge_dir))
                Column(Modifier.weight(1f)) {
                    Text(t.label, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(tx(R.string.granted_folder_saf), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                TextAction(tx(R.string.remove), description = tx(R.string.a11y_remove_folder, t.label)) { onForgetTree(t) }
            }
        }
        item {
            ListCard(onClick = onLocalShell) {
                ProtocolBadge(tx(R.string.badge_term))
                Column(Modifier.weight(1f)) {
                    Text(tx(R.string.local_shell), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
                    Text(localShell, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = scheme.onSurfaceVariant)
                }
            }
        }

        item { SectionTitle(tx(R.string.section_connections)) }
        if (hosts.isEmpty()) {
            item(key = "no-hosts") {
                EmptyState(
                    Art.Connections,
                    title = tx(R.string.home_no_connections_title),
                    detail = tx(R.string.home_no_connections_detail),
                )
            }
        }
        items(hosts, key = { it.id }) { h ->
            val hostName = h.name.ifBlank { h.host }
            ListCard(onClick = { onConnect(h) }, clickLabel = tx(R.string.connect)) {
                ProtocolBadge(h.protocol.label)
                Column(Modifier.weight(1f)) {
                    Text(h.name.ifBlank { h.host }, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        h.address + when {
                            h.protocol != Protocol.Ssh && h.remote.viaHostId != null -> tx(R.string.suffix_via_ssh)
                            h.protocol != Protocol.Ssh -> ""
                            h.auth == AuthMethod.PublicKey -> tx(R.string.suffix_key)
                            else -> tx(R.string.suffix_password)
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (h.protocol == Protocol.Ssh) TextAction(tx(R.string.badge_files), description = tx(R.string.a11y_host_files, hostName)) { onSftp(h) }
                TextAction(tx(R.string.edit), description = tx(R.string.a11y_edit_host, hostName)) { onEditHost(h) }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.Center) {
                TextAction(tx(R.string.new_connection), emphasized = true) { onEditHost(null) }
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
    val (dot, label) = sessionStatus(s)
    ListCard(onClick = onOpen, clickLabel = tx(R.string.a11y_open)) {
        StatusDot(dot)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(s.displayName, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextAction(tx(R.string.close), description = tx(R.string.a11y_close_session, s.displayName), onClick = onClose)
    }
}
