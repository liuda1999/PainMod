package com.wangzan101.mika.wake

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 结束指令本地确定性判定:用户说「没事了/退下/可以结束了」时必须一次命中，
 * 但仍带后续任务的复合句不能被截断。
 */
class WakeFarewellTest {
    private val names = listOf("琪亚娜", "飞轮")

    @Test
    fun commonFarewellsMatch() {
        val phrases = listOf(
            "暂时没事了，可以结束了",
            "没事了，退下吧",
            "你先退下吧",
            "好了，我这边没事了",
            "可以结束了",
            "先这样吧",
            "不用了，谢谢",
            "琪亚娜，你先退下吧",
            "退下吧飞轮",
            "再见",
        )
        phrases.forEach { text ->
            assertTrue("应判定为结束: $text", isFarewellCommandForTest(text, names))
        }
    }

    @Test
    fun compoundRequestsAreNotFarewells() {
        val phrases = listOf(
            "没事了也别闲着，帮我查下明天天气",
            "不用了，帮我换一首歌",
            "先别退下，我还有一件事",
            "等一下，先别结束",
            "没事了，你帮我给小明发条消息",
            "第二次说没事了，退下",
            "暂时没事了，不过明天八点提醒我",
            "琪亚娜现在怎么样",
            "",
            "。。。",
        )
        phrases.forEach { text ->
            assertFalse("不应判定为结束: $text", isFarewellCommandForTest(text, names))
        }
    }

    /** 2026-12-15 实测:单说「这样吧」/语气词/咳嗽不能算结束指令。 */
    @Test
    fun noiseAndWeakPhrasesAreNotFarewells() {
        listOf("这样", "这样吧", "嗯", "嗯嗯", "啊", "咳咳", "咳").forEach { text ->
            assertFalse("不应判定为结束: $text", isFarewellCommandForTest(text, names))
        }
    }

    @Test
    fun farewellDoesNotSpeakTheWakeWord() {
        assertFalse(SLEEP_FAREWELL.contains("琪亚娜"))
        assertFalse(SLEEP_FAREWELL.contains("飞轮"))
        assertFalse(SLEEP_FAREWELL.contains("爱丽丝"))
    }

    /** 短文本回声判定:补 12 字滑窗的盲区,防止短播报回声触发插话打断形成死循环。 */
    @Test
    fun shortEchoIsDetected() {
        val recent = "好的,我先退下了,有事再叫我。"
        assertTrue(isLikelyEchoForTest("好的", recent))
        assertTrue(isLikelyEchoForTest("有事再叫我", recent))
        assertTrue(isLikelyEchoForTest("好的，我先退下了", recent))
        // 用户自己的独立发言不该被误判
        assertFalse(isLikelyEchoForTest("现在几点了", recent))
        assertFalse(isLikelyEchoForTest("今年是哪一年", recent))
        // 太短的文本不判定
        assertFalse(isLikelyEchoForTest("好", recent))
        assertFalse(isLikelyEchoForTest("", recent))
        assertFalse(isLikelyEchoForTest("今年是哪一年", "现在下午六点零分星期日"))
    }
}
