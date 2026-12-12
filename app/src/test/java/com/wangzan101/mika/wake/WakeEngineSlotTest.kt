package com.wangzan101.mika.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 唤醒引擎槽:版本不变复用、版本变先开新再关旧、开不出来不拆旧的。
 * 这些用例守住「改唤醒词后新旧词都不响」的回归——旧写法把引擎存在局部变量里,
 * 换词时旧引擎被关掉、循环却继续拿它喂数据,关闭后的引擎恒返回 null。
 */
class WakeEngineSlotTest {
    private class Engine { var closed = false }

    @Test fun sameVersionKeepsTheSameEngine() {
        val opened = mutableListOf<Engine>()
        val slot = WakeEngineSlot({ Engine().also { opened += it } }, { it.closed = true })
        val a = slot.forVersion(0)
        val b = slot.forVersion(0)
        assertSame(a, b)
        assertEquals(1, opened.size)
    }

    @Test fun newVersionOpensNewThenClosesOld() {
        var opened = 0
        val closed = mutableListOf<Engine>()
        val slot = WakeEngineSlot({ Engine().also { opened++ } }, { closed += it; it.closed = true })
        val first = slot.forVersion(0)!!
        val second = slot.forVersion(1)!!
        assertNotSame(first, second)
        assertSame(second, slot.current)
        assertTrue("旧引擎必须在新引擎开出来之后才关", first.closed)
        assertEquals(1, closed.size)
        assertEquals(2, opened)
        assertTrue(!second.closed)
    }

    /** 回归核心:改唤醒词(版本 +1)之后继续喂,拿到的必须是新引擎,不能还是已关闭的旧引擎。 */
    @Test fun feedingAfterKeywordChangeUsesTheNewEngine() {
        var opened = 0
        val slot = WakeEngineSlot({ Engine().also { opened++ } }, { it.closed = true })
        var version = 0
        val fed = mutableListOf<Engine>()
        repeat(2) { fed += slot.forVersion(version)!! }
        version = 1
        repeat(2) { fed += slot.forVersion(version)!! }
        assertEquals("改词前后应各是同一台引擎", 2, fed.distinct().size)
        assertTrue("改词前的引擎应已关闭", fed[0].closed && fed[1].closed)
        assertSame(fed[2], fed[3])
        assertTrue("改词后喂的必须是新引擎", !fed[2].closed)
    }

    @Test fun failedOpenLeavesTheOldEngineUntouchedAndRetries() {
        var fail = false
        val slot = WakeEngineSlot({ if (fail) null else Engine() }, { it.closed = true })
        val first = slot.forVersion(0)!!
        fail = true
        assertNull(slot.forVersion(1))
        assertSame("开不出来时不能把还在用的旧引擎拆掉", first, slot.current)
        assertTrue(!first.closed)
        fail = false
        val second = slot.forVersion(1)!!
        assertNotSame(first, second)
        assertTrue("重试成功后旧引擎才关", first.closed)
        assertSame(second, slot.current)
    }

    @Test fun closeCurrentReleasesTheEngine() {
        val slot = WakeEngineSlot({ Engine() }, { it.closed = true })
        val e = slot.forVersion(0)!!
        slot.closeCurrent()
        assertNull(slot.current)
        assertTrue(e.closed)
    }
}
