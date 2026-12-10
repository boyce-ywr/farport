package com.ywr.farport.feature.terminal

import android.view.KeyEvent
import com.ywr.farport.core.base.tx
import org.json.JSONArray
import org.json.JSONObject

/**
 * 快捷键盘上一个键能做的事。[id] 是导出 JSON 里的名字（**只增不改**，改了旧配置就读不回来）。
 * [keyCode] 非 0：按功能键编码（叠加粘滞修饰键、跟随光标键应用模式）；[text] 非空：原样发这段字节。
 */
enum class KeyAction(val id: String, val label: String, val keyCode: Int = 0, val text: String? = null, val spoken: Int? = null) {
    Esc("esc", "Esc", KeyEvent.KEYCODE_ESCAPE),
    Tab("tab", "Tab", KeyEvent.KEYCODE_TAB),
    Ctrl("ctrl", "Ctrl"),
    Alt("alt", "Alt"),
    Shift("shift", "Shift"),
    Left("left", "←", KeyEvent.KEYCODE_DPAD_LEFT, spoken = R.string.term_a11y_left),
    Up("up", "↑", KeyEvent.KEYCODE_DPAD_UP, spoken = R.string.term_a11y_up),
    Down("down", "↓", KeyEvent.KEYCODE_DPAD_DOWN, spoken = R.string.term_a11y_down),
    Right("right", "→", KeyEvent.KEYCODE_DPAD_RIGHT, spoken = R.string.term_a11y_right),
    Home("home", "Home", KeyEvent.KEYCODE_MOVE_HOME),
    End("end", "End", KeyEvent.KEYCODE_MOVE_END),
    PgUp("pgup", "PgUp", KeyEvent.KEYCODE_PAGE_UP, spoken = R.string.term_a11y_page_up),
    PgDn("pgdn", "PgDn", KeyEvent.KEYCODE_PAGE_DOWN, spoken = R.string.term_a11y_page_down),
    Enter("enter", "⏎", KeyEvent.KEYCODE_ENTER, spoken = R.string.term_a11y_enter),
    Backspace("bksp", "⌫", KeyEvent.KEYCODE_DEL, spoken = R.string.term_a11y_backspace),
    Delete("del", "Del", KeyEvent.KEYCODE_FORWARD_DEL),
    CtrlB("ctrl_b", "^B", text = "\u0002"),
    CtrlC("ctrl_c", "^C", text = "\u0003"),
    CtrlD("ctrl_d", "^D", text = "\u0004"),
    CtrlL("ctrl_l", "^L", text = "\u000c"),
    CtrlR("ctrl_r", "^R", text = "\u0012"),
    CtrlU("ctrl_u", "^U", text = "\u0015"),
    CtrlZ("ctrl_z", "^Z", text = "\u001a"),
    Pipe("pipe", "|"),
    Dash("dash", "-"),
    Slash("slash", "/"),
    Tilde("tilde", "~"),
    Paste("paste", ""),
    Keyboard("keyboard", "⌨", spoken = R.string.term_a11y_keyboard),

    /** 自定义发送文本：内容在 [BarKey.text] 里（转义写法见 [KeyText]）。 */
    Text("text", "…");

    val sticky: Boolean get() = this == Ctrl || this == Alt || this == Shift

    /** 「| - / ~」这类字符键：按输入文字处理（叠加粘滞的 Ctrl / Alt）。 */
    val char: String? get() = if (this in Pipe..Tilde) label else null

    /** 当前语言下的显示文字。 */
    fun shownLabel(): String = if (this == Paste) tx(R.string.term_paste) else label

    companion object {
        fun of(id: String): KeyAction? = entries.firstOrNull { it.id == id }
    }
}

/** 快捷键盘上的一个键：动作 + 可选的显示文案 + （自定义文本键）要发的内容（转义前的写法）。 */
data class BarKey(val action: KeyAction, val label: String? = null, val text: String? = null) {
    val shown: String get() = label ?: action.shownLabel()

    /** 读屏说法：符号键说人话；自定义文本键说「自定义：文案」。 */
    fun spoken(): String = when {
        action == KeyAction.Text -> tx(R.string.term_a11y_custom_key, shown)
        label == null -> action.spoken?.let { tx(it) } ?: shown
        else -> tx(R.string.term_a11y_labeled_key, shown, action.spoken?.let { tx(it) } ?: action.shownLabel())
    }
}

/**
 * 快捷键盘配置：[rows] = 1（两组键排成一行横滑）或 2（各占一行）；[keys] 固定两组。
 * 存盘 / 导出都是 [KeyBarCodec] 的 JSON。
 */
data class KeyBarConfig(val rows: Int, val keys: List<List<BarKey>>) {
    /** 实际画几行：设成两排、但屏幕太矮（横屏 + 软键盘）时合成一行，不压缩终端的可读区域。 */
    fun shownRows(availableHeightDp: Float): List<List<BarKey>> {
        val all = keys.filter { it.isNotEmpty() }
        return if (rows >= 2 && all.size == 2 && availableHeightDp >= MIN_HEIGHT_FOR_TWO_ROWS_DP) all else listOf(all.flatten())
    }

    companion object {
        const val MAX_KEYS_PER_ROW = 24
        const val MAX_LABEL = 3
        const val MIN_HEIGHT_FOR_TWO_ROWS_DP = 280f
    }
}

/** 内置预设（一键套用）。[DEFAULT] = 升级前那一排键，顺序不变。 */
enum class KeyBarPreset(val title: Int) {
    Default(R.string.term_preset_default),
    Haven(R.string.term_preset_haven),
    Tmux(R.string.term_preset_tmux),
    Minimal(R.string.term_preset_minimal);

    val config: KeyBarConfig get() = when (this) {
        Default -> DEFAULT
        Haven -> KeyBarConfig(
            2,
            listOf(
                keys(KeyAction.Esc, KeyAction.Slash, KeyAction.Dash, KeyAction.Home, KeyAction.Up, KeyAction.End, KeyAction.PgUp, KeyAction.Keyboard),
                keys(KeyAction.Tab, KeyAction.Ctrl, KeyAction.Alt, KeyAction.Left, KeyAction.Down, KeyAction.Right, KeyAction.PgDn, KeyAction.Paste),
            ),
        )
        Tmux -> KeyBarConfig(
            2,
            listOf(
                keys(KeyAction.Esc, KeyAction.Tab, KeyAction.Ctrl, KeyAction.CtrlB) + listOf(
                    BarKey(KeyAction.Text, "+", "\\cbc"),
                    BarKey(KeyAction.Text, "‹", "\\cbp"),
                    BarKey(KeyAction.Text, "›", "\\cbn"),
                    BarKey(KeyAction.Text, "[", "\\cb["),
                    BarKey(KeyAction.Text, "z", "\\cbz"),
                ),
                keys(KeyAction.Left, KeyAction.Up, KeyAction.Down, KeyAction.Right, KeyAction.PgUp, KeyAction.PgDn, KeyAction.Paste, KeyAction.Keyboard),
            ),
        )
        Minimal -> KeyBarConfig(
            1,
            listOf(keys(KeyAction.Esc, KeyAction.Tab, KeyAction.Ctrl, KeyAction.Left, KeyAction.Up, KeyAction.Down, KeyAction.Right, KeyAction.Paste, KeyAction.Keyboard), emptyList()),
        )
    }

    companion object {
        private fun keys(vararg a: KeyAction) = a.map { BarKey(it) }

        val DEFAULT = KeyBarConfig(
            1,
            listOf(
                keys(KeyAction.Esc, KeyAction.Tab, KeyAction.Ctrl, KeyAction.Alt, KeyAction.Left, KeyAction.Up, KeyAction.Down, KeyAction.Right, KeyAction.Home),
                keys(KeyAction.End, KeyAction.PgUp, KeyAction.PgDn, KeyAction.Pipe, KeyAction.Dash, KeyAction.Slash, KeyAction.Tilde, KeyAction.Paste, KeyAction.Keyboard),
            ),
        )
    }
}

/**
 * 快捷键盘配置的 JSON（存盘 + 导出 / 导入）：
 * ```
 * {"version":1,"rows":2,"keys":[["esc","tab",{"action":"text","label":"^C","text":"\\u0003"}],["left","right"]]}
 * ```
 * 读的时候尽量宽容：缺 `version` 当 1；比自己新的版本照样读（不认识的字段、动作跳过）；`keys` 是一维数组（早期手写格式）
 * 当作只有第一组；文案超长、文本写错的键丢掉；读完一个键都不剩就回到默认。
 */
object KeyBarCodec {
    const val VERSION = 1

    fun encode(c: KeyBarConfig): String = JSONObject()
        .put("version", VERSION)
        .put("rows", c.rows)
        .put(
            "keys",
            JSONArray().apply {
                for (row in c.keys) put(
                    JSONArray().apply {
                        for (k in row) put(
                            if (k.label == null && k.text == null) k.action.id
                            else JSONObject().put("action", k.action.id).putOpt("label", k.label).putOpt("text", k.text),
                        )
                    },
                )
            },
        )
        .toString()

    /** 解析失败（不是 JSON、不是对象）抛 [IllegalArgumentException]；[lenient] 时返回默认配置（读存盘值用）。 */
    fun decode(json: String?, lenient: Boolean = true): KeyBarConfig {
        if (json.isNullOrBlank()) return KeyBarPreset.DEFAULT
        return try {
            parse(JSONObject(json))
        } catch (e: Exception) {
            if (lenient) KeyBarPreset.DEFAULT else throw IllegalArgumentException(tx(R.string.term_keys_import_bad), e)
        }
    }

    private fun parse(o: JSONObject): KeyBarConfig {
        val arr = o.optJSONArray("keys") ?: throw IllegalArgumentException("keys")
        val nested = arr.length() > 0 && arr.opt(0) is JSONArray
        val groups = if (nested) (0 until arr.length()).mapNotNull { arr.optJSONArray(it) } else listOf(arr)
        val rows = groups.map { g -> (0 until g.length()).mapNotNull { key(g.opt(it)) }.take(KeyBarConfig.MAX_KEYS_PER_ROW) }
        // 比两组多（将来的格式）：多出来的并进第二组
        val two = listOf(rows.getOrElse(0) { emptyList() }, rows.drop(1).flatten().take(KeyBarConfig.MAX_KEYS_PER_ROW))
        if (two.all { it.isEmpty() }) throw IllegalArgumentException("empty")
        return KeyBarConfig(o.optInt("rows", 1).coerceIn(1, 2), two)
    }

    private fun key(v: Any?): BarKey? {
        val (id, label, text) = when (v) {
            is String -> Triple(v, null, null)
            is JSONObject -> Triple(v.optString("action"), v.optString("label").takeIf { it.isNotEmpty() }, v.optString("text").takeIf { it.isNotEmpty() })
            else -> return null
        }
        val action = KeyAction.of(id) ?: return null
        if (label != null && !KeyText.isValidLabel(label)) return null
        if (action == KeyAction.Text && (text == null || KeyText.error(text) != null)) return null
        return BarKey(action, label, if (action == KeyAction.Text) text else null)
    }
}

/**
 * 「自定义发送文本」的转义写法（用户文档 docs/terminal-keys.md 同步）：
 *
 * | 写法 | 发出去的 |
 * |---|---|
 * | `\\` | 反斜杠本身 |
 * | `\n` `\r` `\t` | 换行 LF、回车 CR（= Enter）、Tab |
 * | `\e` | Esc（0x1B） |
 * | `\a` `\b` `\0` | 响铃、退格 0x08、NUL |
 * | `\xHH` | 一个字节值 0x00–0xFF（两位十六进制，按 Unicode 码位 U+00HH 发 UTF-8） |
 * | `\uXXXX` | 一个 Unicode 字符（四位十六进制），如 `\u0003` = Ctrl+C |
 * | `\u{X…}` | 任意码位（1–6 位十六进制），如 `\u{1F600}` |
 * | `\cX` | Ctrl+X（X 为字母或 `@[\]^_?`，不分大小写），如 `\cc` = Ctrl+C、`\c[` = Esc |
 *
 * 其它字符原样发送；未知的 `\` 转义、十六进制位数不够算写错（编辑器里标红、不让保存）。
 */
object KeyText {
    const val MAX_LENGTH = 256

    fun decode(src: String): String {
        val sb = StringBuilder()
        var i = 0
        fun hex(from: Int, n: Int): Int {
            if (from + n > src.length) bad(from)
            return src.substring(from, from + n).toIntOrNull(16)?.takeIf { src[from] != '+' && src[from] != '-' } ?: bad(from)
        }
        while (i < src.length) {
            val c = src[i]
            if (c != '\\') {
                sb.append(c)
                i++
                continue
            }
            if (i + 1 >= src.length) bad(i)
            val e = src[i + 1]
            i += 2
            when (e) {
                '\\' -> sb.append('\\')
                'n' -> sb.append('\n')
                'r' -> sb.append('\r')
                't' -> sb.append('\t')
                'e' -> sb.append('\u001b')
                'a' -> sb.append('\u0007')
                'b' -> sb.append('\b')
                '0' -> sb.append('\u0000')
                'x' -> { sb.append(hex(i, 2).toChar()); i += 2 }
                'u' -> if (i < src.length && src[i] == '{') {
                    val end = src.indexOf('}', i)
                    if (end < 0 || end - i - 1 !in 1..6) bad(i)
                    val cp = hex(i + 1, end - i - 1)
                    if (!Character.isValidCodePoint(cp)) bad(i)
                    sb.appendCodePoint(cp)
                    i = end + 1
                } else {
                    sb.append(hex(i, 4).toChar())
                    i += 4
                }
                'c' -> {
                    if (i >= src.length) bad(i)
                    sb.append((KeyEncoder.ctrlCode(src[i].code)?.takeIf { src[i].isLetter() || src[i] in "@[\\]^_?" } ?: bad(i)).toChar())
                    i++
                }
                else -> bad(i - 2)
            }
        }
        if (sb.length > MAX_LENGTH) throw IllegalArgumentException(tx(R.string.term_keys_text_too_long, MAX_LENGTH))
        return sb.toString()
    }

    /** 写法有误时返回给人看的原因，否则 null。 */
    fun error(src: String): String? = when {
        src.isEmpty() -> tx(R.string.term_keys_text_empty)
        else -> runCatching { decode(src) }.exceptionOrNull()?.message
    }

    /** 显示文案：1–3 个字符（按码位数，emoji / 符号算一个），不能全是空白。 */
    fun isValidLabel(label: String): Boolean =
        label.isNotBlank() && label.codePointCount(0, label.length) <= KeyBarConfig.MAX_LABEL && label.none { it.isISOControl() }

    private fun bad(at: Int): Nothing = throw IllegalArgumentException(tx(R.string.term_keys_text_bad_escape, at + 1))
}
