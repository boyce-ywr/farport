package com.ywr.waypoint.feature.terminal

import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputModifierNode
import androidx.compose.ui.platform.establishTextInputSession
import com.ywr.waypoint.core.session.ImeKeySink
import com.ywr.waypoint.core.session.KeyIme
import com.ywr.waypoint.core.session.KeyImeConnection
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 让终端这个 Compose 节点在获得焦点时成为 IME 的输入目标。
 * 用 Compose 的平台文本输入 API 自建 [InputConnection]，而不是借用 TextField——终端要的是
 * 「逐键发送」语义，不是编辑一段文本。
 */
internal fun Modifier.terminalTextInput(input: TerminalInput): Modifier = this then TerminalInputElement(input)

private data class TerminalInputElement(val input: TerminalInput) : ModifierNodeElement<TerminalInputNode>() {
    override fun create() = TerminalInputNode(input)
    override fun update(node: TerminalInputNode) {
        node.input = input
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "terminalTextInput"
    }
}

private class TerminalInputNode(var input: TerminalInput) :
    Modifier.Node(), FocusEventModifierNode, PlatformTextInputModifierNode {

    private var session: Job? = null

    override fun onFocusEvent(focusState: FocusState) {
        if (focusState.isFocused) {
            if (session == null) {
                session = coroutineScope.launch {
                    establishTextInputSession {
                        startInputMethod(TerminalImeRequest(view, input))
                    }
                }
            }
        } else {
            session?.cancel()
            session = null
        }
    }

    override fun onDetach() {
        session?.cancel()
        session = null
    }
}

private class TerminalImeRequest(private val view: View, private val input: TerminalInput) : PlatformTextInputMethodRequest {
    override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
        KeyIme.configure(outAttributes)
        return KeyImeConnection(view, TerminalImeSink(input))
    }
}

/**
 * 终端这一侧的 [ImeKeySink]：IME 逻辑（组字、退格、动作键）与远程桌面共用 [KeyImeConnection]（:core:session）。
 * 输入法发来的按键直接走终端按键编码，不再绕一圈 View 分发。
 */
private class TerminalImeSink(private val input: TerminalInput) : ImeKeySink {
    override fun commitText(text: CharSequence) = input.commitText(text)

    override fun sendKey(keyCode: Int) = input.sendKey(keyCode)

    override fun onKeyEvent(event: KeyEvent): Boolean = when (event.action) {
        KeyEvent.ACTION_DOWN -> input.onKeyDown(event)
        KeyEvent.ACTION_UP -> true
        else -> false
    }

    override fun onEditorAction() = input.commitText("\r")
}
