package com.ywr.farport

import android.Manifest
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.content.ClipboardManager
import android.content.ClipData
import android.os.Bundle
import android.os.SystemClock
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.ywr.farport.core.base.WpLog
import com.ywr.farport.core.base.copyText
import com.ywr.farport.core.base.tx
import com.ywr.farport.core.session.SessionState
import com.ywr.farport.core.creds.putString
import com.ywr.farport.core.files.LocalBackend
import com.ywr.farport.core.files.SftpBackend
import com.ywr.farport.core.rdp.RdpLibrary
import com.ywr.farport.data.HostProfile
import com.ywr.farport.data.Protocol
import com.ywr.farport.data.ThemeMode
import com.ywr.farport.feature.files.FileTab
import com.ywr.farport.feature.files.StorageAccess
import com.ywr.farport.core.keyboard.KbColors
import com.ywr.farport.core.keyboard.LocalKeyboardChoice
import com.ywr.farport.core.keyboard.PanelHostBox
import com.ywr.farport.feature.files.inAppTextMenu
import com.ywr.farport.feature.remote.RemoteChrome
import com.ywr.farport.feature.remote.RemoteScreen
import com.ywr.farport.feature.terminal.TerminalScreen
import com.ywr.farport.session.ActiveSession
import com.ywr.farport.session.RdpPreflight
import com.ywr.farport.ui.Art
import com.ywr.farport.ui.CopyErrorAction
import com.ywr.farport.ui.ErrorDialog
import com.ywr.farport.ui.GrantedTree
import com.ywr.farport.ui.HostEditorScreen
import com.ywr.farport.ui.Illustration
import com.ywr.farport.ui.InteractionPrompts
import com.ywr.farport.ui.KeysScreen
import com.ywr.farport.ui.LicensesScreen
import com.ywr.farport.ui.OnboardingScreen
import com.ywr.farport.ui.RdpInstallDialog
import com.ywr.farport.ui.RdpUnavailableDialog
import com.ywr.farport.ui.settings.SettingItem
import com.ywr.farport.ui.settings.SettingsCatalog
import com.ywr.farport.ui.tabs.AllSessionsSheet
import com.ywr.farport.ui.tabs.KindIcon
import com.ywr.farport.ui.tabs.SessionFrame
import com.ywr.farport.ui.tabs.SessionKind
import com.ywr.farport.ui.tabs.SessionLabels
import com.ywr.farport.ui.tabs.SessionStatus
import com.ywr.farport.ui.tabs.TabActions
import com.ywr.farport.ui.tabs.TabItem
import com.ywr.farport.ui.tabs.TabMenu
import com.ywr.farport.ui.tabs.hostAddress
import com.ywr.farport.ui.tabs.sessionTabItems
import com.ywr.farport.ui.SettingsScreen
import com.ywr.farport.ui.shell.CloseGuard
import com.ywr.farport.ui.shell.FileLocations
import com.ywr.farport.ui.shell.FilesDrawer
import com.ywr.farport.ui.shell.FilesPage
import com.ywr.farport.ui.shell.HostLibraryScreen
import com.ywr.farport.ui.shell.Nav
import com.ywr.farport.ui.settings.KeyBarScreen
import com.ywr.farport.ui.AttachSources
import com.ywr.farport.ui.UploadOverlay
import com.ywr.farport.ui.rememberAttachPicker
import com.ywr.farport.session.UploadBatch
import com.ywr.farport.ui.shell.Pillar
import com.ywr.farport.ui.shell.PillarFrame
import com.ywr.farport.ui.shell.RemotePage
import com.ywr.farport.ui.shell.Screen
import com.ywr.farport.ui.shell.ShellActions
import com.ywr.farport.ui.shell.ShellUiState
import com.ywr.farport.ui.shell.TerminalPage
import com.ywr.farport.ui.shell.MuxDisconnectedNote
import com.ywr.farport.ui.shell.MuxFlow
import com.ywr.farport.ui.shell.MuxFlowDialog
import com.ywr.farport.ui.shell.MuxHost
import com.ywr.farport.ui.shell.MuxSessionsScreen
import com.ywr.farport.core.mux.MuxException
import com.ywr.farport.core.mux.MuxKind
import com.ywr.farport.core.mux.MuxOpenProbe
import com.ywr.farport.core.mux.OpenMode
import com.ywr.farport.ui.theme.FarportTheme
import com.ywr.farport.ui.theme.MonoFamily
import com.ywr.farport.ui.theme.WpTheme
import kotlinx.coroutines.Dispatchers
import com.ywr.farport.core.files.FileBackendException
import com.ywr.farport.core.files.FileEntry
import com.ywr.farport.core.files.FileListing
import com.ywr.farport.core.files.FileType
import com.ywr.farport.core.files.PosixPath
import com.ywr.farport.data.Favorite
import com.ywr.farport.data.FavoriteValidity
import com.ywr.farport.data.Favorites
import com.ywr.farport.data.HostViews
import com.ywr.farport.feature.files.LocationHooks
import com.ywr.farport.feature.files.TerminalHooks
import com.ywr.farport.ui.shell.LocationRecovery
import com.ywr.farport.ui.shell.FavoriteDialog
import com.ywr.farport.ui.shell.FavoriteDialogs
import com.ywr.farport.ui.shell.FavoritesModel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ScreenSaver: Saver<Screen, String> = Saver({ Nav.encode(it) }, { Nav.decode(it) })

private sealed interface RootDialog {
    data class Failed(val message: String) : RootDialog

    /** 设置 › 远控 › 高级：替换内置的 RDP 组件（导入组件包）。只从设置进来，连接流程从不打开它。 */
    data object RdpComponent : RootDialog

    /** 连接 RDP 时组件确实加载失败：提示一次原因（详情折叠），给一个去设置的入口。 */
    class RdpUnavailable(val failure: RdpLibrary.Status.Failed) : RootDialog

    /** 打开 RDP 主机前发现没存密码：就地输一次。 */
    data class PasswordFix(val hostId: String) : RootDialog

    /** 接入远端的 tmux / herdr 会话：点主机时按打开方式进入（上次 / 一个 / 多个 / 零个）或「继续上次」。 */
    data class Mux(val hostId: String, val flow: MuxFlow) : RootDialog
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
        val app = application as FarportApp
        // 身份验证的结果回调必须在 Activity 启动前登记
        app.gate.attach(this)
        setContent {
            val dark = when (app.settings.theme) {
                ThemeMode.System -> isSystemInDarkTheme()
                ThemeMode.Dark -> true
                ThemeMode.Light -> false
            }
            LaunchedEffect(dark, app.settings.theme) { applySystemBars(dark, app.settings.theme) }
            FarportTheme(darkTheme = dark) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    // 路径类输入框（设置里的目录、shell 路径）拿到焦点时，终端键盘面板出现在屏幕底部；
                    // 用面板还是系统键盘，和终端是同一项偏好
                    CompositionLocalProvider(LocalKeyboardChoice provides app.settings.keyboardChoice) {
                        PanelHostBox(Modifier.fillMaxSize()) { FarportRoot(app, onRecreate = ::recreate) }
                    }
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
        // 三键导航下系统会给透明的导航条垫一层对比度遮罩（浅色主题里是一片发白的底）。应用自己的内容从不伸到导航条后面，
        // 那里画的就是页面 / 键盘面板的底色，用不着遮罩；关掉后浅色主题的导航条才与终端键盘面板同色（深色本来就没有）
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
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
        (application as FarportApp).gate.detach()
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
private fun FarportRoot(app: FarportApp, onRecreate: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // rememberSaveable：横竖屏本来就不重建（configChanges），但切换语言会 recreate——回来要还在原来那一屏、原来那一页
    var screen by rememberSaveable(stateSaver = ScreenSaver) {
        mutableStateOf(if (app.settings.onboardingDone) Screen.Main else Screen.Permissions(firstRun = true))
    }
    val shell = rememberSaveable(saver = ShellUiState.Saver) { ShellUiState() }
    // 会话里的文件抽屉：开着时是哪个位置（FileLocations 的 key）；null = 收起
    var drawer by rememberSaveable { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<RootDialog?>(null) }
    var favDialog by remember { mutableStateOf<FavoriteDialog?>(null) }
    // 刚点过的目录收藏：等它的标签读完目录，若「目录不在了」就给出路
    var pendingFavorite by remember { mutableStateOf<Favorite?>(null) }
    // 从文件页「连不上」点「编辑主机」进去的是哪台：保存回来就按新配置重连
    var hostEditFromFailure by remember { mutableStateOf<String?>(null) }
    val closeGuard = remember { CloseGuard() }
    // 「全部会话」面板开着没有
    var allSessions by remember { mutableStateOf(false) }
    var hasStorage by remember { mutableStateOf(StorageAccess.hasAllFilesAccess(context)) }
    var trees by remember { mutableStateOf(grantedTrees(context)) }
    // 文件工作区是懒创建的：没打开过文件页就不去碰它
    var filesOpened by remember { mutableStateOf(app.filesCreated) }
    // 远控页的「就地修复」：哪些 RDP 主机没存密码（读凭据库要碰磁盘，放 IO 线程）
    var credsTick by remember { mutableIntStateOf(0) }
    var missingPassword by remember { mutableStateOf<Set<String>>(emptySet()) }
    val sessions = app.sessions
    val hosts = app.hosts.hosts
    // 「接着上次」的记忆变了（接入、改名、结束）就重绘：主机行的「继续 <名>」、会话页的「上次」
    @Suppress("UNUSED_VARIABLE") val muxVersion = app.muxVersion.intValue

    LaunchedEffect(hosts.toList(), credsTick) {
        val rdp = hosts.filter { it.protocol == Protocol.Rdp }
        missingPassword = withContext(Dispatchers.IO) { rdp.filterNot { app.creds.contains(it.passwordCredId) }.map { it.id }.toSet() }
    }

    // 从系统设置页（授权）回来后重新检查
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasStorage = StorageAccess.hasAllFilesAccess(context)
        trees = grantedTrees(context)
        credsTick++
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
        sessions.markViewed(s.id)
        drawer = null
        screen = Screen.Session(s.id)
    }

    /**
     * 关闭一个会话（顶栏「关闭」、断线卡片「关闭会话」、列表页菜单里的「关闭」都走这里）：只关这一个，
     * 然后按 [Nav.afterClose] 落脚——还有别的会话就切到最近用过的那个，没有就回这类会话的列表页。
     * 连点两下只关一个：界面还没换屏时第二下拿到的是已经关掉的那个 id（`close` 幂等，什么也不做）；
     * 已经换到下一个会话了，第二下落在新会话的「关闭」上，由 [CloseGuard] 挡掉。
     */
    fun closeSession(id: String) {
        val now = SystemClock.uptimeMillis()
        if (closeGuard.isBounce(id, now)) return
        val closed = sessions.close(id) ?: return
        val home = if (closed.session is ActiveSession.Remote) Pillar.Remote else Pillar.Terminal
        val landing = Nav.afterClose(screen, id, home, closed.next?.id)
        if (landing.screen == screen) return
        // 文件抽屉是被关掉的那个会话的，不带到下一个会话里
        drawer = null
        landing.pillar?.let { shell.pillar = it }
        (landing.screen as? Screen.Session)?.let { closeGuard.switchedTo(it.sessionId, now) }
        screen = landing.screen
    }

    /**
     * 让文件工作区的当前标签切到 [key] 这个位置：已经开着就切过去，没开就开（SFTP 复用这台主机的共享 SSH 连接，
     * 没连上时用已保存的凭据自动连）。本机没有存储权限时什么也不开（文件页就地给授权引导）。成功返回 true。
     */
    fun showLocation(key: String, path: String? = null): Boolean {
        filesOpened = true
        val ws = app.files
        FileLocations.backendId(key, hosts)?.let { id ->
            val i = ws.tabs.indexOfFirst { it.backend.id == id }
            if (i >= 0) {
                ws.activeIndex = i
                shell.filesLocation = key
                path?.let(ws.tabs[i]::navigate)
                return true
            }
        }
        try {
            when {
                key == FileLocations.LOCAL -> {
                    hasStorage = StorageAccess.hasAllFilesAccess(context)
                    if (!hasStorage) return false
                    ws.open(LocalBackend(ws.localHome), path)
                }
                key.startsWith("tree:") -> ws.open(StorageAccess.openTree(context, Uri.parse(key.removePrefix("tree:"))), path)
                key.startsWith("sftp:") -> {
                    val host = app.hosts.get(key.removePrefix("sftp:")) ?: return false
                    ensureNotificationPermission()
                    ws.open(sessions.openSftp(host), path)
                }
                else -> return false
            }
        } catch (e: IllegalArgumentException) {
            // 配置层的问题当场弹框：含跳板链有误（JumpChainException：跳板被删 / 成环 / 超过 3 台），消息点名是哪台。
            // 网络层的跳板失败（连不上、认证失败、够不着下一跳、中途断开）由 SftpBackend 报成 Disconnected，
            // 文件页的标签显示「跳板 A：…」「跳板 A 断开」，不会崩也不会静默。
            dialog = RootDialog.Failed(e.message ?: tx(R.string.can_t_connect))
            return false
        }
        shell.filesLocation = key
        return true
    }

    fun selectLocation(key: String) {
        shell.filesLocation = key
        showLocation(key)
    }

    // ── 文件收藏（设计稿 A，docs/design/favorites/） ──

    fun favoriteHostLabel(f: Favorite): String = when {
        f.hostId == Favorite.LOCAL -> tx(R.string.shell_location_device)
        f.hostId.startsWith("tree:") -> trees.firstOrNull { FileLocations.tree(it.uri) == f.hostId }?.label ?: tx(R.string.granted_folder)
        else -> app.hosts.get(f.hostId)?.displayName ?: f.hostId.take(8)
    }

    fun favoriteValidity(f: Favorite): FavoriteValidity =
        Favorites.validity(f, HostViews.sftp(hosts).mapTo(HashSet()) { it.id }, trees.mapTo(HashSet()) { FileLocations.tree(it.uri) })

    /** 这个标签对应的收藏 hostId；临时位置（找不到对应的已保存主机 / 授权目录）为 null，不给收藏。 */
    fun favoriteHostOf(tab: FileTab): String? = FileLocations.keyOf(tab.backend.id, hosts, trees)?.let(FileLocations::favoriteHostId)

    fun toggleFavorites(tab: FileTab, entries: List<FileEntry>) {
        val hostId = favoriteHostOf(tab) ?: return
        val repo = app.favorites
        if (entries.isEmpty()) return
        if (entries.all { repo.find(hostId, it.path) != null }) {
            entries.forEach { e -> repo.find(hostId, e.path)?.let { repo.remove(it.id) } }
            app.files.toast(tx(R.string.fav_removed))
        } else {
            val added = entries.filter { e -> repo.add(hostId, e.path, if (e.isDirectory) Favorite.Kind.Dir else Favorite.Kind.File) }
            app.files.toast(
                if (added.size == 1) tx(R.string.fav_added, repo.find(hostId, added[0].path)?.displayName ?: added[0].name)
                else tx(R.string.fav_added_n, added.size),
            )
        }
        if (tab.selecting) tab.clearSelection()
    }

    /**
     * 点收藏：切到它所在的位置（没开就开；SFTP 没连上由 SessionManager 的共享连接自动连，进度在列表区就地显示），
     * 目录收藏进入该目录；文件收藏进入所在目录并直接打开预览。失效的先问要不要移除。
     */
    /**
     * 点收藏。[inDrawer]：在会话的文件抽屉里点的——抽屉切到收藏所在的位置，就地跳转，不离开会话。
     */
    fun openFavorite(f: Favorite, inDrawer: Boolean = false) {
        val validity = favoriteValidity(f)
        if (validity != FavoriteValidity.Ok) {
            favDialog = FavoriteDialog.Gone(f, validity)
            return
        }
        val target = FileLocations.favoriteTarget(f)
        if (inDrawer) drawer = target.key else shell.filesLocation = target.key
        // 别的文件的预览盖在列表上：先收起，目标目录才看得见（文件收藏下面马上换成它的预览）
        app.files.previews.clear()
        if (!showLocation(target.key, target.dir)) return
        val tab = app.files.active ?: return
        WpLog.event("favorites", "open", "kind" to f.kind.id, "remote" to target.key.startsWith("sftp:"), "drawer" to inDrawer)
        if (target.file == null) {
            pendingFavorite = f
            return
        }
        scope.launch {
            val entry = try {
                withContext(Dispatchers.IO) { tab.backend.stat(f.path) }
            } catch (e: FileBackendException.NotFound) {
                favDialog = FavoriteDialog.Missing(f, favoriteHostLabel(f))
                return@launch
            } catch (e: Exception) {
                // 连不上：列表区已经在显示原因与「重试」，这里只补一句
                if (e is kotlinx.coroutines.CancellationException) throw e
                app.files.toast(tx(R.string.fav_open_failed, e.message ?: e.javaClass.simpleName))
                return@launch
            }
            if (tab !in app.files.tabs) return@launch
            if (entry.isDirectory) tab.navigate(entry.path) else app.files.preview(tab.backend, entry)
        }
    }

    /** 收藏所在位置此刻开着的标签。 */
    fun favoriteTab(f: Favorite): FileTab? =
        FileLocations.backendId(FileLocations.ofFavorite(f), hosts)?.let { id -> app.files.tabs.firstOrNull { it.backend.id == id } }

    /** 收藏的唯一一份数据与操作：文件页与会话抽屉共用（收藏条、面板、星标、多选收藏都走它）。 */
    val favorites = object : FavoritesModel {
        override val items get() = app.favorites.items
        override val hintDismissed get() = app.favorites.hintDismissed
        override fun hostLabel(f: Favorite) = favoriteHostLabel(f)
        override fun validity(f: Favorite) = favoriteValidity(f)
        override fun tabFor(f: Favorite) = favoriteTab(f)
        override fun open(f: Favorite, inDrawer: Boolean) = openFavorite(f, inDrawer)
        override fun rename(f: Favorite) {
            favDialog = FavoriteDialog.Rename(f)
        }
        override fun moveToFront(f: Favorite) = app.favorites.moveToFront(f.id)
        override fun remove(f: Favorite) = app.favorites.remove(f.id)
        override fun move(f: Favorite, to: Int) = app.favorites.move(f.id, to)
        override fun addHere(tab: FileTab) =
            toggleFavorites(tab, listOf(FileEntry(tab.path, PosixPath.name(tab.path).ifEmpty { tab.backend.rootLabel }, FileType.Directory)))
        override fun dismissHint() = app.favorites.dismissHint()
        override fun supports(tab: FileTab) = favoriteHostOf(tab) != null
        override fun isFavorite(tab: FileTab, path: String) = favoriteHostOf(tab)?.let { app.favorites.find(it, path) } != null
        override fun toggle(tab: FileTab, entries: List<FileEntry>) = toggleFavorites(tab, entries)
    }

    /** 按当前配置重建一个文件位置（关掉旧标签、在同一目录重开）：主机改过地址 / 凭据后，旧标签手里的连接已经作废。 */
    fun reopenLocation(tab: FileTab, key: String) {
        val path = tab.target
        app.files.close(tab)
        showLocation(key, path)
    }

    /** 连不上时的出路：「重试」重建连接，「编辑主机」去改这台主机，保存回来自动按新配置重连。 */
    val locationHooks = object : LocationHooks {
        override fun editHost(tab: FileTab): (() -> Unit)? {
            val key = FileLocations.keyOf(tab.backend.id, hosts, trees)?.takeIf { it.startsWith("sftp:") } ?: return null
            val hostId = key.removePrefix("sftp:")
            return {
                hostEditFromFailure = hostId
                screen = Screen.EditHost(hostId, returnTo = screen)
            }
        }

        override fun reconnect(tab: FileTab) {
            val key = FileLocations.keyOf(tab.backend.id, hosts, trees)
            if (key != null && key.startsWith("sftp:")) reopenLocation(tab, key) else tab.refresh()
        }
    }

    /**
     * 「在终端中插入路径」：这个位置所在的主机（本机存储 = 本机 shell）有连着的终端会话才给，
     * 插进其中最近用过的那个——在会话的文件抽屉里就是正看着的这个会话。只打字，不回车。
     */
    val terminalHooks = TerminalHooks { tab ->
        val key = FileLocations.keyOf(tab.backend.id, hosts, trees)
        val hostId = when {
            key == FileLocations.LOCAL -> null
            key != null && key.startsWith("sftp:") -> key.removePrefix("sftp:")
            else -> return@TerminalHooks null
        }
        sessions.sessions
            .filter { it is ActiveSession.Terminal && it.hostId == hostId && it.controller.session.state.value == SessionState.Connected }
            .maxByOrNull { sessions.recency(it.id) ?: -1 }
            ?.let { (it as ActiveSession.Terminal).input::paste }
    }

    /** 关掉文件页的一个位置标签（文件页标签栏与「全部会话」面板共用）。 */
    fun closeLocation(tab: FileTab) {
        app.files.close(tab)
        if (FileLocations.backendId(shell.filesLocation, hosts) == tab.backend.id) {
            shell.filesLocation = app.files.active?.let { FileLocations.keyOf(it.backend.id, hosts, trees) } ?: FileLocations.LOCAL
        }
    }

    /** 一串会话依次关（「关闭其他」「关闭已断开的」）：正看着的那个放最后关，免得先切到下一个、又被 [CloseGuard] 当成连点挡掉。 */
    fun closeSessions(ids: List<String>) {
        val current = (screen as? Screen.Session)?.sessionId
        ids.sortedBy { it == current }.forEach(::closeSession)
    }

    fun fileTabFor(item: TabItem): FileTab? = app.files.tabs.firstOrNull { FILE_ITEM_PREFIX + it.backend.id == item.id }

    /**
     * 会话标签（标签条、左栏、「全部会话」面板）的回调。关闭一律走 [closeSession]（只关这一个、切到最近用过的另一个、
     * 一个不剩回列表页），文件位置走 [closeLocation]；这里不另做落脚判断。
     */
    val tabActions = TabActions(
        onSelect = { item ->
            allSessions = false
            if (item.kind == SessionKind.Files) {
                fileTabFor(item)?.let { t ->
                    FileLocations.keyOf(t.backend.id, hosts, trees)?.let(::selectLocation)
                    shell.pillar = Pillar.Files
                    screen = Screen.Main
                }
            } else {
                sessions.get(item.id)?.let(::open)
            }
        },
        onClose = { item -> if (item.kind == SessionKind.Files) fileTabFor(item)?.let(::closeLocation) else closeSession(item.id) },
        onMenu = { item, m ->
            val s = sessions.get(item.id)
            when (m) {
                TabMenu.Reconnect -> when (s) {
                    is ActiveSession.Terminal -> s.controller.reconnect()
                    is ActiveSession.Remote -> s.desktop.reconnect()
                    null -> {}
                }
                TabMenu.EditConnection -> s?.hostId?.let {
                    allSessions = false
                    screen = Screen.EditHost(it, returnTo = screen)
                }
                TabMenu.CopyAddress -> s?.hostId?.let(app.hosts::get)?.let { h ->
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("address", hostAddress(h)))
                    // Android 13 起系统自己会提示「已复制」，不再叠一个
                    if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, tx(R.string.tabs_address_copied), Toast.LENGTH_SHORT).show()
                }
                TabMenu.CloseOthers -> closeSessions(sessions.sessions.map { it.id }.filter { it != item.id })
                TabMenu.Close -> if (item.kind == SessionKind.Files) fileTabFor(item)?.let(::closeLocation) else closeSession(item.id)
            }
        },
        onAll = { allSessions = true },
    )

    fun browseFiles(host: HostProfile) {
        selectLocation(FileLocations.sftp(host))
        shell.pillar = Pillar.Files
        screen = Screen.Main
    }

    fun openTree(uri: Uri) {
        trees = grantedTrees(context)
        selectLocation(FileLocations.tree(uri))
    }

    fun startSession(host: HostProfile) {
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

    /**
     * 接入 [host] 上的 tmux / herdr 会话 [name]（会话页、连接时进入、继续上次都走这里），并记成这台主机「上次的会话」。
     * 同一个会话已经开着终端（且没断）就切回去，不重复开；[detachOthers]（tmux `-d`）总是新开。
     */
    fun attachMux(host: HostProfile, kind: MuxKind, name: String, create: Boolean, detachOthers: Boolean) {
        val existing = sessions.muxTerminal(host.id, kind, name)
        if (existing != null && !detachOthers && existing.controller.session.state.value !is SessionState.Disconnected) {
            open(existing)
            return
        }
        app.usage.markUsed(host.id)
        try {
            val s = sessions.openMux(host, kind, name, create, detachOthers)
            app.mux.remember(host.id, kind, name)
            app.muxCache.noteAttached(host.id, kind, name)
            open(s)
        } catch (e: IllegalArgumentException) {
            dialog = RootDialog.Failed(e.message ?: tx(R.string.can_t_connect))
        } catch (e: MuxException) {
            dialog = RootDialog.Failed(e.message ?: tx(R.string.can_t_connect))
        }
    }

    fun muxHost(host: HostProfile) = MuxHost(
        host = host,
        service = { kind -> sessions.muxService(host, kind) },
        attach = { kind, name, create, detach -> attachMux(host, kind, name, create, detach) },
        plainShell = { startSession(host) },
        renamed = { kind, from, to ->
            sessions.muxRenamed(host.id, kind, from, to)
            app.mux.renamed(host.id, kind, from, to)
            app.muxCache.invalidate(host.id)
        },
        ended = { kind, name ->
            app.mux.ended(host.id, kind, name)
            app.muxCache.invalidate(host.id)
        },
        probeOpen = { kind ->
            app.muxCache.get(host.id, kind) ?: sessions.probeForOpen(host, kind).also { app.muxCache.put(host.id, kind, it) }
        },
        listed = { kind, probe -> app.muxCache.put(host.id, kind, MuxOpenProbe.of(probe)) },
        notify = { text -> Toast.makeText(context, text, Toast.LENGTH_LONG).show() },
        promptPending = { sessions.interaction.prompts.isNotEmpty() },
    )

    /**
     * 点主机的主动作。RDP 打开前先加载内置组件（so 已经在 APK 里，用户不用做任何事）、查有没有存密码：
     * 没存密码 → 输密码框（存下 / 这次连接时再输）；组件确实加载失败 → 提示一次原因（不弹导入框，见 [RdpPreflight]）。
     */
    fun connect(host: HostProfile, override: OpenMode? = null) {
        // SSH 主机的打开方式（主机配置 → 跟随全局 → 设置里的默认；长按菜单可一次性覆盖）解析成 tmux / herdr 时：
        // 先列会话再决定（上次的还在 / 只有一个直接进，多个让选，零个问要不要新建，用不了回退普通 shell）
        if (host.protocol == Protocol.Ssh) {
            (override ?: host.openMode).resolve(app.settings.openMode).kind?.let { kind ->
                dialog = RootDialog.Mux(host.id, MuxFlow.Open(kind))
                return
            }
            if (override != null) return startSession(host)
        }
        if (host.protocol != Protocol.Rdp) return startSession(host)
        scope.launch {
            val (status, hasPassword) = withContext(Dispatchers.IO) {
                sessions.rdpLibrary.load() to app.creds.contains(host.passwordCredId)
            }
            when (val next = RdpPreflight.decide(status, hasPassword)) {
                RdpPreflight.Connect -> startSession(host)
                RdpPreflight.AskPassword -> dialog = RootDialog.PasswordFix(host.id)
                is RdpPreflight.Unavailable -> dialog = RootDialog.RdpUnavailable(next.failure)
            }
        }
    }

    /** 去设置里 RDP 组件那一项（远控 › 高级）。 */
    fun openRdpSettings() {
        dialog = null
        shell.pillar = Pillar.Settings
        screen = Screen.Main
        shell.list(Pillar.Settings).requestScrollToItem(SettingsCatalog.lazyIndexOf(SettingItem.RdpComponent))
    }

    fun deleteHost(h: HostProfile) {
        if (filesOpened) {
            FileLocations.backendId(FileLocations.sftp(h), hosts)?.let { id -> app.files.tabs.firstOrNull { it.backend.id == id }?.let(app.files::close) }
        }
        if (shell.filesLocation == FileLocations.sftp(h)) shell.filesLocation = FileLocations.LOCAL
        app.hosts.delete(h.id)
        app.usage.forget(h.id)
        app.mux.forgetHost(h.id)
        app.muxCache.invalidate(h.id)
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

    val pickTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            StorageAccess.persist(context, uri)
            openTree(uri)
        }
    }

    /**
     * 会话里开着文件抽屉时的返回：终端视图拿着焦点，会先于 Compose 的返回处理收到返回键，所以在这里按
     * `FilesScreen` 的顺序处理一遍（关预览 → 清选择 → 目录后退 → 收起抽屉）。返回 false = 抽屉没开。
     */
    fun drawerBack(): Boolean {
        if (drawer == null) return false
        val ws = app.files
        val tab = ws.active
        when {
            ws.closePreview() -> {}
            tab != null && tab.selecting -> tab.clearSelection()
            tab != null && tab.back() -> {}
            else -> drawer = null
        }
        return true
    }

    fun finishOnboarding() {
        app.settings.onboardingDone = true
        WpLog.event(
            "app", "onboarding.done",
            "all_files" to Permissions.hasAllFiles(context), "notifications" to Permissions.hasNotifications(context),
            "battery_exempt" to Permissions.ignoresBatteryOptimizations(context),
        )
        hasStorage = StorageAccess.hasAllFilesAccess(context)
        screen = Screen.Main
    }

    val actions = ShellActions(
        openSession = ::open,
        closeSession = { closeSession(it.id) },
        connect = { connect(it) },
        localShell = { open(sessions.openLocal()) },
        browseFiles = ::browseFiles,
        editHost = { h, protocol ->
            screen = Screen.EditHost(h?.id, returnTo = if (screen == Screen.HostLibrary) Screen.HostLibrary else Screen.Main, protocol = protocol.name)
        },
        duplicateHost = ::duplicateHost,
        copyAddress = { h -> context.copyText("address", hostAddress(h), tx(R.string.tabs_address_copied)) },
        deleteHost = ::deleteHost,
        wake = { app.wake.wake(it) },
        cancelWake = { app.wake.cancel(it.id) },
        dismissWake = { app.wake.dismiss(it.id) },
        muxSessions = { screen = Screen.MuxSessions(it.id) },
        resumeMux = { h -> app.mux.last(h.id)?.let { m -> dialog = RootDialog.Mux(h.id, MuxFlow.Resume(m)) } },
        lastMux = { h -> app.mux.last(h.id) },
        connectWith = { h, mode -> connect(h, override = mode) },
        globalOpenMode = { app.settings.openMode },
        hostLibrary = { screen = Screen.HostLibrary },
        keys = { screen = Screen.Keys(Screen.Main) },
    )

    // 终端键盘只在终端会话里开着：离开（回列表、去编辑主机、切到远程桌面）就收起，下次进来是关着的；
    // 终端会话之间互相切换不动它
    val inTerminal = (screen as? Screen.Session)?.let { sessions.get(it.sessionId) } is ActiveSession.Terminal
    LaunchedEffect(inTerminal) { if (!inTerminal) app.keyboard.reset() }

    // 系统返回键：二级页 / 会话回到进来的地方；「设置」回上一次所在的功能页；功能页交给系统（退到桌面，会话由前台服务保活）
    BackHandler(enabled = screen != Screen.Main || !shell.pillar.isFeature) {
        val s = screen
        when {
            s == Screen.Main -> Nav.backFromTab(shell.pillar, shell.lastFeature)?.let { shell.pillar = it }
            s is Screen.Session && (drawerBack() || app.keyboard.back()) -> {}
            s is Screen.Permissions && s.firstRun -> finishOnboarding()
            else -> screen = Nav.back(s) ?: Screen.Main
        }
    }

    // inAppTextMenu：全应用的文字选择菜单只留 剪切/复制/粘贴/全选，不出现把文字交给其它应用的入口
    val inset = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).inAppTextMenu()
    when (val s = screen) {
        Screen.Main -> PillarFrame(
            shell.pillar,
            onSelect = { shell.pillar = it },
            counts = mapOf(
                Pillar.Terminal to sessions.sessions.count { it is ActiveSession.Terminal },
                Pillar.Remote to sessions.sessions.count { it is ActiveSession.Remote },
                Pillar.Files to sftpCount,
            ),
            modifier = inset,
        ) {
            when (shell.pillar) {
                Pillar.Terminal -> TerminalPage(
                    state = shell,
                    sessions = sessions.sessions,
                    hosts = hosts,
                    usage = app.usage,
                    localShell = app.settings.localShell,
                    wakeStates = app.wake.states,
                    wakeClock = app.wake::now,
                    lastViewed = { hostId -> sessions.latestTerminal(hostId)?.id },
                    actions = actions,
                )
                Pillar.Remote -> RemotePage(
                    state = shell,
                    sessions = sessions.sessions,
                    hosts = hosts,
                    usage = app.usage,
                    wakeStates = app.wake.states,
                    wakeClock = app.wake::now,
                    needsFix = { h -> if (h.id in missingPassword) tx(R.string.shell_fix_password) else null },
                    actions = actions,
                )
                Pillar.Files -> {
                    // 第一次进文件页：打开上次选的位置（默认本机）
                    LaunchedEffect(Unit) {
                        if (app.files.tabs.isEmpty()) {
                            val key = shell.filesLocation.ifEmpty { FileLocations.LOCAL }
                            shell.filesLocation = key
                            showLocation(key)
                        }
                    }
                    FilesPage(
                        state = shell,
                        workspace = app.files,
                        hosts = hosts,
                        trees = trees,
                        hasStorage = hasStorage,
                        onSelect = ::selectLocation,
                        onCloseLocation = ::closeLocation,
                        onGrantFolder = { runCatching { pickTree.launch(null) } },
                        onStorageGranted = {
                            hasStorage = StorageAccess.hasAllFilesAccess(context)
                            if (hasStorage) showLocation(FileLocations.LOCAL)
                        },
                        onTreePicked = ::openTree,
                        onExit = { (context as? android.app.Activity)?.moveTaskToBack(true) },
                        actions = actions,
                        favorites = favorites,
                        location = locationHooks,
                        terminal = terminalHooks,
                    )
                }
                Pillar.Settings -> SettingsScreen(
                    app = app,
                    onKeys = actions.keys,
                    onPermissions = { screen = Screen.Permissions(firstRun = false) },
                    onLicenses = { screen = Screen.Licenses },
                    onRdpComponent = { dialog = RootDialog.RdpComponent },
                    onLanguageChanged = onRecreate,
                    onHostLibrary = actions.hostLibrary,
                    onKeyBar = { screen = Screen.KeyBar },
                    listState = shell.list(Pillar.Settings),
                )
            }
        }
        is Screen.MuxSessions -> Box(inset) {
            val host = app.hosts.get(s.hostId)
            if (host == null) {
                LaunchedEffect(s) { screen = Screen.Main }
            } else {
                MuxSessionsScreen(
                    mux = muxHost(host),
                    last = app.mux.last(host.id),
                    openMode = host.openMode,
                    globalMode = app.settings.openMode,
                    onOpenMode = { app.hosts.upsert(host.copy(openMode = it)) },
                    onBack = { screen = Screen.Main },
                )
            }
        }
        Screen.HostLibrary -> Box(inset) {
            HostLibraryScreen(hosts = hosts, usage = app.usage, actions = actions, onBack = { screen = Screen.Main })
        }
        Screen.Licenses -> Box(inset) { LicensesScreen(onBack = { screen = Screen.Main }) }
        Screen.KeyBar -> Box(inset) { KeyBarScreen(app.settings, onBack = { screen = Screen.Main }) }
        is Screen.Permissions -> Box(inset) {
            OnboardingScreen(firstRun = s.firstRun, onDone = { if (s.firstRun) finishOnboarding() else screen = Screen.Main })
        }
        is Screen.EditHost -> Box(inset) {
            HostEditorScreen(
                initial = s.hostId?.let(app.hosts::get),
                creds = app.creds,
                keys = app.keys.keys,
                hosts = hosts,
                rdpDefaultQuality = app.settings.rdpDefaultQuality,
                globalOpenMode = app.settings.openMode,
                gate = app.gate,
                onSave = { h, andConnect ->
                    val before = app.hosts.get(h.id)
                    app.hosts.upsert(h)
                    credsTick++
                    screen = s.returnTo
                    // 这台主机开着文件标签、且连接配置变了（或是从「连不上」页过来的）：按新配置在原目录重连
                    if (filesOpened) {
                        LocationRecovery.reopenAfterSave(before, h, app.files.tabs.map { it.backend.id }, fromFailure = hostEditFromFailure == h.id)
                            ?.let { id -> app.files.tabs.firstOrNull { it.backend.id == id } }
                            ?.let { t -> reopenLocation(t, FileLocations.sftp(h)) }
                    }
                    hostEditFromFailure = null
                    if (andConnect) connect(h)
                },
                onDelete = { h ->
                    deleteHost(h)
                    screen = s.returnTo
                },
                onCancel = {
                    hostEditFromFailure = null
                    screen = s.returnTo
                },
                onManageKeys = { screen = Screen.Keys(s) },
                defaultProtocol = Protocol.entries.firstOrNull { it.name == s.protocol } ?: Protocol.Ssh,
            )
        }
        is Screen.Keys -> Box(inset) { KeysScreen(app, onBack = { screen = s.returnTo }) }
        is Screen.Session -> {
            val active = sessions.get(s.sessionId)
            if (active == null) {
                LaunchedEffect(s) { screen = Screen.Main }
            } else {
                val host = active.hostId?.let(app.hosts::get)
                Box(Modifier.fillMaxSize()) {
                    if (active is ActiveSession.Remote) {
                        // 远程桌面：沉浸式全屏（系统栏由 RemoteScreen 隐藏），只避开刘海与输入法；会话切换走悬浮球 → 返回
                        val extras = WpTheme.extras
                        val sftpHost = host?.let { sessions.sshFor(it, hosts) }
                        // 关掉一个远程桌面后可能直接切到另一个：RemoteScreen 里的界面状态（画布、按键方案、对话框…）
                        // 都是这一个会话的，按会话 id 重建，不把上一个会话的带过来
                        key(active.id) {
                            RemoteScreen(
                                session = active.session,
                                prefs = sessions.remotePrefs,
                                chrome = RemoteChrome(extras.chrome.ok, extras.chrome.busy, extras.chrome.error, MaterialTheme.colorScheme.background),
                                fontFamily = MonoFamily,
                                onBack = { screen = Screen.Main },
                                onClose = { closeSession(active.id) },
                                onEditHost = host?.let { h -> { screen = Screen.EditHost(h.id) } },
                                onOpenFiles = sftpHost?.let { h ->
                                    {
                                        val key = FileLocations.sftp(h)
                                        if (showLocation(key)) drawer = key
                                    }
                                },
                                onOpenRdpSettings = ::openRdpSettings,
                                disconnectedArt = { Illustration(Art.Disconnected, size = 88.dp) },
                                modifier = Modifier.fillMaxSize()
                                    .windowInsetsPadding(WindowInsets.displayCutout.union(WindowInsets.ime)),
                            )
                        }
                    } else if (active is ActiveSession.Terminal) {
                        val extras = WpTheme.extras
                        // 有对应的已保存主机时，断线卡片上多给一个「编辑连接」的出路（地址 / 认证写错了最常见）
                        val editHost: (() -> Unit)? = host?.let { h -> { screen = Screen.EditHost(h.id) } }
                        // 会话内的文件：SSH 会话 = 这台主机的 SFTP；本机 shell = 本机存储（有权限时）
                        val filesKey = when {
                            host?.protocol == Protocol.Ssh -> FileLocations.sftp(host)
                            active.hostId == null && hasStorage -> FileLocations.LOCAL
                            else -> null
                        }
                        val tabItems = sessionTabItems(sessions.sessions, app.hosts::get)
                        val me = tabItems.firstOrNull { it.id == active.id }
                        // 附件：只有 SSH 会话（含 tmux / herdr）有远端可传；走这台主机那条共享连接上的 SFTP，插入到这个终端
                        val sshHost = host?.takeIf { it.protocol == Protocol.Ssh }
                        val uploads = active.uploads
                        val upload: (UploadBatch) -> Unit = { batch ->
                            if (sshHost != null) {
                                uploads.start(
                                    batch,
                                    backend = { sessions.openSftp(sshHost) },
                                    connected = { active.controller.session.state.value == SessionState.Connected },
                                    dir = { app.settings.uploadDir },
                                    insert = active.input::paste,
                                )
                            }
                        }
                        val attach = rememberAttachPicker(upload) { msg -> Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
                        SessionFrame(tabItems, activeId = active.id, actions = tabActions, modifier = inset) { body ->
                            TerminalScreen(
                                controller = active.controller,
                                input = active.input,
                                viewState = active.viewState,
                                palette = extras.terminal,
                                chrome = extras.chrome,
                                fontFamily = MonoFamily,
                                fontSizeSp = app.settings.fontSizeSp,
                                onFontSize = { app.settings.fontSizeSp = it },
                                keyBar = app.settings.keyBar,
                                keyboard = app.keyboard,
                                // 文件抽屉（含里面的预览）盖着终端时会把系统键盘收走：不算用户收起，回来后重新弹
                                covered = drawer != null,
                                keyColors = KbColors.of(extras.isDark),
                                onAttach = attach.takeIf { sshHost != null },
                                onPasteImage = if (sshHost != null) { uri -> upload(AttachSources.clipboard(context, uri)) } else null,
                                overlay = { UploadOverlay(uploads) },
                                onEditConnection = editHost,
                                disconnectedArt = { Illustration(Art.Disconnected, size = 88.dp) },
                                // 返回键：先收文件抽屉，再收键盘 / 选择条，最后才离开会话；左上角的「‹」不管键盘，直接走
                                onBack = { if (!drawerBack() && !app.keyboard.back()) screen = Screen.Main },
                                onUp = { if (!drawerBack()) screen = Screen.Main },
                                onCloseSession = { closeSession(active.id) },
                                onOpenFiles = filesKey?.let { key -> { if (showLocation(key)) drawer = key } },
                                title = me?.name,
                                leading = me?.let { t ->
                                    { KindIcon(t.kind, t.status, MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.surface) }
                                },
                                disconnectedExtra = {
                                    active.mux?.let { m ->
                                        host?.let { h ->
                                            // 每次断开重新看一眼（key：断线状态对象）
                                            key(active.controller.session.state.value) {
                                                MuxDisconnectedNote(
                                                    mux = muxHost(h), kind = m.kind, name = m.session,
                                                    onRecreated = { active.controller.reconnect() },
                                                    onSessions = { screen = Screen.MuxSessions(h.id) },
                                                )
                                            }
                                        }
                                    }
                                    // 断开原因一键复制（带上是哪台主机）；正常结束的会话没有原因，不显示
                                    (active.controller.session.state.collectAsState().value as? SessionState.Disconnected)?.reason?.let { why ->
                                        CopyErrorAction(tx(com.ywr.farport.feature.terminal.R.string.term_disconnected_title), why, me?.let { t -> listOfNotNull(t.name, t.address).joinToString(" · ") })
                                    }
                                },
                                modifier = body,
                            )
                        }
                    }
                    val drawerKey = drawer
                    FilesDrawer(
                        open = drawerKey != null,
                        title = tx(R.string.shell_files_of, drawerTitle(drawerKey, hosts)),
                        workspace = if (drawerKey != null && filesOpened) app.files else null,
                        onClose = { drawer = null },
                        favorites = favorites,
                        location = locationHooks,
                        terminal = terminalHooks,
                    )
                }
            }
        }
    }

    // 启动时从 hosts.json 里修掉的多行地址（旧版编辑器不拦多行粘贴）：告诉用户丢了哪几行，提示一次
    val addressFixes = app.hosts.repaired.filter { it.dropped.isNotEmpty() }
    if (addressFixes.isNotEmpty() && dialog == null) {
        AlertDialog(
            onDismissRequest = { app.hosts.repaired.clear() },
            title = { Text(tx(R.string.hosts_repaired_title)) },
            text = {
                Column {
                    Text(tx(R.string.hosts_repaired_intro))
                    for (r in addressFixes) Text(tx(R.string.hosts_repaired_line, r.name, r.after, r.dropped.joinToString(", ")))
                    Text(tx(R.string.hosts_repaired_hint))
                }
            },
            confirmButton = { TextButton({ app.hosts.repaired.clear() }) { Text(tx(R.string.got_it)) } },
        )
    }

    // 刚点过的目录收藏：它的标签读完目录后，若「目录不在了」就给出路（文件页、会话抽屉都走这里）
    pendingFavorite?.let { f ->
        val t = favoriteTab(f)
        if (t == null) {
            pendingFavorite = null
        } else if (!t.loading) {
            LaunchedEffect(f, t) {
                if (t.missing && FileListing.keyOf(t.path) == f.path) favDialog = FavoriteDialog.Missing(f, favoriteHostLabel(f))
                pendingFavorite = null
            }
        }
    }

    favDialog?.let { d ->
        FavoriteDialogs(
            dialog = d,
            hostLabel = ::favoriteHostLabel,
            onDismiss = { favDialog = null },
            onRename = { f, label ->
                favDialog = null
                app.favorites.rename(f.id, label)
            },
            onRemove = { f ->
                favDialog = null
                app.favorites.remove(f.id)
                app.files.toast(tx(R.string.fav_removed))
            },
            onOpenParent = { f ->
                favDialog = null
                val key = FileLocations.ofFavorite(f)
                // 目录收藏 = 它的上级；文件收藏 = 所在目录（两者都是路径的上一级）
                showLocation(key, PosixPath.parent(f.path) ?: PosixPath.ROOT)
            },
        )
    }

    when (val d = dialog) {
        null -> {}
        is RootDialog.Failed -> ErrorDialog(tx(R.string.can_t_connect), d.message) { dialog = null }
        RootDialog.RdpComponent -> RdpInstallDialog(library = sessions.rdpLibrary, onDismiss = { dialog = null })
        is RootDialog.RdpUnavailable -> RdpUnavailableDialog(
            failure = d.failure,
            onOpenSettings = ::openRdpSettings,
            onDismiss = { dialog = null },
        )
        is RootDialog.Mux -> {
            val host = app.hosts.get(d.hostId)
            if (host == null) {
                dialog = null
            } else {
                MuxFlowDialog(
                    flow = d.flow,
                    mux = muxHost(host),
                    last = app.mux.last(host.id),
                    onSessions = { screen = Screen.MuxSessions(host.id) },
                    // 只关自己这一个：接入失败时 attachMux 可能已经换成了「连不上」的对话框
                    onDismiss = { if (dialog == d) dialog = null },
                )
            }
        }
        is RootDialog.PasswordFix -> {
            val host = app.hosts.get(d.hostId)
            if (host == null) {
                dialog = null
            } else {
                PasswordFixDialog(
                    host = host,
                    onSave = { pw ->
                        scope.launch {
                            val err = runCatching {
                                app.gate.unlockingAsync(tx(R.string.save_credentials_to_encrypted_storage)) { app.creds.putString(host.passwordCredId, pw) }
                            }.exceptionOrNull()
                            dialog = null
                            credsTick++
                            if (err != null) dialog = RootDialog.Failed(err.message ?: err.javaClass.simpleName) else startSession(host)
                        }
                    },
                    onAskLater = {
                        dialog = null
                        startSession(host)
                    },
                    onDismiss = { dialog = null },
                )
            }
        }
    }

    if (allSessions) {
        val sessionItems = sessionTabItems(sessions.sessions, app.hosts::get)
        // 文件组：文件页开着的 SFTP 位置（和底栏「文件」的计数同一口径）
        val fileItems = fileTabs.filter { it.backend is SftpBackend }.map { t ->
            val h = FileLocations.keyOf(t.backend.id, hosts, trees)?.removePrefix("sftp:")?.let(app.hosts::get)
            TabItem(
                id = FILE_ITEM_PREFIX + t.backend.id,
                kind = SessionKind.Files,
                name = SessionLabels.base(h?.name, h?.host, t.backend.displayName),
                status = SessionStatus.Idle,
                statusText = "SFTP · " + t.path,
                address = h?.let(::hostAddress),
                hasHost = h != null,
            )
        }
        AllSessionsSheet(
            items = sessionItems + fileItems,
            activeId = (screen as? Screen.Session)?.sessionId,
            recency = sessions::recency,
            actions = tabActions,
            onNew = {
                allSessions = false
                screen = Screen.Main
            },
            onCloseDisconnected = { list -> closeSessions(list.map { it.id }) },
            onDismiss = { allSessions = false },
        )
    }

    InteractionPrompts(sessions.interaction)
}

private fun drawerTitle(key: String?, hosts: List<HostProfile>): String = when {
    key == null -> ""
    key.startsWith("sftp:") -> hosts.firstOrNull { it.id == key.removePrefix("sftp:") }?.let { it.name.ifBlank { it.host } }.orEmpty()
    else -> tx(R.string.shell_location_device)
}

/**
 * 远控页的就地修复：这台 RDP 主机没存密码。输入后「保存并连接」；或「连接时再输」（由会话里的凭据框问）。
 */
@Composable
private fun PasswordFixDialog(host: HostProfile, onSave: (String) -> Unit, onAskLater: () -> Unit, onDismiss: () -> Unit) {
    var pw by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tx(R.string.shell_fix_password_title, host.name.ifBlank { host.host })) },
        text = {
            Column {
                Text(tx(R.string.shell_fix_password_detail), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = pw,
                    onValueChange = { pw = it },
                    label = { Text(tx(R.string.shell_password)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton({ onSave(pw) }, enabled = pw.isNotEmpty()) { Text(tx(R.string.shell_save_and_connect)) } },
        dismissButton = { TextButton(onAskLater) { Text(tx(R.string.shell_ask_when_connecting)) } },
    )
}

/** 「全部会话」面板里文件位置的 id 前缀（后面接文件后端 id），和会话 id（UUID）不会撞。 */
private const val FILE_ITEM_PREFIX = "files:"
