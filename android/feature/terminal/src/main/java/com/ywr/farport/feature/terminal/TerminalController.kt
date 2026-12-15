package com.ywr.farport.feature.terminal

import com.ywr.farport.core.base.tx
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.ywr.farport.core.session.SessionState
import com.ywr.farport.core.session.ShellOutput
import com.ywr.farport.core.session.ShellSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * 把一条 [ShellSession] 接到一个 Termux [TerminalEmulator] 上。
 *
 * 线程模型：会话输出在会话自己的后台线程上喂给 emulator（持 [lock]）；
 * 渲染在主线程上读 emulator（同样持 [lock]）。解析完成后合并成一次主线程回调，
 * 再 bump [version] 触发重绘——所以大量输出（`cat` 大文件）不会每个 read 都重绘一次。
 */
class TerminalController(
    val session: ShellSession,
    transcriptRows: Int = DEFAULT_SCROLLBACK,
) {
    /** 渲染与解析共享的锁；外部读 [emulator] 必须持有它。 */
    val lock = Any()

    private val mainHandler = Handler(Looper.getMainLooper())

    /** emulator 回写（DA 应答、粘贴、按键）都经由这里写进会话。 */
    private val termOutput = object : TerminalOutput() {
        override fun write(data: ByteArray, offset: Int, count: Int) = session.write(data, offset, count)
        override fun titleChanged(oldTitle: String?, newTitle: String?) {
            mainHandler.post { title = newTitle }
        }
        override fun onCopyTextToClipboard(text: String?) {
            if (text != null) mainHandler.post { clipboardSink?.invoke(text) }
        }
        override fun onPasteTextFromClipboard() {
            mainHandler.post { pasteRequest?.invoke() }
        }
        override fun onBell() {}
        override fun onColorsChanged() {}
    }

    val emulator: TerminalEmulator = TerminalEmulator(
        termOutput, 80, 24, 0, 0,
        transcriptRows.coerceIn(TerminalEmulator.TERMINAL_TRANSCRIPT_ROWS_MIN, MAX_SCROLLBACK),
        QuietClient,
    )

    /** 发给前台程序的鼠标事件（点按 / 拖动 / 滚轮），按它声明的模式和写法编码；直接写进会话，不经 UTF-8（X10 写法有 0x80 以上的字节）。 */
    val mouse = MouseReporter(
        modes = { synchronized(lock) { MouseModes.of(emulator) } },
        size = { columns to rows },
        write = { session.write(it, 0, it.size) },
    )

    /** 每次屏幕内容变化 +1；渲染层在 draw 阶段读它以订阅重绘。 */
    var version by mutableIntStateOf(0)
        private set

    var title by mutableStateOf<String?>(null)
        private set

    /** 远端/子进程写到剪贴板（OSC 52）时回调；由 UI 层设置。 */
    var clipboardSink: ((String) -> Unit)? = null
    var pasteRequest: (() -> Unit)? = null

    /** 解析出新内容时（主线程）回调，参数是这一批里滚出屏幕顶部的行数；渲染层据此保持滚动位置。 */
    var onScreenUpdate: ((scrolledRows: Int) -> Unit)? = null

    private val pendingScrolled = AtomicInteger()
    private val updatePosted = AtomicBoolean(false)
    private val outputCounter = AtomicLong()

    @Volatile var columns = 80
        private set
    @Volatile var rows = 24
        private set
    private var started = false

    val latency = LatencyProbe()

    /** 程序有没有开键盘协议（仿真器不认那些序列，在字节流上另看）。 */
    private val keyboardProtocol = KeyboardProtocolSniffer()

    /** 每来一批输出、会话状态变了都回调一次（主线程）：Newline 键据此重新判定前台程序。 */
    var onForegroundMayChange: (() -> Unit)? = null

    private val shellOutput = object : ShellOutput {
        override fun onOutput(data: ByteArray, length: Int) {
            keyboardProtocol.feed(data, length)
            synchronized(lock) {
                emulator.append(data, length)
                pendingScrolled.addAndGet(emulator.scrollCounter)
                emulator.clearScrollCounter()
            }
            outputCounter.incrementAndGet()
            latency.onOutput()
            postUpdate()
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        scope.launch {
            var last: SessionState = SessionState.Idle
            session.state.collect { s ->
                if (s is SessionState.Disconnected && last !is SessionState.Disconnected) {
                    val msg = s.reason?.let { tx(R.string.term_disconnected_reason, it) } ?: tx(R.string.term_session_ended)
                    feedLocal("\r\n\u001b[2m[$msg]\u001b[0m\r\n")
                }
                // 断开 / 重连：程序开过的键盘协议不作数了
                if (s is SessionState.Connecting || s is SessionState.Disconnected) keyboardProtocol.reset()
                last = s
                onForegroundMayChange?.invoke()
            }
        }
    }

    private fun postUpdate() {
        if (updatePosted.compareAndSet(false, true)) {
            mainHandler.post {
                updatePosted.set(false)
                onScreenUpdate?.invoke(pendingScrolled.getAndSet(0))
                version++
                onForegroundMayChange?.invoke()
            }
        }
    }

    /** 把一段本地生成的文本（提示信息）当作输出喂给 emulator，不发给远端。 */
    fun feedLocal(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        shellOutput.onOutput(bytes, bytes.size)
    }

    /**
     * 渲染层量好尺寸后调用。第一次调用时才真正 connect——这样远端第一屏就是正确宽度。
     */
    fun onViewSize(columns: Int, rows: Int, cellWidthPx: Int, cellHeightPx: Int) {
        if (columns < 2 || rows < 2) return
        val changed = columns != this.columns || rows != this.rows
        if (changed) {
            synchronized(lock) { emulator.resize(columns, rows, cellWidthPx, cellHeightPx) }
            this.columns = columns
            this.rows = rows
            session.resize(columns, rows)
            version++
        }
        if (!started) {
            started = true
            session.connect(columns, rows, shellOutput)
        }
    }

    fun reconnect() {
        if (session.state.value is SessionState.Disconnected) {
            feedLocal("\u001b[2m[" + tx(R.string.term_reconnecting) + "]\u001b[0m\r\n")
            session.connect(columns, rows, shellOutput)
        }
    }

    /** 用户输入（按键、IME 文本、快捷条）。[eventUptimeMs] 用于测按键→回显延迟。 */
    fun sendInput(text: String, eventUptimeMs: Long = SystemClock.uptimeMillis()) {
        if (text.isEmpty()) return
        latency.onInput(eventUptimeMs, outputCounter.get())
        val bytes = text.toByteArray(Charsets.UTF_8)
        session.write(bytes, 0, bytes.size)
    }

    fun paste(text: String) {
        // emulator.paste 会处理 bracketed paste 与换行归一化，并经 termOutput 写出
        synchronized(lock) { emulator.paste(text) }
    }

    /**
     * 现在前台是什么的一份快照（Newline 键的状态机用，见 [Foreground]）。
     * 本地 pty 读前台进程名；SSH 只有仿真器的几个模式位、窗口标题和字节流里看到的键盘协议开关。
     */
    fun foreground(): Foreground {
        val live = session.state.value == SessionState.Connected && outputCounter.get() > 0
        val alt: Boolean
        val mouse: Boolean
        val hidden: Boolean
        val osc: String?
        synchronized(lock) {
            alt = emulator.isAlternateBufferActive
            mouse = emulator.isMouseTrackingActive
            hidden = !emulator.isCursorEnabled
            osc = emulator.title
        }
        return Foreground(
            live = live,
            process = if (live) session.foregroundCommand()?.let(ProcessNames::of) else null,
            title = osc,
            altScreen = alt,
            mouse = mouse,
            cursorHidden = hidden,
            keyboardProtocol = keyboardProtocol.active,
            screen = { synchronized(lock) { emulator.screen.getSelectedText(0, 0, columns, rows - 1) } },
        )
    }

    /** 渲染层每帧画完后调用，用来结算「按键→回显上屏」延迟。 */
    fun onFrameDrawn() = latency.onFrame(outputCounter.get())

    fun close() {
        scope.cancel()
        session.close()
    }

    private object QuietClient : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {}
        override fun onTitleChanged(changedSession: TerminalSession) {}
        override fun onSessionFinished(finishedSession: TerminalSession) {}
        override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {}
        override fun onPasteTextFromClipboard(session: TerminalSession?) {}
        override fun onBell(session: TerminalSession) {}
        override fun onColorsChanged(session: TerminalSession) {}
        override fun onTerminalCursorStateChange(state: Boolean) {}
        override fun setTerminalShellPid(session: TerminalSession, pid: Int) {}
        override fun getTerminalCursorStyle(): Int? = null
        override fun logError(tag: String?, message: String?) { Log.e(tag, message.orEmpty()) }
        override fun logWarn(tag: String?, message: String?) { Log.w(tag, message.orEmpty()) }
        override fun logInfo(tag: String?, message: String?) {}
        override fun logDebug(tag: String?, message: String?) {}
        override fun logVerbose(tag: String?, message: String?) {}
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) { Log.e(tag, message, e) }
        override fun logStackTrace(tag: String?, e: Exception?) { Log.e(tag, "error", e) }
    }

    companion object {
        const val DEFAULT_SCROLLBACK = 50_000
        const val MAX_SCROLLBACK = 200_000
    }
}

/**
 * 按键→回显延迟探针。
 *
 * 起点：输入事件的 `eventTime`（硬件键/adb 注入是内核打的时间戳，IME 文本是提交时刻）；
 * 「回显到达」：其后第一批会话输出被解析完；「上屏」：之后第一帧画完。
 * 一次只追踪一个按键（上一个没回显前的后续按键不计），避免连打时互相污染。
 */
class LatencyProbe {
    @Volatile private var inputAt = 0L
    @Volatile private var inputOutputCount = 0L
    @Volatile private var echoAt = 0L
    private val samples = LongArray(512)
    private var n = 0

    var lastDrawnMs by mutableStateOf<Int?>(null)
        private set

    fun onInput(uptimeMs: Long, outputCount: Long) {
        if (inputAt != 0L && SystemClock.uptimeMillis() - inputAt < 2000) return
        inputOutputCount = outputCount
        echoAt = 0L
        inputAt = uptimeMs
    }

    fun onOutput() {
        if (inputAt != 0L && echoAt == 0L) echoAt = SystemClock.uptimeMillis()
    }

    fun onFrame(outputCount: Long) {
        val start = inputAt
        if (start == 0L || outputCount <= inputOutputCount) return
        val now = SystemClock.uptimeMillis()
        val drawn = now - start
        val echo = if (echoAt != 0L) echoAt - start else -1
        inputAt = 0L
        synchronized(samples) {
            samples[n % samples.size] = drawn
            n++
        }
        lastDrawnMs = drawn.toInt()
        Log.d(TAG, "key->echo ${echo}ms key->frame ${drawn}ms")
    }

    /** (样本数, p50, p95, max) */
    fun stats(): IntArray = synchronized(samples) {
        val count = minOf(n, samples.size)
        if (count == 0) return intArrayOf(0, 0, 0, 0)
        val s = samples.copyOf(count).sorted()
        intArrayOf(count, s[count / 2].toInt(), s[(count * 95 / 100).coerceAtMost(count - 1)].toInt(), s.last().toInt())
    }

    companion object {
        const val TAG = "WpLatency"
    }
}
