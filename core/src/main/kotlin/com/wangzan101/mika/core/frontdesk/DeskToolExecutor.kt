package com.wangzan101.mika.core.frontdesk

import com.wangzan101.mika.core.net.scalar
import com.wangzan101.mika.core.agent.QuoteMessage
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.model.wholeEnd
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** 同一句原话在这么久内再派一次,当成重复,回第一次的任务。 */
const val DISPATCH_DEDUPE_MS = 30_000L

/**
 * 执行前台的工具调用。四个工具都带用户原话(words),先过 [words](代码核对这段确实是用户说过的),对不上就拒绝;
 * 交给后台、记进账本的是这段所在的整句,不是前台摘的片段。取消只认用户这一轮的原话。
 * 任务编号只认 [ledger] 里这次对话派过的。派出的任务挂在 [conversationId] 下,开始或排上队后交给 [onDispatched]。[DeskTools.ASK_OWNER] 由电话适配层自己处理,这里不接;
 * 其他不认识的工具名(包括已去掉的查询类工具)一律回 unsupported。
 *
 * 前台看到的任务结果是截过的([clipForDesk]):[DeskTools.READ_RESULT] 按偏移一段段读全文;派单、补话带上
 * [DeskTools.RESULT_OF] 时,那件任务的完整结果作为引用的「你之前的回答」放在原话前面交过去,不经前台转抄。
 */
class DeskToolExecutor(
    private val tasks: DeskTaskPort,
    private val ledger: DeskLedger,
    private val words: DeskWords,
    private val clock: () -> Long,
    private val conversationId: String,
    /** 每日主会话索引:主会话查询任务/状态/汇总/回滚用;没接时对应工具返回 unavailable。 */
    private val index: DeskTaskIndex? = null,
    /** 共享材料库:前台按 id 检索、读取任何对话发来的存档材料;没接时对应工具返回 unavailable。 */
    private val materials: com.wangzan101.mika.core.materials.MaterialLibrary? = null,
    private val onDispatched: (DeskTaskEntry) -> Unit = {},
) {
    /** 查重和登记要连着做,否则同一句话并发派两次会都派出去。 */
    private val dispatching = Mutex()

    suspend fun execute(name: String, args: JsonObject): JsonObject = when (name) {
        DeskTools.DISPATCH -> dispatch(args)
        DeskTools.ADD -> withVerifiedTask(args) { id, words ->
            val passed = withResult(words, args)
            withResultStatus(accepted(tasks.steer(id, passed.first)), passed.second)
        }
        DeskTools.ANSWER -> withVerifiedTask(args) { id, words -> accepted(tasks.answer(id, words)) }
        DeskTools.CANCEL -> cancel(args)
        DeskTools.READ_RESULT -> readResult(args)
        DeskTools.LIST_TASKS -> listTasks(args)
        DeskTools.TASK_STATUS -> taskStatus(args)
        DeskTools.DAY_SUMMARY -> daySummary(args)
        DeskTools.ROLLBACK_TASK -> rollback(args)
        DeskTools.SEARCH_MATERIALS -> searchMaterials(args)
        DeskTools.READ_MATERIAL -> readMaterial(args)
        // 语音休眠:前台收到后立即结束对话态并隐藏浮层;定时/监测任务不动(WakeConversation 拦截处理)
        DeskTools.SLEEP -> buildJsonObject { put("ok", true); put("status", "sleeping") }
        // 锁屏辅助解锁:对话层(WakeConversation.callTool)实际执行手势;此处为非对话路径兜底
        DeskTools.UNLOCK_ASSIST -> buildJsonObject { put("ok", true); put("status", "delegated_to_conversation") }
        else -> status("unsupported")
    }

    /**
     * 一件已办完的任务的结果,从 offset 起的一段:连同 JSON 包装不超过 [DESK_RESULT_MAX_CHARS](实时通话对工具结果有总长度限制),
     * 没读完时给 next_offset。偏移和截断标记里写的一致(都按去掉首尾空白的全文算)。
     */
    private fun readResult(args: JsonObject): JsonObject {
        // 本对话派过的(账本里)或每日索引里记着的任务都能按需读结果(索引让主会话能拉取更早的子会话结论)
        val id = args.scalar("task_id")?.trim()?.takeIf { it.isNotEmpty() } ?: return status("unknown_task")
        if (ledger.get(id) == null && index?.task(id) == null) return status("unknown_task")
        val full = result(id) ?: return status("no_result")
        val offset = args.scalar("offset")?.trim()?.toIntOrNull()?.coerceIn(0, full.length) ?: 0
        var end = full.wholeEnd(offset, DESK_RESULT_MAX_CHARS)
        while (true) {
            val part = buildJsonObject {
                put("status", "ok")
                put("total_chars", full.length)
                put("offset", offset)
                put("text", full.substring(offset, end))
                if (end < full.length) put("next_offset", end)
            }
            val over = part.toString().length - DESK_RESULT_MAX_CHARS
            if (over <= 0 || end <= offset + 1) return part
            end = full.wholeEnd(offset, (end - offset - over).coerceAtLeast(1))
        }
    }

    /** 这次对话派过的任务 [id] 办完后的完整结果(去掉首尾空白,和写回会话的那一行一样);没办完、没有结果时为 null。 */
    private fun result(id: String): String? =
        (tasks.state(id)?.value as? TaskState.Succeeded)?.answer?.trim()?.ifEmpty { null }

    /**
     * 带了 [DeskTools.RESULT_OF] 时把那件任务的完整结果引在原话前面;第二项是这一项的处理结果(没带时为 null,
     * 带了但不认识、没有结果时为 not_found,这时照常只交原话)。
     */
    private fun withResult(words: String, args: JsonObject): Pair<String, String?> {
        val ref = args.scalar(DeskTools.RESULT_OF)?.trim()?.ifEmpty { null } ?: return words to null
        val full = ref.takeIf { ledger.get(it) != null }?.let(::result) ?: return words to "not_found"
        return QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.PainMod, full), words, max = Int.MAX_VALUE) to "attached"
    }

    private fun withResultStatus(result: JsonObject, passed: String?): JsonObject =
        if (passed == null) result else JsonObject(result + (DeskTools.RESULT_OF to JsonPrimitive(passed)))

    private suspend fun dispatch(args: JsonObject): JsonObject {
        val fragment = args.scalar("words").orEmpty()
        val words = verifiedWords(args) ?: return wordsRejected()
        val note = args.scalar("note").orEmpty()
        val title = args.scalar("title")?.ifBlank { null } ?: fragment.take(DESK_LINE_MAX_CHARS)
        // 查重看前台要的是哪件(摘的那段、备注、标题):一句话可以派几件,各件带的整句相同
        val asked = listOf(fragment.trim(), note.trim(), title.trim()).joinToString("\n")
        return dispatching.withLock {
            val now = clock()
            // 上一件同样的任务已经结束(或端口已不认识它)时不算重复,当新任务派。
            ledger.find(asked, since = now - DISPATCH_DEDUPE_MS)?.takeIf { isUnfinished(it.taskId) }?.let {
                return@withLock buildJsonObject { put("status", "already_dispatched"); put("task_id", it.taskId) }
            }
            val passed = withResult(words, args)
            val outcome = try {
                tasks.dispatch(passed.first, note, conversationId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DispatchOutcome.Failed(e.message ?: e::class.simpleName ?: "dispatch_error")
            }
            when (outcome) {
                is DispatchOutcome.Started -> {
                    record(DeskTaskEntry(outcome.taskId, title, words, now), asked)
                    withResultStatus(buildJsonObject { put("status", "started"); put("task_id", outcome.taskId) }, passed.second)
                }
                is DispatchOutcome.Queued -> {
                    record(DeskTaskEntry(outcome.taskId, title, words, now), asked)
                    withResultStatus(buildJsonObject { put("status", "queued"); put("task_id", outcome.taskId); put("position", outcome.position) }, passed.second)
                }
                is DispatchOutcome.Failed -> buildJsonObject { put("status", "failed"); put("reason", outcome.reason) }
            }
        }
    }

    /**
     * 用户在输入框带着文件发来的一句:不经前台模型,直接派成一件新任务(前台的工具不收文件)。[typed] 是用户打的整句,
     * 不空时照样要过核对(只有文件、没写话时交给后台的只有代码写的文件行);[prepare] 见 [DeskTaskPort.dispatchWithFiles]。
     * 结果和 dispatch_task 同形。不查重:每次带的文件不同。放文件期间不占派单的锁,前台照样能派别的。
     */
    suspend fun dispatchWithFiles(typed: String, title: String, prepare: suspend (child: String) -> String?): JsonObject {
        val words = if (typed.isBlank()) typed else this.words.said(typed) ?: return wordsRejected()
        val outcome = try {
            tasks.dispatchWithFiles(conversationId, prepare)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DispatchOutcome.Failed(e.message ?: e::class.simpleName ?: "dispatch_error")
        }
        val name = title.trim().ifBlank { words }.take(DESK_LINE_MAX_CHARS)
        return when (outcome) {
            is DispatchOutcome.Started -> {
                record(DeskTaskEntry(outcome.taskId, name, words, clock()))
                buildJsonObject { put("status", "started"); put("task_id", outcome.taskId) }
            }
            is DispatchOutcome.Queued -> {
                record(DeskTaskEntry(outcome.taskId, name, words, clock()))
                buildJsonObject { put("status", "queued"); put("task_id", outcome.taskId); put("position", outcome.position) }
            }
            is DispatchOutcome.Failed -> buildJsonObject { put("status", "failed"); put("reason", outcome.reason) }
        }
    }

    private fun record(entry: DeskTaskEntry, asked: String = entry.words) {
        ledger.add(entry, asked)
        onDispatched(entry)
    }

    private fun isUnfinished(taskId: String): Boolean = tasks.state(taskId)?.value?.let { it !is TaskState.Terminal } ?: false

    private inline fun withVerifiedTask(args: JsonObject, action: (String, String) -> JsonObject): JsonObject {
        val id = knownTask(args) ?: return status("unknown_task")
        val words = verifiedWords(args) ?: return wordsRejected()
        return action(id, words)
    }

    /** 停一件任务:编号得是派过的,原话得是用户这一轮说的(汇报、任务板上的话都不能让它停)。 */
    private fun cancel(args: JsonObject): JsonObject {
        val id = knownTask(args) ?: return status("unknown_task")
        args.scalar("words")?.takeIf { it.isNotBlank() }?.let(words::saidNow) ?: return wordsRejected()
        return accepted(tasks.cancel(id))
    }

    private fun knownTask(args: JsonObject): String? = args.scalar("task_id")?.takeIf { ledger.get(it) != null }

    /** 每日索引里的任务:按关键词/日期/状态列出(只给一行概要与状态,不搬细节)。 */
    private fun listTasks(args: JsonObject): JsonObject {
        val idx = index ?: return status("unavailable")
        val query = args.scalar("query")?.trim()?.takeIf { it.isNotEmpty() }
        val date = args.scalar("date")?.trim()?.takeIf { it.isNotEmpty() }
        if (date != null && !DATE.matches(date)) return status("bad_date")
        val statusFilter = args.scalar("status")?.trim()?.takeIf { it.isNotEmpty() }
        val limit = args.scalar("limit")?.trim()?.toIntOrNull()?.coerceIn(1, 50) ?: 20
        val rows = idx.list(query, date, statusFilter, limit)
        return buildJsonObject {
            put("status", "ok")
            put("tasks", JsonArray(rows.map(::indexedJson)))
            if (rows.isEmpty()) put("note", "no tasks matched in the daily index")
        }
    }

    /** 一件任务的状态与一行结论(索引 + 实时状态);不返回长正文。 */
    private fun taskStatus(args: JsonObject): JsonObject {
        val id = args.scalar("task_id")?.trim()?.takeIf { it.isNotEmpty() } ?: return status("invalid_task")
        val fromIndex = index?.task(id)
        val live = runCatching { tasks.state(id)?.value }.getOrNull()
        if (fromIndex == null && live == null) return status("unknown_task")
        return buildJsonObject {
            put("status", "ok"); put("task_id", id)
            fromIndex?.let { t ->
                put("title", t.title); put("index_status", t.status)
                put("created_at_ms", t.createdAtMs)
                if (t.summary.isNotBlank()) put("summary", t.summary)
            }
            if (live != null) {
                put("live_state", phaseWord(live))
                when (live) {
                    is TaskState.Running -> (live.narration ?: live.reason ?: live.note)?.takeIf { it.isNotBlank() }?.let { put("progress", (deskLine(it) ?: it).take(200)) }
                    is TaskState.WaitingInput -> put("waiting_for", live.prompt.take(200))
                    else -> Unit
                }
            }
        }
    }

    /** 某天的汇总报告(状态计数 + 每件一行)。 */
    private fun daySummary(args: JsonObject): JsonObject {
        val idx = index ?: return status("unavailable")
        val date = args.scalar("date")?.trim()?.takeIf { it.isNotEmpty() }
        if (date != null && !DATE.matches(date)) return status("bad_date")
        val text = idx.summary(date)
        return buildJsonObject {
            put("status", "ok")
            put("summary", text ?: "no daily index recorded for ${date ?: "today"}")
        }
    }

    /** 停止任务并回滚未确认的写入:取消执行、不批准待确认动作、索引标成已回滚;原话得是用户这一轮说的。 */
    private fun rollback(args: JsonObject): JsonObject {
        val id = args.scalar("task_id")?.trim()?.takeIf { it.isNotEmpty() } ?: return status("unknown_task")
        if (ledger.get(id) == null && index?.task(id) == null) return status("unknown_task")
        args.scalar("words")?.takeIf { it.isNotBlank() }?.let(words::saidNow) ?: return wordsRejected()
        // 已经收尾办完的任务没有可撤销的未确认写入:如实说不必回滚,不把已完成的结论改成已回滚
        val state = runCatching { tasks.state(id)?.value }.getOrNull()
        if (state is TaskState.Succeeded || state is TaskState.Failed || state == TaskState.Cancelled) {
            return buildJsonObject {
                put("status", "already_finished"); put("task_id", id)
                put("message", "the task already finished; nothing is still pending to roll back")
            }
        }
        val canceled = runCatching { tasks.cancel(id) }.getOrDefault(false)
        val marked = runCatching { index?.markRolledBack(id, RollbackNote) }.getOrNull()
        val done = canceled || marked != null
        return buildJsonObject {
            put("status", if (done) "ok" else "not_accepted")
            put("task_id", id); put("cancelled", canceled); put("rolled_back", marked != null)
            if (marked != null) put("summary", marked.summary)
        }
    }

    private fun searchMaterials(args: JsonObject): JsonObject {
        val library = materials ?: return status("unavailable")
        val query = args.scalar("query")?.trim()?.takeIf { it.isNotEmpty() }
        val limit = args.scalar("limit")?.trim()?.toIntOrNull()?.coerceIn(1, 30) ?: 10
        val hits = runCatching { library.search(query = query, limit = limit) }.getOrDefault(emptyList())
        return buildJsonObject {
            put("status", "ok")
            put("materials", JsonArray(hits.map { m ->
                buildJsonObject {
                    put("id", m.id); put("title", m.title); put("summary", m.summary)
                    put("chars", m.chars); put("created_at_ms", m.createdAtMs)
                }
            }))
            if (hits.isEmpty()) put("note", "no archived material matched")
        }
    }

    private fun readMaterial(args: JsonObject): JsonObject {
        val library = materials ?: return status("unavailable")
        val id = args.scalar("id")?.trim()?.takeIf { it.isNotEmpty() } ?: return status("bad_request")
        val offset = args.scalar("offset")?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val read = runCatching { library.read(id, offset, MATERIAL_PAGE) }.getOrNull() ?: return status("not_found")
        return buildJsonObject {
            put("status", "ok"); put("id", read.brief.id); put("title", read.brief.title)
            put("offset", read.offset); put("total_chars", read.totalChars); put("text", read.text)
            read.nextOffset?.let { put("next_offset", it) }
        }
    }

    private fun indexedJson(t: DeskIndexedTask) = buildJsonObject {
        put("task_id", t.taskId); put("title", t.title); put("status", t.status); put("created_at_ms", t.createdAtMs)
        if (t.summary.isNotBlank()) put("summary", t.summary)
    }

    private fun phaseWord(s: TaskState): String = when (s) {
        TaskState.Idle -> "pending"
        is TaskState.Running -> "running"
        is TaskState.WaitingInput, is TaskState.WaitingConfirmation, is TaskState.WaitingTakeover -> "waiting_user"
        is TaskState.Held -> if (s.reason.queued) "pending" else "running"
        is TaskState.Succeeded -> "done"
        is TaskState.Failed -> "failed"
        TaskState.Cancelled -> "cancelled"
    }

    private companion object {
        const val MATERIAL_PAGE = 4000
        const val RollbackNote = "已按主会话要求停止并回滚未确认的写入"
        val DATE = Regex("^\\d{4}-\\d{2}-\\d{2}$")
    }

    /** 核对过的整句:前台给的那段落在用户说过的哪一句里,就交那一句。 */
    private fun verifiedWords(args: JsonObject): String? = args.scalar("words")?.takeIf { it.isNotBlank() }?.let(words::said)

    private fun accepted(ok: Boolean) = status(if (ok) "ok" else "not_accepted")

    private fun wordsRejected() = buildJsonObject { put("status", "rejected"); put("reason", "words_not_verified") }

    private fun status(value: String) = buildJsonObject { put("status", value) }
}
