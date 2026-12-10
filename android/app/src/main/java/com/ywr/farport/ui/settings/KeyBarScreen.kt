package com.ywr.farport.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ywr.farport.R
import com.ywr.farport.core.base.WpLog
import com.ywr.farport.core.base.tx
import com.ywr.farport.data.Settings
import com.ywr.farport.feature.terminal.BarKey
import com.ywr.farport.feature.terminal.KeyAction
import com.ywr.farport.feature.terminal.KeyBarCodec
import com.ywr.farport.feature.terminal.KeyBarConfig
import com.ywr.farport.feature.terminal.KeyBarPreset
import com.ywr.farport.feature.terminal.KeyText
import com.ywr.farport.ui.ChoiceRow
import com.ywr.farport.ui.SectionTitle
import com.ywr.farport.ui.SettingBlock
import com.ywr.farport.ui.TextAction
import com.ywr.farport.ui.TopBar
import com.ywr.farport.ui.shell.ConfirmDialog
import com.ywr.farport.ui.theme.MonoFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 正在编辑的键：第 [row] 组第 [index] 个（[index] = 组长度 → 新加一个）。 */
private class Editing(val row: Int, val index: Int, val key: BarKey)

/**
 * 设置 → 快捷键盘：两组键的预览（点一个键编辑，「+」加一个）、一排 / 两排、三个预设一键套用、导出 / 导入 JSON、恢复默认。
 * 改动立即存盘，回到终端就生效。
 */
@Composable
fun KeyBarScreen(settings: Settings, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val config = settings.keyBar
    var notice by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var editing by remember { mutableStateOf<Editing?>(null) }
    var confirmReset by remember { mutableStateOf(false) }

    fun update(c: KeyBarConfig) {
        settings.keyBar = c
    }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val json = KeyBarCodec.encode(settings.keyBar)
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(json.toByteArray()) } ?: error(tx(R.string.can_t_open_the_selected_file)) }
            }
            notice = r.fold({ tx(R.string.keys_exported) to false }, { tx(R.string.keys_io_failed, it.message ?: it.javaClass.simpleName) to true })
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error(tx(R.string.can_t_open_the_selected_file))
                    KeyBarCodec.decode(bytes.decodeToString(), lenient = false)
                }
            }
            r.onSuccess {
                update(it)
                WpLog.event("app", "keybar.import", "keys" to it.keys.sumOf { k -> k.size })
            }
            notice = r.fold({ tx(R.string.keys_imported) to false }, { tx(R.string.keys_io_failed, it.message ?: it.javaClass.simpleName) to true })
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
        TopBar(tx(R.string.settings_section_keybar), onBack)

        SettingBlock(tx(R.string.settings_key_rows), tx(R.string.keys_rows_hint)) {
            ChoiceRow(listOf(1 to tx(R.string.key_rows_one), 2 to tx(R.string.key_rows_two)), config.rows) { update(config.copy(rows = it)) }
        }

        SectionTitle(tx(R.string.keys_layout_title))
        for (row in 0..1) {
            Text(
                tx(if (row == 0) R.string.keys_group_first else R.string.keys_group_second),
                modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            val keys = config.keys[row]
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for ((i, k) in keys.withIndex()) {
                    Chip(k.shown, tx(R.string.keys_a11y_edit, k.spoken()), active = false) { editing = Editing(row, i, k) }
                }
                if (keys.size < KeyBarConfig.MAX_KEYS_PER_ROW) {
                    Chip("+", tx(R.string.keys_add), active = true) { editing = Editing(row, keys.size, BarKey(KeyAction.Text, null, "")) }
                }
            }
        }
        Text(
            tx(R.string.keys_layout_hint),
            modifier = Modifier.padding(start = 4.dp, top = 6.dp),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(12.dp))
        SettingBlock(tx(R.string.keys_presets), tx(R.string.keys_presets_detail)) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                for (p in KeyBarPreset.entries.drop(1)) {
                    TextAction(tx(p.title), emphasized = p.config == config) {
                        update(p.config)
                        notice = tx(R.string.keys_preset_applied, tx(p.title)) to false
                    }
                }
            }
        }
        SettingBlock(tx(R.string.keys_backup), tx(R.string.keys_backup_detail)) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextAction(tx(R.string.keys_export), emphasized = true) { runCatching { export.launch("farport-keys.json") } }
                TextAction(tx(R.string.keys_import), emphasized = true) { runCatching { import.launch(arrayOf("application/json", "text/*", "*/*")) } }
                TextAction(tx(R.string.shell_reset), enabled = config != KeyBarPreset.DEFAULT, color = scheme.error) { confirmReset = true }
            }
        }
        notice?.let { (text, err) ->
            Text(text, Modifier.padding(4.dp), style = MaterialTheme.typography.bodySmall, color = if (err) scheme.error else scheme.primary)
        }
        Spacer(Modifier.height(24.dp))
    }

    editing?.let { e ->
        KeyEditor(
            e.key,
            isNew = e.index >= config.keys[e.row].size,
            onDismiss = { editing = null },
            onSave = { k ->
                update(config.copy(keys = config.keys.mapIndexed { r, list -> if (r != e.row) list else if (e.index < list.size) list.toMutableList().also { it[e.index] = k } else list + k }))
                editing = null
            },
            onDelete = {
                update(config.copy(keys = config.keys.mapIndexed { r, list -> if (r != e.row) list else list.filterIndexed { i, _ -> i != e.index } }))
                editing = null
            },
            onMove = { delta ->
                update(config.copy(keys = move(config.keys, e.row, e.index, delta)))
                editing = null
            },
        )
    }
    if (confirmReset) {
        ConfirmDialog(
            title = tx(R.string.keys_reset_title),
            detail = tx(R.string.keys_reset_detail),
            confirm = tx(R.string.shell_reset),
            onConfirm = {
                update(KeyBarPreset.DEFAULT)
                notice = tx(R.string.keys_reset_done) to false
            },
            onDismiss = { confirmReset = false },
        )
    }
}

/** 挪一个键：[delta] = ±1 同组内左右挪；0 = 挪到另一组末尾。 */
internal fun move(keys: List<List<BarKey>>, row: Int, index: Int, delta: Int): List<List<BarKey>> {
    val m = keys.map { it.toMutableList() }
    val k = m[row].getOrNull(index) ?: return keys
    if (delta == 0) {
        val other = 1 - row
        if (m[other].size >= KeyBarConfig.MAX_KEYS_PER_ROW) return keys
        m[row].removeAt(index)
        m[other].add(k)
    } else {
        val to = (index + delta).coerceIn(0, m[row].lastIndex)
        m[row].removeAt(index)
        m[row].add(to, k)
    }
    return m
}

@Composable
private fun Chip(text: String, description: String, active: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) scheme.primary else scheme.surfaceVariant)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily), color = if (active) scheme.onPrimary else scheme.onSurface, maxLines = 1)
    }
}

/** 给显示文案的一组现成图标（Unicode 符号，不额外带图片资源）。 */
private const val ICONS = "⎋⇥⏎⌫⌃⌥⇧⌨▲▼◀▶↵★●✓"

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeyEditor(
    initial: BarKey,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (BarKey) -> Unit,
    onDelete: () -> Unit,
    onMove: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var action by remember { mutableStateOf(initial.action) }
    var label by remember { mutableStateOf(initial.label.orEmpty()) }
    var text by remember { mutableStateOf(initial.text.orEmpty()) }
    val labelOk = label.isEmpty() || KeyText.isValidLabel(label)
    val textError = if (action == KeyAction.Text) KeyText.error(text) else null
    val needsLabel = action == KeyAction.Text && label.isEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tx(if (isNew) R.string.keys_add else R.string.keys_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(tx(R.string.keys_action), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (a in KeyAction.entries) {
                        val name = if (a == KeyAction.Text) tx(R.string.keys_custom_text) else a.shownLabel()
                        Chip(name, BarKey(a).let { if (a == KeyAction.Text) name else it.spoken() }, active = a == action) { action = a }
                    }
                }
                if (action == KeyAction.Text) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        label = { Text(tx(R.string.keys_text_label)) },
                        isError = textError != null,
                        supportingText = { Text(textError ?: tx(R.string.keys_text_hint)) },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text(tx(R.string.keys_label_label)) },
                    singleLine = true,
                    isError = !labelOk || needsLabel,
                    supportingText = { Text(tx(if (action == KeyAction.Text) R.string.keys_label_hint_required else R.string.keys_label_hint)) },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    for (c in ICONS) TextAction(c.toString()) { label = c.toString() }
                }
                if (!isNew) {
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextAction(tx(R.string.keys_move_left)) { onMove(-1) }
                        TextAction(tx(R.string.keys_move_right)) { onMove(1) }
                        TextAction(tx(R.string.keys_move_row)) { onMove(0) }
                        TextAction(tx(R.string.keys_delete), color = scheme.error, onClick = onDelete)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(BarKey(action, label.takeIf { it.isNotEmpty() }, text.takeIf { action == KeyAction.Text })) },
                enabled = labelOk && textError == null && !needsLabel,
            ) { Text(tx(R.string.keys_save)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(tx(R.string.cancel)) } },
    )
}
