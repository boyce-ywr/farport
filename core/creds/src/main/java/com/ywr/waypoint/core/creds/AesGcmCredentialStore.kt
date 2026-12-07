package com.ywr.waypoint.core.creds

import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 提供主密钥。Android 上由 [AndroidKeystoreKeyProvider] 实现；单测用软件密钥。 */
fun interface MasterKeyProvider {
    fun getOrCreateKey(): SecretKey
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
 * 密文格式（version 1）：`[0x01][ivLen:1][iv][ciphertext||tag(128bit)]`。
 * AAD = `"waypoint-cred:v1:" + id`，把密文绑死在 id 上：把 A 的密文文件改名成 B 不能解出来。
 * IV 由 Cipher 自己生成（Android Keystore 强制 randomized encryption，不允许调用方指定 IV）。
 */
class AesGcmCredentialStore(
    private val keyProvider: MasterKeyProvider,
    private val storage: BlobStorage,
) : CredentialStore {

    override fun put(id: String, secret: ByteArray) {
        validateId(id)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        try {
            cipher.init(Cipher.ENCRYPT_MODE, keyProvider.getOrCreateKey())
            cipher.updateAAD(aad(id))
            val ct = cipher.doFinal(secret)
            val iv = cipher.iv
            val blob = ByteBuffer.allocate(2 + iv.size + ct.size)
                .put(VERSION).put(iv.size.toByte()).put(iv).put(ct).array()
            storage.write(id, blob)
        } catch (e: GeneralSecurityException) {
            throw CredentialException("加密凭据失败：$id", e)
        }
    }

    override fun get(id: String): ByteArray? {
        validateId(id)
        val blob = storage.read(id) ?: return null
        try {
            if (blob.size < 2 || blob[0] != VERSION) throw CredentialException("凭据格式不认识：$id")
            val ivLen = blob[1].toInt() and 0xff
            if (ivLen < 12 || blob.size < 2 + ivLen + TAG_BITS / 8) throw CredentialException("凭据已损坏：$id")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                keyProvider.getOrCreateKey(),
                GCMParameterSpec(TAG_BITS, blob, 2, ivLen),
            )
            cipher.updateAAD(aad(id))
            return cipher.doFinal(blob, 2 + ivLen, blob.size - 2 - ivLen)
        } catch (e: GeneralSecurityException) {
            throw CredentialException("解密凭据失败（被篡改或主密钥已失效）：$id", e)
        }
    }

    override fun delete(id: String) {
        validateId(id)
        storage.delete(id)
    }

    override fun contains(id: String): Boolean = storage.read(id) != null

    override fun ids(): Set<String> = storage.ids()

    private fun aad(id: String) = "waypoint-cred:v1:$id".toByteArray(Charsets.UTF_8)

    private fun validateId(id: String) {
        require(id.isNotEmpty() && id.length <= 128 && id.all { it.isLetterOrDigit() || it in "-_." }) {
            "凭据 id 只允许字母数字和 -_.：$id"
        }
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
        private const val VERSION: Byte = 1
    }
}
