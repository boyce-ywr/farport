package com.ywr.waypoint.core.vnc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

/**
 * 对真实 macOS 屏幕共享（ARD，type 30）的集成测试。没有目标时自动跳过。
 *
 * 目标与凭据**只从仓库外的文件读**：`~/.cache/waypoint-ard/target`（四行：主机、端口、macOS 用户名、密码，600 权限）。
 * 还要设 `WAYPOINT_ARD=1`。输出里不打印用户名和密码。设 `WAYPOINT_ARD_SHOTS=<目录>` 时把帧缓冲存成 PNG。
 */
class MacLiveTest {
    private val target = File(System.getProperty("user.home"), ".cache/waypoint-ard/target")
    private val lines = if (target.isFile) target.readLines().map { it.trim() } else emptyList()
    private val host get() = lines[0]
    private val port get() = lines[1].toInt()

    /** 连的是别人的真 Mac：除了目标文件，还要显式设 `WAYPOINT_ARD=1` 才跑，平时的 `./gradlew test` 不碰它。 */
    private fun reachable(): Boolean = System.getenv("WAYPOINT_ARD") == "1" && lines.size >= 4 && runCatching {
        Socket().use { it.connect(InetSocketAddress(host, port), 1000) }
        true
    }.getOrDefault(false)

    private val jvmImages = ImageDecoder { data, len, w, h, out ->
        val img = ImageIO.read(ByteArrayInputStream(data, 0, len)) ?: return@ImageDecoder false
        if (img.width != w || img.height != h) return@ImageDecoder false
        img.getRGB(0, 0, w, h, out, 0, w)
        true
    }

    private fun session(quality: RfbQuality, shots: File?) {
        val first = CountDownLatch(1)
        var updates = 0
        val clip = StringBuilder()
        val listener = object : RfbListener {
            override fun onUpdate(fb: Framebuffer, dirty: List<Rect>) {
                updates++
                first.countDown()
            }
            override fun onClipboard(text: String) {
                synchronized(clip) { clip.append(text) }
            }
        }
        val client = RfbClient(RfbConfig(host, port, quality, tunnelled = true), StaticCreds(lines[3], lines[2]), listener, jvmImages)
        val t0 = System.nanoTime()
        val info = client.handshake(VncSession.tcp(host, port, 5000))
        val hsMs = (System.nanoTime() - t0) / 1_000_000
        val loop = Thread { runCatching { client.runLoop() }.onFailure { println("[mac] loop: $it") } }.apply { start() }
        assertTrue("首帧超时", first.await(30, TimeUnit.SECONDS))
        val firstMs = (System.nanoTime() - t0) / 1_000_000
        val u0 = updates
        Thread.sleep(5000)
        val fb = client.framebuffer
        val distinct = synchronized(fb.lock) { fb.pixels.asSequence().toSet().size }
        println(
            "[mac] ${quality.name}: ${info.width}x${info.height} v${info.version} sec=${SecurityType.name(info.securityType)} " +
                "服务端像素格式 ${info.serverFormat}；握手 $hsMs ms，首帧 $firstMs ms；5 秒内更新 ${updates - u0} 次；" +
                "编码 ${client.encodingCounts.mapKeys { Encoding.name(it.key) }}；RTT ${client.latencyMs} ms；" +
                "${"%.1f".format(client.updatesPerSecond)} 次/秒、${"%.0f".format(client.kilobytesPerSecond)} KB/s；颜色数 $distinct；剪贴板 ${clip.length} 字",
        )
        assertEquals(SecurityType.ARD, info.securityType)
        assertTrue(distinct > 16)
        if (shots != null) {
            val img = BufferedImage(fb.width, fb.height, BufferedImage.TYPE_INT_RGB)
            synchronized(fb.lock) { img.setRGB(0, 0, fb.width, fb.height, fb.pixels, 0, fb.width) }
            ImageIO.write(img, "png", File(shots, "jvm-${quality.name}.png"))
        }
        client.close()
        loop.join(3000)
    }

    /** 只录服务端发来的头 [limit] 字节（握手 + ServerInit），存到仓库外，用来核对真实报文。 */
    private fun teeSocket(limit: Int, out: File): Socket {
        val ss = java.net.ServerSocket(0)
        Thread {
            ss.use {
                val c = it.accept()
                val s = VncSession.tcp(host, port, 5000)
                val rec = java.io.ByteArrayOutputStream()
                fun pipe(i: java.io.InputStream, o: java.io.OutputStream, tee: Boolean) = Thread {
                    val buf = ByteArray(65536)
                    runCatching {
                        while (true) {
                            val n = i.read(buf)
                            if (n < 0) break
                            if (tee && rec.size() < limit) {
                                rec.write(buf, 0, minOf(n, limit - rec.size()))
                                if (rec.size() >= limit) out.writeBytes(rec.toByteArray())
                            }
                            o.write(buf, 0, n)
                            o.flush()
                        }
                    }
                    runCatching { o.close() }
                }.apply { isDaemon = true; start() }
                pipe(c.getInputStream(), s.getOutputStream(), false)
                pipe(s.getInputStream(), c.getOutputStream(), true)
            }
        }.apply { isDaemon = true }.start()
        return Socket("127.0.0.1", ss.localPort)
    }

    /** 录下真实 macOS 的握手字节（服务端方向，只含公开的 DH 参数与 ServerInit），供 [HandshakeTest] 的真实报文测试取样。 */
    @Test
    fun recordMacHandshake() {
        assumeTrue("macOS 目标不在", reachable())
        val dest = System.getenv("WAYPOINT_ARD_RECORD")?.takeIf { it.isNotBlank() }
        assumeTrue("没设 WAYPOINT_ARD_RECORD", dest != null)
        val out = File(dest!!)
        val first = CountDownLatch(1)
        val client = RfbClient(
            RfbConfig(host, port, RfbQuality.High, tunnelled = true), StaticCreds(lines[3], lines[2]),
            object : RfbListener {
                override fun onUpdate(fb: Framebuffer, dirty: List<Rect>) = first.countDown()
            },
            jvmImages,
        )
        val info = client.handshake(teeSocket(12 + 6 + 4 + 2 * 512 + 4, out))
        val loop = Thread { runCatching { client.runLoop() } }.apply { start() }
        first.await(30, TimeUnit.SECONDS)
        println("[mac] 录了 ${out.length()} B；name=\"${info.name}\"")
        client.close()
        loop.join(3000)
    }

    @Test
    fun liveMacScreenSharing() {
        assumeTrue("macOS 目标不在（~/.cache/waypoint-ard/target）", reachable())
        val shots = System.getenv("WAYPOINT_ARD_SHOTS")?.takeIf { it.isNotBlank() }?.let { File(it).apply { mkdirs() } }
        val qs = (System.getenv("WAYPOINT_ARD_QUALITIES") ?: "High").split(',').map { RfbQuality.valueOf(it.trim()) }
        for (q in qs) session(q, shots)
    }

    private fun shot(fb: Framebuffer, file: File) {
        val img = BufferedImage(fb.width, fb.height, BufferedImage.TYPE_INT_RGB)
        synchronized(fb.lock) { img.setRGB(0, 0, fb.width, fb.height, fb.pixels, 0, fb.width) }
        ImageIO.write(img, "png", file)
    }

    private fun RfbClient.tap(vararg keys: Int) {
        keys.forEach { key(it, true) }
        keys.reversed().forEach { key(it, false) }
    }

    private fun RfbClient.type(s: String) = s.forEach { tap(Keysym.forChar(it.code)) }

    /**
     * 会改 Mac 上的状态（打开文本编辑、打字、改剪贴板），只在 `WAYPOINT_ARD_INPUT=1` 时跑。
     * `WAYPOINT_ARD_STEPS` 逗号分隔选步骤：open（Spotlight 打开文本编辑并新建）、fresh（新建文稿打一行）、type（打字 + 按键→画面延迟）、
     * mouse（双击 `WAYPOINT_ARD_WORD_X/Y` 处的词）、copy（Mac 上全选复制粘贴，看有没有 ServerCutText）、paste（发剪贴板后在 Mac 上粘贴）、
     * mods（Meta/Alt/Super + ← 的落点）、close（点 `WAYPOINT_ARD_CLICK` 处的「删除」，`WAYPOINT_ARD_NEXT=1` 再关下一个窗口）、quit。
     * 结论见 docs/m3-remote.md「真实验证」。每步截图存到 `WAYPOINT_ARD_SHOTS`（含整块 Mac 桌面，**不要提交**）。
     */
    @Test
    fun liveMacInput() {
        assumeTrue("macOS 目标不在", reachable())
        assumeTrue("没设 WAYPOINT_ARD_INPUT=1", System.getenv("WAYPOINT_ARD_INPUT") == "1")
        val shots = File(System.getenv("WAYPOINT_ARD_SHOTS") ?: "build/ard-shots").apply { mkdirs() }
        val clip = java.util.concurrent.LinkedBlockingQueue<String>()
        val lastUpdateRef = java.util.concurrent.atomic.AtomicLong()
        val first = CountDownLatch(1)
        val listener = object : RfbListener {
            override fun onUpdate(fb: Framebuffer, dirty: List<Rect>) {
                lastUpdateRef.set(System.nanoTime())
                first.countDown()
            }
            override fun onClipboard(text: String) {
                clip.offer(text)
            }
        }
        val client = RfbClient(RfbConfig(host, port, RfbQuality.Lossless, tunnelled = true), StaticCreds(lines[3], lines[2]), listener, jvmImages)
        client.handshake(VncSession.tcp(host, port, 5000))
        val loop = Thread { runCatching { client.runLoop() }.onFailure { println("[mac] loop: $it") } }.apply { start() }
        assertTrue(first.await(30, TimeUnit.SECONDS))
        // Mac 登录后约 2 秒内的输入会被丢掉
        Thread.sleep(3000)
        val fb = client.framebuffer
        val step = (System.getenv("WAYPOINT_ARD_STEPS") ?: "open,type").split(',')
        if ("open" in step) {
            client.tap(Keysym.SUPER_L, ' '.code)
            Thread.sleep(1200)
            client.type("TextEdit")
            Thread.sleep(1500)
            client.tap(Keysym.RETURN)
            Thread.sleep(3000)
            client.tap(Keysym.SUPER_L, 'n'.code)
            Thread.sleep(2000)
            shot(fb, File(shots, "step-open.png"))
        }
        if ("fresh" in step) {
            client.tap(Keysym.SUPER_L, 'n'.code); Thread.sleep(1500)
            client.type("copy-on-mac"); Thread.sleep(300)
        }
        if ("type" in step) {
            // 输入延迟：按一个键到收到下一次画面更新
            val lat = mutableListOf<Long>()
            for (c in "Waypoint ARD 123") {
                val before = System.nanoTime()
                lastUpdateRef.set(0L)
                client.tap(Keysym.forChar(c.code))
                val deadline = before + 2_000_000_000L
                while (lastUpdateRef.get() == 0L && System.nanoTime() < deadline) Thread.sleep(2)
                lastUpdateRef.get().takeIf { it != 0L }?.let { lat += (it - before) / 1_000_000 }
                Thread.sleep(150)
            }
            client.tap(Keysym.RETURN)
            Thread.sleep(1000)
            println("[mac] 按键→画面更新(ms)：${lat.sorted()}，中位 ${lat.sorted().getOrNull(lat.size / 2)}")
            shot(fb, File(shots, "step-type.png"))
        }
        if ("mouse" in step) {
            // 双击第一行的第一个词，应当被选中（高亮）
            val x = (System.getenv("WAYPOINT_ARD_WORD_X") ?: "0").toInt()
            val y = (System.getenv("WAYPOINT_ARD_WORD_Y") ?: "0").toInt()
            if (x > 0) {
                client.pointer(x, y, 0); Thread.sleep(100)
                client.pointer(x, y, 1); client.pointer(x, y, 0); Thread.sleep(60)
                client.pointer(x, y, 1); client.pointer(x, y, 0)
                Thread.sleep(800)
                shot(fb, File(shots, "step-mouse.png"))
            }
        }
        if ("copy" in step) {
            // 只用远端快捷键：全选 → 复制 → 行尾换行 → 粘贴（看远端剪贴板本身是否工作、以及是否发 ServerCutText）
            clip.clear()
            client.tap(Keysym.SUPER_L, 'a'.code); Thread.sleep(500)
            client.tap(Keysym.SUPER_L, 'c'.code); Thread.sleep(1500)
            client.tap(Keysym.SUPER_L, Keysym.DOWN); Thread.sleep(200)
            client.tap(Keysym.RETURN)
            client.tap(Keysym.SUPER_L, 'v'.code); Thread.sleep(1500)
            println("[mac] copy：ServerCutText=${clip.poll(4, TimeUnit.SECONDS)?.let { "\"$it\"" } ?: "无"}")
            shot(fb, File(shots, "step-copy.png"))
        }
        if ("paste" in step) {
            // 修复后对 Mac 不再发 ClientCutText：粘贴出来的应当仍是 Mac 自己剪贴板里的内容（修复前是空的）
            client.clipboard(System.getenv("WAYPOINT_ARD_CLIP") ?: "from-waypoint-clip-42")
            Thread.sleep(1500)
            client.tap(Keysym.SUPER_L, Keysym.DOWN); Thread.sleep(200)
            client.tap(Keysym.RETURN)
            client.tap(Keysym.SUPER_L, 'v'.code); Thread.sleep(1500)
            shot(fb, File(shots, "step-paste.png"))
        }
        if ("mods" in step) {
            // 修饰键映射：Option+← 按词左移，Command+← 到行首。每行打一个数字标出光标落点。
            val mods = listOf("Meta_L" to Keysym.META_L, "Alt_L" to Keysym.ALT_L, "Super_L" to Keysym.SUPER_L)
            client.tap(Keysym.ESCAPE)
            client.tap(Keysym.SUPER_L, Keysym.DOWN); client.tap(Keysym.RETURN)
            for ((i, m) in mods.withIndex()) {
                client.type("one two three"); Thread.sleep(300)
                client.tap(m.second, Keysym.LEFT); Thread.sleep(300)
                client.type("${i + 1}"); Thread.sleep(300)
                client.tap(Keysym.SUPER_L, Keysym.RIGHT); client.tap(Keysym.RETURN)
                println("[mac] 第 ${i + 1} 行：${m.first}+Left")
            }
            Thread.sleep(800)
            shot(fb, File(shots, "step-mods.png"))
        }
        if ("close" in step) {
            // 收尾：关掉测试用的文本编辑窗口（Command+W 后的「是否保留」对话框，Command+Delete = 删除）
            // 先点对话框里的「删除」（坐标由上一轮截图给出；焦点在文件名输入框里，键盘快捷键会被输入框吃掉）
            System.getenv("WAYPOINT_ARD_CLICK")?.split(',')?.map { it.trim().toInt() }?.let { (x, y) ->
                client.pointer(x, y, 0); Thread.sleep(150)
                client.pointer(x, y, 1); Thread.sleep(80); client.pointer(x, y, 0); Thread.sleep(1500)
            }
            if (System.getenv("WAYPOINT_ARD_NEXT") == "1") {
                client.tap(Keysym.SUPER_L, 'w'.code); Thread.sleep(1500)
            }
            shot(fb, File(shots, "step-close.png"))
        }
        if ("quit" in step) {
            // 文本编辑没有窗口了以后退出它
            client.tap(Keysym.SUPER_L, 'q'.code); Thread.sleep(1500)
            shot(fb, File(shots, "step-quit.png"))
        }
        println("[mac] RTT ${client.latencyMs} ms；编码 ${client.encodingCounts.mapKeys { Encoding.name(it.key) }}")
        client.close()
        loop.join(3000)
    }
}
