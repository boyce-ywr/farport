package com.ywr.farport.feature.files.preview

import android.content.Context
import android.content.SharedPreferences

/**
 * 预览器的个人偏好（SharedPreferences「preview」）：PDF 的阅读位置、HTML 的脚本 / PC 模式开关。
 * 都不是秘密；阅读位置只记「后端 id + 路径」的摘要和页码，不记文件内容。
 */
internal class PreviewPrefs(context: Context) {
    private val p: SharedPreferences = context.applicationContext.getSharedPreferences("preview", Context.MODE_PRIVATE)

    /** 上次读到的页（0 起）；没记过返回 -1。 */
    fun lastPage(docKey: String): Int = ReadingPositions.decode(p.getString(docKey, null))?.first ?: -1

    fun saveLastPage(docKey: String, page: Int) {
        val now = System.currentTimeMillis()
        val e = p.edit().putString(docKey, ReadingPositions.encode(page, now))
        val positions = p.all.filterKeys { it.startsWith(ReadingPositions.PREFIX) }.mapValues { it.value?.toString() }
        ReadingPositions.evict(positions + (docKey to ReadingPositions.encode(page, now))).forEach { e.remove(it) }
        e.apply()
    }

    var htmlScripts: Boolean
        get() = p.getBoolean("html_scripts", false)
        set(v) = p.edit().putBoolean("html_scripts", v).apply()

    var htmlDesktop: Boolean
        get() = p.getBoolean("html_desktop", false)
        set(v) = p.edit().putBoolean("html_desktop", v).apply()

    var htmlKeepScroll: Boolean
        get() = p.getBoolean("html_keep_scroll", true)
        set(v) = p.edit().putBoolean("html_keep_scroll", v).apply()

    var galleryStrip: Boolean
        get() = p.getBoolean("gallery_strip", true)
        set(v) = p.edit().putBoolean("gallery_strip", v).apply()
}

/** 阅读位置的键与存储格式（纯逻辑，可单测）。 */
internal object ReadingPositions {
    const val PREFIX = "pdf_pos:"
    const val MAX_ENTRIES = 200

    /** 同一个后端上的同一个路径算同一份文档；路径做摘要，不把完整路径写进偏好文件。 */
    fun key(backendId: String, path: String): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        val d = md.digest("$backendId\u0000$path".toByteArray(Charsets.UTF_8))
        return PREFIX + d.take(12).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun encode(page: Int, atMillis: Long): String = "$page,$atMillis"

    fun decode(v: String?): Pair<Int, Long>? {
        if (v == null) return null
        val parts = v.split(',')
        val page = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val at = parts.getOrNull(1)?.toLongOrNull() ?: 0L
        return if (page >= 0) page to at else null
    }

    /** 超过 [max] 条时，按最近使用时间淘汰最旧的；返回要删掉的键。 */
    fun evict(entries: Map<String, String?>, max: Int = MAX_ENTRIES): List<String> {
        if (entries.size <= max) return emptyList()
        return entries.entries
            .sortedBy { decode(it.value)?.second ?: Long.MIN_VALUE }
            .take(entries.size - max)
            .map { it.key }
    }

    /** 记下来的页在本次打开的文档里不一定还存在（文件被改短了）。 */
    fun restore(saved: Int, pageCount: Int): Int = if (saved in 0 until pageCount) saved else 0
}
