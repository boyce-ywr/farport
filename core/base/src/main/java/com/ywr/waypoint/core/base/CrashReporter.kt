package com.ywr.waypoint.core.base

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 未捕获异常落本地文件（M4）：每次崩溃写一个 `crash-<时间>.txt`，最多留 [maxReports] 份（旧的删掉），
 * 单份最多 [maxReportBytes] 字节。不上传任何东西；只在设置页「导出日志」时随日志一起打包。
 *
 * 写盘是同步的（进程马上要死了），写完再把异常交还给原来的处理器（系统默认的那个会弹「已停止运行」并结束进程）。
 */
class CrashReporter(
    private val dir: File,
    private val maxReports: Int = 10,
    private val maxReportBytes: Int = 256 * 1024,
    /** 报告头部的环境信息（版本、机型、语言…），崩溃时现取。 */
    private val header: () -> String = { "" },
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    /** 写完崩溃文件后、交还给系统前调一次（把日志队列刷到盘上）。 */
    private val beforeExit: () -> Unit = {},
) {
    /** 现有的崩溃报告，新的在前。 */
    fun reports(): List<File> =
        dir.listFiles { f -> f.isFile && f.name.startsWith(PREFIX) && f.name.endsWith(".txt") }
            ?.sortedByDescending { it.name }.orEmpty()

    fun clear() = reports().forEach { it.delete() }

    /** 装成进程的默认未捕获异常处理器；原来的处理器会在落盘后被调用。 */
    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { record(thread, error) }
            runCatching { beforeExit() }
            previous?.uncaughtException(thread, error)
        }
    }

    /** 写一份崩溃报告并按上限清理旧的；返回写好的文件。 */
    fun record(thread: Thread, error: Throwable): File {
        dir.mkdirs()
        val at = Instant.ofEpochMilli(now()).atZone(zone())
        var file = File(dir, PREFIX + FILE_STAMP.format(at) + ".txt")
        // 同一毫秒里连崩两次（多线程）时不互相覆盖
        var n = 1
        while (file.exists()) file = File(dir, PREFIX + FILE_STAMP.format(at) + "-${n++}.txt")
        val text = buildString {
            append("Waypoint crash report\n")
            append("time: ").append(DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(at)).append('\n')
            append("thread: ").append(thread.name).append('\n')
            val h = runCatching(header).getOrDefault("").trim()
            if (h.isNotEmpty()) append(h).append('\n')
            append('\n')
            append(RollingFileLog.stackTrace(error))
        }
        val bytes = text.toByteArray(Charsets.UTF_8)
        file.writeBytes(if (bytes.size > maxReportBytes) bytes.copyOf(maxReportBytes) else bytes)
        reports().drop(maxReports).forEach { it.delete() }
        WpLog.e("crash", "uncaught ${error.javaClass.name} on ${thread.name} -> ${file.name}")
        return file
    }

    companion object {
        const val PREFIX = "crash-"
        private val FILE_STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")
    }
}
