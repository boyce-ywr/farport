package com.ywr.waypoint.data

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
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
     * 画质档位（RemoteQuality 的名字）；空 = 协议默认：VNC「高」，RDP「低」（D14：RDP 高画质 1080p 内存超 300 MB）。
     */
    val quality: String = "",
    val domain: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val scalePercent: Int = 100,
    /** RdpSecurity 的名字。 */
    val security: String = "Auto",
) {
    /** 实际生效的画质：没选过就用协议默认；RDP 只有「高 / 低」两档。 */
    fun effectiveQuality(protocol: Protocol): String = when (protocol) {
        Protocol.Rdp -> if (quality == "High") "High" else "Low"
        else -> quality.ifEmpty { "High" }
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
) {
    val passwordCredId get() = "host-$id.password"
    val keyCredId get() = "host-$id.key"
    val keyPassphraseCredId get() = "host-$id.keypass"
    val address: String
        get() {
            val hostPort = host + if (port == protocol.defaultPort) "" else ":$port"
            return if (username.isBlank()) hostPort else "$username@$hostPort"
        }
}

/** 主机列表，存 `filesDir/hosts.json`。主线程读写（数据量很小）。 */
class HostRepository(context: Context) {
    private val file = File(context.filesDir, "hosts.json")
    val hosts = mutableStateListOf<HostProfile>().apply { addAll(load()) }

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

    private fun load(): List<HostProfile> {
        if (!file.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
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
                        )
                    } ?: RemoteOptions(),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun save() {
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
                                    .put("width", r.width).put("height", r.height).put("scale", r.scalePercent).put("security", r.security),
                            )
                        }
                    },
            )
        }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(arr.toString(1))
        tmp.renameTo(file)
    }
}

/** 少量全局设置。 */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var scrollbackRows: Int
        get() = prefs.getInt("scrollback", 50_000)
        set(v) = prefs.edit().putInt("scrollback", v).apply()

    var fontSizeSp: Float
        get() = prefs.getFloat("font_size", 13f)
        set(v) = prefs.edit().putFloat("font_size", v).apply()

    /** 凭据是否挂了生物识别锁（存储层的 protectNewSecrets 跟着它走）。 */
    var biometricLock: Boolean
        get() = prefs.getBoolean("biometric_lock", false)
        set(v) = prefs.edit().putBoolean("biometric_lock", v).apply()

    /** 用户在首页点过「以后再说」，不再主动弹存储授权引导。 */
    var storagePromptDismissed: Boolean
        get() = prefs.getBoolean("storage_prompt_dismissed", false)
        set(v) = prefs.edit().putBoolean("storage_prompt_dismissed", v).apply()

    companion object {
        val SCROLLBACK_CHOICES = listOf(10_000, 50_000, 100_000, 200_000)
    }
}
