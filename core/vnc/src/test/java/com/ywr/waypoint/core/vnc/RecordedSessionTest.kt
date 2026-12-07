package com.ywr.waypoint.core.vnc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import javax.imageio.ImageIO

/**
 * 离线回放：`src/test/resources/rfb/` 里是从真实 TigerVNC 1.15（1920×1080，twm + xterm + xclock + xeyes）
 * 录下来的服务端字节流（见 [VncRigTest]）。回放给客户端，核对能完整解析、用到了预期的编码、帧缓冲摘要不变。
 */
class RecordedSessionTest {
    private val jvmImages = ImageDecoder { data, len, w, h, out ->
        val img = ImageIO.read(ByteArrayInputStream(data, 0, len)) ?: return@ImageDecoder false
        if (img.width != w || img.height != h) return@ImageDecoder false
        img.getRGB(0, 0, w, h, out, 0, w)
        true
    }

    class Replayed(val client: RfbClient, val info: RfbServerInfo, val digest: String)

    companion object {
        fun digest(p: IntArray): String {
            val b = java.nio.ByteBuffer.allocate(p.size * 4)
            b.asIntBuffer().put(p)
            return MessageDigest.getInstance("SHA-256").digest(b.array()).joinToString("") { "%02x".format(it) }
        }

        /** 把 [recorded] 原样喂给一个新客户端，读完为止；客户端发来的一律读掉丢弃。 */
        fun replay(recorded: ByteArray, quality: RfbQuality, password: String, images: ImageDecoder?): Replayed {
            val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
            Thread {
                server.accept().use { s ->
                    Thread { runCatching { s.getInputStream().copyTo(java.io.OutputStream.nullOutputStream()) } }
                        .apply { isDaemon = true }.start()
                    s.getOutputStream().write(recorded)
                    s.getOutputStream().flush()
                    s.shutdownOutput()
                    Thread.sleep(300)
                }
            }.apply { isDaemon = true }.start()
            val client = RfbClient(RfbConfig("127.0.0.1", server.localPort, quality), StaticCreds(password), object : RfbListener {
                override fun onUpdate(fb: Framebuffer, dirty: List<Rect>) {}
            }, images)
            val info = client.handshake(Socket(InetAddress.getLoopbackAddress(), server.localPort))
            // 流读完会以 EOF 结束：这是预期的
            runCatching { client.runLoop() }
            server.close()
            return Replayed(client, info, digest(client.framebuffer.pixels))
        }
    }

    private fun check(quality: RfbQuality, expectEncoding: Int) {
        val bytes = javaClass.getResourceAsStream("/rfb/rfb-${quality.name}.bin")!!.readBytes()
        val expected = javaClass.getResourceAsStream("/rfb/rfb-${quality.name}.sha256")!!.reader().readText().trim()
        // 录制时的密码与回放无关：服务端字节里只有挑战，没有校验
        val r = replay(bytes, quality, "whatever", jvmImages)
        assertEquals(1920, r.info.width)
        assertEquals(1080, r.info.height)
        assertEquals(SecurityType.VNC_AUTH, r.info.securityType)
        assertTrue("应当用到 ${Encoding.name(expectEncoding)}：${r.client.encodingCounts}", (r.client.encodingCounts[expectEncoding] ?: 0) > 0)
        assertEquals(expected, r.digest)
    }

    @Test fun losslessUsesZrle() = check(RfbQuality.Lossless, Encoding.ZRLE)

    @Test fun highUsesTight() = check(RfbQuality.High, Encoding.TIGHT)

    @Test fun lowUsesTightIn16Bit() = check(RfbQuality.Low, Encoding.TIGHT)
}
