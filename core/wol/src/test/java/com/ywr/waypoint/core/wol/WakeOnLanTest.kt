package com.ywr.waypoint.core.wol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class WakeOnLanTest {
    private val mac = byteArrayOf(0x01, 0x23, 0x45, 0x67, 0x89.toByte(), 0xAB.toByte())

    @Test
    fun magicPacketIsSixFfThenSixteenMacs() {
        val p = WakeOnLan.magicPacket(mac)
        assertEquals(102, p.size)
        assertEquals(WakeOnLan.PACKET_SIZE, p.size)
        for (i in 0 until 6) assertEquals(0xFF.toByte(), p[i])
        for (rep in 0 until 16) for (i in 0 until 6) assertEquals("第 $rep 份第 $i 字节", mac[i], p[6 + rep * 6 + i])
        // 十六进制形式（中继脚本用）
        val hex = WakeOnLan.toHex(p)
        assertEquals("ffffffffffff" + "0123456789ab".repeat(16), hex)
    }

    @Test(expected = IllegalArgumentException::class)
    fun magicPacketRejectsShortMac() {
        WakeOnLan.magicPacket(byteArrayOf(1, 2, 3))
    }

    @Test
    fun parsesMacFormats() {
        for (s in listOf("01:23:45:67:89:ab", "01-23-45-67-89-AB", "0123.4567.89ab", "0123456789AB", "  01:23:45:67:89:ab ")) {
            assertArrayEquals(s, mac, WakeOnLan.parseMac(s))
        }
        for (s in listOf("", "01:23:45:67:89", "01:23:45:67:89:ab:cd", "g1:23:45:67:89:ab", "01:23:45:67:89:a")) assertNull(s, WakeOnLan.parseMac(s))
        assertEquals("01:23:45:67:89:ab", WakeOnLan.formatMac(mac))
    }

    @Test
    fun broadcastAddresses() {
        assertTrue(WakeOnLan.isIpv4("255.255.255.255"))
        assertTrue(WakeOnLan.isIpv4("192.168.1.255"))
        for (s in listOf("", "256.1.1.1", "1.2.3", "1.2.3.4.5", "a.b.c.d", "nas.local", "1..2.3", "1234.1.1.1")) assertFalse(s, WakeOnLan.isIpv4(s))
        assertEquals("192.168.1.255", WakeOnLan.subnetBroadcast("192.168.1.23", 24))
        assertEquals("10.0.255.255", WakeOnLan.subnetBroadcast("10.0.3.4", 16))
        assertEquals("172.17.0.1", WakeOnLan.subnetBroadcast("172.17.0.1", 32))
        assertEquals("255.255.255.255", WakeOnLan.subnetBroadcast("1.2.3.4", 0))
        assertEquals("192.168.0.127", WakeOnLan.subnetBroadcast("192.168.0.100", 25))
        assertNull(WakeOnLan.subnetBroadcast("nas.local", 24))
        assertNull(WakeOnLan.subnetBroadcast("1.2.3.4", 33))
    }

    @Test
    fun targetDefaults() {
        val t = WolTarget.of("01:23:45:67:89:ab", null, null)
        assertEquals("255.255.255.255", t.broadcast)
        assertEquals(9, t.port)
        assertEquals(t, WolTarget.of("0123456789ab", "  ", null))
        val t2 = WolTarget.of("01:23:45:67:89:ab", "192.168.1.255", 7)
        assertEquals("192.168.1.255", t2.broadcast)
        assertEquals(7, t2.port)
        fun bad(mac: String, b: String?, p: Int?, expect: String) {
            try {
                WolTarget.of(mac, b, p)
                fail("应当报错")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message, e.message!!.contains(expect))
            }
        }
        bad("xx", null, null, "MAC")
        bad("0123456789ab", "nas.local", null, "广播地址")
        bad("0123456789ab", null, 0, "端口")
        bad("0123456789ab", null, 70000, "端口")
    }

    /** 本机 UDP 收包：LocalUdpSender 发到 127.0.0.1 的随机端口，逐字节比对（广播的真实验证见 docs/wol.md）。 */
    @Test
    fun localSenderDeliversExactBytes() {
        DatagramSocket(InetSocketAddress(InetAddress.getLoopbackAddress(), 0)).use { rx ->
            rx.soTimeout = 3000
            val target = WolTarget(mac, "127.0.0.1", rx.localPort)
            val via = LocalUdpSender(repeats = 3).send(target)
            assertTrue(via.contains("127.0.0.1:${rx.localPort}"))
            repeat(3) {
                val buf = ByteArray(512)
                val pkt = DatagramPacket(buf, buf.size)
                rx.receive(pkt)
                assertEquals(102, pkt.length)
                assertArrayEquals(WakeOnLan.magicPacket(mac), buf.copyOf(pkt.length))
            }
        }
    }
}

class WolRelayScriptTest {
    private val target = WolTarget.of("01:23:45:67:89:ab", "192.168.1.255", 9)

    @Test
    fun scriptCarriesPacketAndQuotesEverything() {
        val s = WolRelayScript.build(target)
        assertTrue(s.contains("P='ffffffffffff" + "0123456789ab".repeat(16) + "'"))
        assertTrue(s.contains("A='192.168.1.255'"))
        assertTrue(s.contains("T='9'"))
        assertTrue(s.contains("N='3'"))
        // 工具优先级：python3 → python → perl → wakeonlan → 报错退出 127
        val order = listOf("command -v python3", "command -v python ", "command -v perl", "command -v wakeonlan", "exit 127")
        val idx = order.map { s.indexOf(it) }
        assertTrue("$idx", idx.all { it >= 0 } && idx == idx.sorted())
        assertTrue(s.contains("SO_BROADCAST"))
    }

    @Test
    fun shellQuoteSurvivesSingleQuotes() {
        assertEquals("'a'\\''b'", WolRelayScript.shellQuote("a'b"))
        assertEquals("''", WolRelayScript.shellQuote(""))
    }

    @Test
    fun interpretResults() {
        assertEquals("python3", WolRelayScript.interpret(0, "waypoint-wol-sent python3\n", ""))
        assertEquals("perl", WolRelayScript.interpret(0, "motd\nwaypoint-wol-sent perl\n", ""))
        try {
            WolRelayScript.interpret(127, "", "no python3/python/perl/wakeonlan on relay host")
            fail()
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("python3"))
        }
        try {
            WolRelayScript.interpret(1, "", "Traceback...\nPermissionError: [Errno 13] Permission denied")
            fail()
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("Permission denied"))
        }
        // 退出码 0 但没有成功标记（比如 shell 被改成别的）：也算失败
        try {
            WolRelayScript.interpret(0, "hello", "")
            fail()
        } catch (e: IllegalStateException) {
        }
    }

    @Test
    fun relaySenderRunsScriptOnce() {
        val seen = mutableListOf<String>()
        val via = SshRelaySender("nas") { cmd ->
            seen += cmd
            Triple(0, "waypoint-wol-sent python3\n", "")
        }.send(target)
        assertEquals(1, seen.size)
        assertEquals(WolRelayScript.build(target), seen[0])
        assertTrue(via, via.contains("nas") && via.contains("python3") && via.contains("192.168.1.255:9"))
    }
}

class WakeSequenceTest {
    private val target = WolTarget.of("01:23:45:67:89:ab", null, null)

    /** 假时钟：sleep 直接把时间往前拨；探测本身耗 [probeCostMs]。 */
    private class Fake(var now: Long = 1_000) {
        val sleeps = mutableListOf<Long>()
        val states = mutableListOf<WakeState>()
        fun sleep(ms: Long) {
            sleeps += ms
            now += ms
        }
    }

    private fun seq(
        f: Fake,
        timeoutMs: Long = WakeSequence.DEFAULT_TIMEOUT_MS,
        sender: WolSender = WolSender { "本机广播 → 255.255.255.255:9" },
        probeCostMs: Long = 0,
        probe: (Int) -> Boolean,
    ): WakeSequence {
        var n = 0
        return WakeSequence(
            target, sender,
            probe = {
                f.now += probeCostMs
                probe(++n)
            },
            timeoutMs = timeoutMs,
            clock = { f.now },
            sleep = f::sleep,
            onState = { f.states += it },
        )
    }

    @Test
    fun backoffDoublesUpToSixtySeconds() {
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 16000L, 32000L, 60000L, 60000L, 60000L), (1..9).map(WakeSequence::probeDelay))
        assertEquals(60000L, WakeSequence.probeDelay(100))
    }

    @Test
    fun onlineAfterFewProbesReportsElapsed() {
        val f = Fake()
        seq(f) { it >= 4 }.run()
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L), f.sleeps)
        assertEquals(WakeState.Sending, f.states.first())
        val online = f.states.last() as WakeState.Online
        assertEquals(15_000L, online.elapsedMs)
        assertEquals(4, online.probes)
        assertTrue(online.via.contains("本机广播"))
        // 中间每次探测前都报一次 Waiting，下一次探测时刻 = 当时 + 等待
        val waits = f.states.filterIsInstance<WakeState.Waiting>()
        assertEquals(4, waits.size)
        assertEquals(listOf(0, 1, 2, 3), waits.map { it.probes })
        assertEquals(f.states.filterIsInstance<WakeState.Waiting>().first().sentAt + 1000, waits.first().nextProbeAt)
        assertEquals(waits.first().sentAt + WakeSequence.DEFAULT_TIMEOUT_MS, waits.first().deadline)
    }

    @Test
    fun onlineOnFirstProbe() {
        val f = Fake()
        seq(f) { true }.run()
        assertEquals(WakeState.Online("本机广播 → 255.255.255.255:9", 1000, 1), f.states.last())
    }

    @Test
    fun timesOutWithNextStepsAndClipsLastWaitToDeadline() {
        val f = Fake()
        seq(f, timeoutMs = 20_000) { false }.run()
        // 1+2+4+8 = 15 s，第 5 次本该等 16 s，被截到 5 s 正好到期，到期时再探测最后一次
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 5000L), f.sleeps)
        val t = f.states.last() as WakeState.TimedOut
        assertEquals(20_000L, t.elapsedMs)
        assertEquals(5, t.probes)
        assertTrue(t.nextSteps.any { it.contains("BIOS") } && t.nextSteps.any { it.contains("广播域") } && t.nextSteps.any { it.contains("电") })
    }

    @Test
    fun defaultTimeoutReachesSixtySecondCap() {
        val f = Fake()
        seq(f) { false }.run()
        assertEquals(60_000L, f.sleeps.max())
        assertEquals(WakeSequence.DEFAULT_TIMEOUT_MS, f.sleeps.sum())
        assertTrue(f.states.last() is WakeState.TimedOut)
    }

    @Test
    fun slowProbesStillRespectDeadline() {
        val f = Fake()
        // 每次探测本身耗 3 s（TCP 连接超时）
        seq(f, timeoutMs = 10_000, probeCostMs = 3_000) { false }.run()
        val t = f.states.last() as WakeState.TimedOut
        assertTrue("耗时 ${t.elapsedMs}", t.elapsedMs in 10_000L..13_000L)
        assertEquals(listOf(1000L, 2000L), f.sleeps.take(2))
    }

    @Test
    fun probeExceptionCountsAsOffline() {
        val f = Fake()
        seq(f) { if (it < 3) throw java.io.IOException("refused") else true }.run()
        assertEquals(3, (f.states.last() as WakeState.Online).probes)
    }

    @Test
    fun sendFailureStopsImmediately() {
        val f = Fake()
        var probed = false
        seq(f, sender = { throw IllegalStateException("中继主机上没有 python3") }) { probed = true; true }.run()
        assertEquals(listOf(WakeState.Sending, WakeState.SendFailed("中继主机上没有 python3")), f.states)
        assertFalse(probed)
        assertTrue(f.sleeps.isEmpty())
    }

    @Test
    fun cancelDuringWait() {
        val f = Fake()
        lateinit var s: WakeSequence
        var n = 0
        s = WakeSequence(
            target, { "x" }, probe = { false }, clock = { f.now },
            sleep = { ms ->
                f.sleep(ms)
                if (++n == 2) s.cancel()
            },
            onState = { f.states += it },
        )
        s.run()
        assertEquals(WakeState.Cancelled, f.states.last())
        assertEquals(2, f.sleeps.size)
        assertTrue(s.state.finished)
    }

    @Test
    fun cancelFromAnotherThreadInterruptsRealSleep() {
        val states = mutableListOf<WakeState>()
        val waiting = CountDownLatch(1)
        val s = WakeSequence(target, { "x" }, probe = { false }, onState = {
            synchronized(states) { states += it }
            if (it is WakeState.Waiting) waiting.countDown()
        })
        val t = Thread { s.run() }.apply { start() }
        assertTrue(waiting.await(2, TimeUnit.SECONDS))
        s.cancel()
        t.join(2000)
        assertFalse(t.isAlive)
        assertEquals(WakeState.Cancelled, synchronized(states) { states.last() })
    }

    @Test
    fun finishedFlags() {
        assertFalse(WakeState.Sending.finished)
        assertFalse(WakeState.Waiting("x", 0, 0, 0, 0).finished)
        assertTrue(WakeState.Online("x", 1, 1).finished)
        assertTrue(WakeState.SendFailed("x").finished)
    }
}
