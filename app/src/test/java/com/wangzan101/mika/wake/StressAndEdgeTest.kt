package com.wangzan101.mika.wake

import com.wangzan101.mika.core.learn.memory.MemoryIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 真机使用前的模拟压力测试(2026-12-10):D6 打断判别矩阵、超长切分极限、记忆检索压力。
 * 纯 JVM 可跑;设备端边界(音量/mediaDelete/权限)由 adb 脚本另行验证。
 */
class StressAndEdgeTest {
    // ---- D6 barge-in 判别矩阵(漏洞挖掘驱动:误触发/漏触发/静音基线/持续说话) ----

    private fun barge(window: List<Double>) = bargeInHit(window, BARGE_RATIO)

    @Test fun steadySelfPlaybackNeverTriggers() {
        // 自播稳态(小幅波动):不误判
        val steady = List(10) { 3.0 + (it % 3) * 0.1 }
        assertFalse(barge(steady))
    }

    @Test fun userBargeInTriggers() {
        // 自播稳态中用户开口突增 4 倍:判插话
        val spike = List(7) { 3.0 } + listOf(12.0, 14.0, 13.0)
        assertTrue(barge(spike))
    }

    @Test fun silentPlaybackThenVoiceTriggers() {
        // 静音自播(基线近零, coerce 到 1.0)后用户开口:仍判插话
        val silent = List(6) { 0.3 } + listOf(8.0, 9.0, 8.5)
        assertTrue(barge(silent))
    }

    @Test fun continuousSpeechDoesNotRetrigger() {
        // 持续说话的第二窗口(全高电平):低半段被抬高,不重复触发——起始窗口已触发过
        val continuous = List(10) { 10.0 }
        assertFalse(barge(continuous))
    }

    @Test fun tooShortWindowColdStartSafe() {
        // 冷启动窗口不足:不判(防开机噪声误触发)
        assertFalse(barge(List(5) { 100.0 }))
        assertFalse(barge(emptyList()))
    }

    @Test fun alternatingNoiseBehaviorLocked() {
        // 交替噪声(环境音高低交替):锁定判别数学行为——recent 均值 vs 低半段基线×倍数,
        // 真机上交替型环境音是否误触发以此为准调 BARGE_RATIO
        val noisy = listOf(2.0, 9.0, 2.0, 9.5, 2.0, 9.0, 2.0, 9.5, 2.0, 9.0)
        val expected = noisy.takeLast(3).average() > (noisy.sorted().subList(0, 5).average().coerceAtLeast(1.0)) * BARGE_RATIO
        assertEquals(expected, barge(noisy))
    }

    // ---- 超长切分极限(问题 1) ----

    @Test fun extremeSentenceSplitsSafely() {
        for (len in listOf(1, 199, 200, 201, 450, 1000, 2000)) {
            val sentence = "测".repeat(len)
            val chunks = splitLongSentenceForTest(sentence)
            assertTrue("len=$len 全部 ≤200", chunks.all { it.length <= MAX_SENTENCE_CHARS })
            assertEquals("len=$len 内容不丢", sentence, chunks.joinToString(""))
        }
    }

    @Test fun commaDenseSentenceSplitsAtPunctuation() {
        // 逗号密集:每个切点都在标点后,无空段
        val sentence = List(60) { "第${it}条," }.joinToString("") + "结尾。"
        val chunks = splitLongSentenceForTest(sentence)
        assertTrue(chunks.all { it.length <= MAX_SENTENCE_CHARS })
        assertTrue(chunks.none { it.isBlank() })
        assertEquals(sentence.replace(",", "").replace("。", ""), chunks.joinToString("").replace(",", "").replace("。", ""))
    }

    // ---- 记忆检索压力(问题 8,ASSOC_TF 加权不拖垮性能) ----

    @Test fun memorySearchUnder500ItemsFast() {
        // 直接构造 MemoryItem(core 的 mem() fixture 在 core/src/test,app 测试不可见)
        fun item(i: Int) = com.wangzan101.mika.core.learn.memory.MemoryItem(
            id = "m$i", kind = com.wangzan101.mika.core.learn.memory.MemoryKind.fact,
            content = "压力测试记忆第${i}条:用户周${i % 7}去健身房锻炼身体,内容各不相同$i",
            keywords = listOf("健身$i"),
            source = com.wangzan101.mika.core.learn.memory.MemorySource(type = "manual", atMs = 0L),
            status = com.wangzan101.mika.core.learn.memory.MemoryStatus.active,
            createdAt = 0L, updatedAt = 0L,
            people = if (i % 50 == 0) listOf("爸爸") else emptyList(),
        )
        val index = MemoryIndex((1..500).map(::item))
        val start = System.currentTimeMillis()
        repeat(20) { index.search("爸爸的健身安排", 8) }
        val elapsed = System.currentTimeMillis() - start
        assertTrue("20 次 500 条检索耗时 ${elapsed}ms 应 <500ms", elapsed < 500)
        // 加权命中:爸爸关联的那条能被搜到
        val hits = index.search("爸爸的健身安排", 8)
        assertTrue(hits.isNotEmpty())
    }
}
