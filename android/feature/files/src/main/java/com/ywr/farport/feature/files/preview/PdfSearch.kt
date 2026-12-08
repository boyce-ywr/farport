package com.ywr.farport.feature.files.preview

/**
 * PDF 全文搜索的纯逻辑（可单测）：在一页的文本层里找命中、把命中排成可以「上一个 / 下一个」的序列。
 */
data class SearchHit(val page: Int, val start: Int, val end: Int)

object PdfSearch {
    /**
     * [text] 里所有不重叠的命中，返回 [start, end) 对。大小写不敏感；查询里的空白匹配任意空白串
     * （pdfbox 推断出来的换行 / 词间空格），所以跨行的短语也能搜到。
     */
    fun find(text: String, query: String): List<IntRange> {
        val q = query.trim()
        if (q.isEmpty() || text.isEmpty()) return emptyList()
        val pattern = q.split(WHITESPACE).filter { it.isNotEmpty() }.joinToString("\\s+") { Regex.escape(it) }
        val regex = Regex(pattern, setOf(RegexOption.IGNORE_CASE))
        return regex.findAll(text).filter { it.range.last >= it.range.first }.map { it.range.first..it.range.last + 1 }.toList()
    }

    /** 命中所在的那一小段上下文，前后各取约 [radius] 个字符，换行压成空格。返回（前缀, 命中, 后缀）。 */
    fun snippet(text: String, start: Int, end: Int, radius: Int = 24): Triple<String, String, String> {
        val s = (start - radius).coerceAtLeast(0)
        val e = (end + radius).coerceAtMost(text.length)
        fun clean(x: String) = x.replace(WHITESPACE, " ")
        val pre = (if (s > 0) "…" else "") + clean(text.substring(s, start)).trimStart()
        val post = clean(text.substring(end, e)).trimEnd() + if (e < text.length) "…" else ""
        return Triple(pre, clean(text.substring(start, end)), post)
    }

    private val WHITESPACE = Regex("\\s+")
}

/**
 * 搜索结果的游标：命中按（页, 位置）排好，[current] 指向当前那一个，前后翻会绕回。
 * 搜索是边搜边出结果的，[append] 只在末尾追加（按页递增搜，所以顺序天然成立）。
 */
class SearchResults(val query: String, hits: List<SearchHit> = emptyList(), val current: Int = -1) {
    val hits: List<SearchHit> = hits

    val size: Int get() = hits.size
    val currentHit: SearchHit? get() = hits.getOrNull(current)

    fun append(more: List<SearchHit>): SearchResults = SearchResults(query, hits + more, current)

    fun select(index: Int): SearchResults =
        if (hits.isEmpty()) this else SearchResults(query, hits, ((index % size) + size) % size)

    fun next(): SearchResults = select(if (current < 0) 0 else current + 1)

    fun prev(): SearchResults = select(if (current < 0) size - 1 else current - 1)

    /** 从阅读位置出发的第一个命中：[page] 及之后的第一个；后面没有就绕回第一个。 */
    fun firstFrom(page: Int): Int {
        if (hits.isEmpty()) return -1
        val i = hits.indexOfFirst { it.page >= page }
        return if (i >= 0) i else 0
    }

    fun onPage(page: Int): List<SearchHit> = hits.filter { it.page == page }
}
