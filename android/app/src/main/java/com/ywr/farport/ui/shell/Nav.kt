package com.ywr.farport.ui.shell

/**
 * 三支柱导航（D17）：底部固定三项。顺序就是底栏从左到右的顺序。
 * 纯 Kotlin，不碰 Android：编码 / 解码 / 返回栈都能离线单测。
 */
enum class Pillar { Terminal, Remote, Files }

/**
 * 当前在哪一屏。[Main] = 三个一级页（具体哪一页看 [Pillar]，单独保存，所以进二级页再回来仍是原来那一页）；
 * 其余是叠在一级页上面的二级页 / 会话。
 */
sealed interface Screen {
    data object Main : Screen

    /** 正在进行的会话（终端或远程桌面）。返回回到一级页。 */
    data class Session(val sessionId: String) : Screen

    /** 主机库：新增 / 编辑 / 删除主机（三类主机都在这儿）。 */
    data object HostLibrary : Screen

    /** 编辑（[hostId] 为 null = 新建）一台主机；[returnTo] 是从哪儿进来的（一级页或主机库）。 */
    data class EditHost(val hostId: String?, val returnTo: Screen = Main, val protocol: String = "") : Screen

    /** 密钥库；[returnTo]：一级页、设置，或正在编辑的那台主机。 */
    data class Keys(val returnTo: Screen = Main) : Screen
    data object Settings : Screen
    data object Licenses : Screen

    /** 权限引导；[firstRun] = 首次启动（走完进一级页），否则是从设置进来的（返回设置）。 */
    data class Permissions(val firstRun: Boolean) : Screen
}

object Nav {
    /**
     * 系统返回键：二级页回到进来的地方；会话回一级页；一级页返回 null（交给系统 = 退到桌面，会话由前台服务保活）。
     */
    fun back(s: Screen): Screen? = when (s) {
        Screen.Main -> null
        is Screen.Session -> Screen.Main
        Screen.HostLibrary -> Screen.Main
        is Screen.EditHost -> s.returnTo
        is Screen.Keys -> s.returnTo
        Screen.Settings -> Screen.Main
        Screen.Licenses -> Screen.Settings
        is Screen.Permissions -> if (s.firstRun) Screen.Main else Screen.Settings
    }

    /**
     * 编码成一个字符串（`rememberSaveable` 用，切语言 recreate 后回到原来那一屏）。
     * 嵌套的 [Screen.EditHost.returnTo] / [Screen.Keys.returnTo] 放在最后，递归编码；主机 id 是 UUID，不含 `|`。
     */
    fun encode(s: Screen): String = when (s) {
        Screen.Main -> "main"
        is Screen.Session -> "session:" + s.sessionId
        Screen.HostLibrary -> "library"
        is Screen.EditHost -> "edit:" + s.hostId.orEmpty() + "|" + s.protocol + "|" + encode(s.returnTo)
        is Screen.Keys -> "keys:" + encode(s.returnTo)
        Screen.Settings -> "settings"
        Screen.Licenses -> "licenses"
        is Screen.Permissions -> "perm:" + s.firstRun
    }

    fun decode(v: String): Screen {
        val arg = v.substringAfter(':', "")
        return when (v.substringBefore(':')) {
            "session" -> if (arg.isEmpty()) Screen.Main else Screen.Session(arg)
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
            "settings" -> Screen.Settings
            "licenses" -> Screen.Licenses
            "perm" -> Screen.Permissions(arg == "true")
            else -> Screen.Main
        }
    }

    fun decodePillar(v: String?): Pillar = Pillar.entries.firstOrNull { it.name == v } ?: Pillar.Terminal
}
