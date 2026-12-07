package com.ywr.waypoint.core.creds

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class AesGcmCredentialStoreTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private val key = newKey()
    private val storage = InMemoryBlobStorage()
    private val store = AesGcmCredentialStore({ key }, storage)

    @Test fun roundTrip() {
        val secret = "-----BEGIN OPENSSH PRIVATE KEY-----\nabc\n".toByteArray()
        store.put("host-1.key", secret)
        assertArrayEquals(secret, store.get("host-1.key"))
        assertTrue(store.contains("host-1.key"))
        assertEquals(setOf("host-1.key"), store.ids())
    }

    @Test fun stringHelpersAndUnicode() {
        store.putString("pw", "口令 p@ss🔑")
        assertEquals("口令 p@ss🔑", store.getString("pw"))
    }

    @Test fun emptySecret() {
        store.put("empty", ByteArray(0))
        assertArrayEquals(ByteArray(0), store.get("empty"))
    }

    @Test fun storedBlobIsNotPlaintextAndUsesFreshIv() {
        val secret = "hunter2hunter2hunter2".toByteArray()
        store.put("a", secret)
        val first = storage.raw("a")!!.copyOf()
        assertFalse(String(first, Charsets.ISO_8859_1).contains("hunter2"))
        store.put("a", secret)
        val second = storage.raw("a")!!
        // 同一明文两次加密，密文必须不同（随机 IV）
        assertFalse(first.contentEquals(second))
        assertArrayEquals(secret, store.get("a"))
    }

    @Test fun missingReturnsNull() {
        assertNull(store.get("nope"))
        assertFalse(store.contains("nope"))
    }

    @Test fun deleteRemoves() {
        store.putString("x", "1")
        store.delete("x")
        assertNull(store.get("x"))
    }

    @Test fun tamperedCiphertextIsRejected() {
        store.putString("t", "secret")
        val blob = storage.raw("t")!!
        blob[blob.size - 1] = (blob[blob.size - 1].toInt() xor 1).toByte()
        assertThrows(CredentialException::class.java) { store.get("t") }
    }

    @Test fun ciphertextIsBoundToId() {
        store.putString("alice", "secret")
        storage.write("bob", storage.raw("alice")!!)
        assertThrows(CredentialException::class.java) { store.get("bob") }
    }

    @Test fun wrongMasterKeyFails() {
        store.putString("k", "secret")
        val other = AesGcmCredentialStore({ newKey() }, storage)
        assertThrows(CredentialException::class.java) { other.get("k") }
    }

    @Test fun unknownVersionRejected() {
        storage.write("v", byteArrayOf(9, 12) + ByteArray(40))
        assertThrows(CredentialException::class.java) { store.get("v") }
    }

    @Test fun invalidIdRejected() {
        assertThrows(IllegalArgumentException::class.java) { store.putString("../etc", "x") }
        assertThrows(IllegalArgumentException::class.java) { store.putString("", "x") }
    }

    @Test fun fileStoragePersistsAcrossInstances() {
        val dir = tmp.newFolder("creds")
        AesGcmCredentialStore({ key }, FileBlobStorage(dir)).putString("persist", "v1")
        val reopened = AesGcmCredentialStore({ key }, FileBlobStorage(dir))
        assertEquals("v1", reopened.getString("persist"))
        assertEquals(setOf("persist"), reopened.ids())
        val onDisk = dir.listFiles()!!.single().readBytes()
        assertNotEquals("v1", String(onDisk))
        assertFalse(String(onDisk, Charsets.ISO_8859_1).contains("v1"))
    }
}
