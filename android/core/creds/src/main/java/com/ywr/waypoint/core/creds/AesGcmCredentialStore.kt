package com.ywr.waypoint.core.creds

import com.ywr.waypoint.core.base.tx
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 提供主密钥。Android 上由 [AndroidKeystoreKeyProvider] 实现；单测用软件密钥。 */
fun interface MasterKeyProvider {
    fun getOrCreateKey(): SecretKey

    /**
     * [e] 是不是「这把密钥要求用户先验证身份，而最近没验证过」。
     * 只有挂了生物识别的 Keystore 密钥会出现这种情况；默认 false。
     */
    fun isUserAuthenticationRequired(e: Exception): Boolean = false
}

/** 密文块的持久化后端；只见密文。 */
interface BlobStorage {
    fun read(id: String): ByteArray?
    fun write(id: String, blob: ByteArray)
    fun delete(id: String)
    fun ids(): Set<String>
}

/**
 * AES-256-GCM 包裹的 [CredentialStore]。
 *
 * 密文格式：`[version:1][ivLen:1][iv][ciphertext||tag(128bit)]`。
 * - version 1：用普通主密钥（[keyProvider]）加密
 * - version 2：用「需要身份验证」的主密钥（[protectedKeyProvider]）加密——M2 的生物识别锁
 *
 * AAD = `"waypoint-cred:v<version>:" + id`，把密文绑死在 id 上：把 A 的密文文件改名成 B 不能解出来。
 * IV 由 Cipher 自己生成（Android Keystore 强制 randomized encryption，不允许调用方指定 IV）。
 *
 * 开/关生物识别锁 = 把 [protectNewSecrets] 置位 + [rewrapAll] 把已有密文换一把钥匙重新包一遍。
 */
class AesGcmCredentialStore(
    private val keyProvider: MasterKeyProvider,
    private val storage: BlobStorage,
    private val protectedKeyProvider: MasterKeyProvider? = null,
) : CredentialStore {

    /** 新写入的凭据是否用受保护的主密钥加密。没有配置 [protectedKeyProvider] 时无效。 */
    @Volatile var protectNewSecrets: Boolean = false

    private fun providerFor(version: Byte, id: String): MasterKeyProvider = when (version) {
        VERSION_PLAIN -> keyProvider
        VERSION_PROTECTED -> protectedKeyProvider ?: throw CredentialException(tx(R.string.creds_this_credential_uses_the_biometric_lock, id))
        else -> throw CredentialException(tx(R.string.creds_unrecognised_credential_format, id))
    }

    override fun put(id: String, secret: ByteArray) {
        validateId(id)
        val version = if (protectNewSecrets && protectedKeyProvider != null) VERSION_PROTECTED else VERSION_PLAIN
        storage.write(id, encrypt(id, secret, version))
    }

    private fun encrypt(id: String, secret: ByteArray, version: Byte): ByteArray {
        val provider = providerFor(version, id)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        try {
            cipher.init(Cipher.ENCRYPT_MODE, provider.getOrCreateKey())
            cipher.updateAAD(aad(id, version))
            val ct = cipher.doFinal(secret)
            val iv = cipher.iv
            return ByteBuffer.allocate(2 + iv.size + ct.size)
                .put(version).put(iv.size.toByte()).put(iv).put(ct).array()
        } catch (e: GeneralSecurityException) {
            if (provider.isUserAuthenticationRequired(e)) throw CredentialLockedException(id, e)
            throw CredentialException(tx(R.string.creds_failed_to_encrypt_credential, id), e)
        }
    }

    override fun get(id: String): ByteArray? {
        validateId(id)
        val blob = storage.read(id) ?: return null
        return decrypt(id, blob)
    }

    private fun decrypt(id: String, blob: ByteArray): ByteArray {
        if (blob.size < 2) throw CredentialException(tx(R.string.creds_credential_is_corrupted, id))
        val version = blob[0]
        val provider = providerFor(version, id)
        try {
            val ivLen = blob[1].toInt() and 0xff
            if (ivLen < 12 || blob.size < 2 + ivLen + TAG_BITS / 8) throw CredentialException(tx(R.string.creds_credential_is_corrupted, id))
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                provider.getOrCreateKey(),
                GCMParameterSpec(TAG_BITS, blob, 2, ivLen),
            )
            cipher.updateAAD(aad(id, version))
            return cipher.doFinal(blob, 2 + ivLen, blob.size - 2 - ivLen)
        } catch (e: GeneralSecurityException) {
            if (provider.isUserAuthenticationRequired(e)) throw CredentialLockedException(id, e)
            throw CredentialException(tx(R.string.creds_failed_to_decrypt_credential_tampered_with, id), e)
        }
    }

    override fun delete(id: String) {
        validateId(id)
        storage.delete(id)
    }

    override fun contains(id: String): Boolean = storage.read(id) != null

    override fun ids(): Set<String> = storage.ids()

    /** 这条凭据当前是否由受保护的主密钥加密；不存在返回 false。 */
    fun isProtected(id: String): Boolean = storage.read(id)?.firstOrNull() == VERSION_PROTECTED

    /**
     * 把所有凭据换成用（[protect] = true）受保护的 /（false）普通的主密钥重新加密，并同步设置 [protectNewSecrets]。
     * 两个方向都要先解开受保护的密文或用受保护的密钥加密，所以调用前必须刚做过身份验证，
     * 否则抛 [CredentialLockedException]（此时一条都不会被改动：先全部在内存里转换完，再统一落盘）。
     * @return 重新加密了多少条
     */
    fun rewrapAll(protect: Boolean): Int {
        val target = if (protect) VERSION_PROTECTED else VERSION_PLAIN
        if (protect && protectedKeyProvider == null) throw CredentialException(tx(R.string.creds_the_biometric_lock_isn_t_supported))
        val pending = ArrayList<Pair<String, ByteArray>>()
        for (id in storage.ids()) {
            val blob = storage.read(id) ?: continue
            if (blob.isNotEmpty() && blob[0] == target) continue
            val plain = decrypt(id, blob)
            try {
                pending += id to encrypt(id, plain, target)
            } finally {
                plain.fill(0)
            }
        }
        for ((id, blob) in pending) storage.write(id, blob)
        protectNewSecrets = protect
        return pending.size
    }

    private fun aad(id: String, version: Byte) = "waypoint-cred:v$version:$id".toByteArray(Charsets.UTF_8)

    private fun validateId(id: String) {
        require(id.isNotEmpty() && id.length <= 128 && id.all { it.isLetterOrDigit() || it in "-_." }) {
            tx(R.string.creds_credential_ids_may_only_contain_letters, id)
        }
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
        private const val VERSION_PLAIN: Byte = 1
        private const val VERSION_PROTECTED: Byte = 2
    }
}
