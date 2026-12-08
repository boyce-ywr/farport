package com.ywr.waypoint.core.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream

/**
 * 内存里的假文档树，行为照着系统的 ExternalStorageProvider 来：
 * 文档 id 里带路径（`primary:Download/a.txt`），所以改名、移动后 id 会变。
 */
private class FakeDocumentSource(private val supportsMove: Boolean = true) : SafDocumentSource {
    class Node(var name: String, val isDir: Boolean, var parent: Node?) {
        val children = LinkedHashMap<String, Node>()
        var data = ByteArray(0)
        var modified = 1_700_000_000_000L
        val id: String
            get() = generateSequence(this) { it.parent }.toList().reversed().joinToString("/") { it.name }
    }

    val root = Node("primary:Download", true, null)
    var childrenQueries = 0
    var documentQueries = 0

    fun mkdirs(path: String): Node {
        var n = root
        for (part in path.split('/').filter { it.isNotEmpty() }) n = n.children.getOrPut(part) { Node(part, true, n) }
        return n
    }

    fun put(path: String, content: String): Node {
        val dir = mkdirs(path.substringBeforeLast('/', ""))
        val name = path.substringAfterLast('/')
        return Node(name, false, dir).also {
            it.data = content.toByteArray()
            dir.children[name] = it
        }
    }

    private fun find(id: String): Node {
        fun search(n: Node): Node? = if (n.id == id) n else n.children.values.firstNotNullOfOrNull(::search)
        return search(root) ?: throw FileNotFoundException(id)
    }

    private fun doc(n: Node) = SafDocumentSource.Doc(n.id, n.name, n.isDir, if (n.isDir) -1 else n.data.size.toLong(), n.modified)

    override val rootId: String get() = root.id
    override val rootName: String get() = "Download"

    override fun children(parentId: String): List<SafDocumentSource.Doc> {
        childrenQueries++
        return find(parentId).children.values.map(::doc)
    }

    override fun document(id: String): SafDocumentSource.Doc? {
        documentQueries++
        return try {
            doc(find(id))
        } catch (_: FileNotFoundException) {
            null
        }
    }

    override fun openInput(id: String): InputStream = ByteArrayInputStream(find(id).data)

    override fun openOutput(id: String, append: Boolean): OutputStream {
        val n = find(id)
        return object : ByteArrayOutputStream() {
            override fun close() {
                n.data = if (append) n.data + toByteArray() else toByteArray()
            }
        }
    }

    override fun openRandom(id: String): RandomReader {
        val data = find(id).data
        return object : RandomReader {
            override val size = data.size.toLong()
            override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
                if (position >= data.size) return -1
                val n = minOf(length, data.size - position.toInt())
                System.arraycopy(data, position.toInt(), buffer, offset, n)
                return n
            }
            override fun close() {}
        }
    }

    override fun create(parentId: String, name: String, directory: Boolean): String {
        val p = find(parentId)
        if (name in p.children) throw IllegalStateException("exists")
        return Node(name, directory, p).also { p.children[name] = it }.id
    }

    override fun delete(id: String) {
        val n = find(id)
        n.parent!!.children.remove(n.name)
    }

    override fun rename(id: String, newName: String): String {
        val n = find(id)
        val p = n.parent!!
        // 保持在目录里的原位置
        val rebuilt = LinkedHashMap<String, Node>()
        for ((k, v) in p.children) if (v === n) { n.name = newName; rebuilt[newName] = n } else rebuilt[k] = v
        p.children.clear()
        p.children.putAll(rebuilt)
        return n.id
    }

    override fun move(id: String, fromParentId: String, toParentId: String): String? {
        if (!supportsMove) return null
        val n = find(id)
        val to = find(toParentId)
        n.parent!!.children.remove(n.name)
        n.parent = to
        to.children[n.name] = n
        return n.id
    }

    override fun space(): StorageSpace? = StorageSpace(1000, 400)
}

class SafBackendTest {
    private val src = FakeDocumentSource()
    private val backend = SafBackend(src, "saf:test")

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

    @Test fun rootAndIdentity() {
        assertEquals("/", backend.homePath())
        assertEquals("Download", backend.rootLabel)
        assertEquals("Download", backend.displayName)
        assertEquals(FileBackend.Kind.Saf, backend.kind)
        val r = backend.stat("/")
        assertTrue(r.isDirectory)
        assertEquals("Download", r.name)
        assertTrue(backend.list("/").isEmpty())
    }

    @Test fun listMapsDocumentsToVirtualPaths() {
        src.put("a.txt", "hello")
        src.put("docs/b.md", "# hi")
        val top = backend.list("/").associateBy { it.name }
        assertEquals(setOf("a.txt", "docs"), top.keys)
        assertEquals("/a.txt", top.getValue("a.txt").path)
        assertEquals(5L, top.getValue("a.txt").size)
        assertEquals(1_700_000_000_000L, top.getValue("a.txt").modifiedMillis)
        assertTrue(top.getValue("docs").isDirectory)
        assertEquals(-1L, top.getValue("docs").size)
        assertEquals("SAF 不提供权限位", -1, top.getValue("a.txt").mode)
        assertEquals(listOf("/docs/b.md"), backend.list("/docs").map { it.path })
    }

    @Test fun oneQueryPerDirectoryNotPerEntry() {
        repeat(500) { src.put("big/f$it.txt", "x") }
        src.childrenQueries = 0
        src.documentQueries = 0
        assertEquals(500, backend.list("/big").size)
        // 解析 /big 要列一次根，再列一次 /big 本身；绝不能随条目数增长
        assertTrue("children 查询 ${src.childrenQueries} 次", src.childrenQueries <= 2)
        assertEquals(0, src.documentQueries)
        src.childrenQueries = 0
        backend.list("/big")
        assertEquals("路径已缓存后只需一次查询", 1, src.childrenQueries)
    }

    @Test fun resolvesDeepPathsWithoutPriorListing() {
        src.put("a/b/c/d.txt", "deep")
        assertEquals("deep", backend.openRead("/a/b/c/d.txt").use { it.readBytes().decodeToString() })
        assertEquals(4L, backend.stat("/a/b/c/d.txt").size)
        assertEquals("d.txt", backend.stat("/a/b/c/d.txt").name)
        expect<FileBackendException.NotFound> { backend.stat("/a/b/zzz/d.txt") }
        expect<FileBackendException.NotFound> { backend.list("/nope") }
        assertFalse(backend.exists("/a/b/c/nope"))
    }

    @Test fun readOffsetAndRandom() {
        src.put("f.bin", "0123456789")
        assertEquals("56789", backend.openRead("/f.bin", 5).use { it.readBytes().decodeToString() })
        backend.openRandom("/f.bin").use { r ->
            val buf = ByteArray(4)
            assertEquals(10L, r.size)
            assertEquals(4, r.readFully(3, buf, 0, 4))
            assertEquals("3456", buf.decodeToString())
        }
    }

    @Test fun writeCreatesOverwritesAndAppends() {
        backend.openWrite("/new.txt").use { it.write("one".toByteArray()) }
        assertEquals("one", String(src.root.children.getValue("new.txt").data))
        backend.openWrite("/new.txt", append = true).use { it.write("+two".toByteArray()) }
        backend.openWrite("/new.txt", append = true).use { it.write("+3".toByteArray()) }
        assertEquals("one+two+3", backend.openRead("/new.txt").use { it.readBytes().decodeToString() })
        backend.openWrite("/new.txt").use { it.write("x".toByteArray()) }
        assertEquals(1L, backend.stat("/new.txt").size)
        expect<FileBackendException.NotFound> { backend.openWrite("/missing/dir/f.txt") }
    }

    @Test fun createDirectoryAndDuplicates() {
        assertEquals("/新目录", backend.createDirectory("/", "新目录"))
        assertTrue(backend.stat("/新目录").isDirectory)
        expect<FileBackendException.AlreadyExists> { backend.createDirectory("/", "新目录") }
        expect<FileBackendException> { backend.createDirectory("/", "a/b") }
        assertEquals("/新目录/子", backend.createDirectory("/新目录", "子"))
    }

    @Test fun renameUpdatesIdsOfDescendants() {
        src.put("old/inner/f.txt", "v")
        assertEquals("v", backend.openRead("/old/inner/f.txt").use { it.readBytes().decodeToString() }) // 填满缓存
        assertEquals("/new", backend.rename("/old", "new"))
        // 旧路径（及其缓存的子孙 id）全部失效，新路径能解析
        expect<FileBackendException.NotFound> { backend.stat("/old/inner/f.txt") }
        assertEquals("v", backend.openRead("/new/inner/f.txt").use { it.readBytes().decodeToString() })

        src.put("other.txt", "o")
        expect<FileBackendException.AlreadyExists> { backend.rename("/new", "other.txt") }
        expect<FileBackendException> { backend.rename("/", "x") }
        expect<FileBackendException.NotFound> { backend.rename("/ghost", "x") }
        assertEquals("/new", backend.rename("/new", "new"))
    }

    @Test fun deleteForgetsSubtree() {
        src.put("d/a.txt", "1")
        src.put("d/sub/b.txt", "2")
        backend.list("/d/sub")
        backend.delete("/d")
        assertFalse(backend.exists("/d"))
        expect<FileBackendException.NotFound> { backend.list("/d/sub") }
        expect<FileBackendException.NotFound> { backend.delete("/d") }
        expect<FileBackendException> { backend.delete("/") }
    }

    @Test fun moveUsesProviderWhenSupported() {
        src.put("from/f.txt", "data")
        src.mkdirs("to")
        assertEquals("/to/g.txt", backend.move("/from/f.txt", "/to", "g.txt"))
        assertEquals("data", backend.openRead("/to/g.txt").use { it.readBytes().decodeToString() })
        assertTrue(backend.list("/from").isEmpty())
        expect<FileBackendException.AlreadyExists> {
            src.put("from/g.txt", "dup")
            backend.move("/from/g.txt", "/to", "g.txt")
        }
    }

    @Test fun moveFallsBackToCopyDeleteWhenProviderCannot() {
        val s = FakeDocumentSource(supportsMove = false)
        val b = SafBackend(s, "saf:nomove")
        s.put("from/dir/f.txt", "data")
        s.put("from/dir/sub/g.txt", "more")
        s.mkdirs("to")
        assertEquals("/to/dir", b.move("/from/dir", "/to", "dir"))
        assertEquals("data", b.openRead("/to/dir/f.txt").use { it.readBytes().decodeToString() })
        assertEquals("more", b.openRead("/to/dir/sub/g.txt").use { it.readBytes().decodeToString() })
        assertTrue(b.list("/from").isEmpty())
    }

    @Test fun copyWithinTree() {
        src.put("a/f.txt", "abc")
        src.mkdirs("b")
        assertEquals("/b/a2", backend.copy("/a", "/b", "a2"))
        assertEquals("abc", backend.openRead("/b/a2/f.txt").use { it.readBytes().decodeToString() })
        assertEquals("abc", backend.openRead("/a/f.txt").use { it.readBytes().decodeToString() })
        expect<FileBackendException> { backend.copy("/a", "/a", "inner") }
    }

    @Test fun externalChangesShowUpOnNextList() {
        src.put("x/one.txt", "1")
        assertEquals(listOf("one.txt"), backend.list("/x").map { it.name })
        // 别的应用在外面改了目录
        src.root.children.getValue("x").children.clear()
        src.put("x/two.txt", "2")
        assertEquals(listOf("two.txt"), backend.list("/x").map { it.name })
        expect<FileBackendException.NotFound> { backend.stat("/x/one.txt") }
    }

    @Test fun duplicateDisplayNamesAndSlashes() {
        // 提供方理论上可以给出带 `/` 的显示名；不能让它破坏虚拟路径
        val weird = FakeDocumentSource.Node("a/b", false, src.root).also { src.root.children["a/b"] = it }
        weird.data = "w".toByteArray()
        val e = backend.list("/").single()
        assertFalse(e.name.contains('/'))
        assertEquals("w", backend.openRead(e.path).use { it.readBytes().decodeToString() })
    }

    @Test fun searchAndSpace() {
        src.put("p/q/needle.txt", "")
        src.put("p/hay.txt", "")
        val found = ArrayList<String>()
        backend.search("/", SearchQuery("needle")) { found += it.path; true }
        assertEquals(listOf("/p/q/needle.txt"), found)
        assertEquals(400L, backend.space("/")!!.freeBytes)
        assertNull(backend.localFile("/p/hay.txt"))
    }
}
