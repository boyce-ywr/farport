package com.ywr.farport.core.mux

import com.ywr.farport.core.base.tx

/** 主、次版本号（`tmux 3.6` → 3.6，`herdr 0.9.5` → 0.9）。 */
data class MuxVersion(val major: Int, val minor: Int) : Comparable<MuxVersion> {
    override fun compareTo(other: MuxVersion): Int = compareValuesBy(this, other, MuxVersion::major, MuxVersion::minor)
    override fun toString(): String = "$major.$minor"
}

/**
 * 远端的终端多路复用器。语义照 macOS 版 `MultiplexerKind`（`Sources/WorkbenchCore/Multiplexer.swift`）：
 * tmux 可以后台创建会话；herdr 没有可靠的后台创建方式，新建要在终端里跑 `herdr --session <名>`。
 * （macOS 版还支持 Zellij，安卓版暂未接入。）
 */
enum class MuxKind(val id: String, val title: String, val minimum: MuxVersion) {
    Tmux("tmux", "tmux", MuxVersion(0, 0)),
    Herdr("herdr", "herdr", MuxVersion(0, 9)),
    ;

    val executable: String get() = id

    /** 会话能不能不进终端、在后台建出来（tmux `new-session -d`）。herdr 不能：交给终端执行 `herdr --session`。 */
    val createsInBackground: Boolean get() = this == Tmux

    fun supports(version: MuxVersion): Boolean = version >= minimum

    /**
     * 会话名不合法时返回给用户看的原因；合法返回 null。
     *
     * 与 macOS 一致：限 ASCII 字母、数字、`.`、`_`、`-`，1–64 个字符，不能以 `.` 或 `-` 开头（避开 Shell、Socket 路径与
     * 工具自身校验的差异）。tmux 另外不能含 `.`：tmux 会把会话名里的 `.` / `:` 悄悄换成 `_`
     * （3.6 实测 `new -s a.b` 建出来的是 `a_b`），macOS 版 tmux 也拒绝句点。
     */
    fun nameProblem(name: String): String? {
        val ok = name.isNotEmpty() && name.length <= MAX_NAME && name[0] != '-' && name[0] != '.' &&
            name.all { it.isAsciiLetterOrDigit() || it == '_' || it == '-' || (it == '.' && this != Tmux) }
        return if (ok) null else tx(if (this == Tmux) R.string.mux_name_rule_tmux else R.string.mux_name_rule, title)
    }

    fun isValidName(name: String): Boolean = nameProblem(name) == null

    /** @throws MuxException 名字不合法 */
    fun requireValidName(name: String) {
        nameProblem(name)?.let { throw MuxException(it) }
    }

    companion object {
        const val MAX_NAME = 64

        fun fromId(id: String?): MuxKind? = entries.firstOrNull { it.id == id }

        /**
         * 从 `tmux 3.6`、`tmux 3.3a`、`herdr 0.9.5`、`zellij 0.44.1` 一类输出里取主、次版本：第一个以数字开头的词，
         * 按 `.` 切开，次版本取开头的数字（`3a` → 3）。tmux 的开发版写成 `tmux next-3.6`，取 `-` 后面那段。
         * 认不出来返回 null。
         */
        fun parseVersion(text: String): MuxVersion? {
            val token = text.split(' ', '\n', '\t', '\r').asSequence()
                .map { t -> if (t.firstOrNull()?.isDigit() == true) t else t.substringAfterLast('-', "") }
                .firstOrNull { it.firstOrNull()?.isDigit() == true } ?: return null
            val parts = token.split('.')
            val major = parts[0].takeWhile(Char::isDigit).toIntOrNull() ?: return null
            val minor = parts.getOrNull(1)?.takeWhile(Char::isDigit)?.toIntOrNull() ?: 0
            return MuxVersion(major, minor)
        }

        private fun Char.isAsciiLetterOrDigit(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
    }
}

/** 给用户看的失败（消息可直接展示）。 */
class MuxException(message: String) : Exception(message)

/** 会话名的默认值。 */
object MuxNames {
    const val BASE = "work"

    /** 会话页「新建会话」的默认名：`work`，被占了就 `work-2`、`work-3`…… */
    fun suggest(existing: Collection<String>, base: String = BASE): String {
        if (base !in existing) return base
        var i = 2
        while ("$base-$i" in existing) i++
        return "$base-$i"
    }

    /**
     * 点主机时新建会话的默认名：`<主机名>-1`，被占了就 `-2`、`-3`……主机名先洗成 [kind] 允许的字符（校验与 macOS 一致，见
     * [MuxKind.nameProblem]）：不允许的字符（空格、中文、tmux 的 `.`）换成 `-`、连续的合并，去掉开头的 `-` / `.` 与结尾的 `-`；
     * 洗完是空的（纯中文名）用 [BASE]。总长不超过 [MuxKind.MAX_NAME]。结果一定通过 [MuxKind.isValidName]。
     */
    fun forHost(hostName: String, kind: MuxKind, existing: Collection<String> = emptyList()): String {
        val base = sanitize(hostName, kind).ifEmpty { BASE }
        var i = 1
        while (true) {
            val suffix = "-$i"
            val name = base.take(MuxKind.MAX_NAME - suffix.length).trimEnd('-', '.') + suffix
            if (name !in existing) return name
            i++
        }
    }

    private fun sanitize(raw: String, kind: MuxKind): String {
        val sb = StringBuilder()
        for (c in raw.trim()) {
            val ok = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-' || (c == '.' && kind != MuxKind.Tmux)
            val ch = if (ok) c else '-'
            if (ch == '-' && sb.endsWith("-")) continue
            sb.append(ch)
        }
        return sb.toString().trimStart('-', '.').trimEnd('-')
    }
}
