package com.ywr.waypoint.testing

import com.ywr.waypoint.core.base.Texts
import org.w3c.dom.Element
import java.io.File
import java.lang.reflect.Modifier
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * JVM 单测用的 [Texts.Source]：没有 Android 资源系统，直接读各模块 `src/main/res` 下的 strings.xml。
 * 通过 `META-INF/services` 被 [Texts] 自动发现，测试代码不用做任何初始化。
 *
 * 资源 id → 名字靠反射各模块的 `R.string`（单测类路径上有），名字 → 文字靠解析 XML。
 * 默认读中文（`values-zh`，既有断言都是中文文案）；`-Dwaypoint.test.lang=en` 或 [language] 可切到英文。
 */
class XmlTexts : Texts.Source {
    override fun get(id: Int, args: Array<out Any?>): String {
        val entry = byId[id] ?: error("单测类路径上找不到资源 id 0x${id.toString(16)}（模块没被 XmlTexts 认出来？）")
        val raw = entry.text(language) ?: error("strings.xml 里没有 ${entry.name}")
        return if (args.isEmpty()) raw else String.format(if (language == "zh") Locale.SIMPLIFIED_CHINESE else Locale.ENGLISH, raw, *args)
    }

    class Entry(val name: String, private val zh: Map<String, String>, private val en: Map<String, String>) {
        fun text(lang: String): String? = if (lang == "zh") zh[name] ?: en[name] else en[name]
    }

    companion object {
        @Volatile
        var language: String = System.getProperty("waypoint.test.lang") ?: "zh"

        /** 仓库根目录：从工作目录（Gradle 跑单测时是模块目录）往上找 settings.gradle.kts。 */
        val root: File by lazy {
            generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
        }

        /** 模块目录 → 命名空间，例如 `core/ssh` → `com.ywr.waypoint.core.ssh`，`app` → `com.ywr.waypoint`。 */
        val modules: Map<File, String> by lazy {
            val dirs = listOf(File(root, "app")) +
                listOf("core", "feature").flatMap { File(root, it).listFiles()?.filter(File::isDirectory).orEmpty() }
            dirs.associateWith { d ->
                if (d.name == "app") "com.ywr.waypoint" else "com.ywr.waypoint.${d.parentFile.name}.${d.name}"
            }
        }

        private val byId: Map<Int, Entry> by lazy {
            val out = HashMap<Int, Entry>()
            for ((dir, ns) in modules) {
                val r = runCatching { Class.forName("$ns.R\$string") }.getOrNull() ?: continue
                val zh = parse(File(dir, "src/main/res/values-zh/strings.xml"))
                val en = parse(File(dir, "src/main/res/values/strings.xml"))
                for (f in r.declaredFields) {
                    if (!Modifier.isStatic(f.modifiers) || f.type != Int::class.javaPrimitiveType) continue
                    if (f.name !in en && f.name !in zh) continue
                    val id = f.getInt(null)
                    val old = out.put(id, Entry(f.name, zh, en))
                    check(old == null || old.name == f.name) { "资源 id 冲突：${old?.name} / ${f.name}" }
                }
            }
            out
        }

        /** 解析一个 strings.xml（只认 `<string>`），并按 Android 的规则去转义。 */
        fun parse(file: File): Map<String, String> {
            if (!file.isFile) return emptyMap()
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val nodes = doc.getElementsByTagName("string")
            val out = LinkedHashMap<String, String>()
            for (i in 0 until nodes.length) {
                val e = nodes.item(i) as Element
                out[e.getAttribute("name")] = unescape(e.textContent)
            }
            return out
        }

        fun unescape(s: String): String {
            var t = s.trim()
            if (t.length >= 2 && t.startsWith('"') && t.endsWith('"')) t = t.substring(1, t.length - 1)
            val sb = StringBuilder(t.length)
            var i = 0
            while (i < t.length) {
                val c = t[i]
                if (c == '\\' && i + 1 < t.length) {
                    when (val n = t[i + 1]) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'u' -> {
                            sb.append(t.substring(i + 2, i + 6).toInt(16).toChar())
                            i += 4
                        }
                        else -> sb.append(n)
                    }
                    i += 2
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }
    }
}
