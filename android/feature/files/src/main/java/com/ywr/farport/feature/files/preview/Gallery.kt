package com.ywr.farport.feature.files.preview

import com.ywr.farport.core.files.FileEntry
import com.ywr.farport.core.files.FileKind
import com.ywr.farport.core.files.FileKinds
import com.ywr.farport.core.files.FileListing
import com.ywr.farport.core.files.PosixPath

/**
 * 图片 / 视频连续浏览的纯逻辑（可单测）。
 *
 * 「一条浏览流」= 和点开的那一项**同一个目录**里的图片与视频，顺序跟文件列表当前的排序 / 过滤一致
 * （用户在列表里看到什么顺序，左右滑就是什么顺序）。
 */
internal object MediaStream {
    fun isMedia(entry: FileEntry): Boolean = !entry.isDirectory && FileKinds.of(entry).let { it == FileKind.Image || it == FileKind.Video }

    /**
     * 从列表 [shown]（文件列表此刻显示的条目，可能是搜索结果）里挑出与 [clicked] 同目录的媒体项。
     * [clicked] 不在里面（比如被过滤掉了）时，浏览流只有它自己。
     */
    fun siblings(shown: List<FileEntry>, clicked: FileEntry): List<FileEntry> {
        if (!isMedia(clicked)) return emptyList()
        val dir = PosixPath.parent(clicked.path)
        val items = FileListing.distinctByPath(shown.filter { isMedia(it) && PosixPath.parent(it.path) == dir })
        return if (items.any { it.path == clicked.path }) items else listOf(clicked)
    }

    /** 进入时定位到点开的那一项。 */
    fun startIndex(items: List<FileEntry>, clicked: FileEntry): Int = items.indexOfFirst { it.path == clicked.path }.coerceAtLeast(0)

    /** 顶栏的「3/17」。 */
    fun counter(index: Int, size: Int): String = "${index + 1}/$size"

    /** 缩略图条要滚到哪一项，才能让当前项落在条的中间（[visible] 是条上能同时看到几项）。 */
    fun stripTarget(index: Int, visible: Int, size: Int): Int {
        if (size <= visible) return 0
        return (index - visible / 2).coerceIn(0, size - visible)
    }
}

/** 一个手势此刻该由谁处理。 */
internal enum class GestureRole {
    /** 单指、没放大：不消费，交给外层的横向翻页 */
    Pager,

    /** 两指及以上：缩放（同时消费，翻页器拿不到） */
    Zoom,

    /** 单指、已放大：在图内平移 */
    Pan,
}

/**
 * 翻页和缩放不互相抢手势的判定：**单指横滑 = 换项，双指 = 缩放**；放大之后单指是平移，
 * 翻页器整个停用（双击或捏回原大小再翻页）。
 */
internal object GalleryGestures {
    const val ZOOMED_EPSILON = 1.01f

    fun role(pressedPointers: Int, scale: Float): GestureRole = when {
        pressedPointers >= 2 -> GestureRole.Zoom
        scale > ZOOMED_EPSILON -> GestureRole.Pan
        else -> GestureRole.Pager
    }

    /** 当前项放大了就不让翻页器响应单指滑动。 */
    fun pagerEnabled(currentScale: Float): Boolean = currentScale <= ZOOMED_EPSILON
}
