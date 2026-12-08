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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.ywr.waypoint.data.HostUsage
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import com.ywr.waypoint.core.wol.WakeState
import kotlinx.coroutines.delay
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
    usage: HostUsage,
    /** 这台主机开着的远程桌面 / 终端会话的状态色；没开着为 null。 */
    hostStatus: @Composable (HostProfile) -> Color?,
    onDuplicateHost: (HostProfile) -> Unit,
    onDeleteHost: (HostProfile) -> Unit,
    onWake: (HostProfile) -> Unit,
    /** 远程开机：每台主机正在进行 / 刚结束的唤醒状态（状态条画在卡片下面）。 */
    wakeStates: Map<String, WakeState>,
    wakeClock: () -> Long,
    onCancelWake: (HostProfile) -> Unit,
    onDismissWake: (HostProfile) -> Unit,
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

        // ── 连接（放在「本机」前面）：置顶 → 最近使用 → 其他；长按出快捷菜单 ──
        if (hosts.isEmpty()) {
            item { SectionTitle(tx(R.string.section_connections)) }
            item(key = "no-hosts") {
                EmptyState(
                    Art.Connections,
                    title = tx(R.string.home_no_connections_title),
                    detail = tx(R.string.home_no_connections_detail),
                )
            }
        }
        val sorted = usage.sorted(hosts)
        val anyUsed = sorted.any { usage.isPinned(it.id) || usage.lastUsed(it.id) > 0 }
        val groups = listOf(
            "pinned" to sorted.filter { usage.isPinned(it.id) },
            "recent" to sorted.filter { !usage.isPinned(it.id) && usage.lastUsed(it.id) > 0 },
            "other" to sorted.filter { !usage.isPinned(it.id) && usage.lastUsed(it.id) == 0L },
        )
        for ((group, list) in groups) {
            if (list.isEmpty()) continue
            item(key = "title:$group") {
                SectionTitle(
                    when (group) {
                        "pinned" -> tx(R.string.section_pinned)
                        "recent" -> tx(R.string.section_recent)
                        else -> tx(if (anyUsed) R.string.section_other_connections else R.string.section_connections)
                    },
                )
            }
            items(list, key = { it.id }) { h ->
              Column {
                HostCard(
                    h, usage, hostStatus(h),
                    onConnect = { onConnect(h) }, onSftp = { onSftp(h) }, onEdit = { onEditHost(h) },
                    onDuplicate = { onDuplicateHost(h) }, onDelete = { onDeleteHost(h) }, onWake = { onWake(h) },
                )
                wakeStates[h.id]?.let { st ->
                    WakeStatusBar(
                        st, wakeClock,
                        onCancel = { onCancelWake(h) }, onRetry = { onWake(h) },
                        onConnect = { onConnect(h) }, onDismiss = { onDismissWake(h) },
                    )
                }
              }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.Center) {
                TextAction(tx(R.string.new_connection), emphasized = true) { onEditHost(null) }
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
        item { Spacer(Modifier.height(16.dp)) }
    }
}

/** 「3 分钟前」「昨天」这类相对时间。 */
private fun relativeTime(at: Long, now: Long = System.currentTimeMillis()): String {
    val d = (now - at).coerceAtLeast(0) / 1000
    return when {
        d < 60 -> tx(R.string.rel_just_now)
        d < 3600 -> tx(R.string.rel_minutes_ago, (d / 60).toInt())
        d < 86400 -> tx(R.string.rel_hours_ago, (d / 3600).toInt())
        d < 2 * 86400 -> tx(R.string.rel_yesterday)
        d < 30 * 86400 -> tx(R.string.rel_days_ago, (d / 86400).toInt())
        else -> tx(R.string.rel_long_ago)
    }
}

/**
 * 连接卡片：类型徽标（ssh / vnc / rdp）、名字、状态点（开着会话时：绿 = 已连接、琥珀 = 连接中、红 = 断开）、
 * 地址与最近使用时间；点一下连接，长按出快捷菜单（连接 / 编辑 / 复制 / 置顶 / 远程开机 / 删除）。
 * 「编辑」仍在行内（M4 的无障碍约定：每个动作都有可点的目标与读屏说明）。
 */
@Composable
private fun HostCard(
    h: HostProfile,
    usage: HostUsage,
    status: Color?,
    onConnect: () -> Unit,
    onSftp: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onWake: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val hostName = h.name.ifBlank { h.host }
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    Box {
        ListCard(
            onClick = onConnect, clickLabel = tx(R.string.connect),
            onLongClick = { menu = true }, onLongClickLabel = tx(R.string.a11y_host_menu),
        ) {
            ProtocolBadge(h.protocol.label.lowercase())
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (status != null) {
                        StatusDot(status)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        hostName, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                    )
                    if (usage.isPinned(h.id)) {
                        Text("  " + tx(R.string.badge_pinned), style = MaterialTheme.typography.bodySmall, color = scheme.primary)
                    }
                }
                Text(
                    h.address + when {
                        h.protocol != Protocol.Ssh && h.remote.viaHostId != null -> tx(R.string.suffix_via_ssh)
                        h.protocol != Protocol.Ssh -> ""
                        h.auth == AuthMethod.PublicKey -> tx(R.string.suffix_key)
                        else -> tx(R.string.suffix_password)
                    } + usage.lastUsed(h.id).takeIf { it > 0 }?.let { "  · " + relativeTime(it) }.orEmpty(),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (h.protocol == Protocol.Ssh) TextAction(tx(R.string.badge_files), description = tx(R.string.a11y_host_files, hostName), onClick = onSftp)
            TextAction(tx(R.string.edit), description = tx(R.string.a11y_edit_host, hostName), onClick = onEdit)
        }
        DropdownMenu(menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem({ Text(tx(R.string.connect)) }, onClick = { menu = false; onConnect() })
            DropdownMenuItem({ Text(tx(R.string.edit)) }, onClick = { menu = false; onEdit() })
            DropdownMenuItem({ Text(tx(R.string.menu_duplicate)) }, onClick = { menu = false; onDuplicate() })
            DropdownMenuItem(
                { Text(tx(if (usage.isPinned(h.id)) R.string.menu_unpin else R.string.menu_pin)) },
                onClick = { menu = false; usage.setPinned(h.id, !usage.isPinned(h.id)) },
            )
            if (h.effectiveWol != null) DropdownMenuItem({ Text(tx(R.string.menu_wake)) }, onClick = { menu = false; onWake() })
            DropdownMenuItem({ Text(tx(R.string.delete), color = scheme.error) }, onClick = { menu = false; confirmDelete = true })
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(tx(R.string.delete_host_title, hostName)) },
            text = { Text(tx(R.string.delete_host_detail)) },
            confirmButton = { TextButton({ confirmDelete = false; onDelete() }) { Text(tx(R.string.delete), color = scheme.error) } },
            dismissButton = { TextButton({ confirmDelete = false }) { Text(tx(R.string.cancel)) } },
        )
    }
}

/**
 * 远程开机的状态条（连接卡片下面）：状态点 + 一句话 + 动作。颜色用终端那组 ok / busy / error。
 * 等待开机时本地每秒走一次秒数（状态机只在探测前后才更新）。
 */
@Composable
private fun WakeStatusBar(
    st: WakeState,
    clock: () -> Long,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onConnect: () -> Unit,
    onDismiss: () -> Unit,
) {
    val chrome = WpTheme.extras.chrome
    var now by remember { mutableLongStateOf(clock()) }
    LaunchedEffect(st) {
        while (st is WakeState.Waiting) {
            now = clock()
            delay(1000)
        }
    }
    val (dot, text) = when (st) {
        WakeState.Idle, WakeState.Sending -> chrome.busy to tx(R.string.wol_sending)
        is WakeState.Waiting -> chrome.busy to tx(
            R.string.wol_waiting, st.via, ((now - st.sentAt) / 1000).coerceAtLeast(0).toInt(), st.probes + 1,
            ((st.nextProbeAt - now + 999) / 1000).coerceAtLeast(0).toInt(),
        )
        is WakeState.Online -> chrome.ok to tx(R.string.wol_online, "%.1f".format(st.elapsedMs / 1000.0))
        is WakeState.TimedOut -> chrome.error to tx(R.string.wol_timeout, (st.elapsedMs / 1000).toInt()) +
            "\n" + tx(R.string.wol_timeout_steps)
        is WakeState.SendFailed -> chrome.error to tx(R.string.wol_failed, st.reason)
        WakeState.Cancelled -> chrome.error to tx(R.string.wol_cancelled)
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(dot)
        Spacer(Modifier.width(8.dp))
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        when (st) {
            WakeState.Idle, WakeState.Sending, is WakeState.Waiting -> TextAction(tx(R.string.wol_cancel), onClick = onCancel)
            is WakeState.Online -> {
                TextAction(tx(R.string.wol_connect), emphasized = true, onClick = onConnect)
                TextAction("×", onClick = onDismiss)
            }
            else -> {
                TextAction(tx(R.string.wol_retry), emphasized = true, onClick = onRetry)
                TextAction("×", onClick = onDismiss)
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
