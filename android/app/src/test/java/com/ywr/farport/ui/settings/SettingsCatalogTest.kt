package com.ywr.farport.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 设置页重排（D17）：六区、每区 ≤ 6 项、v1 的设置项一项不丢。 */
class SettingsCatalogTest {
    @Test fun `六个分区，顺序固定`() {
        assertEquals(
            listOf(
                SettingsSection.Appearance, SettingsSection.Terminal, SettingsSection.Remote,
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

    @Test fun `分区归属`() {
        fun of(s: SettingsSection) = SettingsCatalog.sections.first { it.first == s }.second
        assertEquals(listOf(SettingItem.Theme, SettingItem.Language), of(SettingsSection.Appearance))
        assertTrue(SettingItem.Proxy in of(SettingsSection.Network))
        assertTrue(SettingItem.RdpComponent in of(SettingsSection.Remote))
        assertTrue(SettingItem.Logs in of(SettingsSection.Backup))
    }

    @Test fun `危险操作都在备份区且需要确认`() {
        assertEquals(setOf(SettingItem.ClearCredentials, SettingItem.ResetSettings), SettingsCatalog.dangerous)
        for (d in SettingsCatalog.dangerous) assertEquals(SettingsSection.Backup, d.section)
    }
}
