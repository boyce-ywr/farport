package com.ywr.waypoint.core.base

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneId

class WpLogTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("wplog").toFile()
    }

    @After
    fun tearDown() {
        WpLog.sink = null
        WpLog.minLevel = WpLog.Level.Info
        dir.deleteRecursively()
    }

    @Test
    fun `一行日志带时区偏移、级别和标签`() {
        val line = RollingFileLog.format(
            1_765_000_000_123L, ZoneId.of("Asia/Shanghai"), WpLog.Level.Warn, "ssh", "connect failed", null,
        )
        assertEquals("2025-12-06T13:46:40.123+08:00 W/ssh: connect failed\n", line)
        val utc = RollingFileLog.format(1_765_000_000_123L, ZoneId.of("UTC"), WpLog.Level.Info, "vnc", "x", null)
        assertTrue(utc, utc.startsWith("2025-12-06T05:46:40.123Z I/vnc: x"))
    }

    @Test
    fun `异常栈跟在消息后面并缩进`() {
        val line = RollingFileLog.format(0, ZoneId.of("UTC"), WpLog.Level.Error, "t", "boom", IllegalStateException("bad"))
        val lines = line.lines()
        assertTrue(lines[0].endsWith("E/t: boom"))
        assertTrue(lines[1], lines[1].startsWith("    java.lang.IllegalStateException: bad"))
    }

    @Test
    fun `超长的一行被截断`() {
        val line = RollingFileLog.format(0, ZoneId.of("UTC"), WpLog.Level.Info, "t", "x".repeat(10_000), null, maxChars = 200)
        assertTrue(line.length < 240)
        assertTrue(line.trimEnd().endsWith("…[truncated]"))
    }

    @Test
    fun `打点格式：键值对、空白替换、null 不输出`() {
        assertEquals(
            "ssh.connect host=a.example ms=42 kex=curve25519-sha256 note=two_words",
            WpLog.formatEvent("ssh.connect", arrayOf("host" to "a.example", "ms" to 42, "skip" to null, "kex" to "curve25519-sha256", "note" to "two words")),
        )
    }

    @Test
    fun `低于最低级别的不写`() {
        val log = RollingFileLog(dir)
        WpLog.sink = log
        WpLog.d("t", "debug line")
        WpLog.i("t", "info line")
        assertTrue(log.flush())
        val text = log.current.readText()
        assertFalse(text.contains("debug line"))
        assertTrue(text.contains("I/t: info line"))
    }

    @Test
    fun `滚动上限：文件个数和总大小都不超`() {
        val maxFile = 4_000L
        val log = RollingFileLog(dir, maxFileBytes = maxFile, maxFiles = 3)
        WpLog.sink = log
        repeat(2_000) { WpLog.i("roll", "line %05d %s".format(it, "x".repeat(40))) }
        assertTrue(log.flush(10_000))

        val files = log.files()
        assertEquals(listOf("waypoint.log", "waypoint.1.log", "waypoint.2.log"), files.map { it.name })
        assertEquals("目录里不能有多出来的文件", 3, dir.listFiles()!!.size)
        for (f in files) assertTrue("${f.name} = ${f.length()}", f.length() <= maxFile)
        assertTrue(dir.listFiles()!!.sumOf { it.length() } <= maxFile * 3)

        // 留下的是最新的，而且顺序没乱：最新一行在 waypoint.log 末尾，更老的在编号更大的文件里
        assertTrue(log.current.readLines().last().contains("line 01999"))
        val firstKept = files.last().readLines().first().substringAfter("line ").take(5).toInt()
        val lastOfOldest = files.last().readLines().last().substringAfter("line ").take(5).toInt()
        val firstOfMiddle = files[1].readLines().first().substringAfter("line ").take(5).toInt()
        assertTrue(firstKept > 0)
        assertEquals(lastOfOldest + 1, firstOfMiddle)
    }

    @Test
    fun `只留一个文件时写满就从头再来`() {
        val log = RollingFileLog(dir, maxFileBytes = 1_000, maxFiles = 1)
        repeat(200) { log.write(WpLog.Level.Info, "t", "line $it ${"y".repeat(30)}", null) }
        assertTrue(log.flush(10_000))
        assertEquals(1, dir.listFiles()!!.size)
        assertTrue(log.current.length() <= 1_000)
        assertTrue(log.current.readLines().last().contains("line 199 "))
    }

    @Test
    fun `重启后接着已有文件的大小继续算`() {
        RollingFileLog(dir, maxFileBytes = 2_000, maxFiles = 2).apply {
            repeat(20) { write(WpLog.Level.Info, "t", "first run $it ${"z".repeat(40)}", null) }
            assertTrue(flush(10_000))
        }
        val log = RollingFileLog(dir, maxFileBytes = 2_000, maxFiles = 2)
        repeat(40) { log.write(WpLog.Level.Info, "t", "second run $it ${"z".repeat(40)}", null) }
        assertTrue(log.flush(10_000))
        assertTrue(log.files().all { it.length() <= 2_000 })
        assertEquals(2, dir.listFiles()!!.size)
    }

    @Test
    fun `清除日志`() {
        val log = RollingFileLog(dir, maxFileBytes = 500, maxFiles = 3)
        repeat(50) { log.write(WpLog.Level.Info, "t", "line $it", null) }
        log.clear()
        assertTrue(log.files().isEmpty())
        log.write(WpLog.Level.Info, "t", "after clear", null)
        assertTrue(log.flush())
        assertEquals(1, log.current.readLines().size)
    }

    @Test
    fun `计时器给出非负毫秒`() {
        val t = WpLog.timer()
        Thread.sleep(15)
        assertTrue(t.ms() >= 10)
    }
}
