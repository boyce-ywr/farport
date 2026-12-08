package com.ywr.farport.core.ssh

import com.ywr.farport.core.base.tx
import org.apache.sshd.common.util.net.SshdSocketAddress

/**
 * 主机地址（「主机」输入框 / hosts.json 的 `host` 字段）的规范化与校验。**一台主机只有一个地址**：
 * 一个域名、IPv4，或 IPv6 字面量（可带方括号，规范化后去掉方括号）。
 *
 * 为什么要有它：MINA 的 `SshClient.connect` 会把主机名当成 `ssh_config` 的 Host 模式校验字符，多行粘贴进来的
 * `"30.164.193.36\n8.133.163.209"` 会被原样拒绝成 `Invalid host pattern char in …`——用户看不懂，也不知道怎么改。
 * 保存时（编辑器）、读旧数据时（hosts.json 迁移）、连接前（[SshConnection.acquire]）都过一遍这里。
 */
sealed class HostAddress {
    /** 合法；[host] 是规范化后的单一主机名 / IP（去掉首尾空白，IPv6 去掉方括号）。 */
    data class Ok(val host: String) : HostAddress()

    /** 不合法；[message] 是给用户看的一句话（按当前语言现取）。 */
    sealed class Bad : HostAddress() {
        abstract val message: String
    }

    data object Empty : Bad() {
        override val message: String get() = tx(R.string.host_addr_empty)
    }

    /** 多行（一般是一次粘贴了好几个地址）。[lines] = 去掉空行、各自去掉首尾空白后的每一行。 */
    data class MultiLine(val lines: List<String>) : Bad() {
        override val message: String get() = tx(R.string.host_addr_multiline, lines.size, lines.first())
    }

    /** 中间夹着空白（空格、制表符、全角空格……）。 */
    data class Whitespace(val value: String) : Bad() {
        override val message: String get() = tx(R.string.host_addr_whitespace, value)
    }

    /** 有域名 / IP 里不会出现的字符（`→`、`/`、`@`、单个 `:` 带端口……）。 */
    data class BadChar(val value: String, val char: Char) : Bad() {
        override val message: String
            get() = if (char == ':') tx(R.string.host_addr_has_port, value) else tx(R.string.host_addr_bad_char, show(char), value)
    }

    /** 像 IPv6（有方括号或多个冒号）但不是合法的 IPv6 地址。 */
    data class BadIpv6(val value: String) : Bad() {
        override val message: String get() = tx(R.string.host_addr_bad_ipv6, value)
    }

    companion object {
        /** 行分隔：`\n`、`\r`，以及 Unicode 的 NEL / LS / PS（从网页、备忘录里复制来的文字里会有）。 */
        private val LINE_BREAKS = charArrayOf('\n', '\r', '\u0085', '\u2028', '\u2029')

        fun parse(raw: String): HostAddress {
            val s = raw.trim()
            if (s.isEmpty()) return Empty
            if (s.indexOfAny(LINE_BREAKS) >= 0) {
                return MultiLine(s.split(*LINE_BREAKS).map { it.trim() }.filter { it.isNotEmpty() })
            }
            if (s.any { it.isWhitespace() }) return Whitespace(s)
            if (s.startsWith('[')) {
                val inner = if (s.length > 2 && s.endsWith(']')) s.substring(1, s.length - 1) else return BadIpv6(s)
                return if (isIpv6(inner)) Ok(inner) else BadIpv6(s)
            }
            val colons = s.count { it == ':' }
            if (colons >= 2) return if (isIpv6(s)) Ok(s) else BadIpv6(s)
            s.firstOrNull { !isHostnameChar(it) }?.let { return BadChar(s, it) }
            return Ok(s)
        }

        /**
         * 连接前用：合法就返回规范化后的主机名，否则抛 [SshConnectException]（人话，说明怎么改），
         * 不让 MINA 的原始报错漏到界面上。
         */
        fun forConnect(raw: String): String = when (val r = parse(raw)) {
            is Ok -> r.host
            is Bad -> throw SshConnectException(tx(R.string.ssh_bad_host_address, r.message))
        }

        /** 拼「主机:端口」给人看：IPv6 字面量加方括号（`[2001:db8::1]:2222`），否则冒号会和地址里的混在一起。 */
        fun withPort(host: String, port: Int): String = (if (':' in host) "[$host]" else host) + ":$port"

        private fun isHostnameChar(c: Char) =
            c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '.' || c == '_'

        private fun isIpv6(s: String): Boolean {
            // 链路本地地址可以带网卡名：fe80::1%wlan0
            val addr = s.substringBefore('%')
            val zone = s.substringAfter('%', "")
            if (s.contains('%') && (zone.isEmpty() || !zone.all(::isHostnameChar))) return false
            return addr.count { it == ':' } >= 2 && SshdSocketAddress.isIPv6Address(addr)
        }

        private fun show(c: Char): String =
            if (c.isISOControl() || c.isWhitespace() || Character.getType(c) == Character.FORMAT.toInt()) {
                "U+" + c.code.toString(16).uppercase().padStart(4, '0')
            } else {
                c.toString()
            }
    }
}
