package com.ywr.farport.core.files

/**
 * 把文件管理里的路径变成能直接粘进 shell 的文字（「复制路径」「复制为 cd 命令」「在终端中插入路径」）。
 *
 * 引号**按需**加：只由字母数字和 [SAFE] 组成的路径原样给出（`cd /srv/app`）；出现别的任何字符
 * （空格、`$ ! * ? ( ) & ; ' " \` 反引号、换行……）就整个用单引号包起来，里面的单引号写成 `'\''`
 * （`cd '/srv/it'\''s'`）。单引号里没有任何转义与展开，所以不用逐个字符判断该不该加反斜杠。
 */
object ShellPath {
    /**
     * 复制出去的路径：一律绝对、去掉结尾多余的 `/`（根还是 `/`），别的原样——
     * 不折叠 `..`（有符号链接时会变成另一个目录）、不把 home 换成 `~`（换台机器、换个用户就不对了）。
     */
    fun absolute(path: String): String {
        val p = path.trimEnd('/')
        return if (p.startsWith('/')) p else "/$p"
    }

    /** POSIX shell 里的一个参数：不需要就不加引号。 */
    fun quote(s: String): String =
        if (s.isNotEmpty() && s.all { it.isLetterOrDigit() || it in SAFE }) s else "'" + s.replace("'", "'\\''") + "'"

    /** `cd <目录>`：粘进终端回车就能进去。 */
    fun cd(dir: String): String = "cd " + quote(absolute(dir))

    /** 列表里一项对应的 cd 命令：目录进它自己，文件进它所在的目录（cd 到文件上只会报错）。 */
    fun cdTo(path: String, isDirectory: Boolean): String =
        cd(if (isDirectory) path else PosixPath.parent(absolute(path)) ?: PosixPath.ROOT)

    /**
     * 不加引号也安全的标点。`~` `=` 只在词首才被 shell 展开，而这里的路径总以 `/` 开头；
     * 没列在这里的一律加引号（宁可多包一层，也不去猜某个 shell 会不会展开它）。
     */
    private const val SAFE = "/._-+@%:=,~"
}
