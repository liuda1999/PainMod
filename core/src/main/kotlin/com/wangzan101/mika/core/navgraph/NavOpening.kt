package com.wangzan101.mika.core.navgraph

import com.wangzan101.mika.core.prompt.Feedback
import java.util.Locale

/**
 * 开局快捷导航钩子:不依赖大模型自觉,任务第一次模型调用前由代码按任务原话确定性匹配已存导航;
 * 命中(分数过 [NavIndex.MIN_MATCH_SCORE])就给出一段可直接进上下文的回放计划说明,不命中返回 null。
 * 只看字面与使用情况,不调模型;匹配/读盘出任何问题都按未命中处理,不影响任务。
 */
object NavOpening {
    /** 注入说明的来源标签(进上下文给模型看的那条 notice)。 */
    const val SOURCE = "nav_opening"

    data class Hit(val record: NavigationRecord, val target: TargetEntry, val score: Double, val lane: Lane)

    /** 按任务原话在目标目录里挑一个最合适且有把握的导航;没有返回 null。 */
    fun find(state: NavGraphState, task: String): Hit? {
        val intent = task.trim()
        if (intent.isEmpty()) return null
        for ((target, _) in NavIndex.resolveTargets(state, intent, limit = 3)) {
            val matched = NavIndex.matchNavigation(state, target.targetId, intent) ?: continue
            val (record, score) = matched
            return Hit(record, target, score, NavIndex.lane(record.stats))
        }
        return null
    }

    /** 给模型的开局说明文本:导航是谁、什么车道、逐步计划、怎么回报与何时放弃。 */
    fun text(hit: Hit): String {
        val r = hit.record
        val quick = r.quick
        val steps = if (quick != null) quick.steps.joinToString("\n") { quickStepLine(it) }
        else ReuseRouter.planSteps(r).joinToString("\n") { stepLine(it) }
        val warn = if (r.stats.stale) Feedback["nav.opening_stale"] else ""
        val base = Feedback.format(
            "nav.opening",
            "nav_id" to r.navId,
            "lane" to hit.lane.name,
            "conf" to String.format(Locale.US, "%.2f", r.stats.conf),
            "target" to hit.target.label.ifBlank { hit.target.targetId },
            "goal" to r.goal,
            "steps" to steps.ifEmpty { "(no steps stored)" },
            "warn" to warn,
        )
        val extra = buildString {
            if (quick != null) {
                if (quick.entry.isNotBlank()) append("\nEntry: ").append(quick.entry)
                val guard = quick.guard
                if (guard != null) {
                    append("\nGuard (").append(guard.kind).append("): ").append(guard.instructions)
                    if (guard.singleItem) append(" [single item only; max deleted=").append(guard.maxDeleted).append("]")
                }
            }
            if (ReuseRouter.isDestructive(r)) {
                append("\nSAFETY: this navigation contains irreversible steps — stored arguments are withheld. ")
                append("Re-locate the exact target on the real screen and verify it matches the user's request before acting; ")
                append("if the screen or target item differs, stop and do the task normally instead of forcing the stored path.")
            }
        }
        return base + extra
    }

    /** 一步计划的一行说明(和 nav_replay_plan 给的步骤同源)。 */
    fun stepLine(s: MacroStep): String = buildString {
        append(s.n).append(". ").append(s.action.name)
        s.elementText?.let { append(" 「").append(it).append("」") }
        if (s.destructive) {
            append(" [irreversible: re-locate and verify target; args withheld]")
        } else {
            s.argsJson?.let { append(" args=").append(it) }
        }
        s.verifyText?.let { append(" → verify \"").append(it).append("\"") }
    }

    private fun quickStepLine(s: QuickStep): String = buildString {
        append(s.n).append(". ").append(s.tool)
        s.argsJson?.let { append(" args=").append(it) }
        if (s.note.isNotBlank()) append(" — ").append(s.note)
        if (s.destructive) append(" [irreversible]")
    }

    /** 进运行记录的一行摘要(不进上下文)。 */
    fun traceDetail(hit: Hit): String = String.format(Locale.US, "%s %s %.2f", hit.record.navId, hit.lane.name, hit.score)
}
