package com.ywr.waypoint.core.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class PosixPathTest {
    @Test fun normalize() {
        assertEquals("/", PosixPath.normalize(""))
        assertEquals("/", PosixPath.normalize("/"))
        assertEquals("/", PosixPath.normalize("///"))
        assertEquals("/a/b", PosixPath.normalize("/a//b/"))
        assertEquals("/a/b", PosixPath.normalize("a/./b"))
        assertEquals("/b", PosixPath.normalize("/a/../b"))
        assertEquals("越过根的 .. 停在根", "/x", PosixPath.normalize("/../../x"))
        assertEquals("/目录/文 件.txt", PosixPath.normalize("/目录//文 件.txt"))
    }

    @Test fun parentAndName() {
        assertNull(PosixPath.parent("/"))
        assertEquals("/", PosixPath.parent("/a"))
        assertEquals("/a", PosixPath.parent("/a/b/"))
        assertEquals("", PosixPath.name("/"))
        assertEquals("b.txt", PosixPath.name("/a/b.txt"))
    }

    @Test fun join() {
        assertEquals("/a", PosixPath.join("/", "a"))
        assertEquals("/a/b", PosixPath.join("/a/", "b"))
        for (bad in listOf("", ".", "..", "a/b", "a\u0000b")) {
            assertFalse(bad, PosixPath.isValidName(bad))
            try {
                PosixPath.join("/", bad)
                throw AssertionError("应当拒绝 \"$bad\"")
            } catch (_: IllegalArgumentException) {
            }
        }
        assertTrue(PosixPath.isValidName("..."))
        assertTrue(PosixPath.isValidName(" 带空格 "))
    }

    @Test fun isSameOrInside() {
        assertTrue(PosixPath.isSameOrInside("/a/b", "/a"))
        assertTrue(PosixPath.isSameOrInside("/a", "/a"))
        assertTrue(PosixPath.isSameOrInside("/a", "/"))
        assertFalse("前缀相同但不是子目录", PosixPath.isSameOrInside("/ab", "/a"))
        assertFalse(PosixPath.isSameOrInside("/a", "/a/b"))
    }

    @Test fun breadcrumbs() {
        assertEquals(listOf(PosixPath.Crumb("/", "/")), PosixPath.breadcrumbs("/"))
        assertEquals(
            listOf(PosixPath.Crumb("Download", "/"), PosixPath.Crumb("a", "/a"), PosixPath.Crumb("b c", "/a/b c")),
            PosixPath.breadcrumbs("/a/b c/", rootLabel = "Download"),
        )
    }

    @Test fun extensionAndBaseName() {
        assertEquals("gz", PosixPath.extension("a.tar.GZ"))
        assertEquals("", PosixPath.extension(".bashrc"))
        assertEquals("", PosixPath.extension("Makefile"))
        assertEquals("", PosixPath.extension("a."))
        assertEquals("a.tar", PosixPath.baseName("a.tar.gz"))
        assertEquals(".bashrc", PosixPath.baseName(".bashrc"))
    }

    @Test fun uniqueName() {
        val taken = mutableSetOf("a.txt", "a (1).txt", "dir", ".env")
        assertEquals("b.txt", PosixPath.uniqueName("b.txt") { it in taken })
        assertEquals("a (2).txt", PosixPath.uniqueName("a.txt") { it in taken })
        assertEquals("dir (1)", PosixPath.uniqueName("dir") { it in taken })
        assertEquals(".env (1)", PosixPath.uniqueName(".env") { it in taken })
    }
}

class FileSorterTest {
    private fun f(name: String, size: Long = 0, time: Long = 0) = FileEntry("/$name", name, FileType.File, size, time)
    private fun d(name: String, time: Long = 0) = FileEntry("/$name", name, FileType.Directory, -1, time)
    private fun names(l: List<FileEntry>) = l.map { it.name }

    @Test fun naturalOrder() {
        val sorted = listOf("file10", "file2", "File1", "file1", "a", "B", "file02", "file2b")
            .sortedWith(FileSorter::naturalCompare)
        assertEquals(listOf("a", "B", "File1", "file1", "file02", "file2", "file2b", "file10"), sorted)
    }

    @Test fun naturalCompareHandlesHugeNumbersAndIsConsistent() {
        assertTrue(FileSorter.naturalCompare("v99999999999999999999", "v100000000000000000000") < 0)
        assertEquals(0, FileSorter.naturalCompare("同名", "同名"))
        assertTrue(FileSorter.naturalCompare("a", "ab") < 0)
        assertTrue(FileSorter.naturalCompare("x1", "x01") != 0) // 数值相等也要分出先后，否则排序不稳定
        assertEquals(-FileSorter.naturalCompare("x1", "x01"), FileSorter.naturalCompare("x01", "x1"))
    }

    @Test fun foldersFirstRegardlessOfDirection() {
        val all = listOf(f("b.txt"), d("z"), f("a.txt"), d("m"))
        assertEquals(listOf("m", "z", "a.txt", "b.txt"), names(FileSorter.arrange(all, SortSpec(SortKey.Name))))
        assertEquals(listOf("z", "m", "b.txt", "a.txt"), names(FileSorter.arrange(all, SortSpec(SortKey.Name, ascending = false))))
        assertEquals(
            listOf("a.txt", "b.txt", "m", "z"),
            names(FileSorter.arrange(all, SortSpec(SortKey.Name, foldersFirst = false))),
        )
    }

    @Test fun bySizeAndTime() {
        val all = listOf(f("big", 300, 1), f("small", 1, 3), f("mid", 20, 2), d("dirB"), d("dirA"))
        assertEquals(listOf("dirA", "dirB", "small", "mid", "big"), names(FileSorter.arrange(all, SortSpec(SortKey.Size))))
        assertEquals(
            listOf("dirB", "dirA", "big", "mid", "small"),
            names(FileSorter.arrange(all, SortSpec(SortKey.Size, ascending = false))),
        )
        assertEquals(
            listOf("small", "mid", "big"),
            names(FileSorter.arrange(all.filter { !it.isDirectory }, SortSpec(SortKey.Time, ascending = false))),
        )
    }

    @Test fun equalKeysFallBackToName() {
        val all = listOf(f("c", 5), f("a", 5), f("b", 5))
        assertEquals(listOf("a", "b", "c"), names(FileSorter.arrange(all, SortSpec(SortKey.Size))))
    }

    @Test fun byType() {
        val all = listOf(f("b.zip"), f("a.txt"), f("noext"), f("c.TXT"))
        assertEquals(listOf("noext", "a.txt", "c.TXT", "b.zip"), names(FileSorter.arrange(all, SortSpec(SortKey.Type))))
    }

    @Test fun hiddenAndNameFilter() {
        val all = listOf(f(".hidden"), f("Readme.md"), f("notes.txt"), d(".git"), d("src"))
        assertEquals(listOf("src", "notes.txt", "Readme.md"), names(FileSorter.arrange(all, SortSpec())))
        assertEquals(5, FileSorter.arrange(all, SortSpec(), ViewFilter(showHidden = true)).size)
        assertEquals(listOf("Readme.md"), names(FileSorter.arrange(all, SortSpec(), ViewFilter(nameContains = "READ"))))
        assertEquals(
            listOf(".git"),
            names(FileSorter.arrange(all, SortSpec(), ViewFilter(showHidden = true, nameContains = "git"))),
        )
    }

    @Test fun emptyAndSingle() {
        assertTrue(FileSorter.arrange(emptyList(), SortSpec()).isEmpty())
        assertEquals(1, FileSorter.arrange(listOf(f("x")), SortSpec(SortKey.Time, false)).size)
    }

    @Test fun tenThousandEntriesSortQuickly() {
        val all = (0 until 10_000).map { f("file_${(it * 7919) % 10_000}.txt", it.toLong(), it.toLong()) }
        val t0 = System.nanoTime()
        val sorted = FileSorter.arrange(all, SortSpec(SortKey.Name))
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals("file_0.txt", sorted.first().name)
        assertEquals("file_9999.txt", sorted.last().name)
        assertTrue("1 万条排序用了 $ms ms", ms < 1000)
    }
}

class FormatsTest {
    @Test fun size() {
        assertEquals("—", Formats.size(-1))
        assertEquals("0 B", Formats.size(0))
        assertEquals("1023 B", Formats.size(1023))
        assertEquals("1.00 KB", Formats.size(1024))
        assertEquals("1.50 KB", Formats.size(1536))
        assertEquals("10.0 MB", Formats.size(10L * 1024 * 1024))
        assertEquals("50.0 MB", Formats.size(50L * 1024 * 1024))
        assertEquals("512 GB", Formats.size(512L * 1024 * 1024 * 1024))
        assertEquals("8192 TB", Formats.size(Long.MAX_VALUE / 1024))
    }

    @Test fun mode() {
        assertEquals("", Formats.mode(-1))
        assertEquals("rwxr-xr-x", Formats.mode("755".toInt(8)))
        assertEquals("rw-r--r--", Formats.mode("644".toInt(8)))
        assertEquals("---------", Formats.mode(0))
        assertEquals("rwsr-xr-x", Formats.mode("4755".toInt(8)))
        assertEquals("rwxrwxrwt", Formats.mode("1777".toInt(8)))
        assertEquals("rw-r-Sr--", Formats.mode("2644".toInt(8)))
        assertEquals("0644", Formats.modeOctal("644".toInt(8)))
        assertEquals("4755", Formats.modeOctal("4755".toInt(8)))
    }

    @Test fun times() {
        val utc = { Calendar.getInstance(TimeZone.getTimeZone("UTC")) }
        val now = utc().apply { set(2026, Calendar.DECEMBER, 7, 12, 0, 0) }.timeInMillis
        val sameYear = utc().apply { set(2026, Calendar.MARCH, 5, 9, 7, 0) }.timeInMillis
        val older = utc().apply { set(2024, Calendar.NOVEMBER, 30, 23, 59, 0) }.timeInMillis
        assertEquals("03-05 09:07", Formats.shortTime(sameYear, now, utc()))
        assertEquals("2024-11-30", Formats.shortTime(older, now, utc()))
        assertEquals("", Formats.shortTime(0, now, utc()))
        assertEquals("2024-11-30 23:59:00", Formats.fullTime(older / 1000 * 1000, utc()))
        assertEquals("—", Formats.fullTime(0))
    }

    @Test fun duration() {
        assertEquals("0:00", Formats.duration(0))
        assertEquals("2:03", Formats.duration(123_000))
        assertEquals("1:02:03", Formats.duration(3_723_400))
        assertEquals("0:00", Formats.duration(-5))
    }
}

class FileKindsTest {
    @Test fun byExtension() {
        assertEquals(FileKind.Code, FileKinds.ofName("Main.KT"))
        assertEquals(FileKind.Markdown, FileKinds.ofName("README.md"))
        assertEquals(FileKind.Html, FileKinds.ofName("index.htm"))
        assertEquals(FileKind.Image, FileKinds.ofName("p.JPEG"))
        assertEquals(FileKind.Video, FileKinds.ofName("a.mkv"))
        assertEquals(FileKind.Audio, FileKinds.ofName("a.flac"))
        assertEquals(FileKind.Pdf, FileKinds.ofName("doc.pdf"))
        assertEquals(FileKind.Apk, FileKinds.ofName("app-release.apk"))
        assertEquals(FileKind.Archive, FileKinds.ofName("x.zip"))
        assertEquals(FileKind.Text, FileKinds.ofName("syslog.log"))
        assertEquals(FileKind.Unknown, FileKinds.ofName("blob.bin"))
        assertEquals(FileKind.Unknown, FileKinds.ofName("a.tar.gz"))
    }

    @Test fun namesWithoutExtension() {
        assertEquals(FileKind.Text, FileKinds.ofName("Makefile"))
        assertEquals(FileKind.Text, FileKinds.ofName("authorized_keys"))
        assertEquals(FileKind.Code, FileKinds.ofName(".bashrc"))
        assertEquals(FileKind.Code, FileKinds.ofName(".gitignore"))
        assertEquals(FileKind.Text, FileKinds.ofName(".env"))
        assertEquals(FileKind.Unknown, FileKinds.ofName("mystery"))
        assertEquals(FileKind.Unknown, FileKinds.ofName(".DS_Store"))
    }

    @Test fun directoriesAreFolders() {
        assertEquals(FileKind.Folder, FileKinds.of(FileEntry("/a.zip", "a.zip", FileType.Directory)))
    }

    @Test fun languages() {
        assertEquals(CodeLanguage.Kotlin, FileKinds.language("build.gradle.kts"))
        assertEquals(CodeLanguage.Json, FileKinds.language("a.json"))
        assertEquals(CodeLanguage.Markdown, FileKinds.language("a.MD"))
        assertEquals(CodeLanguage.Shell, FileKinds.language("run.sh"))
        assertEquals(CodeLanguage.Shell, FileKinds.language(".zshrc"))
        assertEquals(CodeLanguage.Xml, FileKinds.language("AndroidManifest.xml"))
        assertNull(FileKinds.language("a.py"))
    }

    @Test fun contentSniffing() {
        assertTrue(FileKinds.looksLikeText("hello\n世界\tok\r\n".toByteArray()))
        assertTrue(FileKinds.looksLikeText(ByteArray(0)))
        assertTrue("UTF-16 BOM", FileKinds.looksLikeText(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 'a'.code.toByte(), 0)))
        assertFalse(FileKinds.looksLikeText(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1, 0)))
        assertFalse(FileKinds.looksLikeText(ByteArray(64) { (it % 8).toByte() }))
        assertTrue(FileKinds.looksLikeZip(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4, 0)))
        assertFalse(FileKinds.looksLikeZip("PKxx".toByteArray()))
    }

    @Test fun badge() {
        assertEquals("KT", FileKinds.badge(FileEntry("/a.kt", "a.kt", FileType.File)))
        assertEquals("", FileKinds.badge(FileEntry("/d.kt", "d.kt", FileType.Directory)))
        assertEquals("PROP", FileKinds.badge(FileEntry("/a.properties", "a.properties", FileType.File)))
    }
}
