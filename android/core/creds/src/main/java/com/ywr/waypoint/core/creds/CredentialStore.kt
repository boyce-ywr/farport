package com.ywr.waypoint.core.creds

import com.ywr.waypoint.core.base.tx

/**
 * 凭据（SSH 私钥、密码、私钥口令）的存取口子。上层只拿 id 存取字节，不关心怎么加密、存在哪。
 *
 * 实现必须保证：落盘的只有密文；[get] 拿到的明文由调用方负责用完即清（[ByteArray.fill]）。
 * 方法都是同步阻塞的（会做文件 IO 和 Keystore 调用），不要在主线程上调。
 */
interface CredentialStore {
    fun put(id: String, secret: ByteArray)

    /** 不存在返回 null；密文被篡改或主密钥失效时抛 [CredentialException]。 */
    fun get(id: String): ByteArray?

    fun delete(id: String)

    fun contains(id: String): Boolean

    fun ids(): Set<String>
}

open class CredentialException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * 凭据被「生物识别锁」保护着，而用户最近没有验证过身份。
 * 上层应当弹出系统的身份验证（指纹 / 面容 / 锁屏密码），成功后重试同一个操作。
 */
class CredentialLockedException(id: String, cause: Throwable? = null) :
    CredentialException(tx(R.string.creds_verify_your_identity_before_using_this, id), cause)

fun CredentialStore.putString(id: String, value: String) {
    val bytes = value.toByteArray(Charsets.UTF_8)
    try {
        put(id, bytes)
    } finally {
        bytes.fill(0)
    }
}

fun CredentialStore.getString(id: String): String? {
    val bytes = get(id) ?: return null
    return try {
        String(bytes, Charsets.UTF_8)
    } finally {
        bytes.fill(0)
    }
}
