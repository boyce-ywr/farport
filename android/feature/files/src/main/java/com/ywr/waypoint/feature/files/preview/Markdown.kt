package com.ywr.waypoint.feature.files.preview

/** Markdown 的块级结构。渲染在 `MarkdownPreview.kt`，这里只有纯解析（可在 JVM 上单测）。 */
sealed interface MdBlock {
    data class Heading(val level: Int, val content: List<MdInline>) : MdBlock
    data class Paragraph(val content: List<MdInline>) : MdBlock
    data class CodeBlock(val language: String, val code: String) : MdBlock
    data class Quote(val blocks: List<MdBlock>) : MdBlock
    data class ListBlock(val ordered: Boolean, val start: Int, val items: List<ListItem>) : MdBlock
    data class Table(val header: List<List<MdInline>>, val aligns: List<Align>, val rows: List<List<List<MdInline>>>) : MdBlock
    data class Image(val alt: String, val url: String) : MdBlock
    data object Rule : MdBlock

    /** [task]：null 不是任务项；true/false 是 `- [x]` / `- [ ]`。 */
    data class ListItem(val blocks: List<MdBlock>, val task: Boolean? = null)

    enum class Align { Left, Center, Right }
}

sealed interface MdInline {
    data class Text(val text: String) : MdInline
    data class Bold(val content: List<MdInline>) : MdInline
    data class Italic(val content: List<MdInline>) : MdInline
    data class Strike(val content: List<MdInline>) : MdInline
    data class Code(val code: String) : MdInline
    data class Link(val content: List<MdInline>, val url: String) : MdInline
    data class Image(val alt: String, val url: String) : MdInline
    data object LineBreak : MdInline
}

/**
 * 自写的 Markdown 解析器：CommonMark 的常用子集 + GFM 表格 / 删除线 / 任务列表。
 * 覆盖：ATX 与 Setext 标题、段落（软/硬换行）、围栏与缩进代码块、引用（可嵌套）、
 * 有序/无序列表（可嵌套、可含多段）、表格、分隔线、图片；行内的粗体/斜体/删除线/行内代码/链接/图片/自动链接/转义。
 * 不支持：HTML 块（原样当文本）、脚注、引用式链接定义。输入规模线性，无回溯爆炸。
 */
object Markdown {

    fun parse(text: String): List<MdBlock> = parseBlocks(text.replace("\r\n", "\n").replace('\r', '\n').split('\n'), 0)

    private const val MAX_DEPTH = 12

    private fun parseBlocks(lines: List<String>, depth: Int): List<MdBlock> {
        val out = ArrayList<MdBlock>()
        var i = 0
        val para = ArrayList<String>()

        fun flushParagraph() {
            if (para.isEmpty()) return
            emitParagraph(para, out)
            para.clear()
        }

        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trimStart()
            val indent = indentOf(line)

            if (trimmed.isEmpty()) {
                flushParagraph()
                i++
                continue
            }

            // 围栏代码块
            val fence = fenceOf(trimmed)
            if (fence != null && indent < 4) {
                flushParagraph()
                val lang = trimmed.substring(fence.length).trim().substringBefore(' ').trim('`')
                val body = ArrayList<String>()
                i++
                while (i < lines.size) {
                    val t = lines[i].trimStart()
                    if (t.startsWith(fence) && t.trim().all { it == fence[0] }) {
                        i++
                        break
                    }
                    body += stripIndent(lines[i], indent)
                    i++
                }
                out += MdBlock.CodeBlock(lang, body.joinToString("\n"))
                continue
            }

            // 缩进代码块（不能打断段落）
            if (indent >= 4 && para.isEmpty()) {
                val body = ArrayList<String>()
                while (i < lines.size && (lines[i].isBlank() || indentOf(lines[i]) >= 4)) {
                    body += stripIndent(lines[i], 4)
                    i++
                }
                while (body.isNotEmpty() && body.last().isBlank()) body.removeAt(body.size - 1)
                out += MdBlock.CodeBlock("", body.joinToString("\n"))
                continue
            }

            // Setext 标题：上一行是段落，这一行全是 = 或 -
            if (para.size == 1 && indent < 4 && isSetextUnderline(trimmed)) {
                out += MdBlock.Heading(if (trimmed[0] == '=') 1 else 2, parseInline(para[0].trim()))
                para.clear()
                i++
                continue
            }

            // 分隔线
            if (indent < 4 && isRule(trimmed)) {
                flushParagraph()
                out += MdBlock.Rule
                i++
                continue
            }

            // ATX 标题
            val level = headingLevel(trimmed)
            if (level > 0 && indent < 4) {
                flushParagraph()
                val body = trimmed.substring(level).trim().trimEnd('#').trimEnd()
                out += MdBlock.Heading(level, parseInline(body))
                i++
                continue
            }

            // 引用
            if (trimmed.startsWith(">") && indent < 4) {
                flushParagraph()
                val inner = ArrayList<String>()
                while (i < lines.size) {
                    val t = lines[i].trimStart()
                    if (t.startsWith(">")) {
                        inner += t.substring(1).removePrefix(" ")
                    } else if (t.isNotEmpty() && inner.isNotEmpty() && inner.last().isNotBlank() && !startsBlock(t)) {
                        inner += t // 懒续行
                    } else {
                        break
                    }
                    i++
                }
                out += MdBlock.Quote(if (depth < MAX_DEPTH) parseBlocks(inner, depth + 1) else listOf(MdBlock.Paragraph(parseInline(inner.joinToString(" ")))))
                continue
            }

            // 列表
            val marker = listMarker(line)
            if (marker != null && (para.isEmpty() || !marker.ordered || marker.number == 1)) {
                flushParagraph()
                val items = ArrayList<MdBlock.ListItem>()
                val ordered = marker.ordered
                val start = marker.number
                while (i < lines.size) {
                    val m = listMarker(lines[i]) ?: break
                    if (m.ordered != ordered || m.indent > marker.indent + 3 || m.indent < marker.indent) break
                    val body = ArrayList<String>()
                    body += lines[i].substring(minOf(m.contentIndent, lines[i].length))
                    i++
                    while (i < lines.size) {
                        val l = lines[i]
                        if (l.isBlank()) {
                            // 空行之后还有缩进内容才算这一项的续段
                            var k = i + 1
                            while (k < lines.size && lines[k].isBlank()) k++
                            if (k < lines.size && indentOf(lines[k]) >= m.contentIndent) {
                                body += ""
                                i++
                                continue
                            }
                            break
                        }
                        val ind = indentOf(l)
                        if (ind >= m.contentIndent) {
                            body += stripIndent(l, m.contentIndent)
                        } else if (listMarker(l) != null || startsBlock(l.trimStart())) {
                            break
                        } else if (body.last().isNotBlank()) {
                            body += l.trimStart() // 懒续行
                        } else {
                            break
                        }
                        i++
                    }
                    var task: Boolean? = null
                    val first = body[0]
                    if (first.length >= 3 && first[0] == '[' && first[2] == ']' && (first.length == 3 || first[3] == ' ')) {
                        when (first[1]) {
                            ' ' -> task = false
                            'x', 'X' -> task = true
                        }
                        if (task != null) body[0] = first.substring(3).trimStart()
                    }
                    val blocks = if (depth < MAX_DEPTH) parseBlocks(body, depth + 1) else listOf(MdBlock.Paragraph(parseInline(body.joinToString(" "))))
                    items += MdBlock.ListItem(blocks, task)
                    // 项与项之间的空行
                    while (i < lines.size && lines[i].isBlank()) {
                        var k = i
                        while (k < lines.size && lines[k].isBlank()) k++
                        if (k < lines.size && listMarker(lines[k])?.let { it.ordered == ordered && it.indent == marker.indent } == true) i = k else break
                    }
                }
                out += MdBlock.ListBlock(ordered, start, items)
                continue
            }

            // 表格：这一行有 |，下一行是分隔行
            if (para.isEmpty() && line.contains('|') && i + 1 < lines.size) {
                val aligns = tableAligns(lines[i + 1])
                val header = splitRow(line)
                if (aligns != null && aligns.size == header.size) {
                    val rows = ArrayList<List<List<MdInline>>>()
                    i += 2
                    while (i < lines.size && lines[i].isNotBlank() && lines[i].contains('|')) {
                        val cells = splitRow(lines[i])
                        rows += List(header.size) { c -> parseInline(cells.getOrElse(c) { "" }) }
                        i++
                    }
                    out += MdBlock.Table(header.map(::parseInline), aligns, rows)
                    continue
                }
            }

            para += line
            i++
        }
        flushParagraph()
        return out
    }

    /** 段落收尾：处理硬换行；整段只有图片时拆成图片块，图文混排时按顺序拆开。 */
    private fun emitParagraph(lines: List<String>, out: MutableList<MdBlock>) {
        val sb = StringBuilder()
        for ((k, raw) in lines.withIndex()) {
            val hard = raw.endsWith("  ") || raw.endsWith("\\")
            val l = raw.trim().removeSuffix("\\")
            sb.append(l)
            if (k < lines.size - 1) sb.append(if (hard) HARD_BREAK else ' ')
        }
        val inline = parseInline(sb.toString())
        if (inline.none { it is MdInline.Image }) {
            out += MdBlock.Paragraph(inline)
            return
        }
        val run = ArrayList<MdInline>()
        fun flushRun() {
            val meaningful = run.any { it !is MdInline.LineBreak && !(it is MdInline.Text && it.text.isBlank()) }
            if (meaningful) out += MdBlock.Paragraph(run.toList())
            run.clear()
        }
        for (x in inline) {
            if (x is MdInline.Image) {
                flushRun()
                out += MdBlock.Image(x.alt, x.url)
            } else {
                run += x
            }
        }
        flushRun()
    }

    private const val HARD_BREAK = '\u000B'

    // ── 块级识别 ────────────────────────────────────────────────────────────

    private fun indentOf(line: String): Int {
        var n = 0
        for (c in line) {
            when (c) {
                ' ' -> n++
                '\t' -> n += 4 - n % 4
                else -> return n
            }
        }
        return n
    }

    /** 去掉最多 [columns] 列的前导空白。 */
    private fun stripIndent(line: String, columns: Int): String {
        var col = 0
        var i = 0
        while (i < line.length && col < columns) {
            when (line[i]) {
                ' ' -> col++
                '\t' -> col += 4 - col % 4
                else -> return line.substring(i)
            }
            i++
        }
        return line.substring(i)
    }

    private fun fenceOf(trimmed: String): String? {
        val c = trimmed.firstOrNull() ?: return null
        if (c != '`' && c != '~') return null
        val n = trimmed.takeWhile { it == c }.length
        if (n < 3) return null
        if (c == '`' && trimmed.indexOf('`', n) >= 0) return null // 信息串里不能再有反引号
        return trimmed.substring(0, n)
    }

    private fun headingLevel(trimmed: String): Int {
        val n = trimmed.takeWhile { it == '#' }.length
        return if (n in 1..6 && (trimmed.length == n || trimmed[n] == ' ' || trimmed[n] == '\t')) n else 0
    }

    private fun isRule(trimmed: String): Boolean {
        val c = trimmed.firstOrNull() ?: return false
        if (c != '-' && c != '*' && c != '_') return false
        var count = 0
        for (ch in trimmed) {
            when (ch) {
                c -> count++
                ' ', '\t' -> {}
                else -> return false
            }
        }
        return count >= 3
    }

    private fun isSetextUnderline(trimmed: String): Boolean {
        val t = trimmed.trimEnd()
        return t.isNotEmpty() && (t.all { it == '=' } || t.all { it == '-' })
    }

    private class Marker(val ordered: Boolean, val number: Int, val indent: Int, val contentIndent: Int)

    private fun listMarker(line: String): Marker? {
        val indent = indentOf(line)
        val t = line.trimStart()
        if (t.isEmpty()) return null
        val lead = line.length - t.length
        if (t[0] == '-' || t[0] == '*' || t[0] == '+') {
            if (t.length == 1) return Marker(false, 1, indent, lead + 2)
            if (t[1] != ' ' && t[1] != '\t') return null
            if (isRule(t)) return null
            return Marker(false, 1, indent, lead + 2)
        }
        val digits = t.takeWhile { it.isDigit() }.length
        if (digits in 1..9 && digits < t.length && (t[digits] == '.' || t[digits] == ')') &&
            (digits + 1 == t.length || t[digits + 1] == ' ' || t[digits + 1] == '\t')
        ) {
            return Marker(true, t.substring(0, digits).toInt(), indent, lead + digits + 2)
        }
        return null
    }

    /** 这一行是不是另一个块的开头（用来结束懒续行）。 */
    private fun startsBlock(trimmed: String): Boolean =
        trimmed.startsWith(">") || headingLevel(trimmed) > 0 || fenceOf(trimmed) != null || isRule(trimmed)

    private fun splitRow(line: String): List<String> {
        var t = line.trim()
        if (t.startsWith("|")) t = t.substring(1)
        if (t.endsWith("|") && !t.endsWith("\\|")) t = t.substring(0, t.length - 1)
        val cells = ArrayList<String>()
        val sb = StringBuilder()
        var i = 0
        var inCode = false
        while (i < t.length) {
            val c = t[i]
            when {
                c == '\\' && i + 1 < t.length && t[i + 1] == '|' -> {
                    sb.append('|')
                    i++
                }
                c == '`' -> {
                    inCode = !inCode
                    sb.append(c)
                }
                c == '|' && !inCode -> {
                    cells += sb.toString().trim()
                    sb.setLength(0)
                }
                else -> sb.append(c)
            }
            i++
        }
        cells += sb.toString().trim()
        return cells
    }

    private fun tableAligns(line: String): List<MdBlock.Align>? {
        if (!line.contains('-')) return null
        val cells = splitRow(line)
        val out = ArrayList<MdBlock.Align>(cells.size)
        for (cell in cells) {
            val c = cell.trim()
            val core = c.trim(':')
            if (core.isEmpty() || core.any { it != '-' }) return null
            out += when {
                c.startsWith(":") && c.endsWith(":") -> MdBlock.Align.Center
                c.endsWith(":") -> MdBlock.Align.Right
                else -> MdBlock.Align.Left
            }
        }
        return out
    }

    // ── 行内 ────────────────────────────────────────────────────────────────

    fun parseInline(text: String): List<MdInline> = InlineParser(text).parse(0, text.length, 0)

    private class InlineParser(private val s: String) {
        fun parse(from: Int, to: Int, depth: Int): List<MdInline> {
            val out = ArrayList<MdInline>()
            val plain = StringBuilder()
            fun flush() {
                if (plain.isNotEmpty()) {
                    out += MdInline.Text(plain.toString())
                    plain.setLength(0)
                }
            }
            var i = from
            while (i < to) {
                val c = s[i]
                when {
                    c == HARD_BREAK -> {
                        flush()
                        out += MdInline.LineBreak
                        i++
                    }
                    c == '\\' && i + 1 < to && isPunct(s[i + 1]) -> {
                        plain.append(s[i + 1])
                        i += 2
                    }
                    c == '`' -> {
                        val ticks = run(i, to, '`')
                        val close = findRun(i + ticks, to, '`', ticks)
                        if (close < 0) {
                            plain.append(s, i, i + ticks)
                            i += ticks
                        } else {
                            flush()
                            out += MdInline.Code(s.substring(i + ticks, close).trim(' '))
                            i = close + ticks
                        }
                    }
                    c == '!' && i + 1 < to && s[i + 1] == '[' -> {
                        val link = linkAt(i + 1, to)
                        if (link == null) {
                            plain.append(c)
                            i++
                        } else {
                            flush()
                            out += MdInline.Image(s.substring(i + 2, link.textEnd), link.url)
                            i = link.end
                        }
                    }
                    c == '[' -> {
                        val link = linkAt(i, to)
                        if (link == null || depth > 8) {
                            plain.append(c)
                            i++
                        } else {
                            flush()
                            out += MdInline.Link(parse(i + 1, link.textEnd, depth + 1), link.url)
                            i = link.end
                        }
                    }
                    c == '<' -> {
                        val close = s.indexOf('>', i + 1)
                        val body = if (close in (i + 1) until to) s.substring(i + 1, close) else ""
                        if (body.startsWith("http://") || body.startsWith("https://") || body.startsWith("mailto:")) {
                            flush()
                            out += MdInline.Link(listOf(MdInline.Text(body.removePrefix("mailto:"))), body)
                            i = close + 1
                        } else {
                            plain.append(c)
                            i++
                        }
                    }
                    (c == 'h') && (s.startsWith("http://", i) || s.startsWith("https://", i)) &&
                        (i == from || !s[i - 1].isLetterOrDigit()) -> {
                        var j = i
                        while (j < to && !s[j].isWhitespace() && s[j] != '<' && s[j] != HARD_BREAK) j++
                        while (j > i && s[j - 1] in ".,;:!?)\"'\uFF0C\u3002\uFF1B\uFF1A\uFF01\uFF1F\uFF09\u300D\u300F") j--
                        flush()
                        val url = s.substring(i, j)
                        out += MdInline.Link(listOf(MdInline.Text(url)), url)
                        i = j
                    }
                    c == '~' && i + 1 < to && s[i + 1] == '~' -> {
                        val close = s.indexOf("~~", i + 2)
                        if (close < 0 || close >= to || close == i + 2 || depth > 8) {
                            plain.append("~~")
                            i += 2
                        } else {
                            flush()
                            out += MdInline.Strike(parse(i + 2, close, depth + 1))
                            i = close + 2
                        }
                    }
                    c == '*' || c == '_' -> {
                        val n = run(i, to, c).coerceAtMost(3)
                        val close = if (canOpen(i, n, to, c) && depth <= 8) findCloser(i + n, to, c, n) else -1
                        if (close < 0) {
                            plain.append(s, i, i + n)
                            i += n
                        } else {
                            flush()
                            val inner = parse(i + n, close, depth + 1)
                            out += when (n) {
                                1 -> MdInline.Italic(inner)
                                2 -> MdInline.Bold(inner)
                                else -> MdInline.Bold(listOf(MdInline.Italic(inner)))
                            }
                            i = close + n
                        }
                    }
                    else -> {
                        plain.append(c)
                        i++
                    }
                }
            }
            flush()
            return out
        }

        private fun run(from: Int, to: Int, c: Char): Int {
            var j = from
            while (j < to && s[j] == c) j++
            return j - from
        }

        /** 找一段长度恰好为 [len] 的连续 [c]。 */
        private fun findRun(from: Int, to: Int, c: Char, len: Int): Int {
            var j = from
            while (j < to) {
                if (s[j] == c) {
                    val n = run(j, to, c)
                    if (n == len) return j
                    j += n
                } else {
                    j++
                }
            }
            return -1
        }

        /** 开强调符的条件：后面不是空白；`_` 还要求前面不是字母数字（`snake_case` 不算强调）。 */
        private fun canOpen(at: Int, n: Int, to: Int, c: Char): Boolean {
            if (at + n >= to || s[at + n].isWhitespace()) return false
            if (c == '_' && at > 0 && s[at - 1].isLetterOrDigit()) return false
            return true
        }

        private fun findCloser(from: Int, to: Int, c: Char, n: Int): Int {
            var j = from
            while (j < to) {
                val ch = s[j]
                when {
                    ch == '\\' -> j += 2
                    ch == '`' -> {
                        // 跳过行内代码，里面的 * 不算
                        val ticks = run(j, to, '`')
                        val close = findRun(j + ticks, to, '`', ticks)
                        j = if (close < 0) j + ticks else close + ticks
                    }
                    ch == c -> {
                        val len = run(j, to, c)
                        val prevOk = j > from && !s[j - 1].isWhitespace()
                        val nextOk = j + len < to && !s[j + len].isWhitespace()
                        val wordOk = c != '_' || j + len >= to || !s[j + len].isLetterOrDigit()
                        when {
                            len == n && prevOk && wordOk -> return j
                            // 前面是空白、后面不是：这是里层另开的一段强调，整段跳过
                            !prevOk && nextOk && len != n -> {
                                val inner = findCloser(j + len, to, c, len.coerceAtMost(3))
                                j = if (inner < 0) j + len else inner + len.coerceAtMost(3)
                            }
                            len > n && prevOk && wordOk -> return j + (len - n) // 多出来的星号留给里层
                            else -> j += len
                        }
                    }
                    else -> j++
                }
            }
            return -1
        }

        private class LinkSpan(val textEnd: Int, val url: String, val end: Int)

        /** [at] 处是 `[`：尝试解析 `[text](url "title")`。 */
        private fun linkAt(at: Int, to: Int): LinkSpan? {
            var depth = 0
            var j = at
            var textEnd = -1
            while (j < to) {
                when (s[j]) {
                    '\\' -> j++
                    '[' -> depth++
                    ']' -> {
                        depth--
                        if (depth == 0) {
                            textEnd = j
                            break
                        }
                    }
                }
                j++
            }
            if (textEnd < 0 || textEnd + 1 >= to || s[textEnd + 1] != '(') return null
            var k = textEnd + 2
            var parens = 1
            while (k < to) {
                when (s[k]) {
                    '\\' -> k++
                    '(' -> parens++
                    ')' -> {
                        parens--
                        if (parens == 0) break
                    }
                }
                k++
            }
            if (k >= to || parens != 0) return null
            var dest = s.substring(textEnd + 2, k).trim()
            // 去掉可选的标题："title" 或 'title'
            val sp = dest.indexOfFirst { it == ' ' || it == '\t' }
            if (sp > 0) {
                val rest = dest.substring(sp).trim()
                if (rest.length >= 2 && (rest[0] == '"' || rest[0] == '\'') && rest.last() == rest[0]) dest = dest.substring(0, sp)
            }
            if (dest.startsWith("<") && dest.endsWith(">")) dest = dest.substring(1, dest.length - 1)
            return LinkSpan(textEnd, dest, k + 1)
        }

        private fun isPunct(c: Char) = c in "\\`*_{}[]()#+-.!|~<>\"'"
    }

    /** 行内元素拍平成纯文本（表格列宽估算、无障碍描述用）。 */
    fun plainText(inline: List<MdInline>): String {
        val sb = StringBuilder()
        fun walk(xs: List<MdInline>) {
            for (x in xs) {
                when (x) {
                    is MdInline.Text -> sb.append(x.text)
                    is MdInline.Bold -> walk(x.content)
                    is MdInline.Italic -> walk(x.content)
                    is MdInline.Strike -> walk(x.content)
                    is MdInline.Code -> sb.append(x.code)
                    is MdInline.Link -> walk(x.content)
                    is MdInline.Image -> sb.append(x.alt)
                    MdInline.LineBreak -> sb.append('\n')
                }
            }
        }
        walk(inline)
        return sb.toString()
    }
}
