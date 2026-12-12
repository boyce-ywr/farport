package com.ywr.farport.core.base

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneOffset
import java.time.ZonedDateTime

class ClipTextTest {
    @get:Rule val tmp = TemporaryFolder()

    @After fun reset() {
        ClipText.environment = { "" }
    }

    // ── 截断 ──

    @Test fun `不超长的文字原样返回`() {
        val s = "连接被拒绝（172.17.0.1:2302）"
        assertEquals(s, ClipText.clamp(s))
        assertEquals("x".repeat(200), ClipText.clamp("x".repeat(200), 200))
    }

    @Test fun `留开头：截到上限以内，并说明省了多少`() {
        val s = "a".repeat(1000)
        val out = ClipText.clamp(s, 300, ClipText.Keep.Head)
        assertTrue(out.length <= 300)
        assertTrue(out.startsWith("aaaa"))
        val kept = out.substringBefore('\n').length
        assertEquals("…[truncated: ${1000 - kept} more chars omitted]", out.substringAfter('\n'))
    }

    @Test fun `留结尾：从完整的一行开始，最后一行一定在`() {
        val lines = (1..500).map { "2026-12-12T08:00:00.000+08:00 I/ssh: connect n=$it" }
        val s = lines.joinToString("\n") + "\n"
        val out = ClipText.clamp(s, 2000, ClipText.Keep.Tail)
        assertTrue(out.length <= 2000)
        val body = out.lines()
        assertTrue(body[0].startsWith("…[truncated: "))
        assertTrue("第二行应该是完整的一行：${body[1]}", body[1] in lines)
        assertTrue(out.endsWith(lines.last() + "\n"))
        // 省掉的字符数和实际对得上
        val omitted = Regex("truncated: (\\d+) earlier").find(body[0])!!.groupValues[1].toInt()
        assertEquals(s.substring(omitted), out.substringAfter('\n'))
    }

    @Test fun `留结尾：整段只有一行时按字符切`() {
        val out = ClipText.clamp("b".repeat(5000), 400, ClipText.Keep.Tail)
        assertTrue(out.length <= 400)
        assertTrue(out.endsWith("bbbb"))
    }

    @Test fun `不会把 emoji 切成两半`() {
        // 每个 😀 是一个代理对：不管切点落在哪，结果里都不能有落单的半个
        fun lonely(s: String) = s.indices.any {
            (Character.isHighSurrogate(s[it]) && (it + 1 >= s.length || !Character.isLowSurrogate(s[it + 1]))) ||
                (Character.isLowSurrogate(s[it]) && (it == 0 || !Character.isHighSurrogate(s[it - 1])))
        }
        for (pad in 0..3) {
            val s = "x".repeat(pad) + "😀".repeat(400)
            assertFalse(lonely(ClipText.clamp(s, 300, ClipText.Keep.Head)))
            assertFalse(lonely(ClipText.clamp(s, 300, ClipText.Keep.Tail)))
        }
    }

    // ── 脱敏 ──

    @Test fun `私钥块被盖掉，前后的文字还在`() {
        val pem = "-----BEGIN OPENSSH PRIVATE KEY-----\nb3BlbnNzaC1rZXktdjEAAAAABG5vbmUAAAAEbm9uZQ\nAAAAMwAAAAtzc2gtZWQyNTUxOQ\n-----END OPENSSH PRIVATE KEY-----"
        val out = ClipText.redact("import failed for:\n$pem\nfingerprint SHA256:abc")
        assertFalse(out.contains("b3BlbnNzaC1rZXk"))
        assertTrue(out.startsWith("import failed for:\n-----BEGIN OPENSSH PRIVATE KEY-----\n***\n-----END OPENSSH PRIVATE KEY-----"))
        assertTrue(out.endsWith("fingerprint SHA256:abc"))
    }

    @Test fun `没有结尾行的私钥（被截断过）盖到最后`() {
        val out = ClipText.redact("key=\n-----BEGIN RSA PRIVATE KEY-----\nMIIEpAIBAAKCAQEA1234\nabcdef")
        assertFalse(out.contains("MIIEpAIBAAKCAQEA"))
        assertFalse(out.contains("abcdef"))
    }

    @Test fun `键值里的口令、token 被盖掉，键名和别的字段还在`() {
        assertEquals("connect host=a.example user=ywr password=*** ms=12", ClipText.redact("connect host=a.example user=ywr password=hunter2 ms=12"))
        assertEquals("db_password: *** retry", ClipText.redact("db_password: s3cr3t retry"))
        assertEquals("Authorization: ***", ClipText.redact("Authorization: Bearer eyJhbGciOi.abc.def"))
        assertEquals("api_key=***&q=1", ClipText.redact("api_key=AKIA1234567&q=1"))
        assertEquals("PASSPHRASE = ***", ClipText.redact("PASSPHRASE = correct-horse"))
        assertEquals("auth-token=***, next", ClipText.redact("auth-token=abcd, next"))
    }

    @Test fun `网址里的口令被盖掉，用户名和主机还在`() {
        assertEquals("fetch https://deploy:***@git.example.net/repo.git failed", ClipText.redact("fetch https://deploy:p%40ss@git.example.net/repo.git failed"))
        assertEquals("socks5://u:***@10.0.0.2:1080", ClipText.redact("socks5://u:pw@10.0.0.2:1080"))
    }

    @Test fun `不是秘密的东西原样保留`() {
        val keep = listOf(
            "连接被拒绝（172.17.0.1:2302），请确认端口对不对、对面的 SSH 服务有没有在运行",
            "ywr@172.17.0.1:2302",
            "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIMWkmFu4On4z9Oo1h/PI+Mj54FghiKbbCG2pD8Vtynmr oyster",
            "SHA256:hva9KJrmpHaOmJMr9sroIcQ8DLIcCyyYybzk5TzEI10",
            "Permission denied (publickey,password).",
            "认证失败：用户名、密码或密钥不对",
            "http://10.20.0.7:8080/healthz",
            "ywr@host's password:\nLast login: Sat Dec 12",
            "creds.clear count=3 keys=2",
            "3C:52:82:4A:9F:10",
            "-----BEGIN PUBLIC KEY-----\nMFkwEwYH\n-----END PUBLIC KEY-----",
        )
        for (s in keep) assertEquals(s, ClipText.redact(s))
    }

    @Test fun `脱敏做两遍结果不变`() {
        val s = "password=hunter2 https://a:b@c.example Authorization: Basic Zm9vOmJhcg== " +
            "-----BEGIN EC PRIVATE KEY-----\nAAAA\n-----END EC PRIVATE KEY-----"
        val once = ClipText.redact(s)
        assertEquals(once, ClipText.redact(once))
    }

    // ── 报错全文 ──

    private val at = ZonedDateTime.of(2026, 12, 12, 8, 30, 11, 123_000_000, ZoneOffset.ofHours(8))

    @Test fun `报错全文：标题、原因、位置、环境、时间`() {
        ClipText.environment = { "app: 1.5.2 (152) release\nandroid: 15 (API 35)\n" }
        val out = ClipText.errorReport("打不开这个位置", "连接被拒绝（172.17.0.1:2302）", "prod-web · ywr@172.17.0.1:2302", at)
        assertEquals(
            "打不开这个位置\n连接被拒绝（172.17.0.1:2302）\n\nprod-web · ywr@172.17.0.1:2302\napp: 1.5.2 (152) release\nandroid: 15 (API 35)\n" +
                "time: 2026-12-12T08:30:11+08:00",
            out,
        )
    }

    @Test fun `报错全文：没有原因、位置、环境时不留空行堆`() {
        assertEquals("连不上\n\ntime: 2026-12-12T08:30:11+08:00", ClipText.errorReport("连不上", null, null, at))
        // 原因和标题一样就不重复
        assertEquals("连不上\n\ntime: 2026-12-12T08:30:11+08:00", ClipText.errorReport("连不上", " 连不上 ", "", at))
    }

    @Test fun `报错全文里的口令也会被盖掉，超长会被截断`() {
        val out = ClipText.errorReport("安装失败", "curl https://u:pw@x.example failed " + "z".repeat(ClipText.MAX_CHARS), null, at)
        assertTrue(out.contains("https://u:***@x.example"))
        assertTrue(out.length <= ClipText.MAX_CHARS)
        assertTrue(out.contains("…[truncated: "))
    }

    // ── 最近日志 ──

    private fun logs(lines: Int, perFile: Long = 4000): Pair<RollingFileLog, List<String>> {
        val log = RollingFileLog(tmp.newFolder(), maxFileBytes = perFile, maxFiles = 4, now = { 1_765_000_000_000L }, zone = { ZoneOffset.UTC })
        val written = (1..lines).map { "connect host=a.example n=$it" }
        written.forEach { log.write(WpLog.Level.Info, "ssh", it, null) }
        assertTrue(log.flush(10_000))
        return log to written
    }

    @Test fun `最近日志：环境在前，日志按时间顺序，最后一条一定在`() {
        val (log, written) = logs(30)
        val out = ClipText.recentLogs("app: 1.5.2 (152) debug\n", log.files())
        assertTrue(out.startsWith("app: 1.5.2 (152) debug\n\n--- log ---\n"))
        val body = out.substringAfter("--- log ---\n").trimEnd().lines()
        assertEquals(written.map { "I/ssh: $it" }, body.map { it.substringAfter(' ') })
    }

    @Test fun `最近日志：跨滚动文件拼起来，超过上限只留结尾`() {
        val (log, written) = logs(400)
        assertTrue("应该滚动出多个文件", log.files().size > 1)
        // 上限比单个文件（4000 字节）大：留下来的那一段一定跨了文件边界
        val out = ClipText.recentLogs("app: x\n", log.files(), max = 6000)
        assertTrue(out.length <= 6000)
        val body = out.substringAfter("--- log ---\n").trimEnd().lines()
        assertTrue(body[0].startsWith("…[truncated: "))
        // 留下来的是连续的最后一段，顺序没乱（跨了文件边界）
        val kept = body.drop(1).map { it.substringAfter("n=").toInt() }
        assertEquals((written.size - kept.size + 1..written.size).toList(), kept)
        assertTrue("至少跨过一个文件边界", body.drop(1).sumOf { it.length + 1 } > 4000)
    }

    @Test fun `最近日志：带上最新的崩溃报告，口令被盖掉`() {
        val (log, _) = logs(3)
        val crash = File(tmp.newFolder(), "crash-20261212-083011.txt").apply { writeText("java.lang.IllegalStateException: boom token=abc123\n\tat a.b.C.d(C.kt:1)\n") }
        val out = ClipText.recentLogs("app: x", log.files(), crash)
        assertTrue(out.contains("--- crash-20261212-083011.txt ---\njava.lang.IllegalStateException: boom token=***\n"))
        assertTrue(out.indexOf("--- crash") < out.indexOf("--- log ---"))
    }

    @Test fun `最近日志：没有日志文件也能出结果`() {
        assertEquals("app: x\n\n--- log ---\n\n", ClipText.recentLogs("app: x", emptyList()))
    }
}
