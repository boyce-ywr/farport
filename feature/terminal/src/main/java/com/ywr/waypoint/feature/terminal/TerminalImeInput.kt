package com.ywr.waypoint.feature.terminal

import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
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
        outAttributes.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttributes.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_ACTION_NONE
        outAttributes.initialSelStart = 0
        outAttributes.initialSelEnd = 0
        return TerminalInputConnection(view, input)
    }
}

/**
 * - `commitText` / `finishComposingText`：把编辑区内容整段发出去后清空（拼音等组合输入在上屏时才发送）
 * - `deleteSurroundingText`：编辑区已空，就发 Backspace
 * - `sendKeyEvent`：IME 发来的按键（回车、退格、方向）直接走终端按键编码，不再绕一圈 View 分发
 */
private class TerminalInputConnection(view: View, private val input: TerminalInput) : BaseInputConnection(view, true) {

    private fun flush() {
        val e = editable ?: return
        if (e.isNotEmpty() && getComposingSpanStart(e) == -1) {
            input.commitText(e.toString())
            e.clear()
        }
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        super.commitText(text, newCursorPosition)
        flush()
        return true
    }

    override fun finishComposingText(): Boolean {
        super.finishComposingText()
        flush()
        return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        val e = editable
        if (e == null || e.isEmpty()) {
            repeat(beforeLength.coerceAtMost(64)) { input.sendKey(KeyEvent.KEYCODE_DEL) }
            repeat(afterLength.coerceAtMost(64)) { input.sendKey(KeyEvent.KEYCODE_FORWARD_DEL) }
            return true
        }
        return super.deleteSurroundingText(beforeLength, afterLength)
    }

    override fun sendKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (input.onKeyDown(event)) return true
        } else if (event.action == KeyEvent.ACTION_MULTIPLE && event.keyCode == KeyEvent.KEYCODE_UNKNOWN) {
            event.characters?.let { input.commitText(it) }
            return true
        } else if (event.action == KeyEvent.ACTION_UP) {
            return true
        }
        return super.sendKeyEvent(event)
    }

    override fun performEditorAction(editorAction: Int): Boolean {
        input.commitText("\r")
        return true
    }
}
