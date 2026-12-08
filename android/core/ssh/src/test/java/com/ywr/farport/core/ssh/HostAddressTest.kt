package com.ywr.farport.core.ssh

import com.ywr.farport.testing.XmlTexts
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.server.SshServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

/**
 * 主机地址的规范化 / 校验，以及「脏地址不会走到 MINA」的回归。
 *
 * 事故（v1.1.0 真机）：主机一栏粘进了两行地址 `30.164.193.36\n8.133.163.209`，编辑器只 trim 首尾就存进了 hosts.json，
 * 每次连接 MINA 都把它当 Host 模式校验，报 `Invalid host pattern char in 30.164.193.36\n8.133.163.209`。
 */
class HostAddressTest {
    @get:Rule val tmp = TemporaryFolder()
    private val closers = mutableListOf<() -> Unit>()

    @After fun tearDown() {
        closers.forEach { runCatching(it) }
        XmlTexts.language = "zh"
    }

    // ---------- 解析 ----------

    @Test fun incidentValueIsMultiLine() {
        val r = HostAddress.parse("30.164.193.36\n8.133.163.209")
        assertEquals(HostAddress.MultiLine(listOf("30.164.193.36", "8.133.163.209")), r)
        val msg = (r as HostAddress.Bad).message
        assertTrue(msg, "2 行" in msg && "30.164.193.36" in msg && "另建主机" in msg)
    }

    @Test fun simpleTwoLines() {
        assertEquals(HostAddress.MultiLine(listOf("a", "b")), HostAddress.parse("a\nb"))
        // Windows 换行、空行、各行首尾空白
        assertEquals(HostAddress.MultiLine(listOf("a", "b")), HostAddress.parse(" a \r\n\r\n b\r\n"))
        // Unicode 行分隔符（从网页 / 备忘录复制来的）
        assertEquals(HostAddress.MultiLine(listOf("a", "b")), HostAddress.parse("a\u2028b"))
    }

    @Test fun surroundingWhitespaceIsTrimmed() {
        assertEquals(HostAddress.Ok("example.com"), HostAddress.parse("  example.com\t"))
        assertEquals(HostAddress.Ok("10.0.0.1"), HostAddress.parse("\n10.0.0.1 \n"))
        // 全角空格、不换行空格也算空白
        assertEquals(HostAddress.Ok("10.0.0.1"), HostAddress.parse("\u300010.0.0.1\u00A0"))
    }

    @Test fun innerWhitespaceIsRejected() {
        assertEquals(HostAddress.Whitespace("1.1.1.1 2.2.2.2"), HostAddress.parse("1.1.1.1 2.2.2.2"))
        // 链路预览「本机 → A → 目标」被误贴进来
        assertTrue(HostAddress.parse("本机 → A → 目标") is HostAddress.Whitespace)
    }

    @Test fun ipv6() {
        assertEquals(HostAddress.Ok("2001:db8::1"), HostAddress.parse("2001:db8::1"))
        assertEquals(HostAddress.Ok("2001:db8::1"), HostAddress.parse("[2001:db8::1]"))
        assertEquals(HostAddress.Ok("::1"), HostAddress.parse(" [::1] "))
        assertEquals(HostAddress.Ok("fe80::1%wlan0"), HostAddress.parse("fe80::1%wlan0"))
        assertEquals(HostAddress.BadIpv6("[::1"), HostAddress.parse("[::1"))
        assertEquals(HostAddress.BadIpv6("[::1]:22"), HostAddress.parse("[::1]:22"))
        assertEquals(HostAddress.BadIpv6("2001:db8::zz"), HostAddress.parse("2001:db8::zz"))
        assertEquals(HostAddress.BadIpv6("[example.com]"), HostAddress.parse("[example.com]"))
        assertEquals("[2001:db8::1]:2222", HostAddress.withPort("2001:db8::1", 2222))
        assertEquals("example.com:2222", HostAddress.withPort("example.com", 2222))
    }

    @Test fun normalHostsPassUnchanged() {
        for (h in listOf("192.168.1.10", "30.164.193.36", "example.com", "my-nas.local", "host_1.lan", "localhost")) {
            assertEquals(HostAddress.Ok(h), HostAddress.parse(h))
        }
    }

    @Test fun otherBadValues() {
        assertEquals(HostAddress.Empty, HostAddress.parse(" \n\t "))
        val port = HostAddress.parse("1.2.3.4:22")
        assertEquals(HostAddress.BadChar("1.2.3.4:22", ':'), port)
        assertTrue((port as HostAddress.Bad).message, "端口" in port.message)
        assertEquals(HostAddress.BadChar("A→B", '→'), HostAddress.parse("A→B"))
        assertEquals(HostAddress.BadChar("root@host", '@'), HostAddress.parse("root@host"))
        // 看不见的零宽字符：提示里给出码位，不然用户看不出哪里不对
        val zw = HostAddress.parse("10.0.0.1\u200B") as HostAddress.Bad
        assertTrue(zw.message, "U+200B" in zw.message)
    }

    @Test fun messagesExistInEnglishToo() {
        XmlTexts.language = "en"
        val msg = (HostAddress.parse("30.164.193.36\n8.133.163.209") as HostAddress.Bad).message
        assertTrue(msg, "2 lines" in msg && "first line" in msg && "30.164.193.36" in msg)
        val e = runCatching { HostAddress.forConnect("a b") }.exceptionOrNull()
        assertTrue(e is SshConnectException)
        assertTrue(e!!.message, e.message!!.startsWith("Not connecting") && "Edit" in e.message!!)
    }

    // ---------- 连接 ----------

    private fun connection(host: String, port: Int, auths: AtomicInteger = AtomicInteger()) = SshConnection(
        SshTarget(host, port, "tester"),
        KnownHosts(tmp.newFile()),
        object : SshInteraction {
            override fun confirmHostKey(request: HostKeyRequest) = HostKeyDecision.TrustOnce
        },
        authProvider = {
            auths.incrementAndGet()
            SshAuth.Password("s3cret".toCharArray())
        },
    ).also { c -> closers += { c.close() } }

    /** 根因的直接证据：MINA 拿到多行主机名就是这句报错（修复前它会原样漏到终端上）。 */
    @Test fun minaItselfRejectsMultiLineHost() {
        val e = runCatching { SshEnvironment.client().connect("u", "30.164.193.36\n8.133.163.209", 22) }.exceptionOrNull()
        assertTrue("$e", e?.message?.contains("Invalid host pattern char") == true)
    }

    @Test fun dirtyHostIsStoppedBeforeMinaWithReadableMessage() {
        val srv = TestSshServer().also { closers += it::close }
        for (dirty in listOf("30.164.193.36\n8.133.163.209", "a\nb", "127.0.0.1 127.0.0.2")) {
            val auths = AtomicInteger()
            try {
                connection(dirty, srv.port, auths).acquire().close()
                fail("脏地址 ${dirty.replace("\n", "\\n")} 不应连上")
            } catch (e: SshConnectException) {
                val msg = e.message.orEmpty()
                assertFalse(msg, "Invalid host pattern" in msg)
                assertTrue(msg, msg.startsWith("没有发起连接") && "编辑" in msg)
                assertEquals("没走到认证", 0, auths.get())
                assertEquals("问题在目标本身，不是跳板", null, e.hop)
            }
        }
        assertTrue(srv.server.activeSessions.isEmpty())
    }

    @Test fun surroundingWhitespaceStillConnects() {
        val srv = TestSshServer().also { closers += it::close }
        connection(" 127.0.0.1\n", srv.port).acquire().use { assertTrue(it.session.isAuthenticated) }
    }

    @Test fun bracketedIpv6Connects() {
        val server = SshServer.setUpDefaultServer().apply {
            host = "::1"
            port = 0
            keyPairProvider = KeyPairProvider.wrap(KeyUtils.generateKeyPair(KeyPairProvider.SSH_ED25519, 256))
            setPasswordAuthenticator { _, pw, _ -> pw == "s3cret" }
            start()
        }
        closers += { server.stop(true) }
        // 修复前：「[::1]」会被 MINA 当模式校验，'[' 不是合法字符
        connection("[::1]", server.port).acquire().use { assertTrue(it.session.isAuthenticated) }
        connection("::1", server.port).acquire().use { assertTrue(it.session.isAuthenticated) }
    }
}
