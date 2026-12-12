package com.ywr.farport.ui.settings

/**
 * 设置页的目录（D17）：七个分区（2026-12 owner 要求在「终端」后加「快捷键盘」）、每区 ≤ 6 项，顺序就是页面上的顺序。界面按这张表逐项画（`when` 穷举，漏画编译不过），
 * 单测拿它对照 v1 的设置项清单，保证重排时一项都没丢。
 */
enum class SettingsSection { Appearance, Terminal, KeyBar, Remote, Network, Backup, Lab }

enum class SettingItem(val section: SettingsSection?) {
    // 外观
    Theme(SettingsSection.Appearance),
    Language(SettingsSection.Appearance),

    // 终端
    Font(SettingsSection.Terminal),
    FontSize(SettingsSection.Terminal),
    Scrollback(SettingsSection.Terminal),
    LocalShell(SettingsSection.Terminal),
    OpenMode(SettingsSection.Terminal),
    UploadDir(SettingsSection.Terminal),

    // 快捷键盘（终端键盘用哪种、打开时问不问；系统键盘上方那排快捷键的布局）
    Keyboard(SettingsSection.KeyBar),
    KeyRows(SettingsSection.KeyBar),
    KeyLayout(SettingsSection.KeyBar),

    // 远控
    RdpQuality(SettingsSection.Remote),
    AutoQuality(SettingsSection.Remote),
    FrameRate(SettingsSection.Remote),
    PointerMode(SettingsSection.Remote),
    Landscape(SettingsSection.Remote),
    RdpComponent(SettingsSection.Remote),

    // 网络与跳板
    Proxy(SettingsSection.Network),
    JumpHosts(SettingsSection.Network),
    Permissions(SettingsSection.Network),

    // 备份（含危险操作，各自二次确认）
    ExportHosts(SettingsSection.Backup),
    Logs(SettingsSection.Backup),
    ClearCredentials(SettingsSection.Backup),
    ResetSettings(SettingsSection.Backup),

    // 实验室
    StatsOverlay(SettingsSection.Lab),

    // 页脚（不算分区）：版本与开源清单
    About(null),
    Licenses(null),
}

object SettingsCatalog {
    val sections: List<Pair<SettingsSection, List<SettingItem>>> =
        SettingsSection.entries.map { s -> s to SettingItem.entries.filter { it.section == s } }

    val footer: List<SettingItem> = SettingItem.entries.filter { it.section == null }

    const val MAX_PER_SECTION = 6

    /**
     * [item] 在设置页 LazyColumn 里的下标（跳转定位用）。和 SettingsScreen 的排法一一对应：
     * 顶栏 1 项，每个分区 = 标题 1 项 + 各设置项，页脚 = 「关于」标题 1 项 + 页脚各项。
     */
    fun lazyIndexOf(item: SettingItem): Int {
        var i = 1
        for ((_, list) in sections) {
            i++
            val at = list.indexOf(item)
            if (at >= 0) return i + at
            i += list.size
        }
        return i + 1 + footer.indexOf(item).coerceAtLeast(0)
    }

    /** 危险操作：点了先弹二次确认。 */
    val dangerous: Set<SettingItem> = setOf(SettingItem.ClearCredentials, SettingItem.ResetSettings)
}
