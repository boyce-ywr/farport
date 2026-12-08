package com.ywr.farport.feature.files.preview

/**
 * PDF 目录（outline / 书签）。[page] 是 0 起的页下标，-1 表示条目没有指向本文档里的页（外链、坏目标）。
 * [open] 是文档自己声明的默认展开状态（/Count 为正）；[top] 是目标在页内的上沿（0..1，自上而下），未知为 -1。
 */
class OutlineNode(
    val title: String,
    val page: Int,
    val children: List<OutlineNode> = emptyList(),
    val open: Boolean = false,
    val top: Float = -1f,
)

/** 目录面板里的一行：拍平之后的节点 + 缩进层级 + 稳定的 id（从根开始的下标路径，如 "0.2.1"）。 */
data class OutlineRow(val node: OutlineNode, val id: String, val depth: Int, val expandable: Boolean, val expanded: Boolean)

object OutlineTree {
    /** 按展开状态拍平成要显示的行（折叠的节点不展开子孙）。 */
    fun rows(roots: List<OutlineNode>, expanded: Set<String>): List<OutlineRow> {
        val out = ArrayList<OutlineRow>()
        fun walk(nodes: List<OutlineNode>, prefix: String, depth: Int) {
            nodes.forEachIndexed { i, n ->
                val id = if (prefix.isEmpty()) "$i" else "$prefix.$i"
                val open = id in expanded
                out += OutlineRow(n, id, depth, n.children.isNotEmpty(), open && n.children.isNotEmpty())
                if (open && n.children.isNotEmpty()) walk(n.children, id, depth + 1)
            }
        }
        walk(roots, "", 0)
        return out
    }

    /**
     * 初始展开状态：尊重文档的 /Count（作者说要展开的就展开）；文档一个都没声明时，
     * 目录不长（≤ [smallTree] 个节点）就全展开，否则只展开第一层。
     */
    fun initialExpanded(roots: List<OutlineNode>, smallTree: Int = 40): Set<String> {
        val declared = HashSet<String>()
        val all = HashSet<String>()
        val top = HashSet<String>()
        var count = 0
        fun walk(nodes: List<OutlineNode>, prefix: String, depth: Int) {
            nodes.forEachIndexed { i, n ->
                count++
                val id = if (prefix.isEmpty()) "$i" else "$prefix.$i"
                if (n.children.isNotEmpty()) {
                    all += id
                    if (depth == 0) top += id
                    if (n.open) declared += id
                    walk(n.children, id, depth + 1)
                }
            }
        }
        walk(roots, "", 0)
        return when {
            declared.isNotEmpty() -> declared
            count <= smallTree -> all
            else -> top
        }
    }

    /** 展开 / 收起一个节点。 */
    fun toggle(expanded: Set<String>, id: String): Set<String> = if (id in expanded) expanded - id else expanded + id

    /** 当前阅读位置所在的章节：页码不超过 [page] 的最后一行（行是按文档顺序排的）。 */
    fun currentRow(rows: List<OutlineRow>, page: Int): Int {
        var best = -1
        rows.forEachIndexed { i, r -> if (r.node.page in 0..page) best = i }
        return best
    }

    /** 节点总数（目录面板显示用）。 */
    fun count(roots: List<OutlineNode>): Int = roots.sumOf { 1 + count(it.children) }
}
