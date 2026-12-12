package com.ywr.farport.feature.terminal

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.termux.terminal.TerminalEmulator

/** 打开键盘时要不要先问用哪一种。 */
enum class KeyboardAsk {
    /** 还没选过（出厂、或在设置里重置之后）：下次打开问一次，选择条上的「不再问」默认勾着。 */
    First,

    /** 选的时候去掉了「不再问」：每次打开都问。 */
    Always,

    /** 不再问：打开就是上次用的那一种。 */
    Never,
}

/** 键盘偏好落在哪（App 接到设置上，重启后还在；单测里是内存里的两个变量）。 */
interface KeyboardPrefs {
    /** 上次用的是哪一种（选择条上选的，或 ⌨ 切过去的）。 */
    var kind: TerminalKeyboard
    var ask: KeyboardAsk
}

/** 键盘现在的样子。 */
enum class KeyboardPhase {
    /** 没有键盘：终端占满。进入终端会话时就是这样。 */
    Closed,

    /** 底下是选择条（内置键盘 / 系统键盘 + 不再问）。 */
    Choosing,

    /** 键盘开着（哪一种看 [KeyboardPrefs.kind]）。 */
    Open,
}

/**
 * 终端键盘的开关。全应用一份、不跟着某个会话走：切会话、转屏、开文件抽屉 / 预览再回来，开没开、用的哪种都不变；
 * 离开终端会话（回列表、去编辑主机）时由 App [reset]，再进来又是关着的。
 *
 * 三个入口：
 * - **打开**：点一下终端、或点顶栏的键盘按钮（[toggle]）。第一次（[KeyboardAsk.First]）和「每次都问」时先出选择条，
 *   选了（[pick]）才打开；选过「不再问」就直接打开上次那一种。长按顶栏的键盘按钮随时重选（[rechoose]）。
 * - **关闭**：面板上的「收起」键（[close]）、返回键（[back]）、再点一下终端或顶栏按钮（[toggle]）；
 *   系统键盘被返回键收起来也算（[imeGone]）。
 * - **切换**：面板 / 快捷键栏上的 ⌨（[switchKind]）切到另一种并记住，键盘保持开着。
 */
@Stable
class KeyboardToggle(private val prefs: KeyboardPrefs) {
    var phase by mutableStateOf(KeyboardPhase.Closed)
        private set

    /** 选择条没选就关掉时回到哪：从开着的键盘上长按重选的，取消后键盘还开着。 */
    private var resume = KeyboardPhase.Closed

    /** 这一次打开以来系统键盘弹出来过没有（没弹出来过就谈不上「被收起来了」）。 */
    private var imeSeen = false

    val kind: TerminalKeyboard get() = prefs.kind

    val open: Boolean get() = phase == KeyboardPhase.Open

    /** 选择条上「不再问」一开始勾没勾：只有上次特意去掉过才不勾。 */
    val dontAsk: Boolean get() = prefs.ask != KeyboardAsk.Always

    /** 打开键盘。已经开着 / 正在选：不动。 */
    fun open() {
        if (phase != KeyboardPhase.Closed) return
        if (prefs.ask == KeyboardAsk.Never) show() else rechoose()
    }

    private fun show() {
        imeSeen = false
        phase = KeyboardPhase.Open
    }

    /** 回到没有键盘的状态。 */
    fun close() {
        phase = KeyboardPhase.Closed
    }

    /** 点一下终端 / 顶栏的键盘按钮：关着就打开，开着就收起，正在选就把选择条关掉。 */
    fun toggle() {
        when (phase) {
            KeyboardPhase.Closed -> open()
            KeyboardPhase.Choosing -> cancel()
            KeyboardPhase.Open -> close()
        }
    }

    /** 弹出选择条（长按顶栏的键盘按钮：不管之前选没选过「不再问」）。 */
    fun rechoose() {
        if (phase == KeyboardPhase.Choosing) return
        resume = phase
        phase = KeyboardPhase.Choosing
    }

    /** 选择条上选了一种：记住（连同「不再问」），打开它。 */
    fun pick(kind: TerminalKeyboard, dontAsk: Boolean) {
        if (phase != KeyboardPhase.Choosing) return
        prefs.kind = kind
        prefs.ask = if (dontAsk) KeyboardAsk.Never else KeyboardAsk.Always
        show()
    }

    /** 选择条没选就关掉：回到弹出它之前的样子，偏好不动。 */
    fun cancel() {
        if (phase != KeyboardPhase.Choosing) return
        if (resume == KeyboardPhase.Open) show() else close()
    }

    /** ⌨：切到另一种键盘并记住；键盘保持开着。 */
    fun switchKind() {
        prefs.kind = prefs.kind.other
        imeSeen = false
    }

    /** 返回键。返回 true = 用掉了（收起键盘 / 关掉选择条）；false = 键盘本来就关着，返回键该干嘛干嘛。 */
    fun back(): Boolean {
        when (phase) {
            KeyboardPhase.Closed -> return false
            KeyboardPhase.Choosing -> cancel()
            KeyboardPhase.Open -> close()
        }
        return true
    }

    /** 离开终端会话了：下次进来键盘是关着的。偏好不动。 */
    fun reset() {
        resume = KeyboardPhase.Closed
        close()
    }

    /**
     * 系统键盘现在弹没弹（[visible]）。[wanted] = 这会儿本该是终端的系统键盘在场：键盘开着、用的是系统键盘、
     * 终端没被文件抽屉盖住、窗口有焦点。
     *
     * 返回 true：它这次弹出来过、现在没了——用户用返回键把它收起来了。调用方稍等一下再 [close]
     * （转屏时它会闪一下；等的这一小段里它回来了、或者 [wanted] 变了，就不关）。
     * 抽屉盖着、窗口没焦点时系统键盘是被别人收走的，不算：回来后由界面重新弹。
     */
    fun imeGone(visible: Boolean, wanted: Boolean): Boolean {
        if (!wanted) {
            imeSeen = false
            return false
        }
        if (visible) {
            imeSeen = true
            return false
        }
        return imeSeen
    }
}

/** 在终端内容区点了一下，该做什么。 */
enum class TapAction {
    /** 什么都不做（长按选词后原地抬手的那一下；手指挪开了的那一下）。 */
    None,

    /** 有选区：退出选择态。键盘不动。 */
    ClearSelection,

    /** 开 / 关键盘（或关掉选择条）。不向会话写任何字节。 */
    Keyboard,

    /** 把这一下当鼠标点击发给前台程序（它开了鼠标跟踪）。 */
    Click,
}

object TerminalTap {
    /**
     * 单击的判定，自上而下取第一条成立的：
     *
     * 1. 长按选词后原地抬手、或者手指落下后挪开了（横着划了一下——竖着划是滚动，到不了这里）：不算点按。
     * 2. 有选区：只退出选择态——不会因为这一下把键盘关掉，也不会打开。
     * 3. 键盘开着、前台程序开了鼠标跟踪（tmux 开了 mouse、vim、htop…）：照旧是一次鼠标点击（程序自己要的），键盘不动；
     *    这时候收键盘用「收起」键、返回键或顶栏按钮。
     * 4. 其余：只开 / 关键盘。**键盘关着时点一下永远只是打开键盘**——哪怕程序开了鼠标跟踪，也不发点击。
     */
    fun decide(afterLongPress: Boolean, moved: Boolean, selecting: Boolean, phase: KeyboardPhase, mouseTracking: Boolean): TapAction = when {
        afterLongPress || moved -> TapAction.None
        selecting -> TapAction.ClearSelection
        phase == KeyboardPhase.Open && mouseTracking -> TapAction.Click
        else -> TapAction.Keyboard
    }

    /**
     * 照判定结果做（终端视图在点按回调里调）。只有 [TapAction.Click] 会向会话写字节；[keyboard] 是开 / 关键盘。
     * [col] / [row] 是点到的那一格（[row] < 0 = 点在 scrollback 里，程序看不到那里，不发点击）。
     */
    fun perform(action: TapAction, state: TerminalViewState, controller: TerminalController, col: Int, row: Int, keyboard: () -> Unit) {
        when (action) {
            TapAction.None -> {}
            TapAction.ClearSelection -> state.selection = null
            TapAction.Keyboard -> keyboard()
            TapAction.Click -> if (row >= 0) synchronized(controller.lock) {
                controller.emulator.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, col + 1, row + 1, true)
                controller.emulator.sendMouseEvent(TerminalEmulator.MOUSE_LEFT_BUTTON, col + 1, row + 1, false)
            }
        }
    }
}
