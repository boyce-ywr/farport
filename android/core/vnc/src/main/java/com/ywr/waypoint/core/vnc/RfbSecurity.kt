package com.ywr.waypoint.core.vnc

import com.ywr.waypoint.core.base.tx
import java.io.OutputStream
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** RFB 安全类型编号（RFC 6143 §7.2 + IANA 登记 + Apple）。 */
object SecurityType {
    const val INVALID = 0
    const val NONE = 1
    const val VNC_AUTH = 2
    const val TIGHT = 16
    const val VENCRYPT = 19

    /** Apple Remote Desktop：Diffie-Hellman 交换出 AES 密钥，再把「用户名 + 密码」加密发过去。macOS 屏幕共享用它。 */
    const val ARD = 30

    fun name(t: Int): String = when (t) {
        NONE -> "None"
        VNC_AUTH -> tx(R.string.vnc_vnc_password)
        TIGHT -> "Tight"
        VENCRYPT -> "VeNCrypt"
        ARD -> tx(R.string.vnc_apple_remote_desktop)
        5 -> "RA2"
        6 -> "RA2ne"
        13 -> "RA256"
        22 -> "XVP"
        else -> "#$t"
    }
}

/** VeNCrypt 子类型。 */
object VeNCryptSubtype {
    const val PLAIN = 256
    const val TLS_NONE = 257
    const val TLS_VNC = 258
    const val TLS_PLAIN = 259
    const val X509_NONE = 260
    const val X509_VNC = 261
    const val X509_PLAIN = 262
}

/** TLS 证书，交给使用方决定是否信任（首次信任后记住指纹）。 */
data class CertificateInfo(
    val host: String,
    val port: Int,
    /** `SHA256:xx:xx:…` */
    val sha256: String,
    val subject: String,
    val issuer: String,
    val selfSigned: Boolean,
)

/**
 * 认证时向使用方要材料。都在连接线程上调用，可以阻塞等 UI；返回 null 表示用户取消。
 * 实现方负责凭据的来源（凭据库 / 现场询问），本模块用完会把返回的数组清零。
 */
interface RfbCredentials {
    /** VNC 密码（type 2，最多取前 8 个字符）或 VeNCrypt Plain / ARD 的密码。 */
    fun password(kind: Int): CharArray?

    /** ARD / VeNCrypt Plain 的用户名；没有配置返回 null（ARD 会因此退到别的安全类型）。 */
    fun username(): String?

    /** VeNCrypt X509 的证书确认；默认拒绝。 */
    fun confirmCertificate(info: CertificateInfo): Boolean = false
}

internal object RfbSecurity {
    private val random = SecureRandom()

    /** VNC 密码认证：用密码（每个字节位序反转）做 DES 密钥加密 16 字节挑战。 */
    fun vncResponse(challenge: ByteArray, password: CharArray): ByteArray {
        val key = ByteArray(8)
        for (i in 0 until minOf(8, password.size)) key[i] = reverseBits(password[i].code and 0xFF)
        return try {
            Des.encrypt(key, challenge)
        } finally {
            key.fill(0)
        }
    }

    private fun reverseBits(b: Int): Byte {
        var v = b
        var r = 0
        repeat(8) {
            r = (r shl 1) or (v and 1)
            v = v ushr 1
        }
        return r.toByte()
    }

    fun vncAuth(input: RfbInput, out: OutputStream, creds: RfbCredentials) {
        val challenge = input.readBytes(16)
        val pw = creds.password(SecurityType.VNC_AUTH) ?: throw RfbAuthException(tx(R.string.vnc_password_entry_cancelled), RfbAuthException.Kind.Cancelled)
        try {
            out.write(vncResponse(challenge, pw))
            out.flush()
        } finally {
            pw.fill('\u0000')
        }
    }

    /** ARD 的一次交换结果（单测用：给定私钥可复现）。 */
    class ArdResult(val payload: ByteArray)

    /**
     * Apple Remote Desktop（type 30）：
     * 服务端发 `generator(u16) keyLen(u16) prime[keyLen] serverPublic[keyLen]`；
     * 客户端算出共享密钥 → MD5 作 AES-128 密钥 → ECB 加密 128 字节凭据（用户名 64 + 密码 64，各自 0 结尾、余下随机填充）→
     * 回 `ciphertext[128] clientPublic[keyLen]`。
     */
    fun ardPayload(
        generator: Int,
        prime: ByteArray,
        serverPublic: ByteArray,
        username: String,
        password: CharArray,
        privateKey: BigInteger = BigInteger(prime.size * 8 - 1, random).max(BigInteger.valueOf(2)),
        filler: (ByteArray) -> Unit = random::nextBytes,
    ): ArdResult {
        val keyLen = prime.size
        val p = BigInteger(1, prime)
        val g = BigInteger.valueOf(generator.toLong())
        val pub = g.modPow(privateKey, p)
        val shared = BigInteger(1, serverPublic).modPow(privateKey, p)
        val secret = fixed(shared, keyLen)
        val aesKey = MessageDigest.getInstance("MD5").digest(secret)
        secret.fill(0)

        val creds = ByteArray(128)
        filler(creds)
        val user = username.toByteArray(Charsets.UTF_8)
        val pwBytes = String(password).toByteArray(Charsets.UTF_8)
        try {
            if (user.size > 63 || pwBytes.size > 63) throw RfbAuthException(tx(R.string.vnc_username_or_password_too_long_apple))
            System.arraycopy(user, 0, creds, 0, user.size)
            creds[user.size] = 0
            System.arraycopy(pwBytes, 0, creds, 64, pwBytes.size)
            creds[64 + pwBytes.size] = 0
            val cipher = Cipher.getInstance("AES/ECB/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"))
            val enc = cipher.doFinal(creds)
            return ArdResult(enc + fixed(pub, keyLen))
        } finally {
            pwBytes.fill(0)
            creds.fill(0)
            aesKey.fill(0)
        }
    }

    /** 大整数转成定长大端字节（左侧补 0，去掉符号位多出的那个字节）。 */
    fun fixed(v: BigInteger, len: Int): ByteArray {
        val b = v.toByteArray()
        return when {
            b.size == len -> b
            b.size > len -> b.copyOfRange(b.size - len, b.size)
            else -> ByteArray(len - b.size) + b
        }
    }

    fun ard(input: RfbInput, out: OutputStream, creds: RfbCredentials) {
        val generator = input.readU16()
        val keyLen = input.readU16()
        if (keyLen !in 16..1024) throw RfbProtocolException(tx(R.string.vnc_unexpected_apple_remote_desktop_key_length, keyLen))
        val prime = input.readBytes(keyLen)
        val serverPublic = input.readBytes(keyLen)
        val user = creds.username() ?: throw RfbAuthException(tx(R.string.vnc_apple_remote_desktop_needs_a_username))
        val pw = creds.password(SecurityType.ARD) ?: throw RfbAuthException(tx(R.string.vnc_password_entry_cancelled), RfbAuthException.Kind.Cancelled)
        try {
            out.write(ardPayload(generator, prime, serverPublic, user, pw).payload)
            out.flush()
        } finally {
            pw.fill('\u0000')
        }
    }

    /** VeNCrypt Plain：`u32 userLen u32 passLen user pass`。 */
    fun plain(out: OutputStream, creds: RfbCredentials) {
        val user = (creds.username() ?: "").toByteArray(Charsets.UTF_8)
        val pw = creds.password(VeNCryptSubtype.PLAIN) ?: throw RfbAuthException(tx(R.string.vnc_password_entry_cancelled), RfbAuthException.Kind.Cancelled)
        val pwBytes = String(pw).toByteArray(Charsets.UTF_8)
        pw.fill('\u0000')
        try {
            val m = RfbMessage().s32(user.size).s32(pwBytes.size).bytes(user).bytes(pwBytes)
            m.flushTo(out)
        } finally {
            pwBytes.fill(0)
        }
    }

    fun fingerprint(cert: X509Certificate): String =
        "SHA256:" + MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }
}
