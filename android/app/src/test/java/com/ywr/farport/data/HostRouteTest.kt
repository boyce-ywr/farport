package com.ywr.farport.data

import com.ywr.farport.core.ssh.JumpChainException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 主机配置层的链路：SSH 的跳板链、VNC / RDP 经隧道主机的链、下拉候选。 */
class HostRouteTest {
    private fun ssh(id: String, jump: String? = null) =
        HostProfile(id = id, name = id.uppercase(), host = "$id.lan", username = "u", jumpHostId = jump)

    private fun vnc(id: String, via: String?) =
        HostProfile(id = id, name = id.uppercase(), host = "$id.lan", port = 5900, username = "", protocol = Protocol.Vnc, remote = RemoteOptions(viaHostId = via))

    private fun names(chain: List<HostProfile>) = chain.map { it.id }

    @Test fun sshChainAndVncTunnelChain() {
        val a = ssh("a")
        val b = ssh("b", jump = "a")
        val t = ssh("t", jump = "b")
        val v = vnc("v", via = "b")
        val all = listOf(a, b, t, v)
        assertEquals(emptyList<String>(), names(routeOf(a, all)))
        assertEquals(listOf("a", "b"), names(routeOf(t, all)))
        // VNC 经隧道主机 b：b 的跳板链 + b 自己
        assertEquals(listOf("a", "b"), names(routeOf(v, all)))
    }

    @Test fun jumpHostIdIsIgnoredForRemoteDesktops() {
        // VNC / RDP 只认隧道主机，jumpHostId 不起作用
        val v = vnc("v", via = null).copy(jumpHostId = "a")
        assertEquals(emptyList<String>(), routeOf(v, listOf(ssh("a"), v)))
    }

    @Test fun draftEditsAreUsedInsteadOfTheSavedCopy() {
        // 编辑器里的草稿（还没保存）要按草稿算：a 改成经 t → 成环
        val a = ssh("a")
        val t = ssh("t", jump = "a")
        try {
            routeOf(a.copy(jumpHostId = "t"), listOf(a, t))
            fail("应当成环")
        } catch (e: JumpChainException) {
            assertEquals(JumpChainException.Kind.Cycle, e.kind)
        }
    }

    @Test fun nonSshJumpAndTooLongAreRejected() {
        val v = vnc("v", via = null)
        try {
            routeOf(ssh("t", jump = "v"), listOf(v))
            fail("VNC 主机不能当跳板")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message, e.message!!.contains("V"))
        }
        val chain = listOf(ssh("a"), ssh("b", "a"), ssh("c", "b"), ssh("d", "c"))
        try {
            routeOf(ssh("t", jump = "d"), chain)
            fail("4 台跳板应被拒绝")
        } catch (e: JumpChainException) {
            assertEquals(JumpChainException.Kind.TooLong, e.kind)
        }
        // VNC 经 c（c 前面 2 台）= 3 台，正好在边界上
        assertEquals(listOf("a", "b", "c"), names(routeOf(vnc("v2", via = "c"), chain)))
    }

    @Test fun candidatesOnlyListUsableSshHosts() {
        val a = ssh("a")
        val b = ssh("b", jump = "a")
        val v = vnc("v", via = "b")
        val all = listOf(a, b, v)
        // 编辑 a：b 经由 a（会成环）、v 不是 SSH 主机 → 都不能选；v 经 b 经 a，a 下面有 2 层，自己还能再接 1 台但没有可选的
        assertEquals(emptyList<String>(), names(jumpCandidates("a", all)))
        // 新建：a、b 都行
        assertEquals(listOf("a", "b"), names(jumpCandidates(null, all)))
    }
}
