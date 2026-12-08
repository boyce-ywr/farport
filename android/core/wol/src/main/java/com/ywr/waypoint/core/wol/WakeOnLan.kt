package com.ywr.waypoint.core.wol

import com.ywr.waypoint.core.base.tx

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * 一次唤醒要往哪儿发：目标网卡 [mac]、广播地址 [broadcast]（默认受限广播 255.255.255.255，也可以填子网定向广播如 192.168.1.255）、
 * UDP 端口 [port]（默认 9，discard；有的网卡 / 路由只认 7）。
 */
data class WolTarget(
    val mac: ByteArray,
    val broadcast: String = DEFAULT_BROADCAST,
    val port: Int = DEFAULT_PORT,
) {
    init {
        require(mac.size == 6) { tx(R.string.wol_err_mac_bytes) }
        require(port in 1..65535) { tx(R.string.wol_err_port_range) }
    }

    override fun equals(other: Any?): Boolean =
        other is WolTarget && mac.contentEquals(other.mac) && broadcast == other.broadcast && port == other.port

    override fun hashCode(): Int = (mac.contentHashCode() * 31 + broadcast.hashCode()) * 31 + port

    companion object {
        const val DEFAULT_BROADCAST = "255.255.255.255"
        const val DEFAULT_PORT = 9

        /**
         * 从用户填的字段建目标：空的广播地址 / 端口用缺省值；MAC、广播地址、端口不合法时抛 [IllegalArgumentException]（消息给用户看）。
         */
        fun of(mac: String, broadcast: String?, port: Int?): WolTarget {
            val m = WakeOnLan.parseMac(mac) ?: throw IllegalArgumentException(tx(R.string.wol_err_bad_mac, mac))
            val b = broadcast?.trim().orEmpty().ifEmpty { DEFAULT_BROADCAST }
            require(WakeOnLan.isIpv4(b)) { tx(R.string.wol_err_bad_broadcast, b) }
            val p = port ?: DEFAULT_PORT
            require(p in 1..65535) { tx(R.string.wol_err_bad_port, p) }
            return WolTarget(m, b, p)
        }
    }
}

/** Wake-on-LAN 的纯计算部分：MAC 解析、魔术包、广播地址。 */
object WakeOnLan {
    /** 接受 `aa:bb:cc:dd:ee:ff`、`aa-bb-…`、`aabb.ccdd.eeff`、`aabbccddeeff`（大小写都行）；不合法返回 null。 */
    fun parseMac(s: String): ByteArray? {
        val hex = s.trim().replace(":", "").replace("-", "").replace(".", "")
        if (hex.length != 12 || !hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
        return ByteArray(6) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    fun formatMac(mac: ByteArray): String = mac.joinToString(":") { "%02x".format(it.toInt() and 0xFF) }

    /** 魔术包：6 个 0xFF + 目标 MAC 重复 16 次，共 102 字节。 */
    fun magicPacket(mac: ByteArray): ByteArray {
        require(mac.size == 6) { tx(R.string.wol_err_mac_bytes) }
        return ByteArray(PACKET_SIZE) { i -> if (i < 6) 0xFF.toByte() else mac[(i - 6) % 6] }
    }

    const val PACKET_SIZE = 6 + 16 * 6

    fun toHex(b: ByteArray): String = b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    fun isIpv4(s: String): Boolean {
        val parts = s.split('.')
        return parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.length <= 3 && p.all(Char::isDigit) && p.toInt() in 0..255 }
    }

    /** IPv4 地址 + 前缀长度 → 子网定向广播地址（192.168.1.23/24 → 192.168.1.255）。不合法返回 null。 */
    fun subnetBroadcast(ipv4: String, prefix: Int): String? {
        if (!isIpv4(ipv4) || prefix !in 0..32) return null
        val ip = ipv4.split('.').fold(0L) { acc, b -> (acc shl 8) or b.toLong() }
        val mask = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        val b = (ip and mask) or (mask.inv() and 0xFFFFFFFFL)
        return (3 downTo 0).joinToString(".") { ((b shr (it * 8)) and 0xFF).toString() }
    }
}

/** 把魔术包送出去的一种方式。阻塞；失败抛异常（消息给用户看）。返回一句说明（「本机广播 → 255.255.255.255:9」）。 */
fun interface WolSender {
    fun send(target: WolTarget): String
}

/**
 * 本机直发 UDP 广播（SO_BROADCAST），每个包发 [repeats] 次（UDP 不可靠）。只在本机与目标同一广播域时有效。
 * [socketFactory] 给单测注入。
 */
class LocalUdpSender(
    private val repeats: Int = 3,
    private val socketFactory: () -> DatagramSocket = { DatagramSocket() },
) : WolSender {
    override fun send(target: WolTarget): String {
        val data = WakeOnLan.magicPacket(target.mac)
        val addr = InetAddress.getByName(target.broadcast)
        socketFactory().use { s ->
            s.broadcast = true
            repeat(repeats) { s.send(DatagramPacket(data, data.size, addr, target.port)) }
        }
        return tx(R.string.wol_desc_local, target.broadcast, target.port)
    }
}
