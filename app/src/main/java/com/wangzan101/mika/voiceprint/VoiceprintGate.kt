package com.wangzan101.mika.voiceprint

/**
 * 语音段检测器(纯逻辑,可单测):把 WakeService 监听循环里源源不断的 PCM 块切成「一段话」,
 * 攒够最短时长就交给声纹验证。
 *
 * 判定用块峰值(PcmRecorder 的 16k PCM16,静音≈个位数,正常说话几千到几万,与 WakeService 心跳同一口径):
 * 能量高于 [speechPeak] 视为说话;连续静音超过 [tailSilenceMs] 收段。
 * 纯音乐/视频人声也会成段——是否机主交给声纹模型判定,这里只负责切出「有人在说话」。
 *
 * 与唤醒词引擎并跑:同一个 chunk 同时喂两边,互不影响。
 */
class VoiceprintGate(
    private val speechPeak: Int = DEFAULT_SPEAK_PEAK,
    private val tailSilenceMs: Long = DEFAULT_TAIL_SILENCE_MS,
    private val minSegmentMs: Long = DEFAULT_MIN_SEGMENT_MS,
    private val maxSegmentMs: Long = DEFAULT_MAX_SEGMENT_MS,
) {
    private var segment: MutableList<ShortArray> = mutableListOf()
    private var segmentSamples = 0
    private var speechSeen = false
    private var lastVoiceAtMs = 0L
    private var clock = 0L

    /** 已暂停(注册页正在录模板):吃掉音频但不判定,避免把注册语音当验证。 */
    @Volatile
    var paused: Boolean = false

    /**
     * 喂一个 PCM 块;段结束时返回完整段(拼接后的 ShortArray),否则 null。
     * [chunkMs] 是这块对应的时长(毫秒),由调用方按 chunk 大小算。
     */
    fun feed(chunk: ShortArray, chunkMs: Long): ShortArray? {
        clock += chunkMs
        if (paused) {
            reset()
            return null
        }
        val peak = if (chunk.isEmpty()) 0 else chunk.maxOf { kotlin.math.abs(it.toInt()) }
        val voiced = peak >= speechPeak
        if (voiced) {
            speechSeen = true
            lastVoiceAtMs = clock
        }
        if (voiced || segment.isEmpty()) {
            // 说话中,或还没开口(静音的前导也攒一点,交给预缓冲口径——这里只攒开口后的)
            if (segment.isEmpty() && !voiced) return null
            segment.add(chunk)
            segmentSamples += chunk.size
        } else if (segment.isNotEmpty()) {
            // 段尾静音也收进去(说话的自然收尾),超时长直接截断收段
            segment.add(chunk)
            segmentSamples += chunk.size
        }
        val elapsedMs = segmentSamples * 1000L / SAMPLE_RATE
        val tailSilent = speechSeen && clock - lastVoiceAtMs >= tailSilenceMs
        if (segmentSamples > 0 && (tailSilent || elapsedMs >= maxSegmentMs)) return end()
        return null
    }

    /** 段收尾:够最短时长才交出去,太短(门限抖动的碎音)直接丢。 */
    private fun end(): ShortArray? {
        val joined = segment.flatMap { it.asIterable() }.toShortArray()
        val elapsedMs = segmentSamples * 1000L / SAMPLE_RATE
        val voiced = speechSeen
        reset()
        return joined.takeIf { voiced && elapsedMs >= minSegmentMs }
    }

    /** 丢弃累积中的半截段(开关关闭、暂停恢复时用),下次从头攒。 */
    fun reset() {
        segment = mutableListOf()
        segmentSamples = 0
        speechSeen = false
        lastVoiceAtMs = 0L
        clock = 0L
    }

    companion object {
        const val SAMPLE_RATE = VoiceprintManager.SAMPLE_RATE

        /** 块峰值超过它算「在说话」;与 WakeService 心跳口径一致(静音个位数、说话几千)。 */
        const val DEFAULT_SPEAK_PEAK = 2_000

        /** 段尾静音多久收段。 */
        const val DEFAULT_TAIL_SILENCE_MS = 1_200L

        /** 最短成段时长(声纹模型要求 >=1 秒)。 */
        const val DEFAULT_MIN_SEGMENT_MS = 1_100L

        /** 最长成段时长(长句截断单独验证,避免内存无界)。 */
        const val DEFAULT_MAX_SEGMENT_MS = 15_000L
    }
}
