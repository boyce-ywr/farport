package com.ywr.waypoint.feature.files.preview

import com.ywr.waypoint.core.files.CodeLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyntaxHighlighterTest {
    /** 把一行的着色结果写成 `类型:文本` 的列表，方便断言。 */
    private fun tokens(lang: CodeLanguage, line: String, state: Int = SyntaxHighlighter.INITIAL): List<String> =
        SyntaxHighlighter.highlight(lang, line, state).tokens.map { "${it.type}:${line.substring(it.start, it.end)}" }

    private fun endState(lang: CodeLanguage, vararg lines: String): Int {
        var st = SyntaxHighlighter.INITIAL
        for (l in lines) st = SyntaxHighlighter.highlight(lang, l, st).endState
        return st
    }

    @Test fun kotlinBasics() {
        assertEquals(
            listOf("Keyword:private", "Keyword:fun", "Type:String", "Keyword:return", "String:\"a\\\"b\"", "Number:42L", "Comment:// done"),
            tokens(CodeLanguage.Kotlin, """private fun name(x: String) { return "a\"b" + 42L } // done"""),
        )
        assertEquals(listOf("Annotation:@Composable", "Keyword:fun", "Type:Row"), tokens(CodeLanguage.Kotlin, "@Composable fun Row()"))
        assertEquals(listOf("Keyword:val", "Number:0xFF_FF", "Number:1.5e-3f", "String:'c'"), tokens(CodeLanguage.Kotlin, "val a = 0xFF_FF + 1.5e-3f + 'c'"))
        assertEquals("反引号里的关键字不着色", listOf("Keyword:fun"), tokens(CodeLanguage.Kotlin, "fun `when`()"))
        assertEquals("标识符里的关键字不着色", emptyList<String>(), tokens(CodeLanguage.Kotlin, "returnValue = isOpen"))
    }

    @Test fun kotlinBlockCommentAcrossLinesAndNesting() {
        val st1 = SyntaxHighlighter.highlight(CodeLanguage.Kotlin, "val x = 1 /* start")
        assertEquals(listOf("Keyword:val", "Number:1", "Comment:/* start"), tokens(CodeLanguage.Kotlin, "val x = 1 /* start"))
        assertTrue(st1.endState != SyntaxHighlighter.INITIAL)
        assertEquals(listOf("Comment:still /* nested */ inside"), tokens(CodeLanguage.Kotlin, "still /* nested */ inside", st1.endState))
        val st2 = SyntaxHighlighter.highlight(CodeLanguage.Kotlin, "still /* nested */ inside", st1.endState).endState
        assertEquals(listOf("Comment:end */", "Keyword:val", "Number:2"), tokens(CodeLanguage.Kotlin, "end */ val y = 2", st2))
        assertEquals(SyntaxHighlighter.INITIAL, endState(CodeLanguage.Kotlin, "/* a", "/* b */", "*/"))
        assertTrue("嵌套没闭合完", endState(CodeLanguage.Kotlin, "/* a /* b */") != SyntaxHighlighter.INITIAL)
    }

    @Test fun kotlinRawString() {
        val open = "val s = \"\"\"line one"
        assertEquals(listOf("Keyword:val", "String:\"\"\"line one"), tokens(CodeLanguage.Kotlin, open))
        val st = SyntaxHighlighter.highlight(CodeLanguage.Kotlin, open).endState
        assertEquals(listOf("String:fun is not a keyword here"), tokens(CodeLanguage.Kotlin, "fun is not a keyword here", st))
        assertEquals(listOf("String:end\"\"\"", "Keyword:fun"), tokens(CodeLanguage.Kotlin, "end\"\"\".trim(); fun", st))
        assertEquals(listOf("Keyword:val", "String:\"\"\"one line\"\"\""), tokens(CodeLanguage.Kotlin, "val s = \"\"\"one line\"\"\""))
    }

    @Test fun json() {
        assertEquals(
            listOf(
                "Punctuation:{", "Attribute:\"name\"", "Punctuation::", "String:\"wp\"", "Punctuation:,",
                "Attribute:\"n\"", "Punctuation::", "Number:-1.5e3", "Punctuation:,",
                "Attribute:\"ok\"", "Punctuation::", "Keyword:true", "Punctuation:,",
                "Attribute:\"x\"", "Punctuation::", "Keyword:null", "Punctuation:}",
            ),
            tokens(CodeLanguage.Json, """{"name": "wp", "n": -1.5e3, "ok": true, "x": null}"""),
        )
        assertEquals("字符串里的冒号和转义", listOf("Punctuation:[", "String:\"a:\\\"b\"", "Punctuation:]"), tokens(CodeLanguage.Json, """["a:\"b"]"""))
        assertEquals(listOf("Comment:// jsonc"), tokens(CodeLanguage.Json, "  // jsonc"))
    }

    @Test fun shell() {
        assertEquals(
            listOf("Keyword:if", "Type:\$HOME", "String:\"x y\"", "Punctuation:;", "Keyword:then", "Keyword:echo", "String:'ok'", "Punctuation:;", "Keyword:fi", "Comment:# end"),
            tokens(CodeLanguage.Shell, """if [ ${'$'}HOME = "x y" ]; then echo 'ok'; fi # end"""),
        )
        assertEquals(listOf("Attribute:NAME", "Type:\${OTHER:-default}"), tokens(CodeLanguage.Shell, "NAME=\${OTHER:-default}"))
        assertEquals("参数位置上的关键字不着色", listOf("Keyword:echo"), tokens(CodeLanguage.Shell, "echo if then done"))
        assertEquals("URL 里的 # 不是注释", emptyList<String>(), tokens(CodeLanguage.Shell, "curl http://x/#frag"))
        assertEquals(listOf("Comment:#!/bin/sh"), tokens(CodeLanguage.Shell, "#!/bin/sh"))
        assertEquals(listOf("Keyword:for", "Keyword:in", "Type:\$@", "Punctuation:;", "Keyword:do"), tokens(CodeLanguage.Shell, "for f in \$@; do"))
    }

    @Test fun shellMultiLineString() {
        val st = SyntaxHighlighter.highlight(CodeLanguage.Shell, "echo \"first").endState
        assertTrue(st != SyntaxHighlighter.INITIAL)
        assertEquals(listOf("String:second\"", "Punctuation:;", "Keyword:exit"), tokens(CodeLanguage.Shell, "second\"; exit", st))
        assertEquals(SyntaxHighlighter.INITIAL, endState(CodeLanguage.Shell, "a='x", "y", "z'"))
    }

    @Test fun xml() {
        assertEquals(
            listOf("Punctuation:<", "Tag:manifest", "Attribute:xmlns:android", "Punctuation:=", "String:\"http://x\"", "Punctuation:>"),
            tokens(CodeLanguage.Xml, """<manifest xmlns:android="http://x">"""),
        )
        assertEquals(
            listOf("Punctuation:<", "Tag:br", "Punctuation:/", "Punctuation:>", "Punctuation:</", "Tag:a", "Punctuation:>"),
            tokens(CodeLanguage.Xml, "<br/>text</a>"),
        )
        assertEquals(listOf("Punctuation:<?", "Tag:xml", "Attribute:version", "Punctuation:=", "String:\"1.0\"", "Punctuation:?", "Punctuation:>"), tokens(CodeLanguage.Xml, """<?xml version="1.0"?>"""))
    }

    @Test fun xmlMultiLineConstructs() {
        val c = SyntaxHighlighter.highlight(CodeLanguage.Xml, "<a><!-- start").endState
        assertEquals(listOf("Comment:<tag> still comment"), tokens(CodeLanguage.Xml, "<tag> still comment", c))
        assertEquals(listOf("Comment:end -->", "Punctuation:<", "Tag:b", "Punctuation:>"), tokens(CodeLanguage.Xml, "end --><b>", c))

        // 标签的属性换行写
        val t = SyntaxHighlighter.highlight(CodeLanguage.Xml, "<activity").endState
        assertEquals(listOf("Attribute:android:name", "Punctuation:=", "String:\".Main\""), tokens(CodeLanguage.Xml, "    android:name=\".Main\"", t))
        assertEquals(SyntaxHighlighter.INITIAL, endState(CodeLanguage.Xml, "<activity", "  a=\"1\"", "  />"))

        // 属性值跨行
        val v = SyntaxHighlighter.highlight(CodeLanguage.Xml, "<p title=\"line one").endState
        assertEquals(listOf("String:line two\"", "Punctuation:>"), tokens(CodeLanguage.Xml, "line two\">", v))

        assertEquals(SyntaxHighlighter.INITIAL, endState(CodeLanguage.Xml, "<![CDATA[ <not a tag>", "]]>"))
    }

    @Test fun markdownSource() {
        assertEquals(listOf("Heading:## Title"), tokens(CodeLanguage.Markdown, "## Title"))
        assertEquals("#tag 不是标题", emptyList<String>(), tokens(CodeLanguage.Markdown, "#tag"))
        assertEquals(
            listOf("Punctuation:-", "Emphasis:**bold**", "String:`code`", "Link:[link](http://x)"),
            tokens(CodeLanguage.Markdown, "- **bold** and `code` and [link](http://x)"),
        )
        assertEquals(listOf("Punctuation:12."), tokens(CodeLanguage.Markdown, "12. item"))
        val fence = SyntaxHighlighter.highlight(CodeLanguage.Markdown, "```kotlin").endState
        assertEquals(listOf("String:# not a heading"), tokens(CodeLanguage.Markdown, "# not a heading", fence))
        assertEquals(SyntaxHighlighter.INITIAL, endState(CodeLanguage.Markdown, "```", "x", "```"))
        assertTrue("~~~ 围栏不能被 ``` 关掉", endState(CodeLanguage.Markdown, "~~~", "```") != SyntaxHighlighter.INITIAL)
    }

    @Test fun tokensAreOrderedInBoundsAndNeverOverlap() {
        val nasty = listOf(
            "", " ", "\"", "'", "/*", "*/", "\"\"\"", "<", "<!--", "<a b=\"", "\$", "\${", "\\", "`", "```", "[x](", "**", "#",
            "a\tb", "🙂 fun \"🙂\" // 🙂", "val x = \"unterminated", "<<<>>>", "{{[[\"\\", "=== -- ~~ __",
        )
        for (lang in CodeLanguage.entries) {
            for (line in nasty) {
                // 各语言的跨行状态（含 Kotlin「块注释深度 1/2」这种带高位的编码）
                for (st in listOf(0, 1, 2, 3, 4, 5, (1 shl 8) or 1, (2 shl 8) or 1)) {
                    val r = SyntaxHighlighter.highlight(lang, line, st)
                    var last = 0
                    for (t in r.tokens) {
                        assertTrue("$lang \"$line\" st=$st: ${t.start}..${t.end}", t.start >= last && t.end > t.start && t.end <= line.length)
                        last = t.end
                    }
                }
            }
        }
    }

    @Test fun longLineIsLinear() {
        val line = "val x = listOf(" + "\"abc\", 123, foo(bar), ".repeat(20_000) + ")"
        val t0 = System.nanoTime()
        val r = SyntaxHighlighter.highlight(CodeLanguage.Kotlin, line)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue(r.tokens.size > 40_000)
        assertTrue("40 万字符的一行用了 $ms ms", ms < 2000)
    }
}
