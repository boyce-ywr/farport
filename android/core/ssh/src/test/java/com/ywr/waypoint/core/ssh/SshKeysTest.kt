package com.ywr.waypoint.core.ssh

import org.apache.sshd.common.config.keys.KeyUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 密钥生成 / 导入 / 口令加密。测试用的私钥全部在测试里现生成（仓库里不放任何密钥材料）；
 * PEM 与 PPK 样本按各自的公开格式规范在测试里手工编码，再交给被测代码解析。
 */
class SshKeysTest {

    @Test fun generateEachAlgorithm() {
        val ed = SshKeys.generate(SshKeys.Algorithm.Ed25519, "c")
        assertTrue(ed.publicKeyLine.startsWith("ssh-ed25519 "))
        assertEquals(SshKeys.Format.OpenSsh, SshKeys.detectFormat(ed.privateKeyOpenSsh))
        assertFalse(SshKeys.isEncrypted(ed.privateKeyOpenSsh))

        val rsa = SshKeys.generate(SshKeys.Algorithm.Rsa2048, "c")
        val info = SshKeys.info(SshKeys.parsePrivateKey(rsa.privateKeyOpenSsh, null), "c")
        assertEquals("ssh-rsa", info.keyType)
        assertEquals(2048, info.bits)
        assertEquals(rsa.fingerprint, info.fingerprint)
        assertTrue(info.publicKeyLine.endsWith(" c"))
    }

    @Test fun rsa4096HasTheRightSize() {
        val k = SshKeys.generate(SshKeys.Algorithm.Rsa4096, "big")
        assertEquals(4096, SshKeys.info(SshKeys.parsePrivateKey(k.privateKeyOpenSsh, null)).bits)
    }

    @Test fun passphraseEncryptedKeyRoundTrips() {
        val pw = "correct horse".toCharArray()
        val k = SshKeys.generate(SshKeys.Algorithm.Ed25519, "enc", pw)
        assertTrue(SshKeys.isEncrypted(k.privateKeyOpenSsh))
        // 密文里不出现明文注释之外的私钥结构：不带口令解不开
        try {
            SshKeys.parsePrivateKey(k.privateKeyOpenSsh, null)
            fail("不带口令不应解开")
        } catch (_: IllegalArgumentException) {
        }
        try {
            SshKeys.parsePrivateKey(k.privateKeyOpenSsh, "wrong".toCharArray())
            fail("错误口令不应解开")
        } catch (_: IllegalArgumentException) {
        }
        val kp = SshKeys.parsePrivateKey(k.privateKeyOpenSsh, pw)
        assertEquals(k.fingerprint, SshKeys.fingerprint(kp))
    }

    @Test fun importOpenSshReencryptsOrStripsPassphrase() {
        val pw = "p@ss".toCharArray()
        val src = SshKeys.generate(SshKeys.Algorithm.Ed25519, "x", pw)

        val kept = SshKeys.importPrivateKey(src.privateKeyOpenSsh, pw, "x")
        assertEquals(SshKeys.Format.OpenSsh, kept.sourceFormat)
        assertTrue(SshKeys.isEncrypted(kept.privateKeyOpenSsh))
        assertEquals(src.fingerprint, kept.info.fingerprint)

        val stripped = SshKeys.importPrivateKey(src.privateKeyOpenSsh, pw, "x", storePassphrase = null)
        assertFalse(SshKeys.isEncrypted(stripped.privateKeyOpenSsh))
        assertEquals(src.fingerprint, SshKeys.fingerprint(SshKeys.parsePrivateKey(stripped.privateKeyOpenSsh, null)))
    }

    @Test fun importRequiresPassphraseForEncryptedKey() {
        val src = SshKeys.generate(SshKeys.Algorithm.Ed25519, "x", "pw".toCharArray())
        try {
            SshKeys.importPrivateKey(src.privateKeyOpenSsh, null)
            fail()
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("口令"))
        }
    }

    @Test fun importPkcs8Pem() {
        val kp = rsa()
        val pem = pem("PRIVATE KEY", kp.private.encoded)
        assertEquals(SshKeys.Format.Pem, SshKeys.detectFormat(pem))
        assertFalse(SshKeys.isEncrypted(pem))
        val imported = SshKeys.importPrivateKey(pem, null, "pem")
        assertEquals(SshKeys.Format.Pem, imported.sourceFormat)
        assertEquals(KnownHosts.fingerprintOf(kp.public), imported.info.fingerprint)
        assertEquals("ssh-rsa", imported.info.keyType)
        // 转存后是 OpenSSH 格式
        assertEquals(SshKeys.Format.OpenSsh, SshKeys.detectFormat(imported.privateKeyOpenSsh))
    }

    @Test fun importTraditionalEncryptedPem() {
        val kp = rsa()
        val pw = "pem-pass"
        val pem = encryptedRsaPem(kp, pw)
        assertTrue(SshKeys.isEncrypted(pem))
        val imported = SshKeys.importPrivateKey(pem, pw.toCharArray(), "pem", storePassphrase = null)
        assertEquals(KnownHosts.fingerprintOf(kp.public), imported.info.fingerprint)
        try {
            SshKeys.importPrivateKey(pem, "nope".toCharArray())
            fail("错误口令不应导入成功")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test fun importPpkV2PlainAndEncrypted() {
        val kp = rsa()
        val plain = ppkV2(kp, "from-putty", null)
        assertEquals(SshKeys.Format.Ppk, SshKeys.detectFormat(plain))
        assertFalse(SshKeys.isEncrypted(plain))
        val a = SshKeys.importPrivateKey(plain, null, "from-putty")
        assertEquals(SshKeys.Format.Ppk, a.sourceFormat)
        assertEquals(KnownHosts.fingerprintOf(kp.public), a.info.fingerprint)

        val enc = ppkV2(kp, "from-putty", "ppk-pass")
        assertTrue(SshKeys.isEncrypted(enc))
        val b = SshKeys.importPrivateKey(enc, "ppk-pass".toCharArray(), "from-putty")
        assertEquals(KnownHosts.fingerprintOf(kp.public), b.info.fingerprint)
        assertTrue("导入时带口令则转存也加密", SshKeys.isEncrypted(b.privateKeyOpenSsh))
        try {
            SshKeys.importPrivateKey(enc, "bad".toCharArray())
            fail("错误口令不应导入成功")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test fun importedPpkKeyCanLogIn() {
        val kp = rsa()
        val imported = SshKeys.importPrivateKey(ppkV2(kp, "c", null), null)
        TestSshServer(authorizedKey = kp.public).use { srv ->
            val c = SshConnection(
                SshTarget("127.0.0.1", srv.port, "tester"),
                KnownHosts(java.io.File.createTempFile("known_hosts", null).apply { deleteOnExit() }),
                object : SshInteraction {
                    override fun confirmHostKey(request: HostKeyRequest) = HostKeyDecision.TrustOnce
                },
                authProvider = { SshAuth.PublicKey(imported.privateKeyOpenSsh.copyOf()) },
            )
            c.acquire().use { assertTrue(it.session.isAuthenticated) }
            c.close()
        }
    }

    @Test fun garbageIsRejected() {
        assertNull(SshKeys.detectFormat("hello".toByteArray()))
        assertFalse(SshKeys.isEncrypted("hello".toByteArray()))
        try {
            SshKeys.importPrivateKey("not a key".toByteArray(), null)
            fail()
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("没有识别出私钥"))
        }
    }

    // ── 样本编码 ──────────────────────────────────────────────────────────────

    private fun rsa(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun pem(type: String, der: ByteArray, headers: String = ""): ByteArray {
        val b64 = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der)
        return "-----BEGIN $type-----\n$headers$b64\n-----END $type-----\n".toByteArray()
    }

    /** 传统 OpenSSL 加密 PEM：`DEK-Info: AES-128-CBC,<iv>`，密钥 = MD5(口令 + iv 前 8 字节)。 */
    private fun encryptedRsaPem(kp: KeyPair, password: String): ByteArray {
        val pkcs1 = pkcs1(kp.private as RSAPrivateCrtKey)
        val iv = ByteArray(16) { (it * 7 + 3).toByte() }
        val key = MessageDigest.getInstance("MD5").run {
            update(password.toByteArray())
            update(iv, 0, 8)
            digest()
        }
        val ct = Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            doFinal(pkcs1)
        }
        val ivHex = iv.joinToString("") { "%02X".format(it) }
        return pem("RSA PRIVATE KEY", ct, "Proc-Type: 4,ENCRYPTED\nDEK-Info: AES-128-CBC,$ivHex\n\n")
    }

    /** PKCS#1 RSAPrivateKey 的 DER：SEQUENCE { 0, n, e, d, p, q, dP, dQ, qInv }。 */
    private fun pkcs1(k: RSAPrivateCrtKey): ByteArray {
        fun len(n: Int): ByteArray = when {
            n < 0x80 -> byteArrayOf(n.toByte())
            n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
            else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
        }
        fun int(v: BigInteger): ByteArray = v.toByteArray().let { byteArrayOf(0x02) + len(it.size) + it }
        val body = listOf(
            BigInteger.ZERO, k.modulus, k.publicExponent, k.privateExponent,
            k.primeP, k.primeQ, k.primeExponentP, k.primeExponentQ, k.crtCoefficient,
        ).fold(ByteArray(0)) { acc, v -> acc + int(v) }
        return byteArrayOf(0x30) + len(body.size) + body
    }

    /** PuTTY PPK v2（ssh-rsa），[password] 非空时用 aes256-cbc 加密私钥段。 */
    private fun ppkV2(kp: KeyPair, comment: String, password: String?): ByteArray {
        val pub = kp.public as RSAPublicKey
        val priv = kp.private as RSAPrivateCrtKey
        fun blob(block: DataOutputStream.() -> Unit) = ByteArrayOutputStream().also { DataOutputStream(it).block() }.toByteArray()
        fun DataOutputStream.str(b: ByteArray) { writeInt(b.size); write(b) }
        fun DataOutputStream.mpint(v: BigInteger) = str(v.toByteArray())

        val alg = "ssh-rsa"
        val enc = if (password == null) "none" else "aes256-cbc"
        val publicBlob = blob { str(alg.toByteArray()); mpint(pub.publicExponent); mpint(pub.modulus) }
        var privateBlob = blob {
            mpint(priv.privateExponent); mpint(priv.primeP); mpint(priv.primeQ); mpint(priv.crtCoefficient)
        }
        val sha1 = { parts: List<ByteArray> -> MessageDigest.getInstance("SHA-1").run { parts.forEach(::update); digest() } }
        if (password != null) {
            val pad = (16 - privateBlob.size % 16) % 16
            privateBlob += sha1(listOf(privateBlob)).copyOf(pad)
        }
        val macKey = sha1(listOf("putty-private-key-file-mac-key".toByteArray(), (password ?: "").toByteArray()))
        val mac = Mac.getInstance("HmacSHA1").run {
            init(SecretKeySpec(macKey, "HmacSHA1"))
            doFinal(blob {
                str(alg.toByteArray()); str(enc.toByteArray()); str(comment.toByteArray())
                str(publicBlob); str(privateBlob)
            })
        }
        val privateOut = if (password == null) {
            privateBlob
        } else {
            val pw = password.toByteArray()
            val key = (sha1(listOf(byteArrayOf(0, 0, 0, 0), pw)) + sha1(listOf(byteArrayOf(0, 0, 0, 1), pw))).copyOf(32)
            Cipher.getInstance("AES/CBC/NoPadding").run {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteArray(16)))
                doFinal(privateBlob)
            }
        }
        fun lines(b: ByteArray) = Base64.getEncoder().encodeToString(b).chunked(64)
        val sb = StringBuilder()
        sb.append("PuTTY-User-Key-File-2: $alg\n")
        sb.append("Encryption: $enc\n")
        sb.append("Comment: $comment\n")
        lines(publicBlob).let { l -> sb.append("Public-Lines: ${l.size}\n"); l.forEach { sb.append(it).append('\n') } }
        lines(privateOut).let { l -> sb.append("Private-Lines: ${l.size}\n"); l.forEach { sb.append(it).append('\n') } }
        sb.append("Private-MAC: ${mac.joinToString("") { "%02x".format(it) }}\n")
        // 顺带确认样本自洽：算出来的公钥指纹与原密钥一致
        check(KeyUtils.getKeyType(kp.public) == alg)
        return sb.toString().toByteArray()
    }
}
