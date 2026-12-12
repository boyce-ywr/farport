package com.ywr.farport.feature.files

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.heightIn
import com.ywr.farport.core.base.tx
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ywr.farport.core.files.ConflictPolicy
import com.ywr.farport.core.files.FileBackend
import com.ywr.farport.core.files.FileEntry
import com.ywr.farport.core.files.FileKinds
import com.ywr.farport.core.files.FileListing
import com.ywr.farport.core.files.Formats
import com.ywr.farport.core.files.PosixPath
import com.ywr.farport.core.files.SortKey
import com.ywr.farport.feature.files.preview.MediaStream
import com.ywr.farport.feature.files.preview.PreviewPane
import java.util.Calendar

/**
 * 文件页上的收藏开关。数据在 App 层（收藏跨位置、要和主机库对照），这里只负责画星标和转发点按。
 * 实现方读的状态必须是可观察的（Compose state），星标才会跟着变。
 */
interface FavoriteHooks {
    /** 这个位置能不能收藏（临时位置、找不到对应主机时不显示星标）。 */
    fun supports(tab: FileTab): Boolean

    fun isFavorite(tab: FileTab, path: String): Boolean

    /** [entries] 全都已收藏 → 全部取消；否则把没收藏的收进来。结果提示由实现方给。 */
    fun toggle(tab: FileTab, entries: List<FileEntry>)
}

/**
 * 位置出错时的出路（数据在 App 层：主机库、共享连接）。
 */
interface LocationHooks {
    /** 这个位置对应一台可编辑的已保存主机时，返回「去编辑它」；否则 null（不显示按钮）。 */
    fun editHost(tab: FileTab): (() -> Unit)?

    /** 「重试」：重新建这个位置（主机配置改过也会用新配置连），回到同一目录。 */
    fun reconnect(tab: FileTab)
}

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
    /** false：不画顶部的位置标签条（外壳自己画了位置栏，或者是会话里的文件抽屉）。 */
    showTabStrip: Boolean = true,
    /** 非 null：路径栏显示 ☆ / ★，多选时选择栏出现「收藏」。 */
    favorites: FavoriteHooks? = null,
    /** 非 null：连不上时「重试」走它（重建连接），并多一个「编辑主机」。 */
    location: LocationHooks? = null,
    /** 非 null：这台主机有连着的终端会话时，路径菜单里多一项「在终端中插入路径」。 */
    terminal: TerminalHooks? = null,
    /**
     * 底部那句提示离底边多高。贴着屏幕底的宿主（会话里的文件抽屉）要抬高：复制后系统会在左下角弹剪贴板预览，
     * 提示压在它下面就看不全「已复制：…」了。
     */
    messageLift: Dp = 56.dp,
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
            if (showTabStrip && (twoPane || preview == null)) TabStrip(workspace, onBack, onAddLocation)
            when {
                tab == null -> CenterMessage(
                    tx(R.string.fm_no_location_is_open_yet),
                    detail = tx(R.string.fm_open_device_storage_grant_a_folder),
                    action = tx(R.string.fm_open_ellipsis),
                    onAction = onAddLocation,
                    art = FilesArt.NoLocation,
                )
                twoPane -> Row(Modifier.fillMaxSize()) {
                    BrowserPane(workspace, tab, searchOpen, { searchOpen = it }, preview, favorites, location, terminal, Modifier.weight(0.42f).fillMaxHeight())
                    Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outline))
                    Box(Modifier.weight(0.58f).fillMaxHeight()) {
                        if (preview != null) {
                            PreviewPane(workspace, preview, showBack = workspace.previews.size > 1, onClose = { workspace.closePreview() })
                        } else {
                            CenterMessage(tx(R.string.fm_tap_a_file_on_the_left), detail = tx(R.string.fm_text_images_audio_video_pdf_html))
                        }
                    }
                }
                preview != null -> PreviewPane(workspace, preview, showBack = true, onClose = { workspace.closePreview() })
                else -> BrowserPane(workspace, tab, searchOpen, { searchOpen = it }, null, favorites, location, terminal, Modifier.fillMaxSize())
            }
        }
        workspace.message?.let { msg ->
            Text(
                msg,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = messageLift)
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
        ChromeAction("‹", description = tx(R.string.fm_a11y_back), onClick = onBack)
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            workspace.tabs.forEachIndexed { i, t ->
                val active = i == workspace.activeIndex
                Row(
                    Modifier
                        .padding(horizontal = 2.dp)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) scheme.surfaceVariant else Color.Transparent)
                        .selectable(selected = active, role = Role.Tab) { workspace.activeIndex = i }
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
                    val closeLabel = tx(R.string.fm_a11y_close_tab, t.backend.displayName)
                    Box(
                        Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button) { workspace.close(t) }
                            .semantics { contentDescription = closeLabel },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("✕", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                }
            }
        }
        ChromeAction(tx(R.string.fm_add_glyph), emphasized = true, description = tx(R.string.fm_a11y_add_location), onClick = onAddLocation)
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
    favorites: FavoriteHooks?,
    location: LocationHooks?,
    terminal: TerminalHooks?,
    modifier: Modifier,
) {
    val fav = favorites?.takeIf { it.supports(tab) }
    val context = LocalContext.current
    val paths = remember(workspace, tab, terminal, context) {
        PathActions(workspace, tab, context.getSystemService(android.content.ClipboardManager::class.java), terminal)
    }
    var dialog by remember(tab) { mutableStateOf<BrowserDialog?>(null) }
    val isRemote = tab.backend.kind == FileBackend.Kind.Sftp

    fun open(entry: FileEntry) {
        when {
            tab.selecting -> tab.toggle(entry)
            entry.isDirectory -> tab.navigate(entry.path)
            // 图片 / 视频：带上同目录的媒体项，进连续浏览；顺序与列表此刻显示的一致
            else -> workspace.preview(tab.backend, entry, stream = MediaStream.siblings(tab.searchResults ?: tab.entries, entry))
        }
    }

    fun requestPaste() {
        val clip = workspace.clipboard ?: return
        val sameDir = clip.backend.id == tab.backend.id && clip.entries.all { PosixPath.parent(it.path) == tab.path }
        when {
            clip.cut && sameDir -> {
                workspace.clipboard = null
                workspace.toast(tx(R.string.fm_already_in_this_folder))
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
                favorites = fav,
                paths = paths,
            )
        } else {
            Breadcrumbs(tab, fav, paths)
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
                    paths = paths,
                    onSearch = { onSearchOpen(true) },
                    onNewFolder = { dialog = BrowserDialog.NewFolder },
                    onTransfer = {
                        if (isRemote) dialog = BrowserDialog.PickLocal
                        else workspace.toast(tx(R.string.fm_long_press_to_select_the_files))
                    },
                    onProperties = {
                        dialog = BrowserDialog.Properties(
                            FileEntry(tab.path, PosixPath.name(tab.path).ifEmpty { tab.backend.rootLabel }, com.ywr.farport.core.files.FileType.Directory),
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
                tab.error != null -> {
                    // 连不上（不是「目录不在了」）：除了重试，还能直接去改这台主机的地址 / 凭据
                    val edit = if (tab.missing) null else location?.editHost(tab)
                    CenterMessage(
                        tx(R.string.fm_can_t_open_this_location),
                        detail = tab.error,
                        isError = true,
                        action = tx(R.string.fm_retry),
                        onAction = { if (location != null && !tab.missing) location.reconnect(tab) else tab.refresh() },
                        secondary = edit?.let { tx(R.string.fm_edit_host) },
                        onSecondary = { edit?.invoke() },
                        where = tab.backend.displayName + "  " + tab.target,
                        art = FilesArt.Unreachable,
                    )
                }
                tab.loading && list.isEmpty() -> tab.connectStep.let { step ->
                    if (step != null) {
                        CenterMessage(tx(R.string.fm_connecting_to, tab.backend.displayName), detail = step, progress = true)
                    } else {
                        CenterMessage(tx(R.string.fm_reading))
                    }
                }
                list.isEmpty() -> CenterMessage(
                    when {
                        results != null && tab.searching -> tx(R.string.fm_searching)
                        results != null -> tx(R.string.fm_no_matching_files_found)
                        tab.filter.isNotEmpty() -> tx(R.string.fm_nothing_in_this_folder_has_in, tab.filter)
                        tab.totalCount > 0 -> tx(R.string.fm_only_hidden_files_here, tab.totalCount)
                        else -> tx(R.string.fm_empty_folder)
                    },
                    detail = if (results == null && tab.filter.isEmpty() && tab.totalCount == 0) tx(R.string.fm_empty_folder_detail) else null,
                    action = if (results == null && tab.filter.isEmpty() && tab.totalCount > 0) tx(R.string.fm_show_hidden_files) else null,
                    onAction = { tab.updateShowHidden(true) },
                    art = when {
                        results != null && tab.searching -> null
                        results != null || tab.filter.isNotEmpty() -> FilesArt.NoResults
                        else -> FilesArt.EmptyFolder
                    },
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
                    tx(R.string.fm_pending_summary, if (clip.cut) tx(R.string.fm_pending_move) else tx(R.string.fm_pending_copy), clip.entries.size, clip.backend.displayName),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                ChromeAction(tx(R.string.fm_paste_here), emphasized = true, enabled = tab.error == null, onClick = ::requestPaste)
                ChromeAction("✕") { workspace.clipboard = null }
            }
        }
        TaskBars(workspace)
        StatusBar(tab)
    }

    when (val d = dialog) {
        null -> {}
        BrowserDialog.NewFolder -> NameDialog(
            title = tx(R.string.fm_new_folder),
            initial = tx(R.string.fm_new_folder),
            confirm = tx(R.string.fm_create),
            validate = { name -> validateName(name) ?: if (tab.containsName(name.trim())) tx(R.string.fm_an_item_with_this_name_already) else null },
            onDismiss = { dialog = null },
        ) {
            dialog = null
            workspace.createFolder(tab, it)
        }
        is BrowserDialog.Rename -> NameDialog(
            title = tx(R.string.fm_rename),
            initial = d.entry.name,
            confirm = tx(R.string.fm_rename_confirm),
            selectBaseName = !d.entry.isDirectory,
            validate = { name ->
                validateName(name) ?: if (!name.trim().equals(d.entry.name, ignoreCase = true) && tab.containsName(name.trim())) tx(R.string.fm_an_item_with_this_name_already) else null
            },
            onDismiss = { dialog = null },
        ) {
            dialog = null
            if (it.trim() != d.entry.name) workspace.rename(tab, d.entry, it)
        }
        is BrowserDialog.Delete -> ConfirmDialog(
            title = tx(R.string.fm_delete_item_s, d.entries.size),
            text = buildString {
                append(d.entries.take(6).joinToString("\n") { (if (it.isDirectory) "📁 " else "") + it.name })
                if (d.entries.size > 6) append(tx(R.string.fm_and_more, d.entries.size))
                append(tx(R.string.fm_deleted_immediately_no_recycle_bin_can))
                if (d.entries.any { it.isDirectory }) append(tx(R.string.fm_folders_are_deleted_together_with_everything))
            },
            confirm = tx(R.string.fm_delete),
            destructive = true,
            onDismiss = { dialog = null },
        ) {
            dialog = null
            workspace.delete(tab, d.entries)
        }
        is BrowserDialog.Compress -> NameDialog(
            title = tx(R.string.fm_compress_to_zip),
            initial = (d.entries.singleOrNull()?.let { PosixPath.baseName(it.name) } ?: PosixPath.name(tab.path).ifEmpty { tx(R.string.fm_archive_default_name) }) + ".zip",
            confirm = tx(R.string.fm_compress),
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
            title = tx(R.string.fm_upload_to_2, PosixPath.name(tab.path).ifEmpty { "/" }),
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
        n.isEmpty() -> tx(R.string.fm_the_name_can_t_be_empty)
        !PosixPath.isValidName(n) -> tx(R.string.fm_the_name_can_t_contain_and)
        n.length > 255 -> tx(R.string.fm_the_name_is_too_long)
        else -> null
    }
}

@Composable
private fun Breadcrumbs(tab: FileTab, favorites: FavoriteHooks?, paths: PathActions) {
    val scheme = MaterialTheme.colorScheme
    val mono = LocalFilesStyle.current.mono
    val scroll = rememberScrollState()
    // 第一次连接 / 列表还空着时，面包屑先显示要去的目录（收藏跳转时立刻看到目标）
    val shown = if (tab.loading && tab.entries.isEmpty()) tab.target else tab.path
    val crumbs = remember(shown, tab.backend) { PosixPath.breadcrumbs(shown, tab.backend.rootLabel) }
    // 路径变了就滚到最右边：当前目录永远可见
    LaunchedEffect(shown, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    // 长按面包屑（哪一级、空白处都算）= 当前目录的路径菜单
    var pathMenu by remember { mutableStateOf(false) }
    val copyLabel = tx(R.string.fm_copy_path)
    Row(
        Modifier.fillMaxWidth().background(scheme.surface).padding(start = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) {
            Row(
                Modifier.fillMaxWidth().onLongPress(copyLabel) { pathMenu = true }.horizontalScroll(scroll),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                crumbs.forEachIndexed { i, crumb ->
                    val last = i == crumbs.lastIndex
                    if (i > 1 || (i == 1 && crumbs[0].label != "/")) {
                        Text("/", style = MaterialTheme.typography.bodyMedium.copy(fontFamily = mono), color = scheme.onSurfaceVariant)
                    }
                    Text(
                        crumb.label,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            // 最后一级本来就点不了，它的长按由外面那一整条接
                            .then(
                                if (last) Modifier
                                else Modifier.combinedClickable(onLongClickLabel = copyLabel, onLongClick = { pathMenu = true }) { tab.navigate(crumb.path) },
                            )
                            .padding(horizontal = 6.dp, vertical = 14.dp),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = mono),
                        color = if (last) scheme.onSurface else scheme.primary,
                        maxLines = 1,
                    )
                }
            }
            DropdownMenu(pathMenu, { pathMenu = false }) {
                PathMenuItems(paths, shown, isDirectory = true) { pathMenu = false }
            }
        }
        // 收藏当前目录：出错（目录不在了、连不上）时不给收藏
        if (favorites != null && tab.error == null && tab.connectStep == null) {
            val on = favorites.isFavorite(tab, tab.path)
            val here = FileEntry(tab.path, PosixPath.name(tab.path).ifEmpty { tab.backend.rootLabel }, com.ywr.farport.core.files.FileType.Directory)
            ChromeAction(if (on) "★" else "☆", emphasized = on, description = if (on) tx(R.string.fm_fav_remove_dir) else tx(R.string.fm_fav_add_dir)) {
                favorites.toggle(tab, listOf(here))
            }
        }
        ChromeAction(tx(R.string.fm_up), enabled = PosixPath.parent(tab.path) != null) { tab.up() }
    }
}


@Composable
private fun ActionRow(
    tab: FileTab,
    isRemote: Boolean,
    paths: PathActions,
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
        ChromeAction(tx(R.string.fm_search), onClick = onSearch)
        Box {
            ChromeAction("${tab.sort.key.label}${if (tab.sort.ascending) "↑" else "↓"}") { sortMenu = true }
            DropdownMenu(sortMenu, { sortMenu = false }) {
                for (key in SortKey.entries) {
                    val current = tab.sort.key == key
                    DropdownMenuItem(
                        text = { Text(key.label + if (current) (if (tab.sort.ascending) tx(R.string.fm_sort_ascending) else tx(R.string.fm_sort_descending)) else "") },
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
                    text = { Text((if (tab.sort.foldersFirst) "✓ " else "    ") + tx(R.string.fm_folders_first)) },
                    onClick = {
                        tab.updateSort(tab.sort.copy(foldersFirst = !tab.sort.foldersFirst))
                        sortMenu = false
                    },
                )
            }
        }
        ChromeAction(tx(R.string.fm_new_), onClick = onNewFolder)
        ChromeAction(tx(R.string.fm_upload), onClick = onTransfer)
        ChromeAction(tx(R.string.fm_refresh)) { tab.refresh(keepPosition = true) }
        Box {
            ChromeAction(tx(R.string.fm_more)) { moreMenu = true }
            DropdownMenu(moreMenu, { moreMenu = false }) {
                DropdownMenuItem(
                    text = { Text((if (tab.showHidden) "✓ " else "    ") + tx(R.string.fm_show_hidden_files)) },
                    onClick = {
                        tab.updateShowHidden(!tab.showHidden)
                        moreMenu = false
                    },
                )
                DropdownMenuItem(text = { Text(tx(R.string.fm_menu_select_all)) }, onClick = {
                    tab.selectAll()
                    moreMenu = false
                })
                DropdownMenuItem(text = { Text(tx(R.string.fm_menu_folder_properties)) }, onClick = {
                    onProperties()
                    moreMenu = false
                })
                PathMenuItems(paths, tab.path, isDirectory = true, indent = true) { moreMenu = false }
                if (isRemote) {
                    DropdownMenuItem(text = { Text(tx(R.string.fm_menu_download_hint)) }, enabled = false, onClick = {})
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
                Text(tx(R.string.fm_type_to_filter_this_folder_press), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 1)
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
        ChromeAction(tx(R.string.fm_search_subfolders), emphasized = true, enabled = text.isNotBlank()) { tab.search(text) }
        ChromeAction("✕", onClick = onClose)
    }
    tab.searchResults?.let { results ->
        Text(
            if (tab.searching) tx(R.string.fm_searching_and_subfolders_found_so_far, PosixPath.name(tab.path).ifEmpty { "/" }, results.size)
            else tx(R.string.fm_found_in_and_subfolders, PosixPath.name(tab.path).ifEmpty { "/" }, results.size),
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
    favorites: FavoriteHooks?,
    paths: PathActions,
) {
    val scheme = MaterialTheme.colorScheme
    var more by remember { mutableStateOf(false) }
    val picked = tab.selection.values
    val single = picked.size == 1
    val allZips = picked.isNotEmpty() && picked.all { !it.isDirectory && FileKinds.of(it) == com.ywr.farport.core.files.FileKind.Archive }
    Column(Modifier.fillMaxWidth().background(scheme.surface)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            ChromeAction("✕") { tab.clearSelection() }
            Text(
                tx(R.string.fm_n_selected, picked.size),
                modifier = Modifier.weight(1f).padding(start = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.primary,
            )
            if (favorites != null) {
                // 长按 = 多选（沿用）；收藏放在第一行最显眼处，长按后一眼可见、一下可点
                val allOn = picked.isNotEmpty() && picked.all { favorites.isFavorite(tab, it.path) }
                ChromeAction(if (allOn) tx(R.string.fm_unfav_selected) else tx(R.string.fm_fav_selected), emphasized = true) {
                    favorites.toggle(tab, tab.selectedEntries())
                }
            }
            ChromeAction(tx(R.string.fm_select_all)) { tab.selectAll() }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChromeAction(tx(R.string.fm_copy), onClick = onCopy)
            ChromeAction(tx(R.string.fm_move), onClick = onCut)
            ChromeAction(tx(R.string.fm_delete), onClick = onDelete)
            ChromeAction(tx(R.string.fm_compress), onClick = onCompress)
            ChromeAction(tx(R.string.fm_extract), enabled = allZips, onClick = onExtract)
            ChromeAction(if (isRemote) tx(R.string.fm_download) else tx(R.string.fm_upload), emphasized = true, onClick = onTransfer)
            Box {
                ChromeAction(tx(R.string.fm_more)) { more = true }
                DropdownMenu(more, { more = false }) {
                    DropdownMenuItem(text = { Text(tx(R.string.fm_rename)) }, enabled = single, onClick = {
                        more = false
                        onRename()
                    })
                    DropdownMenuItem(text = { Text(tx(R.string.fm_properties)) }, enabled = single, onClick = {
                        more = false
                        onProperties()
                    })
                    // 长按一项（列表、搜索结果都一样）→ 选中它 → 这里拿它的绝对路径；和重命名 / 属性一样只对单选开放。
                    // 不在工具条上另加按钮：窄屏上会把「更多」挤出屏幕
                    HorizontalDivider()
                    val one = picked.singleOrNull()
                    PathMenuItems(paths, one?.path.orEmpty(), one?.isDirectory != false, enabled = one != null) {
                        more = false
                        tab.clearSelection()
                    }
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
    // 数据层已经按路径去重；key 再保证一次唯一——重复的 key 会让 LazyColumn 直接抛异常崩掉整个应用
    val keys = remember(list) { FileListing.lazyKeys(list) }
    LazyColumn(
        state = tab.listState,
        modifier = Modifier.fillMaxSize().drawWithContent {
            drawContent()
            tab.onListDrawn()
        },
    ) {
        items(count = list.size, key = { keys[it] }, contentType = { 0 }) { i ->
            val entry = list[i]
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
    val openLabel = tx(R.string.fm_a11y_open)
    val selectLabel = tx(R.string.fm_a11y_select)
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
            .combinedClickable(onClickLabel = openLabel, onLongClickLabel = selectLabel, onClick = onClick, onLongClick = onLongClick)
            // 读屏：「文件夹 Download，12-08 07:15」这样一句；图标是画出来的，没有文字，类型要在这里说
            .semantics(mergeDescendants = true) {
                contentDescription = kind.label + " " + entry.name + (if (secondary.isEmpty()) "" else ", $secondary")
                if (selecting) this.selected = selected
            }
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
                    // 失败原因要看得全、抄得走：不截成两行，可以长按选中
                    val failed = status is FileTask.Status.Failed
                    val line = @Composable { Text(
                        when (status) {
                            FileTask.Status.Running -> task.title + if (task.totalBytes > 0) {
                                "  ${Formats.size(task.doneBytes)} / ${Formats.size(task.totalBytes)}"
                            } else if (task.doneBytes > 0) {
                                "  ${Formats.size(task.doneBytes)}"
                            } else {
                                ""
                            }
                            is FileTask.Status.Done -> status.summary
                            is FileTask.Status.Failed -> tx(R.string.fm_task_failed, task.title, status.message)
                            FileTask.Status.Cancelled -> tx(R.string.fm_task_cancelled, task.title)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = when (status) {
                            is FileTask.Status.Failed -> colors.error
                            is FileTask.Status.Done -> colors.ok
                            else -> scheme.onSurface
                        },
                        maxLines = if (failed) 8 else 2,
                        overflow = TextOverflow.Ellipsis,
                    ) }
                    if (failed) Selectable(content = line) else line()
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
                ChromeAction(if (task.status == FileTask.Status.Running) tx(R.string.fm_cancel) else "✕") { workspace.tasks.dismiss(task) }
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
            tx(R.string.fm_status_selected, picked.size) + (if (bytes > 0) " · ${Formats.size(bytes)}" else "") + (if (dirs > 0) tx(R.string.fm_status_selected_folders, dirs) else "")
        } else {
            val shown = (tab.searchResults ?: tab.entries).size
            val hidden = tab.totalCount - tab.entries.size
            tx(R.string.fm_n_items, shown) + if (tab.searchResults == null && hidden > 0) tx(R.string.fm_n_hidden_suffix, hidden) else ""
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
            tab.space?.let { append(tx(R.string.fm_free, Formats.size(it.freeBytes), Formats.size(it.totalBytes))) }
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
