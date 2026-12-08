package com.ywr.waypoint.core.files

import com.ywr.waypoint.core.base.Texts
import com.ywr.waypoint.core.base.tx
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Locale

/**
 * 列表与属性页用的格式化（便于单测）。M4 起按 locale：
 * - 数字的小数点 / 千分位跟随当前语言（[Texts.locale]：应用内选的语言，或系统语言）
 * - 日期的写法来自 strings.xml 里的 pattern（中文 `12-08 07:15`，英文 `Dec 8 07:15`），月份名由 locale 给
 * - 时间一律按设备当前时区显示；属性页另外用 [zoneOffset] 标出是哪个时区
 */
object Formats {
    private val UNITS = arrayOf("B", "KB", "MB", "GB", "TB")

    private fun formatLocale(): Locale = Texts.locale

    private class CachedFormatter(val pattern: String, val locale: Locale, val formatter: DateTimeFormatter)

    /** 列表每一行都要格式化一次时间：格式器按 (pattern, locale) 缓存，不逐行新建。 */
    @Volatile private var cache: Array<CachedFormatter?> = arrayOfNulls(3)

    private fun formatter(slot: Int, pattern: String, locale: Locale): DateTimeFormatter {
        cache[slot]?.let { if (it.pattern == pattern && it.locale == locale) return it.formatter }
        val f = runCatching { DateTimeFormatter.ofPattern(pattern, locale) }.getOrElse { DateTimeFormatter.ISO_LOCAL_DATE_TIME }
        cache = cache.copyOf().also { it[slot] = CachedFormatter(pattern, locale, f) }
        return f
    }

    private fun format(slot: Int, patternRes: Int, millis: Long, zone: ZoneId, locale: Locale): String =
        formatter(slot, tx(patternRes), locale).format(Instant.ofEpochMilli(millis).atZone(zone))

    /** `0 B`、`999 B`、`1.0 KB`、`12 MB`、`1.50 GB`：三位有效数字左右，1024 进制。未知（负数）返回 `—`。 */
    fun size(bytes: Long, locale: Locale = formatLocale()): String {
        if (bytes < 0) return "—"
        if (bytes < 1024) return "$bytes B"
        var v = bytes.toDouble()
        var u = 0
        while (v >= 1024 && u < UNITS.size - 1) {
            v /= 1024
            u++
        }
        val text = when {
            v >= 100 -> String.format(locale, "%.0f", v)
            v >= 10 -> String.format(locale, "%.1f", v)
            else -> String.format(locale, "%.2f", v)
        }
        return "$text ${UNITS[u]}"
    }

    /** `rwxr-xr-x` 形式（含 setuid/setgid/sticky）；未知返回空串。 */
    fun mode(mode: Int): String {
        if (mode < 0) return ""
        val c = CharArray(9)
        val bits = "rwxrwxrwx"
        for (i in 0 until 9) c[i] = if (mode and (1 shl (8 - i)) != 0) bits[i] else '-'
        if (mode and 0x800 != 0) c[2] = if (c[2] == 'x') 's' else 'S'
        if (mode and 0x400 != 0) c[5] = if (c[5] == 'x') 's' else 'S'
        if (mode and 0x200 != 0) c[8] = if (c[8] == 'x') 't' else 'T'
        return String(c)
    }

    fun modeOctal(mode: Int): String = if (mode < 0) "" else String.format(Locale.ROOT, "%04o", mode and 0xFFF)

    /**
     * 列表里的短时间：今年内「月-日 时:分」，往年「年-月-日」，具体写法按语言。未知（0）返回空串。
     * [nowMillis] 可注入，便于测试；时区取自 [calendar]（默认是设备当前时区）。
     */
    fun shortTime(
        millis: Long,
        nowMillis: Long = System.currentTimeMillis(),
        calendar: Calendar = Calendar.getInstance(),
        locale: Locale = formatLocale(),
    ): String {
        if (millis <= 0) return ""
        calendar.timeInMillis = nowMillis
        val thisYear = calendar.get(Calendar.YEAR)
        calendar.timeInMillis = millis
        val zone = calendar.timeZone.toZoneId()
        return if (calendar.get(Calendar.YEAR) == thisYear) {
            format(0, R.string.files_fmt_time_this_year, millis, zone, locale)
        } else {
            format(1, R.string.files_fmt_time_other_year, millis, zone, locale)
        }
    }

    fun fullTime(millis: Long, calendar: Calendar = Calendar.getInstance(), locale: Locale = formatLocale()): String {
        if (millis <= 0) return "—"
        return format(2, R.string.files_fmt_time_full, millis, calendar.timeZone.toZoneId(), locale)
    }

    /** 设备当前时区相对 UTC 的偏移，例如 `UTC+08:00`；属性页跟在完整时间后面，免得跨时区看文件时误会。 */
    fun zoneOffset(millis: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
        val offset = zone.rules.getOffset(Instant.ofEpochMilli(millis))
        return "UTC" + if (offset.totalSeconds == 0) "" else offset.id
    }

    /** `1:02:03` / `2:03`。 */
    fun duration(millis: Long): String {
        val total = (millis.coerceAtLeast(0) + 500) / 1000
        val h = total / 3600
        val m = total % 3600 / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
    }
}
