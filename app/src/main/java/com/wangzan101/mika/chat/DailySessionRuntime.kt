package com.wangzan101.mika.chat

import com.wangzan101.mika.core.agent.DeskTurn
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.frontdesk.DeskIndexedTask
import com.wangzan101.mika.core.frontdesk.DeskTaskIndex
import java.time.Instant
import java.time.ZoneId

/**
 * 每日主会话 + 子会话隔离的运行时:
 * - 每天自动确保一个主会话(当天总入口,写入日期和空任务清单;对话列表里标「主对话」);
 * - 子会话(任务)派出去时在当天主会话索引里留一条(任务名、子会话标识、创建时间、状态),收尾时只写回一行概要和状态;
 * - 主会话每轮背景里能看到当天任务索引(只有一行概要+状态,细节留在各子会话里);
 * - 给前台工具提供按任务名/时间/关键词检索索引、状态查询、当天汇总、回滚标记([DeskTaskIndex])。
 *
 * 子会话之间的上下文互不共享:索引里不存任务细节,只有一行概要与状态写回主会话索引。
 */
class DailySessionRuntime(
    private val conversations: ConversationStore,
    val store: DailySessionStore,
    /** 主会话标题(按当天日期)。 */
    private val titleOf: (String) -> String,
    /** 当天开始时写进主会话的首条记录(日期 + 空任务清单说明)。 */
    private val openingOf: (String) -> String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
) : DeskTaskIndex {
    private val lock = Any()

    /**
     * 确保今天的主会话存在并返回它的编号;已有且对话还在就复用,被删掉就新建一个当天主会话。
     * 主会话已存在时不会有任何写入;新建时写标题、`.main` 标记和一条「日期 + 空任务清单」首轮。
     */
    fun ensureTodayMain(now: Long = clock()): String = synchronized(lock) {
        val date = store.dateOf(now)
        val existing = store.day(date)
        if (existing != null && aliveMain(existing.mainConversationId)) {
            if (conversations.title(existing.mainConversationId).isNullOrBlank()) conversations.setTitle(existing.mainConversationId, titleOf(date))
            if (conversations.mainDate(existing.mainConversationId) != date) conversations.setMain(existing.mainConversationId, date)
            return existing.mainConversationId
        }
        val (session, created) = store.ensureDay(date, now, alive = ::aliveMain, create = { conversations.newConversation() })
        val id = session.mainConversationId
        if (created) {
            conversations.setTitle(id, titleOf(date))
            conversations.setMain(id, date)
            conversations.append(id, Turn(userText = "", outcome = openingOf(date), status = DeskTurn.REPORT_STATUS, atMs = now))
        }
        id
    }

    /** 今天的主会话编号;还没有(或已被删)时为 null。 */
    fun todayMainId(now: Long = clock()): String? = store.todayMainId(now)?.takeIf(::aliveMain)

    fun isMain(conversationId: String): Boolean = store.isMain(conversationId)

    /** 主会话每轮背景里注入的当天任务索引;不是主会话(子会话隔离)时为 null。 */
    fun backgroundIndex(conversationId: String): String? {
        val session = store.dayOfMain(conversationId) ?: return null
        return store.renderIndex(session)
    }

    /** 前台派出一件任务(子会话 [taskId])时登记到索引;标题取前台给的短标签。 */
    fun onTaskDispatched(parentConversation: String, taskId: String, title: String, initialStatus: String = DailyStatus.RUNNING) {
        runCatching { store.registerTask(taskId, title, parentConversation, clock(), initialStatus) }
    }

    /** 跟着任务状态更新索引里的状态;收尾(完成/失败/取消)时写回一行概要与状态。 */
    fun onTaskState(taskId: String, state: TaskState, now: Long = clock()) {
        val current = store.task(taskId) ?: return
        val nextStatus: String
        var summary: String? = null
        when (state) {
            TaskState.Idle -> nextStatus = DailyStatus.PENDING
            is TaskState.Running -> nextStatus = DailyStatus.RUNNING
            is TaskState.WaitingInput -> { nextStatus = DailyStatus.RUNNING; summary = "waiting for the user's answer" }
            is TaskState.WaitingConfirmation -> { nextStatus = DailyStatus.RUNNING; summary = "waiting for the user's confirmation" }
            is TaskState.WaitingTakeover -> { nextStatus = DailyStatus.RUNNING; summary = "waiting for the user to take over" }
            is TaskState.Held -> nextStatus = if (state.reason.queued) DailyStatus.PENDING else DailyStatus.RUNNING
            is TaskState.Succeeded -> { nextStatus = DailyStatus.DONE; summary = DailySessionStore.oneLine(state.answer).ifBlank { "done" } }
            is TaskState.Failed -> { nextStatus = DailyStatus.FAILED; summary = DailySessionStore.oneLine(state.reason).ifBlank { "failed" } }
            TaskState.Cancelled -> { nextStatus = DailyStatus.CANCELLED; summary = "cancelled" }
        }
        // 已回滚的终态不被随后到达的取消/失败状态盖回去
        if (current.status == DailyStatus.ROLLED_BACK) return
        if (current.status == nextStatus && (summary == null || summary == current.summary)) return
        store.updateTask(taskId, now) { t ->
            val nextSummary = when {
                summary != null -> summary
                nextStatus == DailyStatus.RUNNING && t.status == DailyStatus.PENDING -> ""
                else -> t.summary
            }
            t.copy(status = nextStatus, summary = nextSummary.take(DailySessionStore.SUMMARY_MAX))
        }
    }

    // ---- DeskTaskIndex:主会话查询/调度用 ----

    override fun list(query: String?, date: String?, status: String?, limit: Int): List<DeskIndexedTask> {
        val pairs = store.search(query, date, status)
        return pairs.take(limit.coerceAtLeast(1)).map { (_, t) -> t.indexed() }
    }

    override fun task(taskId: String): DeskIndexedTask? = store.task(taskId)?.indexed()

    override fun summary(date: String?): String? {
        val d = date ?: store.dateOf(clock())
        val session = store.day(d) ?: return null
        return store.summaryText(session)
    }

    override fun markRolledBack(taskId: String, note: String): DeskIndexedTask? =
        store.updateTask(taskId, clock()) { t ->
            t.copy(status = DailyStatus.ROLLED_BACK, summary = DailySessionStore.oneLine(note.ifBlank { "rolled back" }).take(DailySessionStore.SUMMARY_MAX))
        }?.indexed()

    /** 主会话还在、而且不是子会话。 */
    private fun aliveMain(id: String): Boolean =
        conversations.deskParent(id) == null && conversations.exists(id)

    private fun DailyTask.indexed() = DeskIndexedTask(taskId, title, status, createdAtMs, summary)

    /** 当天日期(yyyy-MM-dd,按运行时区)。 */
    fun today(now: Long = clock()): String = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toString()
}
