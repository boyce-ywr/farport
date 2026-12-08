package com.ywr.waypoint.core.creds

import com.ywr.waypoint.core.base.tx
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * 主密钥放在 Android Keystore（能用 StrongBox/TEE 时由系统决定），不可导出。
 *
 * [userAuthValiditySeconds] 为 null：普通主密钥，随时可用（M1 的行为）。
 * 非 null：**需要身份验证的主密钥**（M2 的生物识别锁）——只有在用户最近这么多秒内通过了
 * 强生物识别（指纹/面容，Class 3）或锁屏密码验证时，Keystore 才肯用它做加解密；否则
 * `Cipher.init` 抛 [UserNotAuthenticatedException]。这是 Keystore/TEE 强制的，不是应用层的一个 if。
 */
class AndroidKeystoreKeyProvider(
    private val alias: String = DEFAULT_ALIAS,
    private val userAuthValiditySeconds: Int? = null,
) : MasterKeyProvider {

    @Volatile private var cached: SecretKey? = null

    @Synchronized
    override fun getOrCreateKey(): SecretKey {
        cached?.let { return it }
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey
        val key = existing ?: generate()
        cached = key
        return key
    }

    private fun generate(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
        val validity = userAuthValiditySeconds
        if (validity != null) {
            spec.setUserAuthenticationRequired(true)
            // 新录入一个指纹不应该让所有凭据作废（锁屏被整个移除时系统仍会让密钥失效）
            spec.setInvalidatedByBiometricEnrollment(false)
            if (Build.VERSION.SDK_INT >= 30) {
                spec.setUserAuthenticationParameters(
                    validity,
                    KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
                )
            } else {
                @Suppress("DEPRECATION")
                spec.setUserAuthenticationValidityDurationSeconds(validity)
            }
        }
        return try {
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
                init(spec.build())
                generateKey()
            }
        } catch (e: GeneralSecurityException) {
            throw if (validity != null) {
                CredentialException(tx(R.string.creds_failed_to_create_the_protected_master), e)
            } else {
                CredentialException(tx(R.string.creds_failed_to_create_the_master_key), e)
            }
        } catch (e: IllegalStateException) {
            // 没有设置安全锁屏时，部分系统版本在这里抛 IllegalStateException
            throw CredentialException(tx(R.string.creds_failed_to_create_the_protected_master), e)
        }
    }

    override fun isUserAuthenticationRequired(e: Exception): Boolean =
        generateSequence<Throwable>(e) { it.cause }.any { it is UserNotAuthenticatedException }

    /** 密钥是否已被系统永久作废（比如用户把锁屏整个关掉了）。作废后里面的凭据无法恢复，只能 [delete] 后重建。 */
    fun isPermanentlyInvalidated(e: Exception): Boolean =
        generateSequence<Throwable>(e) { it.cause }.any { it is KeyPermanentlyInvalidatedException }

    @Synchronized
    fun exists(): Boolean = runCatching {
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.containsAlias(alias)
    }.getOrDefault(false)

    @Synchronized
    fun delete() {
        cached = null
        runCatching { KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.deleteEntry(alias) }
    }

    companion object {
        const val DEFAULT_ALIAS = "waypoint.master.v1"
        const val PROTECTED_ALIAS = "waypoint.master.auth.v1"

        /** 验证一次身份后，受保护的主密钥可用多久。 */
        const val UNLOCK_VALIDITY_SECONDS = 300
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    }
}

/** App 用的默认实现：Keystore 主密钥 + `noBackupFilesDir/creds/` 下的密文文件（不进系统备份）。 */
fun androidCredentialStore(context: Context): AesGcmCredentialStore =
    AesGcmCredentialStore(
        AndroidKeystoreKeyProvider(),
        FileBlobStorage(File(context.noBackupFilesDir, "creds")),
        protectedKeyProvider = AndroidKeystoreKeyProvider(
            AndroidKeystoreKeyProvider.PROTECTED_ALIAS,
            AndroidKeystoreKeyProvider.UNLOCK_VALIDITY_SECONDS,
        ),
    )
