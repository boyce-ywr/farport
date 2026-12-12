package com.ywr.farport.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 设置页重排（D17）：七区、每区 ≤ 6 项、v1 的设置项一项不丢。 */
class SettingsCatalogTest {
    @Test fun `七个分区，顺序固定（快捷键盘紧跟终端）`() {
        assertEquals(
            listOf(
                SettingsSection.Appearance, SettingsSection.Terminal, SettingsSection.KeyBar, SettingsSection.Remote,
                SettingsSection.Network, SettingsSection.Backup, SettingsSection.Lab,
            ),
            SettingsCatalog.sections.map { it.first },
        )
    }

    @Test fun `每区 1 到 6 项`() {
        for ((s, items) in SettingsCatalog.sections) {
            assertTrue("$s 有 ${items.size} 项", items.size in 1..SettingsCatalog.MAX_PER_SECTION)
        }
    }

    @Test fun `v1 设置页的每一项都还在`() {
        // v1（M4）设置页从上到下的全部项目：主题、语言、字体、字号、回滚行数、本地 shell、RDP 默认画质、RDP 组件、
        // 代理、权限、导出连接配置、日志、关于、开源清单；外加会话里的远控偏好（画质跟随 / 帧率档位 / 指针 / 横屏 / 统计浮层）
        val v1 = listOf(
            SettingItem.Theme, SettingItem.Language, SettingItem.Font, SettingItem.FontSize, SettingItem.Scrollback,
            SettingItem.LocalShell, SettingItem.RdpQuality, SettingItem.RdpComponent, SettingItem.Proxy, SettingItem.Permissions,
            SettingItem.ExportHosts, SettingItem.Logs, SettingItem.About, SettingItem.Licenses,
            SettingItem.AutoQuality, SettingItem.FrameRate, SettingItem.PointerMode, SettingItem.Landscape, SettingItem.StatsOverlay,
        )
        val shown = SettingsCatalog.sections.flatMap { it.second } + SettingsCatalog.footer
        for (item in v1) assertTrue("$item 丢了", item in shown)
        assertEquals("每一项只出现一次", shown.size, shown.toSet().size)
        assertEquals("枚举里的每一项都画出来了", SettingItem.entries.toSet(), shown.toSet())
    }

    @Test fun `提升为一级页之后，原有分区里的项目与顺序原样不动（只多了快捷键盘一区、上传目录、终端键盘）`() {
        // 设置从「⋯」菜单挪到底栏（进入方式变了、内容不变）：这张表是挪之前（v1.5.1）的清单，
        // 加上 owner 要求的「快捷键盘」分区与终端区末尾的「附件上传目录」，以及快捷键盘区开头的「终端键盘」
        // （内置 / 系统、打开时问不问——v1.6.0 真机反馈后加的）；名字就是设置页 LazyColumn 的 key
        val before = listOf(
            "Appearance" to listOf("Theme", "Language"),
            "Terminal" to listOf("Font", "FontSize", "Scrollback", "LocalShell", "OpenMode", "UploadDir"),
            "KeyBar" to listOf("Keyboard", "KeyRows", "KeyLayout"),
            "Remote" to listOf("RdpQuality", "AutoQuality", "FrameRate", "PointerMode", "Landscape", "RdpComponent"),
            "Network" to listOf("Proxy", "JumpHosts", "Permissions"),
            "Backup" to listOf("ExportHosts", "Logs", "ClearCredentials", "ResetSettings"),
            "Lab" to listOf("StatsOverlay"),
        )
        assertEquals(before, SettingsCatalog.sections.map { (s, items) -> s.name to items.map { it.name } })
        assertEquals(listOf("About", "Licenses"), SettingsCatalog.footer.map { it.name })
        assertEquals(7, SettingsCatalog.sections.size)
    }

    @Test fun `分区归属`() {
        fun of(s: SettingsSection) = SettingsCatalog.sections.first { it.first == s }.second
        assertEquals(listOf(SettingItem.Theme, SettingItem.Language), of(SettingsSection.Appearance))
        assertTrue(SettingItem.Proxy in of(SettingsSection.Network))
        assertTrue(SettingItem.RdpComponent in of(SettingsSection.Remote))
        assertTrue(SettingItem.Logs in of(SettingsSection.Backup))
        assertEquals(listOf(SettingItem.Keyboard, SettingItem.KeyRows, SettingItem.KeyLayout), of(SettingsSection.KeyBar))
        assertTrue(SettingItem.UploadDir in of(SettingsSection.Terminal))
    }

    @Test fun `危险操作都在备份区且需要确认`() {
        assertEquals(setOf(SettingItem.ClearCredentials, SettingItem.ResetSettings), SettingsCatalog.dangerous)
        for (d in SettingsCatalog.dangerous) assertEquals(SettingsSection.Backup, d.section)
    }

    @Test fun `跳转用的下标和设置页的排法一致`() {
        // 按 SettingsScreen 的 LazyColumn 排一遍：顶栏、(分区标题 + 各项)…、「关于」标题 + 页脚
        val rows = buildList {
            add("top")
            for ((section, list) in SettingsCatalog.sections) {
                add("s:" + section.name)
                list.forEach { add(it.name) }
            }
            add("s:about")
            SettingsCatalog.footer.forEach { add(it.name) }
        }
        for (item in SettingItem.entries) assertEquals(item.name, rows[SettingsCatalog.lazyIndexOf(item)])
        // 这些就是 LazyColumn 的 key：重复会让设置页直接崩
        assertEquals(rows.size, rows.toSet().size)
    }

    @Test fun `RDP 组件放在远控分区（高级），不在别处`() {
        assertEquals(SettingsSection.Remote, SettingItem.RdpComponent.section)
        assertEquals(SettingItem.RdpComponent, SettingsCatalog.sections.first { it.first == SettingsSection.Remote }.second.last())
    }
}
