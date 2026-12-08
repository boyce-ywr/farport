package com.ywr.waypoint.core.vnc

import com.ywr.waypoint.core.base.tx
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * RFB 的输入：大端整数 + 原始字节，自带 64 KB 缓冲（解码器直接从 [buf] 里取像素，避免逐字节虚调用）。
 * 统计读到的总字节数（[bytesRead]），用于带宽估算。
 */
class RfbInput(private val stream: InputStream, size: Int = 64 * 1024) {
    internal val buf = ByteArray(size)
    internal var pos = 0
    internal var lim = 0

    var bytesRead = 0L
        private set

    private fun fill(): Boolean {
        if (pos < lim) return true
        val n = stream.read(buf, 0, buf.size)
        if (n <= 0) return false
        pos = 0
        lim = n
        bytesRead += n
        return true
    }

    /** 保证缓冲里至少有 [n] 字节（n ≤ 缓冲大小）。 */
    internal fun require(n: Int) {
        if (lim - pos >= n) return
        if (n > buf.size) throw IOException("require $n > buffer")
        System.arraycopy(buf, pos, buf, 0, lim - pos)
        lim -= pos
        pos = 0
        while (lim < n) {
            val r = stream.read(buf, lim, buf.size - lim)
            if (r <= 0) throw EOFException(tx(R.string.vnc_the_connection_was_closed_by_the))
            lim += r
            bytesRead += r
        }
    }

    fun readU8(): Int {
        if (!fill()) throw EOFException(tx(R.string.vnc_the_connection_was_closed_by_the))
        return buf[pos++].toInt() and 0xFF
    }

    fun readU16(): Int {
        require(2)
        val v = ((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)
        pos += 2
        return v
    }

    fun readS32(): Int {
        require(4)
        val v = ((buf[pos].toInt() and 0xFF) shl 24) or ((buf[pos + 1].toInt() and 0xFF) shl 16) or
            ((buf[pos + 2].toInt() and 0xFF) shl 8) or (buf[pos + 3].toInt() and 0xFF)
        pos += 4
        return v
    }

    fun readU32(): Long = readS32().toLong() and 0xFFFFFFFFL

    fun readFully(dst: ByteArray, off: Int = 0, len: Int = dst.size) {
        var o = off
        var left = len
        while (left > 0) {
            if (!fill()) throw EOFException(tx(R.string.vnc_the_connection_was_closed_by_the))
            val n = minOf(left, lim - pos)
            System.arraycopy(buf, pos, dst, o, n)
            pos += n
            o += n
            left -= n
        }
    }

    fun readBytes(len: Int): ByteArray = ByteArray(len).also { readFully(it) }

    fun skip(len: Long) {
        var left = len
        while (left > 0) {
            if (!fill()) throw EOFException(tx(R.string.vnc_the_connection_was_closed_by_the))
            val n = minOf(left, (lim - pos).toLong()).toInt()
            pos += n
            left -= n
        }
    }

    /** 读一个「4 字节长度 + 字节串」。 */
    fun readString(maxLen: Int = 1 shl 20): String {
        val len = readU32()
        if (len > maxLen) throw RfbProtocolException(tx(R.string.vnc_string_too_long, len))
        return String(readBytes(len.toInt()), Charsets.ISO_8859_1)
    }
}

/** 拼一条客户端消息：大端整数，最后一次性 [flushTo]。 */
class RfbMessage(capacity: Int = 32) {
    private var buf = ByteArray(capacity)
    var size = 0
        private set

    private fun ensure(n: Int) {
        if (size + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + n))
    }

    fun u8(v: Int) = apply {
        ensure(1)
        buf[size++] = v.toByte()
    }

    fun u16(v: Int) = apply {
        ensure(2)
        buf[size++] = (v ushr 8).toByte()
        buf[size++] = v.toByte()
    }

    fun s32(v: Int) = apply {
        ensure(4)
        buf[size++] = (v ushr 24).toByte()
        buf[size++] = (v ushr 16).toByte()
        buf[size++] = (v ushr 8).toByte()
        buf[size++] = v.toByte()
    }

    fun bytes(b: ByteArray, off: Int = 0, len: Int = b.size) = apply {
        ensure(len)
        System.arraycopy(b, off, buf, size, len)
        size += len
    }

    fun pad(n: Int) = apply { repeat(n) { u8(0) } }

    fun toByteArray(): ByteArray = buf.copyOf(size)

    fun flushTo(out: OutputStream) {
        out.write(buf, 0, size)
        out.flush()
    }
}

/** 服务端发来不符合协议的数据。 */
open class RfbProtocolException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** 认证失败（密码错、被拒）；[message] 可直接展示。[kind] 给界面分类（「密码不对」与「证书没信任」的下一步不同）。 */
class RfbAuthException(message: String, val kind: Kind = Kind.Rejected) : RfbProtocolException(message) {
    enum class Kind {
        /** 凭据不对（SecurityResult 失败）。 */
        Rejected,

        /** 服务端因失败次数过多暂时拒绝。 */
        TooManyAttempts,

        /** 用户取消了输入。 */
        Cancelled,

        /** 用户没有信任 TLS 证书。 */
        CertificateRejected,

        /** 服务端在认证前就拒绝了连接（安全类型列表为空）。 */
        Refused,
    }
}

/** 服务端要求的协议版本 / 安全类型本客户端不支持。 */
class RfbUnsupportedException(message: String) : RfbProtocolException(message)
