package com.ywr.waypoint.core.vnc

import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.util.Random
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

class DesTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test
    fun fipsVector() {
        // 经典测试向量：key 133457799BBCDFF1，明文 0123456789ABCDEF → 85E813540F0AB405
        assertArrayEquals(hex("85E813540F0AB405"), Des.encrypt(hex("133457799BBCDFF1"), hex("0123456789ABCDEF")))
    }

    @Test
    fun matchesJdkDes() {
        val rnd = Random(42)
        val cipher = Cipher.getInstance("DES/ECB/NoPadding")
        repeat(200) {
            val key = ByteArray(8).also(rnd::nextBytes)
            val data = ByteArray(16).also(rnd::nextBytes)
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "DES"))
            assertArrayEquals(cipher.doFinal(data), Des.encrypt(key, data))
        }
    }

    @Test
    fun vncResponseUsesBitReversedPasswordAsKey() {
        val challenge = hex("00112233445566778899AABBCCDDEEFF")
        // "password" 每个字节位序反转后作 DES 密钥（libvncserver 的 vncEncryptBytes 同此）
        val key = "password".map { c ->
            var v = c.code
            var r = 0
            repeat(8) { r = (r shl 1) or (v and 1); v = v ushr 1 }
            r.toByte()
        }.toByteArray()
        val cipher = Cipher.getInstance("DES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "DES"))
        assertArrayEquals(cipher.doFinal(challenge), RfbSecurity.vncResponse(challenge, "password".toCharArray()))
        // 超过 8 位的部分被忽略
        assertArrayEquals(RfbSecurity.vncResponse(challenge, "password".toCharArray()), RfbSecurity.vncResponse(challenge, "password123".toCharArray()))
    }
}
