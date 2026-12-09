package com.ywr.farport.core.vnc

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigInteger
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

class HandshakeTest {
    private fun client(creds: RfbCredentials = StaticCreds(), listener: RfbListener = RecordingListener(), tunnelled: Boolean = false) =
        RfbClient(RfbConfig("127.0.0.1", 5900, tunnelled = tunnelled), creds, listener)

    private fun version(c: FakeRfbServer.Conn, v: String): String {
        c.send(v.toByteArray())
        return String(c.bytes(12))
    }

    @Test
    fun rfb33WithVncAuth() {
        val challenge = ByteArray(16) { it.toByte() }
        FakeRfbServer { c ->
            assertEquals("RFB 003.003\n", version(c, "RFB 003.003\n"))
            c.send(RfbMessage().s32(SecurityType.VNC_AUTH).toByteArray())
            c.send(challenge)
            val resp = c.bytes(16)
            assertArrayEquals(RfbSecurity.vncResponse(challenge, "secret".toCharArray()), resp)
            c.send(RfbMessage().s32(0).toByteArray())
            assertEquals(1, c.u8()) // shared
            c.serverInit(64, 48, "旧服务端")
            c.readClientSetup()
        }.use { s ->
            val creds = StaticCreds("secret")
            val info = client(creds).handshake(s.connect())
            s.await()
            assertEquals("3.003", info.version)
            assertEquals(SecurityType.VNC_AUTH, info.securityType)
            assertEquals("旧服务端", info.name)
            assertEquals(1, creds.askedPassword)
        }
    }

    @Test
    fun rfb37NoneHasNoSecurityResult() {
        FakeRfbServer { c ->
            assertEquals("RFB 003.007\n", version(c, "RFB 003.007\n"))
            c.send(1, SecurityType.NONE)
            assertEquals(SecurityType.NONE, c.u8())
            // 3.7 + None：没有 SecurityResult，直接 ClientInit
            assertEquals(1, c.u8())
            c.serverInit(32, 32)
            c.readClientSetup()
        }.use { s ->
            val info = client().handshake(s.connect())
            s.await()
            assertEquals(32, info.width)
        }
    }

    @Test
    fun rfb38NoneHasSecurityResultAndFailureReason() {
        FakeRfbServer { c ->
            assertEquals("RFB 003.008\n", version(c, "RFB 003.008\n"))
            c.send(2, SecurityType.VNC_AUTH, SecurityType.NONE)
            assertEquals(SecurityType.NONE, c.u8())
            val reason = "too many".toByteArray()
            c.send(RfbMessage().s32(1).s32(reason.size).bytes(reason).toByteArray())
        }.use { s ->
            try {
                client().handshake(s.connect())
                fail("应当认证失败")
            } catch (e: RfbAuthException) {
                assertEquals("too many", e.message)
            }
            s.await()
        }
    }

    @Test
    fun serverRefusesWithReason() {
        FakeRfbServer { c ->
            version(c, "RFB 003.008\n")
            val reason = "max clients".toByteArray()
            c.send(RfbMessage().u8(0).s32(reason.size).bytes(reason).toByteArray())
        }.use { s ->
            try {
                client().handshake(s.connect())
                fail()
            } catch (e: RfbAuthException) {
                assertEquals("max clients", e.message)
            }
            s.await()
        }
    }

    @Test
    fun appleVersionIsSpokenAs38() {
        FakeRfbServer { c ->
            assertEquals("RFB 003.008\n", version(c, "RFB 003.889\n"))
            c.send(1, SecurityType.NONE)
            c.u8()
            c.send(RfbMessage().s32(0).toByteArray())
            c.u8()
            c.serverInit(16, 16)
            c.readClientSetup()
        }.use { s ->
            val info = client().handshake(s.connect())
            s.await()
            assertEquals("3.889", info.version)
        }
    }

    @Test
    fun realVnc4And5AreSpokenAs38() {
        for (v in listOf("RFB 004.001\n", "RFB 005.000\n")) {
            FakeRfbServer { c ->
                assertEquals("RFB 003.008\n", version(c, v))
                c.send(1, SecurityType.NONE)
                c.u8()
                c.send(RfbMessage().s32(0).toByteArray())
                c.u8()
                c.serverInit(8, 8)
                c.readClientSetup()
            }.use { s ->
                client().handshake(s.connect())
                s.await()
            }
        }
    }

    @Test
    fun notVnc() {
        FakeRfbServer { c -> c.send("SSH-2.0-Open".toByteArray()) }.use { s ->
            try {
                client().handshake(s.connect())
                fail()
            } catch (e: RfbProtocolException) {
                assertTrue(e.message!!.contains("不是 VNC"))
            }
            s.await()
        }
    }

    @Test
    fun securityChoice() {
        assertEquals(SecurityType.NONE, RfbClient.chooseSecurity(listOf(2, 1), false))
        assertEquals(SecurityType.ARD, RfbClient.chooseSecurity(listOf(2, 30), true))
        assertEquals(SecurityType.VNC_AUTH, RfbClient.chooseSecurity(listOf(2, 30), false))
        assertEquals(SecurityType.ARD, RfbClient.chooseSecurity(listOf(30, 35, 36), false))
        assertEquals(SecurityType.VENCRYPT, RfbClient.chooseSecurity(listOf(19, 2), false))
        assertEquals(SecurityType.TIGHT, RfbClient.chooseSecurity(listOf(16, 5, 6), false))
        assertEquals(null, RfbClient.chooseSecurity(listOf(5, 6, 13), false))

        assertEquals(VeNCryptSubtype.X509_VNC, RfbClient.chooseVeNCrypt(listOf(257, 258, 261, 262), false, false))
        assertEquals(VeNCryptSubtype.X509_PLAIN, RfbClient.chooseVeNCrypt(listOf(262, 260), false, true))
        assertEquals(null, RfbClient.chooseVeNCrypt(listOf(256, 257, 258, 259), false, true))
        assertEquals(VeNCryptSubtype.PLAIN, RfbClient.chooseVeNCrypt(listOf(256, 257), true, true))
    }

    @Test
    fun tightSecurityWithVncAuth() {
        val challenge = ByteArray(16) { (it * 7).toByte() }
        FakeRfbServer { c ->
            version(c, "RFB 003.008\n")
            c.send(1, SecurityType.TIGHT)
            assertEquals(SecurityType.TIGHT, c.u8())
            // 1 个隧道能力：NOTUNNEL
            c.send(RfbMessage().s32(1).s32(0).bytes("TGHTNOTUNNEL".toByteArray()).toByteArray())
            assertEquals(0, c.s32())
            // 2 个认证能力：VNC 密码、Unix 登录（不支持）
            c.send(
                RfbMessage().s32(2).s32(2).bytes("STDVVNCAUTH_".toByteArray()).s32(129).bytes("TGHTULGNAUTH".toByteArray()).toByteArray(),
            )
            assertEquals(2, c.s32())
            c.send(challenge)
            assertArrayEquals(RfbSecurity.vncResponse(challenge, "pw".toCharArray()), c.bytes(16))
            c.send(RfbMessage().s32(0).toByteArray())
            c.u8()
            c.serverInit(8, 8)
            c.readClientSetup()
        }.use { s ->
            val info = client(StaticCreds("pw")).handshake(s.connect())
            s.await()
            assertEquals(SecurityType.TIGHT, info.securityType)
        }
    }

    /** ARD：假服务端自己生成 DH 私钥，算出同一个 AES 密钥解开凭据，核对用户名和密码。 */
    @Test
    fun appleRemoteDesktopAuth() {
        // RFC 3526 1536 位 MODP 群的素数前缀不重要，这里用一个 512 位的随机素数让测试快
        val rnd = SecureRandom()
        val p = BigInteger.probablePrime(512, rnd)
        val g = 2
        val serverPriv = BigInteger(500, rnd)
        val serverPub = BigInteger.valueOf(g.toLong()).modPow(serverPriv, p)
        val keyLen = 64
        FakeRfbServer { c ->
            assertEquals("RFB 003.008\n", version(c, "RFB 003.889\n"))
            c.send(3, SecurityType.ARD, 35, SecurityType.VNC_AUTH)
            assertEquals(SecurityType.ARD, c.u8())
            c.send(RfbMessage().u16(g).u16(keyLen).bytes(RfbSecurity.fixed(p, keyLen)).bytes(RfbSecurity.fixed(serverPub, keyLen)).toByteArray())
            val enc = c.bytes(128)
            val clientPub = BigInteger(1, c.bytes(keyLen))
            val shared = RfbSecurity.fixed(clientPub.modPow(serverPriv, p), keyLen)
            val key = MessageDigest.getInstance("MD5").digest(shared)
            val cipher = Cipher.getInstance("AES/ECB/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
            val plain = cipher.doFinal(enc)
            val user = String(plain, 0, plain.indexOf(0.toByte()))
            val pwEnd = (64 until 128).first { plain[it] == 0.toByte() }
            val pw = String(plain, 64, pwEnd - 64)
            assertEquals("ywr", user)
            assertEquals("macOS 密码", pw)
            c.send(RfbMessage().s32(0).toByteArray())
            c.u8()
            c.serverInit(1440, 900, "MacBook")
            c.readClientSetup()
        }.use { s ->
            val info = client(StaticCreds("macOS 密码", "ywr")).handshake(s.connect())
            s.await()
            assertEquals(SecurityType.ARD, info.securityType)
            assertEquals("MacBook", info.name)
        }
    }

    /**
     * 按真实 macOS 屏幕共享（2026-12 实测）的报文复现 ARD 握手：
     * `RFB 003.889`，安全类型 `05 1e 21 24 02 23`（30/33/36/2/35），**生成元 5、密钥长度 512**（RFC 3526 的 4096 位 MODP 素数），
     * SecurityResult 0。服务端私钥是测试自己的（真机的公钥是一次性的，没有意义），用同样的推导解开凭据块核对。
     */
    @Test
    fun ardWithRealMacParameters() {
        val prime = RFC3526_4096
        val keyLen = 512
        val g = 5
        val serverPriv = BigInteger(4000, SecureRandom())
        val serverPub = BigInteger.valueOf(g.toLong()).modPow(serverPriv, prime)
        FakeRfbServer { c ->
            assertEquals("RFB 003.008\n", version(c, "RFB 003.889\n"))
            c.send(5, 30, 33, 36, 2, 35)
            assertEquals(SecurityType.ARD, c.u8())
            val params = RfbMessage().u16(g).u16(keyLen).bytes(RfbSecurity.fixed(prime, keyLen)).bytes(RfbSecurity.fixed(serverPub, keyLen)).toByteArray()
            // 真机这一段的头 4 字节就是 00 05 02 00，素数以 ff ff ff ff ff ff ff ff c9 0f da a2 开头
            assertArrayEquals(byteArrayOf(0, 5, 2, 0, -1, -1, -1, -1, -1, -1, -1, -1, 0xC9.toByte(), 0x0F, 0xDA.toByte(), 0xA2.toByte()), params.copyOf(16))
            c.send(params)
            val enc = c.bytes(128)
            val clientPub = BigInteger(1, c.bytes(keyLen))
            assertTrue(clientPub > BigInteger.ONE && clientPub < prime)
            val key = MessageDigest.getInstance("MD5").digest(RfbSecurity.fixed(clientPub.modPow(serverPriv, prime), keyLen))
            val cipher = Cipher.getInstance("AES/ECB/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
            val plain = cipher.doFinal(enc)
            assertEquals("mac-user", String(plain, 0, plain.indexOf(0.toByte())))
            assertEquals("口令 pw", String(plain, 64, (64 until 128).first { plain[it] == 0.toByte() } - 64))
            c.send(RfbMessage().s32(0).toByteArray())
            assertEquals(1, c.u8())
            c.serverInit(1920, 1080, "mac")
            c.readClientSetup()
        }.use { s ->
            val info = client(StaticCreds("口令 pw", "mac-user")).handshake(s.connect())
            s.await()
            assertEquals(SecurityType.ARD, info.securityType)
            assertEquals("3.889", info.version)
            assertTrue(info.apple)
        }
    }

    /** 没配用户名时，真机这组安全类型会落到 VNC 密码（type 2，Mac 开了「VNC 显示程序可以使用密码控制屏幕」才会列出）。 */
    @Test
    fun realMacOfferWithoutUsernamePicksVncPassword() {
        assertEquals(SecurityType.VNC_AUTH, RfbClient.chooseSecurity(listOf(30, 33, 36, 2, 35), hasUsername = false))
        assertEquals(SecurityType.ARD, RfbClient.chooseSecurity(listOf(30, 33, 36, 2, 35), hasUsername = true))
        assertEquals(SecurityType.ARD, RfbClient.chooseSecurity(listOf(30, 33, 36, 35), hasUsername = false))
    }

    @Test
    fun ardPayloadIsDeterministicGivenPrivateKey() {
        val p = BigInteger("FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74020BBEA63B139B22514A08798E3404DDEF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7EDEE386BFB5A899FA5AE9F24117C4B1FE649286651ECE65381FFFFFFFFFFFFFFFF", 16)
        val prime = RfbSecurity.fixed(p, 128)
        val serverPub = RfbSecurity.fixed(BigInteger.valueOf(2).modPow(BigInteger.valueOf(12345), p), 128)
        val a = RfbSecurity.ardPayload(2, prime, serverPub, "u", "p".toCharArray(), BigInteger.valueOf(777)) { it.fill(0x41) }
        val b = RfbSecurity.ardPayload(2, prime, serverPub, "u", "p".toCharArray(), BigInteger.valueOf(777)) { it.fill(0x41) }
        assertEquals(128 + 128, a.payload.size)
        assertArrayEquals(a.payload, b.payload)
        // 客户端公钥 = 2^777 mod p
        assertArrayEquals(RfbSecurity.fixed(BigInteger.valueOf(2).modPow(BigInteger.valueOf(777), p), 128), a.payload.copyOfRange(128, 256))
    }

    @Test
    fun ardRejectsTooLongCredentials() {
        val p = BigInteger.probablePrime(256, SecureRandom())
        try {
            RfbSecurity.ardPayload(2, RfbSecurity.fixed(p, 32), RfbSecurity.fixed(BigInteger.TEN, 32), "u".repeat(64), "p".toCharArray())
            fail()
        } catch (e: RfbAuthException) {
            assertTrue(e.message!!.contains("太长"))
        }
    }

    /** VeNCrypt X509Vnc：TLS（自签名证书，客户端确认指纹）里再做 VNC 密码认证。 */
    @Test
    fun veNCryptX509Vnc() {
        val ks = KeyStore.getInstance("PKCS12")
        javaClass.getResourceAsStream("/vencrypt-test.p12").use { ks.load(it, "testpass".toCharArray()) }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "testpass".toCharArray()) }
        val ctx = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
        val challenge = ByteArray(16) { 3 }
        FakeRfbServer { c ->
            version(c, "RFB 003.008\n")
            c.send(2, SecurityType.VENCRYPT, SecurityType.VNC_AUTH)
            assertEquals(SecurityType.VENCRYPT, c.u8())
            c.send(0, 2)
            assertEquals(0, c.u8())
            assertEquals(2, c.u8())
            c.send(0)
            c.send(RfbMessage().u8(3).s32(VeNCryptSubtype.TLS_VNC).s32(VeNCryptSubtype.X509_VNC).s32(VeNCryptSubtype.X509_NONE).toByteArray())
            assertEquals(VeNCryptSubtype.X509_VNC, c.s32())
            c.send(1)
            val tls = ctx.socketFactory.createSocket(c.socket, null, c.socket.port, true) as SSLSocket
            tls.useClientMode = false
            tls.startHandshake()
            c.input = java.io.DataInputStream(tls.inputStream)
            c.output = java.io.DataOutputStream(tls.outputStream)
            c.send(challenge)
            assertArrayEquals(RfbSecurity.vncResponse(challenge, "tlspw".toCharArray()), c.bytes(16))
            c.send(RfbMessage().s32(0).toByteArray())
            c.u8()
            c.serverInit(8, 8, "tls")
            c.readClientSetup()
        }.use { s ->
            val creds = StaticCreds("tlspw", trustCert = true)
            val info = client(creds).handshake(s.connect())
            s.await()
            assertEquals("tls", info.name)
            val cert = assertNotNull(creds.certSeen).let { creds.certSeen!! }
            assertTrue(cert.subject.contains("waypoint-vnc-test"))
            assertTrue(cert.selfSigned)
            assertTrue(cert.sha256.startsWith("SHA256:"))
        }
    }

    @Test
    fun veNCryptRejectedCertificateSendsNoPassword() {
        val ks = KeyStore.getInstance("PKCS12")
        javaClass.getResourceAsStream("/vencrypt-test.p12").use { ks.load(it, "testpass".toCharArray()) }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "testpass".toCharArray()) }
        val ctx = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
        // 时序要确定：客户端在「确认证书」这一步等服务端把 VNC 认证挑战发出去，再拒绝并断开。
        // 以前不等：客户端握手一完成就拒绝、关连接，服务端写挑战时撞上 Broken pipe（全量并行跑时偶发，
        // JIT 热起来后单进程循环跑几乎必现）。现在覆盖的是更严格的场景——挑战已经到了客户端，它也不能回密码。
        val challengeSent = CountDownLatch(1)
        FakeRfbServer { c ->
            version(c, "RFB 003.008\n")
            c.send(1, SecurityType.VENCRYPT)
            c.u8()
            c.send(0, 2)
            c.u8(); c.u8()
            c.send(0)
            c.send(RfbMessage().u8(1).s32(VeNCryptSubtype.X509_VNC).toByteArray())
            c.s32()
            c.send(1)
            val tls = ctx.socketFactory.createSocket(c.socket, null, c.socket.port, true) as SSLSocket
            tls.useClientMode = false
            try {
                tls.startHandshake()
                tls.outputStream.write(ByteArray(16))
                tls.outputStream.flush()
            } finally {
                challengeSent.countDown()
            }
            // 客户端拒绝证书后直接断开，不会发 16 字节应答：读到的只能是 EOF（-1）或连接被重置，绝不能是数据
            val got = runCatching { tls.inputStream.read() }
            assertEquals("客户端在拒绝证书后发来了数据", -1, got.getOrDefault(-1))
        }.use { s ->
            val base = StaticCreds("tlspw", trustCert = false)
            var certAsked = 0
            val creds = object : RfbCredentials by base {
                override fun confirmCertificate(info: CertificateInfo): Boolean {
                    certAsked++
                    assertTrue("假服务端没在 10 秒内发出挑战", challengeSent.await(10, TimeUnit.SECONDS))
                    return base.confirmCertificate(info)
                }
            }
            try {
                client(creds).handshake(s.connect())
                fail()
            } catch (e: RfbAuthException) {
                assertTrue(e.message!!.contains("证书"))
            }
            s.await()
            assertEquals(1, certAsked)
            assertEquals(0, base.askedPassword)
        }
    }

    companion object {
        /** RFC 3526 第 16 组（4096 位 MODP），真实 macOS 的 ARD 用的就是它（生成元 5）。 */
        val RFC3526_4096 = BigInteger(
            "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74020BBEA63B139B22514A08798E3404DDEF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7EDEE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F83655D23DCA3AD961C62F356208552BB9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3BE39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF6955817183995497CEA956AE515D2261898FA051015728E5A8AAAC42DAD33170D04507A33A85521ABDF1CBA64ECFB850458DBEF0A8AEA71575D060C7DB3970F85A6E1E4C7ABF5AE8CDB0933D71E8C94E04A25619DCEE3D2261AD2EE6BF12FFA06D98A0864D87602733EC86A64521F2B18177B200CBBE117577A615D6C770988C0BAD946E208E24FA074E5AB3143DB5BFCE0FD108E4B82D120A92108011A723C12A787E6D788719A10BDBA5B2699C327186AF4E23C1A946834B6150BDA2583E9CA2AD44CE8DBBBC2DB04DE8EF92E8EFC141FBECAA6287C59474E6BC05D99B2964FA090C3A2233BA186515BE7ED1F612970CEE2D7AFB81BDD762170481CD0069127D5B05AA993B4EA988D8FDDC186FFB7DC90A6C08F4DF435C934063199FFFFFFFFFFFFFFFF",
            16,
        )
    }
}
