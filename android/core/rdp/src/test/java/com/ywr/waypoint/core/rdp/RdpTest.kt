package com.ywr.waypoint.core.rdp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RdpArgsTest {
    @Test
    fun minimal() {
        val args = RdpArgs.build(RdpConfig(host = "10.0.0.5"))
        assertEquals("/v:10.0.0.5", args[0])
        assertTrue("/port:3389" in args)
        assertTrue("/size:1920x1080" in args)
        assertTrue("/bpp:32" in args)
        assertTrue("+clipboard" in args)
        assertTrue("/gfx:small-cache" in args)
        assertFalse(args.any { it.startsWith("/u:") || it.startsWith("/d:") || it.startsWith("/sec:") || it.startsWith("/scale-desktop") })
        // 参数里永远没有密码
        assertFalse(args.any { it.startsWith("/p:") })
    }

    @Test
    fun full() {
        val args = RdpArgs.build(
            RdpConfig(
                host = "127.0.0.1", port = 40123, username = "ywr", domain = "CORP", width = 2561, height = 1440,
                scalePercent = 150, security = RdpSecurity.Nla, colorDepth = 16, clipboard = false, serverName = "win11.lan",
            ),
        )
        assertTrue("/port:40123" in args)
        assertTrue("/u:ywr" in args)
        assertTrue("/d:CORP" in args)
        assertTrue("/size:2560x1440" in args) // 宽度修成偶数
        assertTrue("/scale-desktop:150" in args)
        assertTrue("/sec:nla" in args)
        assertTrue("/bpp:16" in args)
        assertTrue("-clipboard" in args)
        assertTrue("/server-name:win11.lan" in args)
        assertTrue("/gfx:small-cache" in args)
        assertFalse(RdpArgs.build(RdpConfig(host = "h", graphicsPipeline = false)).any { it.contains("gfx") })
    }

    @Test
    fun clampsAndValidates() {
        val args = RdpArgs.build(RdpConfig(host = "h", width = 50, height = 99999, scalePercent = 900, colorDepth = 7))
        assertTrue("/size:200x8192" in args)
        assertTrue("/scale-desktop:500" in args)
        assertTrue("/bpp:32" in args)
        try {
            RdpArgs.build(RdpConfig(host = " "))
            fail()
        } catch (_: IllegalArgumentException) {
        }
        try {
            RdpArgs.build(RdpConfig(host = "h", port = 0))
            fail()
        } catch (_: IllegalArgumentException) {
        }
        // serverName 与 host 相同就不加
        assertFalse(RdpArgs.build(RdpConfig(host = "a", serverName = "a")).any { it.startsWith("/server-name") })
    }

    @Test
    fun errors() {
        assertTrue(RdpErrors.isAuthFailure(RdpErrors.LOGON_FAILURE))
        assertFalse(RdpErrors.isAuthFailure((2 shl 16) or 0x06))
        assertEquals("找不到主机", RdpErrors.describe((2 shl 16) or 0x05, "x"))
        assertEquals("被另一个连接顶掉了", RdpErrors.describe((1 shl 16) or 0x05, null))
        assertEquals("raw message", RdpErrors.describe(0x7777, "raw message"))
        assertTrue(RdpErrors.describe(0x7777, null).contains("0x7777"))
    }
}

class RdpInputTest {
    @Test
    fun pointerEvents() {
        // 只移动
        assertEquals(listOf(RdpInput.PTR_MOVE), RdpInput.pointerEvents(0, 0, true))
        // 原地按下左键：不发 MOVE
        assertEquals(listOf(RdpInput.PTR_BUTTON1 or RdpInput.PTR_DOWN), RdpInput.pointerEvents(0, 1, false))
        // 移动并抬起左键、按下右键
        assertEquals(
            listOf(RdpInput.PTR_MOVE, RdpInput.PTR_BUTTON1, RdpInput.PTR_BUTTON2 or RdpInput.PTR_DOWN),
            RdpInput.pointerEvents(RdpInput.BUTTON_LEFT, RdpInput.BUTTON_RIGHT, true),
        )
        assertEquals(listOf(RdpInput.PTR_BUTTON3 or RdpInput.PTR_DOWN), RdpInput.pointerEvents(0, RdpInput.BUTTON_MIDDLE, false))
    }

    @Test
    fun wheel() {
        assertEquals(listOf(0x0278, 0x0278), RdpInput.wheel(2))
        assertEquals(listOf(0x0388), RdpInput.wheel(-1))
        assertEquals(listOf(0x0478), RdpInput.wheel(1, horizontal = true))
        assertTrue(RdpInput.wheel(0).isEmpty())
    }

    @Test
    fun keys() {
        assertEquals(RdpInput.Key.Scancode(0x1C), RdpInput.key(0xFF0D, false))
        assertEquals(RdpInput.Key.Scancode(0x4B or RdpInput.EXTENDED), RdpInput.key(0xFF51, false))
        assertEquals(RdpInput.Key.Scancode(0x3B), RdpInput.key(0xFFBE, false)) // F1
        assertEquals(RdpInput.Key.Scancode(0x44), RdpInput.key(0xFFC7, false)) // F10
        assertEquals(RdpInput.Key.Scancode(0x58), RdpInput.key(0xFFC9, false)) // F12
        assertEquals(RdpInput.Key.Scancode(0x5B or RdpInput.EXTENDED), RdpInput.key(0xFFEB, false)) // Win
        // 普通输入走 Unicode
        assertEquals(RdpInput.Key.Unicode('a'.code), RdpInput.key('a'.code, false))
        assertEquals(RdpInput.Key.Unicode(0x4E2D), RdpInput.key(0x01004E2D, false))
        // 按着 Ctrl 时 ASCII 走扫描码（Ctrl+C）
        assertEquals(RdpInput.Key.Scancode(0x2E), RdpInput.key('c'.code, true))
        assertEquals(RdpInput.Key.Scancode(0x2E, needsShift = true), RdpInput.key('C'.code, true))
        assertEquals(RdpInput.Key.Scancode(0x02, needsShift = true), RdpInput.key('!'.code, true))
        assertEquals(RdpInput.Key.Scancode(0x39), RdpInput.key(' '.code, false))
        assertEquals(null, RdpInput.key(0xFE03, false))
    }

    @Test
    fun surrogates() {
        assertEquals(listOf(0x4E2D), RdpInput.utf16(0x4E2D).toList())
        assertEquals(listOf(0xD83D, 0xDE00), RdpInput.utf16(0x1F600).toList())
    }
}

class RdpLibraryTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun pack(content: ByteArray, name: String = RdpLibrary.LIB_FILE): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            z.putNextEntry(ZipEntry(name))
            z.write(content)
            z.closeEntry()
        }
        return bos.toByteArray()
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Test
    fun installsOnlyKnownPacks() {
        val zip = pack(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
        val lib = RdpLibrary(tmp.root, "x86_64", listOf(RdpLibrary.Pack("x86_64", sha(zip), "test", zip.size.toLong())))
        assertFalse(lib.isInstalled)
        val p = lib.install(zip.inputStream())
        assertEquals("test", p.freerdp)
        assertTrue(lib.isInstalled)
        val so = java.io.File(tmp.root, "x86_64/${RdpLibrary.LIB_FILE}")
        assertEquals(4L, so.length())
        assertFalse(so.canWrite())
        lib.uninstall()
        assertFalse(lib.isInstalled)
    }

    @Test
    fun rejectsUnknownPack() {
        val lib = RdpLibrary(tmp.root, "arm64-v8a")
        try {
            lib.install(pack(byteArrayOf(1, 2, 3)).inputStream())
            fail()
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("不认识"))
        }
        assertFalse(lib.isInstalled)
    }

    @Test
    fun rejectsWrongAbi() {
        val zip = pack(byteArrayOf(9))
        val lib = RdpLibrary(tmp.root, "arm64-v8a", listOf(RdpLibrary.Pack("x86_64", sha(zip), "t", 1)))
        try {
            lib.install(zip.inputStream())
            fail()
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("x86_64"))
        }
    }

    @Test
    fun rejectsPackWithoutLibrary() {
        val zip = pack(byteArrayOf(9), name = "evil/../../x.so")
        val lib = RdpLibrary(tmp.root, "x86_64", listOf(RdpLibrary.Pack("x86_64", sha(zip), "t", 1)))
        try {
            lib.install(zip.inputStream())
            fail()
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("没有"))
        }
    }

    @Test
    fun knownPacksCoverBothAbis() {
        assertEquals(setOf("arm64-v8a", "x86_64"), RdpLibrary.KNOWN_PACKS.map { it.abi }.toSet())
        assertTrue(RdpLibrary.KNOWN_PACKS.all { it.sha256.length == 64 })
    }
}
