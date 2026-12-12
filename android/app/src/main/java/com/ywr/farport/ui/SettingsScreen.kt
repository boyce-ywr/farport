package com.ywr.farport.ui

import com.ywr.farport.core.base.fmt
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import com.ywr.farport.core.keyboard.PathTextField
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ywr.farport.BuildConfig
import com.ywr.farport.Diagnostics
import com.ywr.farport.R
import com.ywr.farport.FarportApp
import com.ywr.farport.core.base.ProxyType
import com.ywr.farport.core.base.WpLog
import com.ywr.farport.core.base.tx
import com.ywr.farport.core.files.Formats
import com.ywr.farport.core.files.UploadPaths
import com.ywr.farport.core.rdp.RdpLibrary
import com.ywr.farport.data.MonoFont
import com.ywr.farport.data.Settings
import com.ywr.farport.data.ThemeMode
import com.ywr.farport.feature.remote.PointerMode
import com.ywr.farport.core.base.copyText
import com.ywr.farport.feature.files.Selectable
import com.ywr.farport.feature.remote.PredictiveScroll
import com.ywr.farport.feature.remote.ScrollSpeed
import com.ywr.farport.feature.terminal.KeyboardAsk
import com.ywr.farport.feature.terminal.TerminalKeyboard
import com.ywr.farport.feature.terminal.steppedFontSp
import com.ywr.farport.ui.settings.SettingItem
import com.ywr.farport.core.mux.OpenMode
import com.ywr.farport.ui.shell.openModeLabel
import com.ywr.farport.ui.settings.SettingsCatalog
import com.ywr.farport.ui.settings.SettingsSection
import com.ywr.farport.ui.shell.ConfirmDialog
import com.ywr.farport.ui.shell.PillarHeader
import com.ywr.farport.ui.theme.MonoFamily
import com.ywr.farport.ui.theme.loadFontFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 设置页（M4，D17 重排）：底栏的第四个一级页，页头和另外三页一样（标题 + 「⋯」里的主机库 / 密钥），没有返回箭头。
 * 改了立刻生效、立刻落盘，没有「保存」按钮。
 * 按 [SettingsCatalog] 分六区画：外观 / 终端 / 远控 / 网络与跳板 / 备份 / 实验室，每区 ≤ 6 项；页脚是版本与开源清单。
 * 危险操作（清除全部凭据、恢复默认设置）各自二次确认。
 *
 * @param onLanguageChanged 语言换了：由 Activity 重建界面（recreate），回来还停在设置页
 */
@Composable
fun SettingsScreen(
    app: FarportApp,
    /** 页头「⋯」里的密钥库（主机库是 [onHostLibrary]）。 */
    onKeys: () -> Unit,
    onPermissions: () -> Unit,
    onLicenses: () -> Unit,
    onRdpComponent: () -> Unit,
    onLanguageChanged: () -> Unit,
    /** 页头「⋯」里的主机库；「网络与跳板」里的跳板说明也去这里（跳板 / 隧道按主机配置）。 */
    onHostLibrary: () -> Unit,
    /** 「快捷键盘」→ 编辑按键 / 预设 / 导入导出页。 */
    onKeyBar: () -> Unit,
    /** 滚动位置由调用方持有：切到别的一级页、进「权限」「开源清单」再回来，还停在原来的地方。 */
    listState: LazyListState = rememberLazyListState(),
) {
    val settings = app.settings
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    // 操作结果就显示在对应的那张卡片里（放页面顶部的话，滚到下面就看不见了）
    var fontNotice by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var logNotice by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    // 日志占用：导出 / 清除之后重新数一次
    var logTick by remember { mutableIntStateOf(0) }
    val logSize = remember(logTick) { app.diagnostics.sizeBytes() }
    val crashCount = remember(logTick) { app.diagnostics.crashCount() }

    val pickFont = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) { importFont(app, uri) }
            result.fold(
                onSuccess = { name ->
                    settings.customFontName = name
                    settings.monoFont = MonoFont.Custom
                    app.applyFont()
                    fontNotice = tx(R.string.font_imported, name) to false
                },
                onFailure = { fontNotice = (it.message ?: tx(R.string.font_import_failed)) to true },
            )
        }
    }

    // 导出连接配置（备份）：hosts.json 同格式，含远程开机配置，不含任何密码 / 私钥
    var hostsNotice by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val exportHosts = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val json = com.ywr.farport.data.ConnectionsBackup.encode(app.hosts.hosts.toList(), app.favorites.items.toList())
        val count = app.hosts.hosts.size
        val favCount = app.favorites.items.size
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    (context.contentResolver.openOutputStream(uri, "wt") ?: error(tx(R.string.can_t_open_the_selected_file))).use { it.write(json.toByteArray()) }
                }
            }
            hostsNotice = result.fold(
                onSuccess = { tx(R.string.export_hosts_done, count, favCount) to false },
                onFailure = { tx(R.string.export_hosts_failed, it.message ?: it.javaClass.simpleName) to true },
            )
        }
    }

    // 导入连接配置：v2（连接 + 收藏）或旧版只有连接的 v1；按 id 覆盖 / 追加主机，收藏去重后追加
    val importHosts = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val c = withContext(Dispatchers.IO) {
                runCatching {
                    (context.contentResolver.openInputStream(uri) ?: error(tx(R.string.can_t_open_the_selected_file))).use { it.readBytes() }
                }.mapCatching { com.ywr.farport.data.ConnectionsBackup.decode(it.decodeToString()) }
            }.getOrElse {
                hostsNotice = tx(R.string.import_hosts_failed, it.message?.takeIf { _ -> it is IllegalStateException || it is java.io.IOException } ?: tx(R.string.import_hosts_bad_file)) to true
                return@launch
            }
            val n = app.hosts.importHosts(c.hosts)
            val f = app.favorites.merge(c.favorites)
            WpLog.event("app", "connections.import", "version" to c.version, "hosts" to n, "favorites" to f)
            hostsNotice = tx(R.string.import_hosts_done, n, f) to false
        }
    }

    val exportLogs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    (context.contentResolver.openOutputStream(uri) ?: error(tx(R.string.can_t_open_the_selected_file))).use { app.diagnostics.export(it) }
                }
            }
            result.fold(
                onSuccess = { n ->
                    WpLog.event("app", "logs.export", "entries" to n)
                    logNotice = tx(R.string.logs_exported, n) to false
                },
                onFailure = { logNotice = tx(R.string.logs_export_failed, it.message ?: it.javaClass.simpleName) to true },
            )
            logTick++
        }
    }

    // 远控偏好不是 Compose 状态（SharedPreferences 直读）：在这里镜像一份，改了立即重画
    val remotePrefs = app.sessions.remotePrefs
    var autoQuality by remember { mutableStateOf(remotePrefs.autoQuality) }
    var fpsCap by remember { mutableIntStateOf(remotePrefs.frameRateCap) }
    var pointerMode by remember { mutableStateOf(remotePrefs.pointerMode) }
    var predictiveScroll by remember { mutableStateOf(remotePrefs.predictiveScroll) }
    var predictiveStaleFill by remember { mutableStateOf(remotePrefs.predictiveStaleFill) }
    var scrollSpeed by remember { mutableFloatStateOf(remotePrefs.scrollSpeed) }
    var landscape by remember { mutableStateOf(remotePrefs.landscape) }
    var statsOverlay by remember { mutableStateOf(remotePrefs.statsOverlay) }
    var dangerNotice by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<SettingItem?>(null) }

    @Composable
    fun Item(item: SettingItem) {
        when (item) {
            SettingItem.Theme -> SettingBlock(tx(R.string.settings_theme)) {
                ChoiceRow(
                    listOf(
                        ThemeMode.System to tx(R.string.follow_system),
                        ThemeMode.Dark to tx(R.string.theme_dark),
                        ThemeMode.Light to tx(R.string.theme_light),
                    ),
                    settings.theme,
                ) { settings.theme = it }
            }
            SettingItem.Language -> SettingBlock(tx(R.string.settings_language), tx(R.string.settings_language_detail)) {
                ChoiceRow(
                    listOf(
                        Settings.LANGUAGE_SYSTEM to tx(R.string.follow_system),
                        "zh" to tx(R.string.language_zh),
                        "en" to tx(R.string.language_en),
                    ),
                    settings.language,
                ) { lang ->
                    if (lang != settings.language) {
                        settings.language = lang
                        app.applyLanguage()
                        WpLog.event("app", "language", "setting" to lang)
                        onLanguageChanged()
                    }
                }
            }
            SettingItem.Font -> SettingBlock(tx(R.string.settings_font), tx(R.string.settings_font_detail)) {
                ChoiceRow(
                    listOfNotNull(
                        MonoFont.System to tx(R.string.font_system),
                        MonoFont.Serif to tx(R.string.font_serif),
                        (MonoFont.Custom to settings.customFontName.ifBlank { tx(R.string.font_custom) }).takeIf { app.customFontFile.isFile },
                    ),
                    settings.monoFont,
                ) {
                    settings.monoFont = it
                    app.applyFont()
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextAction(tx(R.string.font_import), emphasized = true) {
                        runCatching { pickFont.launch(arrayOf("font/*", "application/x-font-ttf", "application/octet-stream", "*/*")) }
                    }
                }
                Notice(fontNotice)
                Text(
                    FONT_SAMPLE,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily, fontSize = settings.fontSizeSp.sp),
                    color = scheme.onSurface,
                    maxLines = 2,
                )
            }
            SettingItem.FontSize -> SettingBlock(tx(R.string.settings_font_size)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextAction("A−", description = tx(R.string.a11y_font_smaller), enabled = settings.fontSizeSp > Settings.MIN_FONT_SP) {
                        settings.fontSizeSp = steppedFontSp(settings.fontSizeSp, -1)
                    }
                    Text(
                        tx(R.string.font_size_value, settings.fontSizeSp.toInt()),
                        modifier = Modifier.padding(horizontal = 10.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurface,
                    )
                    TextAction("A+", description = tx(R.string.a11y_font_larger), enabled = settings.fontSizeSp < Settings.MAX_FONT_SP) {
                        settings.fontSizeSp = steppedFontSp(settings.fontSizeSp, 1)
                    }
                }
            }
            SettingItem.Scrollback -> SettingBlock(tx(R.string.settings_scrollback), tx(R.string.settings_scrollback_detail)) {
                ChoiceRow(
                    Settings.SCROLLBACK_CHOICES.map { it to tx(R.string.scrollback_choice, fmt("%,d", it)) },
                    settings.scrollbackRows,
                ) { settings.scrollbackRows = it }
            }
            SettingItem.LocalShell -> {
                var path by rememberSaveable { mutableStateOf(settings.localShell) }
                val usable = remember(path) { path.startsWith("/") && File(path).let { it.isFile && it.canExecute() } }
                SettingBlock(tx(R.string.settings_shell), tx(R.string.settings_shell_detail)) {
                    // 路径：用终端键盘面板（/ ~ . - _ 一下到位），不弹系统键盘
                    PathTextField(
                        value = path,
                        onValueChange = {
                            path = it.trim()
                            // 只把能执行的路径存下来：存了一个起不来的 shell，「本地 shell」就废了
                            if (path.startsWith("/") && File(path).let { f -> f.isFile && f.canExecute() }) settings.localShell = path
                        },
                        label = { Text(tx(R.string.shell_path_label)) },
                        isError = !usable,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily),
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    )
                    Text(
                        if (usable) tx(R.string.shell_ok, path) else tx(R.string.shell_not_found, path.ifBlank { "—" }, settings.localShell),
                        modifier = Modifier.padding(top = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (usable) scheme.onSurfaceVariant else scheme.error,
                    )
                    if (path != Settings.DEFAULT_SHELL) {
                        TextAction(tx(R.string.shell_reset)) {
                            path = Settings.DEFAULT_SHELL
                            settings.localShell = Settings.DEFAULT_SHELL
                        }
                    }
                }
            }
            SettingItem.OpenMode -> SettingBlock(tx(R.string.settings_open_mode), tx(R.string.settings_open_mode_detail)) {
                ChoiceRow(OpenMode.GLOBAL_CHOICES.map { it to openModeLabel(it, it) }, settings.openMode) { settings.openMode = it }
            }
            SettingItem.UploadDir -> SettingBlock(tx(R.string.settings_upload_dir), tx(R.string.settings_upload_dir_detail)) {
                var dir by rememberSaveable { mutableStateOf(settings.uploadDir) }
                PathTextField(
                    value = dir,
                    onValueChange = {
                        dir = it
                        if (it.isNotBlank()) settings.uploadDir = it
                    },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
                if (settings.uploadDir != UploadPaths.DEFAULT_DIR) {
                    TextAction(tx(R.string.shell_reset)) {
                        dir = UploadPaths.DEFAULT_DIR
                        settings.uploadDir = UploadPaths.DEFAULT_DIR
                    }
                }
            }
            SettingItem.Keyboard -> SettingBlock(tx(R.string.settings_keyboard), tx(R.string.settings_keyboard_detail)) {
                ChoiceRow(
                    listOf(TerminalKeyboard.Panel to tx(R.string.keyboard_panel), TerminalKeyboard.System to tx(R.string.keyboard_system)),
                    settings.terminalKeyboard,
                ) { settings.terminalKeyboard = it }
                // 选择条上勾过「不再问」之后这里是关着的：打开 = 重置，下次打开键盘时再问一次
                val ask = settings.keyboardAsk
                InlineSwitch(
                    tx(R.string.settings_keyboard_ask),
                    tx(
                        when (ask) {
                            KeyboardAsk.Never -> R.string.settings_keyboard_ask_never
                            KeyboardAsk.Always -> R.string.settings_keyboard_ask_always
                            KeyboardAsk.First -> R.string.settings_keyboard_ask_first
                        },
                    ),
                    ask != KeyboardAsk.Never,
                ) { settings.keyboardAsk = if (it) KeyboardAsk.First else KeyboardAsk.Never }
            }
            SettingItem.KeyRows -> SettingBlock(tx(R.string.settings_key_rows), tx(R.string.settings_key_rows_detail)) {
                ChoiceRow(listOf(1 to tx(R.string.key_rows_one), 2 to tx(R.string.key_rows_two)), settings.keyBar.rows) {
                    settings.keyBar = settings.keyBar.copy(rows = it)
                }
            }
            SettingItem.KeyLayout -> LinkCard(tx(R.string.settings_key_layout), tx(R.string.settings_key_layout_detail), onKeyBar)
            SettingItem.RdpQuality -> SettingBlock(tx(R.string.settings_rdp_quality), tx(R.string.settings_rdp_quality_detail)) {
                ChoiceRow(
                    listOf("Low" to tx(R.string.low_16_bit_colour_default), "High" to tx(R.string.high_32_bit_colour_graphics_pipeline)),
                    settings.rdpDefaultQuality,
                ) { settings.rdpDefaultQuality = it }
                if (settings.rdpDefaultQuality == "High") {
                    Text(tx(R.string.high_quality_gives_a_higher_frame), style = MaterialTheme.typography.bodySmall, color = scheme.error)
                }
            }
            SettingItem.AutoQuality -> SwitchBlock(tx(R.string.settings_auto_quality), tx(R.string.settings_auto_quality_detail), autoQuality) {
                autoQuality = it
                remotePrefs.autoQuality = it
            }
            SettingItem.FrameRate -> SettingBlock(tx(R.string.settings_frame_rate), tx(R.string.settings_frame_rate_detail)) {
                ChoiceRow(listOf(30 to tx(R.string.settings_fps, 30), 60 to tx(R.string.settings_fps, 60)), fpsCap) {
                    fpsCap = it
                    remotePrefs.frameRateCap = it
                }
            }
            SettingItem.PointerMode -> SettingBlock(tx(R.string.settings_pointer_mode), tx(R.string.settings_pointer_mode_detail)) {
                ChoiceRow(PointerMode.entries.map { it to it.label }, pointerMode) {
                    pointerMode = it
                    remotePrefs.pointerMode = it
                }
                // 远控分区已满 6 项（D17）：滚动倍率、预测滚动和指针模式同属「手势怎么映射到远端」，放在同一块里
                Text(
                    tx(R.string.settings_scroll_speed), modifier = Modifier.padding(top = 10.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface,
                )
                Text(tx(R.string.settings_scroll_speed_detail), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ChoiceRow(ScrollSpeed.PRESETS.map { it to ScrollSpeed.label(it) }, ScrollSpeed.PRESETS.minBy { kotlin.math.abs(it - scrollSpeed) }) {
                    scrollSpeed = it
                    remotePrefs.scrollSpeed = it
                }
                InlineSwitch(tx(R.string.settings_predictive_scroll), tx(R.string.settings_predictive_scroll_detail), predictiveScroll) {
                    predictiveScroll = it
                    remotePrefs.predictiveScroll = it
                }
                // 只有开了预测滚动才有意义：关着时不显示（值保留）
                if (predictiveScroll) InlineSwitch(tx(R.string.settings_predictive_stale_fill), tx(R.string.settings_predictive_stale_fill_detail), predictiveStaleFill) {
                    predictiveStaleFill = it
                    remotePrefs.predictiveStaleFill = it
                }
            }
            SettingItem.Landscape -> SwitchBlock(tx(R.string.settings_landscape), tx(R.string.settings_landscape_detail), landscape) {
                landscape = it
                remotePrefs.landscape = it
            }
            SettingItem.RdpComponent -> {
                val library = app.sessions.rdpLibrary
                // 高级功能：正常连接 RDP 用的是 APK 内置的 so，用户不需要来这里
                ListCard(onClick = onRdpComponent) {
                    Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                        Text(tx(R.string.settings_advanced), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                        Text(tx(R.string.rdp_replace_component), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
                        Text(
                            "FreeRDP ${RdpLibrary.FREERDP_VERSION} · ${library.abi} · " + rdpStatusText(library),
                            style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }
            SettingItem.Proxy -> {
                var host by rememberSaveable { mutableStateOf(settings.proxyHost) }
                var port by rememberSaveable { mutableStateOf(settings.proxyPort.takeIf { it > 0 }?.toString().orEmpty()) }
                SettingBlock(tx(R.string.settings_proxy), tx(R.string.settings_proxy_detail)) {
                    ChoiceRow(
                        listOf(ProxyType.None to tx(R.string.proxy_none), ProxyType.Socks5 to "SOCKS5", ProxyType.Http to "HTTP"),
                        settings.proxyType,
                    ) { settings.proxyType = it }
                    if (settings.proxyType != ProxyType.None) {
                        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = host,
                                onValueChange = {
                                    host = it.trim()
                                    settings.proxyHost = host
                                },
                                label = { Text(tx(R.string.proxy_host)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily),
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(8.dp))
                            OutlinedTextField(
                                value = port,
                                onValueChange = { v ->
                                    port = v.filter(Char::isDigit).take(5)
                                    settings.proxyPort = port.toIntOrNull() ?: 0
                                },
                                label = { Text(tx(R.string.port)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily),
                                modifier = Modifier.width(104.dp),
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth().toggleable(settings.proxyBypassLocal, role = Role.Switch) { settings.proxyBypassLocal = it }
                                .padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(tx(R.string.proxy_bypass_local), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
                            Switch(settings.proxyBypassLocal, onCheckedChange = null)
                        }
                        val p = settings.proxy
                        Text(
                            if (p.enabled) tx(R.string.proxy_active, p.type.name.uppercase(), p.host, p.port) else tx(R.string.proxy_incomplete),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (p.enabled) scheme.primary else scheme.error,
                        )
                    }
                }
            }
            SettingItem.JumpHosts -> LinkCard(tx(R.string.settings_jump_hosts), tx(R.string.settings_jump_hosts_detail), onHostLibrary)
            SettingItem.Permissions -> LinkCard(tx(R.string.settings_permissions), tx(R.string.settings_permissions_detail), onPermissions)
            SettingItem.ExportHosts -> SettingBlock(tx(R.string.export_hosts_title), tx(R.string.export_hosts_detail)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextAction(tx(R.string.export_hosts), emphasized = true) {
                        runCatching { exportHosts.launch("farport-connections.json") }
                            .onFailure { hostsNotice = tx(R.string.export_hosts_failed, it.message ?: it.javaClass.simpleName) to true }
                    }
                    TextAction(tx(R.string.import_hosts)) {
                        runCatching { importHosts.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
                            .onFailure { hostsNotice = tx(R.string.import_hosts_failed, it.message ?: it.javaClass.simpleName) to true }
                    }
                }
                Notice(hostsNotice)
            }
            SettingItem.Logs -> SettingBlock(tx(R.string.settings_logs), tx(R.string.settings_logs_detail, Formats.size(logSize), crashCount)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextAction(tx(R.string.logs_export), emphasized = true) {
                        runCatching { exportLogs.launch(Diagnostics.exportFileName()) }
                            .onFailure { logNotice = tx(R.string.logs_export_failed, it.message ?: it.javaClass.simpleName) to true }
                    }
                    // 贴进聊天 / 工单用：环境信息 + 最近一段日志（导出的 zip 才是完整的）
                    TextAction(tx(R.string.logs_copy)) {
                        scope.launch {
                            val text = withContext(Dispatchers.IO) { runCatching { app.diagnostics.recentText() }.getOrDefault("") }
                            val ok = text.isNotEmpty() && context.copyText("farport logs", text)
                            WpLog.event("app", "logs.copy", "chars" to text.length, "ok" to ok)
                            logNotice = if (ok) tx(R.string.logs_copied, fmt("%,d", text.length)) to false else tx(R.string.logs_copy_failed) to true
                        }
                    }
                    TextAction(tx(R.string.logs_clear)) {
                        scope.launch {
                            withContext(Dispatchers.IO) { app.diagnostics.clear() }
                            logTick++
                            logNotice = tx(R.string.logs_cleared) to false
                        }
                    }
                }
                Notice(logNotice)
            }
            SettingItem.ClearCredentials -> SettingBlock(tx(R.string.settings_clear_creds), tx(R.string.settings_clear_creds_detail)) {
                TextAction(tx(R.string.settings_clear_creds_action)) { confirm = item }
            }
            SettingItem.ResetSettings -> SettingBlock(tx(R.string.settings_reset), tx(R.string.settings_reset_detail)) {
                TextAction(tx(R.string.settings_reset_action)) { confirm = item }
                dangerNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.primary) }
            }
            SettingItem.StatsOverlay -> SwitchBlock(tx(R.string.settings_stats_overlay), tx(R.string.settings_stats_overlay_detail), statsOverlay) {
                statsOverlay = it
                remotePrefs.statsOverlay = it
            }
            // 版本号报问题时要抄：可以长按选中
            SettingItem.About -> Selectable {
                Text(
                    tx(R.string.home_title) + " · " + tx(R.string.about_version_value, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE) +
                        "\n" + tx(R.string.about_license_value) +
                        // 侧载安装后系统要等空闲时才编译，头几次会偏慢：说明原因，不弹窗（docs/perf、D22）
                        "\n\n" + tx(R.string.about_sideload_note),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            SettingItem.Licenses -> LinkCard(tx(R.string.about_third_party), tx(R.string.about_third_party_detail, THIRD_PARTY.size), onLicenses)
        }
    }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), state = listState) {
        item(key = "top") { PillarHeader(tx(R.string.settings), onHostLibrary = onHostLibrary, onKeys = onKeys) }
        for ((section, list) in SettingsCatalog.sections) {
            item(key = "s:" + section.name) { SectionTitle(sectionTitle(section)) }
            items(list, key = { it.name }) { Item(it) }
        }
        item(key = "s:about") { SectionTitle(tx(R.string.settings_about)) }
        items(SettingsCatalog.footer, key = { it.name }) { Item(it) }
        item(key = "end") { Spacer(Modifier.height(24.dp)) }
    }

    when (confirm) {
        SettingItem.ClearCredentials -> ConfirmDialog(
            title = tx(R.string.settings_clear_creds_confirm_title),
            detail = tx(R.string.settings_clear_creds_confirm_detail, app.keys.keys.size),
            confirm = tx(R.string.settings_clear_creds_action),
            onConfirm = {
                val keyIds = app.keys.keys.map { it.id }
                keyIds.forEach(app.keys::delete)
                scope.launch {
                    val n = withContext(Dispatchers.IO) {
                        val ids = app.creds.ids()
                        ids.forEach { runCatching { app.creds.delete(it) } }
                        ids.size
                    }
                    WpLog.event("app", "creds.clear", "count" to n, "keys" to keyIds.size)
                    dangerNotice = tx(R.string.settings_clear_creds_done, n)
                }
            },
            onDismiss = { confirm = null },
        )
        SettingItem.ResetSettings -> ConfirmDialog(
            title = tx(R.string.settings_reset_confirm_title),
            detail = tx(R.string.settings_reset_confirm_detail),
            confirm = tx(R.string.settings_reset_action),
            onConfirm = {
                val languageChanged = settings.language != Settings.LANGUAGE_SYSTEM
                settings.resetToDefaults()
                app.applyFont()
                remotePrefs.autoQuality = true.also { autoQuality = it }
                remotePrefs.frameRateCap = 60.also { fpsCap = it }
                remotePrefs.pointerMode = PointerMode.Trackpad.also { pointerMode = it }
                remotePrefs.predictiveScroll = PredictiveScroll.DEFAULT_ENABLED.also { predictiveScroll = it }
                remotePrefs.predictiveStaleFill = PredictiveScroll.DEFAULT_STALE_FILL.also { predictiveStaleFill = it }
                remotePrefs.scrollSpeed = ScrollSpeed.DEFAULT.also { scrollSpeed = it }
                remotePrefs.landscape = true.also { landscape = it }
                remotePrefs.statsOverlay = false.also { statsOverlay = it }
                WpLog.event("app", "settings.reset")
                dangerNotice = tx(R.string.settings_reset_done)
                if (languageChanged) {
                    app.applyLanguage()
                    onLanguageChanged()
                }
            },
            onDismiss = { confirm = null },
        )
        else -> {}
    }
}

private fun sectionTitle(s: SettingsSection): String = when (s) {
    SettingsSection.Appearance -> tx(R.string.settings_appearance)
    SettingsSection.Terminal -> tx(R.string.settings_terminal)
    SettingsSection.KeyBar -> tx(R.string.settings_section_keybar)
    SettingsSection.Remote -> tx(R.string.settings_section_remote)
    SettingsSection.Network -> tx(R.string.settings_section_network)
    SettingsSection.Backup -> tx(R.string.settings_backup)
    SettingsSection.Lab -> tx(R.string.settings_section_lab)
}

/** 设置卡片里的操作结果（「已导出…」「导入失败：…」）；失败原因可以长按选中。 */
@Composable
private fun Notice(notice: Pair<String, Boolean>?) {
    val (text, isError) = notice ?: return
    val scheme = MaterialTheme.colorScheme
    Selectable { Text(text, style = MaterialTheme.typography.bodySmall, color = if (isError) scheme.error else scheme.primary) }
}

/** 开关项 / 链接项左边的标题 + 说明（占满剩余宽度）。 */
@Composable
@NonRestartableComposable
private fun RowScope.TitleDetail(title: String, detail: String) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
    }
}

/** 一个开关项：整行可点（读屏报「开关」）。 */
@Composable
@NonRestartableComposable
private fun SwitchBlock(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListCard(onClick = null, modifier = Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange)) {
        TitleDetail(title, detail)
        Switch(checked, onCheckedChange = null, modifier = Modifier.padding(horizontal = 8.dp))
    }
}

/** 设置块里的一行开关（标题 + 说明 + 开关，整行可点）。 */
@Composable
@NonRestartableComposable
private fun InlineSwitch(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TitleDetail(title, detail)
        Switch(checked, onCheckedChange = null, modifier = Modifier.padding(start = 8.dp))
    }
}

/** 点进下一级的一项：标题 + 一行说明 + 「›」。 */
@Composable
@NonRestartableComposable
private fun LinkCard(title: String, detail: String, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    ListCard(onClick = onClick) {
        TitleDetail(title, detail)
        Text("›", modifier = Modifier.padding(horizontal = 10.dp), style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
    }
}

private const val FONT_SAMPLE = "ywr@waypoint:~\$ ls -la  0O 1lI {}[] => != \u4F60\u597D"
private const val MAX_FONT_BYTES = 20L * 1024 * 1024

/** 把选中的字体文件拷进应用目录并确认它真的是字体；返回原文件名。 */
private fun importFont(app: FarportApp, uri: Uri): Result<String> = runCatching {
    val resolver = app.contentResolver
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    } ?: uri.lastPathSegment ?: "font"
    val target = app.customFontFile
    val tmp = File(target.path + ".tmp")
    target.parentFile?.mkdirs()
    try {
        (resolver.openInputStream(uri) ?: error(tx(R.string.can_t_open_the_selected_file))).use { input ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_FONT_BYTES) error(tx(R.string.font_too_large))
                    out.write(buf, 0, n)
                }
            }
        }
        if (loadFontFile(tmp) == null) error(tx(R.string.font_import_failed))
        if (!tmp.renameTo(target)) error(tx(R.string.font_import_failed))
    } finally {
        tmp.delete()
    }
    name
}

/** 一个第三方组件：名字、版本、许可证、用在哪。清单与仓库里的 THIRD_PARTY.md 一致。 */
class ThirdParty(val name: String, val version: String, val license: String, val useRes: Int)

val THIRD_PARTY = listOf(
    ThirdParty("Termux terminal-emulator", "8629e632fcb9 (fork)", "Apache-2.0", R.string.tp_termux),
    ThirdParty("Apache MINA SSHD (core / sftp / putty)", "2.20.1", "Apache-2.0", R.string.tp_mina),
    ThirdParty("EdDSA-Java (net.i2p.crypto)", "0.3.0", "CC0-1.0", R.string.tp_eddsa),
    ThirdParty("SLF4J API / jcl-over-slf4j", "1.7.36", "MIT / Apache-2.0", R.string.tp_slf4j),
    ThirdParty("FreeRDP", RdpLibrary.FREERDP_VERSION, "Apache-2.0", R.string.tp_freerdp),
    ThirdParty("OpenSSL", "3.5.10", "Apache-2.0", R.string.tp_openssl),
    ThirdParty("AndroidX (Compose, Activity, Lifecycle, Core, Biometric, SplashScreen)", "BOM 2026.09.00", "Apache-2.0", R.string.tp_androidx),
    ThirdParty("Kotlin stdlib / kotlinx.coroutines", "2.4 / 1.10.2", "Apache-2.0", R.string.tp_kotlin),
)

/** 第三方开源清单 + 许可证全文（从 APK 的 assets 里读，不联网）。 */
@Composable
fun LicensesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var fullText by remember { mutableStateOf<String?>(null) }
    val text = fullText
    // 组件名、版本、许可证原文都可以长按选中
    Selectable {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        item { TopBar(tx(R.string.about_third_party), onBack = { if (fullText != null) fullText = null else onBack() }) }
        if (text != null) {
            item {
                // 许可证原文是按 80 列排好的：不折行，放不下就横向滑
                Text(
                    text,
                    modifier = Modifier.padding(vertical = 8.dp).horizontalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                    color = scheme.onSurface,
                    softWrap = false,
                )
            }
        } else {
            item {
                Text(
                    tx(R.string.licenses_intro),
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                )
            }
            items(THIRD_PARTY.size) { i ->
                val c = THIRD_PARTY[i]
                SettingBlock(c.name, c.version + " · " + c.license + "\n" + tx(c.useRes))
            }
            item {
                Row {
                    TextAction(tx(R.string.licenses_apache), emphasized = true) { fullText = readAsset(context, "licenses/apache-2.0.txt") }
                    TextAction(tx(R.string.licenses_termux_notice)) { fullText = readAsset(context, "licenses/termux-NOTICE.txt") }
                }
            }
            item {
                Text(
                    tx(R.string.licenses_other),
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                )
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
    }
    androidx.activity.compose.BackHandler(enabled = fullText != null) { fullText = null }
}

private fun readAsset(context: android.content.Context, path: String): String =
    runCatching { context.assets.open(path).use { it.readBytes().toString(Charsets.UTF_8) } }.getOrElse { it.message ?: path }
