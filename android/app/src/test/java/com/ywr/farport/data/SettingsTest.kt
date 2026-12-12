package com.ywr.farport.data

import com.ywr.farport.core.base.ProxyConfig
import com.ywr.farport.core.base.ProxyType
import com.ywr.farport.core.mux.OpenMode
import com.ywr.farport.feature.terminal.KeyBarPreset
import com.ywr.farport.feature.terminal.KeyboardAsk
import com.ywr.farport.feature.terminal.KeyboardPhase
import com.ywr.farport.feature.terminal.KeyboardToggle
import com.ywr.farport.feature.terminal.TerminalKeyboard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 设置项持久化：写进去、换一个 Settings 实例（= 进程重启）读回来；非法值回落默认。 */
class SettingsTest {
    private val store = MemoryStore()

    private fun reopen() = Settings(store)

    @Test fun `出厂默认值`() {
        val s = reopen()
        assertEquals(ThemeMode.System, s.theme)
        assertEquals("system", s.language)
        assertEquals(MonoFont.System, s.monoFont)
        assertEquals(13f, s.fontSizeSp, 0f)
        assertEquals(50_000, s.scrollbackRows)
        assertEquals("/system/bin/sh", s.localShell)
        assertEquals("打开主机时：出厂是普通 shell", OpenMode.Shell, s.openMode)
        assertEquals("D14：RDP 默认画质是低", "Low", s.rdpDefaultQuality)
        assertEquals(ProxyConfig.NONE, s.proxy)
        assertFalse(s.proxy.enabled)
        assertFalse(s.biometricLock)
        assertFalse(s.onboardingDone)
        assertTrue("没改过的设置不落盘", store.map.isEmpty())
    }

    @Test fun `每一项写入后重开都还在`() {
        reopen().apply {
            theme = ThemeMode.Light
            language = "en"
            monoFont = MonoFont.Custom
            customFontName = "JetBrainsMono-Regular.ttf"
            fontSizeSp = 17f
            scrollbackRows = 200_000
            localShell = "/system/xbin/bash"
            openMode = OpenMode.Tmux
            rdpDefaultQuality = "High"
            proxyType = ProxyType.Socks5
            proxyHost = "10.0.0.2"
            proxyPort = 1080
            proxyBypassLocal = false
            biometricLock = true
            storagePromptDismissed = true
            onboardingDone = true
        }
        val s = reopen()
        assertEquals(ThemeMode.Light, s.theme)
        assertEquals("en", s.language)
        assertEquals(MonoFont.Custom, s.monoFont)
        assertEquals("JetBrainsMono-Regular.ttf", s.customFontName)
        assertEquals(17f, s.fontSizeSp, 0f)
        assertEquals(200_000, s.scrollbackRows)
        assertEquals("/system/xbin/bash", s.localShell)
        assertEquals(OpenMode.Tmux, s.openMode)
        assertEquals("High", s.rdpDefaultQuality)
        assertEquals(ProxyConfig(ProxyType.Socks5, "10.0.0.2", 1080, bypassLocal = false), s.proxy)
        assertTrue(s.proxy.enabled)
        assertTrue(s.biometricLock)
        assertTrue(s.storagePromptDismissed)
        assertTrue(s.onboardingDone)
    }

    @Test fun `写入立刻对同一个实例可见（界面靠它重组）`() {
        val s = reopen()
        s.theme = ThemeMode.Dark
        assertEquals(ThemeMode.Dark, s.theme)
        s.proxyType = ProxyType.Http
        s.proxyHost = " proxy.example "
        s.proxyPort = 8080
        assertEquals(ProxyConfig(ProxyType.Http, "proxy.example", 8080), s.proxy)
    }

    @Test fun `越界的值被钳到合法范围`() {
        val s = reopen()
        s.fontSizeSp = 99f
        assertEquals(28f, s.fontSizeSp, 0f)
        assertEquals(28f, reopen().fontSizeSp, 0f)
        s.fontSizeSp = 1f
        assertEquals(8f, s.fontSizeSp, 0f)
        s.scrollbackRows = 12_345
        assertEquals("不在可选项里的行数回落默认", 50_000, s.scrollbackRows)
        s.proxyPort = 70_000
        assertEquals(0, s.proxyPort)
        s.localShell = "bash"
        assertEquals("不是绝对路径的 shell 回落默认", "/system/bin/sh", s.localShell)
        s.rdpDefaultQuality = "Ultra"
        assertEquals("Low", s.rdpDefaultQuality)
        s.language = "fr"
        assertEquals("system", s.language)
    }

    @Test fun `存量里的脏数据不会让应用起不来`() {
        store.map.putAll(
            mapOf(
                "theme" to "Sepia", "language" to "", "mono_font" to "Comic", "font_size" to "big",
                "scrollback" to "-1", "local_shell" to "", "rdp_quality" to "", "proxy_type" to "Tor",
                "proxy_port" to "abc", "proxy_bypass_lan" to "maybe", "biometric_lock" to "1",
            ),
        )
        val s = reopen()
        assertEquals(ThemeMode.System, s.theme)
        assertEquals("system", s.language)
        assertEquals(MonoFont.System, s.monoFont)
        assertEquals(13f, s.fontSizeSp, 0f)
        assertEquals(50_000, s.scrollbackRows)
        assertEquals("/system/bin/sh", s.localShell)
        assertEquals("Low", s.rdpDefaultQuality)
        assertEquals(ProxyType.None, s.proxyType)
        assertEquals(0, s.proxyPort)
        assertTrue(s.proxyBypassLocal)
        assertFalse(s.biometricLock)
    }

    @Test fun `M3 存下来的旧设置照样认`() {
        // PrefsStore 把旧的 float / int / boolean 值按字符串读出来，就是这个样子
        store.map.putAll(mapOf("font_size" to "15.0", "scrollback" to "100000", "biometric_lock" to "true", "storage_prompt_dismissed" to "true"))
        val s = reopen()
        assertEquals(15f, s.fontSizeSp, 0f)
        assertEquals(100_000, s.scrollbackRows)
        assertTrue(s.biometricLock)
        assertTrue(s.storagePromptDismissed)
    }

    @Test fun `RDP 画质：连接没选过就跟随设置里的默认，选过的不受影响`() {
        val unset = RemoteOptions()
        assertEquals("Low", unset.effectiveQuality(Protocol.Rdp, rdpDefault = "Low"))
        assertEquals("High", unset.effectiveQuality(Protocol.Rdp, rdpDefault = "High"))
        assertEquals("Low", RemoteOptions(quality = "Low").effectiveQuality(Protocol.Rdp, rdpDefault = "High"))
        assertEquals("High", RemoteOptions(quality = "High").effectiveQuality(Protocol.Rdp, rdpDefault = "Low"))
        // 远控 v2：RDP 也有四档（低 / 中 / 高 / 4K），选过的原样生效；不认识的值按没选过处理
        assertEquals("Medium", RemoteOptions(quality = "Medium").effectiveQuality(Protocol.Rdp, rdpDefault = "High"))
        assertEquals("Ultra", RemoteOptions(quality = "Ultra").effectiveQuality(Protocol.Rdp))
        assertEquals("Low", RemoteOptions(quality = "bogus").effectiveQuality(Protocol.Rdp))
        assertEquals("M3 的「无损」= 4K 档", "Ultra", RemoteOptions(quality = "Lossless").effectiveQuality(Protocol.Vnc))
        assertEquals("VNC 不看 RDP 的默认值", "High", unset.effectiveQuality(Protocol.Vnc, rdpDefault = "Low"))
        assertEquals("Medium", RemoteOptions(quality = "Medium").effectiveQuality(Protocol.Vnc))
    }

    @Test fun `恢复默认设置：各项回到出厂值，生物识别锁与引导标记不动`() {
        val s = reopen()
        s.theme = ThemeMode.Dark
        s.language = "en"
        s.monoFont = MonoFont.Serif
        s.fontSizeSp = 20f
        s.scrollbackRows = 200_000
        s.openMode = OpenMode.Herdr
        s.rdpDefaultQuality = "High"
        s.proxyType = ProxyType.Socks5
        s.proxyHost = "127.0.0.1"
        s.proxyPort = 1080
        s.proxyBypassLocal = false
        s.biometricLock = true
        s.onboardingDone = true
        s.uploadDir = "/srv/in"
        s.keyBar = KeyBarPreset.Tmux.config
        s.terminalKeyboard = TerminalKeyboard.System
        s.keyboardAsk = KeyboardAsk.Never
        s.resetToDefaults()
        val r = reopen()
        assertEquals(ThemeMode.System, r.theme)
        assertEquals("system", r.language)
        assertEquals(MonoFont.System, r.monoFont)
        assertEquals(13f, r.fontSizeSp, 0f)
        assertEquals(50_000, r.scrollbackRows)
        assertEquals(OpenMode.Shell, r.openMode)
        assertEquals("Low", r.rdpDefaultQuality)
        assertEquals(ProxyConfig.NONE, r.proxy)
        assertTrue(r.proxyBypassLocal)
        assertTrue("生物识别锁连着凭据加密方式，不跟着重置", r.biometricLock)
        assertTrue(r.onboardingDone)
        assertEquals("~/.farport/uploads", r.uploadDir)
        assertEquals(KeyBarPreset.DEFAULT, r.keyBar)
        assertEquals(TerminalKeyboard.Panel, r.terminalKeyboard)
        assertEquals("恢复默认设置后，打开键盘时再问一次", KeyboardAsk.First, r.keyboardAsk)
    }

    @Test fun `终端键盘：出厂是内置键盘、打开时问一次；都不落盘`() {
        val s = reopen()
        assertEquals(TerminalKeyboard.Panel, s.terminalKeyboard)
        assertEquals(KeyboardAsk.First, s.keyboardAsk)
        assertTrue(store.map.isEmpty())
    }

    @Test fun `终端键盘：选择条上选了系统键盘 + 不再问，重启后打开键盘直接是系统键盘`() {
        val kb = KeyboardToggle(reopen().keyboardPrefs)
        kb.open()
        assertEquals(KeyboardPhase.Choosing, kb.phase)
        kb.pick(TerminalKeyboard.System, dontAsk = true)
        assertEquals("System", store.map["terminal_keyboard"])
        assertEquals("Never", store.map["terminal_keyboard_ask"])
        // 重启：设置和开关都是新的实例，键盘是关着的
        val again = reopen()
        assertEquals(TerminalKeyboard.System, again.terminalKeyboard)
        assertEquals(KeyboardAsk.Never, again.keyboardAsk)
        val kb2 = KeyboardToggle(again.keyboardPrefs)
        assertEquals(KeyboardPhase.Closed, kb2.phase)
        kb2.open()
        assertEquals(KeyboardPhase.Open, kb2.phase)
        assertEquals(TerminalKeyboard.System, kb2.kind)
    }

    @Test fun `终端键盘：去掉「不再问」再选，重启后每次打开还是问；⌨ 切过去的类型也记住`() {
        val kb = KeyboardToggle(reopen().keyboardPrefs)
        kb.open()
        kb.pick(TerminalKeyboard.Panel, dontAsk = false)
        kb.switchKind()
        val again = reopen()
        assertEquals(KeyboardAsk.Always, again.keyboardAsk)
        assertEquals(TerminalKeyboard.System, again.terminalKeyboard)
        val kb2 = KeyboardToggle(again.keyboardPrefs)
        kb2.open()
        assertEquals(KeyboardPhase.Choosing, kb2.phase)
        assertFalse(kb2.dontAsk)
    }

    @Test fun `终端键盘：设置里把「不再问」重置（打开「打开键盘时询问」），下次打开再问一次，类型不变`() {
        val s = reopen()
        s.terminalKeyboard = TerminalKeyboard.System
        s.keyboardAsk = KeyboardAsk.Never
        // 设置页的开关：开 = First，关 = Never
        reopen().keyboardAsk = KeyboardAsk.First
        val again = reopen()
        assertEquals("First", store.map["terminal_keyboard_ask"])
        val kb = KeyboardToggle(again.keyboardPrefs)
        kb.open()
        assertEquals(KeyboardPhase.Choosing, kb.phase)
        assertTrue(kb.dontAsk)
        assertEquals(TerminalKeyboard.System, kb.kind)
    }

    @Test fun `路径输入框与终端共用一项：默认是面板；哪边的 ⌨ 切过去，另一边跟着是同一种，重启后还在`() {
        val s = reopen()
        assertFalse("没选过：路径输入框默认弹内置面板", s.keyboardChoice.system)
        // 在路径输入框上点 ⌨ 切到系统键盘
        s.keyboardChoice.system = true
        assertEquals(TerminalKeyboard.System, s.keyboardPrefs.kind)
        assertEquals("打开时问不问不受影响", KeyboardAsk.First, s.keyboardAsk)
        assertTrue(reopen().keyboardChoice.system)
        // 在终端里用 ⌨ 切回面板
        val again = reopen()
        again.keyboardAsk = KeyboardAsk.Never
        val kb = KeyboardToggle(again.keyboardPrefs)
        kb.open()
        kb.switchKind()
        assertFalse(again.keyboardChoice.system)
        assertFalse(reopen().keyboardChoice.system)
    }

    @Test fun `终端键盘：存坏了的值回落出厂值`() {
        store.putString("terminal_keyboard", "Dvorak")
        store.putString("terminal_keyboard_ask", "maybe")
        val s = reopen()
        assertEquals(TerminalKeyboard.Panel, s.terminalKeyboard)
        assertEquals(KeyboardAsk.First, s.keyboardAsk)
    }

    @Test fun `快捷键盘：没存过是默认（不写盘），套用预设后重开还在，存坏了回默认`() {
        assertEquals(KeyBarPreset.DEFAULT, reopen().keyBar)
        val s = reopen()
        s.keyBar = KeyBarPreset.Haven.config
        assertEquals(KeyBarPreset.Haven.config, reopen().keyBar)
        s.keyBar = KeyBarPreset.DEFAULT
        assertNull("默认值不落盘：以后改默认布局，没动过的人跟着变", store.map["key_bar"])
        store.putString("key_bar", "{broken")
        assertEquals(KeyBarPreset.DEFAULT, reopen().keyBar)
    }

    @Test fun `上传目录：空白、控制字符回默认`() {
        assertEquals("~/.farport/uploads", reopen().uploadDir)
        for (bad in listOf("", "   ", "a\nb")) {
            store.putString("upload_dir", bad)
            assertEquals("~/.farport/uploads", reopen().uploadDir)
        }
        store.putString("upload_dir", " /srv/in ")
        assertEquals("/srv/in", reopen().uploadDir)
    }

    @Test fun `打开主机时：全局只认普通 shell、tmux、herdr，脏值与「跟随全局」回落普通 shell`() {
        store.putString("open_mode", "herdr")
        assertEquals(OpenMode.Herdr, reopen().openMode)
        for (bad in listOf("follow", "zellij", "", "TMUX")) {
            store.putString("open_mode", bad)
            assertEquals(bad, OpenMode.Shell, reopen().openMode)
        }
        val s = reopen()
        s.openMode = OpenMode.FollowGlobal
        assertEquals("写进去的也过一遍校验", OpenMode.Shell, s.openMode)
        assertEquals("shell", store.map["open_mode"])
    }
}
