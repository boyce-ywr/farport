package com.ywr.farport.core.vnc

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * 滚轮在真实 macOS 屏幕共享上「一格滚多少、多久上屏」的探针（`tools/vnc/scroll-bench.sh` 调它）。没有目标时自动跳过。
 *
 * 目标与凭据同 [MacLiveTest]：只从仓库外的 `~/.cache/waypoint-ard/target` 读，且要 `WAYPOINT_ARD=1` 与 `WAYPOINT_ARD_SCROLL=1`。
 * 它会在 Mac 上**指针悬停处来回滚动**（不点击；[macStep] 才会按键），所以先让 Mac 前台停在一个够长的页面上，
 * 指针位置用 `WAYPOINT_ARD_SCROLL_AT=x,y`（默认屏幕中心）。
 *
 * 每条结果一行 `[scroll] …`，脚本据此出表：
 * - `notch`：一次发 n 格（`WAYPOINT_ARD_NOTCHES`），量内容滚了几像素、第一次位移上屏耗时
 * - `stream`：模拟一次手指滑动（`WAYPOINT_ARD_RATE` 次/秒、每次 `WAYPOINT_ARD_PER` 格、持续 `WAYPOINT_ARD_DUR` 毫秒），
 *   量「这批格数发出 → 画面滚到对应位移」的滞后
 * - `WAYPOINT_ARD_KICK` = move | same | none：一批滚轮之后补不补一个指针事件（move = 原地晃 1 像素）
 */
class MacScrollProbe {
    private val target = File(System.getProperty("user.home"), ".cache/waypoint-ard/target")
    private val lines = if (target.isFile) target.readLines().map { it.trim() } else emptyList()

    private fun reachable(): Boolean = System.getenv("WAYPOINT_ARD") == "1" && System.getenv("WAYPOINT_ARD_SCROLL") == "1" &&
        lines.size >= 4 && runCatching {
            Socket().use { it.connect(InetSocketAddress(lines[0], lines[1].toInt()), 1000) }
            true
        }.getOrDefault(false)

    /** 一次更新到达的时间与那一刻滚动区的灰度快照。 */
    private class Snap(val t: Long, val g: IntArray)

    private lateinit var client: RfbClient
    private val snaps = LinkedBlockingQueue<Snap>()
    @Volatile private var bx1 = 0
    private var bx0 = 0
    private var by0 = 0
    private var by1 = 0
    private var px = 0
    private var py = 0
    private val kick = System.getenv("WAYPOINT_ARD_KICK") ?: "move"

    private fun env(name: String, def: String) = System.getenv(name)?.takeIf { it.isNotBlank() } ?: def

    private fun band(fb: Framebuffer): IntArray {
        val w = (bx1 - bx0) / STEP_X
        val out = IntArray(w * (by1 - by0))
        var k = 0
        for (y in by0 until by1) {
            val row = y * fb.width
            var x = bx0
            repeat(w) {
                val p = fb.pixels[row + x]
                out[k++] = ((p shr 16 and 0xFF) * 3 + (p shr 8 and 0xFF) * 6 + (p and 0xFF)) / 10
                x += STEP_X
            }
        }
        return out
    }

    /** b 相对 a 内容上移了多少行（正 = 内容上移 = 页面往下滚）。 */
    private fun shift(a: IntArray, b: IntArray, maxShift: Int = 300): Int {
        if (a.contentEquals(b)) return 0
        val w = (bx1 - bx0) / STEP_X
        val h = by1 - by0
        var best = 0
        var bestScore = Double.MAX_VALUE
        for (s in -maxShift..maxShift) {
            var sum = 0L
            var n = 0
            var y = maxOf(0, -s)
            val yEnd = minOf(h, h - s)
            while (y < yEnd) {
                val ra = (y + s) * w
                val rb = y * w
                var x = 0
                while (x < w) {
                    sum += abs(a[ra + x] - b[rb + x])
                    x += 2
                }
                n += (w + 1) / 2
                y += 2
            }
            val score = sum.toDouble() / n
            if (score < bestScore - 1e-9) {
                bestScore = score
                best = s
            }
        }
        return best
    }

    /** RFB 滚轮：按钮 4/5 按下再抬起，一格一对。[n] > 0 = 按钮 4。 */
    private fun wheel(n: Int) {
        val bit = if (n > 0) 1 shl 3 else 1 shl 4
        repeat(abs(n)) {
            client.pointer(px, py, bit)
            client.pointer(px, py, 0)
        }
    }

    private fun kick() {
        when (kick) {
            "move" -> {
                client.pointer(px + 1, py, 0)
                client.pointer(px, py, 0)
            }
            "same" -> client.pointer(px, py, 0)
        }
    }

    /**
     * 收集更新直到画面在滚动区里停稳（[quietMs] 内没有变化），按相邻快照的位移累加。
     * 返回 (时间, 累计位移) 序列；累计位移相对 [base]。
     */
    private fun track(base: IntArray, quietMs: Long, maxMs: Long): List<Pair<Long, Int>> {
        val out = ArrayList<Pair<Long, Int>>()
        val end = System.nanoTime() + maxMs * 1_000_000
        var lastChange = System.nanoTime()
        var prev = base
        var acc = 0
        while (System.nanoTime() < end) {
            val s = snaps.poll(20, TimeUnit.MILLISECONDS)
            if (s != null && !s.g.contentEquals(prev)) {
                acc += shift(prev, s.g)
                prev = s.g
                lastChange = s.t
                out += s.t to acc
            }
            if (System.nanoTime() - lastChange > quietMs * 1_000_000) break
        }
        return out
    }

    private fun baseline(): IntArray {
        Thread.sleep(150)
        snaps.clear()
        val fb = client.framebuffer
        return synchronized(fb.lock) { band(fb) }
    }

    private fun ms(ns: Long) = "%.0f".format(ns / 1e6)

    private fun connect(quality: RfbQuality): RfbServerInfo {
        val first = CountDownLatch(1)
        val listener = object : RfbListener {
            override fun onUpdate(fb: Framebuffer, dirty: List<Rect>) {
                if (bx1 > 0) snaps.offer(Snap(System.nanoTime(), band(fb)))
                first.countDown()
            }
        }
        client = RfbClient(RfbConfig(lines[0], lines[1].toInt(), quality, tunnelled = true), StaticCreds(lines[3], lines[2]), listener, null)
        val info = client.handshake(VncSession.tcp(lines[0], lines[1].toInt(), 5000))
        Thread { runCatching { client.runLoop() } }.apply { isDaemon = true }.start()
        check(first.await(30, TimeUnit.SECONDS)) { "首帧超时" }
        return info
    }

    @Test
    fun scrollProbe() {
        assumeTrue("macOS 目标不在或没设 WAYPOINT_ARD_SCROLL=1", reachable())
        val quality = RfbQuality.valueOf(env("WAYPOINT_ARD_QUALITY", "Low"))
        val info = connect(quality)
        env("WAYPOINT_ARD_SCROLL_AT", "${info.width / 2},${info.height / 2}").split(',').map { it.trim().toInt() }.let { (x, y) ->
            px = x
            py = y
        }
        // 滚动区：指针上下各 300 行、左右各 450 列
        bx0 = (px - 450).coerceAtLeast(0)
        by0 = (py - 300).coerceAtLeast(0)
        by1 = (py + 300).coerceAtMost(info.height)
        bx1 = (px + 450).coerceAtMost(info.width)
        // Mac 刚连上的几秒内输入会被丢掉（实测 3～8 秒不等）
        client.pointer(px, py, 0)
        Thread.sleep(env("WAYPOINT_ARD_WARMUP_MS", "8000").toLong())
        kick()
        println("[scroll] info w=${info.width} h=${info.height} quality=$quality rtt=${client.latencyMs} at=$px,$py kick=$kick")

        // 先往下滚一段，离开页顶（页顶时往上滚没有位移，量不出来）
        val pre = env("WAYPOINT_ARD_PRESCROLL", "600").toInt()
        if (pre != 0) {
            wheel(-pre)
            client.pointer(px + 1, py, 0)
            client.pointer(px, py, 0)
            Thread.sleep(1500)
        }

        val plan = env("WAYPOINT_ARD_SCROLL_PLAN", "notch,stream").split(',')
        if ("notch" in plan) {
            for (n in env("WAYPOINT_ARD_NOTCHES", "1,4,16,64").split(',').map { it.trim().toInt() }) {
                for (dir in listOf(1, -1)) {
                    val base = baseline()
                    val t0 = System.nanoTime()
                    wheel(dir * n)
                    kick()
                    val got = track(base, 700, 4000)
                    println(
                        "[scroll] notch n=$n btn=${if (dir > 0) 4 else 5} px=${got.lastOrNull()?.second ?: 0} " +
                            "first_ms=${got.firstOrNull()?.let { ms(it.first - t0) } ?: "-"} updates=${got.size}",
                    )
                }
            }
        }
        if ("stream" in plan) {
            val rateHz = env("WAYPOINT_ARD_RATE", "60").toInt()
            val per = env("WAYPOINT_ARD_PER", "8").toInt()
            val durMs = env("WAYPOINT_ARD_DUR", "400").toLong()
            val reps = env("WAYPOINT_ARD_REPS", "10").toInt()
            for (r in 0 until reps) {
                val dir = if (r % 2 == 0) 1 else -1
                val base = baseline()
                val period = 1_000_000_000L / rateHz
                val t0 = System.nanoTime()
                val sent = ArrayList<Long>()
                var next = t0
                while (next - t0 < durMs * 1_000_000) {
                    while (System.nanoTime() < next) Thread.onSpinWait()
                    wheel(dir * per)
                    sent += System.nanoTime()
                    next += period
                }
                kick()
                val got = track(base, 700, 5000)
                val total = got.lastOrNull()?.second ?: 0
                // 发出第 k 批时累计应滚 k·per；画面第一次达到这个位移的时刻 - 发出时刻 = 这一批的滞后
                val lags = sent.mapIndexedNotNull { i, ts ->
                    val want = (i + 1) * per
                    got.firstOrNull { abs(it.second) >= want }?.let { (it.first - ts) / 1e6 }
                }.sorted()
                fun pct(p: Double) = if (lags.isEmpty()) "-" else "%.0f".format(lags[((lags.size - 1) * p).toInt()])
                println(
                    "[scroll] stream rep=$r btn=${if (dir > 0) 4 else 5} rate=$rateHz per=$per dur=$durMs notches=${sent.size * per} px=$total " +
                        "first_ms=${got.firstOrNull()?.let { ms(it.first - t0) } ?: "-"} lag_p50=${pct(0.5)} lag_p90=${pct(0.9)} " +
                        "end_ms=${got.lastOrNull()?.let { ms(it.first - sent.last()) } ?: "-"} updates=${got.size} " +
                        "gaps_ms=${got.zipWithNext { a, b -> ms(b.first - a.first) }.joinToString("/")} " +
                        "recv_ms=${"%.0f".format(client.decodeMs)} kBps=${"%.0f".format(client.kilobytesPerSecond)}",
                )
            }
        }
        if (pre != 0) {
            wheel(pre)
            client.pointer(px + 1, py, 0)
            client.pointer(px, py, 0)
            Thread.sleep(800)
        }
        client.close()
    }

    /**
     * 准备滚动靶子用的单步操作。每步连一次，做完截一张图到 `WAYPOINT_ARD_SHOTS/step.png`（含整块 Mac 桌面，**不要提交**），
     * 人看过截图再走下一步：`WAYPOINT_ARD_STEP` = shot | newwin（⌘N）| type:<文字> | enter | closewin（⌘W）
     */
    @Test
    fun macStep() {
        assumeTrue("macOS 目标不在或没设 WAYPOINT_ARD_SCROLL=1", reachable())
        val step = env("WAYPOINT_ARD_STEP", "shot")
        connect(RfbQuality.High)
        Thread.sleep(3000)
        fun tap(vararg keys: Int) {
            keys.forEach { client.key(it, true) }
            keys.reversed().forEach { client.key(it, false) }
        }
        when {
            step == "newwin" -> tap(Keysym.SUPER_L, 'n'.code)
            step == "closewin" -> tap(Keysym.SUPER_L, 'w'.code)
            step == "enter" -> tap(Keysym.RETURN)
            step.startsWith("type:") -> step.removePrefix("type:").forEach {
                tap(Keysym.forChar(it.code))
                Thread.sleep(30)
            }
        }
        Thread.sleep(1500)
        client.refresh()
        Thread.sleep(800)
        System.getenv("WAYPOINT_ARD_SHOTS")?.takeIf { it.isNotBlank() }?.let { dir ->
            val fb = client.framebuffer
            val img = java.awt.image.BufferedImage(fb.width, fb.height, java.awt.image.BufferedImage.TYPE_INT_RGB)
            synchronized(fb.lock) { img.setRGB(0, 0, fb.width, fb.height, fb.pixels, 0, fb.width) }
            javax.imageio.ImageIO.write(img, "png", File(dir, "step.png"))
        }
        println("[scroll] step $step done")
        client.close()
    }

    private companion object {
        const val STEP_X = 4
    }
}
