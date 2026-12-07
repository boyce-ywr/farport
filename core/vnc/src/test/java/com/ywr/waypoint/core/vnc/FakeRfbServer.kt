package com.ywr.waypoint.core.vnc

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * 测试用的假 RFB 服务端：只监听回环地址，一次接受一个连接，按 [script] 逐字节对话。
 * [script] 里抛出的异常会在 [await] 时重新抛给测试线程。
 */
class FakeRfbServer(private val script: (Conn) -> Unit) : AutoCloseable {
    class Conn(val socket: Socket) {
        var input = DataInputStream(socket.getInputStream())
        var output = DataOutputStream(socket.getOutputStream())

        fun send(vararg bytes: Int) {
            bytes.forEach { output.write(it) }
            output.flush()
        }

        fun send(b: ByteArray) {
            output.write(b)
            output.flush()
        }

        fun u8() = input.readUnsignedByte()
        fun u16() = input.readUnsignedShort()
        fun s32() = input.readInt()
        fun bytes(n: Int) = ByteArray(n).also { input.readFully(it) }

        /** ServerInit：尺寸 + 像素格式 + 名字。 */
        fun serverInit(w: Int, h: Int, name: String = "fake", fmt: PixelFormat = PixelFormat.ARGB32) {
            val m = RfbMessage().u16(w).u16(h)
            fmt.write(m)
            val nb = name.toByteArray()
            m.s32(nb.size).bytes(nb)
            send(m.toByteArray())
        }

        /** 读掉客户端握手后固定会发的 SetPixelFormat + SetEncodings + 第一个刷新请求，返回编码列表。 */
        fun readClientSetup(): IntArray {
            check(u8() == 0) { "期望 SetPixelFormat" }
            bytes(3 + 16)
            check(u8() == 2) { "期望 SetEncodings" }
            u8()
            val n = u16()
            val encs = IntArray(n) { s32() }
            check(u8() == 3) { "期望 FramebufferUpdateRequest" }
            bytes(9)
            return encs
        }
    }

    private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort
    private val error = AtomicReference<Throwable?>()
    private val done = CountDownLatch(1)

    init {
        Thread {
            try {
                server.accept().use { s -> script(Conn(s)) }
            } catch (t: Throwable) {
                error.set(t)
            } finally {
                done.countDown()
            }
        }.apply { isDaemon = true }.start()
    }

    fun connect(): Socket = Socket(InetAddress.getLoopbackAddress(), port)

    fun await() {
        check(done.await(10, TimeUnit.SECONDS)) { "假服务端超时" }
        error.get()?.let { throw it }
    }

    override fun close() = server.close()
}

/** 只记录回调的监听器。 */
class RecordingListener : RfbListener {
    val updates = mutableListOf<List<Rect>>()
    var resizes = 0
    var cursor: RemoteCursor? = null
    val clipboard = mutableListOf<String>()
    var bells = 0
    val updateLatch = CountDownLatch(1)

    override fun onResize(fb: Framebuffer) {
        resizes++
    }

    override fun onUpdate(fb: Framebuffer, dirty: List<Rect>) {
        updates += dirty
        updateLatch.countDown()
    }

    override fun onCursor(cursor: RemoteCursor?) {
        this.cursor = cursor
    }

    override fun onBell() {
        bells++
    }

    override fun onClipboard(text: String) {
        clipboard += text
    }
}

class StaticCreds(
    private val password: String? = null,
    private val user: String? = null,
    private val trustCert: Boolean = false,
) : RfbCredentials {
    var askedPassword = 0
    var certSeen: CertificateInfo? = null

    override fun password(kind: Int): CharArray? {
        askedPassword++
        return password?.toCharArray()
    }

    override fun username(): String? = user

    override fun confirmCertificate(info: CertificateInfo): Boolean {
        certSeen = info
        return trustCert
    }
}
