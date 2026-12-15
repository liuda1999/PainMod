package com.wangzan101.mika.wake

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 唤醒语音过滤回归(2026-12-11 用户实测):「没事了。」(电平实测 350ms)这类多字有效文本
 * 被电平门限误杀后智能体失聪——rescueShortVoice 以识别文本为准放行,黑名单继续兜底。
 */
class WakeVoiceFilterTest {
    @Test
    fun meaningfulShortVoiceIsRescued() {
        assertTrue(rescueShortVoice("没事了。"))
        assertTrue(rescueShortVoice("爱丽丝没有什么事，提出吧。"))
        assertTrue(rescueShortVoice("现在没事了"))
    }

    @Test
    fun noiseAndPunctuationStillDropped() {
        assertFalse(rescueShortVoice("。"))
        assertFalse(rescueShortVoice("。。。"))
        assertFalse(rescueShortVoice("。,、 "))
        assertFalse(rescueShortVoice(""))
        assertFalse(rescueShortVoice("啊"))
    }

    /** 2026-12-15 实测:连续语气词/咳嗽/拟声整句按噪声丢弃,不能漏进模型或触发结束。 */
    @Test
    fun fillersAndCoughsAreNoise() {
        listOf("嗯", "嗯嗯", "嗯嗯嗯", "啊", "啊啊", "哦", "咳", "咳咳", "咳咳咳", "hmm", "ah", "uh", "um").forEach { text ->
            assertTrue("应判为噪声: $text", isMeaninglessForTest(text))
        }
        assertFalse(isMeaninglessForTest("查天气"))
        assertFalse(isMeaninglessForTest("同意"))
    }

    @Test
    fun rescuedTextPassesMeaningFilter() {
        // 救援放行的文本仍要过语气词黑名单:确认有效收尾语不被黑名单拦截
        assertFalse(isMeaninglessForTest("没事了。"))
        assertFalse(isMeaninglessForTest("现在没事了"))
    }
}
