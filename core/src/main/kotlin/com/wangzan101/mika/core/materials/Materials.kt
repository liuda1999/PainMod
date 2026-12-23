package com.wangzan101.mika.core.materials

/** 一份共享材料的摘要(不带宽正文)。 */
data class MaterialBrief(
    val id: String,
    val title: String,
    val summary: String,
    val tags: List<String> = emptyList(),
    val createdAtMs: Long = 0,
    val chars: Int = 0,
    val sourceConversationId: String? = null,
)

/** 按偏移读到的一段正文;[nextOffset] 非空表示后面还有,下一次从它接着读。 */
data class MaterialRead(
    val brief: MaterialBrief,
    val offset: Int,
    val totalChars: Int,
    val text: String,
    val nextOffset: Int? = null,
)

/** 存档结果:[deduped] 为真表示同一份内容之前已经存过,返回的是原来那一条。 */
data class MaterialSaveOutcome(val material: MaterialBrief, val deduped: Boolean = false)

/**
 * 共享材料库:用户发来的报告、长文等重要材料按内容存成文件,可检索、可读原文,
 * 任何对话(以及前台)都能引用同一份存档,不再依赖用户反复粘贴。
 * 内容相同(去首尾空白后按 SHA-256 比较)只存一份。
 */
interface MaterialLibrary {
    /** 检索:query 为空时列出最近的;[sinceMs]/[untilMs] 限定时间窗(毫秒,含端点);最多 [limit] 条。 */
    fun search(query: String? = null, sinceMs: Long? = null, untilMs: Long? = null, limit: Int = 20): List<MaterialBrief>

    /** 按编号读正文的一段;[offset] 从 0 起,最多给 [maxChars] 字;找不到为 null。 */
    fun read(id: String, offset: Int = 0, maxChars: Int = 4000): MaterialRead?

    /** 存一份材料(内容相同的不重复存);[title] 为空时取正文首行作标题。 */
    fun save(content: String, title: String? = null, sourceConversationId: String? = null): MaterialSaveOutcome
}
