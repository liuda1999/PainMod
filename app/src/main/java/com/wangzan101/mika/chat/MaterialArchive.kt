package com.wangzan101.mika.chat

import com.wangzan101.mika.core.materials.MaterialBrief

/** 聊天发送侧接的共享材料存档入口:长内容在发送时立即存档并给出回执信息;不归档或失败时返回 null。 */
fun interface MaterialArchiver {
    fun archive(content: String, conversationId: String?, conversationTitle: String?): MaterialArchiveResult?
}

/**
 * 默认实现:达到 [MIN_CHARS] 字的用户内容自动存进 [MaterialStore](按内容去重),
 * 新存档成功后回调 [onArchived] 写一条长期记忆(让记忆检索也能指向同一份存档);重复内容不重复记忆。
 */
class MaterialArchiveService(
    private val materials: MaterialStore,
    private val onArchived: (MaterialBrief, String, String?, Long) -> Unit = { _, _, _, _ -> },
    private val clock: () -> Long = System::currentTimeMillis,
    private val minChars: Int = MIN_CHARS,
) : MaterialArchiver {
    override fun archive(content: String, conversationId: String?, conversationTitle: String?): MaterialArchiveResult? {
        val text = content.trim()
        if (text.length < minChars) return null
        val now = clock()
        val result = runCatching { materials.archive(text, conversationId, now) }.getOrNull() ?: return null
        if (!result.deduped) runCatching { onArchived(result.material, text, conversationId, now) }
        return result
    }

    companion object {
        /** 多长算「长内容」(测试报告、长文):300 字起自动回执并存档。 */
        const val MIN_CHARS = 300
    }
}
