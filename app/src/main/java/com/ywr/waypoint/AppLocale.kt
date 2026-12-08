package com.ywr.waypoint

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import com.ywr.waypoint.core.base.Texts
import com.ywr.waypoint.data.Settings
import java.util.Locale

/**
 * 应用内语言（M4）：设置里选「跟随系统 / 中文 / English」。
 *
 * 做法是自己包一层只覆盖语言的 Configuration（Activity、Service 的 attachBaseContext 里各包一次），
 * 切换时 Activity `recreate()`。不依赖 AppCompat，也不分 Android 版本走两条路。
 * 没有 Context 的协议层通过 [Texts] 取字符串，[apply] 负责把它指到当前语言的资源上。
 */
object AppLocale {
    /** 设置值 → 要强制的语言；跟随系统返回 null。 */
    fun localeFor(setting: String): Locale? = when (setting) {
        "zh" -> Locale.SIMPLIFIED_CHINESE
        "en" -> Locale.ENGLISH
        else -> null
    }

    /** 系统当前的首选语言（不受应用内覆盖影响）。 */
    fun systemLocale(): Locale = Resources.getSystem().configuration.locales[0]

    /** 实际生效的语言。 */
    fun effective(setting: String): Locale = localeFor(setting) ?: systemLocale()

    /**
     * 按设置包一层 Context。覆盖用的 Configuration 只填语言这一项：
     * 横竖屏、深浅色这些仍然跟着系统变（整份拷贝会把它们一起冻住）。
     */
    fun wrap(base: Context, setting: String): Context {
        val locale = localeFor(setting) ?: return base
        val override = Configuration().apply { setLocale(locale) }
        return base.createConfigurationContext(override)
    }

    fun wrap(base: Context): Context = wrap(base, savedLanguage(base))

    /** attachBaseContext 时 Application 还没建好，直接读一下设置文件。 */
    fun savedLanguage(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all["language"]?.toString()
            ?.takeIf { it in Settings.LANGUAGES } ?: Settings.LANGUAGE_SYSTEM

    /**
     * 让进程级的东西跟上当前语言：[Texts]（协议层的文案，以及数字、日期格式用的 [Texts.locale]）。
     * 启动时、切换语言后、系统配置变化后（系统会把默认 Locale 改回去）都要调。
     */
    fun apply(app: Context, setting: String) {
        Texts.localeOverride = localeFor(setting)
        Texts.source = Texts.fromResources(wrap(app, setting).resources)
        // 第三方 / 平台代码里按默认 Locale 格式化的地方也尽量跟上；系统在配置变化时会把它改回去，
        // 所以我们自己的格式化一律走 Texts.locale，不依赖这一行
        Locale.setDefault(effective(setting))
    }

    const val PREFS = "settings"
}
