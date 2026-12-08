package com.ywr.farport.data

import com.ywr.farport.core.mux.MuxKind
import com.ywr.farport.core.mux.OpenMode
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 主机的「打开方式」：hosts.json 的读写、旧版（v1.3.0 的 mux.tsv）迁移、不影响 SSH 连接复用。 */
class HostOpenModeTest {
    private val ssh = HostProfile(id = "s1", name = "devbox", host = "172.17.0.1", port = 2232, username = "ywr")

    @Test fun `四种打开方式写进去读回来都一样`() {
        val hosts = OpenMode.entries.mapIndexed { i, m -> ssh.copy(id = "s$i", openMode = m) }
        val back = HostRepository.decodeHosts(HostRepository.encodeHosts(hosts))
        assertEquals(hosts, back)
        assertEquals(OpenMode.entries, back.map { it.openMode })
    }

    @Test fun `跟随全局不落盘；认不出的值回落跟随全局`() {
        val arr = JSONArray(HostRepository.encodeHosts(listOf(ssh, ssh.copy(id = "s2", openMode = OpenMode.Tmux))))
        assertFalse("默认值不写", arr.getJSONObject(0).has("openMode"))
        assertEquals("tmux", arr.getJSONObject(1).getString("openMode"))
        // v1.3.0 及以前的 hosts.json 没有这个字段；未来版本的新值（zellij）也不让读挂
        val old = """[{"id":"a","host":"h","username":"u"},{"id":"b","host":"h","username":"u","openMode":"zellij"}]"""
        assertEquals(listOf(OpenMode.FollowGlobal, OpenMode.FollowGlobal), HostRepository.decodeHosts(old).map { it.openMode })
    }

    @Test fun `远程桌面主机不写打开方式`() {
        val vnc = HostProfile(id = "v", name = "mac", host = "10.0.0.8", port = 5900, username = "", protocol = Protocol.Vnc, openMode = OpenMode.Tmux)
        assertFalse(JSONArray(HostRepository.encodeHosts(listOf(vnc))).getJSONObject(0).has("openMode"))
    }

    @Test fun `旧版「连接时进入」迁成打开方式，只迁还在跟随全局的 SSH 主机`() {
        val hosts = listOf(
            ssh,
            ssh.copy(id = "s2", openMode = OpenMode.Shell),
            ssh.copy(id = "s3"),
            HostProfile(id = "r1", name = "win", host = "10.0.0.9", port = 3389, username = "me", protocol = Protocol.Rdp),
        )
        val out = HostRepository.withLegacyOpenModes(
            hosts,
            mapOf("s1" to MuxKind.Herdr, "s2" to MuxKind.Tmux, "r1" to MuxKind.Tmux, "gone" to MuxKind.Tmux),
        )
        assertEquals(listOf(OpenMode.Herdr, OpenMode.Shell, OpenMode.FollowGlobal, OpenMode.FollowGlobal), out.map { it.openMode })
    }

    @Test fun `改打开方式不算换了连接（不断开正在用的 SSH）`() {
        assertTrue(ssh.sameConnection(ssh.copy(openMode = OpenMode.Herdr)))
        assertTrue(ssh.sameConnection(ssh.copy(wol = WolConfig(mac = "00:11:22:33:44:55"))))
        assertFalse(ssh.sameConnection(ssh.copy(port = 22)))
        assertFalse(ssh.sameConnection(ssh.copy(jumpHostId = "j")))
    }
}
