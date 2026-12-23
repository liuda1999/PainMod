package com.wangzan101.mika.core.navgraph

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File

/**
 * 导航图的事件(append-only 日志的一行);当前状态 = 事件投影 [project]。
 * 只有追加:新增/重学/删除/回放回报都是事件,坏行读时跳过,不改历史。
 */
@Serializable
sealed interface GraphEvent {
    val atMs: Long
}

@Serializable
@SerialName("target_upserted")
data class TargetUpserted(override val atMs: Long, val targetId: String, val label: String) : GraphEvent

@Serializable
@SerialName("navigation_added")
data class NavigationAdded(override val atMs: Long, val record: NavigationRecord) : GraphEvent

/** 重学:同一条导航整条替换,版本 +1。 */
@Serializable
@SerialName("navigation_replaced")
data class NavigationReplaced(override val atMs: Long, val record: NavigationRecord) : GraphEvent

@Serializable
@SerialName("navigation_deleted")
data class NavigationDeleted(override val atMs: Long, val navId: String) : GraphEvent

@Serializable
@SerialName("target_deleted")
data class TargetDeleted(override val atMs: Long, val targetId: String) : GraphEvent

/** 回放回报:逐步(step 从 1 起)或整趟(final)。 */
@Serializable
@SerialName("replay_reported")
data class ReplayReported(override val atMs: Long, val navId: String, val step: Int, val ok: Boolean, val final: Boolean = false, val note: String? = null) : GraphEvent

/**
 * 事件投影出的当前导航图:目标目录([NavGraphState.targets],L0)→ 每个目标下的导航清单([NavigationRecord],L1)
 * → 页与边([PageNode]/[EdgeNode],L2–L4)。检索先类后事:先在目标里定位,再在类内清单里挑。
 */
@Serializable
data class NavGraphState(
    val targets: Map<String, TargetEntry> = emptyMap(),
    val navigations: Map<String, NavigationRecord> = emptyMap(),
) {
    /** 一个目标下的导航,最近更新的在前。 */
    fun byTarget(targetId: String): List<NavigationRecord> =
        navigations.values.filter { it.targetId == targetId }.sortedByDescending { it.updatedAtMs }
}

/** 逐步回报落到边上(置信度/热度),整趟回报落到导航使用情况(见 [NavStats])。 */
internal fun applyReport(r: NavigationRecord, e: ReplayReported): NavigationRecord {
    // 步号是回放计划(nav_replay_plan 的 n)的编号:包名目标计划第一步是自动补的「打开 App」,
    // 用它对照 macro[step-1] 会整体错位;按 planSteps 取对应的宏步(launch 步没有对应边,不动边)
    val edges = ReuseRouter.planSteps(r).getOrNull(e.step - 1)?.let { m ->
        r.edges.map { edge ->
            val hit = edge.fromPage == m.fromPage && edge.action == m.action &&
                (edge.toPage == m.toPage || m.toPage == null)
            if (hit) edge.copy(conf = 0.7 * edge.conf + 0.3 * if (e.ok) 1.0 else 0.0, heat = edge.heat + if (e.ok) 1 else 0)
            else edge
        }
    } ?: r.edges
    val stats = if (!e.final) r.stats.copy(lastUsedAtMs = e.atMs) else {
        val fails = if (e.ok) 0 else r.stats.consecutiveFailRuns + 1
        r.stats.copy(
            conf = 0.7 * r.stats.conf + 0.3 * if (e.ok) 1.0 else 0.0,
            heat = r.stats.heat + if (e.ok) 1 else 0,
            consecutiveFailRuns = fails,
            stale = if (e.ok) false else r.stats.stale || fails >= 2,
            lastUsedAtMs = e.atMs,
        )
    }
    return r.copy(edges = edges, stats = stats)
}

/** 事件序列 → 当前状态(纯函数,坏事件跳过)。 */
fun project(events: List<GraphEvent>): NavGraphState {
    val targets = LinkedHashMap<String, TargetEntry>()
    val navs = LinkedHashMap<String, NavigationRecord>()
    fun attachTargetNav(r: NavigationRecord) {
        val t = targets[r.targetId]
        targets[r.targetId] = TargetEntry(r.targetId, t?.label ?: r.targetId, t?.createdAtMs ?: r.createdAtMs,
            (t?.navigations ?: emptyList()) + r.navId)
    }
    for (e in events) when (e) {
        is TargetUpserted -> {
            val t = targets[e.targetId]
            targets[e.targetId] = TargetEntry(e.targetId, e.label, t?.createdAtMs ?: e.atMs, t?.navigations ?: emptyList())
        }
        is NavigationAdded -> {
            navs[e.record.navId] = e.record
            if (!targets[e.record.targetId]?.navigations.orEmpty().contains(e.record.navId)) attachTargetNav(e.record)
        }
        is NavigationReplaced -> {
            if (navs.containsKey(e.record.navId)) navs[e.record.navId] = e.record
            else { navs[e.record.navId] = e.record; attachTargetNav(e.record) }
        }
        is NavigationDeleted -> {
            val r = navs.remove(e.navId) ?: continue
            val target = targets[r.targetId] ?: continue
            val remaining = target.navigations.filter { it != e.navId }
            if (remaining.isEmpty()) targets.remove(r.targetId)
            else targets[r.targetId] = target.copy(navigations = remaining, label = labelForRemaining(remaining.mapNotNull { navs[it] }, r.targetId))
        }
        is TargetDeleted -> {
            val t = targets.remove(e.targetId) ?: continue
            t.navigations.forEach { navs.remove(it) }
        }
        is ReplayReported -> navs[e.navId]?.let { navs[e.navId] = applyReport(it, e) }
    }
    return NavGraphState(targets, navs)
}

/**
 * 目标下还有导航时,目录标签随内容走:取最近更新的一条(有标题用标题,没标题用 goal),
 * 都没有就回退到目标 id(包名/域名)。删掉最后一条导航时目标条目整个从目录里移除。
 */
private fun labelForRemaining(navs: List<NavigationRecord>, targetId: String): String {
    val latest = navs.maxByOrNull { it.updatedAtMs } ?: return targetId
    return latest.title.trim().ifBlank { latest.goal.trim() }.ifBlank { targetId }.take(200)
}

/**
 * 导航图的存处:`<filesDir>/navgraph/events.jsonl`,一行一个事件,追加写(写失败只返回 false,不影响任务)。
 * [decoder] 给了才在建导航时算感知哈希(去重用);没有也能建,只是少一路校验。
 */
class NavGraphStore(private val dir: File, val decoder: GrayDecoder? = null) {

    /** 全部事件(坏行跳过);每次读盘,文件小、调用也不密。 */
    fun events(): List<GraphEvent> = synchronized(lock) { readAll() }

    /** 当前投影状态。 */
    fun state(): NavGraphState = project(events())

    /** 追加一个事件;写失败为 false(调用方照常返回,导航不落库这次就丢了,下次再建)。 */
    fun append(e: GraphEvent): Boolean = synchronized(lock) {
        runCatching {
            dir.mkdirs()
            File(dir, FILE).appendText(NavJson.encodeToString(GraphEvent.serializer(), e) + "\n")
        }.isSuccess
    }

    /** 批量追加(一次建导航的几个事件一起写,半路失败不落半条)。 */
    fun appendAll(events: List<GraphEvent>): Boolean = synchronized(lock) {
        runCatching {
            dir.mkdirs()
            File(dir, FILE).appendText(events.joinToString("") { NavJson.encodeToString(GraphEvent.serializer(), it) + "\n" })
        }.isSuccess
    }

    private fun readAll(): List<GraphEvent> {
        val f = File(dir, FILE)
        if (!f.isFile) return emptyList()
        return f.readLines().filter { it.isNotBlank() }.mapNotNull { line ->
            runCatching { NavJson.decodeFromString(GraphEvent.serializer(), line) }.getOrNull()
        }
    }

    private val lock = Any()

    companion object {
        const val FILE = "events.jsonl"
    }
}
