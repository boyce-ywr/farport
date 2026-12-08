package com.ywr.waypoint.core.vnc

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** v2 新增：握手里程碑、在线换画质（改像素格式不重连）、多显示器布局、帧率上限。 */
class LiveSessionTest {
    /** 读一个 FramebufferUpdateRequest（类型字节已读），跳过 1×1 的 RTT 探测；返回是否增量。 */
    private fun FakeRfbServer.Conn.request(): Boolean {
        while (true) {
            val inc = u8() == 1
            u16(); u16()
            val w = u16()
            val h = u16()
            if (!inc && w == 1 && h == 1) {
                check(u8() == 3) { "期望 FramebufferUpdateRequest" }
                continue
            }
            return inc
        }
    }

    private class Listener : RfbListener {
        val phases: MutableList<RfbPhase> = Collections.synchronizedList(mutableListOf())
        val updates = CountDownLatch(2)
        override fun onPhase(phase: RfbPhase) { phases += phase }
        override fun onUpdate(fb: Framebuffer, dirty: List<Rect>) { updates.countDown() }
    }

    @Test
    fun liveQualitySwitchChangesPixelFormatWithoutReconnect() {
        val listener = Listener()
        val switched = CountDownLatch(1)
        val requests = Collections.synchronizedList(mutableListOf<Boolean>())
        val server = FakeRfbServer { c ->
            c.send("RFB 003.008\n".toByteArray()); c.bytes(12)
            c.send(1, SecurityType.NONE); c.u8()
            c.send(RfbMessage().s32(0).toByteArray()); c.u8()
            c.serverInit(8, 4)
            c.readClientSetup()
            // 更新 1（32 位）：一个红点 + 两块显示器的布局
            val m = RfbMessage().u8(0).pad(1).u16(2)
            m.u16(0).u16(0).u16(1).u16(1).s32(Encoding.RAW).u8(0).u8(0).u8(0xFF).u8(0)
            m.u16(0).u16(0).u16(8).u16(4).s32(Encoding.EXTENDED_DESKTOP_SIZE).u8(2).pad(3)
            m.s32(1).u16(0).u16(0).u16(4).u16(4).s32(0)
            m.s32(2).u16(4).u16(0).u16(4).u16(4).s32(0)
            c.send(m.toByteArray())
            // 客户端在下一次请求之前：SetPixelFormat(RGB565) + SetEncodings + 非增量整屏请求
            check(c.u8() == 0) { "期望 SetPixelFormat" }
            c.bytes(3)
            val fmt = c.bytes(16)
            val expect = RfbMessage().also { PixelFormat.RGB565.write(it) }.toByteArray()
            assertArrayEquals(expect, fmt)
            check(c.u8() == 2) { "期望 SetEncodings" }
            c.u8()
            val encs = IntArray(c.u16()) { c.s32() }
            assertTrue(Encoding.JPEG_QUALITY_0 + 3 in encs)
            check(c.u8() == 3)
            requests += c.request()
            switched.countDown()
            // 更新 2（16 位）：绿色像素 0x07E0，小端
            val m2 = RfbMessage().u8(0).pad(1).u16(1)
            m2.u16(1).u16(0).u16(1).u16(1).s32(Encoding.RAW).u8(0xE0).u8(0x07)
            c.send(m2.toByteArray())
            // 之后照常是增量请求
            check(c.u8() == 3)
            requests += c.request()
        }
        server.use { s ->
            val client = RfbClient(RfbConfig("127.0.0.1", 0, RfbQuality.High), StaticCreds(), listener)
            client.handshake(s.connect())
            client.setQuality(RfbQuality.Low)
            val loop = Thread { runCatching { client.runLoop() } }.apply { start() }
            assertTrue(switched.await(5, TimeUnit.SECONDS))
            assertTrue(listener.updates.await(5, TimeUnit.SECONDS))
            s.await()
            assertEquals(RfbQuality.Low, client.quality)
            assertEquals(0xFFFF0000.toInt(), client.framebuffer.pixel(0, 0))
            assertEquals(0xFF00FF00.toInt(), client.framebuffer.pixel(1, 0))
            assertEquals(listOf(false, true), requests.toList())
            assertEquals(listOf(Rect(0, 0, 4, 4), Rect(4, 0, 4, 4)), client.screens)
            assertEquals(listOf(RfbPhase.Auth, RfbPhase.Init, RfbPhase.FirstUpdate), listener.phases.toList())
            assertEquals(SecurityType.NONE, client.securityType)
            assertTrue(client.decodeMs >= 0f)
            client.close()
            loop.join(2000)
        }
    }

    @Test
    fun frameRateCapSpacesRequests() {
        val times = Collections.synchronizedList(mutableListOf<Long>())
        val server = FakeRfbServer { c ->
            c.send("RFB 003.008\n".toByteArray()); c.bytes(12)
            c.send(1, SecurityType.NONE); c.u8()
            c.send(RfbMessage().s32(0).toByteArray()); c.u8()
            c.serverInit(4, 4)
            c.readClientSetup()
            // 连发 4 次空更新，每次都等客户端的下一次请求
            repeat(4) {
                c.send(RfbMessage().u8(0).pad(1).u16(0).toByteArray())
                check(c.u8() == 3)
                c.request()
                times += System.nanoTime()
            }
        }
        server.use { s ->
            val client = RfbClient(RfbConfig("127.0.0.1", 0), StaticCreds(), Listener())
            client.minFrameIntervalMs = 100
            client.handshake(s.connect())
            val loop = Thread { runCatching { client.runLoop() } }.apply { start() }
            s.await()
            val gaps = times.zipWithNext { a, b -> (b - a) / 1_000_000 }
            assertTrue("请求间隔 $gaps 应 ≥ ~100 ms", gaps.all { it >= 90 })
            client.close()
            loop.join(2000)
        }
    }

    @Test
    fun authFailureCarriesKind() {
        val server = FakeRfbServer { c ->
            c.send("RFB 003.008\n".toByteArray()); c.bytes(12)
            c.send(1, SecurityType.VNC_AUTH); c.u8()
            c.send(ByteArray(16)); c.bytes(16)
            val reason = "Authentication failed".toByteArray()
            c.send(RfbMessage().s32(1).s32(reason.size).bytes(reason).toByteArray())
        }
        server.use { s ->
            val client = RfbClient(RfbConfig("127.0.0.1", 0), StaticCreds(password = "x"), Listener())
            val e = runCatching { client.handshake(s.connect()) }.exceptionOrNull()
            assertTrue(e is RfbAuthException)
            assertEquals(RfbAuthException.Kind.Rejected, (e as RfbAuthException).kind)
            assertEquals(SecurityType.VNC_AUTH, client.securityType)
        }
    }
}
