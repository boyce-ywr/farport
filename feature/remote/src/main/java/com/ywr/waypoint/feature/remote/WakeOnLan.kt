package com.ywr.waypoint.feature.remote

import com.ywr.waypoint.core.base.tx

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Wake-on-LAN（远程开机）：向广播地址发「魔术包」= 6 个 0xFF + 目标 MAC 重复 16 次（102 字节），UDP 9 端口。
 * 只在同一个二层网络里有效（路由器一般不转发广播）；目标机要在 BIOS / 网卡里打开 WoL。纯逻辑部分单测覆盖。
 */
object WakeOnLan {
    /** 接受 `aa:bb:cc:dd:ee:ff`、`aa-bb-…`、`aabb.ccdd.eeff`、`aabbccddeeff`；不合法返回 null。 */
    fun parseMac(s: String): ByteArray? {
        val hex = s.trim().replace(":", "").replace("-", "").replace(".", "")
        if (hex.length != 12 || !hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
        return ByteArray(6) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    fun formatMac(mac: ByteArray): String = mac.joinToString(":") { "%02x".format(it.toInt() and 0xFF) }

    fun magicPacket(mac: ByteArray): ByteArray {
        require(mac.size == 6) { tx(R.string.remote_wol_bad_mac) }
        return ByteArray(6 + 16 * 6) { i -> if (i < 6) 0xFF.toByte() else mac[(i - 6) % 6] }
    }

    /**
     * 发送（阻塞，别在主线程调）：默认发到受限广播 255.255.255.255 与 [extraTargets]（如子网广播 192.168.1.255），
     * 端口 9 与 7 各发 3 次（UDP 不可靠）。
     */
    fun send(mac: ByteArray, extraTargets: List<String> = emptyList(), ports: List<Int> = listOf(9, 7)) {
        val data = magicPacket(mac)
        DatagramSocket().use { sock ->
            sock.broadcast = true
            val targets = (listOf("255.255.255.255") + extraTargets).distinct().mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
            repeat(3) {
                for (t in targets) for (p in ports) sock.send(DatagramPacket(data, data.size, t, p))
            }
        }
    }

    /** IPv4 地址 + 前缀长度 → 子网广播地址（例：192.168.1.23/24 → 192.168.1.255）。 */
    fun subnetBroadcast(ipv4: String, prefix: Int): String? {
        val parts = ipv4.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4 || parts.any { it !in 0..255 } || prefix !in 0..32) return null
        val ip = parts.fold(0L) { acc, b -> (acc shl 8) or b.toLong() }
        val mask = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        val b = (ip and mask) or (mask.inv() and 0xFFFFFFFFL)
        return (3 downTo 0).joinToString(".") { ((b shr (it * 8)) and 0xFF).toString() }
    }
}
