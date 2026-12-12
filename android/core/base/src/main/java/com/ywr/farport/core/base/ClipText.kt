package com.ywr.farport.core.base

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import java.io.File
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * 「一键复制」的文字进剪贴板之前的处理：报错全文、最近日志这类**由应用拼出来**的长文本都走这里。
 * 用户自己长按拖选的文字不经过它（选了什么就复制什么）。
 *
 * 两件事：
 * - [redact]：日志和报错里按约定不该有密码 / 私钥，但服务器回的报错、异常文本是别人写的，兜一层底再给出去
 * - [clamp]：剪贴板走 Binder（一次事务约 1 MB），超了 `setPrimaryClip` 会直接抛异常；
 *   而且一段贴不进聊天框 / 工单的文字也没有用
 */
object ClipText {
    /** 任何一次复制的硬上限（UTF-16 下约 400 KB，离 Binder 的 1 MB 还有一半余量）。 */
    const val MAX_CHARS = 200_000

    /** 「复制最近日志」的上限：GitHub 的 issue / 评论正文最多 65,536 个字符，留出写说明的余量。 */
    const val LOG_CHARS = 60_000

    /** 截断时留哪一头：报错留开头（原因在前面），日志留结尾（最近的在后面）。 */
    enum class Keep { Head, Tail }

    /**
     * 环境信息（版本、系统、机型…）：App 启动时注入，[errorReport] 和日志复制会带上。
     * 模块里没有 BuildConfig / Context 也能用；没注入时为空。
     */
    @Volatile
    var environment: () -> String = { "" }

    /**
     * 超过 [max] 个字符就截断，并留一行说明省掉了多少。
     * [Keep.Tail] 从完整的一行开始（不留半行）；两头都不会把一个代理对（emoji 等）切成两半。
     */
    fun clamp(text: String, max: Int = MAX_CHARS, keep: Keep = Keep.Head): String {
        require(max >= 2 * MARKER_ROOM) { "max too small: $max" }
        if (text.length <= max) return text
        // 说明那一行也算在 max 里：结果一定不超过 max
        val room = max - MARKER_ROOM
        return when (keep) {
            Keep.Head -> {
                var end = room
                if (Character.isHighSurrogate(text[end - 1])) end--
                text.substring(0, end).trimEnd() + "\n…[truncated: ${text.length - end} more chars omitted]"
            }
            Keep.Tail -> {
                var start = text.length - room
                // 从下一个行首开始；后面没有换行（一整行）时就按字符切
                val nl = text.indexOf('\n', start)
                if (nl in start until text.length - 1) start = nl + 1 else if (Character.isLowSurrogate(text[start])) start++
                "…[truncated: $start earlier chars omitted]\n" + text.substring(start)
            }
        }
    }

    /**
     * 把看起来是秘密的东西盖掉：
     * - PEM 私钥块（`-----BEGIN … PRIVATE KEY-----` 到 END；没有 END 就盖到结尾）
     * - `password=…` / `passphrase: …` / `token=…` / `Authorization: Bearer …` 这类键值的值
     * - 网址里的口令（`scheme://user:口令@host` → `scheme://user:***@host`）
     *
     * 用户名、主机地址、端口、指纹、公钥都不是秘密，原样保留。对已经处理过的文字再调一次结果不变。
     */
    fun redact(text: String): String {
        if (text.isEmpty()) return text
        var s = PEM_BLOCK.replace(text) { m -> "-----BEGIN ${m.groupValues[1]}PRIVATE KEY-----\n$MASK\n-----END ${m.groupValues[1]}PRIVATE KEY-----" }
        s = URL_PASSWORD.replace(s) { m -> "://" + m.groupValues[1] + ":" + MASK + "@" }
        s = KEY_VALUE.replace(s) { m -> m.groupValues[1] + m.groupValues[2] + MASK }
        return s
    }

    /**
     * 「复制报错」的全文：标题、原因、是哪条连接 / 哪个位置，后面跟环境信息和时间——贴给别人就能看懂。
     * 已经 [redact] + [clamp]。
     */
    fun errorReport(title: String, detail: String?, where: String? = null, now: ZonedDateTime = ZonedDateTime.now()): String {
        val text = buildString {
            append(title.trim())
            if (!detail.isNullOrBlank() && detail.trim() != title.trim()) append('\n').append(detail.trim())
            append('\n')
            if (!where.isNullOrBlank()) append('\n').append(where.trim())
            val env = environment().trim()
            if (env.isNotEmpty()) append('\n').append(env)
            append('\n').append("time: ").append(DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(now.withNano(0)))
        }
        return clamp(redact(text))
    }

    /**
     * 「复制最近日志」的全文：环境信息 + 最新一份崩溃报告（有的话）+ 日志的最后一段，总长不超过 [max]。
     * [logs] 新的在前（[RollingFileLog.files] 的顺序）；[crash] 是最新的那份崩溃报告。阻塞读文件，放 IO 线程。
     */
    fun recentLogs(info: String, logs: List<File>, crash: File? = null, max: Int = LOG_CHARS): String {
        val head = buildString {
            append(redact(info.trimEnd())).append('\n')
            if (crash != null && crash.isFile) {
                append("\n--- ").append(crash.name).append(" ---\n")
                append(clamp(redact(runCatching { crash.readText() }.getOrDefault("").trimEnd()), max / 4)).append('\n')
            }
            append("\n--- log ---\n")
        }
        // 从最新的文件往回读，够数就停；拼回时间顺序再留结尾
        val budget = (max - head.length).coerceAtLeast(2 * MARKER_ROOM)
        val parts = ArrayList<String>()
        var have = 0
        for (f in logs) {
            if (have >= budget) break
            val t = runCatching { f.readText() }.getOrDefault("")
            parts.add(t)
            have += t.length
        }
        val body = redact(parts.asReversed().joinToString("")).trimEnd()
        return head + clamp(body, budget, Keep.Tail) + "\n"
    }

    /** 截断说明那一行最多占多少字符（数字再大也够）。 */
    private const val MARKER_ROOM = 64
    private const val MASK = "***"
    private val PEM_BLOCK = Regex("-----BEGIN ([A-Z0-9 ]*)PRIVATE KEY-----[\\s\\S]*?(?:-----END [A-Z0-9 ]*PRIVATE KEY-----|\\z)")
    // 这两条都以字面量开头（`://`、关键字），长文本上是线性的；前面再加「任意前缀」会退化成平方级
    private val URL_PASSWORD = Regex("://([^\\s/:@]+):[^\\s/@]+@")
    private val KEY_VALUE = Regex(
        "(?i)(password|passwd|passphrase|pwd|secret|token|api[_-]?key|authorization)([ \\t]*[=:][ \\t]*)" +
            "(?!\\*\\*\\*)(?:(?:Bearer|Basic)[ \\t]+)?[^\\s,;&]+",
    )
}

/**
 * 把 [text] 放进系统剪贴板，返回是否成功。Android 13 起系统自己会弹剪贴板预览；
 * 更早的版本没有任何反馈，这里补一句 [copied]（为 null 就不提示）。失败不抛异常。
 */
fun Context.copyText(label: String, text: String, copied: String? = null): Boolean {
    val ok = runCatching {
        val cm = getSystemService(ClipboardManager::class.java) ?: return@runCatching false
        cm.setPrimaryClip(ClipData.newPlainText(label, ClipText.clamp(text)))
        true
    }.getOrDefault(false)
    if (ok && copied != null && Build.VERSION.SDK_INT < 33) Toast.makeText(this, copied, Toast.LENGTH_SHORT).show()
    return ok
}
