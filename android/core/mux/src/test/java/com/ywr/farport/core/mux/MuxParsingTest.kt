package com.ywr.farport.core.mux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MuxParsingTest {
    private fun line(vararg f: Any) = f.joinToString("\t")

    @Test
    fun parsesTmuxListSessions() {
        val out = listOf(
            line("work", 3, 1, 1796737679, 1796737999),
            line("build", 1, 0, 1796730000, 1796730000),
        ).joinToString("\n") + "\n"
        val l = MuxParsing.tmuxSessions(out)
        assertEquals(listOf("work", "build"), l.sessions.map { it.name })
        val w = l.sessions[0]
        assertEquals(3, w.windows)
        assertEquals(1, w.attached)
        assertEquals(1796737679L, w.createdAt)
        assertEquals(1796737999L, w.lastActiveAt)
        assertTrue(w.running)
        assertTrue(w.renamable)
        assertTrue(l.unsupported.isEmpty())
    }

    @Test
    fun tmuxMalformedLinesAreDropped() {
        val out = listOf(
            "",
            "garbage without tabs",
            line("short", 1),
            line("too", 1, 0, 1, 2, "many"),
            line("badwin", "x", 0, 1, 2),
            // tmux 3.3 在没有 locale 时把 Tab 换成 `_`：整行成了一个字段，丢掉
            "work_1_0_1796737679_1796737679",
            line("ok", 2, 0, "", "") + "\r",
        ).joinToString("\n")
        val l = MuxParsing.tmuxSessions(out)
        assertEquals(listOf("ok"), l.sessions.map { it.name })
        assertEquals(0L, l.sessions[0].createdAt)
    }

    @Test
    fun tmuxRejectsNonAsciiNames() {
        val out = listOf(line("工作", 1, 0, 1, 1), line("a b", 1, 0, 1, 1), line("ok-1", 1, 0, 1, 1)).joinToString("\n")
        val l = MuxParsing.tmuxSessions(out)
        assertEquals(listOf("ok-1"), l.sessions.map { it.name })
        assertEquals(listOf("工作", "a b"), l.unsupported)
    }

    @Test
    fun recognisesTmuxNoServer() {
        assertTrue(MuxParsing.tmuxNoServer("no server running on /tmp/tmux-1000/default\n"))
        assertTrue(MuxParsing.tmuxNoServer("error connecting to /tmp/tmux-1000/default (No such file or directory)"))
        assertTrue(MuxParsing.tmuxNoServer("no sessions"))
        assertFalse(MuxParsing.tmuxNoServer("error connecting to /tmp/tmux-1000/default (Permission denied)"))
        assertFalse(MuxParsing.tmuxNoServer("lost server"))
    }

    @Test
    fun parsesHerdrSessionList() {
        val json = """{"sessions":[
            {"default":true,"name":"default","running":true,"session_dir":"/home/u/.config/herdr","socket_path":"/home/u/.config/herdr/herdr.sock"},
            {"default":false,"name":"agents","running":false,"session_dir":"/home/u/.config/herdr/sessions/agents"},
            {"name":"工作","running":true},
            {"running":true}
        ]}"""
        val l = MuxParsing.herdrSessions(json)!!
        assertEquals(listOf("default", "agents"), l.sessions.map { it.name })
        assertEquals(listOf("工作"), l.unsupported)
        val d = l.sessions[0]
        assertTrue(d.running)
        assertFalse("default 会话不能改名", d.renamable)
        val a = l.sessions[1]
        assertFalse(a.running)
        assertTrue("已停止、目录是 sessions/<名> 的可以改名", a.renamable)
        assertFalse("运行中的 herdr 会话不能改名", a.copy(running = true).renamable)
        assertTrue("Windows 路径也认", a.copy(directory = "C:\\Users\\u\\herdr\\sessions\\agents").renamable)
        assertNull(MuxParsing.herdrSessions("error: server_not_running"))
        assertNull(MuxParsing.herdrSessions("""{"error":"x"}"""))
    }

    private val list = MuxScripts.LIST_MARK
    private val rc = MuxScripts.RC_MARK

    @Test
    fun probeMissingTool() {
        val p = MuxProbes.parse(MuxKind.Tmux, 127, "", "Farport: tmux not found")
        assertEquals(MuxAvailability.Missing, p.availability)
        assertNull(p.listing)
    }

    @Test
    fun probeNoServerIsEmptyList() {
        val p = MuxProbes.parse(MuxKind.Tmux, 0, "tmux 3.6\n$list\n\n$rc 1\n", "no server running on /tmp/tmux-1000/default\n")
        assertEquals(MuxAvailability.Available("tmux 3.6"), p.availability)
        assertEquals(emptyList<MuxSession>(), p.listing!!.sessions)
    }

    @Test
    fun probeWithSessions() {
        val p = MuxProbes.parse(MuxKind.Tmux, 0, "tmux 3.6\r\n$list\n" + line("work", 2, 0, 10, 20) + "\n\n$rc 0\n", "")
        assertEquals(listOf("work"), p.listing!!.sessions.map { it.name })
    }

    @Test
    fun probeTmuxOtherFailureIsAnError() {
        try {
            MuxProbes.parse(MuxKind.Tmux, 0, "tmux 3.6\n$list\n\n$rc 1\n", "error connecting to /tmp/tmux-1000/default (Permission denied)\n")
            fail()
        } catch (e: MuxException) {
            assertTrue(e.message!!, e.message!!.contains("Permission denied"))
        }
        try {
            MuxProbes.parse(MuxKind.Tmux, 255, "", "")
            fail()
        } catch (e: MuxException) {
            assertTrue(e.message!!, e.message!!.contains("255"))
        }
    }

    @Test
    fun probeHerdr() {
        val ok = MuxProbes.parse(MuxKind.Herdr, 0, "herdr 0.9.5\n$list\n{\"sessions\":[{\"name\":\"default\",\"running\":true}]}\n\n$rc 0\n", "")
        assertEquals(listOf("default"), ok.listing!!.sessions.map { it.name })
        val old = MuxProbes.parse(MuxKind.Herdr, 0, "herdr 0.8.0\n$list\n", "")
        assertEquals(MuxAvailability.Outdated("0.8"), old.availability)
        assertNull(old.listing)
    }

    @Test
    fun scriptsQuoteEverything() {
        assertEquals("'a'\\''b'", MuxScripts.quote("a'b"))
        // 会话名经 =名 精确匹配；单引号包住，不会被远端 shell 展开
        assertEquals("'=work'", MuxScripts.tmuxTarget("work"))
        val attach = MuxScripts.attach(MuxKind.Tmux, "work")
        assertTrue(attach.startsWith("/bin/sh -c '"))
        assertTrue(attach.contains("attach-session -t '\\''=work'\\''"))
        assertFalse(attach.contains(" -d "))
        assertTrue(MuxScripts.attach(MuxKind.Tmux, "work", detachOthers = true).contains("attach-session -d -t"))
        assertTrue(MuxScripts.attach(MuxKind.Herdr, "w", create = true).contains("--session '\\''w'\\''"))
        assertTrue(MuxScripts.attach(MuxKind.Herdr, "w").contains("session attach '\\''w'\\''"))
        assertTrue(MuxScripts.tmux("it-1").endsWith(" -u -L 'it-1'"))
    }
}
