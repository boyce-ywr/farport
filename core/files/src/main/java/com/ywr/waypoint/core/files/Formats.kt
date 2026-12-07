package com.ywr.waypoint.core.files

import java.util.Calendar
import java.util.Locale

/** 列表与属性页用的格式化（纯函数，便于单测）。 */
object Formats {
    private val UNITS = arrayOf("B", "KB", "MB", "GB", "TB")

    /** `0 B`、`999 B`、`1.0 KB`、`12 MB`、`1.50 GB`：三位有效数字左右，1024 进制。未知（负数）返回 `—`。 */
    fun size(bytes: Long): String {
        if (bytes < 0) return "—"
        if (bytes < 1024) return "$bytes B"
        var v = bytes.toDouble()
        var u = 0
        while (v >= 1024 && u < UNITS.size - 1) {
            v /= 1024
            u++
        }
        val text = when {
            v >= 100 -> String.format(Locale.ROOT, "%.0f", v)
            v >= 10 -> String.format(Locale.ROOT, "%.1f", v)
            else -> String.format(Locale.ROOT, "%.2f", v)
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
     * 列表里的短时间：今年内 `MM-dd HH:mm`，往年 `yyyy-MM-dd`。未知（0）返回空串。
     * [nowMillis] 可注入，便于测试。
     */
    fun shortTime(millis: Long, nowMillis: Long = System.currentTimeMillis(), calendar: Calendar = Calendar.getInstance()): String {
        if (millis <= 0) return ""
        calendar.timeInMillis = nowMillis
        val thisYear = calendar.get(Calendar.YEAR)
        calendar.timeInMillis = millis
        val y = calendar.get(Calendar.YEAR)
        val mo = calendar.get(Calendar.MONTH) + 1
        val d = calendar.get(Calendar.DAY_OF_MONTH)
        return if (y == thisYear) {
            String.format(Locale.ROOT, "%02d-%02d %02d:%02d", mo, d, calendar.get(Calendar.HOUR_OF_DAY), calendar.get(Calendar.MINUTE))
        } else {
            String.format(Locale.ROOT, "%04d-%02d-%02d", y, mo, d)
        }
    }

    fun fullTime(millis: Long, calendar: Calendar = Calendar.getInstance()): String {
        if (millis <= 0) return "—"
        calendar.timeInMillis = millis
        return String.format(
            Locale.ROOT, "%04d-%02d-%02d %02d:%02d:%02d",
            calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1, calendar.get(Calendar.DAY_OF_MONTH),
            calendar.get(Calendar.HOUR_OF_DAY), calendar.get(Calendar.MINUTE), calendar.get(Calendar.SECOND),
        )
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
