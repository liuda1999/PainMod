package com.wangzan101.mika.chat

import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.workspace.AtomicFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.Year
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields

/**
 * 归档双索引(字典库式):同一份轮次数据(对话 JSON 文件,唯一事实源)的两个引用视图,可随时从数据全量重建。
 * - byChain(按任务,主维度):链 ID → 标签/标题/轮次引用/起止时间/状态;所见即所得,单个任务或同类任务(同标签)集中归档到一条链。
 * - byTime(按时间,叠加维度):天/周/月/季度/年桶 → 链 ID 列表;节省上下文、提升查询效率。
 * 链路连续性:任务收尾只更新链状态不封链;跨日「继续」或同标签新任务并入原链;查无候选才开新链;链内轮次引用随数据追加持续更新,任意时点全链路可追溯。
 */
class ArchiveIndex(private val file: File, private val store: ConversationStore, private val zone: ZoneId = ZoneId.systemDefault()) {
    private val json = Json { ignoreUnknownKeys = true }

    /** 一条任务链:锚点 ID=首个任务的 task id;[refs] 是链内全部轮次引用(对话 id+轮序),跨日追加时持续更新。 */
    data class Chain(
        val id: String,
        val tag: String,
        val title: String,
        val refs: List<Ref>,
        val fromMs: Long,
        val toMs: Long,
        /** 进行中/收尾/挂起:收尾只改状态不封链,后续轮次仍可追加。 */
        val state: String,
    )

    data class Ref(val conversationId: String, val turnIndex: Int)

    /** 时间桶粒度:天/周/月/季度/年。 */
    enum class Bucket { Day, Week, Month, Quarter, Year }

    private val byChain = linkedMapOf<String, Chain>()
    private val byTime = linkedMapOf<String, MutableList<String>>()
    private val aliases = linkedMapOf<String, String>()
    private val titleToChain = linkedMapOf<String, String>()

    @Synchronized
    fun snapshot(): Pair<List<Chain>, Map<String, List<String>>> = byChain.values.toList() to byTime.mapValues { it.value.toList() }

    @Synchronized
    fun chain(id: String): Chain? = byChain[chainIdFor(id)]

    /** 按标签(标准化后)找已有链:同标签任务跨日延续时并入这条链。 */
    @Synchronized
    fun chainByTag(tag: String): Chain? = byChain[chainKey(tag)]

    /** 链键:标签去空白转小写,作为链的字典键。 */
    private fun chainKey(tag: String) = tag.trim().lowercase().replace(Regex("\\s+"), " ")

    @Synchronized
    fun setState(id: String, state: String) {
        val cid = chainIdFor(id)
        byChain[cid]?.let { byChain[cid] = it.copy(state = state) }
        write()
    }

    /** 重建:清空索引后从 store 的全部对话重新扫描(幂等)。索引损坏/缺失时调用。 */
    @Synchronized
    fun rebuild() {
        byChain.clear(); byTime.clear(); aliases.clear(); titleToChain.clear()
        store.allRecords().conversations.forEach { (convId, records) ->
            records.forEachIndexed { idx, (turn, _) -> indexTurn(convId, idx, turn) }
        }
        write()
    }

    /** 单个对话变更后的增量刷新:重扫该对话的轮次,登记/合并到链。 */
    @Synchronized
    fun refresh(conversationId: String) {
        store.records(conversationId).forEachIndexed { idx, (turn, _) -> indexTurn(conversationId, idx, turn) }
        write()
    }

    private fun chainIdFor(taskId: String) = aliases[taskId] ?: taskId

    private fun indexTurn(conversationId: String, turnIndex: Int, turn: Turn) {
        val taskId = turn.deskTasks.firstOrNull() ?: return
        // 链延续判定:task id 已有链→并入;同标签(任务名)已有链(跨日同类任务)→并入;都没有→开新链
        val titleKey = chainKey(turn.userText.ifBlank { turn.outcome })
        val chainId = aliases[taskId] ?: byChain[taskId]?.id ?: titleToChain[titleKey] ?: taskId
        val existing = byChain[chainId]
        val ref = Ref(conversationId, turnIndex)
        val chain = if (existing != null) {
            if (ref in existing.refs) return
            // 跨度取两端极值:晚到的轮次(补写/乱序处理)可能早于已有起点,fromMs 也要收拢,
            // 否则链活跃期被首处理顺序决定,时间桶会漏掉更早的活动日(2026-12-11 修复)
            existing.copy(
                refs = existing.refs + ref,
                fromMs = minOf(existing.fromMs, turn.atMs ?: existing.fromMs),
                toMs = maxOf(existing.toMs, turn.atMs ?: existing.toMs),
            )
        } else {
            Chain(id = chainId, tag = titleKey.ifBlank { taskId }, title = turn.userText.ifBlank { turn.outcome },
                refs = listOf(ref), fromMs = turn.atMs ?: 0L, toMs = turn.atMs ?: 0L,
                state = if (turn.status in setOf("succeeded", "failed", "cancelled")) "finished" else "running")
        }
        aliases[taskId] = chainId
        if (titleKey.isNotBlank()) titleToChain[titleKey] = chainId
        byChain[chainId] = chain
        chainTime(chain)
    }

    /** 把链登记进时间桶:Day 按链活跃期逐日登记;周/月/季度/年从起点桶步进到终点桶,链活跃沿途的每个桶都有据可查,追溯不断。 */
    private fun chainTime(chain: Chain) {
        val from = Instant.ofEpochMilli(chain.fromMs).atZone(zone).toLocalDate()
        val to = Instant.ofEpochMilli(chain.toMs).atZone(zone).toLocalDate()
        if (to.isBefore(from)) return
        var day = from
        while (!day.isAfter(to)) {
            register(Bucket.Day, day, chain.id)
            day = day.plusDays(1)
        }
        var week = from.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val weekEnd = to.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        while (!week.isAfter(weekEnd)) {
            register(Bucket.Week, week, chain.id)
            week = week.plusWeeks(1)
        }
        var month = YearMonth.from(from)
        val monthEnd = YearMonth.from(to)
        while (!month.isAfter(monthEnd)) {
            register(Bucket.Month, month.atDay(1), chain.id)
            month = month.plusMonths(1)
        }
        var quarter = YearMonth.of(from.year, ((from.monthValue - 1) / 3) * 3 + 1)
        val quarterEnd = YearMonth.of(to.year, ((to.monthValue - 1) / 3) * 3 + 1)
        while (!quarter.isAfter(quarterEnd)) {
            register(Bucket.Quarter, quarter.atDay(1), chain.id)
            quarter = quarter.plusMonths(3)
        }
        var year = Year.of(from.year)
        val yearEnd = Year.of(to.year)
        while (!year.isAfter(yearEnd)) {
            register(Bucket.Year, year.atDay(1), chain.id)
            year = year.plusYears(1)
        }
    }

    private fun register(b: Bucket, day: LocalDate, chainId: String) {
        bucket(b, day).also { if (chainId !in it) it.add(chainId) }
    }

    private fun bucketKeyOf(b: Bucket, day: LocalDate): String = when (b) {
        Bucket.Day -> day.toString()
        Bucket.Week -> "%04d-W%02d".format(day.get(WeekFields.ISO.weekBasedYear()), day.get(WeekFields.ISO.weekOfWeekBasedYear()))
        Bucket.Month -> "%04d-%02d".format(day.year, day.monthValue)
        Bucket.Quarter -> "%04d-Q%d".format(day.year, ((day.monthValue - 1) / 3) + 1)
        Bucket.Year -> day.year.toString()
    }

    private fun bucket(b: Bucket, day: LocalDate): MutableList<String> = byTime.getOrPut(bucketKeyOf(b, day)) { mutableListOf() }

    /** 时间桶内的链(按桶粒度查询,如「上周做了什么」)。 */
    @Synchronized
    fun chainsInBucket(b: Bucket, key: String): List<Chain> = byTime[key].orEmpty().mapNotNull { byChain[chainIdFor(it)] }

    /** 时间桶键的生成(与索引落桶规则一致,供查询方使用)。 */
    fun bucketKey(b: Bucket, atMs: Long): String = bucketKeyOf(b, Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate())

    @Synchronized
    fun load() {
        if (!file.isFile) return
        val root = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrNull() ?: return
        (root["byChain"] as? kotlinx.serialization.json.JsonArray)?.forEach { e ->
            val o = e.jsonObject
            fun s(k: String) = o[k]?.jsonPrimitive?.contentOrNull
            val id = s("id") ?: return@forEach
            val refs = (o["refs"]?.jsonArray ?: return@forEach).mapNotNull { r ->
                val ro = r.jsonObject
                val conv = ro["conversationId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val idx = ro["turnIndex"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: return@mapNotNull null
                Ref(conv, idx)
            }
            if (refs.isEmpty()) return@forEach
            byChain[id] = Chain(id, s("tag").orEmpty(), s("title").orEmpty(), refs,
                s("fromMs")?.toLongOrNull() ?: 0L, s("toMs")?.toLongOrNull() ?: 0L, s("state") ?: "finished")
        }
        (root["byTime"] as? kotlinx.serialization.json.JsonObject)?.forEach { (key, arr) ->
            byTime[key] = (arr.jsonArray).mapNotNull { e -> (e as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull }.toMutableList()
        }
    }

    private fun write() {
        file.parentFile?.mkdirs()
        val root = buildJsonObject {
            put("byChain", buildJsonArray {
                byChain.values.forEach { c ->
                    add(buildJsonObject {
                        put("id", c.id); put("tag", c.tag); put("title", c.title)
                        put("refs", buildJsonArray { c.refs.forEach { r -> add(buildJsonObject { put("conversationId", r.conversationId); put("turnIndex", r.turnIndex) }) } })
                        put("fromMs", c.fromMs); put("toMs", c.toMs); put("state", c.state)
                    })
                }
            })
            put("byTime", buildJsonObject { byTime.forEach { (k, v) -> put(k, buildJsonArray { v.forEach { add(it) } }) } })
        }
        runCatching { AtomicFiles.write(file, root.toString(), durable = false) }
    }
}
