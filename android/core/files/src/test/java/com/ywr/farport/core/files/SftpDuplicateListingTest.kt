package com.ywr.farport.core.files

import com.ywr.farport.core.ssh.HostKeyDecision
import com.ywr.farport.core.ssh.HostKeyRequest
import com.ywr.farport.core.ssh.KnownHosts
import com.ywr.farport.core.ssh.SshAuth
import com.ywr.farport.core.ssh.SshConnection
import com.ywr.farport.core.ssh.SshInteraction
import com.ywr.farport.core.ssh.SshTarget
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.sftp.server.DirectoryHandle
import org.apache.sshd.sftp.server.SftpFileSystemAccessor
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.apache.sshd.sftp.server.SftpSubsystemProxy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * 服务器把同一目录项列两次（v1.4.0 真机：Windows OpenSSH 列 `C:\` 时 `$Recycle.Bin` 出现两次，界面直接崩）。
 * 这里用 MINA 的 SFTP 服务端 + 一个「每项都重复吐一遍」的目录读取器复现：远端根下建一个叫 `C:` 的目录，
 * 路径形状和 Windows OpenSSH 一模一样（`/C:/$Recycle.Bin`）。
 */
class SftpDuplicateListingTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var remoteRoot: File
    private lateinit var server: SshServer
    private lateinit var connection: SshConnection
    private lateinit var backend: SftpBackend

    /** 目录流把每一项都给两遍（模拟有毛病的服务器）；`.`/`..` 由 MINA 自己加，不受影响。 */
    private class DuplicatingAccessor : SftpFileSystemAccessor {
        override fun openDirectory(
            subsystem: SftpSubsystemProxy,
            dirHandle: DirectoryHandle,
            dir: Path,
            handle: String,
            vararg linkOptions: LinkOption,
        ): DirectoryStream<Path> {
            val names = Files.newDirectoryStream(dir).use { s -> s.toList() }
            val doubled = names + names
            return object : DirectoryStream<Path> {
                override fun iterator(): MutableIterator<Path> = doubled.toMutableList().iterator()
                override fun close() {}
            }
        }
    }

    @Before fun setUp() {
        remoteRoot = tmp.newFolder("remote")
        File(remoteRoot, "C:/\$Recycle.Bin/S-1-5-21").mkdirs()
        File(remoteRoot, "C:/Users/tester").mkdirs()
        File(remoteRoot, "C:/pagefile.sys").writeText("x")
        File(remoteRoot, "C:/Users/tester/note.txt").writeText("hello")
        server = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(tmp.newFile("hostkey").apply { delete() }.toPath())
            setPasswordAuthenticator { _, pw, _ -> pw == "s3cret" }
            fileSystemFactory = VirtualFileSystemFactory(remoteRoot.toPath())
            subsystemFactories = listOf(SftpSubsystemFactory.Builder().withFileSystemAccessor(DuplicatingAccessor()).build())
            start()
        }
        connection = SshConnection(
            SshTarget("127.0.0.1", server.port, "tester"),
            KnownHosts(tmp.newFile("known_hosts")),
            object : SshInteraction {
                override fun confirmHostKey(request: HostKeyRequest) = HostKeyDecision.TrustAndSave
            },
            authProvider = { SshAuth.Password("s3cret".toCharArray()) },
        )
        backend = SftpBackend(connection)
    }

    @After fun tearDown() {
        backend.close()
        connection.close()
        server.stop(true)
    }

    @Test fun `服务器重复列出的条目在后端去重，key 唯一`() {
        val list = backend.list("/C:")
        assertEquals(
            listOf("/C:/\$Recycle.Bin", "/C:/Users", "/C:/pagefile.sys"),
            list.map { it.path }.sorted(),
        )
        val keys = FileListing.lazyKeys(list)
        assertEquals(keys.size, keys.toSet().size)
        // 结尾带斜杠地列同一目录，结果一样
        assertEquals(list.map { it.path }.sorted(), backend.list("/C:/").map { it.path }.sorted())
    }

    @Test fun `递归操作不会因为重复条目把同一个文件做两遍`() {
        // 搜索：每个匹配只出一次
        val found = ArrayList<FileEntry>()
        backend.search("/C:", SearchQuery("e", includeHidden = true), OpMonitor.None) { found += it; true }
        assertEquals(found.map { it.path }.distinct(), found.map { it.path })
        assertEquals(true, found.any { it.path == "/C:/Users/tester/note.txt" })

        // 下载整个目录：重复条目以前会被当成「重名」再写一份 `note (1).txt`
        val local = LocalBackend(stats = NioStatSource)
        val dst = tmp.newFolder("dst")
        FileTransfer.copy(backend, listOf(backend.stat("/C:/Users")), local, dst.absolutePath, ConflictPolicy.KeepBoth, OpMonitor.None)
        assertEquals(listOf("Users/tester", "Users/tester/note.txt"), dst.walkTopDown().drop(2).map { it.relativeTo(dst).path }.sorted().toList())
        assertEquals("hello", File(dst, "Users/tester/note.txt").readText())
    }
}
