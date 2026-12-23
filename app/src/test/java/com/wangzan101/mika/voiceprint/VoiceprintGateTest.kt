package com.wangzan101.mika.voiceprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 语音段检测器(纯逻辑)的口径:能量门限、静音收段、最短/最长段、暂停与开关关闭时清段。
 * chunk 大小按 WakeService 的 PcmRecorder 块(50ms = 800 样本)。
 */
class VoiceprintGateTest {
    private val chunkMs = 50L
    private val chunk = ShortArray(800) { 0 } // 静音块

    /** 说话块:峰值几千,与 WakeService 心跳同一口径。 */
    private fun speech(ms: Int): ShortArray = ShortArray(ms * 16) { 5_000 }

    private fun silence(ms: Int): ShortArray = ShortArray(ms * 16)

    @Test fun quietChunksNeverFormASegment() {
        val gate = VoiceprintGate()
        repeat(100) { assertNull(gate.feed(chunk, chunkMs)) }
    }

    @Test fun shortSpeechBelowMinSegmentIsDropped() {
        val gate = VoiceprintGate(minSegmentMs = 1_100)
        var seg: ShortArray? = null
        repeat(10) { seg = gate.feed(speech(50), chunkMs) } // 500ms 说话,不到 1.1s
        repeat(40) { seg = gate.feed(silence(50), chunkMs) } // 静音收段
        assertNull("太短的碎音应该被丢掉", seg)
    }

    @Test fun speechThenSilenceFormsSegment() {
        val gate = VoiceprintGate()
        var seg: ShortArray? = null
        val trace = StringBuilder()
        repeat(30) { gate.feed(speech(50), chunkMs) } // 1.5s 说话
        repeat(30) {
            val s = gate.feed(silence(50), chunkMs)
            trace.append(if (s != null) "S@${it + 1}(${s.size}) " else ".")
            if (s != null) seg = s
        }
        assertTrue("说话后静音应收段 trace=$trace", seg != null)
        assertEquals("段=语音块+进入静音段的块(30+24)", 54 * 800, seg!!.size)
    }

    @Test fun longSpeechIsTruncatedAtMaxSegment() {
        val gate = VoiceprintGate(maxSegmentMs = 3_000)
        var seg: ShortArray? = null
        repeat(80) {
            val s = gate.feed(speech(50), chunkMs)
            if (s != null && seg == null) seg = s
        }
        assertEquals("到达最长段要主动收段", true, seg != null)
    }

    @Test fun pauseDropsAccumulatedSegment() {
        val gate = VoiceprintGate()
        repeat(20) { gate.feed(speech(50), chunkMs) } // 攒了 1s 说话
        gate.paused = true
        var seg: ShortArray? = null
        repeat(40) { seg = gate.feed(silence(50), chunkMs) }
        assertNull("暂停期间不允许出段(注册页录音时不判定)", seg)
        gate.paused = false
        repeat(40) { gate.feed(speech(50), chunkMs) }
        repeat(40) {
            val s = gate.feed(silence(50), chunkMs)
            if (s != null) return // 恢复后能重新成段
        }
        throw AssertionError("恢复后应能重新成段")
    }

    @Test fun resetClearsHalfSegment() {
        val gate = VoiceprintGate()
        repeat(20) { gate.feed(speech(50), chunkMs) }
        gate.reset()
        var seg: ShortArray? = null
        repeat(40) { seg = gate.feed(silence(50), chunkMs) }
        assertNull("清过的半截段不该再交出去", seg)
    }
}
