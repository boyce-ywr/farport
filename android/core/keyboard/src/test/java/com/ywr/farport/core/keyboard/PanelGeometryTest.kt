package com.ywr.farport.core.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 方案 C 的键位与尺寸：对着 README 的规格表逐项量。 */
class PanelGeometryTest {
    /** 1080 px @ 420dpi。 */
    private val w = 1080 / 2.625f
    private val l = PanelGeometry.layout(w)

    private fun slot(id: String, layout: PanelLayout = l) = (layout.strip + layout.keys).first { it.key.id == id }

    @Test fun `总高 316dp，内边距 左右 4 上 5 下 6`() {
        assertEquals(316f, l.height, 0.01f)
        assertEquals(316f, PanelGeometry.HEIGHT, 0.01f)
        assertEquals(5f, l.strip.first().y, 0.01f)
        assertEquals(4f, l.strip.first().x, 0.01f)
        assertEquals(w - 4f, l.strip.last().right, 0.01f)
        assertEquals(316f - 6f, slot("enter").bottom, 0.01f)
    }

    @Test fun `字母键 36·7 × 50，符号行键 28·3 × 36，功能行 11 个键 33·0 × 40，最右是收起`() {
        val q = slot("q")
        assertEquals(36.7f, q.w, 0.05f)
        assertEquals(50f, q.h, 0.01f)
        val tilde = slot("~")
        assertEquals(28.3f, tilde.w, 0.05f)
        assertEquals(36f, tilde.h, 0.01f)
        val fn = listOf("esc", "tab", "ctrl", "alt", "left", "up", "down", "right", "paste", "ime", "hide")
        assertEquals(fn, l.keys.filter { it.y == slot("esc").y }.map { it.key.id })
        for (id in fn) {
            assertEquals(id, 33.0f, slot(id).w, 0.05f)
            assertEquals(id, 40f, slot(id).h, 0.01f)
        }
        // 「收起」贴着面板右边；⌨ 紧挨在它左边，键距还是 4
        assertEquals(w - 4f, slot("hide").right, 0.01f)
        assertEquals(4f, slot("hide").x - slot("ime").right, 0.01f)
        assertEquals(KeyKind.Hide, slot("hide").key.kind)
    }

    @Test fun `底排与第三排的定宽键：⇧ ⌫ 57·1、Sym 55·1、Newline 46·9、空格 175·3、Enter 73·4`() {
        assertEquals(57.1f, slot("shift").w, 0.05f)
        assertEquals(57.1f, slot("backspace").w, 0.05f)
        assertEquals(55.1f, slot("sym").w, 0.05f)
        assertEquals(46.9f, slot("newline").w, 0.05f)
        assertEquals(175.3f, slot("space").w, 0.05f)
        assertEquals(36.7f, slot(".").w, 0.05f)
        assertEquals(73.4f, slot("enter").w, 0.05f)
    }

    @Test fun `行高自上而下 36 · 40 · 50 · 50 · 50 · 50，行距 5，功能行下 6，页码点占 8`() {
        val tops = (l.strip + l.keys).map { it.y to it.h }.distinct()
        assertEquals(listOf(36f, 40f, 50f, 50f, 50f, 50f), tops.map { it.second })
        assertEquals(8f, slot("esc").y - slot("~").bottom, 0.01f)
        assertEquals(6f, slot("q").y - slot("esc").bottom, 0.01f)
        assertEquals(5f, slot("a").y - slot("q").bottom, 0.01f)
        assertEquals(5f, slot("z").y - slot("a").bottom, 0.01f)
        assertEquals(5f, slot("space").y - slot("z").bottom, 0.01f)
    }

    @Test fun `键间距 4（符号行 3），第二排居中，Newline 与 Enter 不挨着`() {
        assertEquals(4f, slot("w").x - slot("q").right, 0.01f)
        assertEquals(3f, slot("/").x - slot("~").right, 0.01f)
        assertEquals(slot("a").x - 0f, w - slot("l").right, 0.01f)
        val row = l.keys.filter { it.y == slot("enter").y }.map { it.key.id }
        assertEquals(listOf("sym", "newline", "space", ".", "enter"), row)
    }

    @Test fun `符号行：前两页各 13 个，第 2 页末两个是单双引号，第 3 页 8 个功能键`() {
        assertEquals("~/|\\{}[]()<>$", PanelKeys.STRIP[0].joinToString("") { it.label })
        assertEquals("#&*!?-_=+:;'\"", PanelKeys.STRIP[1].joinToString("") { it.label })
        assertEquals(13, PanelKeys.STRIP[0].size)
        assertEquals(13, PanelKeys.STRIP[1].size)
        assertEquals(listOf("Home", "End", "PgUp", "PgDn", "Ins", "Del", "^R", "Copy"), PanelKeys.STRIP[2].map { it.label })
        assertEquals(3, PanelKeys.PAGES)
        // 第 3 页键少，等分后约 47.8 宽
        assertEquals(47.8f, PanelGeometry.layout(w, page = 2).strip.first().w, 0.1f)
    }

    @Test fun `全部可打印 ASCII 符号都有入口（符号行两页 + Sym 层 + 底排的点）`() {
        val reachable = (PanelKeys.STRIP[0] + PanelKeys.STRIP[1] + PanelKeys.SYMBOLS.flatten() + PanelKeys.DOT).mapNotNull { it.text }.toSet()
        val missing = (33..126).map { it.toChar() }.filter { !it.isLetterOrDigit() && it.toString() !in reachable }
        assertEquals(emptyList<Char>(), missing)
    }

    @Test fun `Sym 层与字母层键数一一对应，几何不变；键帽没有中文`() {
        val s = PanelGeometry.layout(w, sym = true)
        assertEquals(l.keys.map { it.x to it.y }, s.keys.map { it.x to it.y })
        assertEquals("ABC", slot("sym", s).key.label)
        for (page in 0 until PanelKeys.PAGES) for (sym in listOf(false, true)) for (k in PanelKeys.all(page, sym)) {
            assertTrue(k.id, k.label.all { it.code < 0x80 })
        }
    }

    @Test fun `热区：键与键、行与行之间没有死区，各自扩到中线`() {
        val q = slot("q")
        val wk = slot("w")
        // 键缝正中偏左 0.5 → q，偏右 → w
        assertEquals("q", l.hit(q.right + 1.5f, q.y + 10)?.key?.id)
        assertEquals("w", l.hit(wk.x - 1.5f, q.y + 10)?.key?.id)
        // 行缝：q 下面 2dp 还是 q，再往下归 a 那一排
        assertEquals("q", l.hit(q.centerX, q.bottom + 2f)?.key?.id)
        assertEquals("a", l.hit(slot("a").centerX, slot("a").y - 2f)?.key?.id)
        // 面板边上的内边距也算键的
        assertEquals("q", l.hit(0.5f, q.y + 10)?.key?.id)
        assertEquals("enter", l.hit(w - 0.5f, l.height - 0.5f)?.key?.id)
        // 第二排两头的空当归 a 和 l
        assertEquals("a", l.hit(6f, slot("a").y + 10)?.key?.id)
        assertEquals("l", l.hit(w - 6f, slot("a").y + 10)?.key?.id)
    }

    @Test fun `热区：页码点那一条不归任何键；面板外不算`() {
        assertNull(l.hit(w / 2, l.dotsTop + 4f))
        assertTrue(l.hitsDots(l.dotsTop + 4f))
        assertEquals("~", l.hit(10f, l.dotsTop - 0.5f)?.key?.id)
        assertEquals("esc", l.hit(10f, l.dotsBottom + 0.5f)?.key?.id)
        assertNull(l.hit(-1f, 20f))
        assertNull(l.hit(20f, l.height + 1f))
        // 符号行顶上的 5dp 内边距归符号行
        assertEquals("~", l.hit(10f, 1f)?.key?.id)
    }

    @Test fun `页码点：当前页是 10dp 短横，其余 4dp，间距 5，整组居中；点哪个点去哪页`() {
        // 3 个点、当前第 0 页：总宽 10 + 5 + 4 + 5 + 4 = 28
        assertEquals(w / 2 - 14 + 5, l.dotCenter(0, 0, 3), 0.01f)
        assertEquals(w / 2 - 14 + 10 + 5 + 2, l.dotCenter(1, 0, 3), 0.01f)
        assertEquals(w / 2 + 14 - 2, l.dotCenter(2, 0, 3), 0.01f)
        assertEquals(2, l.dotAt(w / 2 + 30, 0, 3))
        assertEquals(0, l.dotAt(10f, 1, 3))
    }

    @Test fun `横屏：按可用高度等比压扁，不低于 0·62，宽度不变`() {
        assertEquals(1f, PanelGeometry.scaleFor(838f), 0f)
        val k = PanelGeometry.scaleFor(400f)
        assertEquals(400f * 0.58f / 316f, k, 0.001f)
        assertEquals(PanelGeometry.MIN_SCALE, PanelGeometry.scaleFor(200f), 0f)
        val land = PanelGeometry.layout(914f, scale = k)
        assertEquals(316f * k, land.height, 0.01f)
        assertEquals((914f - 8 - 36) / 10, land.keys.first { it.key.id == "q" }.w, 0.01f)
        assertEquals(50f * k, land.keys.first { it.key.id == "q" }.h, 0.01f)
    }

    @Test fun `长按备选照 README 的表，第一个是不滑就输入的那个`() {
        fun alts(id: String) = Alternates.of((PanelKeys.all(0, false) + PanelKeys.STRIP[1]).first { it.id == id }).map { it.label }
        assertEquals(listOf("1"), alts("q"))
        assertEquals(listOf("0"), alts("p"))
        assertEquals(listOf("./", "../", "~/", "//"), alts("/"))
        assertEquals(listOf("--", "_", "->"), alts("-"))
        assertEquals(listOf("||", "|&", "| grep "), alts("|"))
        assertEquals(listOf("&&", "2>&1", "&>"), alts("&"))
        assertEquals(listOf(">>", "2>", ">&2"), alts(">"))
        assertEquals(listOf("<<", "<("), alts("<"))
        assertEquals(listOf("$( )", "\${ }", "$?", "$!"), alts("$"))
        assertEquals(listOf(",", "'", "\"", "`", ".."), alts("."))
        assertEquals(emptyList<String>(), alts("a"))
        assertEquals(emptyList<String>(), alts("esc"))
        // $( ) 只输入开头
        assertEquals("$(", Alternates.of(PanelKeys.STRIP[0].first { it.id == "$" }).first().text)
    }

    @Test fun `会连发的键：方向键、Backspace、Del、PgUp、PgDn；别的不连发`() {
        val all = (0 until PanelKeys.PAGES).flatMap { PanelKeys.all(it, false) }.distinctBy { it.id }
        assertEquals(setOf("left", "up", "down", "right", "backspace", "del", "pgup", "pgdn"), all.filter { it.repeats }.map { it.id }.toSet())
    }
}
