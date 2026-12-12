package com.ywr.farport.feature.terminal

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 终端页用哪一种键盘。 */
enum class TerminalKeyboard {
    /** 内置键盘：应用内自绘的终端键盘面板（出厂）。 */
    Panel,

    /** 系统键盘：快捷键栏 + 系统输入法。 */
    System;

    val other: TerminalKeyboard get() = if (this == Panel) System else Panel
}

/** 终端底下现在放什么。 */
enum class Dock { Panel, KeyBar, Chooser, None }

/**
 * 键盘开着时面板与系统键盘互斥的规则（纯函数）：
 *
 * - 关着：底下什么都没有，终端不建输入连接——点终端不会把系统键盘带出来。
 * - 正在选：底下是选择条。
 * - 内置键盘：底下放面板，终端不建输入连接。系统键盘还是冒出来了（会话里别的输入框要打字，比如文件抽屉的搜索）：
 *   面板收起来，把地方让给它——两块键盘摞在一起终端就没了。那个输入框收起键盘后面板回来。
 * - 系统键盘：底下是快捷键栏，终端建输入连接、弹系统键盘；快捷键栏上的 ⌨ 切到面板。
 */
object KeyboardDock {
    fun dock(phase: KeyboardPhase, kind: TerminalKeyboard, imeVisible: Boolean): Dock = when {
        phase == KeyboardPhase.Closed -> Dock.None
        phase == KeyboardPhase.Choosing -> Dock.Chooser
        kind == TerminalKeyboard.System -> Dock.KeyBar
        imeVisible -> Dock.None
        else -> Dock.Panel
    }

    /** 终端收不收系统输入法（建不建输入连接）。 */
    fun softKeyboard(phase: KeyboardPhase, kind: TerminalKeyboard): Boolean =
        phase == KeyboardPhase.Open && kind == TerminalKeyboard.System

    /**
     * 系统键盘模式下的快捷键栏必须有切到面板的 ⌨：用户自定义的键栏里没有的话，在最后一排末尾补一个。
     */
    fun withKeyboardKey(rows: List<List<BarKey>>): List<List<BarKey>> {
        if (rows.any { row -> row.any { it.action == KeyAction.Keyboard } }) return rows
        if (rows.isEmpty()) return listOf(listOf(BarKey(KeyAction.Keyboard)))
        return rows.dropLast(1) + listOf(rows.last() + BarKey(KeyAction.Keyboard))
    }
}

