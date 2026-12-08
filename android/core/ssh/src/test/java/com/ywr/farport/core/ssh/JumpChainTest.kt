package com.ywr.farport.core.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 跳板链的纯逻辑：拼接顺序、成环、最多 3 台的边界、被删的跳板、配置界面的候选。 */
class JumpChainTest {
    private fun graph(vararg edges: Pair<String, String?>): Map<String, String?> = edges.toMap()

    private fun resolve(g: Map<String, String?>, id: String) = JumpChain.resolve(id, { g[it] }, { it in g })

    private fun expect(kind: JumpChainException.Kind, block: () -> Unit): JumpChainException {
        try {
            block()
        } catch (e: JumpChainException) {
            assertEquals(kind, e.kind)
            return e
        }
        fail("应当抛 $kind")
        throw AssertionError()
    }

    @Test fun directHostHasNoJumps() {
        assertEquals(emptyList<String>(), resolve(graph("t" to null), "t"))
    }

    @Test fun chainIsOrderedFromThisDevice() {
        // t 经 b，b 经 a：本机 → a → b → t
        val g = graph("a" to null, "b" to "a", "t" to "b")
        assertEquals(listOf("a", "b"), resolve(g, "t"))
        assertEquals(listOf("a"), resolve(g, "b"))
    }

    @Test fun threeJumpsIsTheLimitFourIsRejected() {
        val ok = graph("a" to null, "b" to "a", "c" to "b", "t" to "c")
        assertEquals(listOf("a", "b", "c"), resolve(ok, "t"))
        assertEquals(3, JumpChain.MAX_JUMPS)

        val tooLong = graph("a" to null, "b" to "a", "c" to "b", "d" to "c", "t" to "d")
        val e = expect(JumpChainException.Kind.TooLong) { resolve(tooLong, "t") }
        assertTrue(e.message, e.message!!.contains("3"))
        assertEquals("t", e.hostId)
    }

    @Test fun cyclesAreDetected() {
        // 自引用
        expect(JumpChainException.Kind.Cycle) { resolve(graph("t" to "t"), "t") }
        // 两台互指
        expect(JumpChainException.Kind.Cycle) { resolve(graph("a" to "b", "b" to "a"), "a") }
        // 目标本身不在环里，但它的跳板链绕成了环：t → a → b → a
        val e = expect(JumpChainException.Kind.Cycle) {
            JumpChain.resolve("t", { graph("t" to "a", "a" to "b", "b" to "a")[it] }, nameOf = { it.uppercase() })
        }
        assertTrue(e.message, e.message!!.contains("A"))
    }

    @Test fun deletedJumpHostIsReported() {
        val e = expect(JumpChainException.Kind.Missing) {
            JumpChain.resolve("t", { graph("t" to "b", "b" to "gone")[it] }, { it != "gone" }, { "主机$it" })
        }
        // 说的是「谁的跳板没了」
        assertTrue(e.message, e.message!!.contains("主机b"))
    }

    @Test fun candidatesExcludeSelfCyclesAndTooDeepChains() {
        // a 直连；b 经 a；c 经 b；d 经 c（d 已经 3 跳）；x 经 t
        val g = mapOf("a" to null, "b" to "a", "c" to "b", "d" to "c", "t" to null, "x" to "t")
        val ids = g.keys.toList()
        val jumpOf: (String) -> String? = { g[it] }

        // 新建主机：谁都还不经由它，只要候选自己的链 + 1 ≤ 3：a(1) b(2) c(3) 可以，d(4) 不行；x 经 t 也可以（2）
        assertEquals(listOf("a", "b", "c", "t", "x"), JumpChain.candidates(null, ids, jumpOf))

        // 编辑 t：x 经由 t，所以 t 的链最多 2 台（再加 x 那一层 = 3）；不能选自己，也不能选 x（会成环）
        assertEquals(listOf("a", "b"), JumpChain.candidates("t", ids, jumpOf))

        // 编辑 a：b/c/d 都经由 a（往下 3 层），a 再接任何跳板都会让 d 超过 3 台
        assertEquals(emptyList<String>(), JumpChain.candidates("a", ids, jumpOf))
    }

    @Test fun brokenChainsAreNotOffered() {
        val g = mapOf("a" to "b", "b" to "a", "ok" to null)
        assertEquals(listOf("ok"), JumpChain.candidates(null, g.keys.toList()) { g[it] })
    }
}
