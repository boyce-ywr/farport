package com.ywr.farport.core.ssh

import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.shell.ShellFactory
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyPair
import java.security.PublicKey
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 离线 SSH 靶机：MINA 自带服务端 + 一个「回显 shell」。
 * 收到的字节原样回写；收到 `exit\r` 以 code 0 退出；记录 PTY 尺寸与 window-change。
 */
class TestSshServer(
    hostKey: KeyPair = KeyUtils.generateKeyPair(KeyPairProvider.SSH_ED25519, 256),
    private val password: String = "s3cret",
    private val authorizedKey: PublicKey? = null,
) : AutoCloseable {
    /** PTY 尺寸：shell 启动时一条，之后每次 window-change 一条。先 [awaitShellStarted] 再读。 */
    val sizes = CopyOnWriteArrayList<Pair<Int, Int>>()
    val received = LinkedBlockingQueue<ByteArray>()

    /** 客户端申请的终端类型。shell 启动时才记下，先 [awaitShellStarted] 再读。 */
    @Volatile var ptyType: String? = null
        private set
    private val shellStarted = CountDownLatch(1)

    val server: SshServer = SshServer.setUpDefaultServer().apply {
        host = "127.0.0.1"
        port = 0
        keyPairProvider = KeyPairProvider.wrap(hostKey)
        setPasswordAuthenticator { _, pw, _ -> pw == password }
        setPublickeyAuthenticator { _, key, _ -> authorizedKey != null && KeyUtils.compareKeys(key, authorizedKey) }
        shellFactory = ShellFactory { EchoShell() }
        // exec 通道：把命令原样写回 stdout；命令是 `fail` 时以 code 3 退出
        setCommandFactory { _, command -> EchoCommand(command) }
        // 允许本地端口转发（direct-tcpip），供隧道测试
        forwardingFilter = org.apache.sshd.server.forward.AcceptAllForwardingFilter.INSTANCE
        start()
    }

    val port: Int get() = server.port

    /**
     * 等服务端的 shell 真正起来（[ptyType] 与第一条 [sizes] 已记下）。
     *
     * 客户端的「已连接」不保证这一点：它只说明通道开了、pty-req / shell 请求已经**发出**；
     * 服务端是在自己的线程里收到 shell 请求之后才启动 shell 的，两边没有先后关系。
     */
    fun awaitShellStarted(timeoutMs: Long = 10_000) {
        if (!shellStarted.await(timeoutMs, TimeUnit.MILLISECONDS)) {
            throw AssertionError("等了 $timeoutMs ms，服务端的 shell 还没启动（没收到 shell 请求，或 PTY 参数不全）")
        }
    }

    override fun close() {
        server.stop(true)
    }

    private class EchoCommand(private val command: String) : Command {
        private lateinit var output: OutputStream
        private lateinit var exit: ExitCallback

        override fun setInputStream(`in`: InputStream) {}
        override fun setOutputStream(out: OutputStream) { output = out }
        override fun setErrorStream(err: OutputStream) {}
        override fun setExitCallback(callback: ExitCallback) { exit = callback }

        override fun start(channel: ChannelSession, env: Environment) {
            output.write(command.toByteArray()); output.flush()
            exit.onExit(if (command == "fail") 3 else 0)
        }

        override fun destroy(channel: ChannelSession) {}
    }

    private inner class EchoShell : Command {
        private lateinit var input: InputStream
        private lateinit var output: OutputStream
        private lateinit var exit: ExitCallback
        private var thread: Thread? = null

        override fun setInputStream(`in`: InputStream) { input = `in` }
        override fun setOutputStream(out: OutputStream) { output = out }
        override fun setErrorStream(err: OutputStream) {}
        override fun setExitCallback(callback: ExitCallback) { exit = callback }

        override fun start(channel: ChannelSession, env: Environment) {
            ptyType = env.env[Environment.ENV_TERM]
            sizes += env.env[Environment.ENV_COLUMNS]!!.toInt() to env.env[Environment.ENV_LINES]!!.toInt()
            shellStarted.countDown()
            env.addSignalListener({ _, _ ->
                sizes += env.env[Environment.ENV_COLUMNS]!!.toInt() to env.env[Environment.ENV_LINES]!!.toInt()
            }, org.apache.sshd.server.Signal.WINCH)
            output.write("ready\r\n".toByteArray()); output.flush()
            thread = Thread {
                val buf = ByteArray(1024)
                val line = StringBuilder()
                try {
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        received += buf.copyOf(n)
                        output.write(buf, 0, n); output.flush()
                        line.append(String(buf, 0, n))
                        if (line.endsWith("exit\r")) { exit.onExit(0); return@Thread }
                        if (line.length > 64) line.delete(0, line.length - 8)
                    }
                } catch (_: Exception) {}
                exit.onExit(0)
            }.apply { isDaemon = true; start() }
        }

        override fun destroy(channel: ChannelSession) { thread?.interrupt() }
    }
}
