package com.ywr.farport.core.vnc

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * 假的 macOS 屏幕共享（`RFB 003.889`、None 认证、只发 Raw），专测请求节奏。整屏是一种颜色，颜色由「页码」[page] 决定。
 *
 * - [Mode.OnRequestOnly]（真实 ARD 的行为）：只有收到 FramebufferUpdateRequest 才发更新；增量请求到达时画面没变就**丢掉**，
 *   不挂起来等，之后画面再变也不主动推。非增量请求立即回。
 * - [Mode.Hold]（TigerVNC / libvncserver 的行为）：增量请求没变化就挂着，画面一变立即回；多个请求合并成一个，
 *   1×1 探测的回答也会把挂着的增量请求一起「用掉」。
 *
 * 点击（左键按下再抬起）[clickDelayMs] 之后翻到下一页（模拟点链接、页面加载）；[change] 让远端自己翻页（时钟、别的窗口）。
 * 按 docs/testing.md：accept 循环、来一条服务一条，握手不对的连接直接丢掉、不记账。
 */
class FakeArdServer(
    private val mode: Mode,
    val width: Int = 64,
    val height: Int = 48,
    private val clickDelayMs: Long = 120,
) : AutoCloseable {
    enum class Mode { OnRequestOnly, Hold }

    /** 服务端收到的一个请求（时刻是 System.nanoTime / 1e6）。 */
    data class Req(val atMs: Long, val incremental: Boolean, val w: Int, val h: Int) {
        val probe get() = !incremental && w == 1 && h == 1
    }

    val requests: MutableList<Req> = Collections.synchronizedList(mutableListOf())

    /** 左键抬起被服务端收到的时刻。 */
    val clicks: MutableList<Long> = Collections.synchronizedList(mutableListOf())

    /** 每次发出更新时「已收到、未回答」的非探测请求数（不含这次回答的那个），测「不堆积」用。 */
    val backlog: MutableList<Int> = Collections.synchronizedList(mutableListOf())

    /** 客户端设的像素格式（只认 32 位 ARGB32 与 16 位 RGB565），按收到的顺序。 */
    val formats: MutableList<Int> = Collections.synchronizedList(mutableListOf())
    @Volatile private var bpp = 32

    private val pageNo = AtomicInteger()
    val page: Int get() = pageNo.get()

    private val server = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort
    @Volatile private var closed = false
    private val lock = Any()
    private var conn: Conn? = null

    init {
        Thread({
            while (!closed) {
                val s = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                Thread({ s.use { serve(it) } }, "fake-ard-conn").apply { isDaemon = true }.start()
            }
        }, "fake-ard-accept").apply { isDaemon = true }.start()
    }

    fun connect(): Socket = Socket(InetAddress.getLoopbackAddress(), port)

    /** 远端自己变了（没有任何输入）。 */
    fun change() {
        pageNo.incrementAndGet()
        conn?.onChange()
    }

    override fun close() {
        closed = true
        server.close()
    }

    private inner class Conn(val input: DataInputStream, val output: DataOutputStream) {
        var shown = -1
        /** Hold 模式下挂着的增量请求。 */
        var held = false
        var unanswered = 0

        /** 发当前页的 [w]×[h]（从左上角起）；调用方持有 lock。 */
        fun sendPage(w: Int = width, h: Int = height) {
            val p = page
            val c = colorOf(p)
            val m = RfbMessage().u8(0).pad(1).u16(1).u16(0).u16(0).u16(w).u16(h).s32(Encoding.RAW).toByteArray()
            val bytes = bpp / 8
            val px = ByteArray(w * h * bytes)
            val v = if (bytes == 4) c else (c shr 19 and 0x1F shl 11) or (c shr 10 and 0x3F shl 5) or (c shr 3 and 0x1F)
            for (i in 0 until w * h) {
                // 小端：ARGB32 是 B G R X，RGB565 是低字节在前
                for (k in 0 until bytes) px[i * bytes + k] = (v shr (8 * k) and 0xFF).toByte()
            }
            output.write(m)
            output.write(px)
            output.flush()
            if (w == width && h == height) {
                backlog += (unanswered - 1).coerceAtLeast(0)
                unanswered = 0
                shown = p
                held = false
            }
        }

        fun onRequest(r: Req) {
            synchronized(lock) {
                if (!r.probe) unanswered++
                when {
                    r.probe -> {
                        sendPage(1, 1)
                        // Hold（TigerVNC）把挂着的增量请求和非增量请求合并成这一次回答：挂着的那个就用掉了
                        if (mode == Mode.Hold) {
                            held = false
                            unanswered = 0
                        }
                    }
                    !r.incremental -> sendPage()
                    page != shown -> sendPage()
                    mode == Mode.Hold -> held = true
                    else -> unanswered-- // OnRequestOnly：没变化，请求丢掉（不回、不挂）
                }
            }
        }

        fun onChange() {
            synchronized(lock) {
                if (mode == Mode.Hold && held && page != shown) sendPage()
            }
        }
    }

    private fun serve(s: Socket) {
        s.tcpNoDelay = true
        val input = DataInputStream(s.getInputStream())
        val output = DataOutputStream(s.getOutputStream())
        output.write("RFB 003.889\n".toByteArray())
        output.flush()
        val v = ByteArray(12)
        input.readFully(v)
        if (!String(v, Charsets.US_ASCII).startsWith("RFB 003.")) return
        output.write(byteArrayOf(1, SecurityType.NONE.toByte()))
        output.flush()
        input.readUnsignedByte()
        output.writeInt(0)
        output.flush()
        input.readUnsignedByte() // ClientInit
        val init = RfbMessage().u16(width).u16(height)
        PixelFormat.ARGB32.write(init)
        val name = "Fake ARD".toByteArray()
        init.s32(name.size).bytes(name)
        output.write(init.toByteArray())
        output.flush()
        val c = Conn(input, output)
        conn = c
        var buttons = 0
        try {
            while (!closed) {
                when (val t = input.readUnsignedByte()) {
                    0 -> {
                        val b = ByteArray(19)
                        input.readFully(b)
                        bpp = b[3].toInt() and 0xFF
                        formats += bpp
                    }
                    2 -> {
                        input.readUnsignedByte()
                        input.readFully(ByteArray(4 * input.readUnsignedShort()))
                    }
                    3 -> {
                        val inc = input.readUnsignedByte() == 1
                        input.readUnsignedShort(); input.readUnsignedShort()
                        val r = Req(nowMs(), inc, input.readUnsignedShort(), input.readUnsignedShort())
                        requests += r
                        c.onRequest(r)
                    }
                    4 -> input.readFully(ByteArray(7))
                    5 -> {
                        val mask = input.readUnsignedByte()
                        input.readUnsignedShort(); input.readUnsignedShort()
                        if (buttons and 1 != 0 && mask and 1 == 0) {
                            clicks += nowMs()
                            Thread {
                                Thread.sleep(clickDelayMs)
                                change()
                            }.apply { isDaemon = true }.start()
                        }
                        buttons = mask
                    }
                    6 -> {
                        input.readFully(ByteArray(3))
                        input.readFully(ByteArray(input.readInt()))
                    }
                    else -> error("unknown client message $t")
                }
            }
        } catch (_: IOException) {
        }
    }

    companion object {
        fun nowMs() = System.nanoTime() / 1_000_000

        /** 第 [page] 页的颜色（ARGB，不透明）。 */
        fun colorOf(page: Int): Int = (0xFF shl 24) or ((page * 53 + 40) and 0xFF shl 16) or ((page * 97 + 20) and 0xFF shl 8) or 0x80
    }
}
