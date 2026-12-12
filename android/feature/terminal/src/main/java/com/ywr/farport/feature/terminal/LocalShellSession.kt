package com.ywr.farport.feature.terminal

import com.ywr.farport.core.base.WpLog
import com.ywr.farport.core.base.tx
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import com.termux.terminal.JNI
import com.ywr.farport.core.session.SessionState
import com.ywr.farport.core.session.ShellOutput
import com.ywr.farport.core.session.ShellSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * 本地 PTY 会话：用 Termux 的 JNI `createSubprocess` 打开 `/dev/ptmx`，fork 出 [shell]。
 * 用来端到端验证「解析 + 渲染」链路，也是离线时的应急 shell。
 */
class LocalShellSession(
    private val homeDir: File,
    private val shell: String = "/system/bin/sh",
    override val displayName: String = tx(R.string.term_local_shell),
) : ShellSession {

    private val _state = MutableStateFlow<SessionState>(SessionState.Idle)
    override val state: StateFlow<SessionState> = _state.asStateFlow()
    override val latencyMs: StateFlow<Int?> = MutableStateFlow(null)

    private class Process(val pid: Int, val pfd: ParcelFileDescriptor, val out: FileOutputStream)

    @Volatile private var proc: Process? = null
    private val generation = AtomicInteger()
    @Volatile private var closed = false
    @Volatile private var columns = 80
    @Volatile private var rows = 24
    private val writer: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pty-writer").apply { isDaemon = true }
    }

    override fun connect(columns: Int, rows: Int, output: ShellOutput) {
        if (closed) return
        if (_state.value == SessionState.Connected) return
        this.columns = columns
        this.rows = rows
        val gen = generation.incrementAndGet()
        homeDir.mkdirs()
        val env = arrayOf(
            "TERM=xterm-256color",
            "COLORTERM=truecolor",
            "HOME=${homeDir.absolutePath}",
            "TMPDIR=${homeDir.absolutePath}",
            "PATH=${System.getenv("PATH") ?: "/system/bin:/system/xbin"}",
            "LANG=en_US.UTF-8",
            "ANDROID_DATA=${System.getenv("ANDROID_DATA") ?: "/data"}",
            "ANDROID_ROOT=${System.getenv("ANDROID_ROOT") ?: "/system"}",
        )
        val pidOut = IntArray(1)
        val fd = try {
            JNI.createSubprocess(shell, homeDir.absolutePath, arrayOf("-sh"), env, pidOut, rows, columns, 0, 0)
        } catch (e: Throwable) {
            WpLog.w("shell", "start failed shell=$shell", e)
            _state.value = SessionState.Disconnected(tx(R.string.term_failed_to_start, shell, e.message))
            return
        }
        WpLog.event("shell", "start", "shell" to shell, "pid" to pidOut[0], "size" to "${columns}x$rows")
        val pfd = ParcelFileDescriptor.adoptFd(fd)
        val p = Process(pidOut[0], pfd, FileOutputStream(pfd.fileDescriptor))
        proc = p
        _state.value = SessionState.Connected

        Thread({
            val input = FileInputStream(pfd.fileDescriptor)
            val buf = ByteArray(32 * 1024)
            try {
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    output.onOutput(buf, n)
                }
            } catch (_: IOException) {
                // 子进程退出后 read 会 EIO
            }
        }, "pty-reader").apply { isDaemon = true }.start()

        Thread({
            val exit = JNI.waitFor(p.pid)
            if (gen == generation.get() && !closed) {
                proc = null
                runCatching { p.pfd.close() }
                _state.value = SessionState.Disconnected(
                    when {
                        exit == 0 -> null
                        exit > 0 -> tx(R.string.term_shell_exited_code, exit)
                        else -> tx(R.string.term_shell_killed_by_signal, -exit)
                    },
                )
            }
        }, "pty-waiter").apply { isDaemon = true }.start()
    }

    override fun write(data: ByteArray, offset: Int, length: Int) {
        val p = proc ?: return
        if (length <= 0) return
        val copy = data.copyOfRange(offset, offset + length)
        writer.execute {
            try {
                p.out.write(copy)
            } catch (_: IOException) {
            }
        }
    }

    /**
     * pty 的前台进程：shell 的 `/proc/<pid>/stat` 第 8 个字段是控制终端的前台进程组，组长的 cmdline 就是正在跑的程序
     * （没有在跑别的程序时就是 shell 自己）。同一个 uid 的进程，/proc 读得到。
     */
    override fun foregroundCommand(): String? {
        val p = proc ?: return null
        return runCatching {
            val group = ProcessNames.foregroundGroup(File("/proc/${p.pid}/stat").readText()) ?: p.pid
            File("/proc/$group/cmdline").readText()
        }.getOrNull()
    }

    override fun resize(columns: Int, rows: Int) {
        this.columns = columns
        this.rows = rows
        val p = proc ?: return
        runCatching { JNI.setPtyWindowSize(p.pfd.fd, rows, columns, 0, 0) }
    }

    override fun close() {
        if (closed) return
        closed = true
        generation.incrementAndGet()
        proc?.let { p ->
            runCatching { Os.kill(p.pid, OsConstants.SIGKILL) }
            runCatching { p.pfd.close() }
        }
        proc = null
        _state.value = SessionState.Closed
        writer.shutdown()
    }
}
