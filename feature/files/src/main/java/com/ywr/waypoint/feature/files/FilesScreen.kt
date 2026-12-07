package com.ywr.waypoint.feature.files

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ywr.waypoint.core.files.ConflictPolicy
import com.ywr.waypoint.core.files.FileBackend
import com.ywr.waypoint.core.files.FileEntry
import com.ywr.waypoint.core.files.FileKinds
import com.ywr.waypoint.core.files.Formats
import com.ywr.waypoint.core.files.PosixPath
import com.ywr.waypoint.core.files.SortKey
import com.ywr.waypoint.feature.files.preview.PreviewPane
import java.util.Calendar

/** 宽度达到这个值（平板、横屏折叠屏）自动变成两栏：列表 | 预览。 */
private val TWO_PANE_MIN_WIDTH = 720.dp

/**
 * 文件管理主界面：标签条 + （列表 | 预览）。
 *
 * @param onAddLocation 点标签条上的「＋」：由 App 弹出「打开哪里」（本机 / 目录授权 / 某台主机的 SFTP）
 */
@Composable
fun FilesScreen(
    workspace: FilesWorkspace,
    onBack: () -> Unit,
    onAddLocation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tab = workspace.active
    var searchOpen by remember(tab) { mutableStateOf(false) }

    BackHandler {
        when {
            workspace.closePreview() -> {}
            tab != null && tab.selecting -> tab.clearSelection()
            tab != null && (searchOpen || tab.searchResults != null || tab.filter.isNotEmpty()) -> {
                searchOpen = false
                tab.cancelSearch()
                tab.updateFilter("")
            }
            tab != null && tab.back() -> {}
            else -> onBack()
        }
    }

    BoxWithConstraints(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).inAppTextMenu()) {
        val twoPane = maxWidth >= TWO_PANE_MIN_WIDTH
        val preview = workspace.previews.lastOrNull()
        Column(Modifier.fillMaxSize()) {
            if (twoPane || preview == null) TabStrip(workspace, onBack, onAddLocation)
            when {
                tab == null -> CenterMessage(
                    "还没有打开任何位置",
                    detail = "可以打开本机存储、授权一个目录，或者某台 SSH 主机的 SFTP",
                    action = "打开…",
                    onAction = onAddLocation,
                )
                twoPane -> Row(Modifier.fillMaxSize()) {
                    BrowserPane(workspace, tab, searchOpen, { searchOpen = it }, preview, Modifier.weight(0.42f).fillMaxHeight())
                    Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outline))
                    Box(Modifier.weight(0.58f).fillMaxHeight()) {
                        if (preview != null) {
                            PreviewPane(workspace, preview, showBack = workspace.previews.size > 1, onClose = { workspace.closePreview() })
                        } else {
                            CenterMessage("点左边的文件在这里预览", detail = "文本、图片、音视频、PDF、HTML、Markdown、APK、压缩包都在应用内打开")
                        }
                    }
                }
                preview != null -> PreviewPane(workspace, preview, showBack = true, onClose = { workspace.closePreview() })
                else -> BrowserPane(workspace, tab, searchOpen, { searchOpen = it }, null, Modifier.fillMaxSize())
            }
        }
        workspace.message?.let { msg ->
            Text(
                msg,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 56.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.inverseSurface)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.inverseOnSurface,
            )
        }
    }
}

// ── 标签条 ────────────────────────────────────────────────────────────────

@Composable
private fun TabStrip(workspace: FilesWorkspace, onBack: () -> Unit, onAddLocation: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().background(scheme.surface).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChromeAction("‹", onClick = onBack)
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            workspace.tabs.forEachIndexed { i, t ->
                val active = i == workspace.activeIndex
                Row(
                    Modifier
                        .padding(horizontal = 2.dp, vertical = 5.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) scheme.surfaceVariant else Color.Transparent)
                        .clickable { workspace.activeIndex = i }
                        .padding(start = 10.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(tabDot(t)))
                    Spacer(Modifier.width(6.dp))
                    Column(Modifier.padding(vertical = 3.dp)) {
                        Text(
                            t.backend.displayName,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (active) scheme.onSurface else scheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                        Text(
                            PosixPath.name(t.path).ifEmpty { t.backend.rootLabel },
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono),
                            color = if (active) scheme.primary else scheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    Text(
                        "✕",
                        modifier = Modifier.clip(CircleShape).clickable { workspace.close(t) }.padding(horizontal = 8.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }
        ChromeAction("＋", emphasized = true, onClick = onAddLocation)
    }
}

@Composable
private fun tabDot(tab: FileTab): Color {
    val c = LocalFilesStyle.current.colors
    return when {
        tab.error != null -> c.error
        tab.loading -> c.busy
        else -> c.ok
    }
}

// ── 列表一栏 ──────────────────────────────────────────────────────────────

private sealed interface BrowserDialog {
    data object NewFolder : BrowserDialog
    data class Rename(val entry: FileEntry) : BrowserDialog
    data class Delete(val entries: List<FileEntry>) : BrowserDialog
    data class Compress(val entries: List<FileEntry>) : BrowserDialog
    data class Properties(val entry: FileEntry) : BrowserDialog
    data object PasteConflict : BrowserDialog
    data class SendTo(val entries: List<FileEntry>) : BrowserDialog
    data object PickLocal : BrowserDialog
}

@Composable
private fun BrowserPane(
    workspace: FilesWorkspace,
    tab: FileTab,
    searchOpen: Boolean,
    onSearchOpen: (Boolean) -> Unit,
    previewing: PreviewRequest?,
    modifier: Modifier,
) {
    var dialog by remember(tab) { mutableStateOf<BrowserDialog?>(null) }
    val isRemote = tab.backend.kind == FileBackend.Kind.Sftp

    fun open(entry: FileEntry) {
        when {
            tab.selecting -> tab.toggle(entry)
            entry.isDirectory -> tab.navigate(entry.path)
            else -> workspace.preview(tab.backend, entry)
        }
    }

    fun requestPaste() {
        val clip = workspace.clipboard ?: return
        val sameDir = clip.backend.id == tab.backend.id && clip.entries.all { PosixPath.parent(it.path) == tab.path }
        when {
            clip.cut && sameDir -> {
                workspace.clipboard = null
                workspace.toast("已经在这个目录里了")
            }
            !sameDir && clip.entries.any { tab.containsName(it.name) } -> dialog = BrowserDialog.PasteConflict
            else -> workspace.paste(tab, ConflictPolicy.KeepBoth)
        }
    }

    Column(modifier.background(MaterialTheme.colorScheme.background)) {
        if (tab.selecting) {
            SelectionBar(
                tab = tab,
                isRemote = isRemote,
                onCopy = { workspace.copyToClipboard(tab, cut = false) },
                onCut = { workspace.copyToClipboard(tab, cut = true) },
                onDelete = { dialog = BrowserDialog.Delete(tab.selectedEntries()) },
                onCompress = { dialog = BrowserDialog.Compress(tab.selectedEntries()) },
                onExtract = {
                    val zips = tab.selectedEntries()
                    tab.clearSelection()
                    zips.forEach { workspace.extract(tab.backend, it, tab, tab.backend, tab.path, intoFolder = true) }
                },
                onRename = { tab.selectedEntries().singleOrNull()?.let { dialog = BrowserDialog.Rename(it) } },
                onProperties = { tab.selectedEntries().singleOrNull()?.let { dialog = BrowserDialog.Properties(it) } },
                onTransfer = {
                    if (isRemote) workspace.download(tab) else dialog = BrowserDialog.SendTo(tab.selectedEntries())
                },
            )
        } else {
            Breadcrumbs(tab)
            if (searchOpen) {
                SearchRow(tab, onClose = {
                    onSearchOpen(false)
                    tab.cancelSearch()
                    tab.updateFilter("")
                })
            } else {
                ActionRow(
                    tab = tab,
                    isRemote = isRemote,
                    onSearch = { onSearchOpen(true) },
                    onNewFolder = { dialog = BrowserDialog.NewFolder },
                    onTransfer = {
                        if (isRemote) dialog = BrowserDialog.PickLocal
                        else workspace.toast("先长按选中要上传的文件，再点「上传」")
                    },
                    onProperties = {
                        dialog = BrowserDialog.Properties(
                            FileEntry(tab.path, PosixPath.name(tab.path).ifEmpty { tab.backend.rootLabel }, com.ywr.waypoint.core.files.FileType.Directory),
                        )
                    },
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 1.dp)

        Box(Modifier.weight(1f).fillMaxWidth()) {
            val results = tab.searchResults
            val list = results ?: tab.entries
            when {
                tab.error != null -> CenterMessage(
                    "打不开这个位置",
                    detail = tab.error,
                    isError = true,
                    action = "重试",
                    onAction = { tab.refresh() },
                )
                tab.loading && list.isEmpty() -> CenterMessage(tab.connectStep ?: "读取中…")
                list.isEmpty() -> CenterMessage(
                    when {
                        results != null && tab.searching -> "搜索中…"
                        results != null -> "没有找到匹配的文件"
                        tab.filter.isNotEmpty() -> "这个目录里没有名字包含「${tab.filter}」的项"
                        tab.totalCount > 0 -> "只有隐藏文件（${tab.totalCount} 项）"
                        else -> "空文件夹"
                    },
                    action = if (results == null && tab.filter.isEmpty() && tab.totalCount > 0) "显示隐藏文件" else null,
                    onAction = { tab.updateShowHidden(true) },
                )
                else -> FileList(
                    tab = tab,
                    list = list,
                    showParent = results != null,
                    previewingPath = previewing?.takeIf { it.backend === tab.backend }?.entry?.path,
                    onOpen = ::open,
                    onLongPress = { tab.toggle(it) },
                )
            }
        }

        workspace.clipboard?.let { clip ->
            Row(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${if (clip.cut) "待移动" else "待复制"} ${clip.entries.size} 项 · 来自 ${clip.backend.displayName}",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                ChromeAction("粘贴到此处", emphasized = true, enabled = tab.error == null, onClick = ::requestPaste)
                ChromeAction("✕") { workspace.clipboard = null }
            }
        }
        TaskBars(workspace)
        StatusBar(tab)
    }

    when (val d = dialog) {
        null -> {}
        BrowserDialog.NewFolder -> NameDialog(
            title = "新建文件夹",
            initial = "新建文件夹",
            confirm = "创建",
            validate = { name -> validateName(name) ?: if (tab.containsName(name.trim())) "已经有同名的项了" else null },
            onDismiss = { dialog = null },
        ) {
            dialog = null
            workspace.createFolder(tab, it)
        }
        is BrowserDialog.Rename -> NameDialog(
            title = "重命名",
            initial = d.entry.name,
            confirm = "改名",
            selectBaseName = !d.entry.isDirectory,
            validate = { name ->
                validateName(name) ?: if (!name.trim().equals(d.entry.name, ignoreCase = true) && tab.containsName(name.trim())) "已经有同名的项了" else null
            },
            onDismiss = { dialog = null },
        ) {
            dialog = null
            if (it.trim() != d.entry.name) workspace.rename(tab, d.entry, it)
        }
        is BrowserDialog.Delete -> ConfirmDialog(
            title = "删除 ${d.entries.size} 项？",
            text = buildString {
                append(d.entries.take(6).joinToString("\n") { (if (it.isDirectory) "📁 " else "") + it.name })
                if (d.entries.size > 6) append("\n… 等 ${d.entries.size} 项")
                append("\n\n直接删除，不进回收站，无法恢复。")
                if (d.entries.any { it.isDirectory }) append("文件夹会连同里面的内容一起删除。")
            },
            confirm = "删除",
            destructive = true,
            onDismiss = { dialog = null },
        ) {
            dialog = null
            workspace.delete(tab, d.entries)
        }
        is BrowserDialog.Compress -> NameDialog(
            title = "压缩为 zip",
            initial = (d.entries.singleOrNull()?.let { PosixPath.baseName(it.name) } ?: PosixPath.name(tab.path).ifEmpty { "压缩包" }) + ".zip",
            confirm = "压缩",
            selectBaseName = true,
            validate = ::validateName,
            onDismiss = { dialog = null },
        ) {
            dialog = null
            workspace.compress(tab, d.entries, it.trim().let { n -> if (n.endsWith(".zip", true)) n else "$n.zip" })
        }
        is BrowserDialog.Properties -> PropertiesDialog(tab.backend, d.entry) { dialog = null }
        BrowserDialog.PasteConflict -> ConflictDialog(
            names = workspace.clipboard?.entries?.filter { tab.containsName(it.name) }?.map { it.name }.orEmpty(),
            onDismiss = { dialog = null },
        ) { policy ->
            dialog = null
            workspace.paste(tab, policy)
        }
        is BrowserDialog.SendTo -> SendToDialog(
            workspace = workspace,
            from = tab,
            onDismiss = { dialog = null },
        ) { target ->
            dialog = null
            tab.clearSelection()
            workspace.transfer(tab.backend, d.entries, target, move = false, policy = ConflictPolicy.KeepBoth)
        }
        BrowserDialog.PickLocal -> LocalPickerDialog(
            workspace = workspace,
            title = "上传到 ${PosixPath.name(tab.path).ifEmpty { "/" }}",
            onDismiss = { dialog = null },
        ) { backend, picked ->
            dialog = null
            workspace.transfer(backend, picked, tab, move = false, policy = ConflictPolicy.KeepBoth)
        }
    }
}

private fun validateName(name: String): String? {
    val n = name.trim()
    return when {
        n.isEmpty() -> "名字不能为空"
        !PosixPath.isValidName(n) -> "名字里不能有 / ，也不能是 . 或 .."
        n.length > 255 -> "名字太长了"
        else -> null
    }
}

@Composable
private fun Breadcrumbs(tab: FileTab) {
    val scheme = MaterialTheme.colorScheme
    val mono = LocalFilesStyle.current.mono
    val scroll = rememberScrollState()
    val crumbs = remember(tab.path, tab.backend) { PosixPath.breadcrumbs(tab.path, tab.backend.rootLabel) }
    // 路径变了就滚到最右边：当前目录永远可见
    LaunchedEffect(tab.path, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Row(
        Modifier.fillMaxWidth().background(scheme.surface).padding(start = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f).horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
            crumbs.forEachIndexed { i, crumb ->
                val last = i == crumbs.lastIndex
                if (i > 1 || (i == 1 && crumbs[0].label != "/")) {
                    Text("/", style = MaterialTheme.typography.bodyMedium.copy(fontFamily = mono), color = scheme.onSurfaceVariant)
                }
                Text(
                    crumb.label,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = !last) { tab.navigate(crumb.path) }
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = mono),
                    color = if (last) scheme.onSurface else scheme.primary,
                    maxLines = 1,
                )
            }
        }
        ChromeAction("上级", enabled = PosixPath.parent(tab.path) != null) { tab.up() }
    }
}

@Composable
private fun ActionRow(
    tab: FileTab,
    isRemote: Boolean,
    onSearch: () -> Unit,
    onNewFolder: () -> Unit,
    onTransfer: () -> Unit,
    onProperties: () -> Unit,
) {
    var sortMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChromeAction("搜索", onClick = onSearch)
        Box {
            ChromeAction("${tab.sort.key.label}${if (tab.sort.ascending) "↑" else "↓"}") { sortMenu = true }
            DropdownMenu(sortMenu, { sortMenu = false }) {
                for (key in SortKey.entries) {
                    val current = tab.sort.key == key
                    DropdownMenuItem(
                        text = { Text(key.label + if (current) (if (tab.sort.ascending) "  ↑ 升序" else "  ↓ 降序") else "") },
                        onClick = {
                            // 再点一次当前的排序键 = 翻转方向；大小/时间默认从大到小、从新到旧
                            tab.updateSort(
                                if (current) tab.sort.copy(ascending = !tab.sort.ascending)
                                else tab.sort.copy(key = key, ascending = key == SortKey.Name || key == SortKey.Type),
                            )
                            sortMenu = false
                        },
                    )
                }
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text((if (tab.sort.foldersFirst) "✓ " else "    ") + "文件夹优先") },
                    onClick = {
                        tab.updateSort(tab.sort.copy(foldersFirst = !tab.sort.foldersFirst))
                        sortMenu = false
                    },
                )
            }
        }
        ChromeAction("新建", onClick = onNewFolder)
        ChromeAction("上传", onClick = onTransfer)
        ChromeAction("刷新") { tab.refresh(keepPosition = true) }
        Box {
            ChromeAction("更多") { moreMenu = true }
            DropdownMenu(moreMenu, { moreMenu = false }) {
                DropdownMenuItem(
                    text = { Text((if (tab.showHidden) "✓ " else "    ") + "显示隐藏文件") },
                    onClick = {
                        tab.updateShowHidden(!tab.showHidden)
                        moreMenu = false
                    },
                )
                DropdownMenuItem(text = { Text("    全选") }, onClick = {
                    tab.selectAll()
                    moreMenu = false
                })
                DropdownMenuItem(text = { Text("    当前目录属性") }, onClick = {
                    onProperties()
                    moreMenu = false
                })
                if (isRemote) {
                    DropdownMenuItem(text = { Text("    下载：先长按选中文件") }, enabled = false, onClick = {})
                }
            }
        }
    }
}

@Composable
private fun SearchRow(tab: FileTab, onClose: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var text by remember(tab) { mutableStateOf(tab.filter) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(
        Modifier.fillMaxWidth().background(scheme.surface).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).padding(vertical = 8.dp)) {
            if (text.isEmpty()) {
                Text("输入即过滤当前目录；回车搜索子目录（支持 * ?）", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 1)
            }
            BasicTextField(
                value = text,
                onValueChange = {
                    text = it
                    tab.updateFilter(it)
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = scheme.onSurface),
                cursorBrush = SolidColor(scheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { tab.search(text) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
        ChromeAction("搜子目录", emphasized = true, enabled = text.isNotBlank()) { tab.search(text) }
        ChromeAction("✕", onClick = onClose)
    }
    tab.searchResults?.let { results ->
        Text(
            if (tab.searching) "正在搜索 ${PosixPath.name(tab.path).ifEmpty { "/" }} 及子目录… 已找到 ${results.size} 项"
            else "在 ${PosixPath.name(tab.path).ifEmpty { "/" }} 及子目录里找到 ${results.size} 项",
            modifier = Modifier.fillMaxWidth().background(scheme.surface).padding(horizontal = 12.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SelectionBar(
    tab: FileTab,
    isRemote: Boolean,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onDelete: () -> Unit,
    onCompress: () -> Unit,
    onExtract: () -> Unit,
    onRename: () -> Unit,
    onProperties: () -> Unit,
    onTransfer: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var more by remember { mutableStateOf(false) }
    val picked = tab.selection.values
    val single = picked.size == 1
    val allZips = picked.isNotEmpty() && picked.all { !it.isDirectory && FileKinds.of(it) == com.ywr.waypoint.core.files.FileKind.Archive }
    Column(Modifier.fillMaxWidth().background(scheme.surface)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            ChromeAction("✕") { tab.clearSelection() }
            Text(
                "已选 ${picked.size} 项",
                modifier = Modifier.weight(1f).padding(start = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.primary,
            )
            ChromeAction("全选") { tab.selectAll() }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChromeAction("复制", onClick = onCopy)
            ChromeAction("移动", onClick = onCut)
            ChromeAction("删除", onClick = onDelete)
            ChromeAction("压缩", onClick = onCompress)
            ChromeAction("解压", enabled = allZips, onClick = onExtract)
            ChromeAction(if (isRemote) "下载" else "上传", emphasized = true, onClick = onTransfer)
            Box {
                ChromeAction("更多") { more = true }
                DropdownMenu(more, { more = false }) {
                    DropdownMenuItem(text = { Text("重命名") }, enabled = single, onClick = {
                        more = false
                        onRename()
                    })
                    DropdownMenuItem(text = { Text("属性") }, enabled = single, onClick = {
                        more = false
                        onProperties()
                    })
                }
            }
        }
    }
}

// ── 列表 ──────────────────────────────────────────────────────────────────

@Composable
internal fun FileList(
    tab: FileTab,
    list: List<FileEntry>,
    showParent: Boolean,
    previewingPath: String?,
    onOpen: (FileEntry) -> Unit,
    onLongPress: (FileEntry) -> Unit,
    alwaysSelecting: Boolean = false,
) {
    // 「今年」只算一次；格式化用的 Calendar 整个列表共用一个（都在主线程上）
    val calendar = remember { Calendar.getInstance() }
    val now = remember(list) { System.currentTimeMillis() }
    val selecting = alwaysSelecting || tab.selecting
    DisposableEffect(tab) {
        tab.listAttached = true
        onDispose { tab.listAttached = false }
    }
    LazyColumn(
        state = tab.listState,
        modifier = Modifier.fillMaxSize().drawWithContent {
            drawContent()
            tab.onListDrawn()
        },
    ) {
        items(list, key = { it.path }, contentType = { 0 }) { entry ->
            FileRow(
                entry = entry,
                selected = tab.selection.containsKey(entry.path),
                previewing = entry.path == previewingPath,
                selecting = selecting,
                showParent = showParent,
                now = now,
                calendar = calendar,
                onClick = { onOpen(entry) },
                onLongClick = { onLongPress(entry) },
            )
        }
    }
}

/** 高密度的一行（52dp）：图标 · 名字 / 等宽小字的 大小·时间·权限 · 选择标记。 */
@Composable
private fun FileRow(
    entry: FileEntry,
    selected: Boolean,
    previewing: Boolean,
    selecting: Boolean,
    showParent: Boolean,
    now: Long,
    calendar: Calendar,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val kind = remember(entry) { FileKinds.of(entry) }
    val secondary = remember(entry, showParent, now) {
        buildString {
            if (showParent) {
                append(PosixPath.parent(entry.path) ?: "/")
                if (!entry.isDirectory) append("  ·  ").append(Formats.size(entry.size))
                return@buildString
            }
            if (!entry.isDirectory && entry.size >= 0) append(Formats.size(entry.size)).append("  ·  ")
            val time = Formats.shortTime(entry.modifiedMillis, now, calendar)
            if (time.isNotEmpty()) append(time)
            val mode = Formats.mode(entry.mode)
            if (mode.isNotEmpty()) append("  ·  ").append(mode)
            entry.linkTarget?.let { append("  → ").append(it) }
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .background(
                when {
                    selected -> scheme.primary.copy(alpha = 0.16f)
                    previewing -> scheme.surfaceVariant
                    else -> Color.Transparent
                },
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FileIcon(entry, kind)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                entry.name,
                style = MaterialTheme.typography.bodyMedium,
                color = if (entry.isHidden) scheme.onSurfaceVariant else scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
            Text(
                secondary,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono),
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selecting) {
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .then(
                        if (selected) Modifier.background(scheme.primary)
                        else Modifier.border(1.5.dp, scheme.onSurfaceVariant, CircleShape),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) Text("✓", style = MaterialTheme.typography.bodySmall, color = scheme.onPrimary)
            }
        }
    }
}

// ── 底部：任务、状态 ──────────────────────────────────────────────────────

@Composable
private fun TaskBars(workspace: FilesWorkspace) {
    val scheme = MaterialTheme.colorScheme
    val colors = LocalFilesStyle.current.colors
    for (task in workspace.tasks.tasks) {
        Column(Modifier.fillMaxWidth().background(scheme.surface).padding(start = 12.dp, end = 4.dp, top = 2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    val status = task.status
                    Text(
                        when (status) {
                            FileTask.Status.Running -> task.title + if (task.totalBytes > 0) {
                                "  ${Formats.size(task.doneBytes)} / ${Formats.size(task.totalBytes)}"
                            } else if (task.doneBytes > 0) {
                                "  ${Formats.size(task.doneBytes)}"
                            } else {
                                ""
                            }
                            is FileTask.Status.Done -> status.summary
                            is FileTask.Status.Failed -> "${task.title} 失败：${status.message}"
                            FileTask.Status.Cancelled -> "${task.title}：已取消"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = when (status) {
                            is FileTask.Status.Failed -> colors.error
                            is FileTask.Status.Done -> colors.ok
                            else -> scheme.onSurface
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (task.status == FileTask.Status.Running && task.detail.isNotEmpty()) {
                        Text(
                            task.detail,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono),
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.StartEllipsis,
                        )
                    }
                }
                ChromeAction(if (task.status == FileTask.Status.Running) "取消" else "✕") { workspace.tasks.dismiss(task) }
            }
            if (task.status == FileTask.Status.Running) {
                if (task.totalBytes > 0) {
                    LinearProgressIndicator(
                        progress = { (task.doneBytes.toFloat() / task.totalBytes).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        color = scheme.primary,
                        trackColor = scheme.outline,
                    )
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = scheme.primary, trackColor = scheme.outline)
                }
            }
        }
    }
}

/** 底部状态栏：左边是条目数/选中数，右边是容量。 */
@Composable
private fun StatusBar(tab: FileTab) {
    val scheme = MaterialTheme.colorScheme
    val mono = LocalFilesStyle.current.mono
    Row(
        Modifier.fillMaxWidth().background(scheme.surface).padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val left = if (tab.selecting) {
            val picked = tab.selection.values
            val bytes = picked.sumOf { if (it.isDirectory || it.size < 0) 0L else it.size }
            val dirs = picked.count { it.isDirectory }
            "选中 ${picked.size} 项" + (if (bytes > 0) " · ${Formats.size(bytes)}" else "") + (if (dirs > 0) " · 含 $dirs 个文件夹" else "")
        } else {
            val shown = (tab.searchResults ?: tab.entries).size
            val hidden = tab.totalCount - tab.entries.size
            "$shown 项" + if (tab.searchResults == null && hidden > 0) "（另有 $hidden 项未显示）" else ""
        }
        Text(
            left,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = if (tab.selecting) scheme.primary else scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // 多选时把整行让给选中信息
        val right = if (tab.selecting) "" else buildString {
            tab.space?.let { append("可用 ${Formats.size(it.freeBytes)} / ${Formats.size(it.totalBytes)}") }
            tab.lastLoad?.let {
                if (isNotEmpty()) append("  ·  ")
                append(it)
            }
        }
        if (right.isNotEmpty()) {
            Text(right, style = MaterialTheme.typography.bodySmall.copy(fontFamily = mono), color = scheme.onSurfaceVariant, maxLines = 1)
        }
    }
}
