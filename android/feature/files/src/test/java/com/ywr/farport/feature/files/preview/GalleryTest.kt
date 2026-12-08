package com.ywr.farport.feature.files.preview

import com.ywr.farport.core.files.FileEntry
import com.ywr.farport.core.files.FileType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryTest {
    private fun f(path: String) = FileEntry(path, path.substringAfterLast('/'), FileType.File, size = 1)
    private fun d(path: String) = FileEntry(path, path.substringAfterLast('/'), FileType.Directory)

    private val listing = listOf(
        d("/pics/sub.jpg"), // 名字像图片的目录：不算
        f("/pics/a.jpg"),
        f("/pics/notes.txt"),
        f("/pics/b.PNG"),
        f("/pics/clip.mp4"),
        f("/pics/song.mp3"), // 音频不进图片 / 视频流
        f("/pics/c.webp"),
        f("/other/z.jpg"), // 搜索结果里别的目录的图片
    )

    @Test fun streamIsSameDirectoryImagesAndVideosInListOrder() {
        val s = MediaStream.siblings(listing, f("/pics/b.PNG"))
        assertEquals(listOf("a.jpg", "b.PNG", "clip.mp4", "c.webp"), s.map { it.name })
        assertEquals(1, MediaStream.startIndex(s, f("/pics/b.PNG")))
        assertEquals("进入时定位到点开的那一项（视频也一样）", 2, MediaStream.startIndex(s, f("/pics/clip.mp4")))
        assertEquals("2/4", MediaStream.counter(1, s.size))
    }

    @Test fun clickedItemMissingFromListStandsAlone() {
        val s = MediaStream.siblings(listing, f("/pics/hidden.jpg"))
        assertEquals(listOf("hidden.jpg"), s.map { it.name })
        assertEquals(0, MediaStream.startIndex(s, f("/pics/hidden.jpg")))
        assertTrue("非媒体文件没有浏览流", MediaStream.siblings(listing, f("/pics/notes.txt")).isEmpty())
        assertEquals("找不到时从头开始", 0, MediaStream.startIndex(emptyList(), f("/x.jpg")))
    }

    @Test fun searchResultsAcrossDirectoriesOnlyKeepTheClickedDirectory() {
        val s = MediaStream.siblings(listing, f("/other/z.jpg"))
        assertEquals(listOf("z.jpg"), s.map { it.name })
    }

    @Test fun stripCentresTheCurrentItem() {
        assertEquals(0, MediaStream.stripTarget(0, 5, 17))
        assertEquals(0, MediaStream.stripTarget(2, 5, 17))
        assertEquals(1, MediaStream.stripTarget(3, 5, 17))
        assertEquals(8, MediaStream.stripTarget(10, 5, 17))
        assertEquals("末尾不留空", 12, MediaStream.stripTarget(16, 5, 17))
        assertEquals("总数不够一条", 0, MediaStream.stripTarget(2, 5, 3))
    }

    @Test fun oneFingerSwipesPagesTwoFingersZoom() {
        assertEquals(GestureRole.Pager, GalleryGestures.role(1, 1f))
        assertEquals(GestureRole.Zoom, GalleryGestures.role(2, 1f))
        assertEquals(GestureRole.Zoom, GalleryGestures.role(3, 4f))
        assertEquals("放大后单指是平移", GestureRole.Pan, GalleryGestures.role(1, 2f))
        assertEquals("浮点误差不算放大", GestureRole.Pager, GalleryGestures.role(1, 1.005f))
        assertEquals("抬手后（0 指）不抢翻页", GestureRole.Pager, GalleryGestures.role(0, 1f))
        assertTrue(GalleryGestures.pagerEnabled(1f))
        assertFalse(GalleryGestures.pagerEnabled(2.5f))
    }
}
