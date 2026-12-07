package com.ywr.waypoint.core.ssh

import org.apache.sshd.common.NamedResource
import org.apache.sshd.common.config.keys.FilePasswordProvider
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.config.keys.PublicKeyEntry
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.common.util.security.SecurityUtils
import java.io.ByteArrayOutputStream
import java.security.KeyPair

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
     * 解析 OpenSSH（`BEGIN OPENSSH PRIVATE KEY`）或传统 PEM（RSA/EC/PKCS8）私钥。
     * @throws IllegalArgumentException 格式不认识、口令错误或缺口令
     */
    fun parsePrivateKey(privateKey: ByteArray, passphrase: CharArray?): KeyPair {
        SshEnvironment.ensureInitialized()
        val pw = passphrase?.let { FilePasswordProvider.of(String(it)) } ?: FilePasswordProvider.EMPTY
        val pairs = try {
            SecurityUtils.loadKeyPairIdentities(null, NamedResource.ofName("key"), privateKey.inputStream(), pw)
        } catch (e: Exception) {
            throw IllegalArgumentException("私钥解析失败：${e.message ?: e.javaClass.simpleName}", e)
        }
        return pairs?.firstOrNull() ?: throw IllegalArgumentException("没有识别出私钥（支持 OpenSSH / PEM 格式）")
    }

    fun publicKeyLine(kp: KeyPair, comment: String = ""): String =
        PublicKeyEntry.toString(kp.public) + if (comment.isBlank()) "" else " $comment"

    fun fingerprint(kp: KeyPair): String = KnownHosts.fingerprintOf(kp.public)
}
