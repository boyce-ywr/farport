package com.ywr.farport.feature.remote

import com.ywr.farport.core.base.copyText
import com.ywr.farport.core.base.tx

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/** 远控界面里的语义色，由 App 主题给（深浅两套）。 */
data class RemoteChrome(
    val ok: Color,
    val busy: Color,
    val error: Color,
    /** 画布外的底色（远端桌面没铺满时露出来的部分）。 */
    val canvas: Color,
)

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/**
 * 远程桌面会话界面（docs/ux-remote.md）：
 * - 全屏画布 + **悬浮球**（可拖动、半透明、3 秒不碰自动淡出）；点球展开**工具条**（键盘 / 指针模式 / 画质 / 缩放 / 剪贴板 / 更多 / 断开）
 * - **沉浸式横屏**：进会话隐藏状态栏与导航栏（从边缘滑出可临时呼出），可锁横屏；内容避开刘海（由 App 给 displayCutout 边距）
 * - 连接中：「协商 → 认证 → 首帧」三段进度与每段耗时；失败：分类标题 + 原因 + 下一步
 * - 断线：顶部提示条显示重连倒计时，画面保留最后一帧；重连后整屏刷新、补发剪贴板
 * - 软键盘弹出时上方出现两行实体键（Esc/Tab/Ctrl/Alt/Shift/Win/方向/Home…/F1–F12/Ctrl+Alt+Del）
 * - 统计浮层（可开关）：帧率、RTT、带宽、解码耗时、丢帧率、输入到画面
 * - 剪贴板在界面可见时双向自动同步
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemoteScreen(
    session: RemoteSession,
    prefs: RemotePrefs,
    chrome: RemoteChrome,
    fontFamily: FontFamily,
    /** 回首页（会话留在后台）。 */
    onBack: () -> Unit,
    /** 断开并关闭会话。 */
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** 失败卡片上的「编辑连接」。 */
    onEditHost: (() -> Unit)? = null,
    /** 会话内文件传输（经 SSH 主机的 SFTP）；null = 这条连接没有可用的 SSH 通道。 */
    onOpenFiles: (() -> Unit)? = null,
    /** RDP 组件加载失败时，断开卡片上多一个「去设置里导入组件包」按钮（只是入口，不在连接流程里弹导入框）。 */
    onOpenRdpSettings: (() -> Unit)? = null,
    /** 失败卡片上的插画，由 App 给（本模块不画图）。 */
    disconnectedArt: @Composable () -> Unit = {},
) {
    val desktop = session.desktop
    val context = LocalContext.current
    val view = LocalView.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    val state by desktop.state.collectAsState()
    val banner by session.banner.collectAsState()
    val live by session.live.collectAsState()
    val auto by session.autoQuality.collectAsState()
    var expanded by remember { mutableStateOf(false) }
    var extraKeys by remember { mutableStateOf(false) }
    var zoom by remember { mutableStateOf(ZoomMode.Fit) }
    var pointerMode by remember { mutableStateOf(prefs.pointerMode) }
    var statsOn by remember { mutableStateOf(prefs.statsOverlay) }
    var landscape by remember { mutableStateOf(prefs.landscape) }
    var fpsCap by remember { mutableIntStateOf(prefs.frameRateCap) }
    var scrollSpeed by remember { mutableFloatStateOf(prefs.scrollSpeed) }
    var dialog by remember { mutableStateOf<SessionDialog?>(null) }
    var lastRemoteClip by remember { mutableStateOf<String?>(null) }
    var stickyTick by remember { mutableIntStateOf(0) }
    var canvas by remember { mutableStateOf<RemoteCanvasView?>(null) }
    var lastTouch by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var keyProfile by remember { mutableStateOf(prefs.keyProfile(session.hostId)) }
    var keyProfileOn by remember { mutableStateOf(prefs.keyProfileVisible(session.hostId) && keyProfile != null) }
    var editingKeys by remember { mutableStateOf(false) }
    var monitorIndex by remember { mutableIntStateOf(-1) }
    val imeVisible = WindowInsets.isImeVisible

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    // ── 沉浸式 + 横屏 ──
    DisposableEffect(landscape) {
        val activity = context.findActivity()
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        activity?.requestedOrientation =
            if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // ── 前后台：界面不可见（回首页 / 切后台 / 锁屏）= 后台 ──
    DisposableEffect(session) {
        session.onForeground(true)
        onDispose { session.onForeground(false) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { session.onForeground(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { session.onForeground(false) }

    // ── 剪贴板双向同步 ──
    DisposableEffect(desktop, clipboard) {
        val main = Handler(Looper.getMainLooper())
        var lastSeen: String? = null
        desktop.onRemoteClipboard = { text ->
            main.post {
                lastRemoteClip = text
                lastSeen = text
                runCatching { clipboard?.setPrimaryClip(ClipData.newPlainText("remote", text)) }
            }
        }
        val listener = ClipboardManager.OnPrimaryClipChangedListener {
            val t = clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
            // macOS 屏幕共享不能同步（收到 ClientCutText 会清空 Mac 的剪贴板）：clipboardSync = false 时什么都不发
            if (!t.isNullOrEmpty() && t != lastSeen && desktop.clipboardSync) {
                lastSeen = t
                session.lastSentClipboard = t
                desktop.sendClipboard(t)
            }
        }
        clipboard?.addPrimaryClipChangedListener(listener)
        onDispose {
            desktop.onRemoteClipboard = null
            clipboard?.removePrimaryClipChangedListener(listener)
        }
    }

    fun localClip(): String? = clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.takeIf { it.isNotEmpty() }

    fun cycleMonitor(step: Int) {
        val ms = desktop.monitors()
        val c = canvas ?: return
        if (ms.isEmpty()) {
            toast(tx(R.string.remote_one_monitor))
            return
        }
        // -1 = 全部显示器
        monitorIndex = ((monitorIndex + 1 + step).mod(ms.size + 1)) - 1
        if (monitorIndex < 0) c.setZoomMode(ZoomMode.Fit) else c.showMonitor(ms[monitorIndex])
        toast(if (monitorIndex < 0) tx(R.string.remote_all_monitors) else tx(R.string.remote_monitor_n, monitorIndex + 1, ms.size))
    }

    fun toggleKeyboard() {
        val c = canvas ?: return
        if (imeVisible) c.hideKeyboard() else c.showKeyboard()
    }

    Box(modifier.fillMaxSize().background(chrome.canvas)) {
        AndroidView(
            factory = { ctx ->
                RemoteCanvasView(ctx).apply {
                    keepScreenOn = true
                    onZoomModeChanged = { zoom = it }
                    onStickyChanged = { stickyTick++ }
                    onUserTouch = {
                        lastTouch = System.currentTimeMillis()
                        if (expanded) expanded = false
                    }
                    canvas = this
                }
            },
            update = { v ->
                v.canvasColor = chrome.canvas.toArgb()
                v.pointerMode = pointerMode
                v.frameRateCap = fpsCap
                v.predictiveScroll = prefs.predictiveScroll
                v.predictiveStaleFill = prefs.predictiveStaleFill
                v.scrollSpeed = scrollSpeed
                v.onSwipe3 = { g ->
                    when (g) {
                        SwipeGesture.Up -> toggleKeyboard()
                        SwipeGesture.Down -> onBack()
                        SwipeGesture.Left -> cycleMonitor(-1)
                        SwipeGesture.Right -> cycleMonitor(1)
                    }
                }
                if (v.desktop !== desktop) v.desktop = desktop
            },
            modifier = Modifier.fillMaxSize(),
        )

        // ── 按键映射叠层 ──
        val kp = keyProfile
        if (kp != null && (keyProfileOn || editingKeys)) {
            KeyMapOverlay(
                profile = kp,
                editing = editingKeys,
                fontFamily = fontFamily,
                onKeys = { syms, down -> canvas?.keysDown(syms, down) },
                onChange = {
                    keyProfile = it
                    prefs.setKeyProfile(session.hostId, it)
                },
                onDone = { editingKeys = false },
                onAdd = { dialog = SessionDialog.AddVirtualKey },
                onExport = {
                    clipboard?.setPrimaryClip(ClipData.newPlainText("waypoint keymap", KeyProfileCodec.encode(kp)))
                    toast(tx(R.string.remote_copied))
                },
                onImport = {
                    val text = localClip()
                    if (text == null) toast(tx(R.string.remote_clipboard_empty)) else runCatching { KeyProfileCodec.decode(text) }
                        .onSuccess {
                            keyProfile = it
                            prefs.setKeyProfile(session.hostId, it)
                            toast(tx(R.string.remote_keymap_imported, it.name, it.keys.size))
                        }
                        .onFailure { toast(it.message ?: tx(R.string.remote_bad_format)) }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }


        // ── 连接中 / 失败 ──
        val reconnectingBanner = banner is Banner.Reconnecting
        when (val s = state) {
            is RemoteState.Connecting -> if (!session.everConnected && !reconnectingBanner) {
                ProgressCard(desktop.displayName, s, chrome, onCancel = onClose, modifier = Modifier.align(Alignment.Center))
            }
            is RemoteState.Disconnected -> if (!session.everConnected || !s.canRetry) {
                FailureCard(
                    s.failure, chrome,
                    onRetry = { session.reconnectNow() },
                    onEdit = onEditHost,
                    onOpenRdpSettings = if (s.failure.kind == FailureKind.MissingComponent) onOpenRdpSettings else null,
                    onClose = onClose,
                    art = disconnectedArt,
                    where = desktop.protocolLabel + " · " + desktop.displayName,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            else -> {}
        }

        // ── 顶部：提示条（居中）+ 统计浮层（左上，在提示条下面，不互相遮挡） ──
        Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(top = 8.dp)) {
            banner?.let { b ->
                BannerBar(
                    b, chrome,
                    onReconnect = { session.reconnectNow() },
                    onDismiss = { session.dismissBanner() },
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 6.dp),
                )
            }
            if (statsOn && state is RemoteState.Connected) StatsOverlay(live, desktop, fontFamily, Modifier.padding(horizontal = 8.dp))
        }

        // ── 底部：软键盘的实体键行 + 展开的工具条 ──
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            if (imeVisible || extraKeys) {
                key(stickyTick) {
                    ExtraKeyRows(canvas, fontFamily, mac = state is RemoteState.Connected && desktop.remoteIsMac) { stickyTick++ }
                }
            }
            if (expanded) {
                Toolbar(
                    desktop = desktop,
                    state = state,
                    chrome = chrome,
                    fontFamily = fontFamily,
                    live = live,
                    auto = auto,
                    zoom = zoom,
                    pointerMode = pointerMode,
                    scrollSpeed = scrollSpeed,
                    onBack = onBack,
                    onKeyboard = {
                        expanded = false
                        canvas?.showKeyboard()
                    },
                    onPointerMode = {
                        pointerMode = if (pointerMode == PointerMode.Trackpad) PointerMode.Direct else PointerMode.Trackpad
                        prefs.pointerMode = pointerMode
                        toast(tx(R.string.remote_pointer_toast, pointerMode.label))
                    },
                    onScrollSpeed = {
                        scrollSpeed = ScrollSpeed.next(scrollSpeed)
                        prefs.scrollSpeed = scrollSpeed
                        toast(tx(R.string.remote_scroll_speed_toast, ScrollSpeed.label(scrollSpeed)))
                    },
                    onQuality = { dialog = SessionDialog.Quality },
                    onZoom = { canvas?.setZoomMode(if (zoom == ZoomMode.Fit) ZoomMode.OneToOne else ZoomMode.Fit) },
                    onClipboard = { dialog = SessionDialog.Clipboard },
                    onMore = { dialog = SessionDialog.More },
                    onDisconnect = onClose,
                    onCollapse = { expanded = false },
                )
            }
        }

        // ── 悬浮球 ──
        if (!expanded && !editingKeys) {
            FloatingBall(
                prefs = prefs,
                state = state,
                quality = desktop.quality,
                auto = auto,
                chrome = chrome,
                fontFamily = fontFamily,
                lastTouch = lastTouch,
                onTap = {
                    lastTouch = System.currentTimeMillis()
                    expanded = true
                },
            )
        }
    }

    when (dialog) {
        null -> {}
        SessionDialog.Clipboard -> ClipboardDialog(
            remoteText = lastRemoteClip,
            sync = desktop.clipboardSync,
            fontFamily = fontFamily,
            onSendLocal = {
                localClip()?.let {
                    session.lastSentClipboard = it
                    desktop.sendClipboard(it)
                }
                dialog = null
            },
            onTypeLocal = {
                // 远端不支持剪贴板（或是登录界面）时：把本机剪贴板的文字逐字「敲」进去
                localClip()?.let { canvas?.sendText(it) }
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        SessionDialog.Quality -> QualityDialog(
            desktop = desktop,
            auto = auto,
            fpsCap = fpsCap,
            onAuto = { session.setAutoQuality(it) },
            onPick = {
                session.setQualityManually(it)
                dialog = null
            },
            onFpsCap = {
                fpsCap = it
                session.setFrameRateCap(it)
            },
            onDismiss = { dialog = null },
        )
        SessionDialog.More -> MoreDialog(
            statsOn = statsOn,
            landscape = landscape,
            keyProfile = keyProfile,
            keyProfileOn = keyProfileOn,
            monitors = desktop.monitors().size,
            canOpenFiles = onOpenFiles != null,
            onCtrlAltDel = {
                canvas?.chord(com.ywr.farport.core.vnc.Keysym.CONTROL_L, com.ywr.farport.core.vnc.Keysym.ALT_L, com.ywr.farport.core.vnc.Keysym.DELETE)
                dialog = null
            },
            onWin = {
                canvas?.tapKey(com.ywr.farport.core.vnc.Keysym.SUPER_L)
                dialog = null
            },
            onStats = {
                statsOn = it
                prefs.statsOverlay = it
            },
            onLandscape = {
                landscape = it
                prefs.landscape = it
            },
            onExtraKeys = {
                extraKeys = !extraKeys
                dialog = null
            },
            onKeyProfileToggle = {
                if (keyProfile == null) {
                    val p = KeyProfileCodec.defaultGameProfile()
                    keyProfile = p
                    prefs.setKeyProfile(session.hostId, p)
                }
                keyProfileOn = it
                prefs.setKeyProfileVisible(session.hostId, it)
            },
            onEditKeys = {
                if (keyProfile == null) {
                    val p = KeyProfileCodec.defaultGameProfile()
                    keyProfile = p
                    prefs.setKeyProfile(session.hostId, p)
                }
                editingKeys = true
                expanded = false
                dialog = null
            },
            onMonitor = {
                cycleMonitor(1)
                dialog = null
            },
            onFiles = {
                dialog = null
                onOpenFiles?.invoke()
            },
            onRefresh = {
                desktop.refresh()
                dialog = null
            },
            onCopyStats = (state as? RemoteState.Connected)?.let { st ->
                {
                    // 连接信息 + 统计浮层上的那几行（浮层不拦触摸，所以没法长按选中，从这里拿）
                    val text = "${desktop.protocolLabel} · ${desktop.displayName}\n${st.width}×${st.height} · ${st.detail}\n" + statsText(live, desktop)
                    context.copyText("stats", text, tx(R.string.remote_copied))
                    dialog = null
                }
            },
            onDismiss = { dialog = null },
        )
        SessionDialog.AddVirtualKey -> AddVirtualKeyDialog(
            onAdd = { k ->
                keyProfile?.let { p ->
                    val np = p.copy(keys = (p.keys + k).take(KeyProfileCodec.MAX_KEYS))
                    keyProfile = np
                    prefs.setKeyProfile(session.hostId, np)
                }
                dialog = null
            },
            onDismiss = { dialog = null },
        )
    }

    LaunchedEffect(state) {
        // 断线时收起键盘：免得挡住失败卡片
        if (state is RemoteState.Disconnected && !session.everConnected) canvas?.hideKeyboard()
    }
}

internal enum class SessionDialog { Clipboard, Quality, More, AddVirtualKey }
