package com.ywr.farport.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import com.ywr.farport.R
import com.ywr.farport.core.base.tx
import com.ywr.farport.core.session.SessionState
import com.ywr.farport.feature.remote.RemoteState
import com.ywr.farport.session.ActiveSession
import com.ywr.farport.ui.theme.WpTheme

// 会话标签条本身在 ui/tabs/（方案 A，docs/design/tabs/tabs-spec.md）；这里只剩列表页卡片用的状态点。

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
