package com.ywr.farport.core.files

/**
 * 目录列表的去重与 Lazy 列表的 key。
 *
 * 列表里同一路径出现两次时，Compose 的 `LazyColumn` 会直接抛 `IllegalArgumentException: Key … was already used`
 * 把整个应用带崩（v1.4.0 真机：Windows OpenSSH 的 `/C:/$Recycle.Bin`）。服务器、SAF 提供方、zip 包都可能给出重复项，
 * 所以：
 * - 数据层用 [distinctByPath] 去重——同一路径只留**第一次出现**的那条（后面的通常是服务器在分批 READDIR 时重发的同一项；
 *   路径相同，后续的打开 / 删除 / 复制也只可能落到同一个对象上，留两行只会让「复制一次、写两遍」这类操作出错）；
 * - 渲染层用 [lazyKeys] 生成 key——即使上游漏了去重，key 也一定唯一，不会再崩。
 *
 * 规范化（[keyOf]）只合并重复的 `/`、去掉结尾的 `/`，**不折叠大小写**（Windows / SAF 上 `Foo` 与 `foo` 可能是两个东西，
 * 折叠会把其中一个藏起来），也**不折叠** `.` / `..`（那是路径语义，不是写法差异）。
 */
object FileListing {
    /** 路径的比较形式：`//a//b/` → `/a/b`；根仍是 `/`；大小写原样。 */
    fun keyOf(path: String): String {
        if (path.indexOf("//") < 0 && (path.length <= 1 || !path.endsWith('/'))) return path
        val sb = StringBuilder(path.length)
        for (c in path) {
            if (c == '/' && sb.isNotEmpty() && sb[sb.length - 1] == '/') continue
            sb.append(c)
        }
        while (sb.length > 1 && sb[sb.length - 1] == '/') sb.setLength(sb.length - 1)
        return sb.toString()
    }

    /** 按 [keyOf] 去重，保留第一次出现的条目、保持原顺序。没有重复时原样返回同一个列表。 */
    fun distinctByPath(entries: List<FileEntry>): List<FileEntry> {
        if (entries.size < 2) return entries
        val seen = HashSet<String>(entries.size * 2)
        var out: ArrayList<FileEntry>? = null
        for ((i, e) in entries.withIndex()) {
            if (seen.add(keyOf(e.path))) {
                out?.add(e)
            } else if (out == null) {
                out = ArrayList<FileEntry>(entries.size).apply { addAll(entries.subList(0, i)) }
            }
        }
        return out ?: entries
    }

    /** [entries] 里有几条会被 [distinctByPath] 去掉。 */
    fun duplicateCount(entries: List<FileEntry>): Int = entries.size - distinctByPath(entries).size

    /**
     * 与 [entries] 一一对应的 Lazy 列表 key，保证两两不同：一般就是 [keyOf]；撞了的第 n 个（n ≥ 1）
     * 追加 `NUL#n`——NUL 不可能出现在路径里，所以不会和别的真实路径撞。
     */
    fun lazyKeys(entries: List<FileEntry>): List<String> {
        val used = HashSet<String>(entries.size * 2)
        val out = ArrayList<String>(entries.size)
        for (e in entries) {
            val base = keyOf(e.path)
            var key = base
            var n = 0
            while (!used.add(key)) key = base + "\u0000#" + (++n)
            out += key
        }
        return out
    }
}
