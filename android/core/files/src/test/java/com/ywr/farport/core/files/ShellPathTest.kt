package com.ywr.farport.core.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 「复制路径 / 复制为 cd 命令」：样本表逐条断言字符串，再把每条结果真的交给 shell 去 `cd`——
 * 字符串长得对不算数，能切进目标目录才算。
 */
class ShellPathTest {
    @get:Rule val tmp = TemporaryFolder()

    /** [path] 复制出来应该是 [copied]，复制为 cd 命令应该是 [cd]。 */
    private class Sample(val path: String, val copied: String, val cd: String)

    private val long = "/srv/" + (1..12).joinToString("/") { "release-2026-12-$it-build-artifacts" }

    private val samples = listOf(
        // 普通路径：不加引号
        Sample("/srv/app", "/srv/app", "cd /srv/app"),
        Sample(long, long, "cd $long"),
        Sample("/home/ywr/.config/nvim", "/home/ywr/.config/nvim", "cd /home/ywr/.config/nvim"),
        Sample("/srv/a-b_c.d+e@f%g:h=i,j~k", "/srv/a-b_c.d+e@f%g:h=i,j~k", "cd /srv/a-b_c.d+e@f%g:h=i,j~k"),
        Sample("/srv/报告", "/srv/报告", "cd /srv/报告"),
        Sample("/C:/Users/ywr", "/C:/Users/ywr", "cd /C:/Users/ywr"),
        // 根目录保持 /
        Sample("/", "/", "cd /"),
        // 尾斜杠去掉
        Sample("/srv/app/", "/srv/app", "cd /srv/app"),
        Sample("/srv/app///", "/srv/app", "cd /srv/app"),
        Sample("/srv/My Projects/", "/srv/My Projects", "cd '/srv/My Projects'"),
        Sample("//", "/", "cd /"),
        // 需要时单引号包裹
        Sample("/srv/My Projects", "/srv/My Projects", "cd '/srv/My Projects'"),
        Sample("/srv/it's", "/srv/it's", "cd '/srv/it'\\''s'"),
        Sample("/srv/'quoted'", "/srv/'quoted'", "cd '/srv/'\\''quoted'\\'''"),
        Sample("/srv/\$DATA", "/srv/\$DATA", "cd '/srv/\$DATA'"),
        Sample("/srv/报告 2026", "/srv/报告 2026", "cd '/srv/报告 2026'"),
        Sample("/srv/wow!", "/srv/wow!", "cd '/srv/wow!'"),
        Sample("/srv/!important", "/srv/!important", "cd '/srv/!important'"),
        Sample("/srv/app (copy)", "/srv/app (copy)", "cd '/srv/app (copy)'"),
        Sample("/srv/(v2)", "/srv/(v2)", "cd '/srv/(v2)'"),
        Sample("/srv/a*b?c", "/srv/a*b?c", "cd '/srv/a*b?c'"),
        Sample("/srv/a&b;c", "/srv/a&b;c", "cd '/srv/a&b;c'"),
        Sample("/srv/say \"hi\"", "/srv/say \"hi\"", "cd '/srv/say \"hi\"'"),
        Sample("/srv/back\\slash", "/srv/back\\slash", "cd '/srv/back\\slash'"),
        Sample("/srv/`whoami`", "/srv/`whoami`", "cd '/srv/`whoami`'"),
        Sample("/srv/\$(id)", "/srv/\$(id)", "cd '/srv/\$(id)'"),
        Sample("/srv/a|b<c>d", "/srv/a|b<c>d", "cd '/srv/a|b<c>d'"),
        Sample("/srv/#hash", "/srv/#hash", "cd '/srv/#hash'"),
        Sample("/srv/{a,b}", "/srv/{a,b}", "cd '/srv/{a,b}'"),
        Sample("/srv/[x]", "/srv/[x]", "cd '/srv/[x]'"),
        Sample("/srv/tab\there", "/srv/tab\there", "cd '/srv/tab\there'"),
        Sample("/srv/two\nlines", "/srv/two\nlines", "cd '/srv/two\nlines'"),
        Sample("/srv/全角　空格", "/srv/全角　空格", "cd '/srv/全角　空格'"),
        Sample("/srv/-rf", "/srv/-rf", "cd /srv/-rf"),
        Sample("/srv/😀", "/srv/😀", "cd '/srv/😀'"),
        // 一旦被 shell 当成命令执行就会留下文件的名字（端到端里查有没有 pwned-*）
        Sample("/srv/\$(touch pwned-1)", "/srv/\$(touch pwned-1)", "cd '/srv/\$(touch pwned-1)'"),
        Sample("/srv/`touch pwned-2`", "/srv/`touch pwned-2`", "cd '/srv/`touch pwned-2`'"),
        Sample("/srv/x; touch pwned-3", "/srv/x; touch pwned-3", "cd '/srv/x; touch pwned-3'"),
        Sample("/srv/x' ; touch pwned-4 ; '", "/srv/x' ; touch pwned-4 ; '", "cd '/srv/x'\\'' ; touch pwned-4 ; '\\'''"),
    )

    @Test fun sampleTable() {
        assertTrue("超长样本要超过 200 个字符", long.length > 200)
        for (s in samples) {
            assertEquals(s.path, s.copied, ShellPath.absolute(s.path))
            assertEquals(s.path, s.cd, ShellPath.cd(s.path))
        }
    }

    @Test fun plainPathsStayUnquoted() {
        for (p in listOf("/srv/app", long, "/", "/srv/app/")) {
            assertFalse(p, ShellPath.cd(p).contains('\''))
            assertFalse(p, ShellPath.cd(p).contains('\\'))
        }
    }

    @Test fun quotedOnlyWithSingleQuotesNeverBackslashEscapes() {
        for (s in samples.filter { it.cd.startsWith("cd '") }) {
            val arg = s.cd.removePrefix("cd ")
            assertTrue(s.path, arg.startsWith("'") && arg.endsWith("'"))
            // 引号外面唯一允许出现的东西是 \'（两段单引号之间的那个单引号）
            assertEquals(s.path, s.copied, arg.replace("'\\''", "\u0000").replace("'", "").replace("\u0000", "'"))
        }
    }

    @Test fun neverFoldsHomeOrDotDot() {
        assertEquals("cd /home/ywr", ShellPath.cd("/home/ywr"))
        assertEquals("cd /home/ywr/dev", ShellPath.cd("/home/ywr/dev/"))
        assertEquals("/srv/link/../app", ShellPath.absolute("/srv/link/../app"))
        assertEquals("/relative", ShellPath.absolute("relative"))
        assertEquals("/", ShellPath.absolute(""))
    }

    /** 文件项的「复制为 cd 命令」进的是它所在的目录。 */
    @Test fun cdForAFileGoesToItsFolder() {
        assertEquals("cd '/srv/My Projects'", ShellPath.cdTo("/srv/My Projects/release notes.txt", isDirectory = false))
        assertEquals("cd /srv/app", ShellPath.cdTo("/srv/app/nginx.conf", isDirectory = false))
        assertEquals("cd /", ShellPath.cdTo("/vmlinuz", isDirectory = false))
        assertEquals("cd '/srv/My Projects'", ShellPath.cdTo("/srv/My Projects/", isDirectory = true))
        assertEquals("cd /", ShellPath.cdTo("/", isDirectory = true))

        val dir = File(tmp.newFolder("files").canonicalFile, "it's here").also { assertTrue(it.mkdirs()) }
        val file = File(dir, "a b.txt").also { it.writeText("x") }
        assertEquals(dir.path, dashC("sh").run(ShellPath.cdTo(file.path, isDirectory = false) + " && pwd -P"))
    }

    @Test fun emptyArgumentIsStillOneArgument() {
        assertEquals("''", ShellPath.quote(""))
    }

    // ── 端到端：真的 cd 进去 ──────────────────────────────────────────────

    /** 怎么把一行命令交给 shell，拿回它的标准输出。 */
    private fun interface Shell {
        fun run(script: String): String
    }

    /** `<shell> [flags] -c <script>` */
    private fun dashC(shell: String, vararg flags: String) = Shell { script ->
        exec(listOf(shell) + flags + listOf("-c", script), stdin = null, script)
    }

    /**
     * 交互式 bash，命令从标准输入一行行读进去——和「粘进终端」是同一条路，`!` 历史展开是开着的
     * （`-c` 不走这条路，测不到）。HISTFILE 指到 /dev/null：不读、也不写开发机上真实的 ~/.bash_history。
     */
    private fun interactiveBash() = Shell { script ->
        exec(listOf("bash", "--norc", "--noprofile", "-i"), stdin = "$script\n", script)
    }

    private fun exec(command: List<String>, stdin: String?, script: String): String {
        val builder = ProcessBuilder(command).directory(tmp.root).redirectError(File("/dev/null"))
        builder.environment()["HISTFILE"] = "/dev/null"
        val p = builder.start()
        p.outputStream.use { if (stdin != null) it.write(stdin.toByteArray()) }
        val out = p.inputStream.bufferedReader().readText()
        assertTrue("${command.first()} 没有在 10 秒内结束：$script", p.waitFor(10, TimeUnit.SECONDS))
        assertEquals("${command.joinToString(" ")}: ${script.take(300)}\n$out", 0, p.exitValue())
        // pwd 的输出以换行结尾；目录名里自己带的换行要留着
        return out.removeSuffix("\n")
    }

    /** 每个样本在临时目录下建出同名的目录树，`cd <结果> && pwd -P` 交给 [shell]，看落在哪。 */
    private fun cdForReal(shell: Shell, skip: (Sample) -> Boolean = { false }) {
        val root = tmp.newFolder("root").canonicalFile
        // 临时目录本身不能带需要加引号的字符，否则「普通路径不加引号」这半边就测不到了
        assertEquals("cd " + root.path, ShellPath.cd(root.path))
        var ran = 0
        for (s in samples) {
            if (s.path.trim('/').isEmpty() || skip(s)) continue
            val target = File(root, ShellPath.absolute(s.path).removePrefix("/"))
            assertTrue(s.path, target.mkdirs() || target.isDirectory)
            // 传进去的是原样本：带尾斜杠的还带着尾斜杠
            val trailing = s.path.length - s.path.trimEnd('/').length
            val command = ShellPath.cd(root.path + ShellPath.absolute(s.path) + "/".repeat(trailing))
            assertEquals(s.path, s.cd.contains('\''), command.contains('\''))
            assertEquals(s.path, target.canonicalPath, shell.run("$command && pwd -P"))
            ran++
        }
        assertEquals(samples.count { it.path.trim('/').isNotEmpty() && !skip(it) }, ran)
        assertTrue(ran >= 30)
        assertEquals("/", shell.run(ShellPath.cd("/") + " && pwd -P"))
        // 目录名里的 $(…)、反引号、; 都只是名字：没有任何一段被当成命令执行过
        val leaked = tmp.root.walkTopDown().filter { it.isFile && it.name.startsWith("pwned") }.toList()
        assertTrue("被执行了：$leaked", leaked.isEmpty())
    }

    private fun has(shell: String) = System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, shell).canExecute() }

    @Test fun shCdLandsInEveryTarget() = cdForReal(dashC("sh"))

    @Test fun bashCdLandsInEveryTarget() {
        assumeTrue(has("bash"))
        cdForReal(dashC("bash"))
    }

    @Test fun interactiveBashCdLandsInEveryTarget() {
        assumeTrue(has("bash"))
        // 先确认这条路上历史展开真的开着：双引号里的 ! 会被展开（找不到事件，这一行不执行）
        assertEquals("", interactiveBash().run("echo \"a!b\""))
        // 名字里带 Tab / 换行的两条在这条路上测不了：没有终端时 Tab 就是 readline 的补全键。
        // 真粘贴时终端用 bracketed paste 把它们当字面量送进去，引号这一层由上面两个 -c 的用例管
        cdForReal(interactiveBash()) { s -> s.path.any { it == '\t' || it == '\n' } }
    }

    @Test fun zshCdLandsInEveryTarget() {
        assumeTrue(has("zsh"))
        cdForReal(dashC("zsh", "-f"))
    }

    /** 插进终端的路径和 cd 命令用的是同一套引号：`ls -d <结果>` 找得到同一个目录。 */
    @Test fun insertedPathIsOneShellArgument() {
        val root = tmp.newFolder("ins").canonicalFile
        for (name in listOf("My Projects", "it's", "\$DATA", "报告 2026", "a (b)", "wow!", "plain")) {
            val dir = File(root, name).also { assertTrue(it.mkdirs()) }
            val text = UploadPaths.insertText(listOf(ShellPath.absolute(dir.path + "/")))
            assertTrue(name, text.endsWith(" ") && '\n' !in text)
            assertEquals(name, dir.path, dashC("sh").run("ls -d $text"))
        }
    }
}
