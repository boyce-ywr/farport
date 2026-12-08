package com.ywr.farport.feature.files.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlViewTest {
    private val webViewUa =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/UQ1A.240205.004; wv) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Version/4.0 Chrome/131.0.6778.39 Mobile Safari/537.36"

    @Test fun desktopUaDropsMobileMarkersAndKeepsEngineVersion() {
        val ua = HtmlView.desktopUserAgent(webViewUa)
        assertEquals("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.39 Safari/537.36", ua)
        assertFalse(ua.contains("Android"))
        assertFalse(ua.contains("Mobile"))
        assertFalse(ua.contains("; wv"))
        // 已经是桌面 UA：不变
        assertEquals(ua, HtmlView.desktopUserAgent(ua))
    }

    @Test fun uaSwitchFollowsMode() {
        assertEquals(webViewUa, HtmlView.userAgent(desktop = false, defaultUa = webViewUa))
        assertNotEquals(webViewUa, HtmlView.userAgent(desktop = true, defaultUa = webViewUa))
        // 平板 UA（没有 Mobile 字样）也能换
        val tablet = "Mozilla/5.0 (Linux; Android 13; SM-X700) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        assertTrue(HtmlView.desktopUserAgent(tablet).startsWith("Mozilla/5.0 (X11; Linux x86_64)"))
    }

    @Test fun desktopViewportReplacesThePagesOwn() {
        val page = """<!DOCTYPE html><html><head><meta charset="utf-8"><META NAME='viewport' content="width=device-width, initial-scale=1"><title>x</title></head><body>hi</body></html>"""
        val out = HtmlView.forceViewport(page)
        assertEquals(1, Regex("viewport", RegexOption.IGNORE_CASE).findAll(out).count())
        assertTrue(out.contains("<head><meta name=\"viewport\" content=\"width=1280\">"))
        assertFalse(out.contains("device-width"))
        assertTrue("doctype 仍在最前（标准模式）", out.startsWith("<!DOCTYPE html>"))
        assertTrue(out.contains("<body>hi</body>"))
    }

    @Test fun desktopViewportWithoutHead() {
        assertEquals("<html lang=\"en\"><meta name=\"viewport\" content=\"width=1280\"><p>x", HtmlView.forceViewport("<html lang=\"en\"><p>x"))
        assertEquals("<!doctype html><meta name=\"viewport\" content=\"width=1280\"><p>x", HtmlView.forceViewport("<!doctype html><p>x"))
        assertEquals("<meta name=\"viewport\" content=\"width=1280\"><p>bare fragment", HtmlView.forceViewport("<p>bare fragment"))
        assertEquals("<meta name=\"viewport\" content=\"width=800\">", HtmlView.forceViewport("", 800))
        // <header> 不是 <head>
        assertTrue(HtmlView.forceViewport("<header>h</header>").startsWith("<meta name=\"viewport\""))
    }

    @Test fun mobileModeLeavesThePageUntouched() {
        val page = "<head><meta name=viewport content=width=device-width></head>"
        assertEquals(page, HtmlView.page(page, desktop = false))
        assertFalse(HtmlView.page(page, desktop = true).contains("device-width"))
    }

    @Test fun zoomStepsAndFactors() {
        assertEquals(100, HtmlView.percent(2.625f, 2.625f))
        assertEquals(150, HtmlView.percent(1.5f, 1f))
        assertEquals("还不知道适应宽度的倍数时按 100%", 100, HtmlView.percent(3f, 0f))
        assertEquals(110, HtmlView.nextStep(100, up = true))
        assertEquals(90, HtmlView.nextStep(100, up = false))
        assertEquals("不在档位上时取相邻档", 125, HtmlView.nextStep(113, up = true))
        assertEquals(500, HtmlView.nextStep(500, up = true))
        assertEquals(25, HtmlView.nextStep(25, up = false))
        assertEquals(1.1f, HtmlView.zoomFactor(100, 110), 1e-6f)
        assertEquals(0.5f, HtmlView.zoomFactor(200, 100), 1e-6f)
        assertEquals("引擎上限", 100f, HtmlView.zoomFactor(0, 500), 0f)
    }

    @Test fun readingPositionsAreKeyedPerDocumentAndBounded() {
        val k1 = ReadingPositions.key("local", "/sdcard/a.pdf")
        assertEquals(k1, ReadingPositions.key("local", "/sdcard/a.pdf"))
        assertNotEquals(k1, ReadingPositions.key("sftp:host", "/sdcard/a.pdf"))
        assertNotEquals(k1, ReadingPositions.key("local", "/sdcard/b.pdf"))
        assertTrue(k1.startsWith(ReadingPositions.PREFIX))
        assertFalse("不把路径明文写进偏好", k1.contains("sdcard"))

        assertEquals(41 to 1000L, ReadingPositions.decode(ReadingPositions.encode(41, 1000L)))
        assertNull(ReadingPositions.decode("garbage"))
        assertNull(ReadingPositions.decode(null))
        assertEquals(7, ReadingPositions.restore(7, 10))
        assertEquals("文件变短了：回到第一页", 0, ReadingPositions.restore(12, 10))
        assertEquals(0, ReadingPositions.restore(-1, 10))

        val entries = (0 until 5).associate { "k$it" to ReadingPositions.encode(it, 100L + it) }
        assertTrue(ReadingPositions.evict(entries, max = 5).isEmpty())
        assertEquals("淘汰最久没读的", listOf("k0", "k1"), ReadingPositions.evict(entries, max = 3))
    }
}
