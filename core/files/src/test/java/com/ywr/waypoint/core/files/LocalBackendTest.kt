package com.ywr.waypoint.core.files

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class LocalBackendTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var root: String
    private val backend = LocalBackend(stats = NioStatSource)

    @Before fun setUp() {
        root = tmp.root.canonicalPath
    }

    private fun file(rel: String, content: String = "x"): File =
        File(root, rel).apply { parentFile!!.mkdirs(); writeText(content) }

    private fun p(rel: String) = PosixPath.normalize("$root/$rel")

    private inline fun <reified T : Throwable> expect(block: () -> Unit): T {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return e
            throw e
        }
        fail("应当抛 ${T::class.simpleName}")
        throw IllegalStateException()
    }

    @Test fun listReturnsTypesSizesAndModes() {
        file("a.txt", "hello")
        File(root, "sub").mkdir()
        File(root, "空 目录").mkdir()
        file(".hidden", "")
        val byName = backend.list(root).associateBy { it.name }
        assertEquals(setOf("a.txt", "sub", "空 目录", ".hidden"), byName.keys)

        val a = byName.getValue("a.txt")
        assertEquals(FileType.File, a.type)
        assertEquals(5L, a.size)
        assertEquals(p("a.txt"), a.path)
        assertTrue(a.modifiedMillis > 0)
        assertTrue("有读权限位", a.mode and "400".toInt(8) != 0)
        assertNull(a.linkTarget)

        val sub = byName.getValue("sub")
        assertTrue(sub.isDirectory)
        assertEquals("目录大小未知", -1L, sub.size)
        assertTrue(byName.getValue(".hidden").isHidden)
        assertEquals(0L, byName.getValue(".hidden").size)
    }

    @Test fun emptyDirectoryAndRoot() {
        File(root, "empty").mkdir()
        assertTrue(backend.list(p("empty")).isEmpty())
        assertTrue("根目录能列出来", backend.list("/").isNotEmpty())
        assertEquals("/", backend.stat("/").name)
        assertTrue(backend.stat("/").isDirectory)
    }

    @Test fun symlinks() {
        file("target.txt", "12345")
        File(root, "dir").mkdir()
        Files.createSymbolicLink(File(root, "link-file").toPath(), File(root, "target.txt").toPath())
        Files.createSymbolicLink(File(root, "link-dir").toPath(), File(root, "dir").toPath())
        Files.createSymbolicLink(File(root, "dangling").toPath(), File(root, "nope").toPath())
        val byName = backend.list(root).associateBy { it.name }

        val lf = byName.getValue("link-file")
        assertTrue(lf.isSymlink)
        assertEquals(p("target.txt"), lf.linkTarget)
        assertEquals("类型和大小跟随链接", FileType.File, lf.type)
        assertEquals(5L, lf.size)

        val ld = byName.getValue("link-dir")
        assertTrue(ld.isSymlink && ld.isDirectory)

        val dg = byName.getValue("dangling")
        assertTrue(dg.isSymlink)
        assertEquals(FileType.Other, dg.type)
        assertEquals(p("nope"), dg.linkTarget)
        assertEquals(FileType.Other, backend.stat(p("dangling")).type)
    }

    @Test fun missingAndNotADirectory() {
        expect<FileBackendException.NotFound> { backend.list(p("nope")) }
        expect<FileBackendException.NotFound> { backend.stat(p("nope")) }
        expect<FileBackendException.NotFound> { backend.openRead(p("nope")) }
        expect<FileBackendException.NotFound> { backend.delete(p("nope")) }
        file("f.txt")
        val e = expect<FileBackendException> { backend.list(p("f.txt")) }
        assertTrue(e.message, e.message!!.contains("不是文件夹"))
        assertFalse(backend.exists(p("nope")))
        assertTrue(backend.exists(p("f.txt")))
    }

    @Test fun readWriteAppendAndOffset() {
        val path = p("out.bin")
        backend.openWrite(path).use { it.write("hello".toByteArray()) }
        backend.openWrite(path, append = true).use { it.write(" world".toByteArray()) }
        assertEquals("hello world", backend.openRead(path).use { it.readBytes().decodeToString() })
        assertEquals("world", backend.openRead(path, offset = 6).use { it.readBytes().decodeToString() })
        backend.openWrite(path).use { it.write("x".toByteArray()) } // 截断
        assertEquals(1L, backend.stat(path).size)
        expect<FileBackendException.NotFound> { backend.openWrite(p("no/such/dir/f")) }
    }

    @Test fun randomReader() {
        val data = ByteArray(100_000) { (it * 31).toByte() }
        File(root, "big.bin").writeBytes(data)
        backend.openRandom(p("big.bin")).use { r ->
            assertEquals(100_000L, r.size)
            val buf = ByteArray(1000)
            assertEquals(1000, r.readFully(54_321, buf, 0, 1000))
            assertArrayEquals(data.copyOfRange(54_321, 55_321), buf)
            assertEquals("跨文件尾只读到剩下的", 10, r.readFully(99_990, buf, 0, 1000))
            assertEquals(-1, r.read(100_000, buf, 0, 10))
            assertEquals(0, r.readFully(200_000, buf, 0, 10))
        }
    }

    @Test fun renameRules() {
        file("a.txt")
        file("b.txt")
        assertEquals(p("c.txt"), backend.rename(p("a.txt"), "c.txt"))
        assertFalse(File(root, "a.txt").exists())
        expect<FileBackendException.AlreadyExists> { backend.rename(p("c.txt"), "b.txt") }
        expect<FileBackendException> { backend.rename(p("c.txt"), "x/y") }
        expect<FileBackendException> { backend.rename(p("c.txt"), "..") }
        expect<FileBackendException.NotFound> { backend.rename(p("gone"), "z") }
        assertEquals("改成同名是 no-op", p("c.txt"), backend.rename(p("c.txt"), "c.txt"))
        assertEquals(p("C.TXT"), backend.rename(p("c.txt"), "C.TXT"))
        assertTrue(File(root, "C.TXT").exists())
    }

    @Test fun createDirectory() {
        assertEquals(p("新建"), backend.createDirectory(root, "新建"))
        assertTrue(File(root, "新建").isDirectory)
        expect<FileBackendException.AlreadyExists> { backend.createDirectory(root, "新建") }
        expect<FileBackendException.NotFound> { backend.createDirectory(p("missing"), "x") }
        expect<FileBackendException> { backend.createDirectory(root, "a/b") }
    }

    @Test fun deleteIsRecursiveAndNeverFollowsSymlinks() {
        file("keep/precious.txt", "do not delete")
        file("victim/inner/deep.txt")
        Files.createSymbolicLink(File(root, "victim/link-to-keep").toPath(), File(root, "keep").toPath())
        Files.createSymbolicLink(File(root, "victim/inner/link-file").toPath(), File(root, "keep/precious.txt").toPath())

        val seen = ArrayList<String>()
        backend.delete(p("victim"), object : OpMonitor {
            override val cancelled = false
            override fun onItem(path: String) { seen += path }
        })
        assertFalse(File(root, "victim").exists())
        assertEquals("链接指向的内容必须原样保留", "do not delete", File(root, "keep/precious.txt").readText())
        assertTrue(seen.any { it.endsWith("deep.txt") })

        // 直接删一个指向目录的链接：只删链接
        Files.createSymbolicLink(File(root, "lnk").toPath(), File(root, "keep").toPath())
        backend.delete(p("lnk"))
        assertTrue(File(root, "keep/precious.txt").exists())
        expect<FileBackendException> { backend.delete("/") }
    }

    @Test fun cancelledDeleteStopsEarly() {
        repeat(20) { file("d/f$it") }
        var items = 0
        val m = object : OpMonitor {
            override val cancelled: Boolean get() = items >= 5
            override fun onItem(path: String) { items++ }
        }
        expect<OperationCancelledException> { backend.delete(p("d"), m) }
        assertTrue("取消后还留着没删完的", File(root, "d").list()!!.isNotEmpty())
    }

    @Test fun copyTreeAndGuards() {
        file("src/a.txt", "A")
        file("src/sub/b.txt", "BB")
        File(root, "src/empty").mkdir()
        File(root, "dst").mkdir()
        var bytes = 0L
        val m = object : OpMonitor {
            override val cancelled = false
            override fun onBytes(delta: Long) { bytes += delta }
        }
        assertEquals(p("dst/copy"), backend.copy(p("src"), p("dst"), "copy", m))
        assertEquals("A", File(root, "dst/copy/a.txt").readText())
        assertEquals("BB", File(root, "dst/copy/sub/b.txt").readText())
        assertTrue(File(root, "dst/copy/empty").isDirectory)
        assertEquals(3L, bytes)
        assertEquals("保留修改时间", File(root, "src/a.txt").lastModified(), File(root, "dst/copy/a.txt").lastModified())

        expect<FileBackendException.AlreadyExists> { backend.copy(p("src"), p("dst"), "copy") }
        val e = expect<FileBackendException> { backend.copy(p("src"), p("src/sub"), "self") }
        assertTrue(e.message!!.contains("自己里面"))
        expect<FileBackendException.NotFound> { backend.copy(p("nope"), p("dst"), "x") }
    }

    @Test fun move() {
        file("m/a.txt", "A")
        File(root, "to").mkdir()
        assertEquals(p("to/renamed"), backend.move(p("m"), p("to"), "renamed"))
        assertFalse(File(root, "m").exists())
        assertEquals("A", File(root, "to/renamed/a.txt").readText())
        file("x.txt")
        expect<FileBackendException.AlreadyExists> { backend.move(p("x.txt"), p("to"), "renamed") }
        expect<FileBackendException> { backend.move(p("to"), p("to/renamed"), "loop") }
        assertEquals("移到原位是 no-op", p("x.txt"), backend.move(p("x.txt"), root, "x.txt"))
    }

    @Test fun search() {
        file("docs/Report-2026.pdf")
        file("docs/deep/a/b/report_draft.txt")
        file("docs/.secret/report.key")
        file("other/readme.md")
        Files.createSymbolicLink(File(root, "docs/loop").toPath(), File(root, "docs").toPath())

        fun find(q: SearchQuery): List<String> {
            val out = ArrayList<String>()
            backend.search(root, q) { out += it.name; true }
            return out
        }
        assertEquals(listOf("Report-2026.pdf", "report_draft.txt"), find(SearchQuery("report")))
        assertEquals(
            setOf("Report-2026.pdf", "report_draft.txt", "report.key"),
            find(SearchQuery("report", includeHidden = true)).toSet(),
        )
        assertEquals(listOf("report_draft.txt"), find(SearchQuery("*.txt")))
        assertEquals(listOf("readme.md"), find(SearchQuery("read??.md")))
        assertEquals("深度限制", listOf("Report-2026.pdf"), find(SearchQuery("report", maxDepth = 1)))
        assertTrue(find(SearchQuery("zzz")).isEmpty())

        // onMatch 返回 false 立即停
        var n = 0
        backend.search(root, SearchQuery("report")) { n++; false }
        assertEquals(1, n)
    }

    @Test fun searchHonoursCancel() {
        file("a/b/c.txt")
        val m = object : OpMonitor {
            override val cancelled = true
        }
        expect<OperationCancelledException> { backend.search(root, SearchQuery("c"), m) { true } }
    }

    @Test fun spaceAndLocalFile() {
        val s = backend.space(root)
        assertNotNull(s)
        assertTrue(s!!.totalBytes >= s.freeBytes && s.freeBytes >= 0)
        assertEquals(s.totalBytes - s.freeBytes, s.usedBytes)
        assertEquals(File(root, "a"), backend.localFile(p("a")))
    }

    @Test fun unusualNames() {
        val names = listOf("空格 name.txt", "中文文件名.md", "quote'\"double.txt", "#hash&amp;.txt", "emoji-😀.txt", "-dash", "a\nb")
        names.forEach { file(it, it) }
        val listed = backend.list(root).associateBy { it.name }
        for (n in names) {
            val e = listed[n] ?: error("缺少 $n")
            assertEquals(n, backend.openRead(e.path).use { it.readBytes().decodeToString() })
            assertEquals(n, backend.stat(e.path).name)
        }
    }

    @Test fun tenThousandEntries() {
        val dir = File(root, "many").apply { mkdir() }
        repeat(10_000) { File(dir, "file_%05d.txt".format(it)).createNewFile() }
        val t0 = System.nanoTime()
        val entries = backend.list(dir.path)
        val listMs = (System.nanoTime() - t0) / 1_000_000
        val t1 = System.nanoTime()
        val sorted = FileSorter.arrange(entries, SortSpec())
        val sortMs = (System.nanoTime() - t1) / 1_000_000
        assertEquals(10_000, sorted.size)
        assertEquals("file_00000.txt", sorted.first().name)
        println("LocalBackend 1 万条目（JVM）：list $listMs ms，sort $sortMs ms")
        assertTrue("list $listMs ms", listMs < 5_000)
    }
}
