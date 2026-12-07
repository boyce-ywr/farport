package com.ywr.waypoint.feature.files.preview

import com.ywr.waypoint.core.files.CodeLanguage

/** 词法类别；具体颜色由主题 token（`FilesColors.syntax`）决定，深浅两套。 */
enum class TokenType { Keyword, String, Number, Comment, Type, Annotation, Tag, Attribute, Heading, Emphasis, Link, Punctuation }

/** 一行里的一个着色区间 `[start, end)`。没被任何区间覆盖的字符用正文色。 */
class Token(val start: Int, val end: Int, val type: TokenType)

/**
 * 逐行的轻量语法高亮（Kotlin / JSON / Markdown / Shell / XML）。
 *
 * 不是完整的词法分析器：只求「看着对」且绝不卡——每行一次线性扫描、不回溯、不用正则。
 * 跨行结构（块注释、多行字符串、围栏代码块、XML 注释/CDATA）通过一个 Int 状态在行间传递：
 * `highlight(行, 上一行返回的状态)`。从文件中间开始（大文件跳读）时传 [INITIAL]，
 * 最多是当前这个跨行结构着色不准，过了它就恢复。
 */
object SyntaxHighlighter {
    const val INITIAL = 0

    class Result(val tokens: List<Token>, val endState: Int)

    fun highlight(language: CodeLanguage, line: String, state: Int = INITIAL): Result {
        val out = ArrayList<Token>()
        val end = when (language) {
            CodeLanguage.Kotlin -> kotlin(line, state, out)
            CodeLanguage.Json -> json(line, out)
            CodeLanguage.Markdown -> markdown(line, state, out)
            CodeLanguage.Shell -> shell(line, state, out)
            CodeLanguage.Xml -> xml(line, state, out)
        }
        return Result(out, end)
    }

    // ── Kotlin ──────────────────────────────────────────────────────────────
    private const val KT_BLOCK_COMMENT = 1 // 低 8 位是类型，高位是块注释嵌套深度
    private const val KT_RAW_STRING = 2

    private val KT_KEYWORDS = setOf(
        "package", "import", "class", "interface", "object", "fun", "val", "var", "typealias", "constructor", "init",
        "this", "super", "if", "else", "when", "for", "while", "do", "return", "break", "continue", "throw", "try",
        "catch", "finally", "is", "in", "as", "null", "true", "false", "by", "get", "set", "where", "out",
        "public", "private", "protected", "internal", "open", "abstract", "final", "override", "sealed", "data",
        "enum", "annotation", "inner", "companion", "inline", "noinline", "crossinline", "reified", "suspend",
        "operator", "infix", "tailrec", "external", "const", "lateinit", "vararg", "expect", "actual", "value",
    )

    private fun kotlin(s: String, state: Int, out: MutableList<Token>): Int {
        var i = 0
        val n = s.length
        var depth = if (state and 0xff == KT_BLOCK_COMMENT) state shr 8 else 0
        var raw = state == KT_RAW_STRING
        if (depth > 0) {
            val start = 0
            i = skipKotlinBlockComment(s, 0, depth).also { depth = it.second }.first
            if (i > start) out += Token(start, i, TokenType.Comment)
            if (depth > 0) return (depth shl 8) or KT_BLOCK_COMMENT
        }
        if (raw) {
            val close = s.indexOf("\"\"\"")
            if (close < 0) {
                if (n > 0) out += Token(0, n, TokenType.String)
                return KT_RAW_STRING
            }
            i = close + 3
            out += Token(0, i, TokenType.String)
            raw = false
        }
        while (i < n) {
            val c = s[i]
            when {
                c == '/' && i + 1 < n && s[i + 1] == '/' -> {
                    out += Token(i, n, TokenType.Comment)
                    return INITIAL
                }
                c == '/' && i + 1 < n && s[i + 1] == '*' -> {
                    val start = i
                    val (next, d) = skipKotlinBlockComment(s, i + 2, 1)
                    out += Token(start, next, TokenType.Comment)
                    if (d > 0) return (d shl 8) or KT_BLOCK_COMMENT
                    i = next
                }
                c == '"' && s.startsWith("\"\"\"", i) -> {
                    val close = s.indexOf("\"\"\"", i + 3)
                    if (close < 0) {
                        out += Token(i, n, TokenType.String)
                        return KT_RAW_STRING
                    }
                    out += Token(i, close + 3, TokenType.String)
                    i = close + 3
                }
                c == '"' || c == '\'' -> {
                    val close = skipQuoted(s, i, c)
                    out += Token(i, close, TokenType.String)
                    i = close
                }
                c == '@' && i + 1 < n && isIdentStart(s[i + 1]) -> {
                    var j = i + 1
                    while (j < n && (isIdentPart(s[j]) || s[j] == ':' || s[j] == '.')) j++
                    out += Token(i, j, TokenType.Annotation)
                    i = j
                }
                c.isDigit() -> {
                    val j = skipNumber(s, i)
                    out += Token(i, j, TokenType.Number)
                    i = j
                }
                isIdentStart(c) -> {
                    var j = i + 1
                    while (j < n && isIdentPart(s[j])) j++
                    val word = s.substring(i, j)
                    when {
                        word in KT_KEYWORDS -> out += Token(i, j, TokenType.Keyword)
                        word[0].isUpperCase() -> out += Token(i, j, TokenType.Type)
                    }
                    i = j
                }
                c == '`' -> {
                    val close = s.indexOf('`', i + 1)
                    i = if (close < 0) n else close + 1
                }
                else -> i++
            }
        }
        return INITIAL
    }

    /** 从 [from] 起在块注释里往前走（Kotlin 的块注释可以嵌套）。返回 (停下的位置, 剩余嵌套深度)。 */
    private fun skipKotlinBlockComment(s: String, from: Int, startDepth: Int): Pair<Int, Int> {
        var i = from
        var depth = startDepth
        while (i < s.length && depth > 0) {
            if (s.startsWith("*/", i)) {
                depth--
                i += 2
            } else if (s.startsWith("/*", i)) {
                depth++
                i += 2
            } else {
                i++
            }
        }
        return i to depth
    }

    // ── JSON ────────────────────────────────────────────────────────────────
    private fun json(s: String, out: MutableList<Token>): Int {
        var i = 0
        val n = s.length
        while (i < n) {
            val c = s[i]
            when {
                c == '"' -> {
                    val close = skipQuoted(s, i, '"')
                    // 后面紧跟冒号的字符串是键
                    var j = close
                    while (j < n && s[j].isWhitespace()) j++
                    out += Token(i, close, if (j < n && s[j] == ':') TokenType.Attribute else TokenType.String)
                    i = close
                }
                c == '-' || c.isDigit() -> {
                    val j = skipNumber(s, if (c == '-') i + 1 else i)
                    if (j > i + (if (c == '-') 1 else 0)) out += Token(i, j, TokenType.Number)
                    i = maxOf(j, i + 1)
                }
                c.isLetter() -> {
                    var j = i + 1
                    while (j < n && s[j].isLetter()) j++
                    val w = s.substring(i, j)
                    if (w == "true" || w == "false" || w == "null") out += Token(i, j, TokenType.Keyword)
                    i = j
                }
                c == '/' && i + 1 < n && s[i + 1] == '/' -> { // JSON5 / jsonc 的行注释
                    out += Token(i, n, TokenType.Comment)
                    return INITIAL
                }
                c == '{' || c == '}' || c == '[' || c == ']' || c == ':' || c == ',' -> {
                    out += Token(i, i + 1, TokenType.Punctuation)
                    i++
                }
                else -> i++
            }
        }
        return INITIAL
    }

    // ── Shell ───────────────────────────────────────────────────────────────
    private const val SH_SINGLE = 1
    private const val SH_DOUBLE = 2

    private val SH_KEYWORDS = setOf(
        "if", "then", "else", "elif", "fi", "for", "while", "until", "do", "done", "case", "esac", "in", "function",
        "select", "return", "exit", "break", "continue", "local", "export", "readonly", "declare", "unset", "source",
        "alias", "set", "shift", "trap", "eval", "exec", "echo", "cd", "test", "time",
    )

    private fun shell(s: String, state: Int, out: MutableList<Token>): Int {
        var i = 0
        val n = s.length
        if (state == SH_SINGLE || state == SH_DOUBLE) {
            val q = if (state == SH_SINGLE) '\'' else '"'
            val close = skipShellString(s, 0, q)
            if (close.first > 0) out += Token(0, close.first, TokenType.String)
            if (!close.second) return state
            i = close.first
        }
        var commandPosition = true
        var expectIn = false
        while (i < n) {
            val c = s[i]
            when {
                c == '#' && (i == 0 || s[i - 1].isWhitespace()) -> {
                    out += Token(i, n, TokenType.Comment)
                    return INITIAL
                }
                c == '\'' || c == '"' -> {
                    val (close, done) = skipShellString(s, i + 1, c)
                    out += Token(i, close, TokenType.String)
                    if (!done) return if (c == '\'') SH_SINGLE else SH_DOUBLE
                    i = close
                    commandPosition = false
                }
                c == '$' -> {
                    var j = i + 1
                    if (j < n && s[j] == '{') {
                        val close = s.indexOf('}', j)
                        j = if (close < 0) n else close + 1
                    } else if (j < n && s[j] == '(') {
                        j++ // 命令替换：只把 `$(` 标出来，里面照常扫描
                    } else if (j < n && isIdentStart(s[j])) {
                        while (j < n && isIdentPart(s[j])) j++
                    } else if (j < n && (s[j].isDigit() || s[j] in "@*#?!-$")) {
                        j++ // $1、$@、$? 这类单字符参数
                    }
                    out += Token(i, j, TokenType.Type)
                    i = j
                    commandPosition = false
                }
                c == '\\' -> i += 2
                c.isDigit() && (i == 0 || !isIdentPart(s[i - 1])) -> {
                    val j = skipNumber(s, i)
                    if (j >= n || !isIdentPart(s[j])) out += Token(i, j, TokenType.Number)
                    i = j
                    commandPosition = false
                }
                isIdentStart(c) -> {
                    var j = i + 1
                    while (j < n && (isIdentPart(s[j]) || s[j] == '-')) j++
                    val word = s.substring(i, j)
                    when {
                        j < n && s[j] == '=' && word.none { it == '-' } -> out += Token(i, j, TokenType.Attribute) // VAR=value
                        commandPosition && word in SH_KEYWORDS -> {
                            out += Token(i, j, TokenType.Keyword)
                            expectIn = word == "for" || word == "case" || word == "select"
                        }
                        // `for x in …` / `case x in` 里的 in 不在命令位置，单独认
                        expectIn && word == "in" -> {
                            out += Token(i, j, TokenType.Keyword)
                            expectIn = false
                        }
                    }
                    i = j
                    // 只有本身处在命令位置的 if/then/do… 后面才又是命令位置；`echo if then` 里的不算
                    commandPosition = commandPosition && word in COMMAND_PREFIXES
                }
                c == '|' || c == ';' || c == '&' || c == '(' || c == '{' -> {
                    out += Token(i, i + 1, TokenType.Punctuation)
                    commandPosition = true
                    i++
                }
                c.isWhitespace() -> i++
                else -> {
                    commandPosition = false
                    i++
                }
            }
        }
        return INITIAL
    }

    private val COMMAND_PREFIXES = setOf("if", "then", "else", "elif", "do", "while", "until", "time", "exec", "eval", "sudo")

    /** 返回 (结束位置, 是否找到了闭合引号)。单引号里没有转义；双引号里 `\` 转义。 */
    private fun skipShellString(s: String, from: Int, quote: Char): Pair<Int, Boolean> {
        var i = from
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && quote == '"') {
                i += 2
                continue
            }
            if (c == quote) return (i + 1) to true
            i++
        }
        return s.length to false
    }

    // ── XML / HTML ──────────────────────────────────────────────────────────
    private const val XML_COMMENT = 1
    private const val XML_CDATA = 2
    private const val XML_TAG = 3 // 标签跨行：属性写在后面几行
    private const val XML_ATTR_DQ = 4
    private const val XML_ATTR_SQ = 5

    private fun xml(s: String, state: Int, out: MutableList<Token>): Int {
        var i = 0
        val n = s.length
        var st = state
        while (i < n || st == XML_ATTR_DQ || st == XML_ATTR_SQ) {
            when (st) {
                XML_COMMENT -> {
                    val close = s.indexOf("-->", i)
                    if (close < 0) {
                        if (i < n) out += Token(i, n, TokenType.Comment)
                        return XML_COMMENT
                    }
                    out += Token(i, close + 3, TokenType.Comment)
                    i = close + 3
                    st = INITIAL
                }
                XML_CDATA -> {
                    val close = s.indexOf("]]>", i)
                    if (close < 0) {
                        if (i < n) out += Token(i, n, TokenType.String)
                        return XML_CDATA
                    }
                    out += Token(i, close + 3, TokenType.String)
                    i = close + 3
                    st = INITIAL
                }
                XML_ATTR_DQ, XML_ATTR_SQ -> {
                    val q = if (st == XML_ATTR_DQ) '"' else '\''
                    val close = s.indexOf(q, i)
                    if (close < 0) {
                        if (i < n) out += Token(i, n, TokenType.String)
                        return st
                    }
                    out += Token(i, close + 1, TokenType.String)
                    i = close + 1
                    st = XML_TAG
                }
                XML_TAG -> {
                    val c = s[i]
                    when {
                        c == '>' -> {
                            out += Token(i, i + 1, TokenType.Punctuation)
                            i++
                            st = INITIAL
                        }
                        c == '/' || c == '?' || c == '=' -> {
                            out += Token(i, i + 1, TokenType.Punctuation)
                            i++
                        }
                        c == '"' || c == '\'' -> {
                            val close = s.indexOf(c, i + 1)
                            if (close < 0) {
                                out += Token(i, n, TokenType.String)
                                return if (c == '"') XML_ATTR_DQ else XML_ATTR_SQ
                            }
                            out += Token(i, close + 1, TokenType.String)
                            i = close + 1
                        }
                        isXmlName(c) -> {
                            var j = i + 1
                            while (j < n && isXmlName(s[j])) j++
                            out += Token(i, j, TokenType.Attribute)
                            i = j
                        }
                        else -> i++
                    }
                }
                else -> {
                    val lt = s.indexOf('<', i)
                    if (lt < 0) return INITIAL
                    i = lt
                    when {
                        s.startsWith("<!--", i) -> {
                            st = XML_COMMENT
                        }
                        s.startsWith("<![CDATA[", i) -> {
                            st = XML_CDATA
                        }
                        else -> {
                            var j = i + 1
                            if (j < n && (s[j] == '/' || s[j] == '?' || s[j] == '!')) j++
                            out += Token(i, j, TokenType.Punctuation)
                            val nameStart = j
                            while (j < n && isXmlName(s[j])) j++
                            if (j > nameStart) out += Token(nameStart, j, TokenType.Tag)
                            i = j
                            st = XML_TAG
                        }
                    }
                }
            }
        }
        return if (st == XML_TAG) XML_TAG else st
    }

    private fun isXmlName(c: Char) = c.isLetterOrDigit() || c == '_' || c == '-' || c == ':' || c == '.'

    // ── Markdown（源码视图）─────────────────────────────────────────────────
    private const val MD_FENCE_BACKTICK = 1
    private const val MD_FENCE_TILDE = 2

    private fun markdown(s: String, state: Int, out: MutableList<Token>): Int {
        val n = s.length
        val trimmed = s.trimStart()
        val indent = n - trimmed.length
        val fence = when {
            trimmed.startsWith("```") -> MD_FENCE_BACKTICK
            trimmed.startsWith("~~~") -> MD_FENCE_TILDE
            else -> 0
        }
        if (state != INITIAL) {
            if (n > 0) out += Token(0, n, TokenType.String)
            return if (fence == state) INITIAL else state
        }
        if (fence != 0) {
            out += Token(0, n, TokenType.String)
            return fence
        }
        when {
            trimmed.startsWith("#") -> {
                val hashes = trimmed.takeWhile { it == '#' }.length
                if (hashes <= 6 && (trimmed.length == hashes || trimmed[hashes] == ' ')) {
                    out += Token(0, n, TokenType.Heading)
                    return INITIAL
                }
            }
            trimmed.startsWith(">") -> out += Token(indent, indent + 1, TokenType.Punctuation)
            trimmed.length >= 2 && trimmed[0] in "-*+" && trimmed[1] == ' ' -> out += Token(indent, indent + 1, TokenType.Punctuation)
            trimmed.isNotEmpty() && trimmed[0].isDigit() -> {
                val digits = trimmed.takeWhile { it.isDigit() }.length
                if (digits < trimmed.length && trimmed[digits] in ".)" && digits + 1 < trimmed.length && trimmed[digits + 1] == ' ') {
                    out += Token(indent, indent + digits + 1, TokenType.Punctuation)
                }
            }
        }
        var i = indent
        while (i < n) {
            val c = s[i]
            when {
                c == '\\' -> i += 2
                c == '`' -> {
                    val close = s.indexOf('`', i + 1)
                    if (close < 0) return INITIAL
                    out += Token(i, close + 1, TokenType.String)
                    i = close + 1
                }
                c == '[' || (c == '!' && i + 1 < n && s[i + 1] == '[') -> {
                    val textEnd = s.indexOf("](", i)
                    val close = if (textEnd < 0) -1 else s.indexOf(')', textEnd)
                    if (close < 0) {
                        i++
                    } else {
                        out += Token(i, close + 1, TokenType.Link)
                        i = close + 1
                    }
                }
                (c == '*' || c == '_') && i + 1 < n && s[i + 1] == c -> {
                    val close = s.indexOf("$c$c", i + 2)
                    if (close < 0) {
                        i += 2
                    } else {
                        out += Token(i, close + 2, TokenType.Emphasis)
                        i = close + 2
                    }
                }
                else -> i++
            }
        }
        return INITIAL
    }

    // ── 公共小工具 ──────────────────────────────────────────────────────────
    private fun isIdentStart(c: Char) = c.isLetter() || c == '_'
    private fun isIdentPart(c: Char) = c.isLetterOrDigit() || c == '_'

    /** 从开引号 [from] 起跳过一个带 `\` 转义的单行字符串，返回闭引号之后的位置（没闭合就到行尾）。 */
    private fun skipQuoted(s: String, from: Int, quote: Char): Int {
        var i = from + 1
        while (i < s.length) {
            val c = s[i]
            if (c == '\\') {
                i += 2
                continue
            }
            if (c == quote) return i + 1
            i++
        }
        return s.length
    }

    private fun skipNumber(s: String, from: Int): Int {
        var i = from
        val n = s.length
        if (i + 1 < n && s[i] == '0' && (s[i + 1] == 'x' || s[i + 1] == 'X' || s[i + 1] == 'b' || s[i + 1] == 'B')) {
            i += 2
            while (i < n && (s[i].isLetterOrDigit() || s[i] == '_')) i++
            return i
        }
        while (i < n && (s[i].isDigit() || s[i] == '_')) i++
        if (i + 1 < n && s[i] == '.' && s[i + 1].isDigit()) {
            i++
            while (i < n && (s[i].isDigit() || s[i] == '_')) i++
        }
        if (i < n && (s[i] == 'e' || s[i] == 'E')) {
            var j = i + 1
            if (j < n && (s[j] == '+' || s[j] == '-')) j++
            if (j < n && s[j].isDigit()) {
                while (j < n && s[j].isDigit()) j++
                i = j
            }
        }
        while (i < n && s[i] in "fFLuUdD") i++
        return i
    }
}
