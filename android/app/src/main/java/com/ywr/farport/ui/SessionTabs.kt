package com.ywr.farport.ui

import com.ywr.farport.core.base.tx
import com.ywr.farport.R
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.ywr.farport.core.session.SessionState
import com.ywr.farport.session.ActiveSession
import com.ywr.farport.feature.remote.RemoteState
import com.ywr.farport.ui.theme.WpTheme

/**
 * 会话标签条：所有开着的会话，一点就切（D17：跨页保留）。只有同时开着不止一个会话时才显示（一个会话时不占高度）。
 *
 * 标签照 [sessions] 画、选中态照 [activeSessionId] 画，页面内容也由同一个 id 取——关掉一个会话后标签条当场少一格，
 * 选中的就是页面上显示的那个；标签多到要横滑时，选中的那格自己滚进可见范围。
 */
@Composable
fun SessionTabs(
    sessions: List<ActiveSession>,
    activeSessionId: String?,
    onSession: (ActiveSession) -> Unit,
) {
    if (sessions.size < 2) return
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().background(scheme.background).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (s in sessions) {
            // 按会话 id 定位：中间关掉一个时，后面的标签不沿用前一格的状态
            key(s.id) {
                val (dot, _) = sessionStatus(s)
                Chip(label = s.displayName, dot = dot, active = s.id == activeSessionId) { onSession(s) }
            }
        }
    }
}

/** 标签：看上去是个小圆角块，可点的范围是整格（≥48dp）；读屏报「选项卡，已选中」。 */
@Composable
private fun Chip(label: String, dot: Color, active: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val bring = remember { BringIntoViewRequester() }
    LaunchedEffect(active) { if (active) bring.bringIntoView() }
    Box(
        Modifier
            .bringIntoViewRequester(bring)
            .defaultMinSize(minWidth = MinTouch, minHeight = MinTouch)
            .selectable(selected = active, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(if (active) scheme.surfaceVariant else scheme.surface)
                .padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(dot)
            Spacer(Modifier.width(6.dp))
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                color = if (active) scheme.primary else scheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/** 会话的状态点颜色 + 一句状态文字（终端与远程桌面统一）。 */
@Composable
fun sessionStatus(s: ActiveSession): Pair<Color, String> {
    val chrome = WpTheme.extras.chrome
    return when (s) {
        is ActiveSession.Terminal -> {
            val state by s.controller.session.state.collectAsState()
            when (val st = state) {
                SessionState.Connected -> chrome.ok to tx(R.string.state_connected)
                is SessionState.Connecting -> chrome.busy to st.step
                SessionState.Idle -> chrome.busy to tx(R.string.state_preparing)
                is SessionState.Disconnected -> chrome.error to (st.reason ?: tx(R.string.state_ended))
                SessionState.Closed -> chrome.error to tx(R.string.state_closed)
            }
        }
        is ActiveSession.Remote -> {
            val state by s.desktop.state.collectAsState()
            when (val st = state) {
                is RemoteState.Connected -> chrome.ok to "${st.width}×${st.height} · ${st.detail}"
                is RemoteState.Connecting -> chrome.busy to st.step
                is RemoteState.Disconnected -> chrome.error to st.reason
                RemoteState.Closed -> chrome.error to tx(R.string.state_closed)
            }
        }
    }
}
