package com.ywr.waypoint.core.session

import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo

/**
 * 「逐键发送」类界面（终端、远程桌面）共用的输入法逻辑：它们要的不是编辑一段文本，而是把用户敲的东西立即发出去。
 *
 * - 输入类型是「可见密码」+ 无联想：关掉自动纠错 / 联想（否则输入法会改写已经发出去的字），中文输入法仍可组字
 * - `commitText` / `finishComposingText`：编辑区里不在组字中的内容整段发出后清空（拼音组字在上屏时才发）
 * - `deleteSurroundingText`：编辑区已空（字都发走了）就发退格 / 删除键
 * - `sendKeyEvent`：输入法发来的按键（回车、退格、方向）交给 [ImeKeySink.onKeyEvent]
 * - 输入法的「动作键」（有的输入法回车走这里）= [ImeKeySink.onEditorAction]
 */
interface ImeKeySink {
    fun commitText(text: CharSequence)

    /** 发一个按键（[KeyEvent.KEYCODE_DEL] / [KeyEvent.KEYCODE_FORWARD_DEL]）。 */
    fun sendKey(keyCode: Int)

    /** 输入法发来的 KeyEvent；返回 true 表示已处理。 */
    fun onKeyEvent(event: KeyEvent): Boolean

    fun onEditorAction()
}

object KeyIme {
    fun configure(outAttrs: EditorInfo) {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_ACTION_NONE
        outAttrs.initialSelStart = 0
        outAttrs.initialSelEnd = 0
    }
}

class KeyImeConnection(view: View, private val sink: ImeKeySink) : BaseInputConnection(view, true) {

    private fun flush() {
        val e = editable ?: return
        if (e.isNotEmpty() && getComposingSpanStart(e) == -1) {
            sink.commitText(e.toString())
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
            repeat(beforeLength.coerceAtMost(64)) { sink.sendKey(KeyEvent.KEYCODE_DEL) }
            repeat(afterLength.coerceAtMost(64)) { sink.sendKey(KeyEvent.KEYCODE_FORWARD_DEL) }
            return true
        }
        return super.deleteSurroundingText(beforeLength, afterLength)
    }

    override fun sendKeyEvent(event: KeyEvent): Boolean {
        if (sink.onKeyEvent(event)) return true
        return super.sendKeyEvent(event)
    }

    override fun performEditorAction(editorAction: Int): Boolean {
        sink.onEditorAction()
        return true
    }
}
