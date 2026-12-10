package com.ywr.farport.core.files

import com.ywr.farport.core.ssh.HostKeyDecision
import com.ywr.farport.core.ssh.HostKeyRequest
import com.ywr.farport.core.ssh.KnownHosts
import com.ywr.farport.core.ssh.SshAuth
import com.ywr.farport.core.ssh.SshConnection
import com.ywr.farport.core.ssh.SshInteraction
import com.ywr.farport.core.ssh.SshTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.time.Duration

/**
 * 终端附件对**真实 OpenSSH**（waypoint-rig）的端到端：同一条 SSH 连接上开 SFTP 传 2 个文件（其中一个同名续号）
 * → 远端 `stat` 大小一致 → 把要插进终端的那段文字原样交给远端 shell `ls`，路径都存在。默认跳过：
 *
 * ```
 * WAYPOINT_RIG=ywr@172.17.0.1:2232 WAYPOINT_RIG_KEY=~/.cache/waypoint-rig/m2_test_key \
 *   ./gradlew :core:files:testDebugUnitTest --tests '*AttachmentRigTest*'
 * ```
 */
class AttachmentRigTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun uploadTwoFilesVerifyAndPathsExist() {
        val rig = System.getenv("WAYPOINT_RIG").orEmpty()
        val keyPath = System.getenv("WAYPOINT_RIG_KEY").orEmpty()
        assumeTrue("未设置 WAYPOINT_RIG / WAYPOINT_RIG_KEY，跳过", rig.isNotBlank() && keyPath.isNotBlank())
        val user = rig.substringBefore('@')
        val host = rig.substringAfter('@').substringBefore(':')
        val port = rig.substringAfter(':', "22").toInt()
        val key = File(keyPath.replaceFirst("~", System.getProperty("user.home").orEmpty())).readBytes()
        val conn = SshConnection(
            SshTarget(host, port, user),
            KnownHosts(tmp.newFile("known_hosts")),
            object : SshInteraction {
                override fun confirmHostKey(request: HostKeyRequest) = HostKeyDecision.TrustOnce
            },
            authProvider = { SshAuth.PublicKey(key.copyOf()) },
        )
        val backend = SftpBackend(conn)
        val dir = "~/.cache/farport-attach-rig-${System.nanoTime()}"
        var created: String? = null
        try {
            val photo = ByteArray(1_234_567) { (it * 31).toByte() }
            val note = "第二个文件 with space\n".toByteArray()
            val seen = ArrayList<UploadProgress>()
            val inserted = ArrayList<String>()
            val r = AttachmentRunner().run(
                connected = { true },
                uploader = { AttachmentUploader(backend) },
                sources = listOf(
                    UploadSource("shot.png", photo.size.toLong()) { ByteArrayInputStream(photo) },
                    UploadSource("shot.png", note.size.toLong()) { ByteArrayInputStream(note) },
                ),
                dirSpec = dir,
                onProgress = { seen += it },
                cancelled = { false },
                insert = { inserted += it },
            )
            val paths = r.getOrThrow()
            created = PosixPath.parent(paths[0])
            assertEquals(2, paths.size)
            assertTrue(paths[0], paths[0].endsWith("/shot.png"))
            assertTrue(paths[1], paths[1].endsWith("/shot-1.png"))
            assertEquals(1f, seen.last().overall)

            // 远端自己数的大小
            val sizes = conn.exec("stat -c %s -- " + paths.joinToString(" ") { SshConnection.shellQuote(it) }, Duration.ofSeconds(20))
            assertTrue(sizes.stderrText(), sizes.ok)
            assertEquals(listOf(photo.size.toString(), note.size.toString()), sizes.stdoutText().trim().lines())

            // 插进终端的那段文字交给远端 shell：每个路径都解析得出来、都存在
            val text = inserted.single()
            assertTrue("不回车", !text.contains('\n') && !text.contains('\r'))
            val ls = conn.exec("ls -1 -- $text", Duration.ofSeconds(20))
            assertTrue(ls.stderrText(), ls.ok)
            assertEquals(paths.sorted(), ls.stdoutText().trim().lines().sorted())
            println("附件 rig：$text")
        } finally {
            created?.let { d -> runCatching { conn.exec("rm -rf -- " + SshConnection.shellQuote(d), Duration.ofSeconds(20)) } }
            backend.close()
            conn.close()
        }
    }
}
