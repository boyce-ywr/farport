package com.ywr.farport.core.rdp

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

    /** 假的原生加载器：[bundled]/[file] 为 null 表示加载成功，否则抛出这句 UnsatisfiedLinkError。 */
    private class FakeLoader(
        val bundled: String? = null,
        val file: String? = null,
        val versionError: String? = null,
    ) : RdpLibrary.Loader {
        val calls = mutableListOf<String>()
        override fun loadFile(path: String) {
            calls += "file"
            file?.let { throw UnsatisfiedLinkError(it) }
        }
        override fun loadBundled(name: String) {
            calls += "bundled:$name"
            bundled?.let { throw UnsatisfiedLinkError(it) }
        }
        override fun version(): String {
            versionError?.let { throw UnsatisfiedLinkError(it) }
            return "3.34.2"
        }
    }

    private fun failed(st: RdpLibrary.Status): RdpLibrary.Status.Failed {
        assertTrue("应为 Failed：$st", st is RdpLibrary.Status.Failed)
        return st as RdpLibrary.Status.Failed
    }

    // ① 内置 so 可用：首次加载前是 NotLoaded（不是失败），load() 直接 Ready，不需要任何用户操作
    @Test
    fun bundledLibraryLoadsWithoutUserAction() {
        val loader = FakeLoader()
        var scanned = false
        val lib = RdpLibrary(tmp.root, "arm64-v8a", bundledAbis = { scanned = true; setOf("arm64-v8a") }, loader = loader)
        assertEquals(RdpLibrary.Status.NotLoaded, lib.status)
        assertFalse(lib.status is RdpLibrary.Status.Failed)
        val st = lib.load()
        assertEquals(RdpLibrary.Status.Ready("3.34.2", RdpLibrary.SOURCE_APK), st)
        assertEquals(listOf("bundled:waypoint-rdp"), loader.calls)
        assertFalse("成功路径不该去扫 APK", scanned)
        // 已加载：再调不会重复加载
        assertEquals(st, lib.load())
        assertEquals(1, loader.calls.size)
    }

    // ② so 缺失：安装包里没有 lib/<abi>/libwaypoint-rdp.so
    @Test
    fun missingLibrary() {
        val raw = "dlopen failed: library \"libwaypoint-rdp.so\" not found"
        val lib = RdpLibrary(tmp.root, "arm64-v8a", bundledAbis = { emptySet() }, loader = FakeLoader(bundled = raw))
        val f = failed(lib.load())
        assertEquals(RdpLibrary.Problem.Missing, f.problem)
        assertTrue(f.reason, f.reason.contains("没有带") && f.reason.contains("arm64-v8a"))
        assertTrue(f.detail!!.contains(raw))
        // 不知道 APK 内容时，按报错原文也能认出来
        val jvm = RdpLibrary(tmp.newFolder(), "x86_64", loader = FakeLoader(bundled = "no waypoint-rdp in java.library.path"))
        assertEquals(RdpLibrary.Problem.Missing, failed(jvm.load()).problem)
    }

    // ③ ABI 不符：安装包里只有 arm64 的 so，本机是 x86_64
    @Test
    fun abiMismatch() {
        val lib = RdpLibrary(
            tmp.root, "x86_64", deviceAbis = listOf("x86_64", "x86"), bundledAbis = { setOf("arm64-v8a") },
            loader = FakeLoader(bundled = "dlopen failed: library \"libwaypoint-rdp.so\" not found"),
        )
        val f = failed(lib.load())
        assertEquals(RdpLibrary.Problem.AbiMismatch, f.problem)
        assertTrue(f.reason, f.reason.contains("x86_64") && f.reason.contains("架构"))
        // 只有 linker 原文时：「is for EM_AARCH64 instead of EM_X86_64」
        val raw = "dlopen failed: \"/data/app/lib/x86_64/libwaypoint-rdp.so\" is for EM_AARCH64 (183) instead of EM_X86_64 (62)"
        val byMessage = RdpLibrary(tmp.newFolder(), "x86_64", loader = FakeLoader(bundled = raw))
        val g = failed(byMessage.load())
        assertEquals(RdpLibrary.Problem.AbiMismatch, g.problem)
        assertTrue(g.detail!!.contains("EM_AARCH64"))
    }

    // v1.2.0 的真实故障：so 能 dlopen，但 JNI 符号是旧包名，第一次调原生方法就 No implementation found
    @Test
    fun jniMismatchIsAFailureNotNotInstalled() {
        val raw = "No implementation found for java.lang.String com.ywr.farport.core.rdp.RdpNative.nativeVersion() " +
            "(tried Java_com_ywr_farport_core_rdp_RdpNative_nativeVersion and Java_com_ywr_farport_core_rdp_RdpNative_nativeVersion__)"
        val lib = RdpLibrary(tmp.root, "arm64-v8a", bundledAbis = { setOf("arm64-v8a") }, loader = FakeLoader(versionError = raw))
        val f = failed(lib.load())
        assertEquals(RdpLibrary.Problem.Incompatible, f.problem)
        assertTrue(f.reason, f.reason.contains("不匹配") && f.reason.contains("升级应用"))
        assertTrue(f.detail!!.contains("No implementation found"))
        assertFalse(f.reason.contains("No implementation"))
    }

    @Test
    fun otherDlopenErrorsKeepTheRawMessageInDetail() {
        val raw = "dlopen failed: cannot locate symbol \"AHardwareBuffer_lock\" referenced by \"libwaypoint-rdp.so\""
        val lib = RdpLibrary(tmp.root, "arm64-v8a", bundledAbis = { setOf("arm64-v8a") }, loader = FakeLoader(bundled = raw))
        val f = failed(lib.load())
        assertEquals(RdpLibrary.Problem.LoadError, f.problem)
        assertEquals("[apk] $raw", f.detail)
        assertTrue(f.reason.contains("拒绝加载"))
    }

    // ④ 导入的组件包非法：能加载的情况下，导入包坏了要退回 APK 自带的，并记下原因
    @Test
    fun brokenImportedPackFallsBackToBundled() {
        val zip = pack(byteArrayOf(1, 2, 3, 4))
        val lib = RdpLibrary(
            tmp.root, "x86_64", listOf(RdpLibrary.Pack("x86_64", sha(zip), "t", zip.size.toLong())),
            loader = FakeLoader(file = "dlopen failed: file offset for the library is too large"),
        )
        lib.install(zip.inputStream())
        val st = lib.load()
        assertEquals(RdpLibrary.Status.Ready("3.34.2", RdpLibrary.SOURCE_APK), st)
        assertTrue(lib.packError!!.contains("offset"))
    }

    @Test
    fun brokenPackAndBundledBothFailing() {
        val zip = pack(byteArrayOf(5))
        val lib = RdpLibrary(
            tmp.root, "x86_64", listOf(RdpLibrary.Pack("x86_64", sha(zip), "t", 1)), bundledAbis = { emptySet() },
            loader = FakeLoader(file = "bad pack", bundled = "dlopen failed: library \"libwaypoint-rdp.so\" not found"),
        )
        lib.install(zip.inputStream())
        val f = failed(lib.load())
        assertEquals(RdpLibrary.Problem.Missing, f.problem)
        val d = f.detail!!
        assertTrue(d, d.contains("[pack] bad pack") && d.contains("[apk]"))
    }

    @Test
    fun loadedPackReportsPackSource() {
        val zip = pack(byteArrayOf(6))
        val loader = FakeLoader()
        val lib = RdpLibrary(tmp.root, "x86_64", listOf(RdpLibrary.Pack("x86_64", sha(zip), "t", 1)), loader = loader)
        lib.install(zip.inputStream())
        assertEquals(RdpLibrary.SOURCE_PACK, (lib.load() as RdpLibrary.Status.Ready).source)
        assertEquals(listOf("file"), loader.calls)
    }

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
        // 同一个包再导一次（覆盖只读文件）也要成功
        lib.install(zip.inputStream())
        assertTrue(lib.isInstalled)
        lib.uninstall()
        assertFalse(lib.isInstalled)
    }

    private fun rejected(lib: RdpLibrary, zip: ByteArray): IOException {
        try {
            lib.install(zip.inputStream())
        } catch (e: IOException) {
            assertFalse(lib.isInstalled)
            assertFalse("临时文件要清掉", java.io.File(tmp.root, "${lib.abi}/pack.zip.part").exists())
            return e
        }
        fail("应拒绝")
        throw AssertionError()
    }

    @Test
    fun rejectsUnknownPack() {
        val e = rejected(RdpLibrary(tmp.root, "arm64-v8a"), pack(byteArrayOf(1, 2, 3)))
        assertTrue(e.message!!.contains("不认识"))
    }

    @Test
    fun rejectsWrongAbi() {
        val zip = pack(byteArrayOf(9))
        val e = rejected(RdpLibrary(tmp.root, "arm64-v8a", listOf(RdpLibrary.Pack("x86_64", sha(zip), "t", 1))), zip)
        assertTrue(e.message!!.contains("x86_64"))
    }

    @Test
    fun rejectsPackWithoutLibrary() {
        val zip = pack(byteArrayOf(9), name = "evil/../../x.so")
        val e = rejected(RdpLibrary(tmp.root, "x86_64", listOf(RdpLibrary.Pack("x86_64", sha(zip), "t", 1))), zip)
        assertTrue(e.message!!.contains("没有"))
    }

    @Test
    fun rejectsOversizedPack() {
        val big = object : java.io.InputStream() {
            var left = (33L shl 20)
            override fun read(): Int = if (left-- > 0) 0 else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left <= 0) return -1
                val n = minOf(len.toLong(), left).toInt()
                left -= n
                return n
            }
        }
        val lib = RdpLibrary(tmp.root, "x86_64")
        try {
            lib.install(big)
            fail()
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("过大"))
        }
        assertFalse(lib.isInstalled)
    }

    @Test
    fun scansApkForBundledAbis() {
        val apk = tmp.newFile("base.apk")
        ZipOutputStream(apk.outputStream()).use { z ->
            for (n in listOf("lib/arm64-v8a/${RdpLibrary.LIB_FILE}", "lib/x86_64/libother.so", "assets/lib/x86/${RdpLibrary.LIB_FILE}")) {
                z.putNextEntry(ZipEntry(n))
                z.closeEntry()
            }
        }
        val junk = tmp.newFile("broken.apk").apply { writeText("not a zip") }
        assertEquals(setOf("arm64-v8a"), RdpLibrary.bundledAbisIn(listOf(apk, junk, java.io.File(tmp.root, "missing.apk"))))
    }

    @Test
    fun knownPacksCoverBothAbis() {
        assertEquals(setOf("arm64-v8a", "x86_64"), RdpLibrary.KNOWN_PACKS.map { it.abi }.toSet())
        assertTrue(RdpLibrary.KNOWN_PACKS.all { it.sha256.length == 64 })
    }
}

/**
 * JNI 绑定：Kotlin 侧 RdpNative 的类名必须和 so 导出的 `Java_<包>_RdpNative_*` 对上。
 * v1.2.0 就是这里对不上（类改名成 com.ywr.farport…，so 还是 com.ywr.waypoint…），RDP 整个用不了。
 */
class RdpJniBindingTest {
    private val jniDir: java.io.File by lazy {
        generateSequence(java.io.File("").absoluteFile) { it.parentFile }
            .map { java.io.File(it, "third_party/freerdp/jni") }.first { it.isDirectory }
    }

    private fun jniPrefix(name: String) = "Java_" + name.replace("_", "_1").replace('.', '_') + "_"

    @Test
    fun kotlinClassMatchesNativeSymbols() {
        val cls = com.ywr.waypoint.core.rdp.RdpNative::class.java
        val prefix = jniPrefix(cls.name)
        val c = java.io.File(jniDir, "waypoint_rdp.c").readText()
        val macro = Regex("""#define JNI\(ret, name\) JNIEXPORT ret JNICALL (\w+)##name""").find(c)?.groupValues?.get(1)
        assertEquals("waypoint_rdp.c 的 JNI 宏要和 ${cls.name} 一致", prefix, macro)
        val exports = java.io.File(jniDir, "exports.map").readText()
        assertTrue("exports.map 要导出 $prefix*", exports.contains("$prefix*;"))
        // Kotlin 里声明的每个 external 方法，C 侧都要有实现
        val natives = cls.declaredMethods.filter { java.lang.reflect.Modifier.isNative(it.modifiers) }.map { it.name }.toSet()
        assertTrue(natives.isNotEmpty())
        val implemented = Regex("""JNI\(\s*\w+\s*,\s*(\w+)\s*\)""").findAll(c).map { it.groupValues[1] }.toSet()
        assertEquals(natives, natives.intersect(implemented))
    }
}
