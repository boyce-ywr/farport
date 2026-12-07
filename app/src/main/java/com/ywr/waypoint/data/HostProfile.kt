package com.ywr.waypoint.data

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class AuthMethod { Password, PublicKey }

/** 一台保存的主机。只存「怎么连」，不存任何秘密——秘密在 CredentialStore 里按 [credentialId] 取。 */
data class HostProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val host: String,
    val port: Int = 22,
    val username: String,
    val auth: AuthMethod = AuthMethod.Password,
) {
    val passwordCredId get() = "host-$id.password"
    val keyCredId get() = "host-$id.key"
    val keyPassphraseCredId get() = "host-$id.keypass"
    val address get() = "$username@$host" + if (port == 22) "" else ":$port"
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
                    .put("port", h.port).put("username", h.username).put("auth", h.auth.name),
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

    companion object {
        val SCROLLBACK_CHOICES = listOf(10_000, 50_000, 100_000, 200_000)
    }
}
