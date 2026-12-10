package com.ywr.farport.core.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** 终端附件：上传路径生成与去重续号、校验、失败不插入路径、进度聚合、正在上传。 */
class AttachmentsTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var home: String
    private lateinit var backend: LocalBackend

    @Before fun setUp() {
        home = tmp.root.canonicalPath
        backend = LocalBackend(home = home, stats = NioStatSource)
    }

    private fun src(name: String, bytes: ByteArray, size: Long = bytes.size.toLong()) = UploadSource(name, size) { ByteArrayInputStream(bytes) }

    // ── 路径 ──

    @Test fun `上传目录：默认、波浪号、相对、绝对`() {
        assertEquals("/home/u/.farport/uploads", UploadPaths.resolveDir("", "/home/u"))
        assertEquals("/home/u/.farport/uploads", UploadPaths.resolveDir(" ~/.farport/uploads/ ", "/home/u"))
        assertEquals("/home/u", UploadPaths.resolveDir("~", "/home/u"))
        assertEquals("/home/u/in", UploadPaths.resolveDir("in", "/home/u"))
        assertEquals("/tmp/x", UploadPaths.resolveDir("/tmp//x/", "/home/u"))
        assertTrue(runCatching { UploadPaths.resolveDir("/tmp/a\nb", "/h") }.isFailure)
    }

    @Test fun `同名按 原名-1 续号，扩展名保留，不区分大小写不算重名`() {
        val taken = setOf("a.png", "a-1.png", ".env", "Makefile", "x.tar.gz")
        assertEquals("b.png", UploadPaths.unique("b.png") { it in taken })
        assertEquals("a-2.png", UploadPaths.unique("a.png") { it in taken })
        assertEquals(".env-1", UploadPaths.unique(".env") { it in taken })
        assertEquals("Makefile-1", UploadPaths.unique("Makefile") { it in taken })
        assertEquals("x.tar-1.gz", UploadPaths.unique("x.tar.gz") { it in taken })
        assertEquals("A.png", UploadPaths.unique("A.png") { it in taken })
    }

    @Test fun `文件名清洗`() {
        assertEquals("b.txt", UploadPaths.sanitize("../a/b.txt"))
        assertEquals("a_b", UploadPaths.sanitize("a\nb"))
        assertEquals("file", UploadPaths.sanitize(".."))
        assertEquals("file", UploadPaths.sanitize("  "))
        val long = UploadPaths.sanitize("x".repeat(300) + ".jpeg")
        assertEquals(180, long.length)
        assertTrue(long.endsWith(".jpeg"))
    }

    @Test fun `插入的文字：空格分隔、末尾一个空格、特殊字符加引号、没有换行`() {
        assertEquals("/h/a.png /h/b-1.txt ", UploadPaths.insertText(listOf("/h/a.png", "/h/b-1.txt")))
        assertEquals("'/h/my file.png' '/h/it'\\''s' ", UploadPaths.insertText(listOf("/h/my file.png", "/h/it's")))
        assertEquals("/h/截图.png ", UploadPaths.insertText(listOf("/h/截图.png")))
    }

    // ── 上传 ──

    @Test fun `上传两个文件：建目录、同名续号、大小一致`() {
        File(home, ".farport/uploads").mkdirs()
        File(home, ".farport/uploads/shot.png").writeText("old")
        val a = ByteArray(300_000) { it.toByte() }
        val paths = AttachmentUploader(backend).upload(listOf(src("shot.png", a), src("shot.png", byteArrayOf(1, 2, 3))), "~/.farport/uploads")
        assertEquals(listOf("$home/.farport/uploads/shot-1.png", "$home/.farport/uploads/shot-2.png"), paths)
        assertEquals(300_000L, File(paths[0]).length())
        assertEquals(3L, File(paths[1]).length())
        assertEquals("old", File(home, ".farport/uploads/shot.png").readText())
    }

    @Test fun `目录不存在时逐级建出来`() {
        val paths = AttachmentUploader(backend).upload(listOf(src("a.txt", "hi".toByteArray())), "deep/er/dir")
        assertEquals("$home/deep/er/dir/a.txt", paths.single())
    }

    @Test fun `大小对不上：校验失败，删掉这一批已传的文件`() {
        val e = runCatching {
            AttachmentUploader(backend).upload(listOf(src("ok.txt", "1".toByteArray()), src("lie.bin", ByteArray(10), size = 99)), "up")
        }.exceptionOrNull() as UploadException
        assertEquals(UploadException.Kind.Verify, e.kind)
        assertTrue(e.message, e.message!!.contains("lie.bin"))
        assertEquals(emptyList<String>(), File(home, "up").list()!!.toList())
    }

    @Test fun `进度：按字节聚合，每个文件最后都是 1`() {
        val seen = ArrayList<UploadProgress>()
        AttachmentUploader(backend).upload(listOf(src("a", ByteArray(200_000)), src("b", ByteArray(100_000))), "p", onProgress = { seen += it })
        assertEquals(0f, seen.first().overall)
        val last = seen.last()
        assertEquals(1f, last.overall)
        assertEquals(2, last.finishedCount)
        assertEquals(300_000L, last.totalBytes)
        // 单调不减
        for (i in 1 until seen.size) assertTrue(seen[i].overall >= seen[i - 1].overall)
        // 第一个文件传完、第二个还没开始时，总进度 = 2/3
        val mid = seen.first { it.files[0].finished && it.files[1].sent == 0L }
        assertEquals(2f / 3, mid.overall, 1e-4f)
    }

    @Test fun `进度：有不知道大小的文件时按文件数平均`() {
        val p = UploadProgress(
            listOf(FileProgress("a", 100, 50, false), FileProgress("b", -1, 999, false), FileProgress("c", -1, 5, true)),
        )
        assertEquals(-1L, p.totalBytes)
        assertEquals((0.5f + 0f + 1f) / 3, p.overall, 1e-4f)
        assertEquals(0f, UploadProgress(emptyList()).overall)
    }

    // ── 失败不插入路径 / 正在上传 ──

    private fun run(
        runner: AttachmentRunner = AttachmentRunner(),
        connected: Boolean = true,
        b: FileBackend = backend,
        sources: List<UploadSource> = listOf(src("a.txt", "x".toByteArray())),
        inserted: MutableList<String>,
    ) = runner.run({ connected }, { AttachmentUploader(b) }, sources, "up", {}, { false }) { inserted += it }

    @Test fun `成功才插入：一次、内容是路径`() {
        val inserted = ArrayList<String>()
        val r = run(inserted = inserted)
        assertTrue(r.isSuccess)
        assertEquals(listOf("$home/up/a.txt "), inserted)
    }

    @Test fun `会话没连上：不上传、不插入，给重试`() {
        val inserted = ArrayList<String>()
        val e = run(connected = false, inserted = inserted).exceptionOrNull() as UploadException
        assertEquals(UploadException.Kind.Disconnected, e.kind)
        assertTrue(e.canRetry)
        assertTrue(inserted.isEmpty())
        assertFalse(File(home, "up").exists())
    }

    /** 写到一半「断线」的后端。 */
    private inner class Flaky(private val failure: () -> IOException) : FileBackend by backend {
        override fun openWrite(path: String, append: Boolean): OutputStream = object : FilterOutputStream(backend.openWrite(path, append)) {
            override fun write(b: ByteArray, off: Int, len: Int) = throw failure()
        }
    }

    @Test fun `断线、没权限：分好类、不插入`() {
        val inserted = ArrayList<String>()
        val big = listOf(src("a.bin", ByteArray(1000)))
        val dis = run(b = Flaky { FileBackendException.Disconnected("掉线") }, sources = big, inserted = inserted).exceptionOrNull() as UploadException
        assertEquals(UploadException.Kind.Disconnected, dis.kind)
        assertEquals("上传途中连接断开：掉线", dis.message)
        val deny = run(b = Flaky { FileBackendException.AccessDenied("/x") }, sources = big, inserted = inserted).exceptionOrNull() as UploadException
        assertEquals(UploadException.Kind.NoPermission, deny.kind)
        assertTrue(deny.message!!.startsWith("没有 SFTP 写权限"))
        assertTrue(inserted.isEmpty())
    }

    @Test fun `同一会话第二批：报正在上传，不插入`() {
        val runner = AttachmentRunner()
        val inserted = ArrayList<String>()
        var second: Result<List<String>>? = null
        val blocking = UploadSource("slow", 1) {
            object : InputStream() {
                var sent = false
                override fun read(): Int = throw IOException()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (sent) return -1
                    // 第一批正在传的时候，再发起一批
                    second = run(runner, inserted = inserted)
                    sent = true
                    b[off] = 7
                    return 1
                }
            }
        }
        assertTrue(runner.run({ true }, { AttachmentUploader(backend) }, listOf(blocking), "up", {}, { false }) { inserted += it }.isSuccess)
        val e = second!!.exceptionOrNull() as UploadException
        assertEquals(UploadException.Kind.Busy, e.kind)
        assertFalse(e.canRetry)
        assertEquals(listOf("$home/up/slow "), inserted)
        assertFalse(runner.isBusy)
    }

    @Test fun `取消：不插入、不给重试`() {
        val inserted = ArrayList<String>()
        val r = AttachmentRunner().run({ true }, { AttachmentUploader(backend) }, listOf(src("a", ByteArray(10))), "up", {}, { true }) { inserted += it }
        assertEquals(UploadException.Kind.Cancelled, (r.exceptionOrNull() as UploadException).kind)
        assertTrue(inserted.isEmpty())
        assertNull(File(home, "up").list()?.firstOrNull())
    }
}
