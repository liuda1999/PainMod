package com.wangzan101.mika.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播后静默窗口分级与后台收听残留的回声过滤(2026-12-14 防自录修复)。 */
class WakeEchoGuardTest {

    /** 2026-12-15 实测:服务偶发回更短的尾部片段时,不能用它覆盖已有完整中间结果。 */
    @Test
    fun shorterPartialFragmentDoesNotOverwriteLongerText() {
        val full = "帮我查询最近三年的黄金价格波动与趋势变化"
        assertEquals(full, preferPartialForTest(full, "趋势变化"))
        assertEquals(full, preferPartialForTest(full, "波动与趋势变化"))
        assertEquals("帮我查询最近3年", preferPartialForTest("帮我查询最近三年", "帮我查询最近3年"))
        assertEquals("查天气", preferPartialForTest("", "查天气"))
        assertEquals("查天气", preferPartialForTest("查天气", ""))
    }

    /** 2026-12-15 实测:小米系统识别把长句截成最后一个残片时,不能当完整指令送模型。 */
    @Test
    fun truncatedSystemFragmentIsRejected() {
        // 说了 3 秒以上只识别到 4 个字的尾片 → 判定不完整
        assertTrue(isTruncatedSystemFragmentForTest("趋势变化", partialFallback = true, speechMs = 3_500, systemStt = true))
        assertTrue(isTruncatedSystemFragmentForTest("用语趋势变化", partialFallback = true, speechMs = 2_000, systemStt = true))
        // 完整识别、本机识别、非 partial 兜底、说得很快的短指令都放行
        assertFalse(isTruncatedSystemFragmentForTest("帮我查询最近三年的黄金价格波动与趋势变化", true, 4_000, true))
        assertFalse(isTruncatedSystemFragmentForTest("趋势变化", true, 3_500, systemStt = false))
        assertFalse(isTruncatedSystemFragmentForTest("趋势变化", partialFallback = false, speechMs = 3_500, systemStt = true))
        assertFalse(isTruncatedSystemFragmentForTest("查天气", true, 1_000, true))
    }

    @Test
    fun guardWindowIsShortForOnDeviceParallelListening() {
        assertEquals(POST_SPEAK_GUARD_MS, postSpeakGuardMsForTest(onDeviceListening = true))
    }

    @Test
    fun guardWindowIsLongForSystemRecognizerWithoutParallelListening() {
        assertEquals(POST_SPEAK_GUARD_SYSTEM_MS, postSpeakGuardMsForTest(onDeviceListening = false))
        assertTrue(POST_SPEAK_GUARD_SYSTEM_MS >= 500)
    }

    @Test
    fun backchannelResidueThatEchoesSpokenTextIsDropped() {
        val spoken = "今天的天气是晴转多云,最高气温二十八度,请注意防晒补水,出门记得带伞"
        val residue = listOf(
            "最高气温二十八度请注意防晒",
            "天气是晴转多云最高气温",
        )
        assertEquals(emptyList<String>(), filterEchoBackchannelForTest(residue, spoken))
    }

    @Test
    fun genuineUserReplyIsKept() {
        val spoken = "今天的天气是晴转多云,最高气温二十八度,请注意防晒补水,出门记得带伞"
        val real = listOf("那明天呢", "帮我记一下明天带伞去开会")
        assertEquals(real, filterEchoBackchannelForTest(real, spoken))
    }

    @Test
    fun shortResidueWithoutEchoWindowMatchIsKept() {
        val spoken = "已经帮你看过了,那边没什么新消息"
        assertEquals(listOf("嗯"), filterEchoBackchannelForTest(listOf("嗯"), spoken))
    }

    @Test
    fun emptySpokenWindowKeepsEverything() {
        val texts = listOf("随便什么", "还没播过任何内容的话")
        assertEquals(texts, filterEchoBackchannelForTest(texts, ""))
    }

    // ---- 数字/读音转写归一(2026-12-15 实机日志:任务结果播报的回声漏判) ----

    /** 播报「2026年12月15日」,识别转写「二零二六年十二月十五日」——归一后必须判回声。 */
    @Test
    fun echoWithArabicVsChineseNumeralTranscriptionIsDropped() {
        val spoken = "好的,任务已经在2026年12月15日交付完成,请查收结果"
        val echo = "二零二六年十二月十五日交付完成请查收"
        assertTrue(isEchoOfSpeechForTest(echo, spoken))
        assertTrue(isLikelyEchoForTest(echo, spoken))
        assertEquals(emptyList<String>(), filterEchoBackchannelForTest(listOf(echo), spoken))
    }

    /** 「耗时15分钟」识别成「耗时十五分钟」——含「十」的数值读法也要归一命中。 */
    @Test
    fun echoWithShiNumeralTranscriptionIsDropped() {
        val spoken = "这次任务一共耗时15分钟,已经全部处理完毕"
        val echo = "任务一共耗时十五分钟已经全部"
        assertTrue(isEchoOfSpeechForTest(echo, spoken))
        assertTrue(isLikelyEchoForTest(echo, spoken))
    }

    /** 10 字回声(实机日志 keep partial 0->10 的场景):不满足 12 字滑窗,靠归一互含拦住。 */
    @Test
    fun shortEchoTailFromPartialRescueIsDropped() {
        val spoken = "已经把日报整理好了,发到你的邮箱里,请记得查收"
        val echo = "发到你的邮箱里请记得查收" // 12 字——再取更短的尾段
        assertTrue(isLikelyEchoForTest("你的邮箱里请记得查收", spoken))
        assertTrue(isLikelyEchoForTest(echo, spoken))
    }

    /** 转写差异重合度兜底:专名读音转写不同,但整体高度重合的仍是回声。 */
    @Test
    fun echoWithTranscriptionDriftIsCaughtByOverlap() {
        val spoken = "已经联系上溜达将军了,他说明天上午十点在老地方见面"
        val echo = "已经联系上溜达将军了他说明天上午十点在老地方见面" // 标点差异
        assertTrue(isLikelyEchoForTest(echo, spoken))
    }

    /** 真实用户应答不受影响:与播报无关的内容,以及重合度低的短应答,一律放行。 */
    @Test
    fun genuineRepliesStillPassAfterNormalization() {
        val spoken = "好的,任务已经在2026年12月15日交付完成,请查收结果"
        val real = listOf("那明天上午十点可以吗", "知道了辛苦了", "二零二六年还有什么安排")
        assertEquals(real, filterEchoBackchannelForTest(real, spoken))
    }

    /** 归一函数本身:播报数字串的读法变体覆盖逐位与数值两种转写。 */
    @Test
    fun digitNormalizationWorksBothWays() {
        val variants = digitVariantsForEchoForTest("2026年12月15日")
        assertTrue(variants.any { it.contains("二零二六") })  // 逐位读法(2026)
        assertTrue(variants.any { it.contains("十二月") })    // 数值读法(12)
        assertTrue(variants.any { it.contains("十五") })      // 数值读法(15)
    }

    @Test
    fun systemGuardIsStrictlyLongerThanOnDeviceGuard() {
        assertFalse(postSpeakGuardMsForTest(false) <= postSpeakGuardMsForTest(true))
    }

    @Test
    fun shortEchoOfShortAnnouncementIsDropped() {
        // 主收听(2026-12-14):短播报的回声在 12 字滑窗下是盲区(「现在六点」不足 12 字),
        // recent 非空的轮次经互含检查同样丢弃,防「重复回答自己内容」循环
        assertEquals(emptyList<String>(), filterEchoBackchannelForTest(listOf("现在六点"), "现在六点了"))
        assertEquals(
            emptyList<String>(),
            filterEchoBackchannelForTest(listOf("好的,办妥了"), "好的,办妥了,你不用管了"),
        )
    }

    @Test
    fun wakeWordSpokenByAssistantIsTreatedAsEcho() {
        // 播报期 KWS 命中校验(2026-12-14):模型回复念出唤醒词(如「我是痛苦模组」)时,
        // 扬声器回声命中的唤醒词与最近播报互含,不得打断播报
        assertTrue(isLikelyEchoForTest("痛苦模组", "我是痛苦模组,你的专属助手"))
        // 用户真的开口说唤醒词(播报内容里没出现过)时不误伤
        assertFalse(isLikelyEchoForTest("痛苦模组", "今天的天气是晴转多云,最高气温二十八度"))
    }
}
