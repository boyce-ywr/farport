package com.ywr.waypoint.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.ywr.waypoint.core.session.SessionState
import com.ywr.waypoint.session.ActiveSession
import com.ywr.waypoint.ui.theme.WpTheme

/**
 * 会话标签条：所有开着的终端 + 文件管理，一点就切。只有同时开着不止一个会话时才显示（一个会话时不占高度）。
 * [activeSessionId] 为 null 表示当前在文件管理里。
 */
@Composable
fun SessionTabs(
    sessions: List<ActiveSession>,
    filesOpen: Boolean,
    activeSessionId: String?,
    onSession: (ActiveSession) -> Unit,
    onFiles: () -> Unit,
) {
    if (sessions.size + (if (filesOpen) 1 else 0) < 2) return
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().background(scheme.background).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (s in sessions) {
            val state by s.controller.session.state.collectAsState()
            val chrome = WpTheme.extras.chrome
            Chip(
                label = s.controller.session.displayName,
                dot = when (state) {
                    SessionState.Connected -> chrome.ok
                    is SessionState.Connecting, SessionState.Idle -> chrome.busy
                    else -> chrome.error
                },
                active = s.id == activeSessionId,
            ) { onSession(s) }
        }
        if (filesOpen) Chip(label = "文件", dot = WpTheme.extras.chrome.ok, active = activeSessionId == null, onClick = onFiles)
    }
}

@Composable
private fun Chip(label: String, dot: Color, active: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .padding(horizontal = 2.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(if (active) scheme.surfaceVariant else scheme.surface)
            .clickable(onClick = onClick)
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
