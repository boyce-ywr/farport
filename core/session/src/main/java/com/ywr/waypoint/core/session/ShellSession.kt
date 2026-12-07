package com.ywr.waypoint.core.session

import kotlinx.coroutines.flow.StateFlow

/**
 * 一条「字节流 + 终端尺寸」的交互式会话。本地 PTY 和 SSH shell 都实现它，
 * 终端层（`:feature:terminal`）只认这个接口。
 *
 * 线程约定：
 * - [write] / [resize] / [close] 可以在任意线程（含主线程）调用，实现方必须不阻塞调用方；
 * - [ShellOutput] 的回调在实现方自己的后台线程上触发。
 */
interface ShellSession {
    /** 展示用名字，例如 `ywr@devbox` 或 `本地 shell`。 */
    val displayName: String

    val state: StateFlow<SessionState>

    /** 往返延迟（毫秒）；本地会话或尚未测得时为 null。 */
    val latencyMs: StateFlow<Int?>

    /**
     * 建立连接/启动进程。会话处于 [SessionState.Disconnected] 时再次调用即「重连」，
     * 输出会继续送到同一个 [output]。
     */
    fun connect(columns: Int, rows: Int, output: ShellOutput)

    fun write(data: ByteArray, offset: Int = 0, length: Int = data.size)

    fun resize(columns: Int, rows: Int)

    /** 彻底关闭；之后不能再 [connect]。 */
    fun close()
}

interface ShellOutput {
    /** 远端/子进程输出的原始字节；[data] 只在回调期间有效。 */
    fun onOutput(data: ByteArray, length: Int)
}

sealed interface SessionState {
    data object Idle : SessionState

    data class Connecting(val step: String) : SessionState

    data object Connected : SessionState

    /** [reason] 为 null 表示正常结束（如 shell `exit`）。 */
    data class Disconnected(val reason: String?, val canReconnect: Boolean = true) : SessionState

    data object Closed : SessionState
}
