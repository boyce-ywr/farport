package com.ywr.farport.core.mux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MuxKindTest {
    @Test
    fun parsesVersionsLikeMacOs() {
        assertEquals(MuxVersion(3, 6), MuxKind.parseVersion("tmux 3.6"))
        assertEquals(MuxVersion(3, 3), MuxKind.parseVersion("tmux 3.3a"))
        assertEquals(MuxVersion(0, 9), MuxKind.parseVersion("herdr 0.9.5"))
        assertEquals(MuxVersion(0, 44), MuxKind.parseVersion("zellij 0.44.1\n"))
        assertEquals(MuxVersion(2, 0), MuxKind.parseVersion("tmux 2"))
        // tmux 开发版
        assertEquals(MuxVersion(3, 6), MuxKind.parseVersion("tmux next-3.6"))
        assertNull(MuxKind.parseVersion("tmux master"))
        assertNull(MuxKind.parseVersion(""))
        assertNull(MuxKind.parseVersion("Farport: tmux not found"))
    }

    @Test
    fun minimumVersions() {
        assertTrue(MuxKind.Herdr.supports(MuxVersion(0, 9)))
        assertTrue(MuxKind.Herdr.supports(MuxVersion(1, 0)))
        assertFalse(MuxKind.Herdr.supports(MuxVersion(0, 8)))
        assertTrue(MuxKind.Tmux.supports(MuxVersion(1, 8)))
        // 认不出版本：tmux 不设最低版本，照样可用；herdr 算过低
        assertEquals(MuxAvailability.Available("tmux master"), MuxProbes.availabilityOf(MuxKind.Tmux, "tmux master"))
        assertEquals(MuxAvailability.Outdated("herdr dev"), MuxProbes.availabilityOf(MuxKind.Herdr, "herdr dev"))
        assertEquals(MuxAvailability.Outdated("0.8"), MuxProbes.availabilityOf(MuxKind.Herdr, "herdr 0.8.2"))
    }

    @Test
    fun validatesSessionNamesLikeMacOs() {
        for (ok in listOf("work", "a", "Work_2", "farport-test-1", "x".repeat(64))) {
            assertNull(ok, MuxKind.Tmux.nameProblem(ok))
            assertNull(ok, MuxKind.Herdr.nameProblem(ok))
        }
        for (bad in listOf("", "x".repeat(65), "-x", ".x", "a b", "工作", "café", "a:b", "a'b", "a\nb", "a/b", "a\$b", "a;b")) {
            assertTrue("tmux 应拒绝 [$bad]", MuxKind.Tmux.nameProblem(bad) != null)
            assertTrue("herdr 应拒绝 [$bad]", MuxKind.Herdr.nameProblem(bad) != null)
        }
        // 句点：herdr 可以；tmux 会把它悄悄换成 _，所以拒绝
        assertNull(MuxKind.Herdr.nameProblem("v1.2"))
        assertTrue(MuxKind.Tmux.nameProblem("v1.2")!!.contains("不能含点"))
        try {
            MuxKind.Tmux.requireValidName("工作")
            fail()
        } catch (e: MuxException) {
            assertTrue(e.message!!.contains("1–64"))
        }
    }

    @Test
    fun suggestsDefaultNames() {
        assertEquals("work", MuxNames.suggest(emptyList()))
        assertEquals("work-2", MuxNames.suggest(listOf("work")))
        assertEquals("work-4", MuxNames.suggest(listOf("work", "work-2", "work-3")))
        assertTrue(MuxKind.Tmux.isValidName(MuxNames.suggest(listOf("work"))))
    }
}
