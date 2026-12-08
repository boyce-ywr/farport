package com.ywr.waypoint.core.base

import com.ywr.waypoint.core.base.NetErrors.Kind
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeoutException

class NetErrorsTest {
    /** Android 上的样子：ConnectException 外面可能还包着别的，里面再套一层 errno。 */
    private fun androidStyle(outer: String, errno: String) =
        ConnectException(outer).apply { initCause(Exception("isConnected failed: $errno")) }

    @Test fun `Android 的连接被拒绝：链尾不是 ConnectException 也认得出来`() {
        val e = androidStyle(
            "failed to connect to /172.17.0.1 (port 5999) from /172.17.0.4 (port 45498) after 10000ms: isConnected failed: ECONNREFUSED (Connection refused)",
            "ECONNREFUSED (Connection refused)",
        )
        assertEquals(Kind.Refused, NetErrors.kind(e))
        assertEquals("外面再包一层也一样", Kind.Refused, NetErrors.kind(IOException("connect failed", e)))
    }

    @Test fun `Android 把网络不可达也抛成 ConnectException：按 errno 区分`() {
        assertEquals(Kind.Unreachable, NetErrors.kind(androidStyle("failed to connect to /10.9.9.9 (port 22): connect failed: ENETUNREACH (Network is unreachable)", "ENETUNREACH")))
        assertEquals(Kind.Unreachable, NetErrors.kind(androidStyle("failed to connect: EHOSTUNREACH (No route to host)", "EHOSTUNREACH")))
        assertEquals(Kind.Timeout, NetErrors.kind(androidStyle("failed to connect: ETIMEDOUT (Connection timed out)", "ETIMEDOUT")))
    }

    @Test fun `按异常类型`() {
        assertEquals(Kind.UnknownHost, NetErrors.kind(IOException(UnknownHostException("nope.invalid"))))
        assertEquals(Kind.Unreachable, NetErrors.kind(NoRouteToHostException("No route to host")))
        assertEquals(Kind.Timeout, NetErrors.kind(SocketTimeoutException("connect timed out")))
        assertEquals(Kind.Timeout, NetErrors.kind(IOException(TimeoutException())))
        assertEquals(Kind.Refused, NetErrors.kind(ConnectException("Connection refused")))
        assertEquals(Kind.Other, NetErrors.kind(IOException("broken pipe")))
        assertEquals(Kind.Other, NetErrors.kind(IllegalStateException()))
    }

    @Test fun `真实的拒绝连接（JVM）`() {
        val dead = ServerSocket(0).let { s -> s.localPort.also { s.close() } }
        val e = runCatching { Socket("127.0.0.1", dead).close() }.exceptionOrNull()!!
        assertEquals(Kind.Refused, NetErrors.kind(e))
    }
}
