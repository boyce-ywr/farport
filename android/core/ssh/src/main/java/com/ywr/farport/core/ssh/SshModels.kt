package com.ywr.farport.core.ssh

/** 连接目标。 */
data class SshTarget(
    val host: String,
    val port: Int = 22,
    val username: String,
) {
    /** known_hosts 里的主机标识：22 端口写 `host`，其他写 `[host]:port`（与 OpenSSH 一致）。 */
    val knownHostsName: String get() = if (port == 22) host else "[$host]:$port"

    override fun toString() = "$username@$host" + if (port == 22) "" else ":$port"
}

/** 认证材料。由调用方在每次 connect 时现取（一般来自 CredentialStore），用完即清。 */
sealed interface SshAuth {
    class Password(val password: CharArray) : SshAuth

    /** [privateKey] 为 OpenSSH / PEM 格式私钥文本的字节；[passphrase] 为空表示私钥未加密。 */
    class PublicKey(val privateKey: ByteArray, val passphrase: CharArray? = null) : SshAuth

    fun wipe() {
        when (this) {
            is Password -> password.fill('\u0000')
            is PublicKey -> {
                privateKey.fill(0)
                passphrase?.fill('\u0000')
            }
        }
    }
}

data class HostKeyRequest(
    val target: SshTarget,
    val keyType: String,
    /** `SHA256:xxxx` 形式。 */
    val fingerprint: String,
    /** 已记录的旧指纹；null 表示首次连接。非 null 即「指纹变了」，可能是中间人攻击。 */
    val previousFingerprint: String?,
    /** 这一跳是经哪些跳板连过去的（从本机这一侧开始，[SshConnection.label]）；直连为空。逐跳确认时让用户知道问的是哪一跳。 */
    val via: List<String> = emptyList(),
)

enum class HostKeyDecision {
    /** 信任并写入 known_hosts（指纹变化时替换旧记录）。 */
    TrustAndSave,

    /** 仅本次信任，不记录。 */
    TrustOnce,
    Reject,
}

/**
 * SSH 过程中需要用户参与的决定。所有方法都在后台线程上调用，实现方可以阻塞等待 UI。
 */
interface SshInteraction {
    fun confirmHostKey(request: HostKeyRequest): HostKeyDecision

    /** 服务端要求键盘交互/改密时的兜底；返回 null 表示用户取消。 */
    fun promptPassword(target: SshTarget, prompt: String): CharArray? = null
}
