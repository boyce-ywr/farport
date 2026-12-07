package com.ywr.waypoint.data

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * 密钥库里的一把 SSH 密钥。这里只有可以公开的信息；
 * 私钥本体（OpenSSH 格式，可能带口令加密）和「记住的口令」都在 CredentialStore 里。
 */
data class SshKeyEntry(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    /** `ssh-ed25519` / `ssh-rsa` / `ecdsa-sha2-nistp256` … */
    val keyType: String,
    val bits: Int,
    val fingerprint: String,
    val publicKeyLine: String,
    /** 私钥本身是否有口令。 */
    val encrypted: Boolean,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val privateCredId get() = "key-$id.private"
    val passphraseCredId get() = "key-$id.pass"

    val typeLabel: String
        get() = when {
            keyType == "ssh-ed25519" -> "ed25519"
            keyType == "ssh-rsa" -> "RSA $bits"
            keyType.startsWith("ecdsa-") -> "ECDSA $bits"
            else -> keyType
        }
}

/** 密钥库的元数据，存 `filesDir/keys.json`。主线程读写（数据量很小）。 */
class KeyRepository(context: Context) {
    private val file = File(context.filesDir, "keys.json")
    val keys = mutableStateListOf<SshKeyEntry>().apply { addAll(load()) }

    fun get(id: String) = keys.firstOrNull { it.id == id }

    fun upsert(k: SshKeyEntry) {
        val i = keys.indexOfFirst { it.id == k.id }
        if (i >= 0) keys[i] = k else keys += k
        save()
    }

    fun delete(id: String) {
        keys.removeAll { it.id == id }
        save()
    }

    private fun load(): List<SshKeyEntry> {
        if (!file.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                SshKeyEntry(
                    id = o.getString("id"),
                    name = o.optString("name"),
                    keyType = o.optString("keyType"),
                    bits = o.optInt("bits"),
                    fingerprint = o.optString("fingerprint"),
                    publicKeyLine = o.optString("publicKey"),
                    encrypted = o.optBoolean("encrypted"),
                    createdAt = o.optLong("createdAt"),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun save() {
        val arr = JSONArray()
        keys.forEach { k ->
            arr.put(
                JSONObject()
                    .put("id", k.id).put("name", k.name).put("keyType", k.keyType).put("bits", k.bits)
                    .put("fingerprint", k.fingerprint).put("publicKey", k.publicKeyLine)
                    .put("encrypted", k.encrypted).put("createdAt", k.createdAt),
            )
        }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(arr.toString(1))
        tmp.renameTo(file)
    }
}
