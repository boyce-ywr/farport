package com.ywr.farport.testing

import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * 回环上一个**确定连不上**的端口：占着（bind 但不 listen、不开 SO_REUSEADDR）直到 [close]。
 *
 * 不要用「`ServerSocket(0)` 拿个端口号再关掉」造死端口：全量并行跑测试时 debug / release 两个进程同时在回环上
 * 开关端口，刚释放的端口可能马上被另一个进程的假服务端拿去监听——于是「应当连不上」的用例偶尔连上了，
 * 还会把请求灌进别的用例的假代理里，让那边的请求计数对不上。占着不放就没有这个问题：别人 bind 不到它，
 * 内核也不会把它分给出站连接当源端口；对它 connect 一定是 ECONNREFUSED。
 */
class DeadPort : Closeable {
    private val socket = Socket().apply {
        reuseAddress = false
        bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
    }

    val port: Int get() = socket.localPort

    override fun close() = socket.close()
}
