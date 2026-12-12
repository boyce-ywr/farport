package com.ywr.farport.data

import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateOf
import com.ywr.farport.core.base.ProxyConfig
import com.ywr.farport.core.base.ProxyType
import com.ywr.farport.core.files.UploadPaths
import com.ywr.farport.core.keyboard.KeyboardChoice
import com.ywr.farport.core.mux.OpenMode
import com.ywr.farport.feature.terminal.KeyBarCodec
import com.ywr.farport.feature.terminal.KeyBarConfig
import com.ywr.farport.feature.terminal.KeyBarPreset
import com.ywr.farport.feature.terminal.KeyboardAsk
import com.ywr.farport.feature.terminal.KeyboardPrefs
import com.ywr.farport.feature.terminal.TerminalKeyboard
import kotlin.reflect.KProperty

/** 设置的落盘接口：真机上是 SharedPreferences（[PrefsStore]），单测里是内存表。 */
interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String?)
}

class PrefsStore(private val prefs: SharedPreferences) : KeyValueStore {
    /** M1–M3 把字号存成 float、行数存成 int、开关存成 boolean；这里统一按字符串读写，旧值照样认。 */
    override fun getString(key: String): String? = prefs.all[key]?.toString()

    override fun putString(key: String, value: String?) {
        // 旧版本可能用别的类型存过同一个键：先 remove 再 put，避免类型冲突
        prefs.edit().remove(key).apply { if (value != null) putString(key, value) }.apply()
    }
}

class MemoryStore(val map: MutableMap<String, String> = HashMap()) : KeyValueStore {
    override fun getString(key: String): String? = map[key]
    override fun putString(key: String, value: String?) {
        if (value == null) map.remove(key) else map[key] = value
    }
}

enum class ThemeMode { System, Dark, Light }

/** 等宽字体（终端、代码、地址共用，见 Theme.kt 的 MonoFamily）。 */
enum class MonoFont { System, Serif, Custom }

/**
 * 全局设置（M4）。每一项都是「内存里的 Compose 状态 + 立刻写盘」：界面读它会自动重组，
 * 进程重启后从 [store] 读回来。非法的存量值（手改、旧版本）一律回落到默认值，不抛异常。
 */
class Settings(private val store: KeyValueStore) {

    private inner class Pref<T>(private val key: String, private val parse: (String?) -> T, private val format: (T) -> String?) {
        private val state = mutableStateOf(parse(store.getString(key)))
        operator fun getValue(thisRef: Any?, property: KProperty<*>): T = state.value
        operator fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
            // 写进去的值也过一遍 parse：越界的会被钳到合法范围
            val clean = parse(format(value))
            state.value = clean
            store.putString(key, format(clean))
        }
    }

    private fun bool(key: String, default: Boolean) =
        Pref(key, { it?.toBooleanStrictOrNull() ?: default }, { it.toString() })

    private inline fun <reified E : Enum<E>> enumPref(key: String, default: E) =
        Pref(key, { v -> enumValues<E>().firstOrNull { it.name == v } ?: default }, { it.name })

    // ── 外观 ──
    var theme: ThemeMode by enumPref("theme", ThemeMode.System)

    /** `system` / `zh` / `en`（见 AppLocale）。 */
    var language: String by Pref("language", { if (it in LANGUAGES) it!! else LANGUAGE_SYSTEM }, { it })

    // ── 终端 ──
    var monoFont: MonoFont by enumPref("mono_font", MonoFont.System)

    /** 导入的字体文件原来的名字（只用于显示；文件本体在 filesDir/fonts 下）。 */
    var customFontName: String by Pref("mono_font_name", { it.orEmpty() }, { it })

    var fontSizeSp: Float by Pref(
        "font_size",
        { (it?.toFloatOrNull() ?: DEFAULT_FONT_SP).coerceIn(MIN_FONT_SP, MAX_FONT_SP) },
        { it.toString() },
    )

    /** scrollback 行数上限（新会话生效）。只接受 [SCROLLBACK_CHOICES] 里的值。 */
    var scrollbackRows: Int by Pref(
        "scrollback",
        { v -> v?.toIntOrNull()?.takeIf { it in SCROLLBACK_CHOICES } ?: DEFAULT_SCROLLBACK },
        { it.toString() },
    )

    /** 本地 shell 的可执行文件（绝对路径）。 */
    var localShell: String by Pref(
        "local_shell",
        { v -> v?.trim()?.takeIf { it.startsWith("/") && it.length > 1 } ?: DEFAULT_SHELL },
        { it },
    )

    /**
     * 「打开主机时」：SSH 主机的打开方式选「跟随全局」时用它。只有 普通 shell（出厂）/ tmux / herdr 三项（[OpenMode.GLOBAL_CHOICES]）。
     */
    var openMode: OpenMode by Pref("open_mode", { OpenMode.globalFromId(it) }, { it.id })

    /** 终端附件的远端上传目录（`~` 开头相对登录目录）。 */
    var uploadDir: String by Pref(
        "upload_dir",
        { v -> v?.trim()?.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) } ?: UploadPaths.DEFAULT_DIR },
        { it },
    )

    // ── 快捷键盘 ──
    /** 终端底部快捷键盘的布局（[KeyBarCodec] 的 JSON）；没存过 / 存坏了 = 默认（升级前那一排）。 */
    var keyBar: KeyBarConfig by Pref("key_bar", { KeyBarCodec.decode(it) }, { if (it == KeyBarPreset.DEFAULT) null else KeyBarCodec.encode(it) })

    /**
     * 用哪种键盘：内置键盘（应用内的终端键盘面板，出厂），还是系统键盘（终端里是「快捷键栏 + 系统键盘」）。
     * 打开键盘时在选择条上选的、或面板 / 快捷键栏 / 路径输入框上的 ⌨ 切过去的，记住上次用的那一种；
     * 终端和路径类输入框共用这一项。
     */
    var terminalKeyboard: TerminalKeyboard by enumPref("terminal_keyboard", TerminalKeyboard.Panel)

    /** 打开终端键盘时要不要先问用哪种：没选过（出厂，问一次）/ 每次都问 / 不再问。设置页可以把「不再问」重置。 */
    var keyboardAsk: KeyboardAsk by enumPref("terminal_keyboard_ask", KeyboardAsk.First)

    /** 上面两项给终端键盘开关（KeyboardToggle）用的那一面。 */
    val keyboardPrefs: KeyboardPrefs = object : KeyboardPrefs {
        override var kind: TerminalKeyboard
            get() = terminalKeyboard
            set(value) { terminalKeyboard = value }
        override var ask: KeyboardAsk
            get() = keyboardAsk
            set(value) { keyboardAsk = value }
    }

    /** 同一项类型给路径类输入框用的那一面：它们上面的 ⌨ 切换写的也是 [terminalKeyboard]。 */
    val keyboardChoice: KeyboardChoice = object : KeyboardChoice {
        override var system: Boolean
            get() = terminalKeyboard == TerminalKeyboard.System
            set(value) { terminalKeyboard = if (value) TerminalKeyboard.System else TerminalKeyboard.Panel }
    }

    // ── 远程桌面 ──
    /** RDP 默认画质：`Low`（出厂，D14）或 `High`。连接没有单独选过画质时用它。 */
    var rdpDefaultQuality: String by Pref("rdp_quality", { if (it == "High") "High" else "Low" }, { it })

    // ── 网络 ──
    var proxyType: ProxyType by enumPref("proxy_type", ProxyType.None)
    var proxyHost: String by Pref("proxy_host", { it?.trim().orEmpty() }, { it })
    var proxyPort: Int by Pref("proxy_port", { v -> v?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 0 }, { it.toString() })
    var proxyBypassLocal: Boolean by bool("proxy_bypass_lan", true)

    /** 当前的代理配置（SSH 与远程桌面每次连接时现取）。 */
    val proxy: ProxyConfig get() = ProxyConfig(proxyType, proxyHost, proxyPort, proxyBypassLocal)

    // ── 其它 ──
    /** 凭据是否挂了生物识别锁（存储层的 protectNewSecrets 跟着它走）。 */
    var biometricLock: Boolean by bool("biometric_lock", false)

    /** 用户在首页点过「以后再说」，不再主动弹存储授权引导。 */
    var storagePromptDismissed: Boolean by bool("storage_prompt_dismissed", false)

    /** 首次启动引导走完（或跳过）了。 */
    var onboardingDone: Boolean by bool("onboarding_done", false)

    /**
     * 设置页「恢复默认设置」：外观 / 终端 / 远控 / 网络各项回到出厂值。不动主机、密钥、凭据，
     * 也不动生物识别锁（它连着凭据库的加密方式，只能在密钥页里开关）和首次引导的完成标记。
     */
    fun resetToDefaults() {
        theme = ThemeMode.System
        language = LANGUAGE_SYSTEM
        monoFont = MonoFont.System
        customFontName = ""
        fontSizeSp = DEFAULT_FONT_SP
        scrollbackRows = DEFAULT_SCROLLBACK
        localShell = DEFAULT_SHELL
        openMode = OpenMode.GLOBAL_DEFAULT
        uploadDir = UploadPaths.DEFAULT_DIR
        keyBar = KeyBarPreset.DEFAULT
        terminalKeyboard = TerminalKeyboard.Panel
        keyboardAsk = KeyboardAsk.First
        rdpDefaultQuality = "Low"
        proxyType = ProxyType.None
        proxyHost = ""
        proxyPort = 0
        proxyBypassLocal = true
    }

    companion object {
        const val LANGUAGE_SYSTEM = "system"
        val LANGUAGES = listOf(LANGUAGE_SYSTEM, "zh", "en")

        // 与终端里的 A−/A+、双指捏合同一对上下界
        const val MIN_FONT_SP = com.ywr.farport.feature.terminal.MIN_FONT_SP
        const val MAX_FONT_SP = com.ywr.farport.feature.terminal.MAX_FONT_SP
        const val DEFAULT_FONT_SP = 13f

        val SCROLLBACK_CHOICES = listOf(10_000, 50_000, 100_000, 200_000)
        const val DEFAULT_SCROLLBACK = 50_000

        const val DEFAULT_SHELL = "/system/bin/sh"
    }
}
