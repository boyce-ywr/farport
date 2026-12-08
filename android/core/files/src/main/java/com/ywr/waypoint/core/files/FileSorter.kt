package com.ywr.waypoint.core.files

import com.ywr.waypoint.core.base.tx

enum class SortKey(private val labelRes: Int) {
    Name(R.string.files_sort_name), Size(R.string.files_sort_size), Time(R.string.files_sort_time), Type(R.string.files_sort_type);

    val label: String get() = tx(labelRes)
}

data class SortSpec(
    val key: SortKey = SortKey.Name,
    val ascending: Boolean = true,
    val foldersFirst: Boolean = true,
)

data class ViewFilter(
    val showHidden: Boolean = false,
    /** 当前目录内的即时过滤（名字包含，不区分大小写）；空串表示不过滤。 */
    val nameContains: String = "",
)

/**
 * 排序与过滤。放在 [FileBackend] 之上：后端只管把目录项原样交出来。
 */
object FileSorter {

    fun arrange(entries: List<FileEntry>, sort: SortSpec, filter: ViewFilter = ViewFilter()): List<FileEntry> {
        val needle = filter.nameContains
        val kept = if (filter.showHidden && needle.isEmpty()) {
            entries.toMutableList()
        } else {
            entries.filterTo(ArrayList(entries.size)) { e ->
                (filter.showHidden || !e.isHidden) && (needle.isEmpty() || e.name.contains(needle, ignoreCase = true))
            }
        }
        kept.sortWith(comparator(sort))
        return kept
    }

    fun comparator(sort: SortSpec): Comparator<FileEntry> {
        val byKey: Comparator<FileEntry> = when (sort.key) {
            SortKey.Name -> Comparator { a, b -> naturalCompare(a.name, b.name) }
            SortKey.Size -> Comparator { a, b ->
                val c = a.size.compareTo(b.size)
                if (c != 0) c else naturalCompare(a.name, b.name)
            }
            SortKey.Time -> Comparator { a, b ->
                val c = a.modifiedMillis.compareTo(b.modifiedMillis)
                if (c != 0) c else naturalCompare(a.name, b.name)
            }
            SortKey.Type -> Comparator { a, b ->
                val c = a.extension.compareTo(b.extension)
                if (c != 0) c else naturalCompare(a.name, b.name)
            }
        }
        val directed = if (sort.ascending) byKey else byKey.reversed()
        if (!sort.foldersFirst) return directed
        // 文件夹永远在前，不随升降序翻转；文件夹之间按大小排没有意义，退回按名字
        return Comparator { a, b ->
            val ad = a.isDirectory
            val bd = b.isDirectory
            when {
                ad != bd -> if (ad) -1 else 1
                ad && sort.key == SortKey.Size ->
                    naturalCompare(a.name, b.name).let { if (sort.ascending) it else -it }
                else -> directed.compare(a, b)
            }
        }
    }

    /**
     * 「自然」排序：数字段按数值比（`file2` < `file10`），其余不区分大小写；
     * 完全相等时再按原始字符比一次，保证结果稳定确定。不分配对象。
     */
    fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        val n = a.length
        val m = b.length
        while (i < n && j < m) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isAsciiDigit() && cb.isAsciiDigit()) {
                // 跳过前导 0，再比位数，再逐位比
                var si = i
                var sj = j
                while (si < n && a[si] == '0') si++
                while (sj < m && b[sj] == '0') sj++
                var ei = si
                var ej = sj
                while (ei < n && a[ei].isAsciiDigit()) ei++
                while (ej < m && b[ej].isAsciiDigit()) ej++
                val la = ei - si
                val lb = ej - sj
                if (la != lb) return la - lb
                for (k in 0 until la) {
                    val d = a[si + k] - b[sj + k]
                    if (d != 0) return d
                }
                i = ei
                j = ej
            } else {
                val la = ca.lowercaseChar()
                val lb = cb.lowercaseChar()
                if (la != lb) return la.compareTo(lb)
                i++
                j++
            }
        }
        val rest = (n - i) - (m - j)
        return if (rest != 0) rest else a.compareTo(b)
    }

    private fun Char.isAsciiDigit() = this in '0'..'9'
}
