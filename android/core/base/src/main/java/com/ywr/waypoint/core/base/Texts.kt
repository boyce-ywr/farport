package com.ywr.waypoint.core.base

import android.content.res.Resources
import java.util.Locale
import java.util.ServiceLoader

/**
 * 界面文字的统一出口。所有模块（含没有 Context 的协议层）都通过 [tx] 按资源 id 取字符串，
 * 文字本身只存在于各模块的 `res/values/strings.xml` 里（默认英文，`values-zh` 中文）。
 *
 * - App 启动时（`Application.attachBaseContext`）注入 [source]；应用内切换语言时换成新语言的 [Resources]
 * - JVM 单测里没有 Android 资源：[source] 没设置时用 [ServiceLoader] 找一个实现
 *   （`testing/` 目录下的 XmlTexts，直接读各模块的 strings.xml），所以断言里的中文文案不用改
 */
object Texts {
    fun interface Source {
        fun get(id: Int, args: Array<out Any?>): String
    }

    @Volatile
    var source: Source? = null

    /**
     * 应用内选定的语言（跟随系统时为 null）。数字、日期的格式化用 [locale]，不要直接用 `Locale.getDefault()`：
     * 系统每次配置变化都会把进程的默认 Locale 改回系统语言，应用内切到别的语言时两者并不一致。
     */
    @Volatile
    var localeOverride: Locale? = null

    val locale: Locale get() = localeOverride ?: Locale.getDefault(Locale.Category.FORMAT)

    fun get(id: Int, vararg args: Any?): String {
        val s = source ?: discover().also { source = it }
        return s.get(id, args)
    }

    private fun discover(): Source =
        ServiceLoader.load(Source::class.java, Source::class.java.classLoader).firstOrNull()
            ?: error("Texts.source is not set (the app must inject it in attachBaseContext)")

    /** Android 实现：从 [resources] 取；格式化用 [resources] 当前的 locale。 */
    fun fromResources(resources: Resources): Source = Source { id, args ->
        if (args.isEmpty()) resources.getString(id) else resources.getString(id, *args)
    }
}

/** 取一条界面文字；[args] 对应 strings.xml 里的 `%1$s`、`%2$d`…。任何线程都能调。 */
fun tx(id: Int, vararg args: Any?): String = Texts.get(id, *args)

/** 按应用当前语言格式化数字（千分位、小数点）：`fmt("%,d", n)`。界面上的数字都走它，不用裸的 `String.format`。 */
fun fmt(pattern: String, vararg args: Any?): String = String.format(Texts.locale, pattern, *args)
