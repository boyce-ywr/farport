package com.ywr.farport.core.files

import com.ywr.farport.core.ssh.HostKeyDecision
import com.ywr.farport.core.ssh.HostKeyRequest
import com.ywr.farport.core.ssh.KnownHosts
import com.ywr.farport.core.ssh.SshAuth
import com.ywr.farport.core.ssh.SshConnection
import com.ywr.farport.core.ssh.SshInteraction
import com.ywr.farport.core.ssh.SshTarget
import org.apache.sshd.sftp.client.SftpClientFactory
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 对**真 Windows OpenSSH** 跑的列目录检查（v1.4.0 真机崩溃 `Key "/C:/$Recycle.Bin" was already used` 的回归）。
 * 默认跳过；设了环境变量才跑：
 *
 * ```
 * FARPORT_WIN_SFTP=<user>@127.0.0.1:<port> FARPORT_WIN_SFTP_KEY=<私钥路径> [FARPORT_WIN_SFTP_DIR=/C:/] \
 *   ./gradlew :core:files:testDebugUnitTest --tests '*SftpWindowsRigTest*' -i
 * ```
 *
 * 同一条连接上先用 MINA 原样读一遍目录（服务器给了什么就是什么），再走我们自己的 [SftpBackend.list]，
 * 打印「原始条目数 / 去重后条目数 / 被丢弃的重复项示例」，并断言 [SftpBackend.list] 的结果没有重复路径。
 */
class SftpWindowsRigTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun listDriveRootHasNoDuplicatePaths() {
        val rig = System.getenv("FARPORT_WIN_SFTP")
        val keyPath = System.getenv("FARPORT_WIN_SFTP_KEY")
        assumeTrue("未设置 FARPORT_WIN_SFTP / FARPORT_WIN_SFTP_KEY，跳过", !rig.isNullOrBlank() && !keyPath.isNullOrBlank())
        val dir = System.getenv("FARPORT_WIN_SFTP_DIR")?.takeIf { it.isNotBlank() } ?: "/C:/"
        val user = rig!!.substringBefore('@')
        val host = rig.substringAfter('@').substringBefore(':')
        val port = rig.substringAfter('@').substringAfter(':', "22").toInt()
        val key = File(keyPath!!).readBytes()
        val connection = SshConnection(
            SshTarget(host, port, user),
            KnownHosts(tmp.newFile("known_hosts")),
            object : SshInteraction {
                override fun confirmHostKey(request: HostKeyRequest) = HostKeyDecision.TrustOnce
            },
            authProvider = { SshAuth.PublicKey(key.copyOf()) },
        )
        val backend = SftpBackend(connection)
        try {
            // 服务器原样给的（只去掉 . 和 ..，和 SftpBackend.list 一致）
            val normalized = PosixPath.normalize(dir)
            val prefix = if (normalized == PosixPath.ROOT) "/" else "$normalized/"
            var serverVersion = "?"
            var batchSizes = emptyList<Int>()
            val raw = connection.acquire().use { lease ->
                serverVersion = lease.session.serverVersion.orEmpty()
                SftpClientFactory.instance().createSftpClient(lease.session).use { c ->
                    // 逐批 READDIR，把每批多少条也记下来（Windows OpenSSH 9.5 实测：整个目录会枚举两遍再给 EOF）
                    val h = c.openDir(normalized)
                    try {
                        val batches = ArrayList<List<String>>()
                        while (true) batches += (c.readDir(h) ?: break).map { it.filename }
                        batchSizes = batches.map { it.size }
                        batches.flatten().filter { it != "." && it != ".." }.map { prefix + it }
                    } finally {
                        c.close(h)
                    }
                }
            }
            val listed = backend.list(dir)
            val rawDupes = raw.groupingBy { FileListing.keyOf(it) }.eachCount().filterValues { it > 1 }
            val keys = listed.map { FileListing.keyOf(it.path) }

            println("[win-sftp] server=$serverVersion dir=$dir READDIR 每批条数=$batchSizes")
            println("[win-sftp] 原始条目数=${raw.size} 去重后（原始按路径）=${raw.map { FileListing.keyOf(it) }.toSet().size} SftpBackend.list=${listed.size}")
            println("[win-sftp] 原始里重复的路径=${if (rawDupes.isEmpty()) "无" else rawDupes.entries.take(5).joinToString { "${it.key}×${it.value}" }}")
            println("[win-sftp] 被丢弃的重复项=${raw.size - listed.size}")
            println("[win-sftp] 条目=" + listed.map { it.name }.sorted().joinToString(" | "))

            assertEquals("SftpBackend.list 里有重复路径", keys.size, keys.toSet().size)
            assertEquals("SftpBackend.list 去掉的条目数应正好等于服务器给的重复数", raw.map { FileListing.keyOf(it) }.toSet().size, listed.size)
            val recycle = listed.count { it.name.equals("\$Recycle.Bin", ignoreCase = true) }
            println("[win-sftp] \$Recycle.Bin 出现次数=$recycle")
            // 只有盘符根（`/C:`）下才有回收站
            if (Regex("/[A-Za-z]:").matches(normalized)) assertEquals("\$Recycle.Bin 应恰好出现一次", 1, recycle)
        } finally {
            backend.close()
            connection.close()
        }
    }
}
