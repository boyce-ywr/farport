package com.ywr.farport.core.keyboard

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 一个修饰键的状态。 */
enum class ModState {
    Off,

    /** 单击点亮：只作用下一个键，发出后自动熄灭。 */
    Armed,

    /** 双击锁存：一直作用，直到再点一次。 */
    Locked;

    val on: Boolean get() = this != Off
}

/** 发一个键那一刻三个修饰键的状态。 */
data class Chord(val ctrl: Boolean = false, val alt: Boolean = false, val shift: Boolean = false) {
    val any: Boolean get() = ctrl || alt || shift

    companion object {
        val NONE = Chord()
    }
}

/**
 * Ctrl / Alt / Shift 的状态机（README「修饰键与长按」）：
 *
 * - 单击：点亮（[ModState.Armed]），下一个键发出后自动熄灭；
 * - 点亮后 [KeyTiming.DOUBLE_TAP_MS] 内再点一次：锁存（[ModState.Locked]），一直作用；
 * - 点亮后过了这个时间再点、或锁存后再点：取消；
 * - 三个键各管各的，可以同时点亮。
 *
 * 面板、老的快捷键栏、硬件键盘 / 输入法共用同一份状态（终端里由 TerminalInput 持有），
 * 所以在面板上点亮 Ctrl 再从输入法打一个字母，出来的也是组合。
 */
@Stable
class Modifiers {
    var ctrl by mutableStateOf(ModState.Off)
        private set
    var alt by mutableStateOf(ModState.Off)
        private set
    var shift by mutableStateOf(ModState.Off)
        private set

    private val armedAt = LongArray(Mod.entries.size)

    /** 手指还按在这个修饰键上（另一根手指去点别的键 = 按住同按）。 */
    private val held = BooleanArray(Mod.entries.size)
    private val usedWhileHeld = BooleanArray(Mod.entries.size)

    operator fun get(mod: Mod): ModState = when (mod) {
        Mod.Ctrl -> ctrl
        Mod.Alt -> alt
        Mod.Shift -> shift
    }

    private fun set(mod: Mod, state: ModState) {
        when (mod) {
            Mod.Ctrl -> ctrl = state
            Mod.Alt -> alt = state
            Mod.Shift -> shift = state
        }
    }

    /** 点了一下修饰键。[nowMs] 是单调时钟（判双击用）。 */
    fun tap(mod: Mod, nowMs: Long) {
        when (this[mod]) {
            ModState.Off -> {
                armedAt[mod.ordinal] = nowMs
                set(mod, ModState.Armed)
            }
            ModState.Armed -> set(mod, if (nowMs - armedAt[mod.ordinal] <= KeyTiming.DOUBLE_TAP_MS) ModState.Locked else ModState.Off)
            ModState.Locked -> set(mod, ModState.Off)
        }
    }

    /**
     * 手指按到修饰键上（面板在按下时就算一次点击，见 [tap]）。之后手指不抬、另一根手指点别的键，
     * 这个修饰键对每一个都起作用；抬手（[up]）时如果这样用过，单击点亮的就熄灭。
     */
    fun down(mod: Mod, nowMs: Long) {
        tap(mod, nowMs)
        held[mod.ordinal] = true
        usedWhileHeld[mod.ordinal] = false
    }

    fun up(mod: Mod) {
        if (held[mod.ordinal] && usedWhileHeld[mod.ordinal] && this[mod] == ModState.Armed) set(mod, ModState.Off)
        held[mod.ordinal] = false
    }

    /** 现在哪些修饰键在起作用（不改状态）。 */
    fun chord(): Chord = Chord(ctrl.on, alt.on, shift.on)

    /**
     * 一个键发出去了：单击点亮的熄灭，锁存的不动。返回发出那一刻的组合。
     * [ctrlAlt] / [shift] 为 false 时那一组不动（文字输入时 Shift 只在确实用上了才消耗，见 TerminalInput）。
     */
    fun consume(ctrlAlt: Boolean = true, shift: Boolean = true): Chord {
        val c = Chord(ctrlAlt && ctrl.on, ctrlAlt && alt.on, shift && this.shift.on)
        if (ctrlAlt) {
            release(Mod.Ctrl)
            release(Mod.Alt)
        }
        if (shift) release(Mod.Shift)
        return c
    }

    private fun release(mod: Mod) {
        if (this[mod] == ModState.Off) return
        // 手指还按着：记一笔，等抬手再熄灭
        if (held[mod.ordinal]) usedWhileHeld[mod.ordinal] = true else if (this[mod] == ModState.Armed) set(mod, ModState.Off)
    }

    /** 全部松开（会话换了、面板收起时不留一个亮着的修饰键）。 */
    fun clear() {
        ctrl = ModState.Off
        alt = ModState.Off
        shift = ModState.Off
        held.fill(false)
    }
}
