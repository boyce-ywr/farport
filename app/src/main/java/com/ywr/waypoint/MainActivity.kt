package com.ywr.waypoint

import android.Manifest
import android.app.UiModeManager
import android.content.Context
import android.graphics.Color
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.ywr.waypoint.core.base.WpLog
import com.ywr.waypoint.core.base.tx
import com.ywr.waypoint.data.ThemeMode
import com.ywr.waypoint.ui.Art
import com.ywr.waypoint.ui.Illustration
import com.ywr.waypoint.ui.LicensesScreen
import com.ywr.waypoint.ui.OnboardingScreen
import com.ywr.waypoint.ui.SettingsScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.ywr.waypoint.core.files.LocalBackend
import com.ywr.waypoint.core.files.SftpBackend
import com.ywr.waypoint.data.HostProfile
import com.ywr.waypoint.data.Protocol
import com.ywr.waypoint.feature.files.FilesScreen
import com.ywr.waypoint.feature.files.StorageAccess
import com.ywr.waypoint.feature.files.StorageAccessCard
import com.ywr.waypoint.feature.files.inAppTextMenu
import com.ywr.waypoint.feature.terminal.TerminalScreen
import com.ywr.waypoint.session.ActiveSession
import com.ywr.waypoint.ui.GrantedTree
import com.ywr.waypoint.ui.HomeScreen
import com.ywr.waypoint.ui.HostEditorScreen
import com.ywr.waypoint.ui.InteractionPrompts
import com.ywr.waypoint.ui.KeysScreen
import com.ywr.waypoint.ui.ListCard
import com.ywr.waypoint.ui.SessionTabs
import com.ywr.waypoint.ui.RdpInstallDialog
import com.ywr.waypoint.feature.remote.RemoteChrome
import com.ywr.waypoint.feature.remote.RemoteScreen
import com.ywr.waypoint.feature.remote.WakeOnLan
import com.ywr.waypoint.ui.sessionStatus
import android.widget.Toast
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.union
import com.ywr.waypoint.ui.theme.MonoFamily
import com.ywr.waypoint.ui.theme.WaypointTheme
import com.ywr.waypoint.ui.theme.WpTheme

private sealed interface Screen {
    data object Home : Screen
    data class EditHost(val hostId: String?) : Screen
    data class Terminal(val sessionId: String) : Screen
    data object Files : Screen

    /** [returnTo]：从哪儿进的密钥库，返回时回哪儿（首页，或正在编辑的那台主机）。 */
    data class Keys(val returnTo: Screen) : Screen
    data object Settings : Screen
    data object Licenses : Screen

    /** 权限引导；[firstRun] = 首次启动（走完进首页），否则是从设置进来的（返回设置）。 */
    data class Permissions(val firstRun: Boolean) : Screen

    companion object {
        /**
         * 当前在哪一屏要跟着 Activity 重建活下来（切换语言会 recreate；会话本身是进程级的，不受影响）。
         * 编码成一个字符串：`term:<id>`、`edit:<id>`、`keys:<返回到哪>`…
         */
        fun encode(s: Screen): String = when (s) {
            Home -> "home"
            is EditHost -> "edit:" + s.hostId.orEmpty()
            is Terminal -> "term:" + s.sessionId
            Files -> "files"
            is Keys -> "keys:" + encode(s.returnTo)
            Settings -> "settings"
            Licenses -> "licenses"
            is Permissions -> "perm:" + s.firstRun
        }

        fun decode(v: String): Screen {
            val arg = v.substringAfter(':', "")
            return when (v.substringBefore(':')) {
                "edit" -> EditHost(arg.ifEmpty { null })
                "term" -> Terminal(arg)
                "files" -> Files
                "keys" -> Keys(decode(arg))
                "settings" -> Settings
                "licenses" -> Licenses
                "perm" -> Permissions(arg == "true")
                else -> Home
            }
        }

        val Saver: Saver<Screen, String> = Saver({ encode(it) }, { decode(it) })
    }
}

private sealed interface RootDialog {
    /** 要开本机文件但还没有存储权限。 */
    data object StorageNeeded : RootDialog

    /** 文件管理里点「＋」：选一个要打开的位置。 */
    data object AddLocation : RootDialog
    data class Failed(val message: String) : RootDialog

    /** RDP 组件包的安装（下载 / 从文件导入）；装好后重连 [sessionId] 这个会话。 */
    data class RdpInstall(val sessionId: String?) : RootDialog
}

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        // 应用内语言：只覆盖语言这一项配置（见 AppLocale）
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // 启动画面（androidx.core.splashscreen）：必须在 super.onCreate 之前装上
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as WaypointApp
        // 身份验证的结果回调必须在 Activity 启动前登记
        app.gate.attach(this)
        setContent {
            val dark = when (app.settings.theme) {
                ThemeMode.System -> isSystemInDarkTheme()
                ThemeMode.Dark -> true
                ThemeMode.Light -> false
            }
            LaunchedEffect(dark, app.settings.theme) { applySystemBars(dark, app.settings.theme) }
            WaypointTheme(darkTheme = dark) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    WaypointRoot(app, onRecreate = ::recreate)
                }
            }
        }
    }

    /**
     * 状态栏 / 导航栏的图标深浅跟着应用主题走（不是跟着系统）。Android 12+ 还把主题告诉系统，
     * 这样下次冷启动的启动画面、任务切换里的缩略图背景也是同一套颜色。
     */
    private fun applySystemBars(dark: Boolean, mode: ThemeMode) {
        val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        if (Build.VERSION.SDK_INT >= 31) {
            val night = when (mode) {
                ThemeMode.System -> UiModeManager.MODE_NIGHT_AUTO
                ThemeMode.Dark -> UiModeManager.MODE_NIGHT_YES
                ThemeMode.Light -> UiModeManager.MODE_NIGHT_NO
            }
            runCatching { getSystemService(UiModeManager::class.java)?.setApplicationNightMode(night) }
        }
    }

    override fun onDestroy() {
        (application as WaypointApp).gate.detach()
        super.onDestroy()
    }
}

private fun grantedTrees(context: Context): List<GrantedTree> = StorageAccess.persistedTrees(context).map { uri ->
    // 树的文档 id 形如 `primary:Download/子目录`：取最后一段当名字，不为此去查一次提供方
    val id = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrDefault("")
    val path = id.substringAfter(':', "")
    GrantedTree(uri, path.substringAfterLast('/').ifBlank { if (id.startsWith("primary")) tx(R.string.internal_storage) else id.ifBlank { tx(R.string.granted_folder) } })
}

@Composable
private fun WaypointRoot(app: WaypointApp, onRecreate: () -> Unit) {
    val context = LocalContext.current
    // rememberSaveable：横竖屏本来就不重建（configChanges），但切换语言会 recreate——回来要还在原来那一屏
    var screen by rememberSaveable(stateSaver = Screen.Saver) {
        mutableStateOf(if (app.settings.onboardingDone) Screen.Home else Screen.Permissions(firstRun = true))
    }
    var dialog by remember { mutableStateOf<RootDialog?>(null) }
    val settingsScroll = rememberLazyListState()
    var hasStorage by remember { mutableStateOf(StorageAccess.hasAllFilesAccess(context)) }
    var promptDismissed by remember { mutableStateOf(app.settings.storagePromptDismissed) }
    var trees by remember { mutableStateOf(grantedTrees(context)) }
    // 文件工作区是懒创建的：没打开过文件管理就不去碰它
    var filesOpened by remember { mutableStateOf(app.filesCreated) }
    val sessions = app.sessions

    // 从系统设置页（授权）回来后重新检查
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasStorage = StorageAccess.hasAllFilesAccess(context)
        trees = grantedTrees(context)
    }

    val fileTabs = if (filesOpened) app.files.tabs else emptyList()
    val sftpCount = fileTabs.count { it.backend is SftpBackend }
    LaunchedEffect(sftpCount) { sessions.setSftpTabCount(sftpCount) }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun open(s: ActiveSession) {
        ensureNotificationPermission()
        screen = Screen.Terminal(s.id)
    }

    fun showFiles() {
        filesOpened = true
        screen = Screen.Files
    }

    fun openLocalFiles() {
        if (StorageAccess.hasAllFilesAccess(context)) {
            hasStorage = true
            dialog = null
            app.files.open(LocalBackend(app.files.localHome))
            showFiles()
        } else {
            dialog = RootDialog.StorageNeeded
        }
    }

    fun openTree(uri: Uri) {
        dialog = null
        trees = grantedTrees(context)
        app.files.open(StorageAccess.openTree(context, uri))
        showFiles()
    }

    fun openSftp(host: HostProfile) {
        dialog = null
        ensureNotificationPermission()
        app.files.open(sessions.openSftp(host))
        showFiles()
    }

    fun connect(host: HostProfile) {
        app.usage.markUsed(host.id)
        try {
            when (host.protocol) {
                Protocol.Ssh -> open(sessions.openSsh(host))
                Protocol.Vnc -> open(sessions.openVnc(host))
                Protocol.Rdp -> {
                    val dm = context.resources.displayMetrics
                    open(sessions.openRdp(host, dm.widthPixels, dm.heightPixels))
                }
            }
        } catch (e: IllegalArgumentException) {
            dialog = RootDialog.Failed(e.message ?: tx(R.string.can_t_connect))
        }
    }

    fun deleteHost(h: HostProfile) {
        app.hosts.delete(h.id)
        app.usage.forget(h.id)
        sessions.forgetHost(h.id)
        Thread {
            listOf(h.passwordCredId, h.keyCredId, h.keyPassphraseCredId).forEach(app.creds::delete)
        }.start()
    }

    /** 复制一条连接：配置原样复制（新 id），保存的密码 / 私钥也一并复制到新 id 下。 */
    fun duplicateHost(h: HostProfile) {
        val copy = h.copy(id = java.util.UUID.randomUUID().toString(), name = h.name.ifBlank { h.host } + tx(R.string.host_copy_suffix))
        app.hosts.upsert(copy)
        Thread {
            runCatching {
                app.gate.unlocking(tx(R.string.duplicate_creds_reason, h.name.ifBlank { h.host })) {
                    for ((from, to) in listOf(
                        h.passwordCredId to copy.passwordCredId,
                        h.keyCredId to copy.keyCredId,
                        h.keyPassphraseCredId to copy.keyPassphraseCredId,
                    )) {
                        val v = app.creds.get(from) ?: continue
                        try {
                            app.creds.put(to, v)
                        } finally {
                            v.fill(0)
                        }
                    }
                }
            }
        }.start()
        Toast.makeText(context, tx(R.string.duplicated_as, copy.name), Toast.LENGTH_SHORT).show()
    }

    fun wake(h: HostProfile) {
        val mac = WakeOnLan.parseMac(h.remote.mac) ?: return
        Thread {
            val r = runCatching {
                // 受限广播 + 目标所在 /24 的子网广播（目标填的是 IP 时）
                val subnet = h.host.takeIf { it.count { c -> c == '.' } == 3 }?.let { WakeOnLan.subnetBroadcast(it, 24) }
                WakeOnLan.send(mac, listOfNotNull(subnet))
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                Toast.makeText(
                    context,
                    if (r.isSuccess) tx(R.string.wol_sent_toast, h.remote.mac) else tx(R.string.wol_send_failed, r.exceptionOrNull()?.message),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }.start()
    }

    val pickTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            StorageAccess.persist(context, uri)
            openTree(uri)
        }
    }

    fun finishOnboarding() {
        app.settings.onboardingDone = true
        WpLog.event(
            "app", "onboarding.done",
            "all_files" to Permissions.hasAllFiles(context), "notifications" to Permissions.hasNotifications(context),
            "battery_exempt" to Permissions.ignoresBatteryOptimizations(context),
        )
        hasStorage = StorageAccess.hasAllFilesAccess(context)
        screen = Screen.Home
    }

    // 系统返回键：二级页面回上一级；首页交给系统（退到桌面，会话由前台服务保活）
    BackHandler(enabled = screen != Screen.Home) {
        screen = when (val s = screen) {
            is Screen.Keys -> s.returnTo
            Screen.Licenses -> Screen.Settings
            is Screen.Permissions -> if (s.firstRun) {
                finishOnboarding()
                Screen.Home
            } else {
                Screen.Settings
            }
            else -> Screen.Home
        }
    }

    // inAppTextMenu：全应用的文字选择菜单只留 剪切/复制/粘贴/全选，不出现把文字交给其它应用的入口
    val inset = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).inAppTextMenu()
    when (val s = screen) {
        Screen.Home -> Box(inset) {
            HomeScreen(
                sessions = sessions.sessions,
                fileTabs = fileTabs,
                hosts = app.hosts.hosts,
                trees = trees,
                showStoragePrompt = !hasStorage && !promptDismissed && trees.isEmpty(),
                onOpenSession = ::open,
                onCloseSession = { sessions.close(it.id) },
                onOpenFiles = ::showFiles,
                onCloseFiles = { app.files.closeAll() },
                onLocalFiles = ::openLocalFiles,
                onLocalShell = { open(sessions.openLocal()) },
                onOpenTree = { openTree(it.uri) },
                onForgetTree = { t ->
                    if (filesOpened) app.files.tabs.firstOrNull { it.backend.id == "saf:${t.uri}" }?.let(app.files::close)
                    StorageAccess.release(context, t.uri)
                    trees = grantedTrees(context)
                },
                onConnect = ::connect,
                onSftp = ::openSftp,
                onEditHost = { h -> screen = Screen.EditHost(h?.id) },
                usage = app.usage,
                hostStatus = { h -> sessions.sessions.lastOrNull { it.hostId == h.id }?.let { sessionStatus(it).first } },
                onDuplicateHost = ::duplicateHost,
                onDeleteHost = ::deleteHost,
                onWake = ::wake,
                onKeys = { screen = Screen.Keys(Screen.Home) },
                onSettings = { screen = Screen.Settings },
                onStorageGranted = { hasStorage = StorageAccess.hasAllFilesAccess(context) },
                onTreePicked = ::openTree,
                onDismissStoragePrompt = {
                    app.settings.storagePromptDismissed = true
                    promptDismissed = true
                },
                localShell = app.settings.localShell,
            )
        }
        Screen.Settings -> Box(inset) {
            SettingsScreen(
                app = app,
                onBack = { screen = Screen.Home },
                onPermissions = { screen = Screen.Permissions(firstRun = false) },
                onLicenses = { screen = Screen.Licenses },
                onRdpComponent = { dialog = RootDialog.RdpInstall(null) },
                onLanguageChanged = onRecreate,
                listState = settingsScroll,
            )
        }
        Screen.Licenses -> Box(inset) { LicensesScreen(onBack = { screen = Screen.Settings }) }
        is Screen.Permissions -> Box(inset) {
            OnboardingScreen(firstRun = s.firstRun, onDone = { if (s.firstRun) finishOnboarding() else screen = Screen.Settings })
        }
        is Screen.EditHost -> Box(inset) {
            HostEditorScreen(
                initial = s.hostId?.let(app.hosts::get),
                creds = app.creds,
                keys = app.keys.keys,
                hosts = app.hosts.hosts,
                rdpDefaultQuality = app.settings.rdpDefaultQuality,
                gate = app.gate,
                onSave = { h, andConnect ->
                    app.hosts.upsert(h)
                    screen = Screen.Home
                    if (andConnect) connect(h)
                },
                onDelete = { h ->
                    deleteHost(h)
                    screen = Screen.Home
                },
                onCancel = { screen = Screen.Home },
                onManageKeys = { screen = Screen.Keys(s) },
            )
        }
        is Screen.Keys -> Box(inset) { KeysScreen(app, onBack = { screen = s.returnTo }) }
        Screen.Files -> Column(inset) {
            SessionTabs(sessions.sessions, filesOpen = true, activeSessionId = null, onSession = ::open, onFiles = {})
            FilesScreen(
                workspace = app.files,
                onBack = { screen = Screen.Home },
                onAddLocation = { dialog = RootDialog.AddLocation },
                modifier = Modifier.weight(1f),
            )
        }
        is Screen.Terminal -> {
            val active = sessions.get(s.sessionId)
            if (active == null) {
                screen = Screen.Home
            } else if (active is ActiveSession.Remote) {
                // 远程桌面：沉浸式全屏（系统栏由 RemoteScreen 隐藏），只避开刘海与输入法；会话切换走悬浮球 → 返回
                val extras = WpTheme.extras
                val host = active.hostId?.let(app.hosts::get)
                val sftpHost = host?.let { sessions.sshFor(it, app.hosts.hosts) }
                RemoteScreen(
                    session = active.session,
                    prefs = sessions.remotePrefs,
                    chrome = RemoteChrome(extras.chrome.ok, extras.chrome.busy, extras.chrome.error, MaterialTheme.colorScheme.background),
                    fontFamily = MonoFamily,
                    onBack = { screen = Screen.Home },
                    onClose = {
                        sessions.close(active.id)
                        screen = Screen.Home
                    },
                    onEditHost = host?.let { h -> { screen = Screen.EditHost(h.id) } },
                    onOpenFiles = sftpHost?.let { h -> { openSftp(h) } },
                    onInstallRdp = { dialog = RootDialog.RdpInstall(active.id) },
                    disconnectedArt = { Illustration(Art.Disconnected, size = 88.dp) },
                    modifier = Modifier.fillMaxSize()
                        .windowInsetsPadding(WindowInsets.displayCutout.union(WindowInsets.ime)),
                )
            } else {
                val extras = WpTheme.extras
                // 有对应的已保存主机时，断线卡片上多给一个「编辑连接」的出路（地址 / 认证写错了最常见）
                val editHost: (() -> Unit)? = active.hostId?.takeIf { app.hosts.get(it) != null }?.let { id -> { screen = Screen.EditHost(id) } }
                Column(inset) {
                    SessionTabs(sessions.sessions, filesOpen = fileTabs.isNotEmpty(), activeSessionId = active.id, onSession = ::open, onFiles = ::showFiles)
                    when (active) {
                        is ActiveSession.Terminal -> TerminalScreen(
                            controller = active.controller,
                            input = active.input,
                            viewState = active.viewState,
                            palette = extras.terminal,
                            chrome = extras.chrome,
                            fontFamily = MonoFamily,
                            fontSizeSp = app.settings.fontSizeSp,
                            onFontSize = { app.settings.fontSizeSp = it },
                            onEditConnection = editHost,
                            disconnectedArt = { Illustration(Art.Disconnected, size = 88.dp) },
                            onBack = { screen = Screen.Home },
                            onCloseSession = {
                                sessions.close(active.id)
                                screen = Screen.Home
                            },
                            modifier = Modifier.weight(1f),
                        )
                        is ActiveSession.Remote -> {}
                    }
                }
            }
        }
    }

    when (val d = dialog) {
        null -> {}
        RootDialog.StorageNeeded -> AlertDialog(
            onDismissRequest = { dialog = null },
            confirmButton = {},
            dismissButton = { TextButton({ dialog = null }) { Text(tx(R.string.cancel)) } },
            text = {
                StorageAccessCard(
                    // 从设置页回来：拿到权限了就直接进本机文件
                    onGranted = { if (StorageAccess.hasAllFilesAccess(context)) openLocalFiles() },
                    onTreePicked = ::openTree,
                )
            },
        )
        RootDialog.AddLocation -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(tx(R.string.open_location)) },
            confirmButton = {},
            dismissButton = { TextButton({ dialog = null }) { Text(tx(R.string.cancel)) } },
            text = {
                Column {
                    LocationChoice(tx(R.string.device_storage), app.files.localHome, ::openLocalFiles)
                    for (t in trees) LocationChoice(t.label, tx(R.string.granted_folder_detail)) { openTree(t.uri) }
                    LocationChoice(tx(R.string.grant_a_folder), tx(R.string.uses_the_system_folder_picker_no)) { runCatching { pickTree.launch(null) } }
                    for (h in app.hosts.hosts.filter { it.protocol == Protocol.Ssh }) {
                        LocationChoice("SFTP · " + h.name.ifBlank { h.host }, h.address) { openSftp(h) }
                    }
                }
            },
        )
        is RootDialog.Failed -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(tx(R.string.can_t_connect)) },
            text = { Text(d.message) },
            confirmButton = { TextButton({ dialog = null }) { Text(tx(R.string.got_it)) } },
        )
        is RootDialog.RdpInstall -> RdpInstallDialog(
            library = sessions.rdpLibrary,
            onInstalled = {
                dialog = null
                d.sessionId?.let(sessions::get)?.let { (it as? ActiveSession.Remote)?.desktop?.reconnect() }
            },
            onDismiss = { dialog = null },
        )
    }

    InteractionPrompts(sessions.interaction)
}

@Composable
private fun LocationChoice(title: String, detail: String, onClick: () -> Unit) {
    ListCard(onClick = onClick) {
        Column {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(detail, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}
