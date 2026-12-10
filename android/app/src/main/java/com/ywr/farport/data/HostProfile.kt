package com.ywr.farport.data

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import com.ywr.farport.R
import com.ywr.farport.core.base.WpLog
import com.ywr.farport.core.base.tx
import com.ywr.farport.core.mux.MuxKind
import com.ywr.farport.core.mux.OpenMode
import com.ywr.farport.core.ssh.HostAddress
import com.ywr.farport.core.ssh.JumpChain
import com.ywr.farport.core.ssh.JumpChainException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class AuthMethod { Password, PublicKey }

/** 连接类型。 */
enum class Protocol(val label: String, val defaultPort: Int, val available: Boolean) {
    Ssh("SSH", 22, true),
    Vnc("VNC", 5900, true),
    Rdp("RDP", 3389, true),
}

/**
 * 远程桌面（VNC / RDP）专有的选项。SSH 主机不用（默认值）。
 *
 * - VNC：[HostProfile.username] 是 macOS 的 ARD 用户名（可空）；密码存在凭据库的 [HostProfile.passwordCredId]
 * - RDP：[HostProfile.username] + [domain] + 密码；分辨率 0×0 = 跟随本机屏幕
 */
data class RemoteOptions(
    /** 经哪台已保存的 SSH 主机做端口转发；null = 直连。 */
    val viaHostId: String? = null,
    /**
     * 画质档位（RemoteQuality 的名字）；空 = 协议默认：VNC「高」，RDP 跟随设置页的默认画质
     * （出厂「低」，D14：RDP 高画质 1080p 内存超 300 MB）。
     */
    val quality: String = "",
    val domain: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val scalePercent: Int = 100,
    /** RdpSecurity 的名字。 */
    val security: String = "Auto",
    /** 远程开机（Wake-on-LAN）用的网卡 MAC；空 = 不支持。 */
    val mac: String = "",
) {
    /**
     * 实际生效的画质（RemoteQuality 的名字：Low / Medium / High / Ultra）。没选过（空）：VNC「高」；RDP 跟随设置页的
     * 「RDP 默认画质」[rdpDefault]（出厂「低」，D14 / D16）。M3 存的 VNC「Lossless」= 现在的「Ultra」（4K 档）。
     */
    fun effectiveQuality(protocol: Protocol, rdpDefault: String = "Low"): String {
        val q = if (quality == "Lossless") "Ultra" else quality
        return when {
            q in QUALITIES -> q
            protocol == Protocol.Rdp -> if (rdpDefault in QUALITIES) rdpDefault else "Low"
            else -> "High"
        }
    }

    companion object {
        val QUALITIES = listOf("Low", "Medium", "High", "Ultra")
    }
}

/**
 * Wake-on-LAN（D15 补充）：这台主机的网卡 MAC、往哪个广播地址 / 端口发，以及是不是经内网里一台已保存的 SSH 主机中继发包。
 * 空的 [broadcast] = 255.255.255.255；[relayHostId] 为空且 [viaSsh] 时用这条连接自己的隧道主机（[RemoteOptions.viaHostId]）。
 */
data class WolConfig(
    val mac: String,
    val broadcast: String = "",
    val port: Int = 9,
    val viaSsh: Boolean = false,
    val relayHostId: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().put("mac", mac).put("broadcast", broadcast).put("port", port)
        .put("viaSsh", viaSsh).put("relay", relayHostId ?: "")

    companion object {
        fun fromJson(o: JSONObject?): WolConfig? {
            val mac = o?.optString("mac").orEmpty()
            if (mac.isBlank()) return null
            return WolConfig(
                mac = mac,
                broadcast = o?.optString("broadcast").orEmpty(),
                port = o?.optInt("port", 9) ?: 9,
                viaSsh = o?.optBoolean("viaSsh") ?: false,
                relayHostId = o?.optString("relay")?.takeIf { it.isNotEmpty() },
            )
        }
    }
}

/** 一台保存的主机。只存「怎么连」，不存任何秘密——秘密在 CredentialStore 里按 [credentialId] 取。 */
data class HostProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val host: String,
    val port: Int = 22,
    val username: String,
    val auth: AuthMethod = AuthMethod.Password,
    val protocol: Protocol = Protocol.Ssh,
    /** 用密钥库里的哪把密钥（[SshKeyEntry.id]）；null 表示用这台主机自带的那把（M1 的做法）。 */
    val keyId: String? = null,
    val remote: RemoteOptions = RemoteOptions(),
    /** 远程开机配置；null = 没配。 */
    val wol: WolConfig? = null,
    /**
     * 跳板机（ProxyJump，只对 SSH 主机有效）：经哪台已保存的 SSH 主机连过来；null = 直连。
     * 跳板自己也可以再有跳板，整条链最多 [com.ywr.farport.core.ssh.JumpChain.MAX_JUMPS] 台，规则见 `JumpChain`。
     */
    val jumpHostId: String? = null,
    /**
     * 点这台主机时用什么打开（只对 SSH 主机有效）：跟随全局（设置 → 终端 →「打开主机时」，默认）/ 普通 shell / tmux / herdr。
     * 不影响 SSH 连接本身（[sameConnection] 比较时不看它）。
     */
    val openMode: OpenMode = OpenMode.FollowGlobal,
) {
    /**
     * 两份配置连的是不是同一条 SSH 连接：远程开机配置与打开方式变了不算（SessionManager 据此决定复用还是重连）。
     */
    fun sameConnection(other: HostProfile): Boolean =
        copy(wol = null, openMode = OpenMode.FollowGlobal) == other.copy(wol = null, openMode = OpenMode.FollowGlobal)

    /** 这台主机「经由」的 SSH 主机：SSH 主机是它的跳板，VNC / RDP 是隧道主机；直连为 null。远程开机的中继 / 探测默认走它。 */
    val gatewayHostId: String?
        get() = if (protocol == Protocol.Ssh) jumpHostId else remote.viaHostId

    /** 界面上显示的名字。 */
    val displayName: String get() = name.ifBlank { host }

    /**
     * 实际生效的远程开机配置：完整配置 [wol] 优先；只有旧版（#6）的 [RemoteOptions.mac] 时按缺省广播地址 / 端口本机直发。
     * 两者并存不覆盖：编辑器保存时把 [wol] 的 MAC 同步回 [RemoteOptions.mac]。
     */
    val effectiveWol: WolConfig?
        get() = wol ?: remote.mac.takeIf { it.isNotBlank() }?.let { WolConfig(mac = it) }

    val passwordCredId get() = "host-$id.password"
    val keyCredId get() = "host-$id.key"
    val keyPassphraseCredId get() = "host-$id.keypass"
    val address: String
        get() {
            val hostPort = if (port == protocol.defaultPort) host else HostAddress.withPort(host, port)
            return if (username.isBlank()) hostPort else "$username@$hostPort"
        }
}

/**
 * [host] 的完整链路（按 [hosts] 当前的配置）：从本机这一侧开始、依次经过的 SSH 主机，**不含** [host] 自己。
 * SSH 主机 = 它的跳板链；VNC / RDP = 隧道主机的跳板链 + 隧道主机。整条链最多 [JumpChain.MAX_JUMPS] 台。
 * 配置有问题（被删、成环、超长）抛 [JumpChainException]；链上有不是 SSH 的主机抛 [IllegalArgumentException]。
 */
fun routeOf(host: HostProfile, hosts: List<HostProfile>): List<HostProfile> {
    val byId = hosts.associateBy { it.id } + (host.id to host)
    val ids = JumpChain.resolve(
        host.id,
        jumpOf = { id -> byId[id]?.gatewayHostId },
        exists = { it in byId },
        nameOf = { id -> byId[id]?.displayName ?: id },
    )
    val chain = ids.map(byId::getValue)
    chain.firstOrNull { it.protocol != Protocol.Ssh }?.let { throw IllegalArgumentException(tx(R.string.jump_host_not_ssh, it.displayName)) }
    return chain
}

/**
 * 编辑 [selfId]（新建为 null）时「经由哪台」下拉里可以选的 SSH 主机：排除自己、会成环的、选了会让链路
 * （包括经由它的其他主机的链路）超过 [JumpChain.MAX_JUMPS] 台的。
 */
fun jumpCandidates(selfId: String?, hosts: List<HostProfile>): List<HostProfile> {
    val byId = hosts.associateBy { it.id }
    val ok = JumpChain.candidates(selfId, hosts.map { it.id }) { id -> byId[id]?.gatewayHostId }.toHashSet()
    return hosts.filter { it.protocol == Protocol.Ssh && it.id in ok }
}

/**
 * 读旧 hosts.json 时自动修掉的一处主机地址。[dropped] 非空 = 原来是多行（一次粘贴了好几个地址），
 * 只保留了第一行 [after]，丢掉的那几行要告诉用户（他们可能要另建主机）。
 */
data class HostRepair(val hostId: String, val name: String, val before: String, val after: String, val dropped: List<String>)

/**
 * 修主机地址（v1.1.0 及以前的编辑器不拦多行粘贴，脏值会存进 hosts.json，连接时被 MINA 拒成
 * `Invalid host pattern char`）：
 * - 首尾空白、IPv6 的方括号 → 规范化（不提示）
 * - 多行且第一行是合法地址 → 只保留第一行，其余行记进 [HostRepair.dropped]
 * - 其他不合法的值不猜，原样留着：连接前会被拦下并给出人话，编辑器保存时也会拦
 * 没有要修的返回 null。
 */
fun repairHostAddress(h: HostProfile): Pair<HostProfile, HostRepair>? {
    val fixed: String
    val dropped: List<String>
    when (val r = HostAddress.parse(h.host)) {
        is HostAddress.Ok -> {
            fixed = r.host
            dropped = emptyList()
        }
        is HostAddress.MultiLine -> {
            fixed = (HostAddress.parse(r.lines.first()) as? HostAddress.Ok)?.host ?: return null
            dropped = r.lines.drop(1)
        }
        else -> return null
    }
    if (fixed == h.host) return null
    return h.copy(host = fixed) to HostRepair(h.id, h.displayName, h.host, fixed, dropped)
}

/** 主机列表，存 `filesDir/hosts.json`。主线程读写（数据量很小）。 */
class HostRepository(context: Context) {
    private val file = File(context.filesDir, "hosts.json")

    /** 这次启动时从 hosts.json 里自动修掉的主机地址（已写回磁盘）；界面据此提示一次。 */
    val repaired = mutableStateListOf<HostRepair>()

    val hosts = mutableStateListOf<HostProfile>().apply {
        val loaded = load()
        val fixes = loaded.map { h -> repairHostAddress(h) }
        addAll(loaded.zip(fixes) { h, fix -> fix?.first ?: h })
        fixes.filterNotNull().forEach { (_, r) ->
            repaired += r
            WpLog.event("hosts", "repair.address", "host" to r.after, "dropped_lines" to r.dropped.size)
        }
    }

    init {
        if (repaired.isNotEmpty()) save()
    }

    fun get(id: String) = hosts.firstOrNull { it.id == id }

    fun upsert(h: HostProfile) {
        val i = hosts.indexOfFirst { it.id == h.id }
        if (i >= 0) hosts[i] = h else hosts += h
        save()
    }

    fun delete(id: String) {
        hosts.removeAll { it.id == id }
        save()
    }

    /** 导入备份：按 id 覆盖已有的、追加没有的，存一次。返回导入了几台。 */
    fun importHosts(list: List<HostProfile>): Int {
        if (list.isEmpty()) return 0
        for (h in list) {
            val i = hosts.indexOfFirst { it.id == h.id }
            if (i >= 0) hosts[i] = h else hosts += h
        }
        save()
        return list.size
    }

    /**
     * v1.3.0 的「点这台主机时进入 tmux / herdr」（记在 `mux.tsv`）迁成主机的 [HostProfile.openMode]：只迁还是「跟随全局」的
     * SSH 主机（用户已经在编辑页里选过的不覆盖）。返回迁了几台。
     */
    fun migrateOpenModes(legacy: Map<String, MuxKind>): Int {
        if (legacy.isEmpty()) return 0
        val migrated = withLegacyOpenModes(hosts.toList(), legacy)
        var n = 0
        migrated.forEachIndexed { i, h -> if (h != hosts[i]) { hosts[i] = h; n++ } }
        if (n > 0) save()
        return n
    }

    private fun load(): List<HostProfile> {
        if (!file.isFile) return emptyList()
        return runCatching { decodeHosts(file.readText()) }.getOrDefault(emptyList())
    }

    private fun save() {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(exportJson())
        tmp.renameTo(file)
    }

    /**
     * 全部主机配置的 JSON（与 `hosts.json` 同一格式，含远程开机配置；**不含任何密码 / 私钥**——它们在凭据库里）。
     * 设置 →「导出连接配置」用它做备份。
     */
    fun exportJson(): String = encodeHosts(hosts)

    companion object {
        /** [migrateOpenModes] 的纯函数部分：只改还是「跟随全局」的 SSH 主机。 */
        fun withLegacyOpenModes(hosts: List<HostProfile>, legacy: Map<String, MuxKind>): List<HostProfile> = hosts.map { h ->
            val kind = legacy[h.id]
            if (kind == null || h.protocol != Protocol.Ssh || h.openMode != OpenMode.FollowGlobal) h else h.copy(openMode = OpenMode.of(kind))
        }

        /** 解析 `hosts.json`（格式见 [encodeHosts]）。整体不是 JSON 数组时抛异常；缺的字段取默认值。 */
        fun decodeHosts(text: String): List<HostProfile> {
            val arr = JSONArray(text)
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                HostProfile(
                    id = o.getString("id"),
                    name = o.optString("name"),
                    host = o.getString("host"),
                    port = o.optInt("port", 22),
                    username = o.getString("username"),
                    auth = runCatching { AuthMethod.valueOf(o.optString("auth")) }.getOrDefault(AuthMethod.Password),
                    protocol = runCatching { Protocol.valueOf(o.optString("protocol")) }.getOrDefault(Protocol.Ssh),
                    keyId = o.optString("keyId").takeIf { it.isNotEmpty() },
                    remote = o.optJSONObject("remote")?.let { r ->
                        RemoteOptions(
                            viaHostId = r.optString("via").takeIf { it.isNotEmpty() },
                            quality = r.optString("quality", ""),
                            domain = r.optString("domain"),
                            width = r.optInt("width"),
                            height = r.optInt("height"),
                            scalePercent = r.optInt("scale", 100),
                            security = r.optString("security", "Auto"),
                            mac = r.optString("mac"),
                        )
                    } ?: RemoteOptions(),
                    wol = WolConfig.fromJson(o.optJSONObject("wol")),
                    jumpHostId = o.optString("jump").takeIf { it.isNotEmpty() },
                    openMode = OpenMode.fromId(o.optString("openMode").takeIf { it.isNotEmpty() }),
                )
            }
        }

        /** 主机列表 → `hosts.json` 的文本。SSH 主机的打开方式只在不是「跟随全局」时写（`openMode`）。 */
        fun encodeHosts(hosts: List<HostProfile>): String {
            val arr = JSONArray()
            hosts.forEach { h ->
                arr.put(
                    JSONObject()
                        .put("id", h.id).put("name", h.name).put("host", h.host)
                        .put("port", h.port).put("username", h.username).put("auth", h.auth.name)
                        .put("protocol", h.protocol.name).put("keyId", h.keyId ?: "")
                        .apply {
                            if (h.protocol != Protocol.Ssh) {
                                val r = h.remote
                                put(
                                    "remote",
                                    JSONObject().put("via", r.viaHostId ?: "").put("quality", r.quality).put("domain", r.domain)
                                        .put("width", r.width).put("height", r.height).put("scale", r.scalePercent).put("security", r.security)
                                        .put("mac", r.mac),
                                )
                            }
                            h.wol?.let { put("wol", it.toJson()) }
                            if (h.protocol == Protocol.Ssh && h.jumpHostId != null) put("jump", h.jumpHostId)
                            if (h.protocol == Protocol.Ssh && h.openMode != OpenMode.FollowGlobal) put("openMode", h.openMode.id)
                        },
                )
            }
            return arr.toString(1)
        }
    }
}

/**
 * 主机的使用记录：置顶、最近一次连接时间。和 [HostProfile] 分开存——它们变了不能算「主机配置变了」
 * （SessionManager 按配置是否相等决定复用 SSH 连接）。SharedPreferences「host_usage」。
 */
class HostUsage(context: Context) {
    private val prefs = context.getSharedPreferences("host_usage", Context.MODE_PRIVATE)
    private val pinned = mutableStateMapOf<String, Boolean>()
    private val used = mutableStateMapOf<String, Long>()

    init {
        for ((k, v) in prefs.all) {
            when {
                k.startsWith("pin:") && v == true -> pinned[k.removePrefix("pin:")] = true
                k.startsWith("used:") && v is Long -> used[k.removePrefix("used:")] = v
            }
        }
    }

    fun isPinned(id: String) = pinned[id] == true
    fun lastUsed(id: String): Long = used[id] ?: 0L

    fun setPinned(id: String, on: Boolean) {
        if (on) pinned[id] = true else pinned.remove(id)
        prefs.edit().apply { if (on) putBoolean("pin:$id", true) else remove("pin:$id") }.apply()
    }

    fun markUsed(id: String, at: Long = System.currentTimeMillis()) {
        used[id] = at
        prefs.edit().putLong("used:$id", at).apply()
    }

    fun forget(id: String) {
        pinned.remove(id)
        used.remove(id)
        prefs.edit().remove("pin:$id").remove("used:$id").apply()
    }

    /** 首页排序：置顶在前（按最近使用），然后按最近使用，从没用过的按名字。 */
    fun sorted(hosts: List<HostProfile>): List<HostProfile> = hosts.sortedWith(
        compareByDescending<HostProfile> { isPinned(it.id) }
            .thenByDescending { lastUsed(it.id) }
            .thenBy { it.name.ifBlank { it.host }.lowercase() },
    )
}

