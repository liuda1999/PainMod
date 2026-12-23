package com.wangzan101.mika.core.navgraph

import com.wangzan101.mika.core.run.record.RunEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 破坏性动作识别:不可逆的删除/卸载/支付类动作在回放时只留定位线索,不保留实参。 */
object NavRisk {
    private val DANGER_TEXT = Regex("删除|删掉|清空|移除|卸载|清除数据|确认删除|Delete|Remove|Erase|Uninstall|Clear data|Pay|付款|支付", RegexOption.IGNORE_CASE)
    private val DANGER_ARGS = Regex("\"kind\"\\s*:\\s*\"(?:media_delete|sms_delete|contact_delete|calendar_delete|call_log_delete)\"|\"op\"\\s*:\\s*\"(?:uninstall|clear_data)\"")

    fun isDestructive(action: TraceAction?, elementText: String?, argsJson: String?): Boolean {
        if (argsJson != null && DANGER_ARGS.containsMatchIn(argsJson)) return true
        if (elementText != null && DANGER_TEXT.containsMatchIn(elementText)) return true
        return false
    }
}

/**
 * 任务/阶段完成后的确定性快速索引生成,不依赖模型自觉调用 nav_build。
 * - 界面动作型轨迹:整理为页面 + 可回放宏(破坏性步骤不带实参、标 destructive);
 * - 数据接口型轨迹(如 media_delete):整理为操作索引 + 安全守卫,定位/删除用动态占位,不固化 media id。
 * 已由模型用 nav_build 整理过的运行不覆盖。
 */
object AutoNav {
    private val ID_RE = Regex("^[A-Za-z0-9._:-]{1,200}$")
    private val DATA_TOOLS = setOf("phone_data_read", "phone_data_write", "phone_system_command")

    fun build(
        runId: String,
        goalRaw: String,
        events: List<RunEvent>,
        state: NavGraphState,
        nowMs: Long,
        labelOf: (String) -> String = { it },
    ): BuildOutcome? {
        if (events.any { it is RunEvent.ToolResult && it.tool == "nav_build" }) return null
        val trace = TraceDeriver.derive(runId, events)
        val goal = TraceDeriver.normalizeGoal(goalRaw).ifBlank { trace.goal.ifBlank { "task" } }
        val targetId = trace.guessTargetId() ?: appCandidate(events) ?: fallbackTarget(trace) ?: return null
        val label = labelOf(targetId).takeIf { it.isNotBlank() && it != targetId }
        val uiSteps = trace.steps.filter { it.action != null }
        val dataSteps = trace.steps.filter { it.tool in DATA_TOOLS }
        if (uiSteps.isEmpty() && dataSteps.isEmpty()) return null
        if ((state.targets[targetId]?.navigations?.size ?: 0) >= NavBuild.MAX_NAVS_PER_TARGET) return null

        val quick = if (dataSteps.isNotEmpty()) quickOf(trace, targetId, label) else null
        val pageId = if (quick != null) "page-quick" else "page-entry"
        val elementTexts = if (quick != null) quick.steps.map { it.note }.filter { it.isNotBlank() }
        else uiSteps.mapNotNull { it.targetText }.distinct()
        val pages = listOf(PageNode(pageId, title = (label ?: goal).take(200), elementTexts = elementTexts.map { it.take(200) },
            mediaIds = trace.mediaIds.distinct().take(NavBuild.MAX_MEDIA_PER_NAV)))
        val edges = emptyList<EdgeNode>()
        val macro = if (quick != null) emptyList() else uiSteps.mapIndexed { i, s ->
            val destructive = NavRisk.isDestructive(s.action, s.targetText, s.argsJson)
            MacroStep(
                n = i + 1, action = s.action!!, elementText = s.targetText,
                argsJson = if (destructive) null else cleanArgs(s.argsJson),
                fromPage = pageId, toPage = pageId,
                verifyText = null,
                sourceMediaId = s.afterMediaId ?: s.shotMediaId ?: s.beforeMediaId,
                destructive = destructive,
            )
        }
        val relearn = NavIndex.relearnTarget(state, targetId, goal)
        val navId = relearn?.navId ?: newNavId(state)
        val record = NavigationRecord(
            navId = navId, targetId = targetId, goal = goal,
            title = (relearn?.title?.takeIf { it.isNotBlank() } ?: listOfNotNull(label, goal.take(60)).joinToString(" · ")).take(200),
            version = (relearn?.version ?: 0) + 1,
            createdAtMs = relearn?.createdAtMs ?: nowMs, updatedAtMs = nowMs,
            entryPageId = pageId, pages = pages, edges = edges, macro = macro,
            mediaIds = trace.mediaIds.distinct().take(NavBuild.MAX_MEDIA_PER_NAV),
            traceRunId = runId, stats = relearn?.stats ?: NavStats(), quick = quick,
        )
        val out = mutableListOf<GraphEvent>()
        if (state.targets[targetId] == null || (label != null && label != state.targets[targetId]?.label)) {
            out += TargetUpserted(nowMs, targetId, label ?: state.targets[targetId]?.label ?: targetId)
        }
        out += if (relearn != null) NavigationReplaced(nowMs, record) else NavigationAdded(nowMs, record)
        val diff = relearn?.let { NavDiffer.diff(it, record) }
        return BuildOutcome(out, navId, relearn != null, diff)
    }

    /** 从运行事件里取「候选 App」的第一个包名(开局按任务词匹配出来的)。 */
    private fun appCandidate(events: List<RunEvent>): String? =
        events.filterIsInstance<RunEvent.State>().firstOrNull { it.name == "app_candidates" }?.detail
            ?.split(",")?.map { it.trim() }?.firstOrNull { ID_RE.matches(it) && it.contains('.') }

    private fun fallbackTarget(trace: OperationTrace): String? =
        if (trace.steps.any { it.tool in DATA_TOOLS }) "phonedata" else null

    /** 数据接口型任务的快捷索引:进入 → 定位 → 执行 + 安全守卫。 */
    private fun quickOf(trace: OperationTrace, targetId: String, label: String?): QuickIndex? {
        val delete = trace.steps.firstOrNull { it.tool == "phone_data_write" && kindOf(it.argsJson) == "media_delete" }
        if (delete != null) {
            val where = label?.takeIf { it.isNotBlank() } ?: targetId
            val steps = listOf(
                QuickStep(1, "phone_launch_app", """{"package":"$targetId"}""",
                    "进入「$where」相册（截图相册位于 Pictures/Screenshots）", destructive = false),
                QuickStep(2, "phone_data_read", """{"kind":"media","type":"image","query":"screenshot","limit":20}""",
                    "定位最近一张截图：只保留截图（目录含 Screenshots 或文件名以 Screenshot/screenshot 开头），按修改时间取最新 1 张并记下 id、名称、目录", destructive = false),
                QuickStep(3, "phone_data_write", """{"kind":"media_delete","id":"{{step2.newestScreenshot.id}}"}""",
                    "执行删除：把 id 占位替换为第 2 步实际定位到的最新截图 id，只删这 1 个 id；删前核对名称与目录仍是截图且为最新", destructive = true),
            )
            val guard = QuickGuard(
                kind = "delete_newest_screenshot",
                singleItem = true,
                onlyScreenshot = true,
                maxDeleted = 1,
                instructions = "只可用于删除当时唯一最新的那张截图。执行前必须按第 2 步重新查询、在运行时解析当前最新截图（不得复用任何旧 media id、旧文件名或固定坐标）；调用工具时把 {{step2.newestScreenshot.id}} 替换为本次实际解析到的 id。若结果不是截图、命中不唯一或为空，立即停止并向用户确认。最多只允许删除 1 个 media id，禁止批量删除或删除全部截图/其他照片。",
            )
            return QuickIndex(entry = "打开相册「$where」（$targetId）→ 截图相册（Pictures/Screenshots）", steps = steps, guard = guard)
        }
        // 其他数据接口型任务:按轨迹整理成操作步骤(实参去一次值、写入类标破坏性且不固化 id)
        val steps = trace.steps.filter { it.tool in DATA_TOOLS && !(it.tool == "phone_data_read" && it.argsJson.isNullOrBlank()) }
            .take(20).mapIndexed { i, s ->
                val destructive = s.tool == "phone_data_write"
                QuickStep(i + 1, s.tool, if (destructive) cleanDataArgs(s.argsJson) else cleanArgs(s.argsJson),
                    s.targetText.orEmpty().ifBlank { s.tool }, destructive)
            }
        if (steps.isEmpty()) return null
        val guard = if (steps.any { it.destructive }) QuickGuard(
            kind = "irreversible_data_operation", singleItem = true, maxDeleted = 1,
            instructions = "包含不可逆写入：执行前重新读取现场并确认目标与用户要求完全一致；只操作明确命中的单个对象，不得扩大范围。",
        ) else null
        return QuickIndex(entry = "目标：${label ?: targetId}", steps = steps, guard = guard)
    }

    private fun kindOf(argsJson: String?): String? = obj(argsJson)?.let { (it["kind"] as? JsonPrimitive)?.contentOrNull }

    private fun obj(argsJson: String?): JsonObject? =
        argsJson?.takeIf { it.isNotBlank() }?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }

    /** 剥掉一次性的读屏参数,保留可复用业务参数。 */
    private fun cleanArgs(argsJson: String?): String? {
        val o = obj(argsJson) ?: return null
        val kept = JsonObject(o.filterKeys { it !in setOf("ref", "snapshotId", "reason") })
        return kept.takeIf { it.isNotEmpty() }?.toString()
    }

    /** 写入类数据动作的参数模板:去 reason,把具体 id 换成动态占位,不固化一次值。 */
    private fun cleanDataArgs(argsJson: String?): String? {
        val o = obj(argsJson) ?: return null
        val kept = o.filterKeys { it !in setOf("reason") }.mapValues { (k, v) ->
            if (k == "id" && v is JsonPrimitive && v.isString) JsonPrimitive("{{resolved.id}}") else v
        }
        return JsonObject(kept).takeIf { it.isNotEmpty() }?.toString()
    }

    private fun newNavId(state: NavGraphState): String {
        val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
        while (true) {
            val id = "nav-" + (1..6).map { alphabet[kotlin.random.Random.nextInt(alphabet.length)] }.joinToString("")
            if (id !in state.navigations) return id
        }
    }
}
