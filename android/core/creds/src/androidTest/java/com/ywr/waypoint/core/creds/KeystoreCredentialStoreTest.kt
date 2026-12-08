package com.ywr.waypoint.core.creds

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 在真机/redroid 上验证 Android Keystore 主密钥能用、且跨实例（模拟重启）可解。 */
@RunWith(AndroidJUnit4::class)
class KeystoreCredentialStoreTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(ctx.cacheDir, "creds-test").apply { deleteRecursively() }

    @Test fun keystoreRoundTripAcrossInstances() {
        val alias = "waypoint.test.master"
        AesGcmCredentialStore(AndroidKeystoreKeyProvider(alias), FileBlobStorage(dir)).putString("pw", "s3cret")
        val reopened = AesGcmCredentialStore(AndroidKeystoreKeyProvider(alias), FileBlobStorage(dir))
        assertEquals("s3cret", reopened.getString("pw"))
    }

    @Test fun differentAliasCannotDecrypt() {
        AesGcmCredentialStore(AndroidKeystoreKeyProvider("waypoint.test.a"), FileBlobStorage(dir)).putString("x", "1")
        val other = AesGcmCredentialStore(AndroidKeystoreKeyProvider("waypoint.test.b"), FileBlobStorage(dir))
        assertThrows(CredentialException::class.java) { other.get("x") }
    }
}
