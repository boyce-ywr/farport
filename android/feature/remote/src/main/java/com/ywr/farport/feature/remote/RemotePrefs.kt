package com.ywr.farport.feature.remote

import android.content.Context

/** 远控的个人偏好（全局，不分主机；按键映射按主机存）。SharedPreferences「remote」。 */
class RemotePrefs(context: Context) {
    private val p = context.getSharedPreferences("remote", Context.MODE_PRIVATE)

    var pointerMode: PointerMode
        get() = runCatching { PointerMode.valueOf(p.getString("pointer_mode", null) ?: "") }.getOrDefault(PointerMode.Trackpad)
        set(v) = p.edit().putString("pointer_mode", v.name).apply()

    var statsOverlay: Boolean
        get() = p.getBoolean("stats_overlay", false)
        set(v) = p.edit().putBoolean("stats_overlay", v).apply()

    /** 双指滚动倍率（[ScrollSpeed]），默认 1×。 */
    var scrollSpeed: Float
        get() = ScrollSpeed.clamp(p.getFloat("scroll_speed", ScrollSpeed.DEFAULT))
        set(v) = p.edit().putFloat("scroll_speed", ScrollSpeed.clamp(v)).apply()

    /**
     * 预测滚动（跟手）：双指滑动先平移本地画面（仅 macOS、非适应模式），默认关。见 [PredictiveScroll]。
     * 换了键名（v1.5.0 是默认开的 `predictive_scroll`）：那时在开关上点过的人也回到默认关，延迟特别高的链路自己再开。
     */
    var predictiveScroll: Boolean
        get() = p.getBoolean("predictive_scroll_v2", PredictiveScroll.DEFAULT_ENABLED)
        set(v) = p.edit().putBoolean("predictive_scroll_v2", v).apply()

    /** 预测平移伸出屏外位图之后允许用上一帧填空出来的条带（会看到重复内容），默认关；只有开了 [predictiveScroll] 才有意义。 */
    var predictiveStaleFill: Boolean
        get() = p.getBoolean("predictive_stale_fill", PredictiveScroll.DEFAULT_STALE_FILL)
        set(v) = p.edit().putBoolean("predictive_stale_fill", v).apply()

    var autoQuality: Boolean
        get() = p.getBoolean("auto_quality", true)
        set(v) = p.edit().putBoolean("auto_quality", v).apply()

    /** 30 或 60。 */
    var frameRateCap: Int
        get() = p.getInt("fps_cap", 60)
        set(v) = p.edit().putInt("fps_cap", v).apply()

    /** 进入会话时锁定横屏（沉浸式）。 */
    var landscape: Boolean
        get() = p.getBoolean("landscape", true)
        set(v) = p.edit().putBoolean("landscape", v).apply()

    /** 悬浮球最后的位置（占屏幕宽高的比例）。 */
    var ballX: Float
        get() = p.getFloat("ball_x", 0.96f)
        set(v) = p.edit().putFloat("ball_x", v).apply()
    var ballY: Float
        get() = p.getFloat("ball_y", 0.35f)
        set(v) = p.edit().putFloat("ball_y", v).apply()

    /** 这台主机的按键映射（[KeyProfileCodec] 文本）；null = 没有。 */
    fun keyProfile(hostId: String?): KeyProfile? {
        val text = p.getString("keymap:${hostId ?: "_"}", null) ?: return null
        return runCatching { KeyProfileCodec.decode(text) }.getOrNull()
    }

    fun setKeyProfile(hostId: String?, profile: KeyProfile?) {
        val k = "keymap:${hostId ?: "_"}"
        if (profile == null) p.edit().remove(k).apply() else p.edit().putString(k, KeyProfileCodec.encode(profile)).apply()
    }

    /** 按键映射叠层是否显示。 */
    fun keyProfileVisible(hostId: String?): Boolean = p.getBoolean("keymap_on:${hostId ?: "_"}", false)
    fun setKeyProfileVisible(hostId: String?, on: Boolean) = p.edit().putBoolean("keymap_on:${hostId ?: "_"}", on).apply()
}
