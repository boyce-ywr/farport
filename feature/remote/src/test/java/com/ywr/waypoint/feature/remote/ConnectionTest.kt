package com.ywr.waypoint.feature.remote

import com.ywr.waypoint.core.rdp.RdpErrors
import com.ywr.waypoint.core.vnc.RfbAuthException
import com.ywr.waypoint.core.vnc.RfbProtocolException
import com.ywr.waypoint.core.vnc.RfbUnsupportedException
import com.ywr.waypoint.core.vnc.SecurityType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class BackoffTest {
    @Test
    fun exponentialWithCapAndGiveUp() {
        val b = Backoff(baseMs = 1000, factor = 2.0, maxMs = 8000, jitter = 0.0, maxAttempts = 6) { 0.5 }
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 8000L, 8000L), List(6) { b.next() })
        assertTrue(b.exhausted)
        assertNull(b.next())
        b.reset()
        assertEquals(0, b.attempt)
        assertEquals(1000L, b.next())
    }

    @Test
    fun jitterStaysInBand() {
        var r = 0.0
        val b = Backoff(baseMs = 1000, jitter = 0.2, maxAttempts = 3) { r }
        r = 0.0
        assertEquals(800L, b.next()) // 1000 × 0.8
        r = 1.0
        assertEquals(2400L, b.next()) // 2000 × 1.2
        r = 0.5
        assertEquals(4000L, b.next())
    }

    @Test
    fun defaultsAreSane() {
        val b = Backoff(random = { 0.5 })
        val delays = generateSequence { b.next() }.toList()
        assertEquals(10, delays.size)
        assertEquals(1000L, delays.first())
        assertEquals(30_000L, delays.last())
        // 全部用完的总时长约 3.5 分钟：够撑过一次 Wi-Fi 切换 / 进电梯
        assertTrue(delays.sum() in 150_000L..240_000L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonsense() {
        Backoff(baseMs = 0)
    }
}

class PhaseClockTest {
    @Test
    fun recordsEachPhase() {
        var t = 1000L
        val c = PhaseClock { t }
        c.begin()
        t += 120
        c.enter(ConnectPhase.Auth)
        t += 300
        c.enter(ConnectPhase.FirstFrame)
        assertEquals(ConnectPhase.FirstFrame, c.snapshot().current)
        t += 80
        c.finish()
        val p = c.snapshot()
        assertNull(p.current)
        assertTrue(c.finished)
        assertEquals(mapOf(ConnectPhase.Negotiate to 120L, ConnectPhase.Auth to 300L, ConnectPhase.FirstFrame to 80L), p.durations)
        assertEquals(500L, p.totalMs)
    }

    @Test
    fun skippedPhasesAreZeroAndNoGoingBack() {
        var t = 0L
        val c = PhaseClock { t }
        c.begin()
        t = 50
        // 免密：直接到首帧
        c.enter(ConnectPhase.FirstFrame)
        c.enter(ConnectPhase.Auth) // 往回走：忽略
        t = 70
        c.finish()
        assertEquals(mapOf(ConnectPhase.Negotiate to 50L, ConnectPhase.Auth to 0L, ConnectPhase.FirstFrame to 20L), c.snapshot().durations)
        // 第二次连接重新计
        c.begin()
        assertEquals(ConnectPhase.Negotiate, c.snapshot().current)
        assertTrue(c.snapshot().durations.isEmpty())
    }
}

class FailuresTest {
    @Test
    fun vncAuthKinds() {
        val pw = Failures.vnc(RfbAuthException("认证失败"), "认证失败", SecurityType.VNC_AUTH, false)
        assertEquals(FailureKind.WrongPassword, pw.kind)
        assertFalse(pw.kind.retryable)
        assertEquals(FailureKind.ArdRejected, Failures.vnc(RfbAuthException("x"), "x", SecurityType.ARD, false).kind)
        assertEquals(
            FailureKind.TooManyAttempts,
            Failures.vnc(RfbAuthException("x", RfbAuthException.Kind.TooManyAttempts), "x", 2, false).kind,
        )
        assertEquals(
            FailureKind.CertUntrusted,
            Failures.vnc(RfbAuthException("x", RfbAuthException.Kind.CertificateRejected), "x", 19, false).kind,
        )
        assertEquals(
            FailureKind.TooManyAttempts,
            Failures.vnc(RfbAuthException("Too many security failures", RfbAuthException.Kind.Refused), "Too many security failures", -1, false).kind,
        )
        assertEquals(FailureKind.Cancelled, Failures.vnc(RfbAuthException("x", RfbAuthException.Kind.Cancelled), "x", 2, false).kind)
    }

    @Test
    fun vncNetworkKinds() {
        fun k(e: Throwable, connected: Boolean = false) = Failures.vnc(e, "r", -1, connected).kind
        assertEquals(FailureKind.Unsupported, k(RfbUnsupportedException("不是 VNC 服务")))
        assertEquals(FailureKind.PortClosed, k(ConnectException("failed to connect: ECONNREFUSED (Connection refused)")))
        assertEquals(FailureKind.Timeout, k(SocketTimeoutException("connect timed out")))
        assertEquals(FailureKind.Timeout, k(ConnectException("failed to connect to /10.0.0.9 (port 5900) after 10000ms: isConnected failed: ETIMEDOUT")))
        assertEquals(FailureKind.Unreachable, k(ConnectException("connect failed: ENETUNREACH (Network is unreachable)")))
        assertEquals(FailureKind.Unreachable, k(NoRouteToHostException("No route")))
        assertEquals(FailureKind.HostNotFound, k(UnknownHostException("nas.local")))
        assertEquals(FailureKind.HostNotFound, k(IOException("wrapped", UnknownHostException("x"))))
        // 连上之后的 IO 错误 = 网络断了（可自动重连）
        assertEquals(FailureKind.NetworkLost, k(EOFException(), connected = true))
        assertTrue(FailureKind.NetworkLost.retryable)
        assertEquals(FailureKind.Other, k(RfbProtocolException("zlib 数据损坏")))
        assertEquals(FailureKind.NetworkLost, Failures.vnc(null, "连接已断开", -1, true).kind)
    }

    @Test
    fun rdpCodes() {
        val c = 2 shl 16
        fun k(code: Int, connected: Boolean = false, cert: Boolean = false) = Failures.rdp(code, "r", connected, cert).kind
        assertEquals(FailureKind.WrongPassword, k(RdpErrors.LOGON_FAILURE))
        assertEquals(FailureKind.WrongPassword, k(RdpErrors.WRONG_PASSWORD))
        assertEquals(FailureKind.PortClosed, k(c or 0x06))
        assertEquals(FailureKind.HostNotFound, k(c or 0x05))
        assertEquals(FailureKind.AccountProblem, k(c or 0x18))
        assertEquals(FailureKind.Unsupported, k(c or 0x1E))
        assertEquals(FailureKind.CertUntrusted, k(RdpErrors.CANCELLED, cert = true))
        assertEquals(FailureKind.Cancelled, k(RdpErrors.CANCELLED))
        assertEquals(FailureKind.NetworkLost, k(0, connected = true))
        assertEquals(FailureKind.Timeout, k(c or 0x0D))
    }
}

class FrameStatsTest {
    @Test
    fun onTimeFramesAreNotDrops() {
        val s = FrameStats().apply { vsyncNanos = 16_000_000 }
        var t = 0L
        repeat(60) {
            s.onContent(t)
            s.onDraw(t + 20_000_000) // 1.25 个周期后画出来：准时
            t += 16_000_000
        }
        assertEquals(60 to 0, s.takeWindow())
        assertEquals(0f, s.totalDropRate(), 0f)
    }

    @Test
    fun lateFramesCountMissedVsyncs() {
        val s = FrameStats().apply { vsyncNanos = 10_000_000 }
        s.onContent(0)
        s.onDraw(25_000_000) // 2.5 个周期：丢 1 帧
        s.onContent(100_000_000)
        s.onDraw(150_000_000) // 5 个周期：丢 3 帧
        assertEquals(2 to 4, s.takeWindow())
        assertEquals(4f / 6f, FrameStats.dropRate(2, 4)!!, 1e-6f)
        assertEquals(0 to 0, s.takeWindow())
        assertNull(FrameStats.dropRate(0, 0))
    }

    @Test
    fun coalescedUpdatesAreNotDrops() {
        // 远端比屏幕快：一个周期内到了 3 次画面，只画一次 —— 这是刷新率上限，不算丢帧
        val s = FrameStats().apply { vsyncNanos = 16_000_000 }
        s.onContent(0)
        s.onContent(5_000_000)
        s.onContent(10_000_000)
        s.onDraw(16_000_000)
        s.onDraw(32_000_000) // 没有新画面的重绘（手势平移）不计
        assertEquals(1 to 0, s.takeWindow())
    }
}

class WakeOnLanTest {
    @Test
    fun parsesCommonMacFormats() {
        val expect = byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0x01, 0x02, 0x03)
        for (s in listOf("aa:bb:cc:01:02:03", "AA-BB-CC-01-02-03", "aabb.cc01.0203", "AABBCC010203", " aa:bb:cc:01:02:03 ")) {
            assertTrue(s, expect.contentEquals(WakeOnLan.parseMac(s)))
        }
        for (s in listOf("", "aa:bb:cc:01:02", "gg:bb:cc:01:02:03", "aa:bb:cc:01:02:03:04")) assertNull(s, WakeOnLan.parseMac(s))
        assertEquals("aa:bb:cc:01:02:03", WakeOnLan.formatMac(expect))
    }

    @Test
    fun magicPacketLayout() {
        val mac = WakeOnLan.parseMac("01:23:45:67:89:ab")!!
        val p = WakeOnLan.magicPacket(mac)
        assertEquals(102, p.size)
        for (i in 0 until 6) assertEquals(0xFF.toByte(), p[i])
        for (rep in 0 until 16) for (i in 0 until 6) assertEquals(mac[i], p[6 + rep * 6 + i])
    }

    @Test
    fun subnetBroadcast() {
        assertEquals("192.168.1.255", WakeOnLan.subnetBroadcast("192.168.1.23", 24))
        assertEquals("10.0.255.255", WakeOnLan.subnetBroadcast("10.0.3.4", 16))
        assertEquals("172.17.0.1", WakeOnLan.subnetBroadcast("172.17.0.1", 32))
        assertNull(WakeOnLan.subnetBroadcast("nas.local", 24))
        assertNull(WakeOnLan.subnetBroadcast("1.2.3.4", 33))
    }
}

class QualityParseTest {
    @Test
    fun legacyLosslessMapsToUltra() {
        assertEquals(RemoteQuality.Ultra, RemoteQuality.parse("Lossless", RemoteQuality.High))
        assertEquals(RemoteQuality.Low, RemoteQuality.parse("Low", RemoteQuality.High))
        assertEquals(RemoteQuality.High, RemoteQuality.parse("", RemoteQuality.High))
        assertEquals(RemoteQuality.Low, RemoteQuality.parse("bogus", RemoteQuality.Low))
        // 顺序即自适应的升降方向
        assertEquals(listOf(RemoteQuality.Low, RemoteQuality.Medium, RemoteQuality.High, RemoteQuality.Ultra), RemoteQuality.entries.toList())
    }
}
