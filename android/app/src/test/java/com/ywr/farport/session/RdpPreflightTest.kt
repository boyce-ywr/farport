package com.ywr.farport.session

import com.ywr.farport.core.rdp.RdpLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 点 RDP 主机之后的分支：内置 so 可用时绝不走到「组件」相关的对话框。 */
class RdpPreflightTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Loader(val error: String? = null) : RdpLibrary.Loader {
        override fun loadFile(path: String) {
            throw AssertionError("这个用例没有导入组件包")
        }
        override fun loadBundled(name: String) {
            error?.let { throw UnsatisfiedLinkError(it) }
        }
        override fun version() = "3.34.2"
    }

    @Test
    fun bundledLibraryConnectsWithoutAnyComponentDialog() {
        val lib = RdpLibrary(tmp.root, "arm64-v8a", deviceAbis = listOf("arm64-v8a"), bundledAbis = { setOf("arm64-v8a") }, loader = Loader())
        // 首次加载前的 NotLoaded 不是「要用户动手」
        assertEquals(RdpPreflight.Connect, RdpPreflight.decide(lib.status, hasPassword = true))
        val st = lib.load()
        assertTrue(st is RdpLibrary.Status.Ready)
        assertEquals(RdpPreflight.Connect, RdpPreflight.decide(st, hasPassword = true))
        // 没存密码也只是问密码，不碰组件
        assertEquals(RdpPreflight.AskPassword, RdpPreflight.decide(st, hasPassword = false))
        assertEquals(RdpPreflight.AskPassword, RdpPreflight.decide(RdpLibrary.Status.NotLoaded, hasPassword = false))
    }

    @Test
    fun realLoadFailureIsReportedOnceWithReason() {
        val lib = RdpLibrary(
            tmp.root, "x86_64", deviceAbis = listOf("x86_64"), bundledAbis = { setOf("arm64-v8a") },
            loader = Loader("dlopen failed: library \"libwaypoint-rdp.so\" not found"),
        )
        val next = RdpPreflight.decide(lib.load(), hasPassword = true)
        assertTrue(next is RdpPreflight.Unavailable)
        val f = (next as RdpPreflight.Unavailable).failure
        assertEquals(RdpLibrary.Problem.AbiMismatch, f.problem)
        assertTrue(f.reason.contains("x86_64"))
        assertTrue(f.detail!!.contains("not found"))
    }
}
