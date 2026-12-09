package com.ywr.farport.core.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** 给同一个 LocalBackend 换个 id，用来走「跨后端」的流式复制路径。 */
private class Aliased(private val inner: FileBackend, override val id: String) : FileBackend by inner

private inline fun <reified T : Throwable> expectThrows(block: () -> Unit): T {
    try {
        block()
    } catch (e: Throwable) {
        if (e is T) return e
        throw e
    }
    fail("应当抛 ${T::class.simpleName}")
    throw IllegalStateException()
}

class FileTransferTest {
    @get:Rule val tmp = TemporaryFolder()
    private val local = LocalBackend(stats = NioStatSource)
    private val other: FileBackend = Aliased(LocalBackend(stats = NioStatSource), "other")
    private lateinit var a: File
    private lateinit var b: File

    @Before fun setUp() {
        a = tmp.newFolder("a").canonicalFile
        b = tmp.newFolder("b").canonicalFile
    }

    private fun write(f: File, s: String) = f.apply { parentFile!!.mkdirs(); writeText(s) }
    private fun entries(vararg names: String) = names.map { local.stat(File(a, it).path) }

    @Test fun measure() {
        write(File(a, "t/1.txt"), "12345")
        write(File(a, "t/d/2.txt"), "123")
        File(a, "t/empty").mkdir()
        val t = FileTransfer.measure(local, entries("t"))
        assertEquals(2, t.files)
        assertEquals(3, t.directories)
        assertEquals(8L, t.bytes)
    }

    @Test fun conflictPolicies() {
        write(File(a, "f.txt"), "new")
        write(File(b, "f.txt"), "old")

        val skipped = FileTransfer.copy(local, entries("f.txt"), other, b.path, ConflictPolicy.Skip)
        assertEquals(0, skipped.copiedFiles)
        assertEquals(1, skipped.skipped.size)
        assertEquals("old", File(b, "f.txt").readText())

        FileTransfer.copy(local, entries("f.txt"), other, b.path, ConflictPolicy.KeepBoth)
        assertEquals("old", File(b, "f.txt").readText())
        assertEquals("new", File(b, "f (1).txt").readText())
        FileTransfer.copy(local, entries("f.txt"), other, b.path, ConflictPolicy.KeepBoth)
        assertEquals("new", File(b, "f (2).txt").readText())

        FileTransfer.copy(local, entries("f.txt"), other, b.path, ConflictPolicy.Overwrite)
        assertEquals("new", File(b, "f.txt").readText())
    }

    @Test fun directoriesMergeOnOverwriteAndSkipKeepsExistingFiles() {
        write(File(a, "d/same.txt"), "from-a")
        write(File(a, "d/only-a.txt"), "a")
        write(File(b, "d/same.txt"), "from-b")
        write(File(b, "d/only-b.txt"), "b")
        FileTransfer.copy(local, entries("d"), other, b.path, ConflictPolicy.Overwrite)
        assertEquals("from-a", File(b, "d/same.txt").readText())
        assertEquals("a", File(b, "d/only-a.txt").readText())
        assertEquals("合并而不是替换整个目录", "b", File(b, "d/only-b.txt").readText())
    }

    @Test fun caseInsensitiveConflictDetection() {
        write(File(a, "Photo.JPG"), "new")
        write(File(b, "photo.jpg"), "old")
        FileTransfer.copy(local, entries("Photo.JPG"), other, b.path, ConflictPolicy.KeepBoth)
        assertEquals("外置存储大小写不敏感：按重名处理", "new", File(b, "Photo (1).JPG").readText())
    }

    @Test fun sameBackendCopyIntoSameDirectoryKeepsBoth() {
        write(File(a, "f.txt"), "x")
        write(File(a, "dir/in.txt"), "y")
        FileTransfer.copy(local, entries("f.txt", "dir"), local, a.path, ConflictPolicy.KeepBoth)
        assertEquals("x", File(a, "f (1).txt").readText())
        assertEquals("y", File(a, "dir (1)/in.txt").readText())
    }

    @Test fun copyingFolderIntoItselfIsRejected() {
        write(File(a, "d/sub/x"), "x")
        val e = expectThrows<FileBackendException> { FileTransfer.copy(local, entries("d"), local, File(a, "d/sub").path) }
        assertTrue(e.message!!.contains("自己里面"))
        expectThrows<FileBackendException> { FileTransfer.move(local, entries("d"), local, File(a, "d/sub").path) }
    }

    @Test fun moveSameBackendAndAcross() {
        write(File(a, "m1.txt"), "1")
        write(File(a, "tree/x/y.txt"), "2")
        FileTransfer.move(local, entries("m1.txt", "tree"), local, b.path)
        assertFalse(File(a, "m1.txt").exists())
        assertFalse(File(a, "tree").exists())
        assertEquals("2", File(b, "tree/x/y.txt").readText())

        write(File(a, "m2.txt"), "3")
        FileTransfer.move(local, entries("m2.txt"), other, b.path)
        assertFalse("跨后端移动：复制成功后删源", File(a, "m2.txt").exists())
        assertEquals("3", File(b, "m2.txt").readText())

        // 移到原地：什么都不做
        write(File(a, "stay.txt"), "s")
        FileTransfer.move(local, entries("stay.txt"), local, a.path)
        assertEquals("s", File(a, "stay.txt").readText())
        assertFalse(File(a, "stay (1).txt").exists())
    }

    @Test fun moveWithSkipKeepsSource() {
        write(File(a, "k.txt"), "src")
        write(File(b, "k.txt"), "dst")
        val r = FileTransfer.move(local, entries("k.txt"), other, b.path, ConflictPolicy.Skip)
        assertEquals(1, r.skipped.size)
        assertEquals("被跳过的源文件不能删", "src", File(a, "k.txt").readText())
        assertEquals("dst", File(b, "k.txt").readText())
    }

    @Test fun failedStreamCopyLeavesNoPartialFile() {
        write(File(a, "big.bin"), "x".repeat(1_000_000))
        // 目标后端写到一半报错
        val failing = object : FileBackend by other {
            override fun openWrite(path: String, append: Boolean): OutputStream {
                val real = other.openWrite(path, append)
                return object : OutputStream() {
                    var n = 0
                    override fun write(b: Int) = real.write(b)
                    override fun write(buf: ByteArray, off: Int, len: Int) {
                        n += len
                        if (n > 300_000) throw FileBackendException.Failed("磁盘满了")
                        real.write(buf, off, len)
                    }
                    override fun close() = real.close()
                }
            }
        }
        expectThrows<FileBackendException> { FileTransfer.copy(local, entries("big.bin"), failing, b.path) }
        assertFalse(File(b, "big.bin").exists())
    }

    @Test fun symlinkedDirectoriesAreNotFollowed() {
        write(File(a, "real/f.txt"), "f")
        java.nio.file.Files.createSymbolicLink(File(a, "real/loop").toPath(), a.toPath())
        val r = FileTransfer.copy(local, entries("real"), other, b.path)
        assertEquals(1, r.copiedFiles)
        assertEquals(1, r.skipped.size)
        assertFalse(File(b, "real/loop").exists())
    }
}

class ZipArchiveTest {
    @get:Rule val tmp = TemporaryFolder()
    private val local = LocalBackend(stats = NioStatSource)

    private fun zip(name: String, charset: Charset = Charsets.UTF_8, build: ZipOutputStream.() -> Unit): File =
        tmp.newFile(name).also { f -> ZipOutputStream(f.outputStream(), charset).use(build) }

    private fun ZipOutputStream.file(name: String, content: String) {
        putNextEntry(ZipEntry(name).apply { time = 1_700_000_000_000L })
        write(content.toByteArray())
        closeEntry()
    }

    @Test fun sameNameFileAndDirectoryListedOnce() {
        // 包里同时有文件 `a` 和 `a/…`、目录项 `c/` 和文件 `c`：以前同一层会出现两个 `/a`、两个 `/c`，
        // 压缩包浏览的 LazyColumn 会因为 key 重复崩掉
        val f = zip("clash.zip") {
            file("a", "file-a")
            file("a/inner.txt", "1")
            putNextEntry(ZipEntry("c/")); closeEntry()
            file("c", "file-c")
            file("C", "upper") // 大小写不同的是另一个条目
        }
        ZipArchive.open(f).use { z ->
            val top = z.list("/")
            assertEquals(listOf("/C", "/a", "/c"), top.map { it.path }.sorted())
            assertEquals(top.size, FileListing.lazyKeys(top).toSet().size)
            // 先到先得：`a` 是文件，`c` 是目录
            assertFalse(top.first { it.path == "/a" }.isDirectory)
            assertTrue(top.first { it.path == "/c" }.isDirectory)
            assertEquals(listOf("/a/inner.txt"), z.list("/a").map { it.path })
        }
    }

    @Test fun listsVirtualDirectoryTree() {
        val f = zip("a.zip") {
            file("readme.txt", "hi")
            putNextEntry(ZipEntry("explicit/")); closeEntry()
            file("explicit/in.txt", "1")
            file("implied/deep/leaf.txt", "22") // 没有显式的目录条目
        }
        ZipArchive.open(f).use { z ->
            assertEquals(3, z.fileCount)
            assertEquals(5L, z.totalUncompressedBytes)
            val top = z.list("/").associateBy { it.name }
            assertEquals(setOf("readme.txt", "explicit", "implied"), top.keys)
            assertEquals(2L, top.getValue("readme.txt").size)
            assertTrue(top.getValue("explicit").isDirectory)
            assertTrue("缺失的上级目录被补出来", top.getValue("implied").isDirectory)
            assertEquals(listOf("/implied/deep"), z.list("/implied").map { it.path })
            assertEquals(listOf("leaf.txt"), z.list("/implied/deep/").map { it.name })
            assertEquals("22", z.open("/implied/deep/leaf.txt").use { it.readBytes().decodeToString() })
            assertTrue(top.getValue("readme.txt").modifiedMillis > 0)
            expectThrows<FileBackendException.NotFound> { z.list("/nope") }
            expectThrows<FileBackendException.NotFound> { z.open("/explicit") }
        }
    }

    @Test fun emptyZip() {
        val f = zip("empty.zip") {}
        ZipArchive.open(f).use { z ->
            assertEquals(0, z.fileCount)
            assertTrue(z.list("/").isEmpty())
            assertEquals(0, z.extract(local, tmp.newFolder("out0").path))
        }
    }

    @Test fun gbkFileNamesFromOldWindowsArchives() {
        // 不带 UTF-8 标志、文件名按 GBK 编码：UTF-8 解不开，要自动退到 GBK
        val gbk = Charset.forName("GBK")
        val f = zip("gbk.zip", gbk) {
            file("中文目录/说明文档.txt", "内容")
        }
        ZipArchive.open(f).use { z ->
            assertEquals(gbk, z.nameCharset)
            assertEquals(listOf("中文目录"), z.list("/").map { it.name })
            assertEquals(listOf("说明文档.txt"), z.list("/中文目录").map { it.name })
        }
    }

    @Test fun zipSlipEntriesAreDropped() {
        val f = zip("evil.zip") {
            file("../../escape.txt", "x")
            file("/abs.txt", "x")
            file("ok/../../up.txt", "x")
            file("C:\\windows\\evil.txt", "x")
            file("good.txt", "fine")
            file("./dot/./norm.txt", "n")
        }
        ZipArchive.open(f).use { z ->
            assertEquals(4, z.unsafeEntries)
            assertEquals(setOf("good.txt", "dot"), z.list("/").map { it.name }.toSet())
            val out = tmp.newFolder("slip")
            assertEquals(2, z.extract(local, out.path))
            assertEquals("fine", File(out, "good.txt").readText())
            assertEquals("n", File(out, "dot/norm.txt").readText())
            assertEquals("解压目录之外什么都没写", setOf("good.txt", "dot"), out.list()!!.toSet())
        }
        assertEquals("/a/b", ZipArchive.safePath("a\\b"))
        assertEquals(null, ZipArchive.safePath("a/../b"))
    }

    @Test fun extractWholeSubtreeAndSingleEntry() {
        val f = zip("x.zip") {
            file("top.txt", "T")
            file("dir/a.txt", "A")
            file("dir/sub/b.txt", "B")
        }
        ZipArchive.open(f).use { z ->
            val out = tmp.newFolder("out")
            var bytes = 0L
            val m = object : OpMonitor {
                override val cancelled = false
                override fun onBytes(delta: Long) { bytes += delta }
            }
            assertEquals(3, z.extract(local, out.path, monitor = m))
            assertEquals(3L, bytes)
            assertEquals("B", File(out, "dir/sub/b.txt").readText())
            assertEquals(1_700_000_000_000L / 2000, File(out, "top.txt").lastModified() / 2000) // zip 时间精度 2 秒

            val sub = tmp.newFolder("sub")
            assertEquals(2, z.extract(local, sub.path, from = "/dir"))
            assertEquals(setOf("a.txt", "sub"), sub.list()!!.toSet())

            val one = tmp.newFolder("one")
            assertEquals(1, z.extract(local, one.path, from = "/dir/sub/b.txt"))
            assertEquals("B", File(one, "b.txt").readText())
        }
    }

    @Test fun extractConflictPolicies() {
        val f = zip("c.zip") { file("f.txt", "zip") }
        val out = tmp.newFolder("c")
        File(out, "f.txt").writeText("disk")
        ZipArchive.open(f).use { z ->
            assertEquals(0, z.extract(local, out.path, policy = ConflictPolicy.Skip))
            assertEquals("disk", File(out, "f.txt").readText())
            assertEquals(1, z.extract(local, out.path, policy = ConflictPolicy.KeepBoth))
            assertEquals("zip", File(out, "f (1).txt").readText())
            assertEquals(1, z.extract(local, out.path, policy = ConflictPolicy.Overwrite))
            assertEquals("zip", File(out, "f.txt").readText())
        }
    }

    @Test fun cancelledExtractRemovesPartialFile() {
        val f = zip("big.zip") { file("big.txt", "y".repeat(2_000_000)) }
        val out = tmp.newFolder("cx")
        var bytes = 0L
        val m = object : OpMonitor {
            override val cancelled: Boolean get() = bytes > 200_000
            override fun onBytes(delta: Long) { bytes += delta }
        }
        ZipArchive.open(f).use { z -> expectThrows<OperationCancelledException> { z.extract(local, out.path, monitor = m) } }
        assertFalse(File(out, "big.txt").exists())
    }

    @Test fun largeEntryIsStreamedNotLoaded() {
        // 64 MB 的条目（高度可压缩）：能流式读完，且列目录时不触碰数据
        val f = tmp.newFile("large.zip")
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("zeros.bin"))
            val block = ByteArray(1 shl 20)
            repeat(64) { z.write(block) }
            z.closeEntry()
        }
        assertTrue("压缩包本身很小", f.length() < 1_000_000)
        ZipArchive.open(f).use { z ->
            assertEquals(64L shl 20, z.list("/").single().size)
            var total = 0L
            z.open("/zeros.bin").use { input: InputStream ->
                val buf = ByteArray(65536)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                }
            }
            assertEquals(64L shl 20, total)
        }
    }

    @Test fun notAZip() {
        val f = tmp.newFile("fake.zip").apply { writeText("this is not a zip") }
        val e = expectThrows<FileBackendException> { ZipArchive.open(f) }
        assertTrue(e.message!!.contains("不是有效的 zip"))
    }

    @Test fun compressRoundTrip() {
        val src = tmp.newFolder("src").canonicalFile
        File(src, "一.txt").writeText("one")
        File(src, "dir/sub").mkdirs()
        File(src, "dir/two.txt").writeText("two")
        File(src, "dir/sub/three.txt").writeText("three")
        File(src, "dir/empty").mkdir()
        val target = File(tmp.root.canonicalFile, "packed.zip").path
        val picked = listOf(local.stat(File(src, "一.txt").path), local.stat(File(src, "dir").path))
        assertEquals(3, ZipArchive.compress(local, picked, local, target))

        ZipFile(target).use { z ->
            val names = z.entries().toList().map { it.name }.toSet()
            assertEquals(setOf("一.txt", "dir/", "dir/two.txt", "dir/sub/", "dir/sub/three.txt", "dir/empty/"), names)
        }
        ZipArchive.open(File(target)).use { z ->
            val out = tmp.newFolder("unpacked")
            assertEquals(3, z.extract(local, out.path))
            assertEquals("three", File(out, "dir/sub/three.txt").readText())
            assertTrue("空目录也保留", File(out, "dir/empty").isDirectory)
        }
    }

    @Test fun cancelledCompressRemovesTarget() {
        val src = tmp.newFolder("cs").canonicalFile
        File(src, "a.bin").writeBytes(ByteArray(3_000_000) { it.toByte() })
        val target = File(tmp.root.canonicalFile, "cancel.zip").path
        var bytes = 0L
        val m = object : OpMonitor {
            override val cancelled: Boolean get() = bytes > 100_000
            override fun onBytes(delta: Long) { bytes += delta }
        }
        expectThrows<OperationCancelledException> {
            ZipArchive.compress(local, listOf(local.stat(File(src, "a.bin").path)), local, target, m)
        }
        assertFalse(File(target).exists())
    }
}
