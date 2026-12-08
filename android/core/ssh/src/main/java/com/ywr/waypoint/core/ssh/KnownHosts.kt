package com.ywr.waypoint.core.ssh

import com.ywr.waypoint.core.base.tx
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.config.keys.PublicKeyEntry
import org.apache.sshd.common.digest.BuiltinDigests
import java.io.File
import java.security.PublicKey

/**
 * known_hosts 风格的主机指纹记录：一行一条 `<host 或 [host]:port> <keytype> <base64>`，
 * 与 OpenSSH 非哈希格式兼容（可以直接拷给 `ssh -o UserKnownHostsFile=` 用）。
 * 同一主机只保留一条记录（按主机名替换）。
 */
class KnownHosts(private val file: File) {

    data class Entry(val hostName: String, val key: PublicKey) {
        val keyType: String get() = KeyUtils.getKeyType(key)
        val fingerprint: String get() = fingerprintOf(key)
    }

    sealed interface Match {
        data object Unknown : Match
        data object Trusted : Match
        data class Changed(val previous: Entry) : Match
    }

    @Synchronized
    fun entries(): List<Entry> {
        if (!file.isFile) return emptyList()
        return file.readLines().mapNotNull(::parseLine)
    }

    @Synchronized
    fun check(target: SshTarget, key: PublicKey): Match {
        val existing = entries().firstOrNull { it.hostName == target.knownHostsName } ?: return Match.Unknown
        return if (KeyUtils.compareKeys(existing.key, key)) Match.Trusted else Match.Changed(existing)
    }

    @Synchronized
    fun save(target: SshTarget, key: PublicKey) {
        val name = target.knownHostsName
        val kept = entries().filterNot { it.hostName == name }
        val lines = (kept.map { formatLine(it.hostName, it.key) } + formatLine(name, key))
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(lines.joinToString("\n", postfix = "\n"))
        if (!tmp.renameTo(file)) {
            tmp.delete()
            error(tx(R.string.ssh_failed_to_write_known_hosts, file))
        }
    }

    @Synchronized
    fun remove(hostName: String) {
        val kept = entries().filterNot { it.hostName == hostName }
        file.writeText(kept.joinToString("\n", postfix = if (kept.isEmpty()) "" else "\n") { formatLine(it.hostName, it.key) })
    }

    private fun parseLine(line: String): Entry? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return null
        val sp = trimmed.indexOf(' ')
        if (sp <= 0) return null
        return runCatching {
            val key = PublicKeyEntry.parsePublicKeyEntry(trimmed.substring(sp + 1).trim())
                .resolvePublicKey(null, null, null)
            Entry(trimmed.substring(0, sp), key)
        }.getOrNull()
    }

    private fun formatLine(hostName: String, key: PublicKey) = "$hostName ${PublicKeyEntry.toString(key)}"

    companion object {
        fun fingerprintOf(key: PublicKey): String = KeyUtils.getFingerPrint(BuiltinDigests.sha256, key)
    }
}
