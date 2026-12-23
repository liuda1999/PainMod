package com.wangzan101.mika.core.navgraph

/**
 * 解码出灰度小图,给感知哈希用;实现方按自己的图像库解码(Android 用 BitmapFactory,测试用合成图)。
 * 解不出(图坏了、非图片)为 null。
 */
fun interface GrayDecoder {
    fun gray(bytes: ByteArray): GrayImage?
}

/** 0–255 的灰度矩阵。 */
class GrayImage(val w: Int, val h: Int, val pixels: IntArray) {
    init {
        require(w > 0 && h > 0 && pixels.size == w * h) { "gray image $w x $h needs ${w * h} pixels" }
    }

    operator fun get(x: Int, y: Int) = pixels[y * w + x]
}

/** 感知哈希 dHash:缩到 9×8,横向相邻 64 对比较,左比右亮记 1。画面微动、压缩噪声不动它。 */
object DHash {
    const val W = 9
    const val H = 8
    /** 距离不超过它视为同一画面(64 位里 10 位不同仍算像)。 */
    const val MAX_DISTANCE = 10

    fun hash(img: GrayImage): Long {
        var v = 0L
        for (y in 0 until H) for (x in 0 until W - 1) {
            if (sample(img, x, y) > sample(img, x + 1, y)) v = v or (1L shl (y * (W - 1) + x))
        }
        return v
    }

    /** 9×8 的采样点在原图里的最近邻。 */
    private fun sample(img: GrayImage, x: Int, y: Int): Int =
        img[(x * (img.w - 1)) / (W - 1), (y * (img.h - 1)) / (H - 1)]

    fun distance(a: Long, b: Long): Int = (a xor b).countOneBits()

    /** 同一画面:语义键一致且感知距离不超过 [MAX_DISTANCE](语义一致时才比哈希,双重校验)。 */
    fun samePage(a: PageNode, b: PageNode): Boolean {
        if (a.semanticKey != null && b.semanticKey != null && a.semanticKey != b.semanticKey) return false
        val (ha, hb) = a.dhash to b.dhash
        return ha != null && hb != null && distance(ha, hb) <= MAX_DISTANCE
    }

    /** 语义键:标题与稳定特征归一化后拼起来(大小写、空白、标点不敏感)。 */
    fun semanticKey(title: String, stableFeatures: List<String>): String =
        (listOf(title) + stableFeatures).map(::normalize).filter { it.isNotEmpty() }.joinToString("\u0001")

    /** 归一化:去首尾空白、压空白、去中英文标点(全角半角)、转小写。 */
    fun normalize(s: String): String = s.trim().lowercase()
        .replace(Regex("\\s+"), " ")
        .replace(Regex("[\\p{Punct}，？！；：“”‘’（）《》【】、。·…—!?;:'\"「」『』()\\[\\]{}<>]"), "")
}
