package com.ywr.farport.feature.terminal

import com.ywr.farport.core.session.SessionState
import com.ywr.farport.core.session.ShellOutput
import com.ywr.farport.core.session.ShellSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** 快捷键盘：配置 JSON 往返与兼容、预设、自定义发送文本的转义、按键真的发出对应序列。 */
@OptIn(ExperimentalCoroutinesApi::class)
class KeyBarConfigTest {

    // ── 序列化 / 反序列化 ──

    @Test fun `默认配置等于升级前那一排键（顺序不变，一排）`() {
        val d = KeyBarPreset.DEFAULT
        assertEquals(1, d.rows)
        assertEquals(
            listOf("Esc", "Tab", "Ctrl", "Alt", "←", "↑", "↓", "→", "Home", "End", "PgUp", "PgDn", "|", "-", "/", "~", "粘贴", "⌨"),
            d.shownRows(800f).single().map { it.shown },
        )
    }

    @Test fun `往返：每个预设编码再解码不变`() {
        for (p in KeyBarPreset.entries) assertEquals(p.name, p.config, KeyBarCodec.decode(KeyBarCodec.encode(p.config), lenient = false))
    }

    @Test fun `往返：自定义文案与发送文本原样保留（存的是转义前的写法）`() {
        val c = KeyBarConfig(2, listOf(listOf(BarKey(KeyAction.Text, "^C", "\\u0003"), BarKey(KeyAction.Esc, "⎋")), listOf(BarKey(KeyAction.Up))))
        val json = KeyBarCodec.encode(c)
        assertTrue(json, json.contains("\"version\":1"))
        assertTrue("没改文案的键写成短名字", json.contains("\"up\""))
        assertEquals(c, KeyBarCodec.decode(json, lenient = false))
    }

    @Test fun `兼容：缺 version、一维 keys（早期手写格式）`() {
        val c = KeyBarCodec.decode("""{"keys":["esc","tab",{"action":"ctrl_c"}]}""", lenient = false)
        assertEquals(1, c.rows)
        assertEquals(listOf(KeyAction.Esc, KeyAction.Tab, KeyAction.CtrlC), c.keys[0].map { it.action })
        assertEquals(emptyList<BarKey>(), c.keys[1])
    }

    @Test fun `兼容：更新的版本照样读，不认识的动作和字段跳过、多出的行并进第二行`() {
        val c = KeyBarCodec.decode(
            """{"version":9,"rows":3,"theme":"x","keys":[["esc","warp_drive"],["up"],["down",{"action":"tab","color":"red"}]]}""",
            lenient = false,
        )
        assertEquals(2, c.rows)
        assertEquals(listOf(KeyAction.Esc), c.keys[0].map { it.action })
        assertEquals(listOf(KeyAction.Up, KeyAction.Down, KeyAction.Tab), c.keys[1].map { it.action })
    }

    @Test fun `兼容：坏掉的键丢掉，整份坏了回默认（存盘值）或报错（导入）`() {
        val c = KeyBarCodec.decode(
            """{"version":1,"rows":2,"keys":[["esc",{"action":"text","text":"\\q"},{"action":"tab","label":"TOOLONG"},{"action":"text"}],["up"]]}""",
        )
        assertEquals(listOf(KeyAction.Esc), c.keys[0].map { it.action })
        assertEquals(KeyBarPreset.DEFAULT, KeyBarCodec.decode("not json"))
        assertEquals(KeyBarPreset.DEFAULT, KeyBarCodec.decode(null))
        assertEquals(KeyBarPreset.DEFAULT, KeyBarCodec.decode("""{"keys":[["nope"]]}"""))
        val e = runCatching { KeyBarCodec.decode("[1,2]", lenient = false) }.exceptionOrNull()
        assertTrue(e is IllegalArgumentException)
        assertEquals("不是快捷键盘的配置文件", e?.message)
    }

    @Test fun `行数钳到 1 到 2，每行最多 24 个键`() {
        val many = (1..40).joinToString(",") { "\"esc\"" }
        val c = KeyBarCodec.decode("""{"rows":0,"keys":[[$many]]}""", lenient = false)
        assertEquals(1, c.rows)
        assertEquals(KeyBarConfig.MAX_KEYS_PER_ROW, c.keys[0].size)
    }

    // ── 预设与排布 ──

    @Test fun `预设：Haven 式与 tmux 式两排、简洁式一排`() {
        assertEquals(2, KeyBarPreset.Haven.config.rows)
        assertEquals(2, KeyBarPreset.Tmux.config.rows)
        assertEquals(1, KeyBarPreset.Minimal.config.rows)
        // Haven 式：方向键排成倒 T（↑ 在上排，← ↓ → 在下排同一位置）
        val h = KeyBarPreset.Haven.config.keys
        assertEquals(h[0].indexOfFirst { it.action == KeyAction.Up }, h[1].indexOfFirst { it.action == KeyAction.Down })
        // tmux 式：前缀键 + 宏都能解码
        val t = KeyBarPreset.Tmux.config.keys.flatten()
        assertTrue(t.any { it.action == KeyAction.CtrlB })
        assertEquals("\u0002c", KeyText.decode(t.first { it.label == "+" }.text!!))
        for (p in KeyBarPreset.entries) for (k in p.config.keys.flatten()) {
            k.label?.let { assertTrue("${p.name} 的 $it", KeyText.isValidLabel(it)) }
        }
    }

    @Test fun `两排：屏幕太矮时合成一排；一排配置把两组接在一起`() {
        val h = KeyBarPreset.Haven.config
        assertEquals(2, h.shownRows(600f).size)
        assertEquals(1, h.shownRows(200f).size)
        assertEquals(h.keys.flatten(), h.shownRows(200f).single())
        assertEquals(1, KeyBarPreset.DEFAULT.shownRows(600f).size)
        // 两排但第二排是空的：只画一排
        assertEquals(1, KeyBarConfig(2, listOf(listOf(BarKey(KeyAction.Esc)), emptyList())).shownRows(600f).size)
    }

    // ── 自定义发送文本的转义 ──

    @Test fun `转义：常用写法`() {
        assertEquals("\u0003", KeyText.decode("\\u0003"))
        assertEquals("\u001b[A", KeyText.decode("\\e[A"))
        assertEquals("ls -la\r", KeyText.decode("ls -la\\r"))
        assertEquals("a\nb\tc\\d", KeyText.decode("a\\nb\\tc\\\\d"))
        assertEquals("\u0007\b\u0000", KeyText.decode("\\a\\b\\0"))
        assertEquals("\u001b", KeyText.decode("\\x1B"))
        assertEquals("😀", KeyText.decode("\\u{1F600}"))
        assertEquals("\u0003\u0003\u001b\u001c\u007f", KeyText.decode("\\cc\\cC\\c[\\c\\\\c?"))
        assertEquals("中文 ^C", KeyText.decode("中文 ^C"))
    }

    @Test fun `转义：写错的给出位置`() {
        for (bad in listOf("\\", "\\q", "\\x1", "\\xZZ", "\\u12", "\\u{}", "\\u{110000}", "\\u{1234567}", "\\c1", "\\c", "\\x+1")) {
            assertNotNull(bad, KeyText.error(bad))
        }
        assertEquals("第 3 个字符处的转义写错了", KeyText.error("ab\\q"))
        assertEquals("发送文本是空的", KeyText.error(""))
        assertNull(KeyText.error("\\u0003"))
        assertNotNull(KeyText.error("x".repeat(KeyText.MAX_LENGTH + 1)))
    }

    @Test fun `显示文案 1 到 3 个字符`() {
        assertTrue(KeyText.isValidLabel("^C"))
        assertTrue(KeyText.isValidLabel("😀"))
        assertTrue(KeyText.isValidLabel("新窗口"))
        assertFalse(KeyText.isValidLabel("Home"))
        assertFalse(KeyText.isValidLabel(" "))
        assertFalse(KeyText.isValidLabel(""))
    }

    // ── 按键行为 ──

    private class Sink : ShellSession {
        val out = ByteArrayOutputStream()
        override val displayName = "t"
        override val state = MutableStateFlow<SessionState>(SessionState.Connected)
        override val latencyMs = MutableStateFlow<Int?>(null)
        override fun connect(columns: Int, rows: Int, output: ShellOutput) {}
        override fun write(data: ByteArray, offset: Int, length: Int) { out.write(data, offset, length) }
        override fun resize(columns: Int, rows: Int) {}
        override fun close() {}
        fun take(): String = out.toString(Charsets.UTF_8).also { out.reset() }
    }

    private val sink = Sink()
    private val input by lazy {
        // TerminalController 在 Main 上收集会话状态；JVM 单测里没有 Main，换成不排队的测试调度器
        Dispatchers.setMain(UnconfinedTestDispatcher())
        TerminalInput(TerminalController(sink))
    }

    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun `功能键发 xterm 序列，粘滞修饰键叠加一次后松开`() {
        input.press(BarKey(KeyAction.Esc)); assertEquals("\u001b", sink.take())
        input.press(BarKey(KeyAction.Up)); assertEquals("\u001b[A", sink.take())
        input.press(BarKey(KeyAction.Ctrl))
        assertTrue(input.isOn(KeyAction.Ctrl))
        input.press(BarKey(KeyAction.Right)); assertEquals("\u001b[1;5C", sink.take())
        assertFalse(input.isOn(KeyAction.Ctrl))
        input.press(BarKey(KeyAction.Shift))
        input.press(BarKey(KeyAction.Tab)); assertEquals("\u001b[Z", sink.take())
        input.press(BarKey(KeyAction.Ctrl)); input.commitText("c"); assertEquals("\u0003", sink.take())
        input.press(BarKey(KeyAction.Alt)); input.press(BarKey(KeyAction.Dash)); assertEquals("\u001b-", sink.take())
    }

    @Test fun `控制字符键与宏原样发出、不吃粘滞键；单字符自定义键叠加 Ctrl`() {
        input.press(BarKey(KeyAction.CtrlB)); assertEquals("\u0002", sink.take())
        input.press(BarKey(KeyAction.Ctrl))
        input.press(BarKey(KeyAction.Text, "W", "\\cbc")); assertEquals("\u0002c", sink.take())
        assertTrue("宏不消耗粘滞 Ctrl", input.isOn(KeyAction.Ctrl))
        input.press(BarKey(KeyAction.Text, "c", "c")); assertEquals("\u0003", sink.take())
        input.press(BarKey(KeyAction.Text, "!", "\\q")); assertEquals("写错的文本什么都不发", "", sink.take())
    }
}
