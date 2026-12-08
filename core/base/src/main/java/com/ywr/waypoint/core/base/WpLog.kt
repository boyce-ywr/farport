package com.ywr.waypoint.core.base

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 全应用唯一的一套日志（M4）。协议层、界面层、崩溃处理都写到这里；设置页「导出日志」导出的也是它。
 *
 * 约定：**不要把密码、口令、私钥、token 传进来**——日志会被用户导出、发给别人。主机地址和用户名可以写。
 * 日志内容固定用英文关键字（给排查问题的人看，不走国际化）。
 */
object WpLog {
    enum class Level(val letter: Char) { Debug('D'), Info('I'), Warn('W'), Error('E') }

    fun interface Sink {
        fun write(level: Level, tag: String, message: String, error: Throwable?)
    }

    /** 落盘的地方（App 启动时装上 [RollingFileLog]）；没装时日志直接丢弃。 */
    @Volatile
    var sink: Sink? = null

    /** 可选的第二出口（debug 包接到 logcat）。 */
    @Volatile
    var mirror: Sink? = null

    @Volatile
    var minLevel: Level = Level.Info

    fun d(tag: String, message: String) = log(Level.Debug, tag, message, null)
    fun i(tag: String, message: String) = log(Level.Info, tag, message, null)
    fun w(tag: String, message: String, error: Throwable? = null) = log(Level.Warn, tag, message, error)
    fun e(tag: String, message: String, error: Throwable? = null) = log(Level.Error, tag, message, error)

    /**
     * 关键路径打点：`name k1=v1 k2=v2`。连接建立耗时、协议协商结果都走这里，方便导出后 grep。
     * 值里的空白会被替换成 `_`，null 的键不输出。
     */
    fun event(tag: String, name: String, vararg fields: Pair<String, Any?>) {
        if (Level.Info < minLevel) return
        log(Level.Info, tag, formatEvent(name, fields), null)
    }

    fun formatEvent(name: String, fields: Array<out Pair<String, Any?>>): String = buildString {
        append(name)
        for ((k, v) in fields) {
            if (v == null) continue
            append(' ').append(k).append('=').append(v.toString().trim().replace(WHITESPACE, "_").ifEmpty { "-" })
        }
    }

    private val WHITESPACE = Regex("\\s+")

    private fun log(level: Level, tag: String, message: String, error: Throwable?) {
        if (level < minLevel) return
        runCatching { sink?.write(level, tag, message, error) }
        runCatching { mirror?.write(level, tag, message, error) }
    }

    /** 计时小工具：`val t = WpLog.timer(); …; t.ms()`。用单调时钟。 */
    fun timer(): Timer = Timer(System.nanoTime())

    class Timer internal constructor(private val startNanos: Long) {
        fun ms(): Long = (System.nanoTime() - startNanos) / 1_000_000
    }
}

/**
 * 滚动的日志文件：`waypoint.log` 写满 [maxFileBytes] 后改名成 `waypoint.1.log`（旧的依次往后挪），
 * 一共最多留 [maxFiles] 个文件，所以磁盘占用有上限：`maxFileBytes × maxFiles`（外加最后一行的零头）。
 *
 * 写盘在一条后台线程上做（调用方只是入队，不阻塞界面 / 协议线程）；[flush] 等队列写完，崩溃处理和导出前用。
 * 单行超过 [maxLineChars] 会被截断，免得一条异常长日志把配额吃光。
 */
class RollingFileLog(
    private val dir: File,
    private val maxFileBytes: Long = 512 * 1024,
    private val maxFiles: Int = 4,
    private val maxLineChars: Int = 8 * 1024,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : WpLog.Sink {
    init {
        require(maxFiles >= 1 && maxFileBytes > 0)
    }

    private val queue = LinkedBlockingQueue<Any>(QUEUE_LIMIT)
    private val lock = Any()
    private var currentSize = -1L
    private val worker = Thread(::drain, "wp-log").apply {
        isDaemon = true
        start()
    }

    private class Flush {
        val done = java.util.concurrent.CountDownLatch(1)
    }

    val current: File get() = File(dir, "$BASE.log")

    /** 现有的日志文件，新的在前。 */
    fun files(): List<File> = (listOf(current) + (1 until maxFiles).map { File(dir, "$BASE.$it.log") }).filter { it.isFile }

    override fun write(level: WpLog.Level, tag: String, message: String, error: Throwable?) {
        val line = format(now(), zone(), level, tag, message, error, maxLineChars)
        // 队列满了（写盘跟不上）就丢新日志，绝不阻塞调用方
        queue.offer(line)
    }

    /** 等已经入队的日志都落盘；最多等 [timeoutMs]。返回是否等到了。 */
    fun flush(timeoutMs: Long = 2000): Boolean {
        val f = Flush()
        if (!queue.offer(f, timeoutMs, TimeUnit.MILLISECONDS)) return false
        return f.done.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    /** 清空所有日志文件（设置页「清除日志」）。 */
    fun clear() {
        flush()
        synchronized(lock) {
            files().forEach { it.delete() }
            currentSize = 0
        }
    }

    private fun drain() {
        while (true) {
            val item = try {
                queue.take()
            } catch (_: InterruptedException) {
                return
            }
            when (item) {
                is Flush -> item.done.countDown()
                is String -> runCatching { append(item) }
            }
        }
    }

    private fun append(line: String) = synchronized(lock) {
        dir.mkdirs()
        val bytes = line.toByteArray(Charsets.UTF_8)
        if (currentSize < 0) currentSize = current.length()
        if (currentSize > 0 && currentSize + bytes.size > maxFileBytes) rotate()
        current.appendBytes(bytes)
        currentSize += bytes.size
    }

    private fun rotate() {
        File(dir, "$BASE.${maxFiles - 1}.log").delete()
        for (i in maxFiles - 2 downTo 1) {
            val f = File(dir, "$BASE.$i.log")
            if (f.isFile) f.renameTo(File(dir, "$BASE.${i + 1}.log"))
        }
        if (maxFiles > 1) current.renameTo(File(dir, "$BASE.1.log")) else current.delete()
        currentSize = 0
    }

    companion object {
        const val BASE = "waypoint"
        private const val QUEUE_LIMIT = 4096
        private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX")

        /** 一行日志：`2026-12-08T07:12:33.123+08:00 I/ssh: 文本`，带时区偏移；异常栈缩进跟在后面。 */
        fun format(
            millis: Long,
            zone: ZoneId,
            level: WpLog.Level,
            tag: String,
            message: String,
            error: Throwable?,
            maxChars: Int = 8 * 1024,
        ): String {
            val sb = StringBuilder(96 + message.length)
            sb.append(STAMP.format(Instant.ofEpochMilli(millis).atZone(zone)))
            sb.append(' ').append(level.letter).append('/').append(tag).append(": ").append(message)
            if (error != null) sb.append('\n').append(stackTrace(error).trimEnd().prependIndent("    "))
            if (sb.length > maxChars) {
                sb.setLength(maxChars)
                sb.append(" …[truncated]")
            }
            return sb.append('\n').toString()
        }

        fun stackTrace(e: Throwable): String = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()
    }
}
