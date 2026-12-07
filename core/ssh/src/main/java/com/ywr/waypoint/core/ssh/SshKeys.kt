package com.ywr.waypoint.core.ssh

import com.ywr.waypoint.core.base.tx
import org.apache.sshd.common.NamedResource
import org.apache.sshd.common.config.keys.FilePasswordProvider
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.config.keys.PublicKeyEntry
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyEncryptionContext
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.common.util.security.SecurityUtils
import org.apache.sshd.putty.PuttyKeyUtils
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.KeyPair
import java.util.Base64

/** 私钥生成/解析/公钥展示。私钥格式解析全部收口在这里（D6：便于以后换实现）。 */
object SshKeys {

    class GeneratedKey(
        /** OpenSSH 格式私钥（未加密）文本字节，交给 CredentialStore 存。 */
        val privateKeyOpenSsh: ByteArray,
        /** `ssh-ed25519 AAAA... comment`，可直接追加进 authorized_keys。 */
        val publicKeyLine: String,
        val fingerprint: String,
    )

    fun generateEd25519(comment: String): GeneratedKey {
        SshEnvironment.ensureInitialized()
        val kp = KeyUtils.generateKeyPair(KeyPairProvider.SSH_ED25519, 256)
        val out = ByteArrayOutputStream()
        OpenSSHKeyPairResourceWriter.INSTANCE.writePrivateKey(kp, comment, null, out)
        return GeneratedKey(out.toByteArray(), publicKeyLine(kp, comment), KnownHosts.fingerprintOf(kp.public))
    }

    /**
     * 解析 OpenSSH（`BEGIN OPENSSH PRIVATE KEY`）或传统 PEM（RSA/EC/PKCS8）私钥。PPK 走 [importPrivateKey]。
     * @throws IllegalArgumentException 格式不认识、口令错误或缺口令
     */
    fun parsePrivateKey(privateKey: ByteArray, passphrase: CharArray?): KeyPair {
        SshEnvironment.ensureInitialized()
        val pw = passphrase?.let { FilePasswordProvider.of(String(it)) } ?: FilePasswordProvider.EMPTY
        val pairs = try {
            SecurityUtils.loadKeyPairIdentities(null, NamedResource.ofName("key"), privateKey.inputStream(), pw)
        } catch (e: Exception) {
            throw IllegalArgumentException(tx(R.string.ssh_failed_to_parse_the_private_key, e.message ?: e.javaClass.simpleName), e)
        }
        return pairs?.firstOrNull() ?: throw IllegalArgumentException(tx(R.string.ssh_no_private_key_recognised_openssh_pem))
    }

    fun publicKeyLine(kp: KeyPair, comment: String = ""): String =
        PublicKeyEntry.toString(kp.public) + if (comment.isBlank()) "" else " $comment"

    fun fingerprint(kp: KeyPair): String = KnownHosts.fingerprintOf(kp.public)

    // ── M2：密钥库（生成 / 导入 / 口令加密 / 导出） ──────────────────────────────

    enum class Algorithm(val label: String, internal val keyType: String, internal val bits: Int) {
        Ed25519("ed25519", KeyPairProvider.SSH_ED25519, 256),
        Rsa2048("RSA 2048", KeyPairProvider.SSH_RSA, 2048),
        Rsa4096("RSA 4096", KeyPairProvider.SSH_RSA, 4096),
    }

    enum class Format(val label: String) { OpenSsh("OpenSSH"), Pem("PEM"), Ppk("PuTTY PPK") }

    /** 一把解析好的密钥的展示信息。 */
    class KeyInfo(
        /** `ssh-ed25519` / `ssh-rsa` / `ecdsa-sha2-nistp256` … */
        val keyType: String,
        val bits: Int,
        val publicKeyLine: String,
        val fingerprint: String,
    )

    class ImportedKey(
        /** 统一转成 OpenSSH 格式后的私钥；[passphrase] 非空时已用它重新加密（AES-256-CTR + bcrypt KDF）。 */
        val privateKeyOpenSsh: ByteArray,
        val sourceFormat: Format,
        val info: KeyInfo,
    )

    /**
     * 生成一把新密钥。[passphrase] 非空则输出口令加密的 OpenSSH 私钥。
     * RSA 4096 在手机上要几秒，放后台线程。
     */
    fun generate(algorithm: Algorithm, comment: String, passphrase: CharArray? = null): GeneratedKey {
        SshEnvironment.ensureInitialized()
        val kp = KeyUtils.generateKeyPair(algorithm.keyType, algorithm.bits)
        return GeneratedKey(toOpenSsh(kp, comment, passphrase), publicKeyLine(kp, comment), KnownHosts.fingerprintOf(kp.public))
    }

    /** 把密钥对写成 OpenSSH 私钥文本；[passphrase] 非空则加密。 */
    fun toOpenSsh(kp: KeyPair, comment: String, passphrase: CharArray? = null): ByteArray {
        SshEnvironment.ensureInitialized()
        val ctx = passphrase?.takeIf { it.isNotEmpty() }?.let {
            OpenSSHKeyEncryptionContext().apply {
                cipherName = "AES"
                cipherType = "256"
                cipherMode = "CTR"
                password = String(it)
            }
        }
        val out = ByteArrayOutputStream()
        OpenSSHKeyPairResourceWriter.INSTANCE.writePrivateKey(kp, comment, ctx, out)
        return out.toByteArray()
    }

    /** 只看文本头判断格式；不认识返回 null。 */
    fun detectFormat(data: ByteArray): Format? {
        val head = String(data, 0, minOf(data.size, 4096), Charsets.ISO_8859_1)
        return when {
            head.trimStart().startsWith("PuTTY-User-Key-File-") -> Format.Ppk
            head.contains("-----BEGIN OPENSSH PRIVATE KEY-----") -> Format.OpenSsh
            Regex("-----BEGIN ([A-Z0-9]+ )?PRIVATE KEY-----").containsMatchIn(head) -> Format.Pem
            else -> null
        }
    }

    /** 私钥本身是否带口令加密（决定导入/连接时要不要问口令）。格式不认识时返回 false。 */
    fun isEncrypted(data: ByteArray): Boolean {
        val text = String(data, Charsets.ISO_8859_1)
        return when (detectFormat(data)) {
            Format.Ppk -> text.lineSequence()
                .firstOrNull { it.startsWith("Encryption:") }
                ?.substringAfter(':')?.trim()?.let { it != "none" } ?: false
            Format.Pem -> text.contains("Proc-Type: 4,ENCRYPTED") || text.contains("BEGIN ENCRYPTED PRIVATE KEY")
            Format.OpenSsh -> runCatching {
                val body = text.substringAfter("-----BEGIN OPENSSH PRIVATE KEY-----")
                    .substringBefore("-----END OPENSSH PRIVATE KEY-----")
                    .filterNot { it.isWhitespace() }
                val raw = Base64.getDecoder().decode(body)
                val magic = "openssh-key-v1\u0000".toByteArray(Charsets.US_ASCII)
                val buf = ByteBuffer.wrap(raw, magic.size, raw.size - magic.size)
                val len = buf.int
                val cipher = ByteArray(len).also { buf.get(it) }
                String(cipher, Charsets.US_ASCII) != "none"
            }.getOrDefault(false)
            null -> false
        }
    }

    /**
     * 导入 OpenSSH / PEM / PuTTY PPK 私钥，统一转存为 OpenSSH 格式。
     * @param passphrase 源私钥的口令（未加密传 null）
     * @param storePassphrase 转存时用的口令；null 表示转存为不加密（落库时仍由 CredentialStore 加密）
     * @throws IllegalArgumentException 格式不认识、口令错误或缺口令
     */
    fun importPrivateKey(
        data: ByteArray,
        passphrase: CharArray?,
        comment: String = "",
        storePassphrase: CharArray? = passphrase,
    ): ImportedKey {
        SshEnvironment.ensureInitialized()
        val format = detectFormat(data)
            ?: throw IllegalArgumentException(tx(R.string.ssh_no_private_key_recognised_openssh_pem_2))
        if (isEncrypted(data) && (passphrase == null || passphrase.isEmpty())) {
            throw IllegalArgumentException(tx(R.string.ssh_this_private_key_is_passphrase_protected))
        }
        val kp = when (format) {
            Format.Ppk -> parsePpk(data, passphrase)
            else -> parsePrivateKey(data, passphrase)
        }
        return ImportedKey(toOpenSsh(kp, comment, storePassphrase), format, info(kp, comment))
    }

    private fun parsePpk(data: ByteArray, passphrase: CharArray?): KeyPair {
        val pw = passphrase?.let { FilePasswordProvider.of(String(it)) } ?: FilePasswordProvider.EMPTY
        val pairs = try {
            PuttyKeyUtils.DEFAULT_INSTANCE.loadKeyPairs(null, NamedResource.ofName("key.ppk"), pw, data.inputStream())
        } catch (e: Exception) {
            val detail = e.message ?: e.javaClass.simpleName
            val hint = if (detail.contains("Argon2", true)) {
                tx(R.string.ssh_encrypted_ppk_v3_derives_its_key)
            } else {
                ""
            }
            throw IllegalArgumentException(tx(R.string.ssh_failed_to_parse_the_ppk, detail, hint), e)
        }
        return pairs?.firstOrNull() ?: throw IllegalArgumentException(tx(R.string.ssh_no_private_key_found_in_the))
    }

    fun info(kp: KeyPair, comment: String = ""): KeyInfo = KeyInfo(
        keyType = KeyUtils.getKeyType(kp.public),
        bits = KeyUtils.getKeySize(kp.public),
        publicKeyLine = publicKeyLine(kp, comment),
        fingerprint = KnownHosts.fingerprintOf(kp.public),
    )
}
