package com.wangzan101.mika.voiceprint

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingManager
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 机主声纹确认(1:1 verification,只判断「是不是机主」)。改编自声纹识别交付包(MIT 风格说明文件),
 * 引擎为项目自带的 sherpa-onnx AAR(app/libs,classes.jar 内置 Speaker API),模型为 3D-Speaker CAM++(Apache-2.0)。
 *
 * 设计要点:
 * - 放在 app 模块(依赖 Android Context / sherpa-onnx JNI);core 是纯 Kotlin,验证结果不放那边。
 * - 不用官方 SpeakerRecognition 单例:它把模型名写死成 eres2net,这里自己 new extractor 指定 CAM++ 模型。
 * - 输入是 16kHz / mono / PCM16 归一化到 [-1,1] 的 FloatArray;采集链路把数据喂进来,不重复采集。
 * - 模型文件必须在 assets 根目录(sherpa-onnx 从 assets 加载的硬约束),名字见 [MODEL_NAME]。
 */
class VoiceprintManager private constructor(
    private val extractor: SpeakerEmbeddingExtractor,
    private val prefs: SharedPreferences,
) {
    private val manager = SpeakerEmbeddingManager(extractor.dim())

    /** 机主的注册声纹(多条);manager.verify 只返回 Boolean,分数自己算余弦拿。 */
    private var ownerEmbeddings: MutableList<FloatArray> = mutableListOf()

    /** 阈值:默认 0.5,务必按自有数据校准(见交付包校准章节)。 */
    var threshold: Float = DEFAULT_THRESHOLD

    /** 模型是否加载成功(assets 缺文件、引擎起不来时为 false,verify 一律 NotEnrolled)。 */
    val ready: Boolean get() = initialized

    private var initialized: Boolean = true

    init {
        initialized = runCatching { loadOwnerEmbeddings() }.isSuccess
        if (initialized && ownerEmbeddings.isNotEmpty()) {
            manager.add(OWNER_NAME, ownerEmbeddings.toTypedArray())
        }
    }

    /** 是否已经注册过机主声纹。 */
    fun isEnrolled(): Boolean = ownerEmbeddings.isNotEmpty()

    /** 注册机主:传入多段语音(每段 >=1 秒,建议 3~5 段,内容不同)。覆盖旧模板。 */
    suspend fun enroll(samples: List<FloatArray>): Boolean = withContext(Dispatchers.IO) {
        if (!initialized) return@withContext false
        val embeddings = samples.mapNotNull { sample -> computeEmbedding(sample) }
        if (embeddings.isEmpty()) return@withContext false

        // 先清空旧的,再写入
        manager.remove(OWNER_NAME)
        val ok = manager.add(OWNER_NAME, embeddings.toTypedArray())
        if (ok) {
            ownerEmbeddings = embeddings.toMutableList()
            saveOwnerEmbeddings()
        }
        ok
    }

    /** 注销机主(换手机 / 重录时)。 */
    suspend fun clear(): Unit = withContext(Dispatchers.IO) {
        manager.remove(OWNER_NAME)
        ownerEmbeddings.clear()
        prefs.edit().remove(KEY_EMBEDDINGS).apply()
    }

    /**
     * 验证:传入一段语音,判断是不是机主。返回 [VerifyResult],带相似度分数,方便打日志调阈值。
     */
    suspend fun verify(sample: FloatArray): VerifyResult = withContext(Dispatchers.IO) {
        if (!initialized || ownerEmbeddings.isEmpty()) return@withContext VerifyResult.NotEnrolled

        val embedding = computeEmbedding(sample)
            ?: return@withContext VerifyResult.TooShort
        val score = ownerEmbeddings.maxOf { cosine(it, embedding) }

        // 用官方 manager 做最终判定(与官方示例行为一致)
        val passed = manager.verify(OWNER_NAME, embedding, threshold)
        Log.d(TAG, "verify score=$score passed=$passed")
        if (passed) VerifyResult.Owner(score) else VerifyResult.Other(score)
    }

    /** 从一段 PCM16 采样提取声纹向量;样本太短返回 null。 */
    private fun computeEmbedding(sample: FloatArray): FloatArray? {
        val stream = extractor.createStream()
        stream.acceptWaveform(samples = sample, sampleRate = SAMPLE_RATE)
        stream.inputFinished()
        return if (extractor.isReady(stream)) extractor.compute(stream) else null
    }

    private fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        var na = 0f
        var nb = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        return if (na == 0f || nb == 0f) 0f else dot / (kotlin.math.sqrt(na) * kotlin.math.sqrt(nb))
    }

    // ---------- 持久化:FloatArray 列表 Base64 存 SharedPreferences ----------

    private fun saveOwnerEmbeddings() {
        val joined = ownerEmbeddings.joinToString(SEPARATOR) { encode(it) }
        prefs.edit().putString(KEY_EMBEDDINGS, joined).apply()
    }

    private fun loadOwnerEmbeddings() {
        val raw = prefs.getString(KEY_EMBEDDINGS, null) ?: return
        ownerEmbeddings = raw.split(SEPARATOR)
            .filter { it.isNotBlank() }
            .mapNotNull { decode(it) }
            .toMutableList()
    }

    private fun encode(arr: FloatArray): String {
        val buf = ByteBuffer.allocate(arr.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        arr.forEach { buf.putFloat(it) }
        return Base64.encodeToString(buf.array(), Base64.NO_WRAP)
    }

    private fun decode(str: String): FloatArray? = try {
        val bytes = Base64.decode(str, Base64.NO_WRAP)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        FloatArray(bytes.size / 4) { buf.getFloat() }
    } catch (e: Exception) {
        null
    }

    companion object {
        private const val TAG = "Voiceprint"

        const val SAMPLE_RATE = 16000
        const val OWNER_NAME = "owner"
        const val DEFAULT_THRESHOLD = 0.5f
        private const val KEY_EMBEDDINGS = "voiceprint_owner_embeddings"
        private const val SEPARATOR = "|"

        /** 模型文件名:必须与 app/src/main/assets/ 根目录里的文件名完全一致。 */
        const val MODEL_NAME = "3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx"

        @Volatile
        private var instance: VoiceprintManager? = null

        /** 模型文件放 app/src/main/assets/ 根目录(不能放子目录);单例常驻,首次调用加载模型(约百毫秒级,常驻服务启动时即预热)。 */
        fun getInstance(context: Context): VoiceprintManager = instance ?: synchronized(this) {
            instance ?: run {
                val extractor = SpeakerEmbeddingExtractor(
                    assetManager = context.assets,
                    config = SpeakerEmbeddingExtractorConfig(
                        model = MODEL_NAME,
                        numThreads = 2,
                        debug = false,
                        provider = "cpu",
                    ),
                )
                val prefs = context.getSharedPreferences("voiceprint", Context.MODE_PRIVATE)
                VoiceprintManager(extractor, prefs).also {
                    // 用户校准过的阈值随单例创建一起装载:进程重启后不回落默认值
                    it.threshold = VoiceprintPrefs.threshold(context) ?: DEFAULT_THRESHOLD
                    instance = it
                }
            }
        }
    }
}

/** 验证结果:带相似度分数便于校准阈值。 */
sealed class VerifyResult {
    /** 是机主。 */
    data class Owner(val score: Float) : VerifyResult()

    /** 不是机主。 */
    data class Other(val score: Float) : VerifyResult()

    /** 还没注册(或模型不可用)。 */
    data object NotEnrolled : VerifyResult()

    /** 语音太短,无法提取声纹。 */
    data object TooShort : VerifyResult()
}

/** PCM16 转模型输入(16kHz / mono / 归一化到 [-1,1]);采集链路与注册页共用这一份。 */
internal fun ShortArray.toFloatArray(): FloatArray = FloatArray(size) { this[it] / 32768.0f }
