package com.wangzan101.mika.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 唤醒词→词表行的转换:读音映射、音素校验、变体行。tokens 用真机 kws 包 tokens.txt 的相关子集。
 */
class WakeKeywordCodecTest {
    /** 真机 tokens.txt 的子集:声母、无调韵母、带调韵母(ü 系按实际覆盖:üe 有、üan 无)。 */
    private val tokens = setOf(
        "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h", "j", "q", "x", "r", "z", "c", "s",
        "zh", "ch", "sh", "y", "w",
        "a", "ai", "an", "ang", "ao", "e", "ei", "en", "eng", "i", "ia", "ian", "iang", "iao",
        "ie", "in", "ing", "iu", "o", "ong", "ou", "u", "ua", "uai", "uan", "uang", "ue", "ui", "un", "uo",
        "à", "á", "ǎ", "ài", "ǎi", "àn", "áng", "ào", "ā",
        "ē", "é", "ě", "è", "èi", "én", "éng", "èr", "ér",
        "ì", "í", "ī", "ǐ", "ià", "iā", "iǎ", "iǎo", "iào", "iáng", "iàn", "iān", "iàng",
        "ò", "ó", "ǒ", "ō", "ōng", "óng", "ǒng", "òng", "ǒu", "òu", "āng", "áng", "ǎng", "àng",
        "ing", "īng", "íng", "ǐng", "ìng", "in", "īn", "ín", "ǐn", "ìn",
        "ú", "ǔ", "ū", "ù", "ǖ", "ǘ", "ǚ", "ǜ",
        "üè", "üě", "ūn", "ún", "ùn", "ǔn", "uān", "uǎn", "uàn", "uán", "uē", "uè", "uě", "ué",
    )

    /** 手构字典:字 → TONE3 读音(首选在前)。 */
    private val dict = mapOf(
        '爱' to listOf("ai4"),
        '丽' to listOf("li4"),
        '丝' to listOf("si1"),
        '小' to listOf("xiao3"),
        '痛' to listOf("tong4"),
        '鱼' to listOf("yu2"),
        '乐' to listOf("le4", "yue4"),
        '肿' to listOf("zhong3"),
        '琪' to listOf("qi2"),
        '亚' to listOf("ya4"),
        '娜' to listOf("na4"),
    )

    private fun build(word: String, tokenSet: Set<String> = tokens) =
        WakeKeywordCodec.build(word, dict, tokenSet)

    @Test fun aliceBuildsPrimaryAndNeutralVariant() {
        val (content, problem) = build("爱丽丝")
        assertEquals(null, problem)
        val lines = content.trim().lines()
        // 主行:每字首选读音,boost 3.0
        assertEquals("ài l ì s ī :3.0 @爱丽丝", lines[0])
        // 无调变体
        assertEquals("ai l i s i :2.6 @爱丽丝", lines[1])
        // 自然语速偏调变体:中间字「丽 lì」向三声偏移(lǐ)
        assertTrue(content.contains("ài l ǐ s ī :2.4 @爱丽丝"))
        // 两个字典读音只有一个,没有多音变体
        assertEquals(3, lines.size)
    }

    @Test fun plainInitialsKeepTheirShape() {
        val (content, problem) = build("小痛")
        assertEquals(null, problem)
        assertTrue(content.startsWith("x iǎo t òng :3.0 @小痛"))
        assertTrue(content.contains("x iao t ong :2.6 @小痛"))
    }

    /** 回归:亚(ya)这类零声母音节要给两种切法——`y à`(主)与 `ià`(备用),不能只押一种。 */
    @Test fun zeroInitialYOffersBothSpellings() {
        val (content, problem) = build("琪亚娜")
        assertEquals(null, problem)
        val lines = content.trim().lines().toSet()
        assertTrue("主写法 y 当声母", lines.contains("q í y à n à :3.0 @琪亚娜"))
        assertTrue("备用写法还原韵母", lines.contains("q í ià n à :2.8 @琪亚娜"))
    }

    @Test fun uSeriesFallsBackWhenModelLacksTheToken() {
        // 鱼 yu2:主写法 y ú,备用写法 ǘ
        val (content, problem) = build("小鱼")
        assertEquals(null, problem)
        assertTrue(content.startsWith("x iǎo y ú :3.0 @小鱼"))
        assertTrue(content.contains("x iǎo ǘ :2.8 @小鱼"))
    }

    @Test fun multiReadingCharProducesVariantLines() {
        val (content, problem) = build("乐肿")
        assertEquals(null, problem)
        val lines = content.trim().lines()
        assertEquals("l è zh ǒng :3.0 @乐肿", lines[0])
        // 无调变体 + 多音字变体:乐的次读音 yue4 → y uè
        assertTrue(lines.any { it == "l e zh ong :2.6 @乐肿" })
        assertTrue(lines.any { it == "y uè zh ǒng :2.5 @乐肿" })
    }

    @Test fun primaryFailsWhenTokensLackThePhoneme() {
        val reduced = tokens - "ì"
        val (content, problem) = build("爱丽丝", reduced)
        assertEquals("", content)
        assertEquals(KeywordProblem.UnsupportedReading, problem)
    }

    @Test fun validationRejectsBadInput() {
        assertEquals(KeywordProblem.TooShort, build("爱").second)
        assertEquals(KeywordProblem.TooLong, build("爱丽丝小痛苦苦乐").second)
        assertEquals(KeywordProblem.NotChinese, build("alice").second)
        val problem = build("爱丽瘤").second
        assertTrue(problem is KeywordProblem.UnknownChars && problem.chars == listOf('瘤'))
    }

    @Test fun validatePassesForKnownWord() {
        assertNull(WakeKeywordCodec.validate("爱丽丝", dict))
    }
}
