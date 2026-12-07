package com.ywr.waypoint.data

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class AuthMethod { Password, PublicKey }

/** 连接类型。VNC / RDP 的会话在 M3 实现；M2 先把它们作为连接列表里的一等条目存下来。 */
enum class Protocol(val label: String, val defaultPort: Int, val available: Boolean) {
    Ssh("SSH", 22, true),
    Vnc("VNC", 5900, false),
    Rdp("RDP", 3389, false),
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
                    .put("protocol", h.protocol.name).put("keyId", h.keyId ?: ""),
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
