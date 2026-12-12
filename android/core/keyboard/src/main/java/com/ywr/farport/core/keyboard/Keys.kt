package com.ywr.farport.core.keyboard

/** 面板上不可打印的功能键。怎么变成字节（终端）或编辑动作（输入框）由接收方 [KeySink] 定。 */
enum class Fn { Esc, Tab, Left, Up, Down, Right, Home, End, PgUp, PgDn, Ins, Del, Backspace, Enter }

/** 三个修饰键。 */
enum class Mod { Ctrl, Alt, Shift }

/** 键的种类：决定键帽的样子（底色、字号、圆角）和按下后走哪条路。 */
enum class KeyKind {
    /** 字母、数字、Sym 层的符号、底排的 `.`：字母键底色，19sp。 */
    Letter,

    /** 符号行的键：功能键底色，圆角 6，15sp。 */
    Symbol,

    /** 符号行第 3 页上发固定字节的键（`^R`）：11sp。 */
    Raw,
    Fn,
    Mod,
    Space,
    Enter,
    Newline,
    Paste,
    Copy,

    /** 切系统键盘：全键盘唯一的空心描边键。 */
    Ime,

    /** 收起面板（功能行最右）。 */
    Hide,
    Sym,
}

/** 键帽上的线框图标（24 × 24 网格，描边 1.8；路径见 [KeyIcons]）。 */
enum class KeyIcon { Shift, Backspace, Enter, Newline, Keyboard, Paste, Left, Right, Up, Down, Hide }

/**
 * 面板上的一个键。[id] 是稳定的名字（无障碍、测试、截图脚本都靠它定位）；
 * [label] 是键帽文字（图标键为空）；[text] 是可打印键要输入的文字。
 */
class PanelKey(
    val id: String,
    val kind: KeyKind,
    val label: String = "",
    val text: String? = null,
    val fn: Fn? = null,
    val mod: Mod? = null,
    /** 右上角的角标（q–p 上的数字）。 */
    val hint: String? = null,
    val icon: KeyIcon? = null,
) {
    /** 按住不放会连发的键（README「长按连发」那一行）。 */
    val repeats: Boolean get() = fn in REPEATING

    /** 按下时出预览气泡的键：字母、数字、符号。 */
    val previews: Boolean get() = kind == KeyKind.Letter || kind == KeyKind.Symbol

    override fun toString(): String = id

    companion object {
        private val REPEATING = setOf(Fn.Left, Fn.Up, Fn.Down, Fn.Right, Fn.PgUp, Fn.PgDn, Fn.Backspace, Fn.Del)

        fun letter(c: Char, hint: String? = null) = PanelKey(c.toString(), KeyKind.Letter, c.toString(), c.toString(), hint = hint)
        fun symbol(s: String) = PanelKey(s, KeyKind.Symbol, s, s)
        fun fn(fn: Fn, label: String = fn.name, icon: KeyIcon? = null) =
            PanelKey(fn.name.lowercase(), KeyKind.Fn, if (icon == null) label else "", fn = fn, icon = icon)
        fun mod(mod: Mod, icon: KeyIcon? = null) = PanelKey(mod.name.lowercase(), KeyKind.Mod, if (icon == null) mod.name else "", mod = mod, icon = icon)
    }
}

/**
 * 方案 C 的键位。符号行前两页各 13 个符号（第 2 页的 `'` `"` 是拍板后换掉 `@` `%` 的），
 * 第 3 页是翻页 / 行首行尾 / Ins / Del / `^R` / Copy —— 这些键在方案 C 里没有别的入口。
 */
object PanelKeys {
    val STRIP: List<List<PanelKey>> = listOf(
        "~/|\\{}[]()<>$".map { PanelKey.symbol(it.toString()) },
        "#&*!?-_=+:;'\"".map { PanelKey.symbol(it.toString()) },
        listOf(
            PanelKey.fn(Fn.Home), PanelKey.fn(Fn.End), PanelKey.fn(Fn.PgUp, "PgUp"), PanelKey.fn(Fn.PgDn, "PgDn"),
            PanelKey.fn(Fn.Ins), PanelKey.fn(Fn.Del),
            PanelKey("ctrl_r", KeyKind.Raw, "^R", "\u0012"),
            PanelKey("copy", KeyKind.Copy, "Copy"),
        ),
    )

    /** 符号行有几页。 */
    val PAGES: Int get() = STRIP.size

    val FUNCTION: List<PanelKey> = listOf(
        PanelKey.fn(Fn.Esc), PanelKey.fn(Fn.Tab), PanelKey.mod(Mod.Ctrl), PanelKey.mod(Mod.Alt),
        PanelKey.fn(Fn.Left, icon = KeyIcon.Left), PanelKey.fn(Fn.Up, icon = KeyIcon.Up),
        PanelKey.fn(Fn.Down, icon = KeyIcon.Down), PanelKey.fn(Fn.Right, icon = KeyIcon.Right),
        PanelKey("paste", KeyKind.Paste, icon = KeyIcon.Paste),
        PanelKey("ime", KeyKind.Ime, icon = KeyIcon.Keyboard),
        PanelKey("hide", KeyKind.Hide, icon = KeyIcon.Hide),
    )

    val SHIFT = PanelKey.mod(Mod.Shift, KeyIcon.Shift)
    val BACKSPACE = PanelKey.fn(Fn.Backspace, icon = KeyIcon.Backspace)
    val SYM = PanelKey("sym", KeyKind.Sym, "Sym")
    val ABC = PanelKey("sym", KeyKind.Sym, "ABC")
    val NEWLINE = PanelKey("newline", KeyKind.Newline, icon = KeyIcon.Newline)
    val SPACE = PanelKey("space", KeyKind.Space, "space", " ")
    val DOT = PanelKey.letter('.')
    val ENTER = PanelKey("enter", KeyKind.Enter, fn = Fn.Enter, icon = KeyIcon.Enter)

    /** 字母层三排（第 1 排带数字角标：长按出数字）。 */
    val LETTERS: List<List<PanelKey>> = listOf(
        "qwertyuiop".mapIndexed { i, c -> PanelKey.letter(c, "1234567890"[i].toString()) },
        "asdfghjkl".map { PanelKey.letter(it) },
        "zxcvbnm".map { PanelKey.letter(it) },
    )

    /**
     * Sym 层三排（规格稿没画，这里补的）：数字常驻，加上两页符号行里没有的 `@ % ^ `` ` `` `,`，
     * 其余位置放最常用的几个符号，免得翻页。键数与字母层一一对应（10 / 9 / 7），所以几何不变。
     */
    val SYMBOLS: List<List<PanelKey>> = listOf(
        "1234567890".map { PanelKey.letter(it) },
        "@#%^&*-+=".map { PanelKey.letter(it) },
        "`,;:'\"_".map { PanelKey.letter(it) },
    )

    /** 当前层上的全部键（符号行只算第 [page] 页）。 */
    fun all(page: Int, sym: Boolean): List<PanelKey> =
        STRIP[page] + FUNCTION + (if (sym) SYMBOLS else LETTERS).flatten() + listOf(SHIFT, BACKSPACE, if (sym) ABC else SYM, NEWLINE, SPACE, DOT, ENTER)
}

/**
 * 长按备选（README「长按备选」表）。第一个落在手指正上方，不滑就输入它。
 * [label] 是气泡里显示的，[text] 是输入的——只有 `$( )` `${ }` 两个不一样：只输入开头的 `$(` / `${`，
 * 右括号留给用户自己打，免得光标落在括号外面（面板不知道接收方的光标怎么往回挪）。
 */
class Alternate(val label: String, val text: String = label)

object Alternates {
    private val table: Map<String, List<Alternate>> = buildMap {
        "qwertyuiop".forEachIndexed { i, c -> put(c.toString(), alts("1234567890"[i].toString())) }
        put("/", alts("./", "../", "~/", "//"))
        put("-", alts("--", "_", "->"))
        put("|", alts("||", "|&", "| grep "))
        put("&", alts("&&", "2>&1", "&>"))
        put(">", alts(">>", "2>", ">&2"))
        put("<", alts("<<", "<("))
        put("$", listOf(Alternate("$( )", "$("), Alternate("\${ }", "\${"), Alternate("$?"), Alternate("$!")))
        put(".", alts(",", "'", "\"", "`", ".."))
    }

    private fun alts(vararg s: String) = s.map { Alternate(it) }

    /** 这个键长按能出什么；没有备选返回空表。 */
    fun of(key: PanelKey): List<Alternate> = if (key.previews) table[key.id].orEmpty() else emptyList()
}
