package com.wangzan101.mika.voice.ondevice

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.wangzan101.mika.voice.Wav
import java.io.File

/**
 * sherpa-onnx 关键词检测引擎(流式):喂 [com.wangzan101.mika.voice.PcmRecorder] 的块,
 * 命中 [feed] 返回唤醒词文本;端点后自动复位,可以连续唤醒。与 [SherpaOnnxBackend] 的
 * 离线识别是两套 API(KWS 是流式解码,没有整段 transcribe),所以独立成类,不走 OnDeviceBackend 接口。
 * 解码与释放互斥;喂和查在同一线程,不在协程里并发。
 */
class OnDeviceKws(
    encoder: File,
    decoder: File,
    joiner: File,
    tokens: File,
    keywords: File,
    threads: Int = 2,
) : AutoCloseable {
    private val kws: KeywordSpotter
    private var stream: OnlineStream?
    private val lock = Any()
    private var closed = false

    init {
        val config = KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = Wav.RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = encoder.path,
                    decoder = decoder.path,
                    joiner = joiner.path,
                ),
                tokens = tokens.path,
                numThreads = threads,
            ),
            keywordsFile = keywords.path,
            // 自然语速适配(2026-12-13 用户实测「必须咬文嚼字才触发」):0.18 阈值只有字正腔圆的发音
            // 能过,日常连读得分不够;放宽到 0.12,解码路径 4→8 给多行词表变体更充分的展开空间。
            // 误触回归风险:若环境噪声误唤醒增多,先回调 threshold(0.15),再查 hb/环境日志定位。
            maxActivePaths = 8,
            numTrailingBlanks = 1,
            keywordsScore = 2.5f,
            keywordsThreshold = 0.12f,
        )
        // 原生侧拿不到模型时 Kotlin 封装里 require 空指针直接抛 IllegalArgumentException
        kws = KeywordSpotter(assetManager = null, config = config)
        stream = kws.createStream()
    }

    /** 喂一块 PCM(16k 单声道 16 位);返回命中的唤醒词文本,没命中返回 null。 */
    fun feed(pcm: ShortArray): String? = synchronized(lock) {
        if (closed) return null
        val s = stream ?: return null
        val floats = FloatArray(pcm.size) { pcm[it] / 32768.0f }
        s.acceptWaveform(floats, Wav.RATE)
        while (kws.isReady(s)) kws.decode(s)
        val result = kws.getResult(s)
        val keyword = result.keyword.trim().takeIf { it.isNotEmpty() }
        // 2.0.3 没有 isEndpoint:命中后直接复位,原生侧的 trailing blanks 自行管理
        if (keyword != null) kws.reset(s)
        keyword
    }

    /** 清空当前解码状态:一轮对话结束、麦克风重新交回 KWS 前调用,避免旧音频/尾音补出一个迟到命中。 */
    fun reset() = synchronized(lock) {
        if (!closed) stream?.let { runCatching { kws.reset(it) } }
    }

    override fun close() = synchronized(lock) {
        if (!closed) {
            closed = true
            stream?.release()
            stream = null
            kws.release()
        }
    }

    companion object {
        /** 语音包清单里本引擎的 family(见 assets/voice-models/catalog.json 的 kws 条目)。 */
        const val FAMILY = "kws"

        /** 内置唤醒词文件(assets):仅作 WakeStore 词表生成失败时的兜底源,不再直接交给引擎。 */
        const val ASSET_KEYWORDS = "voice-models/wake-keywords.txt"
        private const val ROLE_ENCODER = "encoder"
        private const val ROLE_DECODER = "decoder"
        private const val ROLE_JOINER = "joiner"
        private const val ROLE_TOKENS = "tokens"

        /**
         * 从语音包体系装好的包加载(文件按 role 定位,和 [SherpaOnnxBackend] 同一套约定)。
         * 词表文件由调用方([com.wangzan101.mika.wake.WakeStore.prepareKeywordsFile])生成传入——
         * 唤醒词可自定义,不再读包目录里的 keywords.txt(旧文件会把新词表遮住)。
         * 行格式 sherpa-onnx 2.x:token 用空格分隔,boost 分数 `:3.0` 连写、显示名 `@关键词` 连写;
         * 单独一个 `:` 或 `#` 会让原生侧 stof 空串崩溃,也不能带 `\r`(token 会变 OOV)。
         */
        fun fromPack(pack: InstalledVoicePack, keywordsFile: File, threads: Int = 2): OnDeviceKws = OnDeviceKws(
            pack.file(ROLE_ENCODER), pack.file(ROLE_DECODER), pack.file(ROLE_JOINER),
            pack.file(ROLE_TOKENS), keywordsFile, threads,
        )

        /** 开发兜底:从任意目录按前缀找模型文件(encoder、decoder、joiner 前缀的 onnx,加 tokens.txt);词表文件由调用方传入。 */
        fun fromDir(dir: File, keywordsFile: File?, threads: Int = 2): OnDeviceKws? {
            if (!dir.isDirectory || keywordsFile == null) return null
            fun glob(prefix: String): File? =
                dir.listFiles { f -> f.isFile && f.name.startsWith(prefix) && f.name.endsWith(".onnx") }
                    ?.maxByOrNull { it.length() }
            val encoder = glob(ROLE_ENCODER) ?: return null
            val decoder = glob(ROLE_DECODER) ?: return null
            val joiner = glob(ROLE_JOINER) ?: return null
            val tokens = File(dir, "tokens.txt").takeIf { it.isFile } ?: return null
            return OnDeviceKws(encoder, decoder, joiner, tokens, keywordsFile, threads)
        }
    }
}
