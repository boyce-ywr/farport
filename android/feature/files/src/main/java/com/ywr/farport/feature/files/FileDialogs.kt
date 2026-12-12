package com.ywr.farport.feature.files

import com.ywr.farport.core.base.fmt
import com.ywr.farport.core.base.tx
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ywr.farport.core.keyboard.PanelAlertDialog
import com.ywr.farport.core.keyboard.rememberPanelField
import com.ywr.farport.core.files.ConflictPolicy
import com.ywr.farport.core.files.FileBackend
import com.ywr.farport.core.files.FileEntry
import com.ywr.farport.core.files.FileKinds
import com.ywr.farport.core.files.FileTransfer
import com.ywr.farport.core.files.Formats
import com.ywr.farport.core.files.LocalBackend
import com.ywr.farport.core.files.OpMonitor
import com.ywr.farport.core.files.PosixPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 输入一个名字（新建文件夹 / 重命名 / 压缩包名）。[validate] 返回非 null 即错误提示。 */
@Composable
internal fun NameDialog(
    title: String,
    initial: String,
    confirm: String,
    selectBaseName: Boolean = false,
    validate: (String) -> String?,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember {
        // 重命名时默认只选中主文件名，扩展名留着
        val end = if (selectBaseName) PosixPath.baseName(initial).length else initial.length
        mutableStateOf(TextFieldValue(initial, TextRange(0, end)))
    }
    val problem = validate(value.text)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun submit() {
        if (problem == null) onConfirm(value.text)
    }
    // 文件名 / 文件夹名：用终端键盘面板（对话框底部），Enter = 确认；要打中文名时点输入框尾部的 ⌨ 切到系统键盘
    PanelAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                // 必须在对话框里面建：面板的位置（PanelHost）是对话框这个窗口给的
                val field = rememberPanelField(value, { value = it }, onDone = ::submit)
                field.Host {
                    OutlinedTextField(
                        value = value,
                        onValueChange = { value = it },
                        singleLine = true,
                        isError = problem != null,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submit() }),
                        trailingIcon = { field.Toggle() },
                        modifier = Modifier.fillMaxWidth().focusRequester(focus).then(field.modifier).inAppTextMenu(),
                    )
                }
                if (problem != null) {
                    Text(problem, modifier = Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = ::submit, enabled = problem == null) { Text(confirm) } },
        dismissButton = { TextButton(onDismiss) { Text(tx(R.string.fm_cancel)) } },
    )
}

@Composable
internal fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    destructive: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            TextButton(onConfirm) {
                Text(confirm, color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(tx(R.string.fm_cancel)) } },
    )
}

/** 粘贴时目标目录里已有同名项：问一次，对这批全部生效。 */
@Composable
internal fun ConflictDialog(names: List<String>, onDismiss: () -> Unit, onPick: (ConflictPolicy) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tx(R.string.fm_name_conflict_s, names.size)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    names.take(5).joinToString("\n") + if (names.size > 5) "\n…" else "",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(tx(R.string.fm_the_destination_already_has_a_file), modifier = Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
                DialogChoice(tx(R.string.fm_keep_both), tx(R.string.fm_the_incoming_one_is_renamed_to)) { onPick(ConflictPolicy.KeepBoth) }
                DialogChoice(tx(R.string.fm_overwrite), tx(R.string.fm_files_with_the_same_name_are)) { onPick(ConflictPolicy.Overwrite) }
                DialogChoice(tx(R.string.fm_skip), tx(R.string.fm_leave_conflicting_items_alone_and_handle)) { onPick(ConflictPolicy.Skip) }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onDismiss) { Text(tx(R.string.fm_cancel)) } },
    )
}

@Composable
private fun DialogChoice(title: String, detail: String, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** 选一个别的标签作为上传/复制的目标。 */
@Composable
internal fun SendToDialog(workspace: FilesWorkspace, from: FileTab, onDismiss: () -> Unit, onPick: (FileTab) -> Unit) {
    val targets = workspace.tabs.filter { it !== from && it.error == null }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tx(R.string.fm_upload_to)) },
        text = {
            Column {
                if (targets.isEmpty()) {
                    Text(
                        tx(R.string.fm_no_other_location_is_open_yet),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                for (t in targets) DialogChoice(t.backend.displayName, t.path) { onPick(t) }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onDismiss) { Text(tx(R.string.fm_cancel)) } },
    )
}

/** 属性：名字、位置、类型、大小、时间、权限、链接目标。文件夹的大小按需递归统计。 */
@Composable
internal fun PropertiesDialog(backend: FileBackend, entry: FileEntry, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var folderSize by remember { mutableStateOf<String?>(null) }
    var counting by remember { mutableStateOf(false) }
    var fresh by remember { mutableStateOf(entry) }
    LaunchedEffect(entry.path) {
        // 目录属性是凭路径拼出来的，这里补一次真实的 stat
        runCatching { withContext(Dispatchers.IO) { backend.stat(entry.path) } }.getOrNull()?.let { fresh = it }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(fresh.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Selectable {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PropertyRow(tx(R.string.fm_prop_location), "${backend.displayName}  ${PosixPath.parent(fresh.path) ?: "/"}")
                    PropertyRow(tx(R.string.fm_prop_type), if (fresh.isDirectory) tx(R.string.fm_folder) else FileKinds.of(fresh).label + fresh.extension.let { if (it.isEmpty()) "" else tx(R.string.fm_ext_suffix, it) })
                    if (fresh.isDirectory) {
                        PropertyRow(tx(R.string.fm_prop_size), folderSize ?: if (counting) tx(R.string.fm_counting) else "—")
                    } else {
                        PropertyRow(tx(R.string.fm_prop_size), if (fresh.size < 0) "—" else tx(R.string.fm_size_with_bytes, Formats.size(fresh.size), fmt("%,d", fresh.size)))
                    }
                    PropertyRow(tx(R.string.fm_prop_modified), Formats.fullTime(fresh.modifiedMillis).let { t -> if (fresh.modifiedMillis > 0) "$t  ${Formats.zoneOffset(fresh.modifiedMillis)}" else t })
                    if (fresh.mode >= 0) PropertyRow(tx(R.string.fm_prop_permissions), "${Formats.mode(fresh.mode)}  ${Formats.modeOctal(fresh.mode)}")
                    fresh.linkTarget?.let { PropertyRow(tx(R.string.fm_prop_link_target), it) }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(tx(R.string.fm_close)) } },
        dismissButton = {
            if (fresh.isDirectory && folderSize == null) {
                TextButton(enabled = !counting, onClick = {
                    counting = true
                    scope.launch {
                        folderSize = try {
                            withContext(Dispatchers.IO) {
                                val monitor = object : OpMonitor {
                                    override val cancelled: Boolean get() = !isActive
                                }
                                val t = FileTransfer.measure(backend, listOf(fresh), monitor)
                                tx(R.string.fm_file_s_subfolder_s, Formats.size(t.bytes), t.files, t.directories - 1)
                            }
                        } catch (e: Exception) {
                            tx(R.string.fm_counting_failed, e.message)
                        }
                        counting = false
                    }
                }) { Text(tx(R.string.fm_count_size)) }
            }
        },
    )
}

@Composable
internal fun PropertyRow(label: String, value: String) {
    Row {
        Text(label, modifier = Modifier.width(72.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono), color = MaterialTheme.colorScheme.onSurface)
    }
}

/**
 * 应用内的本机文件选择器（上传到 SFTP、导入私钥文件时用）：一个只带勾选的迷你文件列表，
 * 不调用系统的文档选择器，也不跳别的应用。
 *
 * @param singleFile true 时只能选一个文件（点一下就是它），不能选文件夹
 */
@Composable
fun LocalPickerDialog(
    workspace: FilesWorkspace,
    title: String,
    onDismiss: () -> Unit,
    confirmLabel: String = tx(R.string.fm_upload),
    singleFile: Boolean = false,
    onPick: (FileBackend, List<FileEntry>) -> Unit,
) {
    val tab = remember { FileTab(LocalBackend(workspace.localHome), workspace).also { it.start(null) } }
    DisposableEffect(tab) { onDispose { tab.dispose() } }
    val scheme = MaterialTheme.colorScheme
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.86f),
            shape = RoundedCornerShape(16.dp),
            color = scheme.background,
        ) {
            Column {
                Row(Modifier.fillMaxWidth().background(scheme.surface).padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(title, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            tab.path,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalFilesStyle.current.mono),
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.StartEllipsis,
                        )
                    }
                    ChromeAction(tx(R.string.fm_up), enabled = PosixPath.parent(tab.path) != null) { tab.up() }
                }
                HorizontalDivider(color = scheme.outline)
                Box(Modifier.weight(1f)) {
                    when {
                        tab.error != null -> CenterMessage(tx(R.string.fm_can_t_read_this_folder), detail = tab.error, isError = true, action = tx(R.string.fm_up)) { tab.up() }
                        tab.loading && tab.entries.isEmpty() -> CenterMessage(tx(R.string.fm_reading))
                        tab.entries.isEmpty() -> CenterMessage(tx(R.string.fm_empty_folder))
                        else -> FileList(
                            tab = tab,
                            list = tab.entries,
                            showParent = false,
                            previewingPath = null,
                            // 点文件夹是进去，点文件是勾选；长按可以勾选整个文件夹
                            onOpen = {
                                when {
                                    it.isDirectory -> tab.navigate(it.path)
                                    singleFile -> {
                                        tab.clearSelection()
                                        tab.toggle(it)
                                    }
                                    else -> tab.toggle(it)
                                }
                            },
                            onLongPress = { if (!singleFile) tab.toggle(it) },
                            alwaysSelecting = true,
                        )
                    }
                }
                HorizontalDivider(color = scheme.outline)
                Row(Modifier.fillMaxWidth().background(scheme.surface).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when {
                            tab.selection.isNotEmpty() -> tx(R.string.fm_n_selected, tab.selection.size)
                            singleFile -> tx(R.string.fm_tap_a_file_to_select_it)
                            else -> tx(R.string.fm_tap_files_to_tick_them_long)
                        },
                        modifier = Modifier.weight(1f).padding(start = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                    ChromeAction(tx(R.string.fm_cancel), onClick = onDismiss)
                    ChromeAction(confirmLabel, emphasized = true, enabled = tab.selection.isNotEmpty()) {
                        onPick(LocalBackend(workspace.localHome), tab.selectedEntries())
                    }
                }
            }
        }
    }
}
