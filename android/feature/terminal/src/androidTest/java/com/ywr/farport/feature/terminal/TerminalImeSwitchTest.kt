package com.ywr.farport.feature.terminal

import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ywr.farport.core.session.SessionState
import com.ywr.farport.core.session.ShellOutput
import com.ywr.farport.core.session.ShellSession
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/**
 * 两个会话标签共用一块终端（App 切标签时只换 controller / input，不重建 [TerminalView]）：
 * 系统输入法（打字、语音转写）提交的字必须进当前显示的那个会话。
 *
 * 复现的是用户报的问题：先在 sh-dev 上（输入法连接建在它身上），切回 mac-mini 再打字，字进了 sh-dev。
 * 这里直接向 Compose 要当前的输入连接（输入法拿到的也是它），往上提交文字，看落进哪个会话。
 *
 * 跑法同 [TerminalRendererClipTest]（`am instrument`）。
 */
@RunWith(AndroidJUnit4::class)
class TerminalImeSwitchTest {
    @get:Rule val rule = createComposeRule()

    private class Sink(override val displayName: String) : ShellSession {
        private val out = ByteArrayOutputStream()
        override val state = MutableStateFlow<SessionState>(SessionState.Connected)
        override val latencyMs = MutableStateFlow<Int?>(null)
        override fun connect(columns: Int, rows: Int, output: ShellOutput) {}
        @Synchronized override fun write(data: ByteArray, offset: Int, length: Int) { out.write(data, offset, length) }
        override fun resize(columns: Int, rows: Int) {}
        override fun close() {}
        @Synchronized fun take(): String = out.toString(Charsets.UTF_8).also { out.reset() }
    }

    private class Tab(name: String) {
        val session = Sink(name)
        val controller = TerminalController(session)
        val input = TerminalInput(controller)
        val view = TerminalViewState()
    }

    private val palette = TerminalPalette(
        foreground = 0xFFE6E6E6.toInt(),
        background = 0xFF101010.toInt(),
        cursor = 0xFF2A9D8F.toInt(),
        selection = 0xFF335577.toInt(),
        ansi = IntArray(16) { 0xFF808080.toInt() },
    )

    @Test fun switchingTabsMovesImeInputToTheShownSession() {
        lateinit var macMini: Tab
        lateinit var shDev: Tab
        rule.runOnUiThread {
            macMini = Tab("mac-mini")
            shDev = Tab("sh-dev")
        }
        // 用户先开 mac-mini，再开 sh-dev（新开的标签成为当前标签）
        var shown by mutableStateOf(shDev)
        lateinit var host: View
        rule.setContent {
            host = LocalView.current
            val t = shown
            TerminalView(
                controller = t.controller,
                input = t.input,
                palette = palette,
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                state = t.view,
                modifier = Modifier.fillMaxSize(),
                softKeyboard = true,
                keyboard = KeyboardPhase.Open,
            )
        }

        fun commit(text: String): InputConnection {
            val ic = checkNotNull(rule.runOnIdle { host.onCreateInputConnection(EditorInfo()) }) { "终端拿到焦点后应当有输入连接" }
            rule.runOnIdle { ic.commitText(text, 1) }
            return ic
        }

        val onShDev = commit("pwd")
        assertEquals("pwd", shDev.session.take())
        assertEquals("", macMini.session.take())

        // 点回第一个标签：同一个 TerminalView，换了会话
        rule.runOnIdle { shown = macMini }
        commit("看一下当前设备上的")
        assertEquals("看一下当前设备上的", macMini.session.take())
        assertEquals("", shDev.session.take())

        // 输入法手里还攥着切换前那条连接、又往上提交了一次：哪个会话都不该收到
        rule.runOnIdle { onShDev.commitText("迟到的语音结果", 1) }
        assertEquals("", macMini.session.take())
        assertEquals("", shDev.session.take())

        // 再切回去，又是 sh-dev
        rule.runOnIdle { shown = shDev }
        commit("ls")
        assertEquals("ls", shDev.session.take())
        assertEquals("", macMini.session.take())
    }

    @Test fun singleTabKeepsWorkingAcrossRecomposition() {
        lateinit var only: Tab
        rule.runOnUiThread { only = Tab("mac-mini") }
        var fontSp by mutableStateOf(13f)
        lateinit var host: View
        rule.setContent {
            host = LocalView.current
            TerminalView(
                controller = only.controller,
                input = only.input,
                palette = palette,
                fontFamily = FontFamily.Monospace,
                fontSize = fontSp.sp,
                state = only.view,
                modifier = Modifier.fillMaxSize(),
                softKeyboard = true,
                keyboard = KeyboardPhase.Open,
            )
        }
        val ic = checkNotNull(rule.runOnIdle { host.onCreateInputConnection(EditorInfo()) })
        rule.runOnIdle { ic.commitText("a", 1) }
        assertEquals("a", only.session.take())
        // 调字号会重组：同一个会话，连接不重建，手里那条照常能用
        rule.runOnIdle { fontSp = 20f }
        rule.runOnIdle { ic.commitText("b", 1) }
        assertEquals("b", only.session.take())
    }
}
