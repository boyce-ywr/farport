package com.ywr.farport.core.vnc

import com.ywr.farport.core.vnc.FakeArdServer.Companion.colorOf
import com.ywr.farport.core.vnc.FakeArdServer.Companion.nowMs
import com.ywr.farport.core.vnc.FakeArdServer.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 请求流水线对两种服务端的端到端行为（真 socket，假服务端见 [FakeArdServer]）：
 * 点击后 ≤ 200 ms 发出新请求、新页面能显示出来；没有输入时远端自己的变化 ≤ 1 s 出现；在途请求不重复堆积。
 */
class UpdatePipelineTest {
    private class Session(mode: Mode) : AutoCloseable {
        val server = FakeArdServer(mode)
        @Volatile var color = 0
        @Volatile var colorAt = 0L
        @Volatile var updates = 0
        private val lock = ReentrantLock()
        private val changedCond = lock.newCondition()
        val client = RfbClient(RfbConfig("127.0.0.1", 0), StaticCreds(), object : RfbListener {
            override fun onUpdate(fb: Framebuffer, dirty: List<Rect>) {
                val c = fb.pixel(fb.width - 1, fb.height - 1)
                updates++
                lock.withLock {
                    if (c != color) {
                        color = c
                        colorAt = nowMs()
                    }
                    changedCond.signalAll()
                }
            }
        })
        private val loop: Thread

        init {
            client.handshake(server.connect())
            loop = Thread { runCatching { client.runLoop() } }.apply { isDaemon = true; start() }
            assertTrue("第一帧", awaitPage(server.page, 3000) != null)
        }

        /** 等客户端画面变成第 [page] 页；返回出现的时刻，超时返回 null。 */
        fun awaitPage(page: Int, timeoutMs: Long): Long? {
            val want = colorOf(page)
            val deadline = nowMs() + timeoutMs
            lock.withLock {
                while (color != want) {
                    val left = deadline - nowMs()
                    if (left <= 0) return null
                    changedCond.await(left, TimeUnit.MILLISECONDS)
                }
                return colorAt
            }
        }

        fun click(x: Int = 10, y: Int = 10) {
            client.pointer(x, y, 1)
            client.pointer(x, y, 0)
        }

        override fun close() {
            client.close()
            loop.join(2000)
            server.close()
        }
    }

    @Test
    fun clickOnRequestOnlyServerSendsRequestWithin200msAndShowsNewPage() {
        Session(Mode.OnRequestOnly).use { s ->
            // 静止 1.2 秒：心跳已经放慢，在途的增量请求早被服务端丢掉了（修之前，这时再点击画面就停住）
            Thread.sleep(1200)
            repeat(3) { i ->
                val page = s.server.page + 1
                val n = s.server.requests.size
                s.click()
                val shownAt = s.awaitPage(page, 2000)
                val clickAt = s.server.clicks.last()
                val next = s.server.requests.drop(n).firstOrNull { !it.probe && it.atMs >= clickAt }
                assertTrue("第 ${i + 1} 次点击后服务端没收到新请求", next != null)
                val reqLag = next!!.atMs - clickAt
                assertTrue("第 ${i + 1} 次点击 → 新请求 $reqLag ms（应 ≤ 200）", reqLag <= 200)
                assertTrue("第 ${i + 1} 次点击后新页面没显示出来", shownAt != null)
                // 页面 120 ms 后才变；之后最多一个最快心跳（250 ms）就要回来
                val lag = shownAt!! - clickAt
                println("click #${i + 1}: request +$reqLag ms, new page +$lag ms")
                assertTrue("第 ${i + 1} 次点击 → 新页面 $lag ms", lag <= 120 + UpdatePacer.MIN_BEAT_MS + 150)
                Thread.sleep(1600L + i * 300)
            }
        }
    }

    @Test
    fun remoteChangeWithoutInputArrivesWithin1s() {
        for (mode in Mode.entries) {
            Session(mode).use { s ->
                // 先静止 2 秒：心跳退到最慢
                Thread.sleep(2000)
                val lags = mutableListOf<Long>()
                for (offset in longArrayOf(0, 170, 390, 610)) {
                    Thread.sleep(offset)
                    val page = s.server.page + 1
                    val t = nowMs()
                    s.server.change()
                    val at = s.awaitPage(page, 3000)
                    assertTrue("$mode：远端变化 3 秒内都没出现", at != null)
                    lags += at!! - t
                    Thread.sleep(1500)
                }
                println("$mode remote change -> shown: $lags ms")
                assertTrue("$mode：远端自己变化 → 画面 $lags ms（应 ≤ 1000）", lags.all { it <= 1000 })
            }
        }
    }

    @Test
    fun noDuplicateRequestsWhileOneIsInFlight() {
        Session(Mode.Hold).use { s ->
            // 静止的 Hold 服务端挂着请求：心跳之前不发第二个（间隔 ≥ 最快心跳）
            val n0 = s.server.requests.size
            Thread.sleep(2500)
            val idle = s.server.requests.drop(n0).filter { !it.probe }.map { it.atMs }
            val gaps = idle.zipWithNext { a, b -> b - a }
            assertTrue("静止时请求间隔 $gaps", gaps.all { it >= UpdatePacer.MIN_BEAT_MS - 15 })
            assertTrue("静止 2.5 秒发了 ${idle.size} 个请求", idle.size <= 2500 / UpdatePacer.MIN_BEAT_MS)

            // 画面持续在变 + 一直在拖动：每次回答时最多只有这一个在途（服务端那边没有积压的第二个）
            s.server.backlog.clear()
            val stop = nowMs() + 1000
            val changer = Thread {
                while (nowMs() < stop) {
                    s.server.change()
                    Thread.sleep(20)
                }
            }.apply { start() }
            var x = 0
            while (nowMs() < stop) {
                s.client.pointer(x++ % 60, 20, 1)
                Thread.sleep(5)
            }
            s.client.pointer(0, 20, 0)
            changer.join()
            val backlog = s.server.backlog.toList()
            println("idle gaps $gaps; drag replies ${backlog.size}, backlog $backlog")
            assertTrue("1 秒里只回答了 ${backlog.size} 次", backlog.size >= 20)
            // 刚开始拖动时，静止期挂着的那个请求已经在途很久，会被当成丢了补发一次（Hold 服务端把它合并掉）；之后不再有积压
            assertTrue("每次回答时积压的请求数 $backlog", backlog.max() <= 1)
            assertEquals("稳定拖动时积压的请求数 $backlog", 0, backlog.drop(3).max())
        }
    }

    @Test
    fun inputBurstFlushesOnceNotPerEvent() {
        Session(Mode.OnRequestOnly).use { s ->
            Thread.sleep(1200)
            val n = s.server.requests.size
            val t0 = nowMs()
            // 60 ms 里 30 条指针移动（在途请求早被丢掉）：只补发一个，不是 30 个
            repeat(30) {
                s.client.pointer(it, 5, 0)
                Thread.sleep(2)
            }
            Thread.sleep(30)
            Thread.sleep(60)
            // 首个补发在输入后 ≤ FLUSH_MS（若输入前刚好发过心跳，要等那个请求满 FLUSH_MS）；之后最多每 FLUSH_MS 一个
            val burst = s.server.requests.drop(n).filter { !it.probe && it.atMs - t0 < 150 }
            println("burst requests at ${burst.map { it.atMs - t0 }} ms")
            assertTrue("输入 150 ms 内发了 ${burst.size} 个请求", burst.size in 1..2)
            assertTrue("首个请求在输入后 ${burst[0].atMs - t0} ms", burst[0].atMs - t0 <= UpdatePacer.FLUSH_MS + 15)
        }
    }

    @Test
    fun qualitySwitchStillAppliesAfterUnansweredResends() {
        Session(Mode.OnRequestOnly).use { s ->
            // 静止 1.2 秒：补发过好几个没回音的增量请求（不能确定有没有回答在路上）
            Thread.sleep(1200)
            s.client.setQuality(RfbQuality.Low)
            val deadline = nowMs() + 2000
            while (s.client.quality != RfbQuality.Low && nowMs() < deadline) Thread.sleep(10)
            assertEquals("换档没有生效", RfbQuality.Low, s.client.quality)
            assertEquals(listOf(32, 16), s.server.formats.toList())
            // 换档后照常：点击 → 新页面（16 位）
            val before = s.updates
            s.click()
            val until = nowMs() + 1000
            while (s.updates == before && nowMs() < until) Thread.sleep(10)
            assertTrue("换档后点击没有新画面", s.updates > before)
            val c = s.client.framebuffer.pixel(0, 0)
            val want = colorOf(s.server.page)
            // RGB565 量化后各通道只差低位
            for (sh in intArrayOf(16, 8, 0)) assertTrue("颜色 ${Integer.toHexString(c)} vs ${Integer.toHexString(want)}", kotlin.math.abs((c shr sh and 0xFF) - (want shr sh and 0xFF)) < 9)
        }
    }
}
