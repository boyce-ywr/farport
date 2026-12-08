package com.ywr.waypoint.ui

import com.ywr.waypoint.core.base.fmt
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ywr.waypoint.BuildConfig
import com.ywr.waypoint.Diagnostics
import com.ywr.waypoint.R
import com.ywr.waypoint.WaypointApp
import com.ywr.waypoint.core.base.ProxyType
import com.ywr.waypoint.core.base.WpLog
import com.ywr.waypoint.core.base.tx
import com.ywr.waypoint.core.files.Formats
import com.ywr.waypoint.core.rdp.RdpLibrary
import com.ywr.waypoint.data.MonoFont
import com.ywr.waypoint.data.Settings
import com.ywr.waypoint.data.ThemeMode
import com.ywr.waypoint.ui.theme.MonoFamily
import com.ywr.waypoint.ui.theme.loadFontFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 设置页（M4）。改了立刻生效、立刻落盘，没有「保存」按钮：
 * 外观（主题 / 语言）、终端（字体 / 字号 / 回滚行数 / 本地 shell）、远程桌面（RDP 默认画质 / RDP 组件）、
 * 网络（代理）、权限、诊断（日志导出）、关于。
 *
 * @param onLanguageChanged 语言换了：由 Activity 重建界面（recreate），回来还停在设置页
 */
@Composable
fun SettingsScreen(
    app: WaypointApp,
    onBack: () -> Unit,
    onPermissions: () -> Unit,
    onLicenses: () -> Unit,
    onRdpComponent: () -> Unit,
    onLanguageChanged: () -> Unit,
    /** 滚动位置由调用方持有：进「权限」「开源清单」再回来，还停在原来的地方。 */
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
        val json = app.hosts.exportJson()
        val count = app.hosts.hosts.size
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    (context.contentResolver.openOutputStream(uri, "wt") ?: error(tx(R.string.can_t_open_the_selected_file))).use { it.write(json.toByteArray()) }
                }
            }
            hostsNotice = result.fold(
                onSuccess = { tx(R.string.export_hosts_done, count) to false },
                onFailure = { tx(R.string.export_hosts_failed, it.message ?: it.javaClass.simpleName) to true },
            )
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

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), state = listState) {
        item { TopBar(tx(R.string.settings), onBack) }

        // ── 外观 ──
        item { SectionTitle(tx(R.string.settings_appearance)) }
        item {
            SettingBlock(tx(R.string.settings_theme)) {
                ChoiceRow(
                    listOf(
                        ThemeMode.System to tx(R.string.follow_system),
                        ThemeMode.Dark to tx(R.string.theme_dark),
                        ThemeMode.Light to tx(R.string.theme_light),
                    ),
                    settings.theme,
                ) { settings.theme = it }
            }
        }
        item {
            SettingBlock(tx(R.string.settings_language), tx(R.string.settings_language_detail)) {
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
        }

        // ── 终端 ──
        item { SectionTitle(tx(R.string.settings_terminal)) }
        item {
            SettingBlock(tx(R.string.settings_font), tx(R.string.settings_font_detail)) {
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
                fontNotice?.let { (text, isError) ->
                    Text(text, style = MaterialTheme.typography.bodySmall, color = if (isError) scheme.error else scheme.primary)
                }
                Text(
                    FONT_SAMPLE,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily, fontSize = settings.fontSizeSp.sp),
                    color = scheme.onSurface,
                    maxLines = 2,
                )
            }
        }
        item {
            SettingBlock(tx(R.string.settings_font_size)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextAction("A−", description = tx(R.string.a11y_font_smaller), enabled = settings.fontSizeSp > Settings.MIN_FONT_SP) {
                        settings.fontSizeSp -= 1f
                    }
                    Text(
                        tx(R.string.font_size_value, settings.fontSizeSp.toInt()),
                        modifier = Modifier.padding(horizontal = 10.dp),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily),
                        color = scheme.onSurface,
                    )
                    TextAction("A+", description = tx(R.string.a11y_font_larger), enabled = settings.fontSizeSp < Settings.MAX_FONT_SP) {
                        settings.fontSizeSp += 1f
                    }
                }
            }
        }
        item {
            SettingBlock(tx(R.string.settings_scrollback), tx(R.string.settings_scrollback_detail)) {
                ChoiceRow(
                    Settings.SCROLLBACK_CHOICES.map { it to tx(R.string.scrollback_choice, fmt("%,d", it)) },
                    settings.scrollbackRows,
                ) { settings.scrollbackRows = it }
            }
        }
        item {
            var path by rememberSaveable { mutableStateOf(settings.localShell) }
            val usable = remember(path) { path.startsWith("/") && File(path).let { it.isFile && it.canExecute() } }
            SettingBlock(tx(R.string.settings_shell), tx(R.string.settings_shell_detail)) {
                OutlinedTextField(
                    value = path,
                    onValueChange = {
                        path = it.trim()
                        // 只把能执行的路径存下来：存了一个起不来的 shell，「本地 shell」就废了
                        if (path.startsWith("/") && File(path).let { f -> f.isFile && f.canExecute() }) settings.localShell = path
                    },
                    label = { Text(tx(R.string.shell_path_label)) },
                    singleLine = true,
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

        // ── 远程桌面 ──
        item { SectionTitle(tx(R.string.settings_remote)) }
        item {
            SettingBlock(tx(R.string.settings_rdp_quality), tx(R.string.settings_rdp_quality_detail)) {
                ChoiceRow(
                    listOf("Low" to tx(R.string.low_16_bit_colour_default), "High" to tx(R.string.high_32_bit_colour_graphics_pipeline)),
                    settings.rdpDefaultQuality,
                ) { settings.rdpDefaultQuality = it }
                if (settings.rdpDefaultQuality == "High") {
                    Text(tx(R.string.high_quality_gives_a_higher_frame), style = MaterialTheme.typography.bodySmall, color = scheme.error)
                }
            }
        }
        item {
            val library = app.sessions.rdpLibrary
            ListCard(onClick = onRdpComponent) {
                Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                    Text(tx(R.string.rdp_component), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
                    Text(
                        "FreeRDP ${RdpLibrary.FREERDP_VERSION} · ${library.abi} · " + tx(R.string.settings_rdp_component_manage),
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                    )
                }
            }
        }

        // ── 网络 ──
        item { SectionTitle(tx(R.string.settings_network)) }
        item {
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

        // ── 权限 ──
        item { SectionTitle(tx(R.string.settings_permissions)) }
        item {
            ListCard(onClick = onPermissions) {
                Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                    Text(tx(R.string.settings_permissions), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
                    Text(tx(R.string.settings_permissions_detail), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
        }

        // ── 备份 ──
        item { SectionTitle(tx(R.string.settings_backup)) }
        item {
            SettingBlock(tx(R.string.export_hosts_title), tx(R.string.export_hosts_detail)) {
                TextAction(tx(R.string.export_hosts), emphasized = true) {
                    runCatching { exportHosts.launch("waypoint-hosts.json") }
                        .onFailure { hostsNotice = tx(R.string.export_hosts_failed, it.message ?: it.javaClass.simpleName) to true }
                }
                hostsNotice?.let { (text, isError) ->
                    Text(text, style = MaterialTheme.typography.bodySmall, color = if (isError) scheme.error else scheme.primary)
                }
            }
        }

        // ── 诊断 ──
        item { SectionTitle(tx(R.string.settings_diagnostics)) }
        item {
            SettingBlock(tx(R.string.settings_logs), tx(R.string.settings_logs_detail, Formats.size(logSize), crashCount)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextAction(tx(R.string.logs_export), emphasized = true) {
                        runCatching { exportLogs.launch(Diagnostics.exportFileName()) }
                            .onFailure { logNotice = tx(R.string.logs_export_failed, it.message ?: it.javaClass.simpleName) to true }
                    }
                    TextAction(tx(R.string.logs_clear)) {
                        scope.launch {
                            withContext(Dispatchers.IO) { app.diagnostics.clear() }
                            logTick++
                            logNotice = tx(R.string.logs_cleared) to false
                        }
                    }
                }
                logNotice?.let { (text, isError) ->
                    Text(text, style = MaterialTheme.typography.bodySmall, color = if (isError) scheme.error else scheme.primary)
                }
            }
        }

        // ── 关于 ──
        item { SectionTitle(tx(R.string.settings_about)) }
        item {
            SettingBlock(
                tx(R.string.home_title),
                tx(R.string.about_version_value, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE) + "\n" + tx(R.string.about_license_value),
            )
        }
        item {
            ListCard(onClick = onLicenses) {
                Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                    Text(tx(R.string.about_third_party), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
                    Text(tx(R.string.about_third_party_detail, THIRD_PARTY.size), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

private const val FONT_SAMPLE = "ywr@waypoint:~\$ ls -la  0O 1lI {}[] => != \u4F60\u597D"
private const val MAX_FONT_BYTES = 20L * 1024 * 1024

/** 把选中的字体文件拷进应用目录并确认它真的是字体；返回原文件名。 */
private fun importFont(app: WaypointApp, uri: Uri): Result<String> = runCatching {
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
    androidx.activity.compose.BackHandler(enabled = fullText != null) { fullText = null }
}

private fun readAsset(context: android.content.Context, path: String): String =
    runCatching { context.assets.open(path).use { it.readBytes().toString(Charsets.UTF_8) } }.getOrElse { it.message ?: path }
