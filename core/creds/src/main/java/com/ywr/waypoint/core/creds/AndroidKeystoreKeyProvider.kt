package com.ywr.waypoint.core.creds

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * 主密钥放在 Android Keystore（能用 StrongBox/TEE 时由系统决定），不可导出。
 * M1 不挂生物识别（`setUserAuthenticationRequired` 留到 M2）。
 */
class AndroidKeystoreKeyProvider(private val alias: String = DEFAULT_ALIAS) : MasterKeyProvider {

    @Volatile private var cached: SecretKey? = null

    @Synchronized
    override fun getOrCreateKey(): SecretKey {
        cached?.let { return it }
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey
        val key = existing ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
            generateKey()
        }
        cached = key
        return key
    }

    companion object {
        const val DEFAULT_ALIAS = "waypoint.master.v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    }
}

/** App 用的默认实现：Keystore 主密钥 + `noBackupFilesDir/creds/` 下的密文文件（不进系统备份）。 */
fun androidCredentialStore(context: Context): CredentialStore =
    AesGcmCredentialStore(
        AndroidKeystoreKeyProvider(),
        FileBlobStorage(File(context.noBackupFilesDir, "creds")),
    )
