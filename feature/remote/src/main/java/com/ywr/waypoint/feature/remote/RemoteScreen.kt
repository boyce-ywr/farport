package com.ywr.waypoint.feature.remote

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
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("已断开", color = chrome.error, style = MaterialTheme.typography.bodyLarge)
                    Text(s.reason, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium)
                    Row {
                        if (s.reason == RdpRemote.NOT_INSTALLED && onInstallRdp != null) {
                            Action("导入 RDP 组件", emphasized = true, onClick = onInstallRdp)
                        }
                        Action("重连", emphasized = s.reason != RdpRemote.NOT_INSTALLED) { desktop.reconnect() }
                        Action("关闭会话", onClick = onClose)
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
                        Action("‹", onClick = onBack)
                        val (dot, label) = when (val s = state) {
                            is RemoteState.Connected -> chrome.ok to "${s.width}×${s.height} · ${s.detail}"
                            is RemoteState.Connecting -> chrome.busy to s.step
                            is RemoteState.Disconnected -> chrome.error to s.reason
                            RemoteState.Closed -> chrome.error to "已关闭"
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
                                    append(" · %.0f 帧/秒".format(st.updatesPerSecond))
                                    st.kilobytesPerSecond?.let { append(" · %.0f KB/s".format(it)) }
                                    append(" · 绘制 %.1f ms".format(drawMs))
                                }
                            }
                            Text(
                                line, style = MaterialTheme.typography.bodySmall.copy(fontFamily = fontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Action("收起") { toolbar = false }
                    }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Action("⌨ 键盘") {
                            extraKeys = true
                            canvas?.showKeyboard()
                        }
                        Action(if (extraKeys) "扩展键 ▾" else "扩展键 ▴") { extraKeys = !extraKeys }
                        Action("缩放·${zoom.label}") {
                            canvas?.setZoomMode(if (zoom == ZoomMode.Fit) ZoomMode.OneToOne else ZoomMode.Fit)
                        }
                        Action("剪贴板") { showClipboard = true }
                        Action("画质·${desktop.quality.label}") { showQuality = true }
                        Action("断开", onClick = onClose)
                    }
                }
            }
        } else {
            Box(
                Modifier.align(Alignment.BottomEnd).padding(12.dp).size(40.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f))
                    .clickable { toolbar = true },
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
            title = { Text("画质") },
            text = {
                Column {
                    for (q in desktop.qualityChoices) {
                        Text(
                            (if (q == desktop.quality) "● " else "○ ") + q.label + qualityHint(desktop, q),
                            modifier = Modifier.fillMaxWidth().clickable {
                                desktop.setQuality(q)
                                showQuality = false
                            }.padding(vertical = 10.dp),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    if (desktop.protocolLabel == "RDP") {
                        Text(
                            "高画质帧率更高，但内存与流量大约多一倍；手机内存紧张时应用可能被系统回收。",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Text("切换画质会重新连接一次。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { TextButton({ showQuality = false }) { Text("关闭") } },
        )
    }
}

private fun qualityHint(d: RemoteDesktop, q: RemoteQuality): String = if (d.remoteIsMac) {
    // macOS 屏幕共享不支持 Tight，实测只回 ZRLE：高 / 中与无损一样，低是 16 位色 ZRLE
    when (q) {
        RemoteQuality.Lossless -> "（ZRLE，32 位）"
        RemoteQuality.Low -> "（16 位色 ZRLE）"
        else -> "（Mac 不支持 Tight，实际与无损相同）"
    }
} else when (d.protocolLabel to q) {
    "VNC" to RemoteQuality.Lossless -> "（ZRLE，32 位，最清楚、最费流量）"
    "VNC" to RemoteQuality.High -> "（Tight + JPEG 质量 8）"
    "VNC" to RemoteQuality.Medium -> "（Tight + JPEG 质量 6）"
    "VNC" to RemoteQuality.Low -> "（16 位色 + 最高压缩）"
    "RDP" to RemoteQuality.High -> "（32 位色 + 图形管线；1080p 内存约 330 MB）"
    "RDP" to RemoteQuality.Low -> "（默认：16 位色、不开图形管线，内存约 220 MB）"
    else -> ""
}

private sealed interface ExtraKey {
    val label: String
    data class Tap(override val label: String, val keysym: Int) : ExtraKey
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
    ExtraKey.Tap("←", Keysym.LEFT),
    ExtraKey.Tap("↑", Keysym.UP),
    ExtraKey.Tap("↓", Keysym.DOWN),
    ExtraKey.Tap("→", Keysym.RIGHT),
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
                Modifier.height(34.dp).widthIn(min = 40.dp).clip(RoundedCornerShape(8.dp))
                    .background(if (active) scheme.primary else scheme.surfaceVariant)
                    .clickable {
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
        title = { Text("剪贴板") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!sync) {
                    Text(
                        "macOS 屏幕共享不支持 VNC 剪贴板（Mac 不会把复制的内容发过来，发过去还会清空 Mac 的剪贴板），所以不同步。" +
                            "要把本机的文字送过去，请用「逐字键入」。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    return@Column
                }
                Text(
                    "会话界面开着时双向自动同步：远端复制的文字会直接进本机剪贴板，本机复制的也会发过去。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("远端最近一次复制", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                    Box(Modifier.fillMaxWidth().height(96.dp).verticalScroll(rememberScrollState()).padding(8.dp)) {
                        SelectionContainer {
                            Text(
                                remoteText ?: "（还没有）",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = fontFamily),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { if (sync) TextButton(onSendLocal) { Text("发送本机剪贴板") } },
        dismissButton = {
            Row {
                TextButton(onTypeLocal) { Text("逐字键入") }
                TextButton(onDismiss) { Text("关闭") }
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

@Composable
private fun Action(text: String, emphasized: Boolean = false, onClick: () -> Unit) {
    Text(
        text,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 8.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
    )
}
