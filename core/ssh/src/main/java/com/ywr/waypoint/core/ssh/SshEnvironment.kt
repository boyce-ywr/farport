package com.ywr.waypoint.core.ssh

import org.apache.sshd.client.SshClient
import org.apache.sshd.client.config.hosts.HostConfigEntryResolver
import org.apache.sshd.client.keyverifier.ServerKeyVerifier
import org.apache.sshd.common.AttributeRepository
import org.apache.sshd.common.keyprovider.KeyIdentityProvider
import org.apache.sshd.common.util.io.PathUtils
import org.apache.sshd.core.CoreModuleProperties
import java.io.File
import java.time.Duration

/**
 * 进程级的 MINA 环境与共享 [SshClient]。
 *
 * Android 上没有可用的 `user.home`，MINA 默认会去 `~/.ssh` 找 config / 私钥 / known_hosts，
 * 这里全部关掉：主机配置、身份、主机指纹都由我们自己显式提供。
 */
object SshEnvironment {
    @Volatile private var homeDir: File? = null
    @Volatile private var clientInstance: SshClient? = null

    /** App 启动时调一次；[home] 只是给 MINA 一个可写的「用户目录」占位。 */
    @Synchronized
    fun init(home: File) {
        if (homeDir != null) return
        home.mkdirs()
        homeDir = home
        PathUtils.setUserHomeFolderResolver { home.toPath() }
    }

    internal fun ensureInitialized() {
        if (homeDir == null) init(File(System.getProperty("java.io.tmpdir"), "waypoint-ssh-home"))
    }

    internal val SESSION_VERIFIER: AttributeRepository.AttributeKey<ServerKeyVerifier> = AttributeRepository.AttributeKey()

    @Synchronized
    internal fun client(): SshClient {
        clientInstance?.let { return it }
        ensureInitialized()
        val c = SshClient.setUpDefaultClient()
        c.hostConfigEntryResolver = HostConfigEntryResolver.EMPTY
        c.keyIdentityProvider = KeyIdentityProvider.EMPTY_KEYS_PROVIDER
        // 每个会话的主机指纹校验器挂在会话属性上（connect 时通过 AttributeRepository 带进来），
        // 这样一个共享 client 能服务多个会话、各自弹各自的确认。
        c.serverKeyVerifier = ServerKeyVerifier { session, addr, key ->
            val v = session.connectionContext?.getAttribute(SESSION_VERIFIER) ?: return@ServerKeyVerifier false
            v.verifyServerKey(session, addr, key)
        }
        // 交互式终端：关掉 Nagle，否则每次按键要等 ACK/40ms 定时器，回显延迟会翻倍
        CoreModuleProperties.TCP_NODELAY.set(c, true)
        // 会话空闲不主动断（我们自己每 5s 发一次 keepalive 测延迟）
        CoreModuleProperties.IDLE_TIMEOUT.set(c, Duration.ZERO)
        CoreModuleProperties.NIO2_READ_TIMEOUT.set(c, Duration.ZERO)
        CoreModuleProperties.AUTH_TIMEOUT.set(c, Duration.ofSeconds(60))
        c.start()
        clientInstance = c
        return c
    }
}
