package com.ywr.waypoint.core.files

import com.ywr.waypoint.core.ssh.HostKeyDecision
import com.ywr.waypoint.core.ssh.HostKeyRequest
import com.ywr.waypoint.core.ssh.KnownHosts
import com.ywr.waypoint.core.ssh.SshAuth
import com.ywr.waypoint.core.ssh.SshConnection
import com.ywr.waypoint.core.ssh.SshInteraction
import com.ywr.waypoint.core.ssh.SshTarget
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * SFTP 后端对着本机起的 sshd（MINA 自带服务端 + SFTP 子系统，根目录是临时目录）跑集成测试，不出网。
 * 对真实 OpenSSH 的同一套检查见 [SftpRigTest]。
 */
class SftpBackendTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var remoteRoot: File
    private lateinit var server: SshServer
    private lateinit var connection: SshConnection
    private lateinit var backend: SftpBackend
    private val execLog = CopyOnWriteArrayList<String>()
    private val auths = AtomicInteger()
    @Volatile private var execEnabled = true

    @Before fun setUp() {
        remoteRoot = tmp.newFolder("remote")
        server = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(tmp.newFile("hostkey").apply { delete() }.toPath())
            setPasswordAuthenticator { _, pw, _ -> pw == "s3cret" }
            fileSystemFactory = VirtualFileSystemFactory(remoteRoot.toPath())
            subsystemFactories = listOf(SftpSubsystemFactory())
            setCommandFactory { _, command -> CpCommand(command) }
            start()
        }
        connection = SshConnection(
            SshTarget("127.0.0.1", server.port, "tester"),
            KnownHosts(tmp.newFile("known_hosts")),
            object : SshInteraction {
                override fun confirmHostKey(request: HostKeyRequest) = HostKeyDecision.TrustAndSave
            },
            authProvider = {
                auths.incrementAndGet()
                SshAuth.Password("s3cret".toCharArray())
            },
        )
        backend = SftpBackend(connection)
    }

    @After fun tearDown() {
        backend.close()
        connection.close()
        server.stop(true)
    }

    /** 服务端的 `cp -a -- 'src' 'dst'`：把虚拟路径映射回临时目录后真的复制。其他命令一律失败。 */
    private inner class CpCommand(private val command: String) : Command {
        private lateinit var exit: ExitCallback
        override fun setInputStream(`in`: InputStream) {}
        override fun setOutputStream(out: OutputStream) {}
        override fun setErrorStream(err: OutputStream) {}
        override fun setExitCallback(callback: ExitCallback) { exit = callback }
        override fun destroy(channel: ChannelSession) {}

        override fun start(channel: ChannelSession, env: Environment) {
            execLog += command
            val m = Regex("""^cp -a -- '(.*)' '(.*)'$""").find(command.replace("'\\''", "\u0001"))
            if (!execEnabled || m == null) return exit.onExit(127)
            val (src, dst) = m.destructured.toList().map { File(remoteRoot, it.replace('\u0001', '\'')) }
            try {
                src.walkTopDown().forEach { f ->
                    val target = File(dst, f.relativeTo(src).path)
                    if (f.isDirectory) target.mkdirs() else Files.copy(f.toPath(), target.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
                }
                exit.onExit(0)
            } catch (e: Exception) {
                exit.onExit(1)
            }
        }
    }

    private fun remote(rel: String, content: String = "x"): File =
        File(remoteRoot, rel).apply { parentFile!!.mkdirs(); writeText(content) }

    private inline fun <reified T : Throwable> expect(block: () -> Unit): T {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return e
            throw e
        }
        fail("应当抛 ${T::class.simpleName}")
        throw IllegalStateException()
    }

    @Test fun identityAndHome() {
        assertEquals("sftp:tester@127.0.0.1:${server.port}", backend.id)
        assertEquals(FileBackend.Kind.Sftp, backend.kind)
        assertEquals("/", backend.homePath())
        assertEquals("/", backend.rootLabel)
    }

    @Test fun listAndStat() {
        remote("a.txt", "hello")
        remote("dir/inner.txt")
        remote(".hidden")
        val byName = backend.list("/").associateBy { it.name }
        assertEquals("不含 . 和 ..", setOf("a.txt", "dir", ".hidden"), byName.keys)
        val a = byName.getValue("a.txt")
        assertEquals("/a.txt", a.path)
        assertEquals(FileType.File, a.type)
        assertEquals(5L, a.size)
        assertTrue(a.modifiedMillis > 0)
        assertTrue("带权限位", a.mode > 0 && a.mode and "400".toInt(8) != 0)
        assertTrue(byName.getValue("dir").isDirectory)
        assertEquals(-1L, byName.getValue("dir").size)
        assertEquals(listOf("/dir/inner.txt"), backend.list("/dir/").map { it.path })
        assertEquals("a.txt", backend.stat("/a.txt").name)
        assertTrue(backend.stat("/").isDirectory)
        assertTrue(backend.list("/dir/..//dir").isNotEmpty())
    }

    @Test fun symlinks() {
        remote("target.txt", "12345")
        File(remoteRoot, "d").mkdir()
        Files.createSymbolicLink(File(remoteRoot, "lf").toPath(), File("target.txt").toPath())
        Files.createSymbolicLink(File(remoteRoot, "ld").toPath(), File("d").toPath())
        Files.createSymbolicLink(File(remoteRoot, "dangling").toPath(), File("nope").toPath())
        val byName = backend.list("/").associateBy { it.name }
        val lf = byName.getValue("lf")
        assertTrue(lf.isSymlink)
        assertEquals(FileType.File, lf.type)
        assertEquals(5L, lf.size)
        assertTrue(lf.linkTarget!!.endsWith("target.txt"))
        assertTrue(byName.getValue("ld").let { it.isSymlink && it.isDirectory })
        assertEquals(FileType.Other, byName.getValue("dangling").type)
        assertTrue(byName.getValue("dangling").isSymlink)
    }

    @Test fun errorsAreTranslated() {
        expect<FileBackendException.NotFound> { backend.list("/nope") }
        expect<FileBackendException.NotFound> { backend.stat("/nope") }
        expect<FileBackendException.NotFound> { backend.openRead("/nope").use { it.read() } }
        expect<FileBackendException.NotFound> { backend.openRandom("/nope") }
        expect<FileBackendException.NotFound> { backend.delete("/nope") }
        assertFalse(backend.exists("/nope"))
        remote("f")
        expect<FileBackendException> { backend.list("/f") }
    }

    @Test fun uploadDownloadRoundTripLargeFile() {
        val data = ByteArray(3 * 1024 * 1024 + 123) { (it * 131 + it / 7).toByte() }
        backend.openWrite("/big.bin").use { out ->
            var off = 0
            while (off < data.size) {
                val n = minOf(70_000, data.size - off)
                out.write(data, off, n)
                off += n
            }
        }
        assertArrayEquals(data, File(remoteRoot, "big.bin").readBytes())
        assertEquals(data.size.toLong(), backend.stat("/big.bin").size)
        assertArrayEquals(data, backend.openRead("/big.bin").use { it.readBytes() })
        assertArrayEquals(
            data.copyOfRange(1_000_000, data.size),
            backend.openRead("/big.bin", offset = 1_000_000).use { it.readBytes() },
        )
    }

    @Test fun appendAndTruncate() {
        backend.openWrite("/log.txt").use { it.write("one\n".toByteArray()) }
        backend.openWrite("/log.txt", append = true).use { it.write("two\n".toByteArray()) }
        assertEquals("one\ntwo\n", File(remoteRoot, "log.txt").readText())
        backend.openWrite("/log.txt").use { it.write("z".toByteArray()) }
        assertEquals("z", File(remoteRoot, "log.txt").readText())
    }

    @Test fun randomReads() {
        val data = ByteArray(500_000) { (it * 17).toByte() }
        File(remoteRoot, "r.bin").writeBytes(data)
        backend.openRandom("/r.bin").use { r ->
            assertEquals(500_000L, r.size)
            val buf = ByteArray(100_000)
            assertEquals("大于单包上限的读要自己循环补满", 100_000, r.readFully(123_456, buf, 0, 100_000))
            assertArrayEquals(data.copyOfRange(123_456, 223_456), buf)
            assertEquals(50, r.readFully(499_950, buf, 0, 1000))
            assertEquals(-1, r.read(500_000, buf, 0, 10))
        }
    }

    @Test fun renameMkdirDelete() {
        remote("a.txt")
        remote("b.txt")
        assertEquals("/c.txt", backend.rename("/a.txt", "c.txt"))
        assertTrue(File(remoteRoot, "c.txt").exists())
        expect<FileBackendException.AlreadyExists> { backend.rename("/c.txt", "b.txt") }
        expect<FileBackendException> { backend.rename("/c.txt", "x/y") }

        assertEquals("/新目录", backend.createDirectory("/", "新目录"))
        assertTrue(File(remoteRoot, "新目录").isDirectory)
        expect<FileBackendException.AlreadyExists> { backend.createDirectory("/", "新目录") }

        remote("tree/x/y/z.txt")
        remote("keep/precious.txt", "safe")
        Files.createSymbolicLink(File(remoteRoot, "tree/link").toPath(), File(remoteRoot, "keep").toPath())
        backend.delete("/tree")
        assertFalse(File(remoteRoot, "tree").exists())
        assertEquals("删除不跟随符号链接", "safe", File(remoteRoot, "keep/precious.txt").readText())
        expect<FileBackendException> { backend.delete("/") }
    }

    @Test fun serverSideCopyViaExec() {
        remote("src dir/it's a.txt", "A")
        remote("src dir/sub/b.txt", "BB")
        var bytes = 0L
        val m = object : OpMonitor {
            override val cancelled = false
            override fun onBytes(delta: Long) { bytes += delta }
        }
        assertEquals("/copy of 'src'", backend.copy("/src dir", "/", "copy of 'src'", m))
        assertEquals("A", File(remoteRoot, "copy of 'src'/it's a.txt").readText())
        assertEquals("BB", File(remoteRoot, "copy of 'src'/sub/b.txt").readText())
        assertEquals(3L, bytes)
        assertEquals("引号被正确转义、只跑了一条命令", 1, execLog.size)
        assertTrue(execLog[0].startsWith("cp -a -- "))
        expect<FileBackendException.AlreadyExists> { backend.copy("/src dir", "/", "copy of 'src'") }
        expect<FileBackendException> { backend.copy("/src dir", "/src dir/sub", "x") }
    }

    @Test fun copyFallsBackToStreamingWhenExecUnavailable() {
        execEnabled = false
        remote("s/a.txt", "A")
        remote("s/sub/b.txt", "BB")
        assertEquals("/t", backend.copy("/s", "/", "t"))
        assertEquals("A", File(remoteRoot, "t/a.txt").readText())
        assertEquals("BB", File(remoteRoot, "t/sub/b.txt").readText())
    }

    @Test fun moveWithinServer() {
        remote("m/a.txt", "A")
        File(remoteRoot, "to").mkdir()
        assertEquals("/to/m2", backend.move("/m", "/to", "m2"))
        assertFalse(File(remoteRoot, "m").exists())
        assertEquals("A", File(remoteRoot, "to/m2/a.txt").readText())
    }

    @Test fun uploadAndDownloadBetweenLocalAndSftp() {
        val local = LocalBackend(stats = NioStatSource)
        val localDir = tmp.newFolder("local")
        File(localDir, "up/a.txt").apply { parentFile!!.mkdirs(); writeText("upload me") }
        File(localDir, "up/deep/b.bin").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(200_000) { it.toByte() }) }

        // 上传：本地 → SFTP
        val src = local.stat(File(localDir, "up").path)
        var sent = 0L
        val m = object : OpMonitor {
            override val cancelled = false
            override fun onBytes(delta: Long) { sent += delta }
        }
        val up = FileTransfer.copy(local, listOf(src), backend, "/", ConflictPolicy.KeepBoth, m)
        assertEquals(2, up.copiedFiles)
        assertEquals(200_009L, sent)
        assertEquals("upload me", File(remoteRoot, "up/a.txt").readText())
        assertEquals(200_000L, File(remoteRoot, "up/deep/b.bin").length())

        // 再传一次：KeepBoth 不覆盖
        FileTransfer.copy(local, listOf(src), backend, "/", ConflictPolicy.KeepBoth)
        assertTrue(File(remoteRoot, "up (1)/a.txt").exists())

        // 下载：SFTP → 本地
        val down = tmp.newFolder("down")
        FileTransfer.copy(backend, listOf(backend.stat("/up")), local, down.path)
        assertEquals("upload me", File(down, "up/a.txt").readText())
        assertArrayEquals(File(localDir, "up/deep/b.bin").readBytes(), File(down, "up/deep/b.bin").readBytes())
        assertEquals("修改时间跟着走（秒级）", File(localDir, "up/a.txt").lastModified() / 1000, File(down, "up/a.txt").lastModified() / 1000)

        // 跨后端移动 = 复制 + 删源
        FileTransfer.move(backend, listOf(backend.stat("/up (1)")), local, down.path)
        assertFalse(File(remoteRoot, "up (1)").exists())
        assertTrue(File(down, "up (1)/deep/b.bin").exists())
    }

    @Test fun cancelledUploadLeavesNoPartialFile() {
        val local = LocalBackend(stats = NioStatSource)
        val f = tmp.newFile("huge.bin").apply { writeBytes(ByteArray(4 * 1024 * 1024)) }
        var sent = 0L
        val m = object : OpMonitor {
            override val cancelled: Boolean get() = sent > 500_000
            override fun onBytes(delta: Long) { sent += delta }
        }
        expect<OperationCancelledException> { FileTransfer.copy(local, listOf(local.stat(f.path)), backend, "/", monitor = m) }
        assertFalse("半截文件要清掉", File(remoteRoot, "huge.bin").exists())
    }

    @Test fun reusesTheSshConnectionAndReconnectsAfterDrop() {
        remote("a.txt")
        // 模拟「终端已经连着」：先有一个使用方
        val terminal = connection.acquire()
        backend.list("/")
        backend.stat("/a.txt")
        assertEquals("SFTP 没有另开连接", 1, server.activeSessions.size)
        assertEquals(1, auths.get())

        // 连接断了：下一次操作自动重连
        terminal.session.close(true)
        terminal.close()
        val deadline = System.currentTimeMillis() + 5000
        while (server.activeSessions.isNotEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(1, backend.list("/").size)
        assertEquals(2, auths.get())
        assertEquals(1, server.activeSessions.size)

        // 关掉后端 = 归还使用权，连接随之断开
        backend.close()
        val end = System.currentTimeMillis() + 5000
        while (server.activeSessions.isNotEmpty() && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue(server.activeSessions.isEmpty())
        expect<FileBackendException.Disconnected> { backend.list("/") }
    }

    @Test fun connectFailureIsReportedAsDisconnected() {
        val bad = SftpBackend(
            SshConnection(
                SshTarget("127.0.0.1", server.port, "tester"),
                KnownHosts(tmp.newFile("kh2")),
                object : SshInteraction {
                    override fun confirmHostKey(request: HostKeyRequest) = HostKeyDecision.TrustOnce
                },
                authProvider = { SshAuth.Password("wrong".toCharArray()) },
            ),
        )
        val e = expect<FileBackendException.Disconnected> { bad.list("/") }
        assertTrue(e.message, e.message!!.contains("认证失败"))
    }

    @Test fun searchWalksRemoteTree() {
        remote("p/q/needle.log")
        remote("p/hay.txt")
        remote("p/.git/needle.idx")
        val found = ArrayList<String>()
        backend.search("/", SearchQuery("needle")) { found += it.path; true }
        assertEquals(listOf("/p/q/needle.log"), found)
    }

    @Test fun tenThousandEntries() {
        val dir = File(remoteRoot, "many").apply { mkdir() }
        repeat(10_000) { File(dir, "f%05d".format(it)).createNewFile() }
        val t0 = System.nanoTime()
        val entries = backend.list("/many")
        println("SftpBackend 1 万条目（本机回环）：list ${(System.nanoTime() - t0) / 1_000_000} ms")
        assertEquals(10_000, entries.size)
    }

    @Test fun setModified() {
        remote("t.txt")
        backend.setModified("/t.txt", 1_600_000_000_000L)
        assertEquals(1_600_000_000_000L, backend.stat("/t.txt").modifiedMillis)
    }
}
