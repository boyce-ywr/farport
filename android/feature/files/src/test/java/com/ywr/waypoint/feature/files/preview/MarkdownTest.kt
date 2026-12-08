package com.ywr.waypoint.feature.files.preview

import com.ywr.waypoint.feature.files.preview.MdBlock.Align
import com.ywr.waypoint.feature.files.preview.MdInline.Bold
import com.ywr.waypoint.feature.files.preview.MdInline.Code
import com.ywr.waypoint.feature.files.preview.MdInline.Italic
import com.ywr.waypoint.feature.files.preview.MdInline.Link
import com.ywr.waypoint.feature.files.preview.MdInline.Strike
import com.ywr.waypoint.feature.files.preview.MdInline.Text
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {
    private fun p(vararg x: MdInline) = MdBlock.Paragraph(x.toList())
    private fun t(s: String) = Text(s)
    private fun inline(s: String) = Markdown.parseInline(s)

    @Test fun headings() {
        assertEquals(
            listOf(
                MdBlock.Heading(1, listOf(t("一级"))),
                MdBlock.Heading(3, listOf(t("三级 "), Bold(listOf(t("粗"))))),
                MdBlock.Heading(2, listOf(t("带尾巴"))),
                MdBlock.Heading(6, emptyList()),
            ),
            Markdown.parse("# 一级\n### 三级 **粗**\n## 带尾巴 ##\n######"),
        )
        assertEquals("#后面没空格不是标题", listOf(p(t("#标签"))), Markdown.parse("#标签"))
        assertEquals("七个 # 不是标题", listOf(p(t("####### x"))), Markdown.parse("####### x"))
    }

    @Test fun setextHeadings() {
        assertEquals(
            listOf(MdBlock.Heading(1, listOf(t("Title"))), MdBlock.Heading(2, listOf(t("Sub"))), p(t("body"))),
            Markdown.parse("Title\n=====\nSub\n---\nbody"),
        )
    }

    @Test fun paragraphsAndBreaks() {
        assertEquals(listOf(p(t("one two")), p(t("three"))), Markdown.parse("one\ntwo\n\n\nthree\n"))
        assertEquals("行尾两个空格 = 硬换行", listOf(p(t("a"), MdInline.LineBreak, t("b"))), Markdown.parse("a  \nb"))
        assertEquals("行尾反斜杠 = 硬换行", listOf(p(t("a"), MdInline.LineBreak, t("b"))), Markdown.parse("a\\\nb"))
        assertTrue(Markdown.parse("").isEmpty())
        assertTrue(Markdown.parse("\n\n  \n").isEmpty())
        assertEquals("CRLF", listOf(p(t("a b"))), Markdown.parse("a\r\nb\r\n"))
    }

    @Test fun inlineStyles() {
        assertEquals(listOf(t("a "), Bold(listOf(t("b"))), t(" "), Italic(listOf(t("c"))), t(" "), Strike(listOf(t("d")))), inline("a **b** *c* ~~d~~"))
        assertEquals(listOf(Bold(listOf(Italic(listOf(t("both")))))), inline("***both***"))
        assertEquals(listOf(Italic(listOf(t("a "), Bold(listOf(t("b"))), t(" c")))), inline("*a **b** c*"))
        assertEquals(listOf(Bold(listOf(t("a "), Italic(listOf(t("b"))), t(" c")))), inline("**a *b* c**"))
        assertEquals(listOf(Bold(listOf(t("x")))), inline("__x__"))
        assertEquals("词内下划线不是强调", listOf(t("snake_case_name")), inline("snake_case_name"))
        assertEquals("没闭合就原样输出", listOf(t("2 * 3 = 6")), inline("2 * 3 = 6"))
        assertEquals(listOf(t("a **b")), inline("a **b"))
        assertEquals(listOf(t("*literal*")), inline("\\*literal\\*"))
    }

    @Test fun inlineCode() {
        assertEquals(listOf(t("run "), Code("ls -la"), t(" now")), inline("run `ls -la` now"))
        assertEquals("双反引号里可以有单反引号", listOf(Code("a`b")), inline("``a`b``"))
        assertEquals("代码里的星号不解析", listOf(Code("**x**")), inline("`**x**`"))
        assertEquals(listOf(Bold(listOf(t("a "), Code("*"), t(" b")))), inline("**a `*` b**"))
        assertEquals(listOf(t("`open")), inline("`open"))
    }

    @Test fun linksAndImages() {
        assertEquals(listOf(Link(listOf(t("文档")), "docs/a.md")), inline("[文档](docs/a.md)"))
        assertEquals(listOf(Link(listOf(Bold(listOf(t("粗")))), "http://x/y(z)")), inline("[**粗**](http://x/y(z))"))
        assertEquals("标题被去掉", listOf(Link(listOf(t("a")), "u")), inline("[a](u \"title\")"))
        assertEquals(listOf(Link(listOf(t("a")), "u v")), inline("[a](<u v>)"))
        assertEquals(listOf(MdInline.Image("截图", "img/a.png")), inline("![截图](img/a.png)"))
        assertEquals(listOf(Link(listOf(t("https://a.b/c")), "https://a.b/c")), inline("<https://a.b/c>"))
        assertEquals(
            listOf(t("见 "), Link(listOf(t("https://a.b/c?d=1")), "https://a.b/c?d=1"), t("。")),
            inline("见 https://a.b/c?d=1。"),
        )
        assertEquals("不是链接", listOf(t("[x] (y)")), inline("[x] (y)"))
        assertEquals(listOf(t("a < b")), inline("a < b"))
    }

    @Test fun imagesBecomeBlocks() {
        assertEquals(listOf(MdBlock.Image("alt", "a.png")), Markdown.parse("![alt](a.png)"))
        assertEquals(
            listOf(p(t("before ")), MdBlock.Image("x", "x.png"), p(t(" after"))),
            Markdown.parse("before ![x](x.png) after"),
        )
    }

    @Test fun fencedAndIndentedCode() {
        assertEquals(
            listOf(MdBlock.CodeBlock("kotlin", "fun main() {\n    println(\"# not heading\")\n}"), p(t("after"))),
            Markdown.parse("```kotlin\nfun main() {\n    println(\"# not heading\")\n}\n```\nafter"),
        )
        assertEquals(listOf(MdBlock.CodeBlock("", "a\n\n```\nb")), Markdown.parse("~~~\na\n\n```\nb\n~~~"))
        assertEquals("没闭合的围栏吃到文件尾", listOf(MdBlock.CodeBlock("sh", "ls")), Markdown.parse("```sh\nls"))
        assertEquals(listOf(p(t("text")), MdBlock.CodeBlock("", "code line\n  indented more")), Markdown.parse("text\n\n    code line\n      indented more\n"))
    }

    @Test fun quotes() {
        assertEquals(
            listOf(MdBlock.Quote(listOf(p(t("a b")), MdBlock.Quote(listOf(p(t("nested"))))))),
            Markdown.parse("> a\n> b\n>\n> > nested"),
        )
        assertEquals("懒续行", listOf(MdBlock.Quote(listOf(p(t("a b")))), p(t("c"))), Markdown.parse("> a\nb\n\nc"))
    }

    @Test fun unorderedAndOrderedLists() {
        val ul = Markdown.parse("- one\n- two\n* other list").filterIsInstance<MdBlock.ListBlock>()
        assertEquals(1, ul.size)
        assertEquals(3, ul[0].items.size)
        assertEquals(listOf(p(t("two"))), ul[0].items[1].blocks)

        val ol = Markdown.parse("3. c\n4. d\n").single() as MdBlock.ListBlock
        assertTrue(ol.ordered)
        assertEquals(3, ol.start)
        assertEquals(2, ol.items.size)
    }

    @Test fun nestedListsAndMultiParagraphItems() {
        val list = Markdown.parse(
            """
            |- parent
            |  - child a
            |  - child b
            |    1. deep
            |- second
            |
            |  continued paragraph
            |
            |      code in item
            |- third
            """.trimMargin(),
        ).single() as MdBlock.ListBlock
        assertEquals(3, list.items.size)
        val parent = list.items[0].blocks
        assertEquals(p(t("parent")), parent[0])
        val child = parent[1] as MdBlock.ListBlock
        assertEquals(2, child.items.size)
        val deep = child.items[1].blocks[1] as MdBlock.ListBlock
        assertTrue(deep.ordered)
        assertEquals(listOf(p(t("deep"))), deep.items.single().blocks)

        assertEquals(
            listOf(p(t("second")), p(t("continued paragraph")), MdBlock.CodeBlock("", "code in item")),
            list.items[1].blocks,
        )
        assertEquals(listOf(p(t("third"))), list.items[2].blocks)
    }

    @Test fun taskLists() {
        val list = Markdown.parse("- [ ] todo\n- [x] done\n- [X] DONE\n- plain").single() as MdBlock.ListBlock
        assertEquals(listOf(false, true, true, null), list.items.map { it.task })
        assertEquals(listOf(p(t("todo"))), list.items[0].blocks)
    }

    @Test fun listEndsAtParagraphAndRule() {
        val blocks = Markdown.parse("- a\n- b\n\nparagraph\n\n---\n")
        assertEquals(3, blocks.size)
        assertTrue(blocks[0] is MdBlock.ListBlock)
        assertEquals(p(t("paragraph")), blocks[1])
        assertEquals(MdBlock.Rule, blocks[2])
        assertEquals("`* * *` 是分隔线不是列表", listOf(MdBlock.Rule), Markdown.parse("* * *"))
        assertEquals("数字开头的句子不打断段落", listOf(p(t("版本 2. 更新"))), Markdown.parse("版本\n2. 更新"))
    }

    @Test fun tables() {
        val table = Markdown.parse(
            """
            || 项 | 结果 | 备注 |
            || :-- | --: | :-: |
            || 体积 | **1.8 MB** | `ok` |
            || a \| b | 2 |
            |
            |after
            """.trimMargin().replace("||", "|"),
        )
        val tb = table[0] as MdBlock.Table
        assertEquals(listOf(listOf(t("项")), listOf(t("结果")), listOf(t("备注"))), tb.header)
        assertEquals(listOf(Align.Left, Align.Right, Align.Center), tb.aligns)
        assertEquals(2, tb.rows.size)
        assertEquals(listOf(Bold(listOf(t("1.8 MB")))), tb.rows[0][1])
        assertEquals(listOf(Code("ok")), tb.rows[0][2])
        assertEquals("转义的竖线留在格子里", listOf(t("a | b")), tb.rows[1][0])
        assertEquals("缺的格子补空", emptyList<MdInline>(), tb.rows[1][2])
        assertEquals(p(t("after")), table[1])

        assertEquals("没有分隔行就不是表格", listOf(p(t("a | b c | d"))), Markdown.parse("a | b\nc | d"))
        val noPipes = Markdown.parse("a | b\n--- | ---\n1 | 2").single() as MdBlock.Table
        assertEquals(1, noPipes.rows.size)
    }

    @Test fun rules() {
        assertEquals(listOf(MdBlock.Rule, MdBlock.Rule, MdBlock.Rule), Markdown.parse("---\n\n***\n\n_ _ _"))
        assertEquals(listOf(p(t("--"))), Markdown.parse("--"))
    }

    @Test fun plainText() {
        assertEquals("a b code link alt", Markdown.plainText(inline("a **b** `code` [link](u) ![alt](i)")))
    }

    @Test fun realWorldDocument() {
        val md = javaClass.getResourceAsStream("/sample.md")?.readBytes()?.decodeToString()
            ?: """
            # Waypoint · 航点

            安卓端的「一台设备管所有机器」：**SSH 终端 + VNC/RDP** + [决策](DECISIONS.md)。

            - 应用名：Waypoint
            - 包名：`com.ywr.waypoint`

            | 模块 | v1 内容 |
            | --- | --- |
            | 终端 | VT100/xterm |

            ```bash
            ./gradlew :app:assembleDebug
            ```
            """.trimIndent()
        val blocks = Markdown.parse(md)
        assertEquals(
            listOf("Heading", "Paragraph", "ListBlock", "Table", "CodeBlock"),
            blocks.map { it::class.simpleName },
        )
        assertEquals("./gradlew :app:assembleDebug", (blocks[4] as MdBlock.CodeBlock).code)
    }

    @Test fun pathologicalInputTerminatesQuickly() {
        val inputs = listOf(
            "*".repeat(20_000),
            "[".repeat(20_000),
            "> ".repeat(5_000) + "x",
            ("- ".repeat(50) + "x\n").repeat(200),
            "`".repeat(9_999),
            "**a ".repeat(5_000),
            ("|" + "a|".repeat(50) + "\n").repeat(500),
            "![".repeat(5_000) + "](".repeat(5_000),
        )
        for (s in inputs) {
            val t0 = System.nanoTime()
            Markdown.parse(s)
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("输入 ${s.take(12)}…（${s.length} 字符）用了 $ms ms", ms < 3000)
        }
    }
}
