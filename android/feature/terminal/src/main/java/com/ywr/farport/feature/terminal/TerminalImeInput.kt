package com.ywr.farport.feature.terminal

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
import com.ywr.farport.core.session.ImeKeySink
import com.ywr.farport.core.session.KeyIme
import com.ywr.farport.core.session.KeyImeConnection
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 让终端这个 Compose 节点在获得焦点时成为 IME 的输入目标。
 * 用 Compose 的平台文本输入 API 自建 [InputConnection]，而不是借用 TextField——终端要的是
 * 「逐键发送」语义，不是编辑一段文本。
 *
 * 会话标签之间切换时，App 不重建终端界面，只是给同一个节点换一个 [TerminalInput]。输入连接却是获得焦点那一刻建的，
 * 焦点一直在，连接就一直指着上一个会话：切到 A 之后打的字、语音转的字还写进 B。所以换会话时把输入连接重建一次，
 * 旧连接上再来的东西一律丢掉（见 [ImeRoute]）。
 */
internal fun Modifier.terminalTextInput(input: TerminalInput): Modifier = this then TerminalInputElement(input)

private data class TerminalInputElement(val input: TerminalInput) : ModifierNodeElement<TerminalInputNode>() {
    override fun create() = TerminalInputNode(input)
    override fun update(node: TerminalInputNode) = node.rebind(input)
    override fun InspectorInfo.inspectableProperties() {
        name = "terminalTextInput"
    }
}

private class TerminalInputNode(input: TerminalInput) :
    Modifier.Node(), FocusEventModifierNode, PlatformTextInputModifierNode {

    private val route = ImeRoute(input)
    private var session: Job? = null

    override fun onFocusEvent(focusState: FocusState) {
        if (focusState.isFocused) {
            if (session == null) start()
        } else {
            stop()
        }
    }

    /** 节点换了会话：输入法正连着的话，按新会话重建连接（输入法会收到 restartInput，组字状态也一并清掉）。 */
    fun rebind(next: TerminalInput) {
        if (!route.retarget(next) || session == null || !isAttached) return
        stop()
        start()
    }

    private fun start() {
        val target = route.lease()
        session = coroutineScope.launch {
            establishTextInputSession {
                startInputMethod(TerminalImeRequest(view, target))
            }
        }
    }

    private fun stop() {
        session?.cancel()
        session = null
    }

    override fun onDetach() = stop()
}

/**
 * 输入法连接该写给哪个会话。连接建立时领一份 [lease]，之后只经它找会话：
 * 节点换了会话（[retarget]）以后，旧连接领到的那份作废、返回 null，上面再来的字不会写进任何会话。
 */
internal class ImeRoute<T : Any>(initial: T) {
    var target: T = initial
        private set
    private var generation = 0

    /** 换成 [next]；真换了返回 true（调用方要重建输入连接）。同一个会话重组时传进来的还是它，不算。 */
    fun retarget(next: T): Boolean {
        if (next === target) return false
        target = next
        generation++
        return true
    }

    /** 给新建的连接用：只在没换过会话时返回建立那一刻的会话。 */
    fun lease(): () -> T? {
        val leased = target
        val at = generation
        return { leased.takeIf { at == generation } }
    }
}

private class TerminalImeRequest(private val view: View, private val target: () -> TerminalInput?) : PlatformTextInputMethodRequest {
    override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
        KeyIme.configure(outAttributes)
        return KeyImeConnection(view, TerminalImeSink(target))
    }
}

/**
 * 终端这一侧的 [ImeKeySink]：IME 逻辑（组字、退格、动作键）与远程桌面共用 [KeyImeConnection]（:core:session）。
 * 输入法发来的按键直接走终端按键编码，不再绕一圈 View 分发。[target] 返回 null = 这条连接已经过期（换了会话），
 * 来的东西吃掉不发。
 */
internal class TerminalImeSink(private val target: () -> TerminalInput?) : ImeKeySink {
    override fun commitText(text: CharSequence) {
        target()?.commitText(text)
    }

    override fun sendKey(keyCode: Int) {
        target()?.sendKey(keyCode)
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val input = target() ?: return true
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> input.onKeyDown(event)
            KeyEvent.ACTION_UP -> true
            else -> false
        }
    }

    override fun onEditorAction() {
        target()?.commitText("\r")
    }
}
