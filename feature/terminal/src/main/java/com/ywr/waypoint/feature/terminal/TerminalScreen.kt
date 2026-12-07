package com.ywr.waypoint.feature.terminal

import com.ywr.waypoint.core.base.tx
import android.content.ClipData
import android.content.ClipboardManager
import android.view.KeyEvent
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ywr.waypoint.core.session.SessionState

/** 状态条里的颜色语义，由 App 主题提供（深浅两套）。 */
data class TerminalChromeColors(
    val ok: Color,
    val busy: Color,
    val error: Color,
)

/**
 * 一个会话的完整界面：顶部状态条（连接状态、延迟、复制/粘贴/重连）+ 终端 + 底部快捷键条。
 */
@Composable
fun TerminalScreen(
    controller: TerminalController,
    input: TerminalInput,
    viewState: TerminalViewState,
    palette: TerminalPalette,
    chrome: TerminalChromeColors,
    fontFamily: FontFamily,
    fontSizeSp: Float,
    onFontSize: (Float) -> Unit,
    onBack: () -> Unit,
    onCloseSession: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    val state by controller.session.state.collectAsState()
    val rtt by controller.session.latencyMs.collectAsState()
    val echo = controller.latency.lastDrawnMs

    DisposableEffect(controller, clipboard) {
        controller.clipboardSink = { text -> clipboard?.setPrimaryClip(ClipData.newPlainText("terminal", text)) }
        controller.pasteRequest = {
            clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.let(input::paste)
        }
        onDispose {
            controller.clipboardSink = null
            controller.pasteRequest = null
        }
    }

    fun pasteFromClipboard() {
        clipboard?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.takeIf { it.isNotEmpty() }?.let(input::paste)
    }

    Column(modifier.fillMaxSize().background(Color(palette.background))) {
        // ── 状态条 ──
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChromeButton("‹", onClick = onBack)
            val (dot, label) = when (val s = state) {
                SessionState.Connected -> chrome.ok to tx(R.string.term_state_connected)
                is SessionState.Connecting -> chrome.busy to s.step
                is SessionState.Disconnected -> chrome.error to (s.reason ?: tx(R.string.term_state_ended))
                SessionState.Idle -> chrome.busy to tx(R.string.term_state_preparing)
                SessionState.Closed -> chrome.error to tx(R.string.term_state_closed)
            }
            Box(Modifier.padding(start = 2.dp, end = 6.dp).size(8.dp).clip(CircleShape).background(dot))
            Column(Modifier.weight(1f)) {
                Text(
                    controller.title?.takeIf { it.isNotBlank() } ?: controller.session.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val latencyText = buildString {
                    append(label)
                    if (state == SessionState.Connected) {
                        rtt?.let { append(" · RTT $it ms") }
                        echo?.let { append(tx(R.string.term_stat_echo, it)) }
                    }
                }
                Text(
                    latencyText,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = fontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (viewState.selection != null) {
                ChromeButton(tx(R.string.term_copy)) {
                    viewState.selectedText(controller)?.let { clipboard?.setPrimaryClip(ClipData.newPlainText("terminal", it)) }
                    viewState.selection = null
                }
            }
            if (state is SessionState.Disconnected) {
                ChromeButton(tx(R.string.term_reconnect), emphasized = true) { controller.reconnect() }
            }
            ChromeButton("A−") { onFontSize((fontSizeSp - 1f).coerceAtLeast(MIN_FONT_SP)) }
            ChromeButton("A+") { onFontSize((fontSizeSp + 1f).coerceAtMost(MAX_FONT_SP)) }
            ChromeButton(tx(R.string.term_close), onClick = onCloseSession)
        }

        TerminalView(
            controller = controller,
            input = input,
            palette = palette,
            fontFamily = fontFamily,
            fontSize = fontSizeSp.sp,
            state = viewState,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 2.dp),
            onBack = onBack,
        )

        KeyBar(input, fontFamily, onPaste = ::pasteFromClipboard, onKeyboard = viewState::showKeyboard)
    }
}

@Composable
private fun ChromeButton(text: String, emphasized: Boolean = false, onClick: () -> Unit) {
    Text(
        text,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
    )
}

private sealed interface BarKey {
    val label: String
    data class Code(override val label: String, val keyCode: Int) : BarKey
    data class Chars(override val label: String, val text: String) : BarKey
    data object Ctrl : BarKey { override val label = "Ctrl" }
    data object Alt : BarKey { override val label = "Alt" }
    data object Paste : BarKey { override val label get() = tx(R.string.term_paste) }
    data object Keyboard : BarKey { override val label = "⌨" }
}

private val BAR_KEYS: List<BarKey> = listOf(
    BarKey.Code("Esc", KeyEvent.KEYCODE_ESCAPE),
    BarKey.Code("Tab", KeyEvent.KEYCODE_TAB),
    BarKey.Ctrl,
    BarKey.Alt,
    BarKey.Code("←", KeyEvent.KEYCODE_DPAD_LEFT),
    BarKey.Code("↑", KeyEvent.KEYCODE_DPAD_UP),
    BarKey.Code("↓", KeyEvent.KEYCODE_DPAD_DOWN),
    BarKey.Code("→", KeyEvent.KEYCODE_DPAD_RIGHT),
    BarKey.Code("Home", KeyEvent.KEYCODE_MOVE_HOME),
    BarKey.Code("End", KeyEvent.KEYCODE_MOVE_END),
    BarKey.Code("PgUp", KeyEvent.KEYCODE_PAGE_UP),
    BarKey.Code("PgDn", KeyEvent.KEYCODE_PAGE_DOWN),
    BarKey.Chars("|", "|"),
    BarKey.Chars("-", "-"),
    BarKey.Chars("/", "/"),
    BarKey.Chars("~", "~"),
    BarKey.Paste,
    BarKey.Keyboard,
)

/** 软键盘上方的快捷键条；Ctrl/Alt 是粘滞键（按一下作用于下一个输入）。 */
@Composable
private fun KeyBar(input: TerminalInput, fontFamily: FontFamily, onPaste: () -> Unit, onKeyboard: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (key in BAR_KEYS) {
            val active = (key == BarKey.Ctrl && input.ctrlSticky) || (key == BarKey.Alt && input.altSticky)
            Box(
                Modifier
                    .height(36.dp)
                    .widthIn(min = 40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
                    .clickable {
                        when (key) {
                            is BarKey.Code -> input.sendKey(key.keyCode)
                            is BarKey.Chars -> input.commitText(key.text)
                            BarKey.Ctrl -> input.ctrlSticky = !input.ctrlSticky
                            BarKey.Alt -> input.altSticky = !input.altSticky
                            BarKey.Paste -> onPaste()
                            BarKey.Keyboard -> onKeyboard()
                        }
                    }
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    key.label,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = fontFamily),
                    color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        Spacer(Modifier.size(4.dp))
    }
}

const val MIN_FONT_SP = 8f
const val MAX_FONT_SP = 28f
