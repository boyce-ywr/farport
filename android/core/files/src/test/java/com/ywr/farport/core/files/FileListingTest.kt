package com.ywr.farport.core.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 目录列表去重与 Lazy key。钉死 v1.4.0 真机崩溃：
 * `IllegalArgumentException: Key "/C:/$Recycle.Bin" was already used`（Windows OpenSSH 把同一项列了两次）。
 */
class FileListingTest {
    private fun dir(path: String, mtime: Long = 0, link: String? = null) =
        FileEntry(path, PosixPath.name(path), FileType.Directory, modifiedMillis = mtime, linkTarget = link)

    private fun file(path: String) = FileEntry(path, PosixPath.name(path), FileType.File, 1)

    private fun assertUniqueKeys(entries: List<FileEntry>) {
        val keys = FileListing.lazyKeys(entries)
        assertEquals(entries.size, keys.size)
        assertEquals("key 重复：$keys", keys.size, keys.toSet().size)
    }

    /** 崩溃现场：同一个目录项被服务器列了两次。 */
    private val crashListing = listOf(
        dir("/C:/\$Recycle.Bin", mtime = 1),
        dir("/C:/Users"),
        file("/C:/pagefile.sys"),
        dir("/C:/\$Recycle.Bin", mtime = 2),
    )

    @Test fun `v1_4_0 的崩溃输入不会产生重复 key`() {
        // 即使上游漏了去重，渲染层 key 也必须两两不同
        assertUniqueKeys(crashListing)
        // 数据层去重后只剩一条回收站，且留的是第一次出现的那条
        val unique = FileListing.distinctByPath(crashListing)
        assertEquals(listOf("/C:/\$Recycle.Bin", "/C:/Users", "/C:/pagefile.sys"), unique.map { it.path })
        assertEquals(1L, unique.first().modifiedMillis)
        assertEquals(1, FileListing.duplicateCount(crashListing))
        assertUniqueKeys(unique)
        // 去重后的 key 就是路径本身（选择、预览高亮都按路径找）
        assertEquals(unique.map { it.path }, FileListing.lazyKeys(unique))
    }

    @Test fun `大小写不同的是两个条目，不折叠`() {
        val list = listOf(dir("/C:/\$Recycle.Bin"), dir("/C:/\$RECYCLE.BIN"), dir("/C:/\$recycle.bin"))
        assertEquals(3, FileListing.distinctByPath(list).size)
        assertUniqueKeys(list)
        assertEquals("/C:/\$RECYCLE.BIN", FileListing.keyOf("/C:/\$RECYCLE.BIN"))
    }

    @Test fun `结尾斜杠和重复分隔符算同一路径`() {
        val list = listOf(
            dir("/C:/\$Recycle.Bin"),
            dir("/C:/\$Recycle.Bin/"),
            dir("/C://\$Recycle.Bin"),
            dir("//C:/\$Recycle.Bin//"),
        )
        assertEquals(1, FileListing.distinctByPath(list).size)
        assertUniqueKeys(list)
        assertEquals("/C:/\$Recycle.Bin", FileListing.keyOf("//C://\$Recycle.Bin///"))
        assertEquals("/", FileListing.keyOf("/"))
        assertEquals("/", FileListing.keyOf("///"))
    }

    @Test fun `点和点点不折叠，那是路径语义不是写法差异`() {
        val list = listOf(dir("/a/../b"), dir("/b"), dir("/a/./b"), dir("/a/b"))
        assertEquals(4, FileListing.distinctByPath(list).size)
        assertUniqueKeys(list)
    }

    @Test fun `符号链接：指向同名目录的链接是另一个条目，路径相同的链接才去重`() {
        val real = dir("/C:/\$Recycle.Bin")
        val linkElsewhere = dir("/C:/RecycleLink", link = "/C:/\$Recycle.Bin")
        val sameNameLink = dir("/C:/\$Recycle.Bin", link = "/C:/\$Recycle.Bin")
        val list = listOf(real, linkElsewhere, sameNameLink)
        val unique = FileListing.distinctByPath(list)
        assertEquals(listOf(real, linkElsewhere), unique)
        assertUniqueKeys(list)
    }

    @Test fun `重复多次的同一路径 key 仍两两不同，且不会和真实路径撞`() {
        val list = List(5) { dir("/x") } + dir("/x#1") + dir("/x/")
        assertUniqueKeys(list)
        assertEquals(1, FileListing.distinctByPath(listOf(dir("/x"), dir("/x"), dir("/x"))).size)
        // 追加的序号带 NUL，真实路径里不可能有
        assertTrue(FileListing.lazyKeys(list).drop(1).take(4).all { it.startsWith("/x\u0000#") })
    }

    @Test fun `没有重复时原样返回，不复制`() {
        val list = listOf(dir("/a"), dir("/b"), file("/c"))
        assertSame(list, FileListing.distinctByPath(list))
        assertEquals(0, FileListing.duplicateCount(list))
        assertEquals(emptyList<String>(), FileListing.lazyKeys(emptyList()))
    }

    @Test fun `一万条里混几条重复也能一次去干净`() {
        val base = (0 until 10_000).map { file("/big/f$it") }
        val noisy = base + base.filterIndexed { i, _ -> i % 997 == 0 }
        val unique = FileListing.distinctByPath(noisy)
        assertEquals(base, unique)
        assertUniqueKeys(noisy)
    }
}
