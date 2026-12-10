package com.ywr.farport.core.vnc

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 握手之后的消息循环：多矩形更新、LastRect、改尺寸、响铃、剪贴板，以及客户端发出去的键鼠报文。 */
class ClientFlowTest {
    @Test
    fun messagesBothWays() {
        val gotInput = CountDownLatch(1)
        val listener = object : RfbListener {
            val dirty = mutableListOf<Rect>()
            var resized = 0
            var bell = 0
            var clip = ""
            val updated = CountDownLatch(2)
            override fun onResize(fb: Framebuffer) { resized++ }
            override fun onUpdate(fb: Framebuffer, dirty: List<Rect>) {
                this.dirty += dirty
                updated.countDown()
            }
            override fun onBell() { bell++ }
            override fun onClipboard(text: String) { clip = text }
        }
        val server = FakeRfbServer { c ->
            c.send("RFB 003.008\n".toByteArray()); c.bytes(12)
            c.send(1, SecurityType.NONE); c.u8()
            c.send(RfbMessage().s32(0).toByteArray()); c.u8()
            c.serverInit(16, 16)
            val encs = c.readClientSetup()
            assertTrue(Encoding.TIGHT in encs && Encoding.ZRLE in encs && Encoding.LAST_RECT in encs)

            // 更新 1：两个 Raw 矩形 + LastRect（头里的矩形数写 0xFFFF）+ 后面不该被读的垃圾
            val m = RfbMessage().u8(0).pad(1).u16(0xFFFF)
            m.u16(0).u16(0).u16(2).u16(1).s32(Encoding.RAW)
            repeat(2) { m.u8(0xFF).u8(0).u8(0).u8(0) }
            m.u16(4).u16(4).u16(1).u16(1).s32(Encoding.RAW)
            m.u8(0).u8(0xFF).u8(0).u8(0)
            m.u16(0).u16(0).u16(0).u16(0).s32(Encoding.LAST_RECT)
            // 响铃 + 剪贴板
            m.u8(2)
            val text = "hello\r\nworld".toByteArray()
            m.u8(3).pad(3).s32(text.size).bytes(text)
            // 更新 2：桌面变成 32×20，再画一个 CopyRect
            m.u8(0).pad(1).u16(2)
            m.u16(0).u16(0).u16(32).u16(20).s32(Encoding.DESKTOP_SIZE)
            m.u16(10).u16(10).u16(1).u16(1).s32(Encoding.COPY_RECT).u16(4).u16(4)
            c.send(m.toByteArray())

            // 客户端每处理完一次更新就发增量请求；读到键鼠报文为止
            val seen = mutableListOf<ByteArray>()
            while (seen.size < 7) {
                when (val t = c.u8()) {
                    3 -> c.bytes(9)
                    4 -> seen += byteArrayOf(4) + c.bytes(7)
                    5 -> seen += byteArrayOf(5) + c.bytes(5)
                    6 -> { c.bytes(3); seen += c.bytes(c.s32()) }
                    else -> error("意外的客户端消息 $t")
                }
            }
            assertArrayEquals(RfbMessages.pointer(5, 6, 1), seen[0])
            // 两格向下滚：按钮 5 按下 / 抬起 × 2
            for (i in 0 until 2) {
                assertArrayEquals(RfbMessages.pointer(5, 6, 16), seen[1 + 2 * i])
                assertArrayEquals(RfbMessages.pointer(5, 6, 0), seen[2 + 2 * i])
            }
            assertArrayEquals(RfbMessages.key(Keysym.RETURN, true), seen[5])
            assertEquals("a?b", String(seen[6], Charsets.ISO_8859_1))
            gotInput.countDown()
        }
        server.use { s ->
            val client = RfbClient(RfbConfig("127.0.0.1", 0), StaticCreds(), listener)
            client.handshake(s.connect())
            val loop = Thread { runCatching { client.runLoop() } }.apply { start() }
            assertTrue(listener.updated.await(5, TimeUnit.SECONDS))
            assertEquals(32, client.framebuffer.width)
            assertEquals(0xFF00FF00.toInt(), client.framebuffer.pixel(10, 10))
            assertEquals(0xFF0000FF.toInt(), client.framebuffer.pixel(0, 0)) // 线上字节 FF 00 00 00 = 小端 BGRX 的蓝色
            assertEquals(1, listener.resized)
            assertEquals(1, listener.bell)
            assertEquals("hello\nworld", listener.clip)
            client.pointer(5, 6, 1)
            client.wheel(5, 6, 16, 2)
            client.key(Keysym.RETURN, true)
            client.clipboard("a中b")
            assertTrue(gotInput.await(5, TimeUnit.SECONDS))
            s.await()
            client.close()
            loop.join(2000)
        }
    }

    /**
     * macOS（`RFB 003.889`）的两处特殊行为：本机 Alt 改发 Meta（= Option），Win/Super 不变（= Command）；
     * 剪贴板一律不发（真机上 ClientCutText 会把 Mac 的剪贴板清空）。
     */
    @Test
    fun appleServerQuirks() {
        val done = CountDownLatch(1)
        val server = FakeRfbServer { c ->
            c.send("RFB 003.889\n".toByteArray()); c.bytes(12)
            c.send(1, SecurityType.NONE); c.u8()
            c.send(RfbMessage().s32(0).toByteArray()); c.u8()
            c.serverInit(16, 16, "")
            c.readClientSetup()
            val seen = mutableListOf<ByteArray>()
            while (seen.size < 4) {
                when (val t = c.u8()) {
                    3 -> c.bytes(9)
                    4 -> seen += byteArrayOf(4) + c.bytes(7)
                    6 -> error("不该给 Mac 发 ClientCutText")
                    else -> error("意外的客户端消息 $t")
                }
            }
            assertArrayEquals(RfbMessages.key(Keysym.META_L, true), seen[0])
            assertArrayEquals(RfbMessages.key(Keysym.META_R, false), seen[1])
            assertArrayEquals(RfbMessages.key(Keysym.SUPER_L, true), seen[2])
            assertArrayEquals(RfbMessages.key('a'.code, true), seen[3])
            done.countDown()
        }
        server.use { s ->
            val client = RfbClient(RfbConfig("127.0.0.1", 0), StaticCreds(), RecordingListener())
            val info = client.handshake(s.connect())
            assertTrue(info.apple)
            assertTrue(!client.clipboardSupported)
            val loop = Thread { runCatching { client.runLoop() } }.apply { start() }
            client.key(Keysym.ALT_L, true)
            client.clipboard("不该发出去")
            client.key(Keysym.ALT_R, false)
            client.key(Keysym.SUPER_L, true)
            client.key('a'.code, true)
            assertTrue(done.await(5, TimeUnit.SECONDS))
            s.await()
            client.close()
            loop.join(2000)
        }
    }

    @Test
    fun nonAppleServerKeepsAltAndClipboard() {
        assertEquals(Keysym.META_L, RfbClient.appleKeysym(Keysym.ALT_L))
        assertEquals(Keysym.CONTROL_L, RfbClient.appleKeysym(Keysym.CONTROL_L))
        assertTrue(!RfbServerInfo("3.008", 1, "", 1, 1, PixelFormat.ARGB32).apple)
        assertTrue(RfbServerInfo("3.889", 30, "", 1, 1, PixelFormat.ARGB32).apple)
    }

    @Test
    fun clientMessageBytes() {
        assertArrayEquals(byteArrayOf(3, 1, 0, 1, 0, 2, 0x07, 0x80.toByte(), 0x04, 0x38), RfbMessages.updateRequest(true, 1, 2, 1920, 1080))
        assertArrayEquals(byteArrayOf(5, 4, 0x01, 0x00, 0x00, 0x10), RfbMessages.pointer(256, 16, 4))
        // 滚轮一批 = 按下 / 抬起交替，首尾相接
        assertArrayEquals(
            RfbMessages.pointer(3, 4, 8) + RfbMessages.pointer(3, 4, 0) + RfbMessages.pointer(3, 4, 8) + RfbMessages.pointer(3, 4, 0),
            RfbMessages.wheel(3, 4, 8, 2),
        )
        assertEquals(0, RfbMessages.wheel(3, 4, 16, 0).size)
        assertArrayEquals(byteArrayOf(4, 0, 0, 0, 0, 0, 0xFF.toByte(), 0x0D), RfbMessages.key(Keysym.RETURN, false))
        val enc = RfbMessages.setEncodings(intArrayOf(Encoding.TIGHT, Encoding.CURSOR))
        assertArrayEquals(byteArrayOf(2, 0, 0, 2, 0, 0, 0, 7, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x11), enc)
        val pf = RfbMessages.setPixelFormat(PixelFormat.ARGB32)
        assertArrayEquals(byteArrayOf(0, 0, 0, 0, 32, 24, 0, 1, 0, 255.toByte(), 0, 255.toByte(), 0, 255.toByte(), 16, 8, 0, 0, 0, 0), pf)
    }

    @Test
    fun encodingPreferenceByQuality() {
        val lossless = RfbClient.encodingsFor(RfbQuality.Lossless).toList()
        assertEquals(Encoding.ZRLE, lossless[1])
        assertTrue(lossless.none { it in Encoding.JPEG_QUALITY_0..Encoding.JPEG_QUALITY_0 + 9 })
        val low = RfbClient.encodingsFor(RfbQuality.Low).toList()
        assertEquals(Encoding.TIGHT, low[1])
        assertTrue(Encoding.JPEG_QUALITY_0 + 3 in low)
        assertTrue(Encoding.COMPRESS_LEVEL_0 + 9 in low)
    }

    @Test
    fun keysymForChars() {
        assertEquals('a'.code, Keysym.forChar('a'.code))
        assertEquals(0xE9, Keysym.forChar('é'.code))
        assertEquals(0x01004E2D, Keysym.forChar('中'.code))
        assertEquals(Keysym.RETURN, Keysym.forChar('\n'.code))
    }
}
