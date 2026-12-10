package com.wangzan101.mika.frontdesk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** DeskSpeechPipe(语音交付管道,问题 11/D5)单测:上限截断/空文本/无 speaker 安全。 */
class DeskSpeechPipeTest {
    @Test fun noSpeakerIsSafe() {
        DeskSpeechPipe.speaker = null
        var heard: String? = null
        DeskSpeechPipe.say("不会被任何人收到")  // 不抛异常即可
        assertNull(heard)
    }

    @Test fun shortTextPassesThrough() {
        var heard: String? = null
        DeskSpeechPipe.speaker = { heard = it }
        DeskSpeechPipe.say("任务完成了")
        assertEquals("任务完成了", heard)
        DeskSpeechPipe.speaker = null
    }

    @Test fun blankTextSkipped() {
        var heard: String? = null
        DeskSpeechPipe.speaker = { heard = it }
        DeskSpeechPipe.say("   ")
        DeskSpeechPipe.say("")
        assertNull(heard)
        DeskSpeechPipe.speaker = null
    }

    @Test fun longTextTruncatedAt2000WithHint() {
        var heard: String? = null
        DeskSpeechPipe.speaker = { heard = it }
        val long = "字".repeat(2500)
        DeskSpeechPipe.say(long)
        val h = heard!!
        org.junit.Assert.assertTrue(h.startsWith("字"))
        org.junit.Assert.assertTrue(h.contains("继续"))
        // 正文恰好 2000 字 + 提示语
        org.junit.Assert.assertTrue(h.length in 2000..2100)
        DeskSpeechPipe.speaker = null
    }

    // ---- 60s 同文本去重(验收审计 e0762ee 后补):双通道重复播报只出一次声 ----

    @Test fun duplicateWithinWindowSkipped() {
        var count = 0
        DeskSpeechPipe.speaker = { count++ }
        val unique = "去重测试唯一文本${System.nanoTime()}"
        DeskSpeechPipe.say(unique)
        DeskSpeechPipe.say(unique) // 60s 窗口内同文本:第二次不播
        DeskSpeechPipe.say("$unique 又一条不同的话") // 不同文本照常播
        assertEquals(2, count)
        DeskSpeechPipe.speaker = null
    }
}
