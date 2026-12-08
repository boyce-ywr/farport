package com.ywr.waypoint.core.base

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneId
import java.util.zip.ZipInputStream

class LogExportTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun unzip(bytes: ByteArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                out[e.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        return out
    }

    @Test fun `导出包里有环境信息、全部日志文件和崩溃报告`() {
        val logDir = tmp.newFolder("logs")
        val log = RollingFileLog(logDir, maxFileBytes = 600, maxFiles = 3)
        repeat(40) { log.write(WpLog.Level.Info, "ssh", "connect host=a.example ms=$it", null) }
        assertTrue(log.flush(10_000))
        val crashes = CrashReporter(tmp.newFolder("crashes"), now = { 1_765_000_000_000L }, zone = { ZoneId.of("UTC") })
        crashes.record(Thread.currentThread(), IllegalStateException("boom"))

        val buf = ByteArrayOutputStream()
        val n = LogExport.writeZip(buf, "app: 0.5.0-m4\nlocale: zh-CN\n", log.files(), crashes.reports())
        val entries = unzip(buf.toByteArray())

        assertEquals(n, entries.size)
        assertEquals("app: 0.5.0-m4\nlocale: zh-CN\n", entries["info.txt"])
        assertEquals(setOf("info.txt", "logs/waypoint.log", "logs/waypoint.1.log", "logs/waypoint.2.log", "crashes/crash-20251206-054640-000.txt"), entries.keys)
        assertTrue(entries.getValue("logs/waypoint.log").contains("ms=39"))
        assertTrue(entries.getValue("crashes/crash-20251206-054640-000.txt").contains("IllegalStateException: boom"))
    }

    @Test fun `没有任何日志时也能导出（只有环境信息）`() {
        val buf = ByteArrayOutputStream()
        assertEquals(1, LogExport.writeZip(buf, "info", emptyList(), listOf(File(tmp.root, "missing.txt"))))
        assertEquals(mapOf("info.txt" to "info"), unzip(buf.toByteArray()))
    }
}

class FormatLocaleTest {
    @org.junit.After fun tearDown() {
        Texts.localeOverride = null
    }

    @Test fun `应用内选的语言决定数字格式，不看进程默认 Locale`() {
        val saved = java.util.Locale.getDefault()
        try {
            // 模拟系统在配置变化后把默认 Locale 改回系统语言（这里用德语，千分位是点）
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            Texts.localeOverride = null
            assertEquals("跟随系统", "1.234.567", fmt("%,d", 1_234_567))
            Texts.localeOverride = java.util.Locale.ENGLISH
            assertEquals("1,234,567", fmt("%,d", 1_234_567))
            assertEquals("3.5×", fmt("%.1f×", 3.5f))
            assertEquals(java.util.Locale.ENGLISH, Texts.locale)
        } finally {
            java.util.Locale.setDefault(saved)
        }
    }
}
