package com.ywr.farport.ui.shell

import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ywr.farport.R
import com.ywr.farport.core.base.tx
import com.ywr.farport.data.Favorite
import com.ywr.farport.data.FavoriteValidity
import com.ywr.farport.data.HostProfile
import com.ywr.farport.core.files.FileListing
import com.ywr.farport.feature.files.FavoriteHooks
import com.ywr.farport.data.HostViews
import com.ywr.farport.feature.files.FileTab
import com.ywr.farport.feature.files.FilesScreen
import com.ywr.farport.feature.files.FilesWorkspace
import com.ywr.farport.feature.files.StorageAccessCard
import com.ywr.farport.ui.GrantedTree
import com.ywr.farport.ui.MinTouch
import com.ywr.farport.ui.StatusDot
import com.ywr.farport.ui.theme.WpTheme

/**
 * 文件页的位置（位置标签栏的一项）。key 的写法：`local`、`tree:<uri>`、`sftp:<主机 id>`。
 * [backendId] 与 `:core:files` 里各后端的 `id` 一致：同一个位置已经开着就切过去，不再开第二份。
 */
object FileLocations {
    const val LOCAL = "local"

    fun tree(uri: Uri) = "tree:$uri"
    fun sftp(host: HostProfile) = "sftp:" + host.id

    fun backendId(key: String, hosts: List<HostProfile>): String? = when {
        key == LOCAL -> "local"
        key.startsWith("tree:") -> "saf:" + key.removePrefix("tree:")
        key.startsWith("sftp:") -> hosts.firstOrNull { it.id == key.removePrefix("sftp:") }?.let { "sftp:${it.username}@${it.host}:${it.port}" }
        else -> null
    }

    /** 收藏所在的位置（收藏的 hostId：本机 `local`、授权目录 `tree:<uri>`、其余是主机 id）。 */
    fun ofFavorite(f: Favorite): String = when {
        f.hostId == Favorite.LOCAL -> LOCAL
        f.hostId.startsWith("tree:") -> f.hostId
        else -> "sftp:" + f.hostId
    }

    /** 反过来：位置 → 收藏里记的 hostId。 */
    fun favoriteHostId(key: String): String = when {
        key == LOCAL -> Favorite.LOCAL
        key.startsWith("tree:") -> key
        else -> key.removePrefix("sftp:")
    }

    /** 反过来：工作区当前标签对应哪个位置（没有对应的已保存主机 / 目录时为 null）。 */
    fun keyOf(backendId: String, hosts: List<HostProfile>, trees: List<GrantedTree>): String? = when {
        backendId == "local" -> LOCAL
        backendId.startsWith("saf:") -> trees.firstOrNull { "saf:" + it.uri == backendId }?.let { tree(it.uri) }
        backendId.startsWith("sftp:") -> HostViews.sftp(hosts).firstOrNull { backendId(sftp(it), hosts) == backendId }?.let(::sftp)
        else -> null
    }
}

/**
 * 文件页：位置标签栏（本机 + 授权目录 + 每台已保存 SSH 主机的 SFTP）+ 面包屑 + 列表（后两者是 `FilesScreen`）。
 * 切到某台主机时没连上的话，由 [onSelect] 用已保存的凭据自动建 SFTP（同一条共享的 SSH 连接）。
 */
@Composable
fun FilesPage(
    state: ShellUiState,
    workspace: FilesWorkspace,
    hosts: List<HostProfile>,
    trees: List<GrantedTree>,
    hasStorage: Boolean,
    onSelect: (String) -> Unit,
    onCloseLocation: (FileTab) -> Unit,
    onGrantFolder: () -> Unit,
    onStorageGranted: () -> Unit,
    onTreePicked: (Uri) -> Unit,
    onExit: () -> Unit,
    actions: ShellActions,
    favorites: FilesFavorites,
) {
    val sftpHosts = HostViews.sftp(hosts)
    val active = workspace.active
    // 选中的位置：选了「本机」但还没有存储权限时停在本机（就地给授权引导）；否则跟着工作区当前标签走
    val selected = if (state.filesLocation == FileLocations.LOCAL && !hasStorage) {
        FileLocations.LOCAL
    } else {
        active?.let { FileLocations.keyOf(it.backend.id, hosts, trees) } ?: state.filesLocation.ifEmpty { FileLocations.LOCAL }
    }
    fun tabFor(key: String): FileTab? = FileLocations.backendId(key, hosts)?.let { id -> workspace.tabs.firstOrNull { it.backend.id == id } }
    val showPermission = selected == FileLocations.LOCAL && !hasStorage

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = Ui.PagePadding)) {
            PillarHeader(
                tx(R.string.pillar_files),
                onHostLibrary = actions.hostLibrary, onKeys = actions.keys, onSettings = actions.settings,
                addLabel = tx(R.string.grant_a_folder), onAdd = onGrantFolder,
            )
        }
        // 收藏条（设计稿 A）：在本机与各主机之上；还没有收藏时是一行可关掉的引导
        if (favorites.items.isNotEmpty()) {
            val preview = workspace.previews.lastOrNull()
            val views = favorites.items.map { f ->
                val key = FileLocations.ofFavorite(f)
                val t = tabFor(key)
                val here = active != null && t === active
                FavoriteView(
                    fav = f,
                    hostLabel = favorites.hostLabel(f),
                    validity = favorites.validity(f),
                    active = here && if (f.kind == Favorite.Kind.Dir) {
                        FileListing.keyOf(if (active.loading) active.target else active.path) == f.path && active.error == null
                    } else {
                        preview != null && preview.backend === active.backend && FileListing.keyOf(preview.entry.path) == f.path
                    },
                    busy = t != null && t.connectStep != null,
                )
            }
            FavoriteStrip(views, favorites.actions)
        } else if (!favorites.hintDismissed) {
            FavoriteHint(
                canAdd = !showPermission && active != null && active.error == null && favorites.hooks.supports(active),
                onAdd = { active?.let { favorites.addHere(it) } },
                onDismiss = favorites.onDismissHint,
            )
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Ui.PagePadding - 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LocationChip(tx(R.string.shell_location_device), selected == FileLocations.LOCAL, tabFor(FileLocations.LOCAL), { onSelect(FileLocations.LOCAL) }, onCloseLocation)
            for (t in trees) {
                val key = FileLocations.tree(t.uri)
                LocationChip(t.label, selected == key, tabFor(key), { onSelect(key) }, onCloseLocation)
            }
            for (h in sftpHosts) {
                val key = FileLocations.sftp(h)
                LocationChip(h.name.ifBlank { h.host }, selected == key, tabFor(key), { onSelect(key) }, onCloseLocation)
            }
        }
        when {
            showPermission -> Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Ui.PagePadding, vertical = 8.dp),
            ) {
                // v1 首页的存储授权引导挪到这里：就地给，不弹整屏
                StorageAccessCard(onGranted = onStorageGranted, onTreePicked = onTreePicked)
                if (sftpHosts.isEmpty()) {
                    Spacer(Modifier.heightIn(min = 8.dp))
                    InlineEmpty(tx(R.string.shell_files_add_host_hint), tx(R.string.shell_add_host)) { actions.editHost(null, com.ywr.farport.data.Protocol.Ssh) }
                }
            }
            else -> FilesScreen(
                workspace = workspace,
                onBack = onExit,
                onAddLocation = onGrantFolder,
                showTabStrip = false,
                modifier = Modifier.weight(1f),
                favorites = favorites.hooks,
            )
        }
    }
}

/** 文件页收藏条要的数据与回调（由 App 层拼好：收藏要和主机库、授权目录对照）。 */
class FilesFavorites(
    val items: List<Favorite>,
    val hintDismissed: Boolean,
    val hostLabel: (Favorite) -> String,
    val validity: (Favorite) -> FavoriteValidity,
    val actions: FavoriteStripActions,
    val hooks: FavoriteHooks,
    /** 空态里的「收藏当前目录」。 */
    val addHere: (FileTab) -> Unit,
    val onDismissHint: () -> Unit,
)

/**
 * 位置标签：名字 + 状态点（开着：绿 / 连接中：琥珀 / 出错：红；没开：不画点）。长按已开的位置 → 「关闭」。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LocationChip(label: String, selected: Boolean, tab: FileTab?, onClick: () -> Unit, onClose: (FileTab) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val chrome = WpTheme.extras.chrome
    var menu by remember { mutableStateOf(false) }
    Box {
        Box(
            Modifier
                .heightIn(min = MinTouch)
                .semantics { this.selected = selected }
                .combinedClickable(
                    role = Role.Tab,
                    onClick = onClick,
                    onLongClick = if (tab != null) ({ menu = true }) else null,
                    onLongClickLabel = if (tab != null) tx(R.string.close) else null,
                )
                .padding(horizontal = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                Modifier
                    .clip(RoundedCornerShape(Ui.RadiusSmall))
                    .background(if (selected) scheme.primary.copy(alpha = 0.14f) else scheme.surface)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (tab != null) {
                    StatusDot(
                        when {
                            // 「目录不在了」不是连接问题：连接本身是好的
                            tab.error != null && !tab.missing -> chrome.error
                            tab.connectStep != null || tab.loading -> chrome.busy
                            else -> chrome.ok
                        },
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (selected) scheme.primary else scheme.onSurface,
                    maxLines = 1,
                )
            }
        }
        DropdownMenu(menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem({ Text(tx(R.string.close)) }, onClick = {
                menu = false
                tab?.let(onClose)
            })
        }
    }
}

/** 抽屉把手的颜色（与分隔线同一 token）。 */
@Composable
internal fun handleColor(): Color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
