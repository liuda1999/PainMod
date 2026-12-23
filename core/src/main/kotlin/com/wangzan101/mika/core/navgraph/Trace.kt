package com.wangzan101.mika.core.navgraph

import com.wangzan101.mika.core.run.record.RunEvent

/**
 * 运行记录事件 → 操作轨迹。只整理事实(哪步做了什么动作、前后画面、在哪里),不解析界面。
 * 画面在哪一步:task_playback 的前后帧最准,没有时用 tool_result 的截图;place 沿着步骤向后传
 * (界面没换就不换地方),来源是 media 事件与读屏观察。
 */
object TraceDeriver {
    /** 观察原文的保留长度;轨迹里只是提示,完整原文仍在运行记录里。 */
    const val READ_CLIP = 600
    /** 轨迹 goal 的最大长度:对话任务里 goal 是整条用户消息(常带引用长文),不归一化会原样进轨迹和导航。 */
    const val GOAL_MAX = 120

    /** goal 归一化:取第一行、压缩空白,超长截断加省略号。 */
    fun normalizeGoal(raw: String): String {
        val first = raw.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return ""
        val collapsed = first.replace(Regex("\\s+"), " ")
        return if (collapsed.length <= GOAL_MAX) collapsed else collapsed.take(GOAL_MAX - 1).trimEnd() + "…"
    }

    /** 工具名 → 动作;读屏与查列表不在表里(action 为 null)。 */
    private val ACTIONS: Map<String, TraceAction> = mapOf(
        "phone_tap" to TraceAction.tap,
        "phone_type_text" to TraceAction.input,
        "phone_clear_text" to TraceAction.input,
        "phone_scroll" to TraceAction.scroll,
        "phone_swipe" to TraceAction.swipe,
        "phone_gesture" to TraceAction.swipe,
        "phone_back" to TraceAction.back,
        "phone_press_key" to TraceAction.press_key,
        "phone_launch_app" to TraceAction.launch_app,
        "phone_open_link" to TraceAction.open_link,
        "web_navigate" to TraceAction.open_link,
        "wait" to TraceAction.wait,
    )

    private class Raw {
        var tool: String? = null
        var targetText: String? = null
        var argsJson: String? = null
        var effective: Boolean? = null
        var succeeded: Boolean = true
        var before: Int? = null
        var after: Int? = null
        var shot: Int? = null
        var mark: String? = null
        var read: String? = null
    }

    fun derive(runId: String, events: List<RunEvent>): OperationTrace {
        var goal = ""
        var startedAt = 0L
        var endedAt: Long? = null
        val mediaPlace = HashMap<Int, String>()
        val rows = HashMap<Int, Raw>()
        var lastPlace: String? = null
        fun row(step: Int) = rows.getOrPut(step) { Raw() }
        for (e in events) when (e) {
            is RunEvent.TaskStarted -> { goal = normalizeGoal(e.goal); startedAt = e.atMs }
            is RunEvent.TaskEnded -> endedAt = e.atMs
            is RunEvent.Media -> e.place?.let { mediaPlace[e.mediaId] = it }
            is RunEvent.Observed -> {
                val r = row(e.step)
                if (r.read == null && e.text.isNotBlank()) r.read = e.text.take(READ_CLIP)
                e.place?.let { lastPlace = RunEvent.placeLabel(it) ?: lastPlace }
            }
            is RunEvent.ModelReply -> if (e.acted) {
                val r = row(e.step)
                if (r.tool == null) r.tool = e.tool
                // 数据接口型工具(phone_data_read/write 等)没有 ActionTarget,参数取自模型这一轮的实际调用
                if (r.argsJson == null && !e.argsJson.isNullOrBlank()) r.argsJson = e.argsJson
            }
            is RunEvent.ToolResult -> {
                val r = row(e.step)
                r.tool = e.tool
                e.screenshotId?.let { r.shot = it }
            }
            is RunEvent.TaskPlayback -> {
                val r = row(e.step)
                r.tool = e.tool
                r.succeeded = e.succeeded
                e.beforeId?.let { r.before = it }
                e.afterId?.let { r.after = it }
                e.mark?.let { r.mark = it.kind }
            }
            is RunEvent.ActionTarget -> {
                val r = row(e.step)
                if (r.argsJson == null) r.argsJson = e.argsJson
                r.effective = e.effective
                e.target?.name?.takeIf { it.isNotBlank() }?.let { r.targetText = it.take(200) }
            }
            else -> {}
        }
        val steps = rows.keys.sorted().mapNotNull { n ->
            val r = rows[n] ?: return@mapNotNull null
            val tool = r.tool ?: return@mapNotNull null
            val place = mediaPlace[r.after ?: r.before ?: r.shot] ?: lastPlace
            if (r.after != null || r.before != null || r.shot != null) place?.let { lastPlace = it }
            TraceStep(
                step = n, tool = tool,
                action = ACTIONS[tool] ?: r.mark?.let { m -> if (m == "tap") TraceAction.tap else if (m == "swipe") TraceAction.swipe else TraceAction.other },
                targetText = r.targetText, argsJson = r.argsJson, effective = r.effective, succeeded = r.succeeded,
                beforeMediaId = r.before, afterMediaId = r.after, shotMediaId = r.shot,
                place = place, readText = r.read,
            )
        }
        return OperationTrace(runId = runId, goal = goal, startedAtMs = startedAt, endedAtMs = endedAt, steps = steps)
    }
}
