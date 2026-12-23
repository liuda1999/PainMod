package com.wangzan101.mika.core.frontdesk

/**
 * 主会话索引里的一条任务(子会话):只有任务名、子会话标识、创建时间、状态和一行概要,任务细节留在子会话里。
 * [status] 取值见 App 侧每日索引(pending / running / done / failed / cancelled / rolled_back)。
 */
data class DeskIndexedTask(
    val taskId: String,
    val title: String,
    val status: String,
    val createdAtMs: Long,
    val summary: String = "",
)

/**
 * 每日主会话索引给前台工具用的端口:按任务名/关键词/日期/状态定位子会话、查询单件状态与结论、汇总某天报告、
 * 以及把一件任务标记为已回滚。由 App 的每日主会话运行时实现;没接时这几个工具返回 unavailable。
 */
interface DeskTaskIndex {
    /** 在当天(或指定日期,空为全部)索引里定位任务;query 按任务名/一行概要/子会话标识匹配,status 精确匹配;最多 [limit] 条。 */
    fun list(query: String?, date: String?, status: String?, limit: Int = 30): List<DeskIndexedTask>

    /** 按子会话标识找一条索引记录;没有为 null。 */
    fun task(taskId: String): DeskIndexedTask?

    /** 某天(空为今天)的汇总报告文本(状态计数 + 每件一行);那天不存在时返回 null。 */
    fun summary(date: String?): String?

    /** 把一件任务标记为已回滚(status=rolled_back,概要换成 [note]);找不到时为 null。 */
    fun markRolledBack(taskId: String, note: String): DeskIndexedTask?
}
