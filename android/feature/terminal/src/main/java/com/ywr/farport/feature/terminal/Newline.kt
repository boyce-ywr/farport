package com.ywr.farport.feature.terminal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Newline 长按菜单里的四项（只对当前会话生效）。顺序就是菜单里的顺序；[label] 是菜单上的字（键帽纯英文，不翻译）。 */
enum class NewlineMode(val label: String) { Auto("Auto"), AiCli("AI CLI"), Shell("Shell"), Off("Off") }

/** Newline 键此刻处在状态机的哪一条（README「Newline 状态机」，自上而下取第一条成立的）。 */
enum class NewlineState {
    /** ① 用户长按指定过。 */
    Manual,

    /** ② 前台是白名单里的 AI CLI。 */
    AiCli,

    /** ③ 行模式：没有任何全屏程序迹象（shell 提示符、REPL）。 */
    Line,

    /** ④ 有全屏程序迹象，但认不出是谁。 */
    Unknown,

    /** ⑤ 没有信息：未连接、刚连上还没有输出。 */
    NoInfo,
}

/** [bytes] 为 null = 置灰，不发任何字节。 */
data class NewlineDecision(val state: NewlineState, val bytes: String?) {
    val enabled: Boolean get() = bytes != null
}

/**
 * 判定前台程序用的一份快照。
 *
 * 本地 shell 能直接读 pty 的前台进程（[process]，准的）。SSH 只有字节流，能用的迹象是下面这几条——
 * 实测（2026-12-12，`tools/terminal/fgprobe.py` 在 pty 里按 TERM=xterm-256color 起程序、记原始输出）：
 *
 * | 迹象 | Claude Code 2.1.330（默认全屏渲染） | Claude Code 2.1.330（`CLAUDE_CODE_NO_FLICKER=0` 行内渲染） | Codex CLI 0.174.0 | bash 5.3 提示符 |
 * |---|---|---|---|---|
 * | OSC 0/2 标题 | `✳ Claude Code`（对话开始后变成话题摘要，前缀 `✳` 或转圈符号；退出时清空） | 同左 | 只有目录名（`w`、忙时 `⠋ w`），**不含 codex** | 多数发行版会设成 `user@host: dir` |
 * | 备用屏 `?1049h` | 成立 | **不成立** | 成立 | 不成立 |
 * | 鼠标跟踪 `?1000/1002/1003/1006h` | 成立 | 不成立 | 成立（确认框出现时会暂时关掉） | 不成立 |
 * | 光标隐藏 `?25l` | 成立 | 成立（唯一成立的一条） | 输入框里**时隐时现** | 不成立 |
 * | 键盘协议 | 只查询（`CSI ? u`），终端不应答就不开 | 同左 | 成立：无条件 `CSI > 7 u`，退出时 `CSI < u` | 不成立 |
 * | 括号粘贴 `?2004h` | 成立 | 成立 | 成立 | **也成立**（readline），所以它不算迹象 |
 *
 * 结论：
 * - 「有没有全屏程序」看四条的并集（[fullScreen]）：备用屏、鼠标跟踪、光标隐藏、键盘协议。标题和括号粘贴不算——shell 提示符下也有。
 * - 「是不是 claude / codex」光靠这些开关分不出来（vim、less、htop 也开备用屏）。claude 可以靠标题；codex 的标题里没有名字，
 *   只能在它启动时从屏幕上认横幅（`OpenAI Codex`）。认出来之后记住（[NewlineTracker]），直到四条迹象全部消失（程序退出）。
 * - 认不出就是 ④：不发，让用户长按指定。
 */
class Foreground(
    /** 已连接，并且收到过输出。 */
    val live: Boolean,
    /** 本地 pty 的前台进程名（可能有几个候选：`node /usr/bin/claude` → node、claude）；SSH 会话为 null。 */
    val process: List<String>? = null,
    val title: String? = null,
    val altScreen: Boolean = false,
    val mouse: Boolean = false,
    val cursorHidden: Boolean = false,
    /** 程序开了 kitty 键盘协议或 modifyOtherKeys。 */
    val keyboardProtocol: Boolean = false,
    /** 取屏幕上现在的文字（认横幅用）；只在有全屏迹象、又没认出来时才调。 */
    val screen: (() -> CharSequence)? = null,
) {
    val fullScreen: Boolean get() = altScreen || mouse || cursorHidden || keyboardProtocol
}

object Newline {
    /** AI CLI：ESC CR（= Alt+Enter）。claude / codex 里是换行不提交，bash 里无动作。 */
    const val AI_CLI = "\u001b\r"

    /** 行模式：反斜杠 + CR。shell 里是续行。 */
    const val LINE = "\\\r"

    /** 白名单。 */
    val AI_PROGRAMS = listOf("claude", "codex")

    private val TITLE = Regex("""(?i)(?<![\w/.~-])(claude|codex)(?![\w/.-])""")
    private val BANNER = Regex("""Claude Code v\d|Welcome to Claude Code|OpenAI Codex""")

    /** 进程名在不在白名单里（`claude`、`codex`，不分大小写；带 `.js` / `.exe` 之类的扩展名也算）。 */
    fun isAiProgram(name: String): Boolean = name.lowercase().let { it in AI_PROGRAMS || it.substringBeforeLast('.') in AI_PROGRAMS }

    /** 标题里有没有单独成词的 claude / codex（`~/dev/claude-notes` 这种路径里的不算）。 */
    fun titleNames(title: String?): Boolean = title != null && TITLE.containsMatchIn(title)

    /** 屏幕上有没有 AI CLI 启动时的横幅。 */
    fun bannerOn(screen: CharSequence): Boolean = BANNER.containsMatchIn(screen)

    /**
     * 状态机本体（纯函数）。[recognized]：这一段全屏程序期间已经认出过是 AI CLI（见 [NewlineTracker]）。
     * Enter 不走这里（恒为 CR）；这里任何一条都不产生单独的 CR 或 LF。
     */
    fun decide(manual: NewlineMode, fg: Foreground, recognized: Boolean = false): NewlineDecision {
        when (manual) {
            NewlineMode.AiCli -> return NewlineDecision(NewlineState.Manual, AI_CLI)
            NewlineMode.Shell -> return NewlineDecision(NewlineState.Manual, LINE)
            NewlineMode.Off -> return NewlineDecision(NewlineState.Manual, null)
            NewlineMode.Auto -> {}
        }
        // ②③④ 都要先有信息；没有的话落到 ⑤（否则「没有迹象」会把刚连上的空屏当成行模式）
        if (!fg.live) return NewlineDecision(NewlineState.NoInfo, null)
        val ai = if (fg.process != null) fg.process.any(::isAiProgram) else fg.fullScreen && (recognized || titleNames(fg.title))
        return when {
            ai -> NewlineDecision(NewlineState.AiCli, AI_CLI)
            !fg.fullScreen -> NewlineDecision(NewlineState.Line, LINE)
            else -> NewlineDecision(NewlineState.Unknown, null)
        }
    }
}

/**
 * 一个会话的 Newline 状态：手动指定的方式 + 「这一段全屏程序已经认出是 AI CLI」的记忆。
 * 每来一批输出、每次按 Newline 都 [observe] 一次（不用定时器）。
 */
class NewlineTracker {
    /** 长按菜单里选的。前台程序退出（全屏迹象全部消失）后自动回到 Auto。 */
    var manual by mutableStateOf(NewlineMode.Auto)

    /** 上一次判定的结果（面板据此画 Newline 键是不是置灰）。 */
    var decision by mutableStateOf(NewlineDecision(NewlineState.NoInfo, null))
        private set

    private var recognized = false

    /** 手动指定期间见过全屏迹象：之后迹象全部消失才算「前台程序退出了」。 */
    private var manualSawFullScreen = false

    fun choose(mode: NewlineMode, fg: Foreground): NewlineDecision {
        manual = mode
        manualSawFullScreen = false
        return observe(fg)
    }

    fun observe(fg: Foreground): NewlineDecision {
        if (fg.live) {
            if (!fg.fullScreen) {
                recognized = false
                if (manual != NewlineMode.Auto && manualSawFullScreen) manual = NewlineMode.Auto
                manualSawFullScreen = false
            } else {
                if (manual != NewlineMode.Auto) manualSawFullScreen = true
                // SSH：标题或启动横幅认出一次就记住——claude 的标题开聊后就不带名字了，codex 的横幅会滚走
                if (!recognized && fg.process == null) {
                    recognized = Newline.titleNames(fg.title) || fg.screen?.let { Newline.bannerOn(it()) } == true
                }
            }
        }
        val d = Newline.decide(manual, fg, recognized)
        if (d != decision) decision = d
        return d
    }

    /** 会话重连：之前认出的、见过的都不作数了。 */
    fun reset() {
        recognized = false
        manualSawFullScreen = false
    }
}

/**
 * 程序有没有打开键盘协议（kitty 的 `CSI > flags u` / `CSI = flags u` / `CSI < n u`，xterm 的 `CSI > 4 ; n m`）。
 * 仿真器不认这些序列，所以在喂给它之前先在字节流上看一眼；序列被拆在两次读之间也认得出来。
 */
class KeyboardProtocolSniffer {
    private var state = 0
    private val params = StringBuilder()

    /** kitty 键盘协议压栈的层数（flags 为 0 的不算）。 */
    @Volatile var kittyDepth = 0
        private set

    /** modifyOtherKeys 的级别（0 = 关）。 */
    @Volatile var modifyOtherKeys = 0
        private set

    val active: Boolean get() = kittyDepth > 0 || modifyOtherKeys > 0

    fun feed(data: ByteArray, length: Int) {
        for (i in 0 until length) {
            val b = data[i].toInt()
            when (state) {
                0 -> if (b == 0x1b) state = 1
                1 -> state = if (b == '['.code) {
                    params.setLength(0)
                    2
                } else if (b == 0x1b) 1 else 0
                else -> when {
                    // 参数字节 0x30–0x3F（数字、分号、< = > ?）
                    b in 0x30..0x3f && params.length < 24 -> params.append(b.toChar())
                    else -> {
                        if (b in 0x40..0x7e) final(b.toChar())
                        state = if (b == 0x1b) 1 else 0
                    }
                }
            }
        }
    }

    private fun final(c: Char) {
        val p = params
        if (p.isEmpty()) return
        val nums = p.substring(1).split(';').map { it.toIntOrNull() }
        when {
            c == 'u' && p[0] == '>' -> if ((nums.getOrNull(0) ?: 0) != 0) kittyDepth++
            c == 'u' && p[0] == '<' -> kittyDepth = (kittyDepth - (nums.getOrNull(0) ?: 1).coerceAtLeast(1)).coerceAtLeast(0)
            // CSI = flags ; mode u：直接设当前 flags（mode 缺省 1 = 整个替换）
            c == 'u' && p[0] == '=' -> {
                val flags = nums.getOrNull(0) ?: 0
                if ((nums.getOrNull(1) ?: 1) == 1) kittyDepth = if (flags != 0) kittyDepth.coerceAtLeast(1) else 0
            }
            c == 'm' && p[0] == '>' && nums.getOrNull(0) == 4 -> modifyOtherKeys = nums.getOrNull(1) ?: 0
        }
    }

    fun reset() {
        state = 0
        kittyDepth = 0
        modifyOtherKeys = 0
    }
}

/** 从 `/proc/<pid>/cmdline` 的内容里取进程名的候选。 */
object ProcessNames {
    private val INTERPRETERS = setOf("node", "nodejs", "bun", "deno", "sh", "bash", "zsh", "dash", "env", "python", "python3")

    /**
     * [cmdline]：以 NUL 分隔的 argv。返回 argv[0] 的文件名；argv[0] 是解释器时再带上后面第一个不是选项的参数的文件名
     * （`node /usr/lib/node_modules/@anthropic-ai/claude-code/cli.js` 认不出来，但 `node /usr/bin/claude`、`sh ./codex` 可以）。
     * 登录 shell 的 `-sh` 去掉前面的横线。
     */
    fun of(cmdline: String): List<String> {
        val argv = cmdline.split('\u0000').filter { it.isNotEmpty() }
        val first = argv.firstOrNull() ?: return emptyList()
        val name = base(first).removePrefix("-")
        val out = mutableListOf(name)
        if (name in INTERPRETERS) argv.drop(1).firstOrNull { !it.startsWith("-") }?.let { out += base(it) }
        return out
    }

    private fun base(path: String): String = path.substringAfterLast('/')

    /**
     * `/proc/<pid>/stat` 的第 8 个字段：控制终端的前台进程组。进程名（第 2 个字段）可能含空格和括号，从最后一个 `)` 之后数。
     */
    fun foregroundGroup(stat: String): Int? =
        stat.substringAfterLast(')').trim().split(' ').getOrNull(5)?.toIntOrNull()?.takeIf { it > 0 }
}

/** Newline 键相关的界面文字（资源 id；文字在 strings.xml）。 */
object NewlineTexts {
    /** 置灰时点了一下：闪一句为什么不发、怎么办。 */
    fun hint(state: NewlineState): Int = when (state) {
        NewlineState.NoInfo -> R.string.term_newline_no_info
        NewlineState.Manual -> R.string.term_newline_off
        else -> R.string.term_newline_unknown
    }

    /** 读屏：Newline 键现在会做什么。 */
    fun spoken(d: NewlineDecision): Int = when {
        d.bytes == Newline.AI_CLI -> R.string.term_a11y_newline_ai
        d.bytes == Newline.LINE -> R.string.term_a11y_newline_line
        d.state == NewlineState.NoInfo -> R.string.term_newline_no_info
        d.state == NewlineState.Manual -> R.string.term_newline_off
        else -> R.string.term_newline_unknown
    }
}
