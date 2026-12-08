package com.ywr.waypoint.core.base

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CrashReporterTest {
    private lateinit var dir: File
    private var saved: Thread.UncaughtExceptionHandler? = null

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("wpcrash").toFile()
        saved = Thread.getDefaultUncaughtExceptionHandler()
    }

    @After
    fun tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(saved)
        dir.deleteRecursively()
    }

    @Test
    fun `崩溃落盘：时间、线程、环境信息和完整的栈（含 cause）`() {
        val reporter = CrashReporter(
            dir, header = { "app: 0.5.0-m4 (5)\ndevice: test" },
            now = { 1_765_000_000_123L }, zone = { ZoneId.of("Asia/Shanghai") },
        )
        val error = IllegalStateException("outer", NullPointerException("inner"))
        val file = reporter.record(Thread.currentThread(), error)

        assertEquals("crash-20251206-134640-123.txt", file.name)
        val text = file.readText()
        assertTrue(text, text.contains("time: 2025-12-06T13:46:40.123+08:00"))
        assertTrue(text.contains("thread: ${Thread.currentThread().name}"))
        assertTrue(text.contains("app: 0.5.0-m4 (5)"))
        assertTrue(text.contains("java.lang.IllegalStateException: outer"))
        assertTrue(text.contains("Caused by: java.lang.NullPointerException: inner"))
        assertTrue(text.contains("CrashReporterTest"))
    }

    @Test
    fun `未捕获异常：先落盘，再交还给原来的处理器`() {
        val handed = CountDownLatch(1)
        var handedError: Throwable? = null
        var flushed = false
        Thread.setDefaultUncaughtExceptionHandler { _, e ->
            handedError = e
            handed.countDown()
        }
        val reporter = CrashReporter(dir, beforeExit = { flushed = true })
        reporter.install()

        val boom = RuntimeException("kaboom")
        Thread({ throw boom }, "worker-7").apply { start() }.join()
        assertTrue(handed.await(5, TimeUnit.SECONDS))

        assertSame(boom, handedError)
        assertTrue(flushed)
        val reports = reporter.reports()
        assertEquals(1, reports.size)
        val text = reports[0].readText()
        assertTrue(text.contains("thread: worker-7"))
        assertTrue(text.contains("java.lang.RuntimeException: kaboom"))
    }

    @Test
    fun `环境信息取不到也照样落盘`() {
        val reporter = CrashReporter(dir, header = { error("no context") })
        val file = reporter.record(Thread.currentThread(), RuntimeException("x"))
        assertTrue(file.readText().contains("java.lang.RuntimeException: x"))
    }

    @Test
    fun `份数上限：只留最新的几份`() {
        var t = 1_765_000_000_000L
        val reporter = CrashReporter(dir, maxReports = 3, now = { t }, zone = { ZoneId.of("UTC") })
        val names = (1..7).map {
            t += 1_000
            reporter.record(Thread.currentThread(), RuntimeException("crash $it")).name
        }
        val kept = reporter.reports()
        assertEquals(3, kept.size)
        assertEquals(names.takeLast(3).reversed(), kept.map { it.name })
        assertTrue(kept[0].readText().contains("crash 7"))
        assertEquals(3, dir.listFiles()!!.size)
    }

    @Test
    fun `单份大小上限`() {
        val reporter = CrashReporter(dir, maxReportBytes = 2_000)
        val file = reporter.record(Thread.currentThread(), RuntimeException("m".repeat(50_000)))
        assertEquals(2_000L, file.length())
    }

    @Test
    fun `同一毫秒连崩两次不互相覆盖`() {
        val reporter = CrashReporter(dir, now = { 1_765_000_000_000L }, zone = { ZoneId.of("UTC") })
        val a = reporter.record(Thread.currentThread(), RuntimeException("a"))
        val b = reporter.record(Thread.currentThread(), RuntimeException("b"))
        assertTrue(a.name != b.name)
        assertEquals(2, reporter.reports().size)
    }

    @Test
    fun `清除`() {
        val reporter = CrashReporter(dir)
        reporter.record(Thread.currentThread(), RuntimeException("a"))
        File(dir, "unrelated.log").writeText("keep")
        reporter.clear()
        assertTrue(reporter.reports().isEmpty())
        assertTrue(File(dir, "unrelated.log").isFile)
    }
}
