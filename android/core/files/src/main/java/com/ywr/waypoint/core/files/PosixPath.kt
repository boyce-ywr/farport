package com.ywr.waypoint.core.files

import com.ywr.waypoint.core.base.tx

/** POSIX 风格路径运算。三种后端的路径都长这样，所以面包屑、上级目录、拼接只有这一份实现。 */
object PosixPath {
    const val ROOT = "/"

    /** 规范化：合并重复的 `/`、去掉 `.`、折叠 `..`（不会越过根）、去掉结尾的 `/`。相对路径按相对根处理。 */
    fun normalize(path: String): String {
        val out = ArrayList<String>()
        for (part in path.split('/')) {
            when (part) {
                "", "." -> {}
                ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1)
                else -> out += part
            }
        }
        return if (out.isEmpty()) ROOT else out.joinToString("/", prefix = "/")
    }

    /** 上级目录；根的上级是 null。 */
    fun parent(path: String): String? {
        val p = normalize(path)
        if (p == ROOT) return null
        val i = p.lastIndexOf('/')
        return if (i <= 0) ROOT else p.substring(0, i)
    }

    /** 最后一段；根返回空串。 */
    fun name(path: String): String {
        val p = normalize(path)
        return if (p == ROOT) "" else p.substring(p.lastIndexOf('/') + 1)
    }

    fun join(dir: String, name: String): String {
        require(isValidName(name)) { tx(R.string.files_illegal_file_name, name) }
        val d = normalize(dir)
        return if (d == ROOT) "/$name" else "$d/$name"
    }

    /** 单个文件名是否合法：非空、不是 `.`/`..`、不含 `/` 和 NUL。 */
    fun isValidName(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." && name.none { it == '/' || it == '\u0000' }

    /** [path] 是否等于 [ancestor] 或在它里面。 */
    fun isSameOrInside(path: String, ancestor: String): Boolean {
        val p = normalize(path)
        val a = normalize(ancestor)
        return a == ROOT || p == a || p.startsWith("$a/")
    }

    data class Crumb(val label: String, val path: String)

    /** 面包屑：根 + 每一级。 */
    fun breadcrumbs(path: String, rootLabel: String = ROOT): List<Crumb> {
        val p = normalize(path)
        val out = ArrayList<Crumb>()
        out += Crumb(rootLabel, ROOT)
        if (p == ROOT) return out
        var acc = ""
        for (part in p.substring(1).split('/')) {
            acc += "/$part"
            out += Crumb(part, acc)
        }
        return out
    }

    /** 小写扩展名（不含点）。`a.tar.gz` → `gz`；`.bashrc`、`Makefile`、`a.` → 空串。 */
    fun extension(name: String): String {
        val i = name.lastIndexOf('.')
        return if (i <= 0 || i == name.length - 1) "" else name.substring(i + 1).lowercase()
    }

    /** 去掉扩展名的部分。`.bashrc` 原样返回。 */
    fun baseName(name: String): String {
        val i = name.lastIndexOf('.')
        return if (i <= 0) name else name.substring(0, i)
    }

    /**
     * 在 [taken] 里找一个不冲突的名字：`a.txt` → `a (1).txt` → `a (2).txt`……
     * 比较不区分大小写（外置存储是大小写不敏感的文件系统）。
     */
    fun uniqueName(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val ext = extension(name).let { if (it.isEmpty()) "" else name.substring(name.lastIndexOf('.')) }
        val base = name.removeSuffix(ext)
        var n = 1
        while (true) {
            val candidate = "$base ($n)$ext"
            if (!taken(candidate)) return candidate
            n++
        }
    }
}
