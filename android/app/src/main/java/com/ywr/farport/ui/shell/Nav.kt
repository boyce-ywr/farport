package com.ywr.farport.ui.shell

/**
 * 一级导航（D17）：底部固定四项——三个功能页（三支柱：终端 / 远控 / 文件）+ 设置。顺序就是底栏从左到右的顺序。
 * 纯 Kotlin，不碰 Android：编码 / 解码 / 返回栈都能离线单测。
 */
enum class Pillar {
    Terminal, Remote, Files, Settings;

    /** 功能页（三支柱）。设置不是：在设置页按返回键要回到上一次所在的功能页（[Nav.backFromTab]）。 */
    val isFeature: Boolean get() = this != Settings
}

/**
 * 当前在哪一屏。[Main] = 四个一级页（具体哪一页看 [Pillar]，单独保存，所以进二级页再回来仍是原来那一页）；
 * 其余是叠在一级页上面的二级页 / 会话。设置是一级页（[Pillar.Settings]），不在这里。
 */
sealed interface Screen {
    data object Main : Screen

    /** 正在进行的会话（终端或远程桌面）。返回回到一级页。 */
    data class Session(val sessionId: String) : Screen

    /** 一台 SSH 主机上的远端会话（tmux / herdr）：列出、接入、新建、改名、结束。返回回到一级页。 */
    data class MuxSessions(val hostId: String) : Screen

    /** 主机库：新增 / 编辑 / 删除主机（三类主机都在这儿）。 */
    data object HostLibrary : Screen

    /** 编辑（[hostId] 为 null = 新建）一台主机；[returnTo] 是从哪儿进来的（一级页或主机库）。 */
    data class EditHost(val hostId: String?, val returnTo: Screen = Main, val protocol: String = "") : Screen

    /** 密钥库；[returnTo]：一级页，或正在编辑的那台主机。 */
    data class Keys(val returnTo: Screen = Main) : Screen

    /** 开源清单：从设置页进来，返回回一级页（那时一级页还停在「设置」）。 */
    data object Licenses : Screen

    /** 设置 → 快捷键盘（按键 / 预设 / 导入导出）。 */
    data object KeyBar : Screen

    /** 权限引导；[firstRun] = 首次启动（走完进一级页），否则是从设置页进来的（返回一级页，还停在「设置」）。 */
    data class Permissions(val firstRun: Boolean) : Screen
}

object Nav {
    /**
     * 系统返回键：二级页回到进来的地方；会话回一级页；一级页返回 null（具体怎么办看 [backFromTab]）。
     */
    fun back(s: Screen): Screen? = when (s) {
        Screen.Main -> null
        is Screen.Session -> Screen.Main
        is Screen.MuxSessions -> Screen.Main
        Screen.HostLibrary -> Screen.Main
        is Screen.EditHost -> s.returnTo
        is Screen.Keys -> s.returnTo
        Screen.Licenses -> Screen.Main
        Screen.KeyBar -> Screen.Main
        is Screen.Permissions -> Screen.Main
    }

    /**
     * 在一级页上按系统返回键：停在「设置」→ 回到上一次所在的功能页 [lastFeature]（不退出应用）；
     * 停在功能页 → null（交给系统 = 退到桌面，会话由前台服务保活）。
     */
    fun backFromTab(current: Pillar, lastFeature: Pillar): Pillar? = if (current.isFeature) null else lastFeature

    /** 关闭会话之后停在哪：[screen] 是哪一屏；[pillar] 非空 = 一级页要切到这一页。 */
    data class Landing(val screen: Screen, val pillar: Pillar? = null)

    /**
     * 「关闭会话」（会话顶栏的「关闭」、断线卡片上的「关闭会话」、列表页菜单里的「关闭」）之后停在哪。
     * 与 [back] 是两回事：返回键留着会话回列表；关闭是关掉这一个，接着用别的。
     *
     * - 正看着被关的这个会话（[current] 就是它）：还有别的会话 → 切到 [next]（最近用过的那个，由
     *   `SessionRoster` 给）；一个都不剩 → 回这类会话的列表页 [home]（终端回「终端」页，VNC / RDP 回「远控」页）。
     * - 没在看它（在列表页的菜单里关的，或正在别的会话里）：留在原地。
     */
    fun afterClose(current: Screen, closedId: String, home: Pillar, next: String?): Landing = when {
        current != Screen.Session(closedId) -> Landing(current)
        next != null -> Landing(Screen.Session(next))
        else -> Landing(Screen.Main, home)
    }

    /**
     * 编码成一个字符串（`rememberSaveable` 用，切语言 recreate 后回到原来那一屏）。
     * 嵌套的 [Screen.EditHost.returnTo] / [Screen.Keys.returnTo] 放在最后，递归编码；主机 id 是 UUID，不含 `|`。
     */
    fun encode(s: Screen): String = when (s) {
        Screen.Main -> "main"
        is Screen.Session -> "session:" + s.sessionId
        is Screen.MuxSessions -> "mux:" + s.hostId
        Screen.HostLibrary -> "library"
        is Screen.EditHost -> "edit:" + s.hostId.orEmpty() + "|" + s.protocol + "|" + encode(s.returnTo)
        is Screen.Keys -> "keys:" + encode(s.returnTo)
        Screen.Licenses -> "licenses"
        Screen.KeyBar -> "keybar"
        is Screen.Permissions -> "perm:" + s.firstRun
    }

    fun decode(v: String): Screen {
        val arg = v.substringAfter(':', "")
        return when (v.substringBefore(':')) {
            "session" -> if (arg.isEmpty()) Screen.Main else Screen.Session(arg)
            "mux" -> if (arg.isEmpty()) Screen.Main else Screen.MuxSessions(arg)
            "library" -> Screen.HostLibrary
            "edit" -> {
                val parts = arg.split('|', limit = 3)
                Screen.EditHost(
                    hostId = parts[0].ifEmpty { null },
                    protocol = parts.getOrElse(1) { "" },
                    returnTo = parts.getOrNull(2)?.let(::decode) ?: Screen.Main,
                )
            }
            "keys" -> Screen.Keys(if (arg.isEmpty()) Screen.Main else decode(arg))
            "licenses" -> Screen.Licenses
            "keybar" -> Screen.KeyBar
            "perm" -> Screen.Permissions(arg == "true")
            else -> Screen.Main
        }
    }

    fun decodePillar(v: String?): Pillar = Pillar.entries.firstOrNull { it.name == v } ?: Pillar.Terminal
}

/**
 * 关闭之后自动切到了下一个会话：新会话的「关闭」正好出现在手指底下，手抖的第二下会把它也关掉
 * （改成自动切换之前第二下落在列表页上，没有这个问题）。所以切过去之后的一小段时间内，对**刚切到的那个**会话的
 * 关闭不算数；过了这段时间，或者关的是别的会话（列表页的「关闭所有窗口」），照常关。
 * 纯 Kotlin：时间由调用方给（界面上用开机毫秒数）。
 */
class CloseGuard(private val windowMs: Long = WINDOW_MS) {
    private var guarded: String? = null
    private var until = 0L

    /** 关闭后自动切到了 [sessionId]。 */
    fun switchedTo(sessionId: String, nowMs: Long) {
        guarded = sessionId
        until = nowMs + windowMs
    }

    /** 现在关 [sessionId] 是不是上一下关闭的连点。 */
    fun isBounce(sessionId: String, nowMs: Long): Boolean = sessionId == guarded && nowMs < until

    companion object {
        /** 比系统的双击间隔（300 ms）略长；看清新会话再去点关闭，远不止这么久。 */
        const val WINDOW_MS = 400L
    }
}
