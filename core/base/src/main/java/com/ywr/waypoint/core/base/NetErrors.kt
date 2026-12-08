package com.ywr.waypoint.core.base

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeoutException

/**
 * 把建连失败的异常归成几类，各协议再配上自己的文案（SSH / VNC / RDP 的说法略有不同）。
 *
 * 要看**整条** cause 链，不能只看最里面那个：Android 上「连接被拒绝」是
 * `ConnectException("failed to connect to … ECONNREFUSED")`，里面还套着一层 `ErrnoException`，
 * 只看链尾就认不出来，结果把一长串原始异常文本直接给了用户。
 */
object NetErrors {
    enum class Kind { UnknownHost, Refused, Unreachable, Timeout, Other }

    fun kind(e: Throwable): Kind {
        val chain = generateSequence(e) { it.cause }.take(16).toList()
        // 先按类型（最可靠），再按 errno 名字兜底（有的实现只抛 IOException，原因写在消息里）
        for (t in chain) {
            when (t) {
                is UnknownHostException -> return Kind.UnknownHost
                is NoRouteToHostException -> return Kind.Unreachable
                is SocketTimeoutException, is TimeoutException -> return Kind.Timeout
                else -> {}
            }
        }
        for (t in chain) {
            val m = t.message ?: continue
            when {
                "ECONNREFUSED" in m -> return Kind.Refused
                "ENETUNREACH" in m || "EHOSTUNREACH" in m -> return Kind.Unreachable
                "ETIMEDOUT" in m -> return Kind.Timeout
            }
        }
        if (chain.any { it is ConnectException }) return Kind.Refused
        return Kind.Other
    }
}
