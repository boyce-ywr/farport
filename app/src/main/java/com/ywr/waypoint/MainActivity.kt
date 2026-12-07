package com.ywr.waypoint

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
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
import com.ywr.waypoint.ui.SettingsDialog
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
}

private sealed interface RootDialog {
    /** 要开本机文件但还没有存储权限。 */
    data object StorageNeeded : RootDialog

    /** 文件管理里点「＋」：选一个要打开的位置。 */
    data object AddLocation : RootDialog
    data class NotAvailable(val protocol: Protocol) : RootDialog
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as WaypointApp
        // 身份验证的结果回调必须在 Activity 启动前登记
        app.gate.attach(this)
        setContent {
            WaypointTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    WaypointRoot(app)
                }
            }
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
    GrantedTree(uri, path.substringAfterLast('/').ifBlank { if (id.startsWith("primary")) "内部存储" else id.ifBlank { "授权目录" } })
}

@Composable
private fun WaypointRoot(app: WaypointApp) {
    val context = LocalContext.current
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    var dialog by remember { mutableStateOf<RootDialog?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var fontSize by remember { mutableFloatStateOf(app.settings.fontSizeSp) }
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
        if (host.protocol == Protocol.Ssh) open(sessions.openSsh(host)) else dialog = RootDialog.NotAvailable(host.protocol)
    }

    val pickTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            StorageAccess.persist(context, uri)
            openTree(uri)
        }
    }

    BackHandler(enabled = screen != Screen.Home) {
        screen = (screen as? Screen.Keys)?.returnTo ?: Screen.Home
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
                onKeys = { screen = Screen.Keys(Screen.Home) },
                onSettings = { showSettings = true },
                onStorageGranted = { hasStorage = StorageAccess.hasAllFilesAccess(context) },
                onTreePicked = ::openTree,
                onDismissStoragePrompt = {
                    app.settings.storagePromptDismissed = true
                    promptDismissed = true
                },
            )
        }
        is Screen.EditHost -> Box(inset) {
            HostEditorScreen(
                initial = s.hostId?.let(app.hosts::get),
                creds = app.creds,
                keys = app.keys.keys,
                gate = app.gate,
                onSave = { h ->
                    app.hosts.upsert(h)
                    screen = Screen.Home
                },
                onDelete = { h ->
                    app.hosts.delete(h.id)
                    sessions.forgetHost(h.id)
                    Thread {
                        listOf(h.passwordCredId, h.keyCredId, h.keyPassphraseCredId).forEach(app.creds::delete)
                    }.start()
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
            } else {
                val extras = WpTheme.extras
                Column(inset) {
                    SessionTabs(sessions.sessions, filesOpen = fileTabs.isNotEmpty(), activeSessionId = active.id, onSession = ::open, onFiles = ::showFiles)
                    TerminalScreen(
                        controller = active.controller,
                        input = active.input,
                        viewState = active.viewState,
                        palette = extras.terminal,
                        chrome = extras.chrome,
                        fontFamily = MonoFamily,
                        fontSizeSp = fontSize,
                        onFontSize = {
                            fontSize = it
                            app.settings.fontSizeSp = it
                        },
                        onBack = { screen = Screen.Home },
                        onCloseSession = {
                            sessions.close(active.id)
                            screen = Screen.Home
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }

    when (val d = dialog) {
        null -> {}
        RootDialog.StorageNeeded -> AlertDialog(
            onDismissRequest = { dialog = null },
            confirmButton = {},
            dismissButton = { TextButton({ dialog = null }) { Text("取消") } },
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
            title = { Text("打开位置") },
            confirmButton = {},
            dismissButton = { TextButton({ dialog = null }) { Text("取消") } },
            text = {
                Column {
                    LocationChoice("本机存储", app.files.localHome, ::openLocalFiles)
                    for (t in trees) LocationChoice(t.label, "已授权的目录") { openTree(t.uri) }
                    LocationChoice("授权一个目录…", "用系统的目录选择器（不需要全盘权限）") { runCatching { pickTree.launch(null) } }
                    for (h in app.hosts.hosts.filter { it.protocol == Protocol.Ssh }) {
                        LocationChoice("SFTP · " + h.name.ifBlank { h.host }, h.address) { openSftp(h) }
                    }
                }
            },
        )
        is RootDialog.NotAvailable -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("${d.protocol.label} 还没有实现") },
            text = { Text("${d.protocol.label} 远程桌面在 M3 提供。这条连接的信息已经保存，到时候可以直接使用。") },
            confirmButton = { TextButton({ dialog = null }) { Text("知道了") } },
        )
    }

    InteractionPrompts(sessions.interaction)
    if (showSettings) SettingsDialog(app.settings) { showSettings = false }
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
