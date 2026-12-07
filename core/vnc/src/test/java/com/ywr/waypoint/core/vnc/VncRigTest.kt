package com.ywr.waypoint.core.vnc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

/**
 * 对本机真实 VNC 服务端（TigerVNC，`tools/m3_rig.sh start` 起在 172.17.0.1:5921）的集成测试。
 * 靶机不在时自动跳过——不影响离线单测；在时顺便验证 ZRLE / Tight JPEG / 键鼠往返。
 *
 * 设 `WAYPOINT_RECORD=<目录>` 时会把服务端发来的字节录下来（`rfb-<画质>.bin` + 期望的帧缓冲摘要），
 * 供 [RecordedSessionTest] 离线回放。
 */
class VncRigTest {
    private val host = System.getenv("WAYPOINT_VNC_HOST") ?: "172.17.0.1"
    private val port = (System.getenv("WAYPOINT_VNC_PORT") ?: "5921").toInt()
    private val secret = File(System.getProperty("user.home"), ".cache/waypoint-rig/vnc/secret")

    private fun reachable(): Boolean = secret.isFile && runCatching {
        Socket().use { it.connect(InetSocketAddress(host, port), 500) }
        true
    }.getOrDefault(false)

    private val jvmImages = ImageDecoder { data, len, w, h, out ->
        val img = ImageIO.read(ByteArrayInputStream(data, 0, len)) ?: return@ImageDecoder false
        if (img.width != w || img.height != h) return@ImageDecoder false
        img.getRGB(0, 0, w, h, out, 0, w)
        true
    }

    /** 透明转发并把服务端 → 客户端的字节录下来。 */
    private class Recorder(private val target: InetSocketAddress, private val out: OutputStream) : AutoCloseable {
        val server = ServerSocket(0)
        @Volatile var serverBytes = 0L

        init {
            Thread {
                runCatching {
                    val c = server.accept()
                    val s = Socket().apply { connect(target, 2000) }
                    pipe(c.getInputStream(), s.getOutputStream(), null)
                    pipe(s.getInputStream(), c.getOutputStream(), out)
                }
            }.apply { isDaemon = true }.start()
        }

        private fun pipe(i: InputStream, o: OutputStream, tee: OutputStream?) {
            Thread {
                val buf = ByteArray(65536)
                runCatching {
                    while (true) {
                        val n = i.read(buf)
                        if (n < 0) break
                        tee?.let { synchronized(it) { it.write(buf, 0, n) } }
                        serverBytes += if (tee != null) n else 0
                        o.write(buf, 0, n)
                        o.flush()
                    }
                }
                runCatching { o.close() }
            }.apply { isDaemon = true }.start()
        }

        override fun close() = server.close()
    }

    private fun session(quality: RfbQuality, record: File?) {
        val pw = secret.readText().trim()
        val first = CountDownLatch(1)
        var frames = 0
        val listener = object : RfbListener {
            override fun onUpdate(fb: Framebuffer, dirty: List<Rect>) {
                frames++
                first.countDown()
            }
        }
        val rec = record?.let { Recorder(InetSocketAddress(host, port), FileOutputStream(File(it, "rfb-${quality.name}.bin"))) }
        val client = RfbClient(RfbConfig(host, port, quality), StaticCreds(pw), listener, jvmImages)
        val t0 = System.nanoTime()
        val sock = if (rec != null) Socket("127.0.0.1", rec.server.localPort) else VncSession.tcp(host, port, 2000)
        val info = client.handshake(sock)
        val loop = Thread { runCatching { client.runLoop() } }.apply { start() }
        assertTrue("首帧超时", first.await(10, TimeUnit.SECONDS))
        val firstMs = (System.nanoTime() - t0) / 1_000_000
        // 往远端 xterm 里点一下、敲几个键，等它回显（增量更新）
        client.pointer(200, 200, 1)
        client.pointer(200, 200, 0)
        for (c in "echo waypoint\n") {
            client.key(Keysym.forChar(c.code), true)
            client.key(Keysym.forChar(c.code), false)
        }
        Thread.sleep(1500)
        val fb = client.framebuffer
        val distinct = synchronized(fb.lock) { fb.pixels.asSequence().take(200_000).toSet().size }
        println(
            "[rig] ${quality.name}: ${info.width}x${info.height} \"${info.name}\" v${info.version} sec=${SecurityType.name(info.securityType)} " +
                "首帧 ${firstMs} ms，更新 $frames 次，编码 ${client.encodingCounts.mapKeys { Encoding.name(it.key) }}，" +
                "延迟 ${client.latencyMs} ms，颜色数(前 20 万像素) $distinct",
        )
        assertEquals(1920, info.width)
        assertTrue(distinct > 3)
        client.close()
        loop.join(2000)
        rec?.close()
        if (record != null) {
            Thread.sleep(300)
            val bin = File(record, "rfb-${quality.name}.bin")
            val replayed = RecordedSessionTest.replay(bin.readBytes(), quality, pw, jvmImages)
            File(record, "rfb-${quality.name}.sha256").writeText(replayed.digest + "\n")
            println("[rig] 录制 ${bin.length()} B；回放摘要 ${replayed.digest.take(12)}，实时摘要 ${digest(fb.pixels).take(12)}")
        }
    }

    private fun digest(p: IntArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        val b = java.nio.ByteBuffer.allocate(p.size * 4)
        b.asIntBuffer().put(p)
        return md.digest(b.array()).joinToString("") { "%02x".format(it) }
    }

    @Test
    fun liveTigerVnc() {
        assumeTrue("VNC 靶机不在（tools/m3_rig.sh start）", reachable())
        val record = System.getenv("WAYPOINT_RECORD")?.takeIf { it.isNotBlank() }?.let { File(it).apply { mkdirs() } }
        println("[rig] record=$record host=$host:$port")
        for (q in listOf(RfbQuality.Lossless, RfbQuality.High, RfbQuality.Low)) session(q, record)
    }
}
