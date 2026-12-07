package com.ywr.waypoint.core.creds

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.InvalidKeyException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * 生物识别锁的存储层逻辑。真正的 Keystore「需要身份验证」行为没法在 JVM 上跑，
 * 这里用一个可以随时「上锁」的软件密钥模拟：上锁时取密钥抛 InvalidKeyException，
 * 并通过 [MasterKeyProvider.isUserAuthenticationRequired] 认领——和真机上 UserNotAuthenticatedException 的路径一致。
 */
class ProtectedKeyTest {
    private class LockableProvider : MasterKeyProvider {
        private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        var locked = false
        var uses = 0

        override fun getOrCreateKey(): SecretKey {
            if (locked) throw NotAuthenticated()
            uses++
            return key
        }

        override fun isUserAuthenticationRequired(e: Exception) = e is NotAuthenticated

        class NotAuthenticated : InvalidKeyException("User not authenticated")
    }

    private val plainKey: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val protectedProvider = LockableProvider()
    private val storage = InMemoryBlobStorage()
    private val store = AesGcmCredentialStore({ plainKey }, storage, protectedProvider)

    @Test fun plainByDefaultEvenWhenProtectedKeyIsAvailable() {
        store.put("a", "secret".toByteArray())
        assertFalse(store.isProtected("a"))
        assertEquals(0, protectedProvider.uses)
        assertEquals(1, storage.raw("a")!![0].toInt())
    }

    @Test fun protectedSecretsNeedAuthentication() {
        store.protectNewSecrets = true
        store.put("key", "PRIVATE".toByteArray())
        assertTrue(store.isProtected("key"))
        assertEquals(2, storage.raw("key")!![0].toInt())
        assertArrayEquals("PRIVATE".toByteArray(), store.get("key"))

        protectedProvider.locked = true
        val e = assertThrows(CredentialLockedException::class.java) { store.get("key") }
        assertTrue(e.message!!.contains("验证身份"))
        assertThrows(CredentialLockedException::class.java) { store.put("other", byteArrayOf(1)) }
        assertFalse("上锁时写入失败不能留下半截数据", store.contains("other"))

        // 验证身份之后同一个操作重试即可
        protectedProvider.locked = false
        assertArrayEquals("PRIVATE".toByteArray(), store.get("key"))
    }

    @Test fun plainSecretsStayReadableWhileLocked() {
        store.put("old", "v1".toByteArray())
        store.protectNewSecrets = true
        protectedProvider.locked = true
        assertArrayEquals("没迁移的旧凭据不受影响", "v1".toByteArray(), store.get("old"))
    }

    @Test fun rewrapAllToProtectedAndBack() {
        store.put("a", "one".toByteArray())
        store.put("b", "two".toByteArray())
        store.put("c", ByteArray(0))

        assertEquals(3, store.rewrapAll(protect = true))
        assertTrue(store.protectNewSecrets)
        assertTrue(listOf("a", "b", "c").all(store::isProtected))
        assertArrayEquals("one".toByteArray(), store.get("a"))
        assertArrayEquals(ByteArray(0), store.get("c"))
        assertEquals("已经是目标状态的不重复处理", 0, store.rewrapAll(protect = true))

        store.put("d", "new".toByteArray())
        assertTrue("开启后新写入的也受保护", store.isProtected("d"))

        assertEquals(4, store.rewrapAll(protect = false))
        assertFalse(store.protectNewSecrets)
        assertTrue(listOf("a", "b", "c", "d").none(store::isProtected))
        protectedProvider.locked = true
        assertArrayEquals("关闭后不再需要验证", "two".toByteArray(), store.get("b"))
    }

    @Test fun rewrapIsAllOrNothingWhenLocked() {
        store.put("a", "one".toByteArray())
        store.put("b", "two".toByteArray())
        val before = listOf("a", "b").associateWith { storage.raw(it)!!.copyOf() }
        protectedProvider.locked = true
        assertThrows(CredentialLockedException::class.java) { store.rewrapAll(protect = true) }
        assertFalse(store.protectNewSecrets)
        for ((id, blob) in before) assertArrayEquals("失败时一条都不能动", blob, storage.raw(id))

        // 反方向：已保护的在没验证时也关不掉
        protectedProvider.locked = false
        store.rewrapAll(protect = true)
        val protectedBlobs = listOf("a", "b").associateWith { storage.raw(it)!!.copyOf() }
        protectedProvider.locked = true
        assertThrows(CredentialLockedException::class.java) { store.rewrapAll(protect = false) }
        assertTrue(store.protectNewSecrets)
        for ((id, blob) in protectedBlobs) assertArrayEquals(blob, storage.raw(id))
    }

    @Test fun versionIsBoundIntoTheCiphertext() {
        // 把 v1 密文的版本字节改成 2（或反过来）不能骗过解密：AAD 里带版本，而且用的是另一把钥匙
        store.put("x", "data".toByteArray())
        val blob = storage.raw("x")!!.copyOf().also { it[0] = 2 }
        storage.write("x", blob)
        val e = assertThrows(CredentialException::class.java) { store.get("x") }
        assertFalse(e is CredentialLockedException)
    }

    @Test fun withoutProtectedProviderTheFlagIsIgnoredAndV2IsRejected() {
        val bare = AesGcmCredentialStore({ plainKey }, storage)
        bare.protectNewSecrets = true
        bare.put("p", "x".toByteArray())
        assertFalse(bare.isProtected("p"))
        assertThrows(CredentialException::class.java) { bare.rewrapAll(protect = true) }

        store.protectNewSecrets = true
        store.put("q", "y".toByteArray())
        val e = assertThrows(CredentialException::class.java) { bare.get("q") }
        assertTrue(e.message!!.contains("生物识别锁"))
    }

    @Test fun unknownVersionIsRejected() {
        store.put("z", "data".toByteArray())
        storage.write("z", storage.raw("z")!!.copyOf().also { it[0] = 9 })
        assertThrows(CredentialException::class.java) { store.get("z") }
        storage.write("z", byteArrayOf(1))
        assertThrows(CredentialException::class.java) { store.get("z") }
    }
}
