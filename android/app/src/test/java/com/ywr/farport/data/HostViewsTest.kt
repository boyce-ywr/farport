package com.ywr.farport.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D17 唯一的真实风险：主机数据只能有一份。终端页 / 远控页 / 文件页都是同一集合按协议筛出来的视图，
 * 拿到的必须是同一个 [HostProfile] 对象（不是拷贝），改一处三页都变。
 */
class HostViewsTest {
    private val ssh1 = HostProfile(id = "s1", name = "web", host = "10.0.0.2", username = "ops")
    private val ssh2 = HostProfile(id = "s2", name = "", host = "nas.lan", username = "admin")
    private val vnc = HostProfile(id = "v1", name = "Mac mini", host = "10.0.0.8", port = 5900, username = "", protocol = Protocol.Vnc)
    private val rdp = HostProfile(id = "r1", name = "Win box", host = "10.0.0.9", port = 3389, username = "me", protocol = Protocol.Rdp)
    private val all = listOf(ssh1, vnc, ssh2, rdp)

    @Test fun `终端页只有 SSH，远控页只有 VNC 与 RDP`() {
        assertEquals(listOf(ssh1, ssh2), HostViews.terminal(all))
        assertEquals(listOf(vnc, rdp), HostViews.remote(all))
        assertEquals(listOf(vnc), HostViews.remote(all, RemoteFilter.Vnc))
        assertEquals(listOf(rdp), HostViews.remote(all, RemoteFilter.Rdp))
        assertEquals(HostViews.terminal(all), HostViews.sftp(all))
    }

    @Test fun `三个视图拿到的是同一份对象，不是拷贝`() {
        for (h in HostViews.terminal(all) + HostViews.remote(all) + HostViews.sftp(all)) {
            assertSame(all.first { it.id == h.id }, h)
        }
        // 每台主机恰好出现在一个打开方式里（终端或远控），不会两边各一份
        val ids = HostViews.terminal(all).map { it.id } + HostViews.remote(all).map { it.id }
        assertEquals(all.map { it.id }.sorted(), ids.sorted())
    }

    @Test fun `改了主机配置，视图跟着变（数据层只有一处）`() {
        val repo = all.toMutableList()
        repo[repo.indexOf(ssh1)] = ssh1.copy(protocol = Protocol.Rdp, port = 3389)
        assertEquals(listOf("s2"), HostViews.terminal(repo).map { it.id })
        assertEquals(listOf("s1", "v1", "r1"), HostViews.remote(repo).map { it.id })
    }

    @Test fun `搜索匹配名称 地址 用户名，不分大小写`() {
        assertTrue(HostViews.matches(ssh1, "WEB"))
        assertTrue(HostViews.matches(ssh2, "nas"))
        assertTrue(HostViews.matches(ssh2, "adm"))
        assertTrue(HostViews.matches(rdp, "  "))
        assertEquals(listOf(vnc), HostViews.remote(all).filter { HostViews.matches(it, "mac") })
    }

    @Test fun `分组：置顶和用过的进常用，其余按名字`() {
        val pinned = setOf("s2")
        val used = mapOf("s1" to 100L, "v1" to 300L)
        val g = HostViews.group(all, { it in pinned }, { used[it] ?: 0L })
        assertEquals(listOf("s2", "v1", "s1"), g.frequent.map { it.id })
        assertEquals(listOf("r1"), g.others.map { it.id })
        assertTrue(HostViews.group(emptyList(), { false }, { 0L }).isEmpty)
    }
}
