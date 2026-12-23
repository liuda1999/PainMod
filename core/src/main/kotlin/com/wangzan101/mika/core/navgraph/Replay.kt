package com.wangzan101.mika.core.navgraph

import com.wangzan101.mika.core.tool.PACKAGE_NAME_RE

/**
 * 复用层:从一条导航生成回放计划(宏的展开),执行主体是智能体——计划给到步,每步带核对提示与来源画面,
 * 智能体用现有的动作工具逐步执行、逐步核对,再用 nav_report_step 把结果写回边上的置信度与热度。
 */
object ReuseRouter {
    /** 一次回放最多展开的步数(导航容量上限之内的保险)。 */
    const val MAX_PLAN_STEPS = 60

    /** 车道判定(见 [NavIndex.lane])下的复用入口说明;计划本身一样,差别在执行与验证的松紧。 */
    fun laneOf(r: NavigationRecord): Lane = NavIndex.lane(r.stats)

    /**
     * 回放计划:宏的每一步展开成可执行的说明;目标 id 是包名时第一步是打开 App(宏里通常没有这一步——
     * 入口页之前的打开动作不构成页面跳转)。破坏性步骤按 [NavRisk] 标记,且不携带可用实参。
     */
    fun planSteps(r: NavigationRecord): List<MacroStep> {
        val launch = if (PACKAGE_NAME_RE.matches(r.targetId)) listOf(
            MacroStep(n = 1, action = TraceAction.launch_app, argsJson = """{"package":"${r.targetId}"}""",
                fromPage = "", toPage = r.entryPageId)
        ) else emptyList()
        val rest = r.macro.take(MAX_PLAN_STEPS)
        val steps = launch.mapIndexed { i, s -> s.copy(n = i + 1) } + rest.mapIndexed { i, s -> s.copy(n = i + launch.size + 1) }
        return steps.map { s ->
            val danger = s.destructive || NavRisk.isDestructive(s.action, s.elementText, s.argsJson)
            if (danger) s.copy(destructive = true, argsJson = null) else s
        }
    }

    /** 回放计划的步数:数据型快捷索引按 quick.steps 计,界面导航按展开后的宏计。 */
    fun planStepCount(r: NavigationRecord): Int = r.quick?.steps?.size?.takeIf { it > 0 } ?: planSteps(r).size

    /** 这条导航是否含不可逆步骤(界面宏或数据快捷索引任一)。 */
    fun isDestructive(r: NavigationRecord): Boolean =
        r.quick?.steps?.any { it.destructive } == true || planSteps(r).any { it.destructive }

    /** 逐步回报落到记录上(投影在 [project]/[applyReport];这里只给纯计算,供工具直接拼事件)。 */
    fun reportEvent(nowMs: Long, navId: String, step: Int, ok: Boolean, final: Boolean, note: String? = null) =
        ReplayReported(nowMs, navId, step, ok, final, note)
}
