package com.ywr.farport.feature.terminal

/** 终端页用哪一套键盘。 */
enum class TerminalKeyboard {
    /** 应用内自绘的终端键盘面板（默认）。 */
    Panel,

    /** 原来的「快捷键栏 + 系统键盘」。 */
    System;

    val other: TerminalKeyboard get() = if (this == Panel) System else Panel
}

/** 终端底下现在放什么。 */
enum class Dock { Panel, KeyBar, None }

/**
 * 面板与系统键盘互斥的规则（纯函数）：
 *
 * - 面板模式：终端不建输入连接，系统键盘弹不出来；底下放面板。
 * - 面板模式下系统键盘还是冒出来了（会话里别的输入框要打字，比如文件抽屉的搜索）：面板收起来，把地方让给它——
 *   两块键盘摞在一起终端就没了。那个输入框收起键盘后面板回来。
 * - 系统键盘模式：底下是快捷键栏，点终端弹系统键盘，和以前一样；快捷键栏上的 ⌨ 切回面板。
 */
object KeyboardDock {
    fun dock(mode: TerminalKeyboard, imeVisible: Boolean): Dock = when {
        mode == TerminalKeyboard.System -> Dock.KeyBar
        imeVisible -> Dock.None
        else -> Dock.Panel
    }

    /** 终端收不收系统输入法（建不建输入连接、点按弹不弹键盘）。 */
    fun softKeyboard(mode: TerminalKeyboard): Boolean = mode == TerminalKeyboard.System

    /**
     * 系统键盘模式下的快捷键栏必须有回面板的 ⌨：用户自定义的键栏里没有的话，在最后一排末尾补一个。
     */
    fun withKeyboardKey(rows: List<List<BarKey>>): List<List<BarKey>> {
        if (rows.any { row -> row.any { it.action == KeyAction.Keyboard } }) return rows
        if (rows.isEmpty()) return listOf(listOf(BarKey(KeyAction.Keyboard)))
        return rows.dropLast(1) + listOf(rows.last() + BarKey(KeyAction.Keyboard))
    }

    /**
     * Paste 键能不能用：剪贴板里有东西才行。只看「有没有」和类型数，不读内容——
     * 读内容会让系统弹「已从剪贴板粘贴」的提示，画一个键不该有这种副作用。
     */
    fun pasteEnabled(hasClip: Boolean, mimeTypes: Int): Boolean = hasClip && mimeTypes > 0
}
