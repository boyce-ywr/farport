package com.ywr.farport.ui.shell

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ywr.farport.R
import com.ywr.farport.core.base.tx
import com.ywr.farport.data.HostProfile
import com.ywr.farport.data.HostUsage
import com.ywr.farport.data.HostViews
import com.ywr.farport.data.Protocol
import com.ywr.farport.ui.ChoiceRow
import com.ywr.farport.ui.TextAction
import com.ywr.farport.ui.TopBar

/**
 * 主机库（次级入口）：三类主机都在这一张表里新增 / 编辑 / 删除。终端页、远控页、文件页读的都是这同一份数据。
 * 点一行 = 编辑；长按 = 同一份主机菜单。
 */
@Composable
fun HostLibraryScreen(
    hosts: List<HostProfile>,
    usage: HostUsage,
    actions: ShellActions,
    onBack: () -> Unit,
) {
    // null = 全部
    var protocol by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<HostProfile?>(null) }
    val shown = hosts
        .filter { h -> protocol == null || h.protocol.name == protocol }
        .filter { HostViews.matches(it, query) }
        .sortedBy { it.name.ifBlank { it.host }.lowercase() }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = Ui.PagePadding)) {
        item(key = "top") {
            TopBar(tx(R.string.shell_host_library), onBack) {
                TextAction(tx(R.string.shell_add_host), emphasized = true) {
                    actions.editHost(null, protocol?.let { p -> Protocol.entries.firstOrNull { it.name == p } } ?: Protocol.Ssh)
                }
            }
        }
        if (hosts.isNotEmpty()) {
            item(key = "filter") {
                ChoiceRow(
                    listOf<Pair<String?, String>>(null to tx(R.string.shell_filter_all)) + Protocol.entries.map { it.name to it.label },
                    protocol,
                ) { protocol = it }
            }
        }
        if (hosts.size >= 6 || query.isNotEmpty()) {
            item(key = "search") { SearchField(query, { query = it }, tx(R.string.shell_search_hosts)) }
        }
        if (hosts.isEmpty()) {
            item(key = "empty") {
                Column {
                    GroupTitle(tx(R.string.shell_group_hosts))
                    InlineEmpty(tx(R.string.shell_empty_library), tx(R.string.shell_add_host)) { actions.editHost(null, Protocol.Ssh) }
                }
            }
        } else {
            item(key = "count") { GroupTitle(tx(R.string.shell_group_hosts), shown.size) }
        }
        items(shown, key = { it.id }) { h ->
            val route = remember(h, hosts) { routeChip(h, hosts) }
            HostRow(
                title = h.name.ifBlank { h.host },
                meta = h.address,
                metaMono = true,
                badge = h.protocol.label,
                badgeTone = BadgeTone.Muted,
                onClick = { actions.editHost(h, h.protocol) },
                clickLabel = tx(R.string.edit),
                menuItems = { hostMenu(h, usage, actions) { pendingDelete = it } },
                route = route,
            )
        }
        item(key = "end") { Spacer(Modifier.height(16.dp)) }
    }
    pendingDelete?.let { h -> DeleteHostDialog(h, onConfirm = { actions.deleteHost(h) }, onDismiss = { pendingDelete = null }) }
}
