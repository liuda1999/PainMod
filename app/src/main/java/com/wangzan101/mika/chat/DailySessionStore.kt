package com.wangzan101.mika.chat

import com.wangzan101.mika.core.workspace.AtomicFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 子会话(任务)在当日主会话索引里的状态词。 */
object DailyStatus {
    const val PENDING = "pending"
    const val RUNNING = "running"
    const val DONE = "done"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"
    const val ROLLED_BACK = "rolled_back"

    fun label(status: String): String = when (status) {
        PENDING -> "未开始"
        RUNNING -> "进行中"
        DONE -> "已完成"
        FAILED -> "失败"
        CANCELLED -> "已取消"
        ROLLED_BACK -> "已回滚"
        else -> status
    }
}

/** 主会话索引里的一条子会话(任务)记录:只有任务名、子会话标识、创建时间、状态和一行概要,细节留在子会话里。 */
@Serializable
data class DailyTask(
    val taskId: String,
    val title: String,
    val createdAtMs: Long,
    val status: String = "pending",
    val summary: String = "",
    val updatedAtMs: Long = 0,
)

/** 某一天的主会话:日期、主会话标识、当天的任务清单(索引)。 */
@Serializable
data class DailySession(
    val date: String,
    val mainConversationId: String,
    val createdAtMs: Long,
    val tasks: List<DailyTask> = emptyList(),
)

@Serializable
private data class DailyFile(val version: Int = 1, val days: List<DailySession> = emptyList())

/**
 * 每日主会话与子会话索引:`files/daily/sessions.json`。
 * 每天一个主会话(当天总入口);每个子会话(任务)只在这里留一条索引(任务名、子会话标识、创建时间、状态、一行概要),
 * 任务的细节留在各自的子会话里,不回写主会话。同一天的任务按创建先后排列。
 */
class DailySessionStore(
    private val dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    private val file = File(dir, "sessions.json")
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()
    private var days: List<DailySession>? = null
    private val _revision = MutableStateFlow(0L)

    /** 每次索引变化加一(界面/测试据此知道要重读)。 */
    val revision: StateFlow<Long> = _revision.asStateFlow()

    fun dateOf(now: Long = clock()): String = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toString()

    fun all(): List<DailySession> = synchronized(lock) { load().sortedByDescending { it.date } }

    fun day(date: String): DailySession? = synchronized(lock) { load().firstOrNull { it.date == date } }

    fun dayOfMain(conversationId: String): DailySession? = synchronized(lock) { load().firstOrNull { it.mainConversationId == conversationId } }

    fun mainFor(date: String): String? = day(date)?.mainConversationId

    fun todayMainId(now: Long = clock()): String? = mainFor(dateOf(now))

    fun isMain(conversationId: String): Boolean = dayOfMain(conversationId) != null

    /**
     * 确保 [date] 有主会话:已有且 [alive] 还认这个对话就复用,否则用 [create] 新建。返回 (当天记录, 是否新建)。
     * 主会话已被用户删掉时 [alive] 返回 false,当天会换一个新主会话,旧任务索引仍留在这天记录里追加。
     */
    fun ensureDay(date: String, now: Long = clock(), alive: (String) -> Boolean, create: () -> String): Pair<DailySession, Boolean> = synchronized(lock) {
        val current = load()
        val existing = current.firstOrNull { it.date == date }
        if (existing != null && alive(existing.mainConversationId)) return existing to false
        val id = create()
        val fresh = DailySession(date = date, mainConversationId = id, createdAtMs = now, tasks = existing?.tasks.orEmpty())
        save(current.filterNot { it.date == date } + fresh)
        fresh to true
    }

    /**
     * 登记一件新派出的任务(子会话 [taskId])。派它的对话是某天的主会话就记到那天;
     * 否则记到当天(当天还没有主会话记录时不记,返回 null)。
     */
    fun registerTask(taskId: String, title: String, parentConversation: String, now: Long = clock(), initialStatus: String = DailyStatus.RUNNING): DailyTask? = synchronized(lock) {
        val current = load()
        val date = current.firstOrNull { it.mainConversationId == parentConversation }?.date ?: dateOf(now)
        val session = current.firstOrNull { it.date == date } ?: return null
        session.tasks.firstOrNull { it.taskId == taskId }?.let { return it }
        val task = DailyTask(
            taskId = taskId, title = oneLine(title).ifBlank { taskId }.take(TITLE_MAX),
            createdAtMs = now, status = initialStatus, summary = "", updatedAtMs = now,
        )
        val next = session.copy(tasks = session.tasks + task)
        save(current.map { if (it.date == date) next else it })
        task
    }

    /** 更新一件任务的状态/一行概要;找不到返回 null。 */
    fun updateTask(taskId: String, now: Long = clock(), change: (DailyTask) -> DailyTask): DailyTask? = synchronized(lock) {
        val current = load()
        var updated: DailyTask? = null
        val next = current.map { session ->
            if (session.tasks.none { it.taskId == taskId }) return@map session
            session.copy(tasks = session.tasks.map { t ->
                if (t.taskId != taskId) t else change(t).copy(taskId = t.taskId, createdAtMs = t.createdAtMs, updatedAtMs = now).also { updated = it }
            })
        }
        if (updated != null) save(next)
        updated
    }

    fun task(taskId: String): DailyTask? = synchronized(lock) {
        load().asSequence().flatMap { it.tasks.asSequence() }.firstOrNull { it.taskId == taskId }
    }

    /** 按任务名/关键词/状态/日期在索引里定位子会话。 */
    fun search(query: String?, date: String? = null, status: String? = null): List<Pair<DailySession, DailyTask>> = synchronized(lock) {
        val terms = query?.trim()?.lowercase()?.split(SPACE)?.filter { it.isNotEmpty() }.orEmpty()
        load().filter { date == null || it.date == date }.sortedByDescending { it.date }.flatMap { session ->
            session.tasks.filter { t ->
                (status == null || t.status == status) && (terms.isEmpty() || terms.all { w ->
                    w in t.title.lowercase() || w in t.summary.lowercase() || w in t.taskId.lowercase()
                })
            }.map { session to it }
        }
    }

    /**
     * 给主会话看的任务索引(每轮背景):日期 + 当天任务清单(只有一行概要+状态)。
     * 子会话不注入这段(隔离规则);没有任务时也给一行说明。
     */
    fun renderIndex(session: DailySession): String = buildString {
        append("Daily main session ").append(session.date).append(" — today's task index (one-line summary and status only; details stay in each sub-session; open a sub-session with its task_id only when needed):")
        if (session.tasks.isEmpty()) {
            append("\n- (no tasks yet today; tasks dispatched today are added here)")
        } else {
            session.tasks.forEach { t ->
                append("\n- task_id ").append(t.taskId).append(" · ").append(t.status).append(" · ")
                append(timeOf(t.createdAtMs)).append(" · ").append(t.title)
                if (t.summary.isNotBlank()) append(" — ").append(t.summary)
            }
        }
    }

    /** 当天总结:状态计数 + 每件任务一行。 */
    fun summaryText(session: DailySession): String {
        val counts = session.tasks.groupingBy { it.status }.eachCount()
        val parts = listOf(DailyStatus.DONE, DailyStatus.RUNNING, DailyStatus.PENDING, DailyStatus.FAILED, DailyStatus.CANCELLED, DailyStatus.ROLLED_BACK)
            .mapNotNull { s -> counts[s]?.takeIf { it > 0 }?.let { "$s $it" } }
        return buildString {
            append("Daily summary ").append(session.date).append(": ").append(session.tasks.size).append(" task(s)")
            if (parts.isNotEmpty()) append(" (").append(parts.joinToString(", ")).append(")")
            session.tasks.forEach { t ->
                append("\n- [").append(t.status).append("] ").append(t.title)
                if (t.summary.isNotBlank()) append(" — ").append(t.summary)
            }
        }
    }

    private fun timeOf(ms: Long): String = TIME.format(Instant.ofEpochMilli(ms).atZone(zone))

    private fun load(): List<DailySession> {
        days?.let { return it }
        val loaded = runCatching {
            if (!file.isFile) emptyList()
            else json.decodeFromString<DailyFile>(file.readText()).days
        }.getOrElse { emptyList() }
        days = loaded
        return loaded
    }

    private fun save(list: List<DailySession>) {
        dir.mkdirs()
        runCatching { AtomicFiles.write(file, json.encodeToString(DailyFile(days = list)), durable = false) }
        days = list
        _revision.value++
    }

    companion object {
        const val TITLE_MAX = 80
        const val SUMMARY_MAX = 120
        private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
        private val SPACE = Regex("\\s+")

        /** 一行概要:压掉换行与多余空白,截到 [SUMMARY_MAX](代理对不切半)。 */
        fun oneLine(text: String): String {
            val flat = SPACE.replace(text.trim(), " ")
            if (flat.length <= SUMMARY_MAX) return flat
            var end = SUMMARY_MAX - 1
            if (end > 0 && Character.isHighSurrogate(flat[end - 1]) && Character.isLowSurrogate(flat[end])) end--
            return flat.substring(0, end).trimEnd() + "…"
        }
    }
}
