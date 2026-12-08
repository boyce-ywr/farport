package com.ywr.waypoint.feature.remote

import com.ywr.waypoint.core.base.fmt
import com.ywr.waypoint.core.base.tx
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.ywr.waypoint.core.vnc.Keysym
import kotlinx.coroutines.delay

/** 远控界面里的语义色，由 App 主题给（深浅两套）。 */
data class RemoteChrome(
    val ok: Color,
    val busy: Color,
    val error: Color,
    /** 画布外的底色（远端桌面没铺满时露出来的部分）。 */
    val canvas: Color,
)

/**
 * 远程桌面会话界面：全屏画布 + 底部可折叠工具条（键盘 / 缩放 / 剪贴板 / 画质 / 断开）+ 扩展键行。
 * 剪贴板在界面可见时双向自动同步（远端 → 本机直接写；本机变化 → 发给远端）。
 */
@Composable
fun RemoteScreen(
    desktop: RemoteDesktop,
    chrome: RemoteChrome,
    fontFamily: FontFamily,
    onBack: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** RDP 组件没装时，断开卡片上多一个「安装」按钮。 */
    onInstallRdp: (() -> Unit)? = null,
    /** 这个会话对应一台保存的主机时非空：断开卡片上多一个「编辑连接」。 */
    onEditConnection: (() -> Unit)? = null,
    /** 断开卡片上的插画，由 App 给（本模块不画图）。 */
    disconnectedArt: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    val state by desktop.state.collectAsState()
    var toolbar by remember { mutableStateOf(true) }
    var extraKeys by remember { mutableStateOf(false) }
    var zoom by remember { mutableStateOf(ZoomMode.Fit) }
    var stats by remember { mutableStateOf<RemoteStats?>(null) }
    var drawMs by remember { mutableStateOf(0f) }
    var showClipboard by remember { mutableStateOf(false) }
    var showQuality by remember { mutableStateOf(false) }
    var lastRemoteClip by remember { mutableStateOf<String?>(null) }
    var stickyTick by remember { mutableIntStateOf(0) }
    var canvas by remember { mutableStateOf<RemoteCanvasView?>(null) }

    // ── 剪贴板双向同步 ──
    DisposableEffect(desktop, clipboard) {
        val main = Handler(Looper.getMainLooper())
        var lastSent: String? = null
        desktop.onRemoteClipboard = { text ->
            main.post {
                lastRemoteClip = text
                lastSent = text
                runCatching { clipboard?.setPrimaryClip(ClipData.newPlainText("remote", text)) }
            }
        }
        val listener = ClipboardManager.OnPrimaryClipChangedListener {
            val t = clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
            if (!t.isNullOrEmpty() && t != lastSent && desktop.clipboardSync) {
                lastSent = t
                desktop.sendClipboard(t)
            }
        }
        clipboard?.addPrimaryClipChangedListener(listener)
        onDispose {
            desktop.onRemoteClipboard = null
            clipboard?.removePrimaryClipChangedListener(listener)
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { desktop.refresh() }

    LaunchedEffect(desktop) {
        while (true) {
            stats = desktop.stats()
            drawMs = RemoteCanvasView.lastDrawMs
            delay(1000)
        }
    }

    Box(modifier.fillMaxSize().background(chrome.canvas)) {
        AndroidView(
            factory = { ctx ->
                RemoteCanvasView(ctx).apply {
                    keepScreenOn = true
                    onZoomModeChanged = { zoom = it }
                    onStickyChanged = { stickyTick++ }
                    canvas = this
                }
            },
            update = { v ->
                v.canvasColor = chrome.canvas.toArgb()
                if (v.desktop !== desktop) v.desktop = desktop
            },
            modifier = Modifier.fillMaxSize(),
        )

        // ── 连接中 / 断开 ──
        when (val s = state) {
            is RemoteState.Connecting -> StatusCard(Modifier.align(Alignment.Center)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = chrome.busy)
                    Spacer(Modifier.size(10.dp))
                    Text(s.step, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium)
                }
            }
            is RemoteState.Disconnected -> StatusCard(Modifier.align(Alignment.Center)) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    disconnectedArt()
                    Text(tx(R.string.remote_disconnected_title), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyLarge)
                    Text(s.reason, color = chrome.error, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                    Text(
                        tx(if (s.missingComponent) R.string.remote_hint_missing_component else R.string.remote_disconnected_hint),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                    )
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        if (s.missingComponent && onInstallRdp != null) {
                            Action(tx(R.string.remote_import_rdp_component), emphasized = true, onClick = onInstallRdp)
                        }
                        Action(tx(R.string.remote_reconnect), emphasized = !s.missingComponent) { desktop.reconnect() }
                        if (onEditConnection != null) Action(tx(R.string.remote_edit_connection), onClick = onEditConnection)
                        Action(tx(R.string.remote_close_session), onClick = onClose)
                    }
                }
            }
            else -> {}
        }

        // ── 底部工具条 ──
        if (toolbar) {
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                if (extraKeys) {
                    key(stickyTick) { ExtraKeys(canvas, fontFamily, mac = state is RemoteState.Connected && desktop.remoteIsMac) { stickyTick++ } }
                }
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface.copy(alpha = 0.94f))) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Action("‹", description = tx(R.string.remote_a11y_back), onClick = onBack)
                        val (dot, label) = when (val s = state) {
                            is RemoteState.Connected -> chrome.ok to "${s.width}×${s.height} · ${s.detail}"
                            is RemoteState.Connecting -> chrome.busy to s.step
                            is RemoteState.Disconnected -> chrome.error to s.reason
                            RemoteState.Closed -> chrome.error to tx(R.string.remote_state_closed)
                        }
                        Box(Modifier.padding(start = 2.dp, end = 6.dp).size(8.dp).clip(CircleShape).background(dot))
                        Column(Modifier.weight(1f)) {
                            Text(
                                desktop.displayName, style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            val line = buildString {
                                append(label)
                                stats?.let { st ->
                                    st.latencyMs?.let { append(" · RTT $it ms") }
                                    append(fmt(tx(R.string.remote_stat_fps_fmt), st.updatesPerSecond))
                                    st.kilobytesPerSecond?.let { append(fmt(" · %.0f KB/s", it)) }
                                    append(fmt(tx(R.string.remote_stat_draw_fmt), drawMs))
                                }
                            }
                            Text(
                                line, style = MaterialTheme.typography.bodySmall.copy(fontFamily = fontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Action(tx(R.string.remote_hide_toolbar)) { toolbar = false }
                    }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Action(tx(R.string.remote_keyboard)) {
                            extraKeys = true
                            canvas?.showKeyboard()
                        }
                        Action(if (extraKeys) tx(R.string.remote_extra_keys_open) else tx(R.string.remote_extra_keys_closed)) { extraKeys = !extraKeys }
                        Action(tx(R.string.remote_zoom_label, zoom.label)) {
                            canvas?.setZoomMode(if (zoom == ZoomMode.Fit) ZoomMode.OneToOne else ZoomMode.Fit)
                        }
                        Action(tx(R.string.remote_clipboard)) { showClipboard = true }
                        Action(tx(R.string.remote_quality_label, desktop.quality.label)) { showQuality = true }
                        Action(tx(R.string.remote_disconnect), onClick = onClose)
                    }
                }
            }
        } else {
            Box(
                Modifier.align(Alignment.BottomEnd).padding(12.dp).size(48.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f))
                    .semantics { contentDescription = tx(R.string.remote_a11y_show_toolbar) }
                    .clickable(role = Role.Button) { toolbar = true },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (state is RemoteState.Connected) chrome.ok else chrome.busy))
            }
        }
    }

    if (showClipboard) {
        ClipboardDialog(
            remoteText = lastRemoteClip,
            sync = desktop.clipboardSync,
            fontFamily = fontFamily,
            onSendLocal = {
                clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.takeIf { it.isNotEmpty() }?.let(desktop::sendClipboard)
                showClipboard = false
            },
            onTypeLocal = {
                // 远端不支持剪贴板（或是登录界面）时：把本机剪贴板的文字逐字「敲」进去
                clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.let { canvas?.sendText(it) }
                showClipboard = false
            },
            onDismiss = { showClipboard = false },
        )
    }
    if (showQuality) {
        AlertDialog(
            onDismissRequest = { showQuality = false },
            title = { Text(tx(R.string.remote_quality)) },
            text = {
                Column {
                    for (q in desktop.qualityChoices) {
                        Text(
                            (if (q == desktop.quality) "● " else "○ ") + q.label + qualityHint(desktop, q),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .selectable(selected = q == desktop.quality, role = Role.RadioButton) {
                                    desktop.setQuality(q)
                                    showQuality = false
                                }.padding(vertical = 12.dp),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    if (desktop.protocolLabel == "RDP") {
                        Text(
                            tx(R.string.remote_high_quality_gives_a_higher_frame),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Text(tx(R.string.remote_changing_quality_reconnects_once), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { TextButton({ showQuality = false }) { Text(tx(R.string.remote_close)) } },
        )
    }
}

private fun qualityHint(d: RemoteDesktop, q: RemoteQuality): String = if (d.remoteIsMac) {
    // macOS 屏幕共享不支持 Tight，实测只回 ZRLE：高 / 中与无损一样，低是 16 位色 ZRLE
    when (q) {
        RemoteQuality.Lossless -> tx(R.string.remote_hint_mac_lossless)
        RemoteQuality.Low -> tx(R.string.remote_hint_mac_low)
        else -> tx(R.string.remote_hint_mac_same_as_lossless)
    }
} else when (d.protocolLabel to q) {
    "VNC" to RemoteQuality.Lossless -> tx(R.string.remote_hint_vnc_lossless)
    "VNC" to RemoteQuality.High -> tx(R.string.remote_hint_vnc_high)
    "VNC" to RemoteQuality.Medium -> tx(R.string.remote_hint_vnc_medium)
    "VNC" to RemoteQuality.Low -> tx(R.string.remote_hint_vnc_low)
    "RDP" to RemoteQuality.High -> tx(R.string.remote_hint_rdp_high)
    "RDP" to RemoteQuality.Low -> tx(R.string.remote_hint_rdp_low)
    else -> ""
}

private sealed interface ExtraKey {
    val label: String

    /** 读屏用的说法；null = 直接读 [label]。 */
    val spoken: Int? get() = null

    data class Tap(override val label: String, val keysym: Int, override val spoken: Int? = null) : ExtraKey
    data class Sticky(override val label: String, val keysym: Int) : ExtraKey
    data class Chord(override val label: String, val keysyms: IntArray) : ExtraKey
}

private val EXTRA_KEYS: List<ExtraKey> = listOf(
    ExtraKey.Tap("Esc", Keysym.ESCAPE),
    ExtraKey.Tap("Tab", Keysym.TAB),
    ExtraKey.Sticky("Ctrl", Keysym.CONTROL_L),
    ExtraKey.Sticky("Alt", Keysym.ALT_L),
    ExtraKey.Sticky("Shift", Keysym.SHIFT_L),
    ExtraKey.Sticky("Win", Keysym.SUPER_L),
    ExtraKey.Tap("←", Keysym.LEFT, R.string.remote_a11y_left),
    ExtraKey.Tap("↑", Keysym.UP, R.string.remote_a11y_up),
    ExtraKey.Tap("↓", Keysym.DOWN, R.string.remote_a11y_down),
    ExtraKey.Tap("→", Keysym.RIGHT, R.string.remote_a11y_right),
    ExtraKey.Tap("Home", Keysym.HOME),
    ExtraKey.Tap("End", Keysym.END),
    ExtraKey.Tap("PgUp", Keysym.PAGE_UP),
    ExtraKey.Tap("PgDn", Keysym.PAGE_DOWN),
    ExtraKey.Tap("Del", Keysym.DELETE),
    ExtraKey.Chord("Ctrl+Alt+Del", intArrayOf(Keysym.CONTROL_L, Keysym.ALT_L, Keysym.DELETE)),
) + (1..12).map { ExtraKey.Tap("F$it", Keysym.f(it)) }

/** Mac 上 Alt 发出去是 Option、Win 是 Command（映射在 `RfbClient.appleKeysym`）。 */
private fun macLabel(label: String): String = when (label) {
    "Alt" -> "Option"
    "Win" -> "⌘"
    else -> label
}

@Composable
private fun ExtraKeys(canvas: RemoteCanvasView?, fontFamily: FontFamily, mac: Boolean, onSticky: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().background(scheme.surface.copy(alpha = 0.94f)).horizontalScroll(rememberScrollState())
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (k in EXTRA_KEYS) {
            val active = k is ExtraKey.Sticky && canvas?.sticky?.active?.contains(k.keysym) == true
            Box(
                Modifier.height(48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                    .background(if (active) scheme.primary else scheme.surfaceVariant)
                    .semantics {
                        // Mac 上 Win 键显示成「⌘」：符号读屏读不出来，报键名
                        val spoken = if (mac && k.label == "Win") "Command" else k.spoken?.let { tx(it) }
                        spoken?.let { contentDescription = it }
                        if (k is ExtraKey.Sticky) stateDescription = tx(if (active) R.string.remote_a11y_sticky_on else R.string.remote_a11y_sticky_off)
                    }
                    .clickable(role = Role.Button) {
                        when (k) {
                            is ExtraKey.Tap -> canvas?.tapKey(k.keysym)
                            is ExtraKey.Sticky -> canvas?.sticky?.toggle(k.keysym)
                            is ExtraKey.Chord -> canvas?.chord(*k.keysyms)
                        }
                        onSticky()
                    }
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (mac) macLabel(k.label) else k.label, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = fontFamily),
                    color = if (active) scheme.onPrimary else scheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun ClipboardDialog(
    remoteText: String?,
    sync: Boolean,
    fontFamily: FontFamily,
    onSendLocal: () -> Unit,
    onTypeLocal: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tx(R.string.remote_clipboard)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!sync) {
                    Text(
                        tx(R.string.remote_clipboard_mac_unsupported),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    return@Column
                }
                Text(
                    tx(R.string.remote_while_the_session_screen_is_open),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(tx(R.string.remote_last_copied_on_the_remote_side), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                    Box(Modifier.fillMaxWidth().height(96.dp).verticalScroll(rememberScrollState()).padding(8.dp)) {
                        SelectionContainer {
                            Text(
                                remoteText ?: tx(R.string.remote_nothing_yet),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = fontFamily),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { if (sync) TextButton(onSendLocal) { Text(tx(R.string.remote_send_device_clipboard)) } },
        dismissButton = {
            Row {
                TextButton(onTypeLocal) { Text(tx(R.string.remote_type_it_out)) }
                TextButton(onDismiss) { Text(tx(R.string.remote_close)) }
            }
        },
    )
}

@Composable
private fun StatusCard(modifier: Modifier, content: @Composable () -> Unit) {
    Surface(modifier.padding(24.dp), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
        Box(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) { content() }
    }
}

/** 工具条 / 卡片上的文字按钮：可点范围不小于 48dp；[description] 给读屏。 */
@Composable
private fun Action(text: String, emphasized: Boolean = false, description: String? = null, onClick: () -> Unit) {
    Box(
        Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(6.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}
