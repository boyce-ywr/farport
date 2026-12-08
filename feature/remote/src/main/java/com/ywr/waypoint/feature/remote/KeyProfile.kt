package com.ywr.waypoint.feature.remote

import com.ywr.waypoint.core.base.tx

import com.ywr.waypoint.core.vnc.Keysym

/**
 * 按键映射 profile：屏幕上摆一组虚拟按键，每个按下时向远端发一组 keysym（游戏的 WASD、空格、Shift 等）。
 *
 * - 位置用占画布宽高的比例（0–1），换横竖屏 / 换设备也大致在原处
 * - [VirtualKey.Mode.Hold]：手指按着 = 远端按着（游戏移动）；[VirtualKey.Mode.Tap]：按一下发一次；
 *   [VirtualKey.Mode.Toggle]：按一下按下、再按一下松开（自动奔跑之类）
 */
data class VirtualKey(
    val label: String,
    val cx: Float,
    val cy: Float,
    /** 直径（dp）。 */
    val sizeDp: Int,
    val keysyms: List<Int>,
    val mode: Mode = Mode.Hold,
) {
    enum class Mode { Hold, Tap, Toggle }
}

data class KeyProfile(val name: String, val keys: List<VirtualKey>)

class KeyProfileFormatException(message: String) : IllegalArgumentException(message)

/**
 * 按键映射的文本编解码（导入 / 导出用：可以贴进聊天、存成文件、手工改）。纯逻辑，单测覆盖。
 *
 * ```
 * waypoint-keymap 1
 * name 我的游戏
 * key W 0.18 0.62 56 hold w
 * key 跳 0.86 0.78 64 tap space
 * key Ctrl+C 0.5 0.1 48 tap ctrl+c
 * ```
 * 每行空格分隔；标签与名字里的空格、`%`、换行用百分号转义（`%20` `%25` `%0A`）。
 * 键名不区分大小写：单个字符、`space` `enter` `esc` `tab` `bksp` `del` `ins` `home` `end` `pgup` `pgdn`
 * `up` `down` `left` `right` `shift` `ctrl` `alt` `win`（`rshift` `rctrl` `ralt`）`f1`–`f12`，或 `0x` 开头的十六进制 keysym；
 * 组合键用 `+` 连接。`#` 开头的行是注释。未知版本、坐标越界、键名不认识都报错（不静默丢键）。
 */
object KeyProfileCodec {
    const val HEADER = "waypoint-keymap"
    const val VERSION = 1

    private val names: Map<String, Int> = buildMap {
        put("space", ' '.code)
        put("enter", Keysym.RETURN)
        put("esc", Keysym.ESCAPE)
        put("tab", Keysym.TAB)
        put("bksp", Keysym.BACKSPACE)
        put("del", Keysym.DELETE)
        put("ins", Keysym.INSERT)
        put("home", Keysym.HOME)
        put("end", Keysym.END)
        put("pgup", Keysym.PAGE_UP)
        put("pgdn", Keysym.PAGE_DOWN)
        put("up", Keysym.UP)
        put("down", Keysym.DOWN)
        put("left", Keysym.LEFT)
        put("right", Keysym.RIGHT)
        put("shift", Keysym.SHIFT_L)
        put("rshift", Keysym.SHIFT_R)
        put("ctrl", Keysym.CONTROL_L)
        put("rctrl", Keysym.CONTROL_R)
        put("alt", Keysym.ALT_L)
        put("ralt", Keysym.ALT_R)
        put("win", Keysym.SUPER_L)
        put("plus", '+'.code)
        for (i in 1..12) put("f$i", Keysym.f(i))
    }
    private val byKeysym: Map<Int, String> = names.entries.associate { (k, v) -> v to k }

    fun keyName(keysym: Int): String = byKeysym[keysym] ?: when {
        keysym in 0x21..0x7E && keysym != '+'.code && keysym != '#'.code -> keysym.toChar().lowercaseChar().toString()
        else -> "0x" + keysym.toString(16)
    }

    fun parseKey(token: String): Int {
        val t = token.lowercase()
        names[t]?.let { return it }
        if (t.startsWith("0x") && t.length > 2) {
            return t.substring(2).toIntOrNull(16) ?: throw KeyProfileFormatException(tx(R.string.keymap_err_bad_code, token))
        }
        if (token.length == 1 && token[0].code in 0x21..0x7E) return token[0].lowercaseChar().code
        throw KeyProfileFormatException(tx(R.string.keymap_err_unknown_key, token))
    }

    fun encode(p: KeyProfile): String = buildString {
        append(HEADER).append(' ').append(VERSION).append('\n')
        append("name ").append(escape(p.name)).append('\n')
        for (k in p.keys) {
            append("key ").append(escape(k.label)).append(' ')
            append(fmt(k.cx)).append(' ').append(fmt(k.cy)).append(' ').append(k.sizeDp).append(' ')
            append(k.mode.name.lowercase()).append(' ')
            append(k.keysyms.joinToString("+") { keyName(it) })
            append('\n')
        }
    }

    fun decode(text: String): KeyProfile {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        val head = lines.firstOrNull()?.split(' ') ?: throw KeyProfileFormatException(tx(R.string.keymap_err_empty))
        if (head.size != 2 || head[0] != HEADER) throw KeyProfileFormatException(tx(R.string.keymap_err_not_keymap, "$HEADER $VERSION"))
        val v = head[1].toIntOrNull() ?: throw KeyProfileFormatException(tx(R.string.keymap_err_bad_version, head[1]))
        if (v > VERSION) throw KeyProfileFormatException(tx(R.string.keymap_err_newer, v))
        var name = tx(R.string.keymap_unnamed)
        val keys = mutableListOf<VirtualKey>()
        for ((i, line) in lines.drop(1).withIndex()) {
            val f = line.split(Regex(" +"))
            val where = tx(R.string.keymap_err_line, i + 2)
            when (f[0]) {
                "name" -> name = unescape(f.getOrElse(1) { "" })
                "key" -> {
                    if (f.size != 7) throw KeyProfileFormatException(tx(R.string.keymap_err_fields, where))
                    val cx = f[2].toFloatOrNull() ?: throw KeyProfileFormatException(tx(R.string.keymap_err_x, where))
                    val cy = f[3].toFloatOrNull() ?: throw KeyProfileFormatException(tx(R.string.keymap_err_y, where))
                    if (cx !in 0f..1f || cy !in 0f..1f) throw KeyProfileFormatException(tx(R.string.keymap_err_pos, where))
                    val size = f[4].toIntOrNull()?.takeIf { it in 24..200 } ?: throw KeyProfileFormatException(tx(R.string.keymap_err_size, where))
                    val mode = VirtualKey.Mode.entries.firstOrNull { it.name.equals(f[5], ignoreCase = true) }
                        ?: throw KeyProfileFormatException(tx(R.string.keymap_err_mode, where))
                    val syms = try {
                        f[6].split('+').filter { it.isNotEmpty() }.map(::parseKey)
                    } catch (e: KeyProfileFormatException) {
                        throw KeyProfileFormatException("$where: ${e.message}")
                    }
                    if (syms.isEmpty() || syms.size > 4) throw KeyProfileFormatException(tx(R.string.keymap_err_count, where))
                    keys += VirtualKey(unescape(f[1]), cx, cy, size, syms, mode)
                }
                else -> throw KeyProfileFormatException(tx(R.string.keymap_err_line_kind, where, f[0]))
            }
        }
        if (keys.size > MAX_KEYS) throw KeyProfileFormatException(tx(R.string.keymap_err_too_many, MAX_KEYS))
        return KeyProfile(name, keys)
    }

    const val MAX_KEYS = 32

    private fun fmt(f: Float): String = "%.3f".format(java.util.Locale.ROOT, f).trimEnd('0').trimEnd('.').ifEmpty { "0" }

    fun escape(s: String): String = buildString {
        for (c in s.ifEmpty { "_" }) when (c) {
            '%' -> append("%25")
            ' ' -> append("%20")
            '\n' -> append("%0A")
            '\r' -> append("%0D")
            '\t' -> append("%09")
            else -> append(c)
        }
    }

    fun unescape(s: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val code = s.substring(i + 1, i + 3).toIntOrNull(16)
                if (code != null) {
                    out.append(code.toChar())
                    i += 3
                    continue
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    /** 新建映射时给的默认布局：左边 WASD，右边 空格 / Shift / E / Esc。 */
    fun defaultGameProfile(): KeyProfile = KeyProfile(
        "WASD",
        listOf(
            VirtualKey("W", 0.16f, 0.56f, 56, listOf('w'.code)),
            VirtualKey("A", 0.08f, 0.72f, 56, listOf('a'.code)),
            VirtualKey("S", 0.16f, 0.72f, 56, listOf('s'.code)),
            VirtualKey("D", 0.24f, 0.72f, 56, listOf('d'.code)),
            VirtualKey(tx(R.string.keymap_default_jump), 0.88f, 0.74f, 64, listOf(' '.code)),
            VirtualKey("Shift", 0.78f, 0.80f, 52, listOf(Keysym.SHIFT_L)),
            VirtualKey("E", 0.88f, 0.56f, 48, listOf('e'.code), VirtualKey.Mode.Tap),
            VirtualKey("Esc", 0.06f, 0.12f, 44, listOf(Keysym.ESCAPE), VirtualKey.Mode.Tap),
        ),
    )
}
