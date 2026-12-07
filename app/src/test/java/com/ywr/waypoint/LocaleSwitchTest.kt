package com.ywr.waypoint

import com.ywr.waypoint.core.base.tx
import com.ywr.waypoint.core.files.FileKind
import com.ywr.waypoint.core.files.Formats
import com.ywr.waypoint.core.files.SortKey
import com.ywr.waypoint.data.MemoryStore
import com.ywr.waypoint.data.Settings
import com.ywr.waypoint.feature.remote.RemoteQuality
import com.ywr.waypoint.testing.XmlTexts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * locale 切换（M4）。真机上是 AppLocale 把 Texts 指到新语言的 Resources；这里用 XmlTexts 直接读两份 strings.xml，
 * 验证的是同一件事：文案不是在类初始化时定死的，切了语言马上跟着变；两份资源一一对应。
 */
class LocaleSwitchTest {
    @After fun tearDown() {
        XmlTexts.language = "zh"
    }

    @Test fun `设置值对应的语言`() {
        assertEquals(Locale.SIMPLIFIED_CHINESE, AppLocale.localeFor("zh"))
        assertEquals(Locale.ENGLISH, AppLocale.localeFor("en"))
        assertNull("跟随系统 = 不覆盖", AppLocale.localeFor("system"))
        assertNull(AppLocale.localeFor("fr"))
    }

    @Test fun `语言设置持久化`() {
        val store = MemoryStore()
        Settings(store).language = "en"
        assertEquals("en", Settings(store).language)
        Settings(store).language = "system"
        assertEquals("system", Settings(store).language)
    }

    @Test fun `切换后界面文字、枚举标签、错误文案都换成新语言`() {
        XmlTexts.language = "zh"
        assertEquals("设置", tx(R.string.settings))
        assertEquals("文件夹", FileKind.Folder.label)
        assertEquals("修改时间", SortKey.Time.label)
        assertEquals("低", RemoteQuality.Low.label)
        assertEquals("找不到主机 a.example", tx(com.ywr.waypoint.core.ssh.R.string.ssh_host_not_found, "a.example").substringBefore("，"))

        XmlTexts.language = "en"
        assertEquals("Settings", tx(R.string.settings))
        assertEquals("枚举只初始化一次，标签必须现取", "Folder", FileKind.Folder.label)
        assertEquals("Modified", SortKey.Time.label)
        assertEquals("Low", RemoteQuality.Low.label)
        assertTrue(tx(com.ywr.waypoint.core.ssh.R.string.ssh_host_not_found, "a.example").startsWith("Host a.example not found"))

        XmlTexts.language = "zh"
        assertEquals("切回来也一样", "文件夹", FileKind.Folder.label)
    }

    @Test fun `日期按语言换写法`() {
        val utc = { Calendar.getInstance(TimeZone.getTimeZone("UTC")) }
        val t = 1_772_701_620_000L
        val now = 1_780_000_000_000L
        XmlTexts.language = "zh"
        assertEquals("03-05 09:07", Formats.shortTime(t, now, utc(), Locale.SIMPLIFIED_CHINESE))
        XmlTexts.language = "en"
        assertEquals("Mar 5 09:07", Formats.shortTime(t, now, utc(), Locale.ENGLISH))
    }

    @Test fun `每个模块的中英文资源一一对应，占位符一致`() {
        var total = 0
        for (dir in XmlTexts.modules.keys) {
            val en = XmlTexts.parse(File(dir, "src/main/res/values/strings.xml"))
            val zh = XmlTexts.parse(File(dir, "src/main/res/values-zh/strings.xml"))
            if (en.isEmpty() && zh.isEmpty()) continue
            assertEquals("${dir.name}：中英文的键不一致", en.keys.sorted(), zh.keys.sorted())
            for ((key, text) in en) {
                val a = PLACEHOLDER.findAll(text).map { it.value }.sorted().toList()
                val b = PLACEHOLDER.findAll(zh.getValue(key)).map { it.value }.sorted().toList()
                assertEquals("${dir.name}/$key 的占位符不一致", a, b)
                assertFalse("${dir.name}/$key 的英文里还有中文", CJK.containsMatchIn(text) && key !in SAME_IN_BOTH)
            }
            total += en.size
        }
        assertTrue("至少应有几百条文案，实际 $total", total > 600)
    }

    private companion object {
        val PLACEHOLDER = Regex("%(\\d+\\$)?[,.\\d]*[sdf]")
        val CJK = Regex("[\\u4e00-\\u9fff]")

        /** 两种语言里故意相同、且含中文的条目（语言名用它自己的文字写）。 */
        val SAME_IN_BOTH = setOf("language_zh")
    }
}
