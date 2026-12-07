package com.ywr.waypoint.core.rdp

/** RDP 安全层协商。Auto = 让 FreeRDP 按服务端能力选（NLA 优先）。 */
enum class RdpSecurity(val label: String, val arg: String?) {
    Auto("自动", null),
    Nla("NLA", "nla"),
    Tls("TLS", "tls"),
    Rdp("RDP", "rdp"),
}

/**
 * 一次 RDP 连接的参数（不含密码：密码单独以字节传给 native，用完清零）。
 * [width]/[height] 为 0 表示「跟随屏幕」，由调用方在连接前换算成实际像素。
 */
data class RdpConfig(
    val host: String,
    val port: Int = 3389,
    val username: String = "",
    val domain: String = "",
    val width: Int = 1920,
    val height: Int = 1080,
    /** 远端桌面缩放（Windows 的「缩放与布局」），100–500。 */
    val scalePercent: Int = 100,
    val security: RdpSecurity = RdpSecurity.Auto,
    /** 32 / 24 / 16 位色。16 位省一半带宽（画质「低」）。 */
    val colorDepth: Int = 32,
    val clipboard: Boolean = true,
    /**
     * 图形管线（RDPGFX）：帧率更高，但 FreeRDP 的 GFX 解码上下文与缓存要多占约 100 MB 原生内存
     * （1080p，见 docs/m3-remote.md）。画质「低」时关掉。
     */
    val graphicsPipeline: Boolean = true,
    /** 证书校验用的服务器名（走 SSH 隧道时 [host] 是 127.0.0.1，这里填真实主机名）。 */
    val serverName: String? = null,
)

/**
 * 把 [RdpConfig] 拼成 FreeRDP 命令行参数（交给 `freerdp_client_settings_parse_command_line`）。
 * 用 FreeRDP 自己的参数解析而不是逐项调 settings 接口：参数含义有官方文档、两侧都好测，升级 FreeRDP 也不易错位。
 */
object RdpArgs {
    /** 允许的分辨率范围（FreeRDP 与 Windows 的限制取交集）。 */
    val WIDTH_RANGE = 200..8192
    val HEIGHT_RANGE = 200..8192

    fun build(c: RdpConfig): List<String> {
        require(c.host.isNotBlank()) { "主机不能为空" }
        require(c.port in 1..65535) { "端口不对：${c.port}" }
        val w = c.width.coerceIn(WIDTH_RANGE)
        val h = c.height.coerceIn(HEIGHT_RANGE)
        return buildList {
            add("/v:${c.host}")
            add("/port:${c.port}")
            if (c.username.isNotEmpty()) add("/u:${c.username}")
            if (c.domain.isNotEmpty()) add("/d:${c.domain}")
            // Windows 要求宽度是偶数，FreeRDP 也会这样修正；这里先修好，界面上显示的就是实际值
            add("/size:${w and 1.inv()}x$h")
            add("/bpp:${if (c.colorDepth in listOf(15, 16, 24, 32)) c.colorDepth else 32}")
            if (c.scalePercent != 100) {
                add("/scale-desktop:${c.scalePercent.coerceIn(100, 500)}")
            }
            c.security.arg?.let { add("/sec:$it") }
            add(if (c.clipboard) "+clipboard" else "-clipboard")
            c.serverName?.takeIf { it.isNotBlank() && it != c.host }?.let { add("/server-name:$it") }
            // 图形管线（RDPGFX）：没有 H.264（体积），走 RemoteFX Progressive / Planar 等编码；
            // small-cache：缓存槽 25600 → 4096，限制服务端能让我们缓存的瓦片数（内存）；关掉时不写参数
            // （显式写 -gfx 实测反而多占约 60 MB，原因没查清，见 docs/m3-remote.md）
            if (c.graphicsPipeline) add("/gfx:small-cache")
            add("/network:auto")
            add("+auto-reconnect")
            add("/auto-reconnect-max-retries:5")
            add("/timeout:15000")
            add("/client-hostname:waypoint")
            add("/log-level:WARN")
            // 不转发声音 / 驱动器 / 打印机 / 智能卡（v1 不做，相关通道也没编进 so）
            add("/audio-mode:2")
        }
    }

    /** 给日志 / 界面展示用：参数本来就不含密码，原样返回。 */
    fun describe(args: List<String>): String = args.joinToString(" ")
}

/** FreeRDP 错误码 → 给用户看的一句话。 */
object RdpErrors {
    private const val CONNECT = 2 shl 16
    private const val ERRINFO = 1 shl 16

    const val AUTHENTICATION_FAILED = CONNECT or 0x09
    const val LOGON_FAILURE = CONNECT or 0x14
    const val WRONG_PASSWORD = CONNECT or 0x15
    const val CANCELLED = CONNECT or 0x0B

    fun isAuthFailure(code: Int): Boolean = code in setOf(
        AUTHENTICATION_FAILED, LOGON_FAILURE, WRONG_PASSWORD, CONNECT or 0x16, CONNECT or 0x18,
        CONNECT or 0x12, CONNECT or 0x19, CONNECT or 0x1B, CONNECT or 0x0E, CONNECT or 0x13,
    )

    fun describe(code: Int, fallback: String?): String = when (code) {
        0 -> "连接已断开"
        CONNECT or 0x04, CONNECT or 0x05 -> "找不到主机"
        CONNECT or 0x06 -> "连接失败（端口不通或被拒绝）"
        CONNECT or 0x08 -> "TLS 握手失败"
        AUTHENTICATION_FAILED, LOGON_FAILURE, WRONG_PASSWORD -> "认证失败（用户名、域或密码不对）"
        CONNECT or 0x0A -> "权限不足"
        CANCELLED -> "已取消"
        CONNECT or 0x0C -> "安全协商失败（试试把安全层改成 TLS 或 RDP）"
        CONNECT or 0x0D -> "传输层连接失败"
        CONNECT or 0x0E, CONNECT or 0x0F, CONNECT or 0x13 -> "密码已过期，需要先在别处改密码"
        CONNECT or 0x12 -> "账号已停用"
        CONNECT or 0x16 -> "访问被拒绝"
        CONNECT or 0x18 -> "账号已被锁定"
        CONNECT or 0x19 -> "账号已过期"
        CONNECT or 0x1A -> "这个账号不允许远程登录"
        CONNECT or 0x1B -> "缺少凭据"
        CONNECT or 0x1E -> "服务端要求 NLA（把安全层改成 NLA 或自动）"
        CONNECT or 0x1F -> "服务端禁用了 NTLM（需要 Kerberos，v1 不支持）"
        ERRINFO or 0x01 -> "被管理员断开"
        ERRINFO or 0x02 -> "被管理员注销"
        ERRINFO or 0x03 -> "空闲超时"
        ERRINFO or 0x05 -> "被另一个连接顶掉了"
        ERRINFO or 0x0C -> "已在远端注销"
        else -> fallback?.takeIf { it.isNotBlank() } ?: "连接断开（错误 0x${code.toString(16)}）"
    }
}
