package com.ywr.farport.feature.remote

import com.ywr.farport.core.base.ClipText
import com.ywr.farport.core.base.copyText
import com.ywr.farport.core.base.fmt
import com.ywr.farport.core.base.tx

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import com.ywr.farport.core.vnc.Keysym
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

// ───────────────────────── 悬浮球 ─────────────────────────

/**
 * 可拖动的悬浮球：半透明，3 秒没碰画面 / 球就淡到几乎看不见；点一下展开工具条。
 * 球心一个状态点（绿 = 已连接、琥珀 = 连接中、红 = 断开），下面一个小字 = 当前画质档（自动档带「A」）。
 */
@Composable
internal fun FloatingBall(
    prefs: RemotePrefs,
    state: RemoteState,
    quality: RemoteQuality,
    auto: Boolean,
    chrome: RemoteChrome,
    fontFamily: FontFamily,
    lastTouch: Long,
    onTap: () -> Unit,
) {
    var faded by remember { mutableStateOf(false) }
    var poke by remember { mutableLongStateOf(0L) }
    LaunchedEffect(lastTouch, poke) {
        faded = false
        delay(3000)
        faded = true
    }
    val alpha by animateFloatAsState(if (faded) 0.28f else 0.9f, label = "ball")
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val ballPx = with(density) { 46.dp.toPx() }
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        var fx by remember { mutableFloatStateOf(prefs.ballX) }
        var fy by remember { mutableFloatStateOf(prefs.ballY) }
        val x = (fx * wPx - ballPx / 2).coerceIn(0f, (wPx - ballPx).coerceAtLeast(0f))
        val y = (fy * hPx - ballPx / 2).coerceIn(0f, (hPx - ballPx).coerceAtLeast(0f))
        val dot = when (state) {
            is RemoteState.Connected -> chrome.ok
            is RemoteState.Connecting -> chrome.busy
            else -> chrome.error
        }
        Box(
            Modifier
                .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                .size(46.dp)
                .alpha(alpha)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.82f))
                .semantics(mergeDescendants = true) {
                    contentDescription = tx(R.string.remote_a11y_show_toolbar)
                    role = Role.Button
                    onClick { onTap(); true }
                }
                .pointerInput(Unit) { detectTapGestures(onTap = { onTap() }) }
                .pointerInput(wPx, hPx) {
                    detectDragGestures(
                        onDragStart = { poke = System.nanoTime() },
                        onDragEnd = {
                            // 松手吸到最近的左右边
                            fx = if (fx < 0.5f) ballPx / 2 / wPx else 1f - ballPx / 2 / wPx
                            prefs.ballX = fx
                            prefs.ballY = fy
                            poke = System.nanoTime()
                        },
                    ) { change, drag ->
                        change.consume()
                        fx = (fx + drag.x / wPx).coerceIn(0f, 1f)
                        fy = (fy + drag.y / hPx).coerceIn(0f, 1f)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(9.dp).clip(CircleShape).background(dot))
                Text(
                    (if (auto) "A" else "") + quality.label,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = fontFamily),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
            }
        }
    }
}

// ───────────────────────── 工具条 ─────────────────────────

@Composable
internal fun Toolbar(
    desktop: RemoteDesktop,
    state: RemoteState,
    chrome: RemoteChrome,
    fontFamily: FontFamily,
    live: LiveStats?,
    auto: Boolean,
    zoom: ZoomMode,
    pointerMode: PointerMode,
    scrollSpeed: Float,
    onBack: () -> Unit,
    onKeyboard: () -> Unit,
    onPointerMode: () -> Unit,
    onScrollSpeed: () -> Unit,
    onQuality: () -> Unit,
    onZoom: () -> Unit,
    onClipboard: () -> Unit,
    onMore: () -> Unit,
    onDisconnect: () -> Unit,
    onCollapse: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(scheme.surface.copy(alpha = 0.95f))) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Action(tx(R.string.remote_back), description = tx(R.string.remote_a11y_back), onClick = onBack)
            val (dot, label) = when (state) {
                is RemoteState.Connected -> chrome.ok to "${state.width}×${state.height} · ${state.detail}"
                is RemoteState.Connecting -> chrome.busy to state.step
                is RemoteState.Disconnected -> chrome.error to state.reason
                RemoteState.Closed -> chrome.error to tx(R.string.remote_state_closed)
            }
            Box(Modifier.padding(start = 2.dp, end = 6.dp).size(8.dp).clip(CircleShape).background(dot))
            Column(Modifier.weight(1f)) {
                Text(
                    desktop.displayName, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val line = buildString {
                    append(label)
                    live?.let { st ->
                        st.rttMs?.let { append(" · RTT $it ms") }
                        append(fmt(" · %.0f fps", st.fps))
                    }
                }
                Text(
                    line, style = MaterialTheme.typography.bodySmall.copy(fontFamily = fontFamily),
                    color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Action(tx(R.string.remote_hide_toolbar), onClick = onCollapse)
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Action(tx(R.string.remote_keyboard), onClick = onKeyboard)
            Action(tx(R.string.remote_toolbar_pointer, pointerMode.label), onClick = onPointerMode)
            Action(tx(R.string.remote_toolbar_scroll, ScrollSpeed.label(scrollSpeed)), onClick = onScrollSpeed)
            Action(tx(if (auto) R.string.remote_toolbar_quality_auto else R.string.remote_quality_label, desktop.quality.label), emphasized = auto, onClick = onQuality)
            Action(tx(R.string.remote_zoom_label, zoom.label), onClick = onZoom)
            Action(tx(R.string.remote_clipboard), onClick = onClipboard)
            Action(tx(R.string.remote_more), onClick = onMore)
            Action(tx(R.string.remote_disconnect), onClick = onDisconnect)
        }
    }
}

// ───────────────────────── 连接进度 / 失败 / 提示条 ─────────────────────────

@Composable
internal fun ProgressCard(name: String, s: RemoteState.Connecting, chrome: RemoteChrome, onCancel: () -> Unit, modifier: Modifier) {
    val p = s.progress
    var now by remember { mutableLongStateOf(nowMs()) }
    LaunchedEffect(p.current) {
        while (true) {
            now = nowMs()
            delay(100)
        }
    }
    StatusCard(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.widthIn(min = 240.dp, max = 360.dp)) {
            Text(tx(R.string.remote_connecting_title, name), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            for (phase in ConnectPhase.entries) {
                val done = p.durations[phase]
                val current = p.current == phase
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                        when {
                            done != null -> Text("✓", color = chrome.ok, style = MaterialTheme.typography.bodyMedium)
                            current -> CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = chrome.busy)
                            else -> Box(Modifier.size(7.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)))
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        phase.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                        color = if (done != null || current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val ms = done ?: if (current && p.currentStartedAt > 0) now - p.currentStartedAt else null
                    if (ms != null) {
                        Text(
                            "$ms ms", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Text(
                s.step + if (p.note.isNotEmpty()) " · ${p.note}" else "",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { Action(tx(R.string.remote_cancel), onClick = onCancel) }
        }
    }
}

@Composable
internal fun FailureCard(
    f: Failure,
    chrome: RemoteChrome,
    onRetry: () -> Unit,
    onEdit: (() -> Unit)?,
    /** 「RDP 组件不可用」时去设置（远控 › 高级）的入口；连接流程本身从不打开导入框。 */
    onOpenRdpSettings: (() -> Unit)?,
    onClose: () -> Unit,
    art: @Composable () -> Unit = {},
    /** 是哪条连接（协议 + 名字）：「复制报错」会带上。 */
    where: String,
    modifier: Modifier,
) {
    val context = LocalContext.current
    StatusCard(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.widthIn(min = 240.dp, max = 380.dp)) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { art() }
            // 报错原文可以长按选中；右下还有一个「复制报错」一次拿全（原因 + 是哪条连接 + 版本环境）
            Selectable {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(f.kind.title, color = chrome.error, style = MaterialTheme.typography.bodyLarge)
                    Text(f.reason, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium)
                    Text(tx(R.string.remote_next_step, f.kind.nextStep), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                if (onOpenRdpSettings != null) Action(tx(R.string.remote_import_rdp_component), emphasized = true, onClick = onOpenRdpSettings)
                if (f.kind != FailureKind.MissingComponent && f.kind != FailureKind.OutdatedComponent) Action(tx(R.string.remote_retry), emphasized = true, onClick = onRetry)
                if (onEdit != null) Action(tx(R.string.remote_edit_connection), onClick = onEdit)
                Action(tx(R.string.remote_close_session), onClick = onClose)
                Action(tx(R.string.remote_copy_error)) {
                    context.copyText("error", ClipText.errorReport(f.kind.title, f.reason, where), tx(R.string.remote_copied))
                }
            }
        }
    }
}

@Composable
internal fun BannerBar(b: Banner, chrome: RemoteChrome, onReconnect: () -> Unit, onDismiss: () -> Unit, modifier: Modifier) {
    var now by remember { mutableLongStateOf(nowMs()) }
    LaunchedEffect(b) {
        while (b is Banner.Reconnecting) {
            now = nowMs()
            delay(250)
        }
    }
    val (color, text) = when (b) {
        is Banner.Reconnecting -> {
            val left = ((b.atMs - now) / 1000.0).coerceAtLeast(0.0)
            chrome.busy to if (left > 0.05) tx(R.string.remote_banner_retry_in, b.reason, kotlin.math.ceil(left).toInt(), b.attempt) else tx(R.string.remote_banner_retrying, b.reason, b.attempt)
        }
        is Banner.GaveUp -> chrome.error to tx(R.string.remote_banner_gave_up, b.reason)
        Banner.Restored -> chrome.ok to tx(R.string.remote_banner_restored)
        is Banner.Info -> chrome.busy to b.text
    }
    Surface(
        modifier.padding(horizontal = 12.dp).widthIn(max = 560.dp),
        shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
    ) {
        Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(8.dp))
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 2)
            if (b is Banner.Reconnecting || b is Banner.GaveUp) Action(tx(R.string.remote_reconnect_now), emphasized = true, onClick = onReconnect)
            if (b !is Banner.Reconnecting) Action("×", description = tx(R.string.remote_a11y_dismiss), onClick = onDismiss)
        }
    }
}

// ───────────────────────── 统计浮层 ─────────────────────────

@Composable
internal fun StatsOverlay(live: LiveStats?, desktop: RemoteDesktop, fontFamily: FontFamily, modifier: Modifier) {
    val text = statsText(live, desktop)
    Text(
        text,
        modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xB0000000)).padding(horizontal = 8.dp, vertical = 6.dp),
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = fontFamily),
        color = Color(0xFFE6EDF3),
    )
}

/** 统计浮层上的那几行字（「更多 › 复制统计」复制的也是它）。 */
internal fun statsText(live: LiveStats?, desktop: RemoteDesktop): String =
    if (live == null) tx(R.string.remote_stats_waiting) else buildString {
        append(tx(R.string.remote_stats_line1, live.fps, live.updatesPerSecond))
        append("\nRTT ").append(live.rttMs?.let { "$it ms" + if (desktop.protocolLabel == "RDP") "≈" else "" } ?: "—")
        append(" · ").append(live.kilobytesPerSecond?.let { if (it >= 1024) fmt("%.1f MB/s", it / 1024) else fmt("%.0f KB/s", it) } ?: "— KB/s")
        append("\n").append(tx(R.string.remote_stats_decode)).append(" ").append(live.decodeMs?.let { fmt("%.1f ms", it) } ?: "—")
        append(" · ").append(tx(R.string.remote_stats_drop)).append(" ").append(live.dropRate?.let { fmt("%.1f%%", it * 100) } ?: "—")
        append("\n").append(tx(R.string.remote_stats_input)).append(" ").append(live.inputLatencyMs?.let { "$it ms" } ?: "—")
        append("\n").append(tx(R.string.remote_stats_quality)).append(" ").append(if (live.auto) tx(R.string.remote_stats_auto) else "").append(live.quality.label)
        append(" · ").append(tx(R.string.remote_stats_link)).append(" ").append(
            when (live.verdict) {
                AdaptivePolicy.Verdict.Good -> tx(R.string.remote_link_good)
                AdaptivePolicy.Verdict.Neutral -> tx(R.string.remote_link_fair)
                AdaptivePolicy.Verdict.Bad -> tx(R.string.remote_link_bad)
            },
        )
    }

// ───────────────────────── 软键盘上方的实体键行 ─────────────────────────

private sealed interface ExtraKey {
    val label: String
    /** 读屏念的名字（箭头等符号键）；0 = 念 [label]。 */
    val spokenRes: Int get() = 0
    data class Tap(override val label: String, val keysym: Int, override val spokenRes: Int = 0) : ExtraKey
    data class Sticky(override val label: String, val keysym: Int) : ExtraKey
    data class Chord(override val label: String, val keysyms: IntArray) : ExtraKey
}

private val ROW1: List<ExtraKey> = listOf(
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
    ExtraKey.Tap("Ins", Keysym.INSERT),
)

private val ROW2: List<ExtraKey> = (1..12).map { ExtraKey.Tap("F$it", Keysym.f(it)) } + listOf(
    ExtraKey.Chord("Ctrl+Alt+Del", intArrayOf(Keysym.CONTROL_L, Keysym.ALT_L, Keysym.DELETE)),
    ExtraKey.Tap("PrtSc", Keysym.PRINT),
    ExtraKey.Tap("Menu", Keysym.MENU),
)

@Composable
internal fun ExtraKeyRows(canvas: RemoteCanvasView?, fontFamily: FontFamily, mac: Boolean, onSticky: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(scheme.surface.copy(alpha = 0.96f)).padding(vertical = 2.dp)) {
        for (row in listOf(ROW1, ROW2)) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (k in row) {
                    val active = k is ExtraKey.Sticky && canvas?.sticky?.active?.contains(k.keysym) == true
                    Box(
                        Modifier.height(34.dp).widthIn(min = 42.dp).clip(RoundedCornerShape(8.dp))
                            .background(if (active) scheme.primary else scheme.surfaceVariant)
                            .clickable(role = Role.Button) {
                                when (k) {
                                    is ExtraKey.Tap -> canvas?.tapKey(k.keysym)
                                    is ExtraKey.Sticky -> canvas?.sticky?.toggle(k.keysym)
                                    is ExtraKey.Chord -> canvas?.chord(*k.keysyms)
                                }
                                onSticky()
                            }
                            .semantics {
                                if (k.spokenRes != 0) contentDescription = tx(k.spokenRes)
                                if (k is ExtraKey.Sticky) stateDescription = tx(if (active) R.string.remote_a11y_sticky_on else R.string.remote_a11y_sticky_off)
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
    }
}

/** Mac 上 Alt 发出去是 Option、Win 是 Command（映射在 `RfbClient.appleKeysym`，ARD 真机验收）。 */
internal fun macLabel(label: String): String = when (label) {
    "Alt" -> "Option"
    "Win" -> "⌘"
    else -> label
}

// ───────────────────────── 对话框 ─────────────────────────

internal fun qualityHint(d: RemoteDesktop, q: RemoteQuality): String = if (d.remoteIsMac) {
    // macOS 屏幕共享不支持 Tight，实测只回 ZRLE：高 / 中与 4K（无损）一样，低是 16 位色 ZRLE
    when (q) {
        RemoteQuality.Ultra -> tx(R.string.remote_hint_mac_ultra)
        RemoteQuality.Low -> tx(R.string.remote_hint_mac_low2)
        else -> tx(R.string.remote_hint_mac_same)
    }
} else when (d.protocolLabel to q) {
    "VNC" to RemoteQuality.Ultra -> tx(R.string.remote_hint_vnc_ultra)
    "VNC" to RemoteQuality.High -> tx(R.string.remote_hint_vnc_high2)
    "VNC" to RemoteQuality.Medium -> tx(R.string.remote_hint_vnc_medium2)
    "VNC" to RemoteQuality.Low -> tx(R.string.remote_hint_vnc_low2)
    "RDP" to RemoteQuality.Low -> tx(R.string.remote_hint_rdp_low2)
    "RDP" to RemoteQuality.Medium -> tx(R.string.remote_hint_rdp_medium)
    "RDP" to RemoteQuality.High -> tx(R.string.remote_hint_rdp_high2)
    "RDP" to RemoteQuality.Ultra -> tx(R.string.remote_hint_rdp_ultra)
    else -> ""
}

@Composable
internal fun QualityDialog(
    desktop: RemoteDesktop,
    auto: Boolean,
    fpsCap: Int,
    onAuto: (Boolean) -> Unit,
    onPick: (RemoteQuality) -> Unit,
    onFpsCap: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tx(R.string.remote_quality)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tx(R.string.remote_quality_auto), color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            tx(R.string.remote_quality_auto_detail, desktop.autoTiers.first().label, desktop.autoTiers.last().label),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(auto, onAuto)
                }
                Spacer(Modifier.height(6.dp))
                for (q in desktop.qualityChoices) {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onPick(q) }.padding(vertical = 8.dp),
                    ) {
                        Text(
                            (if (q == desktop.quality) "● " else "○ ") + q.label,
                            color = if (q == desktop.quality) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            fontWeight = if (q == desktop.quality) FontWeight.Medium else FontWeight.Normal,
                        )
                        Text(qualityHint(desktop, q), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (desktop.protocolLabel == "RDP") {
                    Text(
                        tx(R.string.remote_quality_rdp_warning),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    )
                } else {
                    Text(tx(R.string.remote_quality_vnc_live), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(8.dp))
                Text(tx(R.string.remote_fps_cap), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row {
                    for (f in listOf(30, 60)) {
                        Action((if (f == fpsCap) "● " else "○ ") + "$f fps", emphasized = f == fpsCap) { onFpsCap(f) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(tx(R.string.remote_close)) } },
    )
}

@Composable
internal fun MoreDialog(
    statsOn: Boolean,
    landscape: Boolean,
    keyProfile: KeyProfile?,
    keyProfileOn: Boolean,
    monitors: Int,
    canOpenFiles: Boolean,
    onCtrlAltDel: () -> Unit,
    onWin: () -> Unit,
    onStats: (Boolean) -> Unit,
    onLandscape: (Boolean) -> Unit,
    onExtraKeys: () -> Unit,
    onKeyProfileToggle: (Boolean) -> Unit,
    onEditKeys: () -> Unit,
    onMonitor: () -> Unit,
    onFiles: () -> Unit,
    onRefresh: () -> Unit,
    /** 把当前的连接信息 + 统计数值复制出去（报问题时用）；没连上时为 null。 */
    onCopyStats: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tx(R.string.remote_more_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    Action(tx(R.string.remote_send_cad), emphasized = true, onClick = onCtrlAltDel)
                    Action("Win / ⌘", onClick = onWin)
                    Action(tx(R.string.remote_extra_key_row), onClick = onExtraKeys)
                }
                ToggleRow(tx(R.string.remote_stats_overlay), tx(R.string.remote_stats_overlay_detail), statsOn, onStats)
                // 浮层不拦触摸（要把手势留给远端桌面），没法长按选中：开着的时候在这里一键复制
                if (statsOn && onCopyStats != null) Action(tx(R.string.remote_copy_stats), onClick = onCopyStats)
                ToggleRow(tx(R.string.remote_immersive), tx(R.string.remote_immersive_detail), landscape, onLandscape)
                ToggleRow(
                    tx(R.string.remote_keymap),
                    keyProfile?.let { tx(R.string.remote_keymap_detail, it.name, it.keys.size) } ?: tx(R.string.remote_keymap_detail_empty),
                    keyProfileOn, onKeyProfileToggle,
                )
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    Action(tx(R.string.remote_keymap_edit), onClick = onEditKeys)
                    Action(if (monitors > 1) tx(R.string.remote_monitors_n, monitors) else tx(R.string.remote_monitor), onClick = onMonitor)
                    if (canOpenFiles) Action(tx(R.string.remote_transfer_files), onClick = onFiles)
                    Action(tx(R.string.remote_refresh), onClick = onRefresh)
                }
                Text(
                    tx(R.string.remote_gesture_help),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(tx(R.string.remote_close)) } },
    )
}

@Composable
private fun ToggleRow(title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onChange(!on) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, onChange)
    }
}

@Composable
internal fun AddVirtualKeyDialog(onAdd: (VirtualKey) -> Unit, onDismiss: () -> Unit) {
    var label by remember { mutableStateOf("") }
    var keys by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(VirtualKey.Mode.Hold) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tx(R.string.remote_add_key)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(label, { label = it }, label = { Text(tx(R.string.remote_add_key_label)) }, singleLine = true)
                OutlinedTextField(keys, { keys = it }, label = { Text(tx(R.string.remote_add_key_keys)) }, singleLine = true)
                Row {
                    for (m in VirtualKey.Mode.entries) {
                        val name = when (m) {
                            VirtualKey.Mode.Hold -> tx(R.string.remote_key_mode_hold)
                            VirtualKey.Mode.Tap -> tx(R.string.remote_key_mode_tap)
                            VirtualKey.Mode.Toggle -> tx(R.string.remote_key_mode_toggle)
                        }
                        Action((if (m == mode) "● " else "○ ") + name, emphasized = m == mode) { mode = m }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton({
                runCatching { keys.split('+').filter { it.isNotBlank() }.map { KeyProfileCodec.parseKey(it.trim()) } }
                    .onSuccess { syms ->
                        if (syms.isEmpty()) error = tx(R.string.remote_add_key_empty) else onAdd(VirtualKey(label.ifBlank { keys }, 0.5f, 0.5f, 56, syms, mode))
                    }
                    .onFailure { error = it.message }
            }) { Text(tx(R.string.remote_add)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(tx(R.string.remote_cancel)) } },
    )
}

@Composable
internal fun ClipboardDialog(
    remoteText: String?,
    /** false = macOS 屏幕共享：不同步、不显示「发送本机剪贴板」，只能逐字键入。 */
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
                    tx(R.string.remote_clipboard_sync_detail),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(tx(R.string.remote_last_copied_on_the_remote_side), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                    Box(Modifier.fillMaxWidth().height(96.dp).verticalScroll(rememberScrollState()).padding(8.dp)) {
                        Selectable {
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

/**
 * 长按可以选中这块文字，浮层只有 复制 / 全选——不出现系统的「智能文本操作」（把日期、网址、电话交给别的应用）。
 * 和 `:feature:files` 的 `Selectable` 是同一个口径；这个模块不依赖它，所以这里自己带一份。
 */
@Composable
internal fun Selectable(content: @Composable () -> Unit) {
    SelectionContainer(
        Modifier.filterTextContextMenuComponents { it.key == TextContextMenuKeys.CopyKey || it.key == TextContextMenuKeys.SelectAllKey },
        content = content,
    )
}

@Composable
internal fun StatusCard(modifier: Modifier, content: @Composable () -> Unit) {
    Surface(modifier.padding(24.dp), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
        Box(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) { content() }
    }
}

@Composable
internal fun Action(text: String, emphasized: Boolean = false, description: String? = null, onClick: () -> Unit) {
    Text(
        text,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(role = Role.Button, onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically)
            .padding(horizontal = 8.dp, vertical = 9.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
        maxLines = 1,
    )
}
