package com.wangzan101.mika.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 三级输入过滤(问题 7)与超长句切分(问题 1)的单测。 */
class WakeFilterTest {
    private fun meaningless(text: String) = isMeaninglessForTest(text)
    private fun split(sentence: String) = splitLongSentenceForTest(sentence)

    @Test fun blacklistExactHits() {
        // 用户点名的过滤项(2026-12-10):嗯/啊/哦/好/滴 + 句号/空格
        assertTrue(meaningless("嗯"))
        assertTrue(meaningless("啊"))
        assertTrue(meaningless("哦"))
        assertTrue(meaningless("好"))
        assertTrue(meaningless("滴"))
        assertTrue(meaningless("句号"))
        assertTrue(meaningless("空格"))
        assertTrue(meaningless("嗯嗯"))
        assertTrue(meaningless("好嘞"))
    }

    @Test fun trailingPunctuationCleanedBeforeMatch() {
        assertTrue(meaningless("嗯。"))
        assertTrue(meaningless("好！"))
        assertTrue(meaningless("滴~"))
        assertTrue(meaningless("哦！！"))
    }

    @Test fun singleNonDigitChineseCharDropped() {
        assertTrue(meaningless("呃"))
        assertTrue(meaningless("嘿"))
    }

    @Test fun digitsAndLettersKept() {
        assertFalse(meaningless("三"))
        assertFalse(meaningless("1"))
        assertFalse(meaningless("B"))
    }

    @Test fun meaningfulSentencesKept() {
        assertFalse(meaningless("打开相册删掉最新的截图"))
        assertFalse(meaningless("现在几点"))
        assertFalse(meaningless("3"))
        assertFalse(meaningless("好的开始吧"))  // 组合句不因开头语气词被丢
    }

    @Test fun blankOrPunctuationOnly() {
        assertTrue(meaningless(""))
        assertTrue(meaningless("   "))
        assertTrue(meaningless("。。。，"))
    }

    @Test fun shortSentenceUnsplit() {
        assertEquals(listOf("一句话"), split("一句话"))
        assertEquals(listOf("带逗号,的一句话"), split("带逗号,的一句话"))
    }

    @Test fun longSentenceSplitAtCommaNearLimit() {
        // 200+ 字、中间有逗号:在不超过 200 的最近逗号处断,两段都 ≤200
        val half = "这一段比较长用来撑篇幅,".repeat(12) // 12*12=144 字
        val sentence = half + half + "结尾"
        val chunks = split(sentence)
        assertTrue("切成两段,实际 ${chunks.size}", chunks.size == 2)
        assertTrue(chunks.all { it.length <= 200 })
        assertEquals("内容不丢", sentence.replace(",", ""), chunks.joinToString("").replace(",", ""))
    }

    @Test fun longSentenceWithoutCommaHardCut() {
        val sentence = "长".repeat(450)
        val chunks = split(sentence)
        assertEquals(3, chunks.size) // 200+200+50
        assertTrue(chunks.all { it.length <= 200 })
    }

    @Test fun commaTooEarlyFallsBackToHardCut() {
        // 逗号在第 2 字处(<40 不切),没有别的标点:按 200 硬切
        val sentence = "短,长" + "长".repeat(249)
        val chunks = split(sentence)
        assertTrue(chunks.all { it.length <= 200 })
        assertTrue(chunks.size >= 2)
    }
}
