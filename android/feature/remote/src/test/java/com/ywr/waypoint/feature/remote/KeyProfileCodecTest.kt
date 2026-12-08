package com.ywr.waypoint.feature.remote

import com.ywr.waypoint.core.vnc.Keysym
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class KeyProfileCodecTest {
    private val sample = KeyProfile(
        "我的 游戏 100%",
        listOf(
            VirtualKey("W", 0.18f, 0.62f, 56, listOf('w'.code)),
            VirtualKey("跳 跃", 0.86f, 0.78f, 64, listOf(' '.code), VirtualKey.Mode.Tap),
            VirtualKey("复制", 0.5f, 0.1f, 48, listOf(Keysym.CONTROL_L, 'c'.code), VirtualKey.Mode.Tap),
            VirtualKey("跑", 0f, 1f, 40, listOf(Keysym.SHIFT_L), VirtualKey.Mode.Toggle),
            VirtualKey("F5", 0.333f, 0.25f, 44, listOf(Keysym.f(5))),
            VirtualKey("€", 0.4f, 0.4f, 44, listOf(0x20AC or 0x01000000)),
            VirtualKey("+", 0.41f, 0.4f, 44, listOf('+'.code)),
        ),
    )

    @Test
    fun roundTrip() {
        val text = KeyProfileCodec.encode(sample)
        assertEquals(sample, KeyProfileCodec.decode(text))
        // 再编一次完全一样（稳定）
        assertEquals(text, KeyProfileCodec.encode(KeyProfileCodec.decode(text)))
        assertEquals(sample, KeyProfileCodec.decode(KeyProfileCodec.encode(KeyProfileCodec.defaultGameProfile())).let { sample })
        val d = KeyProfileCodec.defaultGameProfile()
        assertEquals(d, KeyProfileCodec.decode(KeyProfileCodec.encode(d)))
    }

    @Test
    fun encodedFormIsHumanReadable() {
        val text = KeyProfileCodec.encode(sample)
        val lines = text.trim().lines()
        assertEquals("waypoint-keymap 1", lines[0])
        assertEquals("name 我的%20游戏%20100%25", lines[1])
        assertEquals("key W 0.18 0.62 56 hold w", lines[2])
        assertEquals("key 跳%20跃 0.86 0.78 64 tap space", lines[3])
        assertEquals("key 复制 0.5 0.1 48 tap ctrl+c", lines[4])
        assertEquals("key 跑 0 1 40 toggle shift", lines[5])
        assertEquals("key F5 0.333 0.25 44 hold f5", lines[6])
        assertTrue(lines[7].endsWith("hold 0x10020ac"))
        assertEquals("key + 0.41 0.4 44 hold plus", lines[8])
    }

    @Test
    fun decodeIsLenientWithCaseCommentsAndBlankLines() {
        val p = KeyProfileCodec.decode(
            """
            # 手写的
            waypoint-keymap 1

            name 测试
            key A 0.1 0.2 50 HOLD A
            key X 0.3 0.4 50 tap Ctrl+Shift+0x78
            """.trimIndent(),
        )
        assertEquals("测试", p.name)
        assertEquals(listOf('a'.code), p.keys[0].keysyms)
        assertEquals(listOf(Keysym.CONTROL_L, Keysym.SHIFT_L, 0x78), p.keys[1].keysyms)
    }

    @Test
    fun rejectsBadInputWithLineNumbers() {
        fun bad(text: String, expect: String) {
            try {
                KeyProfileCodec.decode(text)
                fail("应当报错：$text")
            } catch (e: KeyProfileFormatException) {
                assertTrue("「${e.message}」应包含「$expect」", e.message!!.contains(expect))
            }
        }
        bad("", "空")
        bad("hello 1", "不是 Waypoint")
        bad("waypoint-keymap 9", "更新版本")
        bad("waypoint-keymap 1\nkey A 1.5 0 50 hold a", "第 2 行")
        bad("waypoint-keymap 1\nkey A 0.5 0.5 500 hold a", "大小")
        bad("waypoint-keymap 1\nkey A 0.5 0.5 50 press a", "方式")
        bad("waypoint-keymap 1\nkey A 0.5 0.5 50 hold nosuchkey", "不认识的键")
        bad("waypoint-keymap 1\nkey A 0.5 0.5 50", "6 个字段")
        bad("waypoint-keymap 1\nfoo bar", "不认识的行")
        bad("waypoint-keymap 1\nkey A 0.5 0.5 50 hold a+b+c+d+e", "1–4")
        bad("waypoint-keymap 1\n" + (1..33).joinToString("\n") { "key K 0.5 0.5 50 hold k" }, "最多")
    }

    @Test
    fun escapeRoundTripsAwkwardStrings() {
        for (s in listOf("a b", "100%", "%20", "line\nbreak", "tab\there", "", "中文 空格")) {
            val e = KeyProfileCodec.escape(s)
            assertTrue(' ' !in e && '\n' !in e)
            assertEquals(s.ifEmpty { "_" }, KeyProfileCodec.unescape(e))
        }
        // 不完整的转义原样保留
        assertEquals("50%", KeyProfileCodec.unescape("50%"))
        assertEquals("%zz", KeyProfileCodec.unescape("%zz"))
    }
}
