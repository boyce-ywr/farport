package com.ywr.farport.core.mux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MuxMemoryTest {
    private fun tmux(name: String, activity: Long = 0, running: Boolean = true) =
        MuxSession(MuxKind.Tmux, name, running = running, createdAt = 1, activityAt = activity)

    @Test
    fun remembersPerHostAndPersists() {
        val dir = Files.createTempDirectory("mux").toFile()
        val f = File(dir, "mux.tsv")
        var changes = 0
        val m = MuxMemory(f).apply { onChange = { changes++ } }
        m.remember("h1", MuxKind.Tmux, "work", now = 1000)
        m.remember("h2", MuxKind.Herdr, "agents", now = 2000)
        m.setEntry("h1", MuxKind.Tmux)
        assertEquals(3, changes)

        val again = MuxMemory(f)
        assertEquals(MuxMemo(MuxKind.Tmux, "work", 1000), again.last("h1"))
        assertEquals(MuxMemo(MuxKind.Herdr, "agents", 2000), again.last("h2"))
        assertEquals(MuxKind.Tmux, again.entry("h1"))
        assertNull(again.entry("h2"))

        again.renamed("h1", MuxKind.Tmux, "work", "main")
        assertEquals("main", MuxMemory(f).last("h1")!!.session)
        // 别的工具 / 别的名字的改名不影响
        again.renamed("h1", MuxKind.Herdr, "main", "x")
        again.renamed("h1", MuxKind.Tmux, "other", "x")
        assertEquals("main", again.last("h1")!!.session)

        again.ended("h1", MuxKind.Tmux, "main")
        assertNull(MuxMemory(f).last("h1"))
        again.forgetHost("h2")
        assertNull(MuxMemory(f).last("h2"))
        again.setEntry("h1", null)
        assertNull(MuxMemory(f).entry("h1"))
        dir.deleteRecursively()
    }

    @Test
    fun decodeSkipsBadLines() {
        val text = listOf(
            "# farport mux v1",
            "last\th1\ttmux\twork\t123",
            "last\th2\tzellij\tx\t1", // 未知工具
            "last\th3\ttmux\t工作\t1", // 名字不合规
            "last\th4\ttmux\twork\tnot-a-number",
            "last\t\ttmux\twork\t1",
            "entry\th1\therdr",
            "entry\th9\tscreen",
            "future\tline",
            "",
        ).joinToString("\n")
        val (last, entry) = MuxMemory.decode(text)
        assertEquals(mapOf("h1" to MuxMemo(MuxKind.Tmux, "work", 123)), last)
        assertEquals(mapOf("h1" to MuxKind.Herdr), entry)
        val (l2, e2) = MuxMemory.decode(MuxMemory.encode(last, entry))
        assertEquals(last, l2)
        assertEquals(entry, e2)
    }

    @Test
    fun resumeContinuesOrFallsBack() {
        val memo = MuxMemo(MuxKind.Tmux, "work", 1)
        val listing = MuxListing(listOf(tmux("work"), tmux("build")))
        assertEquals(MuxResume.Continue(tmux("work")), MuxDecisions.resume(memo, listing))
        // 会话没了：给 Gone + 现在还在的
        val gone = MuxDecisions.resume(memo, MuxListing(listOf(tmux("build"))))
        assertTrue(gone is MuxResume.Gone)
        assertEquals(listOf("build"), (gone as MuxResume.Gone).others.map { it.name })
        assertEquals(MuxResume.Gone(memo, emptyList()), MuxDecisions.resume(memo, MuxListing(emptyList())))
        // 没记过 / 列不出来（工具被卸了）
        assertEquals(MuxResume.Nothing, MuxDecisions.resume(null, listing))
        assertEquals(MuxResume.Nothing, MuxDecisions.resume(memo, null))
    }

    @Test
    fun entryPlanZeroOneMany() {
        assertEquals(MuxEntryPlan.AskCreate("work"), MuxDecisions.entry(emptyList(), null))
        // 已停止的 herdr 会话不算可进入的，但它的名字也不能当默认名
        val stopped = MuxSession(MuxKind.Herdr, "work", running = false)
        assertEquals(MuxEntryPlan.AskCreate("work-2"), MuxDecisions.entry(listOf(stopped), null))
        assertEquals(MuxEntryPlan.Attach(tmux("only")), MuxDecisions.entry(listOf(tmux("only")), "gone"))
        val many = MuxDecisions.entry(listOf(tmux("a", activity = 5), tmux("b", activity = 9), tmux("c", activity = 1)), "c")
        assertTrue(many is MuxEntryPlan.Choose)
        many as MuxEntryPlan.Choose
        assertEquals(listOf("c", "b", "a"), many.sessions.map { it.name })
        assertEquals("c", many.preselected)
        val noLast = MuxDecisions.entry(listOf(tmux("a", activity = 5), tmux("b", activity = 9)), "gone") as MuxEntryPlan.Choose
        assertEquals(listOf("b", "a"), noLast.sessions.map { it.name })
        assertNull(noLast.preselected)
    }

    @Test
    fun orderedPutsLastFirstAndStoppedLast() {
        val list = listOf(
            MuxSession(MuxKind.Herdr, "s", running = false),
            MuxSession(MuxKind.Herdr, "r1"),
            MuxSession(MuxKind.Herdr, "r2"),
        )
        assertEquals(listOf("r1", "r2", "s"), MuxDecisions.ordered(list, null).map { it.name })
        assertEquals(listOf("s", "r1", "r2"), MuxDecisions.ordered(list, "s").map { it.name })
    }
}
