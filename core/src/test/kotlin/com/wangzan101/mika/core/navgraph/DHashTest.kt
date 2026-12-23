package com.wangzan101.mika.core.navgraph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DHashTest {
    /** 递增/递减灰度:递减 → 每行 8 对都是左亮右暗 → 64 位全 1;递增 → 全 0。 */
    private fun gradient(up: Boolean): GrayImage = GrayImage(9, 8, IntArray(72) { i ->
        val x = i % 9
        if (up) x * 28 else (8 - x) * 28
    })

    @Test fun hashIsStableAndOrderSensitive() {
        val a = DHash.hash(gradient(up = false))
        val jittered = GrayImage(9, 8, IntArray(72) { i ->
            val x = i % 9
            (8 - x) * 28 - (if (x == 4) 1 else 0)
        })
        assertEquals(0, DHash.distance(a, DHash.hash(jittered)))
        assertEquals(64, DHash.distance(a, DHash.hash(gradient(up = true))))
        assertNotEquals(a, DHash.hash(GrayImage(9, 8, IntArray(72) { 128 })))
    }

    @Test fun distanceCountsDifferingBits() {
        assertEquals(0, DHash.distance(0b1010L, 0b1010L))
        assertEquals(3, DHash.distance(0b1010L, 0b0100L))
    }

    @Test fun samePageNeedsBothSignals() {
        val p1 = PageNode("p1", dhash = -1L, semanticKey = "home")
        val p2 = PageNode("p2", dhash = 0L, semanticKey = "home")
        assertFalse(DHash.samePage(p1, p2))
        val p3 = PageNode("p3", dhash = -1L xor 0b111L, semanticKey = "home")
        assertTrue(DHash.samePage(p1, p3))
        val p4 = PageNode("p4", dhash = -1L, semanticKey = "list")
        assertFalse(DHash.samePage(p1, p4))
        // 没有哈希的不判同页
        assertFalse(DHash.samePage(PageNode("p5", semanticKey = "home"), PageNode("p6", semanticKey = "home")))
    }

    @Test fun semanticKeyNormalizesCasePunctuationAndSpaces() {
        assertEquals(DHash.semanticKey("Home Page", listOf("Nav Bar")), DHash.semanticKey("home page", listOf("nav bar")))
        assertEquals(DHash.semanticKey("首页，列表", emptyList()), DHash.semanticKey("首页列表", emptyList()))
        assertNotEquals(DHash.semanticKey("Home", listOf("a")), DHash.semanticKey("List", listOf("a")))
    }
}
