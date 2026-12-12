package com.ywr.farport.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ywr.farport.R
import com.ywr.farport.core.base.fmt
import com.ywr.farport.core.base.tx
import com.ywr.farport.feature.files.Selectable
import com.ywr.farport.core.session.SessionState
import com.ywr.farport.core.wol.WakeState
import com.ywr.farport.core.mux.MuxMemo
import com.ywr.farport.core.mux.OpenMode
import com.ywr.farport.data.HostProfile
import com.ywr.farport.data.HostUsage
import com.ywr.farport.data.HostViews
import com.ywr.farport.data.Protocol
import com.ywr.farport.data.RemoteFilter
import com.ywr.farport.data.routeOf
import com.ywr.farport.session.ActiveSession
import com.ywr.farport.ui.ChoiceRow
import com.ywr.farport.ui.StatusDot
import com.ywr.farport.ui.TextAction
import com.ywr.farport.ui.sessionStatus
import com.ywr.farport.ui.theme.WpTheme
import kotlinx.coroutines.delay

/**
 * 外壳里各页共用的动作（由 Activity 组装）。主机相关的动作都以 [HostProfile] 为参数——三页操作的是同一份主机数据。
 */
class ShellActions(
    val openSession: (ActiveSession) -> Unit,
    val closeSession: (ActiveSession) -> Unit,
    /** 点主机的主动作：开会话（打开前若缺配置，就地给一步修复）。 */
    val connect: (HostProfile) -> Unit,
    val localShell: () -> Unit,
    /** 到文件页并切到这台主机的 SFTP。 */
    val browseFiles: (HostProfile) -> Unit,
    /** 编辑主机；null = 新建，[Protocol] 是新建时的默认类型。 */
    val editHost: (HostProfile?, Protocol) -> Unit,
    val duplicateHost: (HostProfile) -> Unit,
    /** 长按菜单「复制地址」：`用户名@主机:端口` 进剪贴板。 */
    val copyAddress: (HostProfile) -> Unit = {},
    val deleteHost: (HostProfile) -> Unit,
    val wake: (HostProfile) -> Unit,
    val cancelWake: (HostProfile) -> Unit,
    val dismissWake: (HostProfile) -> Unit,
    /** 这台 SSH 主机的「远端会话」页（tmux / herdr）。 */
    val muxSessions: (HostProfile) -> Unit,
    /** 接回这台主机上次用的 tmux / herdr 会话（会话没了就给「新建同名 / 选别的」）。 */
    val resumeMux: (HostProfile) -> Unit,
    /** 这台主机记着的上次会话（没有为 null）：主机行据此给「继续 <名>」。 */
    val lastMux: (HostProfile) -> MuxMemo?,
    /** 长按菜单的一次性覆盖：这一次用 [OpenMode]（普通 shell / tmux / herdr）打开，不写回配置。 */
    val connectWith: (HostProfile, OpenMode) -> Unit = { h, _ -> connect(h) },
    /** 设置里的全局打开方式（主机选「跟随全局」时用它）。 */
    val globalOpenMode: () -> OpenMode = { OpenMode.GLOBAL_DEFAULT },
    val hostLibrary: () -> Unit,
    val keys: () -> Unit,
)

/** 搜索框只在主机多到需要找的时候出现（或者已经输了字）。 */
private const val SEARCH_THRESHOLD = 6

// ── 终端页 ───────────────────────────────────────────────────────────────

/**
 * 终端页：`进行中`（活着的终端会话，按主机合并，带延迟与窗口数）→ `常用`（置顶 / 最近）→ `主机`（其余 SSH 主机）→ `本地`（本机 shell）。
 * 点主机直接开会话；点进行中的那一行回到它。
 */
@Composable
fun TerminalPage(
    state: ShellUiState,
    sessions: List<ActiveSession>,
    hosts: List<HostProfile>,
    usage: HostUsage,
    localShell: String,
    wakeStates: Map<String, WakeState>,
    wakeClock: () -> Long,
    /** 某个主机（或本机，key 为 null）最近看过的会话 id：点「进行中」回到它。 */
    lastViewed: (String?) -> String?,
    actions: ShellActions,
) {
    val ssh = HostViews.terminal(hosts)
    val query = state.terminalQuery
    val shown = ssh.filter { HostViews.matches(it, query) }
    val groups = HostViews.group(shown, usage::isPinned, usage::lastUsed)
    val terminals = sessions.filterIsInstance<ActiveSession.Terminal>()
    // 进行中：按主机合并（本机 shell 合成一组），顺序按第一次打开
    val live = terminals.groupBy { it.hostId }.toList()
    var pendingDelete by remember { mutableStateOf<HostProfile?>(null) }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = Ui.PagePadding), state = state.list(Pillar.Terminal)) {
        item(key = "header") {
            PillarHeader(
                tx(R.string.pillar_terminal),
                onHostLibrary = actions.hostLibrary, onKeys = actions.keys,
                addLabel = tx(R.string.shell_add_ssh_host), onAdd = { actions.editHost(null, Protocol.Ssh) },
            )
        }
        if (ssh.size >= SEARCH_THRESHOLD || query.isNotEmpty()) {
            item(key = "search") { SearchField(query, { state.terminalQuery = it }, tx(R.string.shell_search_hosts)) }
        }
        if (live.isNotEmpty()) {
            item(key = "t:live") { GroupTitle(tx(R.string.shell_group_live), live.size) }
            items(live, key = { "live:" + (it.first ?: "local") }) { (hostId, list) ->
                val host = hostId?.let { id -> hosts.firstOrNull { it.id == id } }
                val target = lastViewed(hostId)?.let { id -> list.firstOrNull { it.id == id } } ?: list.last()
                LiveTerminalRow(
                    target, list.size, host?.let { it.name.ifBlank { it.host } },
                    onOpen = { actions.openSession(target) },
                    menu = buildList {
                        if (list.size > 1) list.forEachIndexed { i, s -> add(RowAction(tx(R.string.shell_window_n, i + 1, s.displayName)) { actions.openSession(s) }) }
                        add(RowAction(tx(R.string.shell_new_window)) { if (host != null) actions.connect(host) else actions.localShell() })
                        if (host != null && host.protocol == Protocol.Ssh) add(RowAction(tx(R.string.mux_remote_sessions_menu)) { actions.muxSessions(host) })
                        if (host != null) add(RowAction(tx(R.string.shell_browse_files)) { actions.browseFiles(host) })
                        add(RowAction(tx(if (list.size > 1) R.string.shell_close_all_windows else R.string.close), danger = true) { list.forEach(actions.closeSession) })
                    },
                )
            }
        }
        if (groups.frequent.isNotEmpty()) {
            item(key = "t:frequent") { GroupTitle(tx(R.string.shell_group_frequent)) }
            hostItems(groups.frequent, usage, sessions, wakeStates, wakeClock, actions, { pendingDelete = it }, subtitle = { addressMeta(it, usage) }, allHosts = hosts)
        }
        if (groups.others.isNotEmpty()) {
            item(key = "t:others") { GroupTitle(tx(if (groups.frequent.isEmpty()) R.string.shell_group_hosts else R.string.shell_group_other_hosts)) }
            hostItems(groups.others, usage, sessions, wakeStates, wakeClock, actions, { pendingDelete = it }, subtitle = { it.address }, allHosts = hosts)
        }
        if (ssh.isEmpty()) {
            item(key = "t:empty-title") { GroupTitle(tx(R.string.shell_group_hosts)) }
            item(key = "t:empty") {
                InlineEmpty(tx(R.string.shell_empty_ssh), tx(R.string.shell_add_host)) { actions.editHost(null, Protocol.Ssh) }
            }
        } else if (shown.isEmpty()) {
            item(key = "t:nomatch") { NoMatch(query) }
        }
        item(key = "t:local") { GroupTitle(tx(R.string.shell_group_local)) }
        item(key = "local-shell") {
            HostRow(
                title = tx(R.string.local_shell), meta = localShell, metaMono = true,
                onClick = actions.localShell, clickLabel = tx(R.string.shell_open_session),
            )
        }
        item(key = "t:end") { Spacer(Modifier.height(16.dp)) }
    }
    pendingDelete?.let { h -> DeleteHostDialog(h, onConfirm = { actions.deleteHost(h) }, onDismiss = { pendingDelete = null }) }
}

/** 进行中的一组终端（同一台主机的几个窗口）：状态点 + 名字；元信息 = 状态 · 延迟 · 窗口数。 */
@Composable
private fun LiveTerminalRow(s: ActiveSession.Terminal, windows: Int, hostName: String?, onOpen: () -> Unit, menu: List<RowAction>) {
    val (dot, label) = sessionStatus(s)
    val state by s.controller.session.state.collectAsState()
    val rtt by s.controller.session.latencyMs.collectAsState()
    val meta = buildString {
        append(label)
        if (state == SessionState.Connected) rtt?.let { append(" · ").append(tx(R.string.shell_latency_ms, it)) }
        append(" · ").append(tx(R.string.shell_windows, windows))
        // 接在 tmux / herdr 会话上：带上是哪个会话
        s.mux?.let { append(" · ").append(it.kind.title).append(' ').append(it.session) }
    }
    HostRow(
        title = hostName ?: s.displayName, meta = meta, status = dot,
        onClick = onOpen, clickLabel = tx(R.string.shell_back_to_session), menu = menu,
    )
}

// ── 远控页 ───────────────────────────────────────────────────────────────

/**
 * 远控页：类型筛选（全部 / VNC / RDP）→ `进行中`（开着的远程桌面）→ `最近会话`（用过 / 置顶的）→ `主机`（其余）。
 * 同一个主机集合按协议筛出来的视图（[HostViews.remote]）。
 */
@Composable
fun RemotePage(
    state: ShellUiState,
    sessions: List<ActiveSession>,
    hosts: List<HostProfile>,
    usage: HostUsage,
    wakeStates: Map<String, WakeState>,
    wakeClock: () -> Long,
    /** 这台主机缺什么就地修复的提示（「未存密码」之类）；null = 不缺。 */
    needsFix: (HostProfile) -> String?,
    actions: ShellActions,
) {
    val all = HostViews.remote(hosts)
    val filtered = HostViews.remote(hosts, state.remoteFilter).filter { HostViews.matches(it, state.remoteQuery) }
    val groups = HostViews.group(filtered, usage::isPinned, usage::lastUsed)
    val live = sessions.filterIsInstance<ActiveSession.Remote>()
    var pendingDelete by remember { mutableStateOf<HostProfile?>(null) }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = Ui.PagePadding), state = state.list(Pillar.Remote)) {
        item(key = "header") {
            PillarHeader(
                tx(R.string.pillar_remote),
                onHostLibrary = actions.hostLibrary, onKeys = actions.keys,
                addLabel = tx(R.string.shell_add_remote_host),
                onAdd = { actions.editHost(null, if (state.remoteFilter == RemoteFilter.Rdp) Protocol.Rdp else Protocol.Vnc) },
            )
        }
        if (all.isNotEmpty()) {
            item(key = "filter") {
                ChoiceRow(
                    listOf(
                        RemoteFilter.All to tx(R.string.shell_filter_all),
                        RemoteFilter.Vnc to "VNC",
                        RemoteFilter.Rdp to "RDP",
                    ),
                    state.remoteFilter,
                    Modifier.padding(start = 2.dp),
                ) { state.remoteFilter = it }
            }
        }
        if (all.size >= SEARCH_THRESHOLD || state.remoteQuery.isNotEmpty()) {
            item(key = "search") { SearchField(state.remoteQuery, { state.remoteQuery = it }, tx(R.string.shell_search_hosts)) }
        }
        if (live.isNotEmpty()) {
            item(key = "r:live") { GroupTitle(tx(R.string.shell_group_live), live.size) }
            items(live, key = { it.id }) { s ->
                val (dot, label) = sessionStatus(s)
                HostRow(
                    title = s.desktop.displayName, meta = label, status = dot,
                    badge = s.desktop.protocolLabel, badgeTone = BadgeTone.Muted,
                    onClick = { actions.openSession(s) }, clickLabel = tx(R.string.shell_back_to_session),
                    menu = listOf(RowAction(tx(R.string.close), danger = true) { actions.closeSession(s) }),
                )
            }
        }
        if (groups.frequent.isNotEmpty()) {
            item(key = "r:recent") { GroupTitle(tx(R.string.shell_group_recent_sessions)) }
            hostItems(
                groups.frequent, usage, sessions, wakeStates, wakeClock, actions, { pendingDelete = it },
                subtitle = { h -> h.protocol.label + " · " + (usage.lastUsed(h.id).takeIf { it > 0 }?.let { relativeTime(it) } ?: h.address) },
                mono = false, fixBadge = needsFix, allHosts = hosts,
            )
        }
        if (groups.others.isNotEmpty()) {
            item(key = "r:others") { GroupTitle(tx(if (groups.frequent.isEmpty()) R.string.shell_group_hosts else R.string.shell_group_other_hosts)) }
            hostItems(groups.others, usage, sessions, wakeStates, wakeClock, actions, { pendingDelete = it }, subtitle = { it.address }, fixBadge = needsFix, typeBadge = true, allHosts = hosts)
        }
        if (all.isEmpty()) {
            item(key = "r:empty") {
                Column {
                    GroupTitle(tx(R.string.shell_group_hosts))
                    InlineEmpty(tx(R.string.shell_empty_remote), tx(R.string.shell_add_host)) { actions.editHost(null, Protocol.Vnc) }
                }
            }
        } else if (filtered.isEmpty()) {
            item(key = "r:nomatch") { NoMatch(state.remoteQuery) }
        }
        item(key = "r:end") { Spacer(Modifier.height(16.dp)) }
    }
    pendingDelete?.let { h -> DeleteHostDialog(h, onConfirm = { actions.deleteHost(h) }, onDismiss = { pendingDelete = null }) }
}

// ── 共用：主机行 ─────────────────────────────────────────────────────────

/**
 * 一串主机行（+ 每台的远程开机状态条）。点 = 连接；长按 = 菜单（新会话 / 浏览文件 / 编辑 / 复制 / 置顶 / 远程开机 / 删除）。
 * 右侧徽标最多一个，优先级：需修复 > 置顶 > 类型（[typeBadge]）。
 */
private fun LazyListScope.hostItems(
    list: List<HostProfile>,
    usage: HostUsage,
    sessions: List<ActiveSession>,
    wakeStates: Map<String, WakeState>,
    wakeClock: () -> Long,
    actions: ShellActions,
    requestDelete: (HostProfile) -> Unit,
    subtitle: (HostProfile) -> String,
    mono: Boolean = true,
    fixBadge: (HostProfile) -> String? = { null },
    typeBadge: Boolean = false,
    /** 全部已保存主机：算链路徽标（跳板 / 隧道主机链）用。 */
    allHosts: List<HostProfile>,
) {
    items(list, key = { it.id }) { h ->
        val live = sessions.lastOrNull { it.hostId == h.id }
        val fix = fixBadge(h)
        // 链路徽标要沿着跳板链找主机：同一台主机、同一份主机表只算一次
        val route = remember(h, allHosts) { routeChip(h, allHosts) }
        val wake = wakeStates[h.id]
        // 外面的 Column 只在有远程开机状态条时才要：每行少一个布局节点
        WithWakeBar(wake != null, wakeBar = {
            if (wake != null) WakeStatusBar(
                wake, wakeClock,
                onCancel = { actions.cancelWake(h) }, onRetry = { actions.wake(h) },
                onConnect = { actions.connect(h) }, onDismiss = { actions.dismissWake(h) },
            )
        }) {
            HostRow(
                title = h.name.ifBlank { h.host },
                meta = subtitle(h),
                metaMono = mono,
                status = live?.let { sessionStatus(it).first },
                badge = fix ?: if (usage.isPinned(h.id)) tx(R.string.badge_pinned).trim() else if (typeBadge) h.protocol.label else null,
                badgeTone = if (fix != null) BadgeTone.Warning else if (usage.isPinned(h.id)) BadgeTone.Accent else BadgeTone.Muted,
                onClick = { actions.connect(h) },
                clickLabel = tx(R.string.connect),
                menuItems = { hostMenu(h, usage, actions, requestDelete) },
                route = route,
                modeBadge = if (h.protocol == Protocol.Ssh) OpenMode.badge(h.openMode, actions.globalOpenMode()) else null,
                action = if (h.protocol == Protocol.Ssh && live == null) actions.lastMux(h)?.let { m ->
                    RowAction(tx(R.string.mux_continue, m.session)) { actions.resumeMux(h) }
                } else null,
            )
        }
    }
}

@Composable
private inline fun WithWakeBar(show: Boolean, wakeBar: @Composable () -> Unit, row: @Composable () -> Unit) {
    if (show) {
        Column {
            row()
            wakeBar()
        }
    } else {
        row()
    }
}

/** 主机的长按菜单（终端页、远控页、主机库共用）。删除只是发起，二次确认由调用方弹。 */
fun hostMenu(h: HostProfile, usage: HostUsage, actions: ShellActions, requestDelete: (HostProfile) -> Unit): List<RowAction> = buildList {
    if (h.protocol == Protocol.Ssh) {
        // 一次性覆盖打开方式（不写回配置）；当前默认的那一项标「默认」
        val current = h.openMode.resolve(actions.globalOpenMode())
        for (m in OpenMode.GLOBAL_CHOICES) {
            val label = if (m == OpenMode.Shell) tx(R.string.open_with_shell) else tx(R.string.open_with, m.id)
            add(RowAction(if (m == current) tx(R.string.open_with_default, label) else label) { actions.connectWith(h, m) })
        }
    } else {
        add(RowAction(tx(R.string.connect)) { actions.connect(h) })
    }
    if (h.protocol == Protocol.Ssh) add(RowAction(tx(R.string.mux_remote_sessions_menu)) { actions.muxSessions(h) })
    if (h.protocol == Protocol.Ssh) add(RowAction(tx(R.string.shell_browse_files)) { actions.browseFiles(h) })
    add(RowAction(tx(R.string.edit)) { actions.editHost(h, h.protocol) })
    add(RowAction(tx(R.string.tabs_menu_copy)) { actions.copyAddress(h) })
    add(RowAction(tx(R.string.menu_duplicate)) { actions.duplicateHost(h) })
    add(RowAction(tx(if (usage.isPinned(h.id)) R.string.menu_unpin else R.string.menu_pin)) { usage.setPinned(h.id, !usage.isPinned(h.id)) })
    if (h.effectiveWol != null) add(RowAction(tx(R.string.menu_wake)) { actions.wake(h) })
    add(RowAction(tx(R.string.delete), danger = true) { requestDelete(h) })
}

@Composable
fun DeleteHostDialog(h: HostProfile, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    ConfirmDialog(
        title = tx(R.string.delete_host_title, h.name.ifBlank { h.host }),
        detail = tx(R.string.delete_host_detail),
        confirm = tx(R.string.delete),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

/**
 * 连接卡片的链路徽标（终端页、远控页、主机库共用）：直连为 null；链有问题（被删 / 成环 / 超长）为坏链徽标，
 * 点连接时会说清是哪里不对。
 */
fun routeChip(h: HostProfile, hosts: List<HostProfile>): RouteChip? =
    runCatching { routeOf(h, hosts) }.fold(
        onSuccess = { chain -> if (chain.isEmpty()) null else RouteChip(chain.joinToString(" → ") { it.displayName }) },
        onFailure = { RouteChip("", broken = true) },
    )

private fun addressMeta(h: HostProfile, usage: HostUsage): String =
    h.address + (usage.lastUsed(h.id).takeIf { it > 0 }?.let { " · " + relativeTime(it) }.orEmpty())

@Composable
private fun NoMatch(query: String) {
    Text(
        tx(R.string.shell_no_match, query.trim()),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 14.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** 单行搜索框：小圆角、没有浮动标签；清空用右边的「×」。 */
@Composable
fun SearchField(value: String, onChange: (String) -> Unit, placeholder: String) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(Ui.RadiusSmall))
            .background(scheme.surface)
            .heightIn(min = 44.dp)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = scheme.onSurface),
            cursorBrush = SolidColor(scheme.primary),
            modifier = Modifier.weight(1f).semantics { contentDescription = placeholder },
            decorationBox = { inner ->
                if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                inner()
            },
        )
        if (value.isNotEmpty()) TextAction("×", description = tx(R.string.shell_clear_search)) { onChange("") }
    }
}

/** 「3 分钟前」「昨天」这类相对时间。 */
fun relativeTime(at: Long, now: Long = System.currentTimeMillis()): String {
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
 * 远程开机的状态条（主机行下面）：状态点 + 一句话 + 动作。颜色用终端那组 ok / busy / error。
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
        is WakeState.Online -> chrome.ok to tx(R.string.wol_online, fmt("%.1f", st.elapsedMs / 1000.0))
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
        // 失败 / 超时的原因要能抄走；进行中的倒计时每秒在变，不做选中
        val line = @Composable { Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Box(Modifier.weight(1f)) { if (st is WakeState.TimedOut || st is WakeState.SendFailed) Selectable(content = line) else line() }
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
