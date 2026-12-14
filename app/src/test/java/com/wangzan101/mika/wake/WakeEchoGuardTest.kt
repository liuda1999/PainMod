package com.wangzan101.mika.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播后静默窗口分级与后台收听残留的回声过滤(2026-12-14 防自录修复)。 */
class WakeEchoGuardTest {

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

    @Test
    fun systemGuardIsStrictlyLongerThanOnDeviceGuard() {
        assertFalse(postSpeakGuardMsForTest(false) <= postSpeakGuardMsForTest(true))
    }
}
