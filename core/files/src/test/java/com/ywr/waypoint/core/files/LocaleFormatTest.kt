package com.ywr.waypoint.core.files

import com.ywr.waypoint.testing.XmlTexts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** 日期 / 大小 / 时区按 locale（M4）。 */
class LocaleFormatTest {
    @After fun tearDown() {
        XmlTexts.language = "zh"
    }

    private fun cal(zone: String) = Calendar.getInstance(TimeZone.getTimeZone(zone))

    // 2026-03-05 09:07:00 UTC
    private val t = 1_772_701_620_000L
    private val now = 1_780_000_000_000L          // 2026-05
    private val older = 1_733_011_140_000L        // 2024-11-30 23:59:00 UTC

    @Test fun `中文：数字式日期`() {
        XmlTexts.language = "zh"
        assertEquals("03-05 09:07", Formats.shortTime(t, now, cal("UTC"), Locale.SIMPLIFIED_CHINESE))
        assertEquals("2024-11-30", Formats.shortTime(older, now, cal("UTC"), Locale.SIMPLIFIED_CHINESE))
        assertEquals("2024-11-30 23:59:00", Formats.fullTime(older, cal("UTC"), Locale.SIMPLIFIED_CHINESE))
    }

    @Test fun `英文：月份名在前`() {
        XmlTexts.language = "en"
        assertEquals("Mar 5 09:07", Formats.shortTime(t, now, cal("UTC"), Locale.ENGLISH))
        assertEquals("Nov 30, 2024", Formats.shortTime(older, now, cal("UTC"), Locale.ENGLISH))
        assertEquals("Nov 30, 2024 23:59:00", Formats.fullTime(older, cal("UTC"), Locale.ENGLISH))
    }

    @Test fun `同一个时刻按设备时区显示，跨日也算对`() {
        XmlTexts.language = "zh"
        assertEquals("03-05 17:07", Formats.shortTime(t, now, cal("Asia/Shanghai"), Locale.SIMPLIFIED_CHINESE))
        assertEquals("03-05 01:07", Formats.shortTime(t, now, cal("America/Los_Angeles"), Locale.SIMPLIFIED_CHINESE))
        // UTC 的 2024-11-30 23:59 在上海已经是 12 月 1 日
        assertEquals("2024-12-01", Formats.shortTime(older, now, cal("Asia/Shanghai"), Locale.SIMPLIFIED_CHINESE))
        // 「今年」也按设备时区算：UTC 2025-12-31 20:00 在上海是 2026-01-01 04:00
        val newYearEve = 1_767_211_200_000L
        assertEquals("01-01 04:00", Formats.shortTime(newYearEve, now, cal("Asia/Shanghai"), Locale.SIMPLIFIED_CHINESE))
        assertEquals("2025-12-31", Formats.shortTime(newYearEve, now, cal("UTC"), Locale.SIMPLIFIED_CHINESE))
    }

    @Test fun `时区偏移标注`() {
        assertEquals("UTC+08:00", Formats.zoneOffset(t, ZoneId.of("Asia/Shanghai")))
        assertEquals("UTC", Formats.zoneOffset(t, ZoneId.of("UTC")))
        assertEquals("UTC+05:30", Formats.zoneOffset(t, ZoneId.of("Asia/Kolkata")))
        // 夏令时：同一个时区冬夏偏移不同
        assertEquals("UTC-08:00", Formats.zoneOffset(t, ZoneId.of("America/Los_Angeles")))
        assertEquals("UTC-07:00", Formats.zoneOffset(1_785_000_000_000L, ZoneId.of("America/Los_Angeles")))
    }

    @Test fun `大小的小数点跟随 locale`() {
        assertEquals("1.50 KB", Formats.size(1536, Locale.ENGLISH))
        assertEquals("1.50 KB", Formats.size(1536, Locale.SIMPLIFIED_CHINESE))
        assertEquals("1,50 KB", Formats.size(1536, Locale.GERMANY))
        assertEquals("10,0 MB", Formats.size(10L * 1024 * 1024, Locale.FRANCE))
        assertEquals("512 GB", Formats.size(512L * 1024 * 1024 * 1024, Locale.GERMANY))
    }
}
