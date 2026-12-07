package com.ywr.waypoint.core.files

import com.ywr.waypoint.core.ssh.HostKeyDecision
import com.ywr.waypoint.core.ssh.HostKeyRequest
import com.ywr.waypoint.core.ssh.KnownHosts
import com.ywr.waypoint.core.ssh.SshAuth
import com.ywr.waypoint.core.ssh.SshConnection
import com.ywr.waypoint.core.ssh.SshInteraction
import com.ywr.waypoint.core.ssh.SshTarget
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 对**真实 OpenSSH**（本机的 waypoint-rig 靶机）跑的 SFTP 集成测试。默认跳过；设了环境变量才跑：
 *
 * ```
 * WAYPOINT_RIG=ywr@172.17.0.1:2232 WAYPOINT_RIG_KEY=~/.cache/waypoint-rig/m2_test_key \
 *   WAYPOINT_RIG_DIR=$HOME/.cache/waypoint-rig/home \
 *   ./gradlew :core:files:testDebugUnitTest --tests '*SftpRigTest*'
 * ```
 *
 * 和 [SftpBackendTest]（MINA 内嵌服务端）互补：这里验证的是对 OpenSSH `internal-sftp` 的兼容性、
 * `statvfs@openssh.com` 容量扩展、以及真正的服务器端 `cp -a`。
 */
class SftpRigTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun backend(): Pair<SftpBackend, SshConnection> {
        val rig = System.getenv("WAYPOINT_RIG")
        val keyPath = System.getenv("WAYPOINT_RIG_KEY")
        assumeTrue("未设置 WAYPOINT_RIG / WAYPOINT_RIG_KEY，跳过", !rig.isNullOrBlank() && !keyPath.isNullOrBlank())
        val user = rig!!.substringBefore('@')
        val host = rig.substringAfter('@').substringBefore(':')
        val port = rig.substringAfter(':', "22").toInt()
        val key = File(keyPath!!.replaceFirst("~", System.getProperty("user.home").orEmpty())).readBytes()
        val c = SshConnection(
            SshTarget(host, port, user),
            KnownHosts(tmp.newFile("known_hosts")),
            object : SshInteraction {
                override fun confirmHostKey(request: HostKeyRequest) = HostKeyDecision.TrustOnce
            },
            authProvider = { SshAuth.PublicKey(key.copyOf()) },
        )
        return SftpBackend(c) to c
    }

    @Test fun fullCycleAgainstOpenSsh() {
        val (b, c) = backend()
        try {
            // 默认在登录目录下干活；WAYPOINT_RIG_DIR 可以指到一个专门的目录（靶机账号的家目录是真实的 home）
            val home = System.getenv("WAYPOINT_RIG_DIR")?.takeIf { it.isNotBlank() } ?: b.homePath()
            val work = "wp-m2-rig-${System.nanoTime()}"
            val dir = b.createDirectory(home, work)
            try {
                // 上传 5 MB，随机读校验，下载回来比对
                val data = ByteArray(5 * 1024 * 1024) { (it * 2654435761L ushr 13).toByte() }
                val t0 = System.nanoTime()
                b.openWrite("$dir/up.bin").use { it.write(data) }
                val upMs = (System.nanoTime() - t0) / 1_000_000
                assertEquals(data.size.toLong(), b.stat("$dir/up.bin").size)
                val t1 = System.nanoTime()
                assertArrayEquals(data, b.openRead("$dir/up.bin").use { it.readBytes() })
                val downMs = (System.nanoTime() - t1) / 1_000_000
                println("OpenSSH rig：上传 5 MB $upMs ms，下载 5 MB $downMs ms")
                b.openRandom("$dir/up.bin").use { r ->
                    val buf = ByteArray(70_000)
                    assertEquals(70_000, r.readFully(1_234_567, buf, 0, buf.size))
                    assertArrayEquals(data.copyOfRange(1_234_567, 1_304_567), buf)
                }

                // 修改时间能设上（上传/下载保留 mtime 靠它；OpenSSH 是 SFTP v3，atime/mtime 必须一起给）
                b.setModified("$dir/up.bin", 1_600_000_000_000L)
                assertEquals(1_600_000_000_000L, b.stat("$dir/up.bin").modifiedMillis)

                // 改名、建目录、符号链接、权限位
                assertEquals("$dir/renamed 文件.bin", b.rename("$dir/up.bin", "renamed 文件.bin"))
                val sub = b.createDirectory(dir, "sub dir")
                b.openWrite("$sub/it's.txt").use { it.write("quote".toByteArray()) }
                val listed = b.list(dir).associateBy { it.name }
                assertEquals(setOf("renamed 文件.bin", "sub dir"), listed.keys)
                assertTrue(listed.getValue("sub dir").isDirectory)
                assertTrue(listed.getValue("renamed 文件.bin").mode and "600".toInt(8) == "600".toInt(8))

                // 服务器端复制（真正的 cp -a）与移动
                assertEquals("$dir/copy", b.copy(sub, dir, "copy"))
                assertEquals("quote", b.openRead("$dir/copy/it's.txt").use { it.readBytes().decodeToString() })
                assertEquals("$dir/copy/moved.txt", b.move("$dir/copy/it's.txt", "$dir/copy", "moved.txt"))

                // 容量：OpenSSH 支持 statvfs 扩展
                val space = b.space(dir)
                assertNotNull("OpenSSH 应支持 statvfs@openssh.com", space)
                assertTrue(space!!.totalBytes > 0 && space.freeBytes in 0..space.totalBytes)

                // 搜索
                val found = ArrayList<String>()
                b.search(dir, SearchQuery("*.txt")) { found += it.name; true }
                assertEquals(setOf("it's.txt", "moved.txt"), found.toSet())
            } finally {
                b.delete(dir)
            }
            assertFalse(b.exists(dir))
        } finally {
            b.close()
            c.close()
        }
    }
}
