package com.wangzan101.mika.core.navgraph

import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.Args
import com.wangzan101.mika.core.tool.Concurrency
import com.wangzan101.mika.core.tool.Risk
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolDef
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.tool.bool
import com.wangzan101.mika.core.tool.fail
import com.wangzan101.mika.core.tool.int
import com.wangzan101.mika.core.tool.obj
import com.wangzan101.mika.core.tool.ok
import com.wangzan101.mika.core.tool.okObj
import com.wangzan101.mika.core.tool.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put

private const val NAV_VIEW_MAX = 6

/** 看一次运行的操作轨迹:做一步、记一步的事实(动作、前后画面、在哪)。 */
internal object NavTrace : AgentTool {
    override val verb = Verb.NavTrace
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("nav_trace", Prompts.tool("nav_trace"))

    override fun available(ctx: ToolContext) = navBase(ctx) != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val (store, records, runId) = navBase(ctx) ?: return fail("nav_unavailable", "navigation store or run records are unavailable", recoverable = false)
        return traceResult(store, records, runId, extra = null)
    }
}

/** 回看轨迹里的截图:三阶段整理要在画面上做,凭空猜不算。 */
internal object NavViewScreens : AgentTool {
    override val verb = Verb.NavViewScreens
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("nav_view_screens", Prompts.tool("nav_view_screens"),
        mapOf(
            "ids" to buildJsonObject {
                put("type", "array"); put("description", "1-$NAV_VIEW_MAX screenshot ids from nav_trace.")
                put("minItems", 1); put("maxItems", NAV_VIEW_MAX)
                put("items", buildJsonObject { put("type", "integer"); put("minimum", 1) })
            },
            "runId" to str("Leave out for this run's screenshots; pass the runId stored on a navigation when re-looking at it."),
        ), listOf("ids"))

    override fun available(ctx: ToolContext) = navBase(ctx) != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val (_, records, defaultRun) = navBase(ctx) ?: return fail("nav_unavailable", "navigation store or run records are unavailable", recoverable = false)
        val runId = a.str("runId", max = 100) ?: defaultRun
        val ids = a.intList("ids", 1, NAV_VIEW_MAX)!!.distinct()
        val found = ids.mapNotNull { id -> records.media(runId, id)?.let { Triple(id, it, true) } }
        val missing = ids.filter { id -> found.none { it.first == id } }
        val content = buildJsonObject {
            put("ok", missing.isEmpty())
            put("screenshots", JsonArray(found.map { (id, _, _) -> buildJsonObject { put("id", id); put("imageAttached", true) } }))
            if (missing.isNotEmpty()) {
                put("missing", JsonArray(missing.map(::JsonPrimitive)))
                put("error", "screenshot_not_found")
                put("message", "these screenshots are not kept for this run (screens may be cleared); build from element texts instead")
                put("recoverable", true)
                put("counts_as_failure", false)
            }
        }
        return ToolExecution(content, images = found.map { it.second }, imageIds = found.map { it.first })
    }
}

/** 事后整理:先不带 navJson 拿轨迹,再看画面做三阶段解析,最后带 navJson 交产物入库。 */
internal object NavBuildTool : AgentTool {
    override val verb = Verb.NavBuild
    override val risk = Risk.Read
    override val concurrency = Concurrency.Serial
    override val def = ToolDef("nav_build", Prompts.tool("nav_build"),
        mapOf("navJson" to obj("Three-phase output: drafts, mergedPages, mergeIndex, design (fields follow the tool notes). Leave out to first receive this run's operation trace.")))

    override fun available(ctx: ToolContext) = navBase(ctx) != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val (store, records, runId) = navBase(ctx) ?: return fail("nav_unavailable", "navigation store or run records are unavailable", recoverable = false)
        val trace = TraceDeriver.derive(runId, records.events(runId))
        // navJson 容错:除了对象,也接受「JSON 字符串」(模型常把 JSON 塞成字符串);解析失败把带位置的信息带回去
        val rawNav = a.o["navJson"]
        val navJson: JsonObject? = when {
            rawNav == null || rawNav is JsonNull -> null
            rawNav is JsonObject -> rawNav
            rawNav is JsonPrimitive && rawNav.isString -> {
                val parsed = try {
                    NavJson.parseToJsonElement(rawNav.content)
                } catch (e: Exception) {
                    return fail("nav_json_syntax", "navJson is a string but not valid JSON: ${e.message?.take(400)}. Fix the syntax (the offset points to the bad token) and resubmit.", recoverable = true)
                }
                parsed as? JsonObject
                    ?: return fail("nav_json_invalid", "navJson must be a JSON object; got ${jsonKind(parsed)}. Pass the three-phase object directly.", recoverable = true)
            }
            else -> return fail("nav_json_invalid", "navJson must be a JSON object; got ${jsonKind(rawNav)}. Pass the three-phase object directly (fields are listed in the tool notes).", recoverable = true)
        }
        if (navJson == null) return traceResult(store, records, runId,
            extra = "You are organizing THIS run. Study the screenshots with nav_view_screens first, then submit navJson.")
        val sub = try {
            NavJson.decodeFromJsonElement(NavSubmission.serializer(), navJson)
        } catch (e: Exception) {
            return fail("nav_json_invalid", "navJson doesn't match the submission schema: ${e.message?.take(400)}", recoverable = true)
        }
        val problems = NavBuild.validate(sub, trace)
        if (problems.isNotEmpty()) {
            return fail("nav_invalid", "the submission breaks the rules, fix and resubmit:\n- " + problems.joinToString("\n- "), recoverable = true)
        }
        val hashOf = store.decoder?.let { dec -> { bytes: ByteArray -> dec.gray(bytes)?.let(DHash::hash) } }
        val mediaOf: (suspend (String) -> ByteArray?) = { id -> id.toIntOrNull()?.let { records.media(runId, it) } }
        val outcome = try {
            NavBuild.build(sub, trace, store.state(), System.currentTimeMillis(), hashOf, mediaOf)
        } catch (e: NavBuild.Invalid) {
            return fail("nav_invalid", e.message ?: "invalid", recoverable = true)
        }
        if (!store.appendAll(outcome.events)) return fail("nav_store_failed", "could not write the navigation store; try again", recoverable = true)
        return okObj {
            put("navId", outcome.navId); put("targetId", sub.targetId ?: trace.guessTargetId())
            put("replaced", outcome.replaced)
            put("version", store.state().navigations[outcome.navId]?.version ?: 1)
            outcome.diff?.let { put("diff", it.toString()); if (!it.changed) put("diffNote", "no structural change; same navigation updated in place") }
            put("message", "stored; replay later with nav_match + nav_replay_plan and report steps with nav_report_step")
        }.let { ToolExecution(it, committed = true) }
    }
}

/** 意图 → 目标(先类后事的第一级)。 */
internal object NavResolve : AgentTool {
    override val verb = Verb.NavResolve
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("nav_resolve", Prompts.tool("nav_resolve"),
        mapOf("intent" to str("What the user wants to do, in their words."),), listOf("intent"))

    override fun available(ctx: ToolContext) = ctx.config.navGraph != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val intent = a.str("intent", max = 300)!!
        val state = ctx.config.navGraph!!.state()
        val hits = NavIndex.resolveTargets(state, intent)
        return ok {
            put("targets", JsonArray(hits.map { (t, score) ->
                val navs = state.byTarget(t.targetId)
                buildJsonObject {
                    put("targetId", t.targetId); put("label", t.label); put("score", round2(score))
                    put("navigations", navs.size)
                    navs.firstOrNull()?.let {
                        put("bestGoal", it.goal); put("bestNavId", it.navId); put("lane", NavIndex.lane(it.stats).name)
                    }
                }
            }))
            if (hits.isEmpty()) put("message", "no navigation for anything like this yet; do the task the normal way and organize it with nav_build afterwards")
        }
    }
}

/** 类内清单:一个目标下的全部导航。 */
internal object NavListNavigations : AgentTool {
    override val verb = Verb.NavListNavigations
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("nav_list_navigations", Prompts.tool("nav_list_navigations"),
        mapOf("targetId" to str("The target (package name or web:domain) returned by nav_resolve or nav_build.")), listOf("targetId"))

    override fun available(ctx: ToolContext) = ctx.config.navGraph != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val targetId = a.str("targetId", max = 200)!!
        val state = ctx.config.navGraph!!.state()
        val target = state.targets[targetId] ?: return fail("target_not_found", "no such target; list them with nav_targets", recoverable = true)
        return ok {
            put("targetId", targetId); put("label", target.label)
            put("navigations", JsonArray(state.byTarget(targetId).map(::briefJson)))
        }
    }
}

/** 类内选事:一条导航 + 车道判定。 */
internal object NavMatch : AgentTool {
    override val verb = Verb.NavMatch
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("nav_match", Prompts.tool("nav_match"),
        mapOf(
            "intent" to str("What the user wants to do, in their words."),
            "targetId" to str("The target this task belongs to (from nav_resolve or the app you are in)."),
        ), listOf("intent", "targetId"))

    override fun available(ctx: ToolContext) = ctx.config.navGraph != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val intent = a.str("intent", max = 300)!!
        val targetId = a.str("targetId", max = 200)!!
        val state = ctx.config.navGraph!!.state()
        if (state.targets[targetId] == null) return fail("target_not_found", "no such target; try nav_resolve with the intent first", recoverable = true)
        val best = NavIndex.matchNavigation(state, targetId, intent)
            ?: return fail("no_match", "no stored navigation matches this intent in $targetId (score below ${NavIndex.MIN_MATCH_SCORE}); do the task the normal way, then organize it with nav_build", recoverable = false)
        val (nav, score) = best
        return ok {
            put("targetId", targetId); put("score", round2(score)); briefJson(nav).forEach { (k, v) -> put(k, v) }
        }
    }
}

/** 回放计划:智能体拿它用现有动作工具逐步执行、逐步核对。 */
internal object NavReplayPlan : AgentTool {
    override val verb = Verb.NavReplayPlan
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("nav_replay_plan", Prompts.tool("nav_replay_plan"),
        mapOf("navId" to str("Exact id from nav_match or nav_list_navigations. Never guess an id.")), listOf("navId"))

    override fun available(ctx: ToolContext) = ctx.config.navGraph != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val navId = a.str("navId", max = 100)!!
        val record = ctx.config.navGraph!!.state().navigations[navId]
            ?: return fail("nav_not_found", "no such navigation; pick one with nav_match", recoverable = true)
        val lane = ReuseRouter.laneOf(record)
        val quick = record.quick
        val destructive = ReuseRouter.isDestructive(record)
        return ok {
            put("navId", navId); put("targetId", record.targetId); put("goal", record.goal)
            put("lane", lane.name); put("entryPageId", record.entryPageId)
            put("conf", round2(record.stats.conf))
            if (destructive) put("destructive", true)
            if (record.stats.stale) put("staleNote", "the interface changed since this was stored; verify every step, and after succeeding rebuild it with nav_build to clear the stale mark")
            if (quick != null) {
                put("kind", "quick"); put("entry", quick.entry)
                put("steps", JsonArray(quick.steps.map { s ->
                    buildJsonObject {
                        put("n", s.n); put("tool", s.tool)
                        s.argsJson?.let { put("args", it) }
                        if (s.note.isNotBlank()) put("note", s.note)
                        if (s.destructive) put("destructive", true)
                    }
                }))
                quick.guard?.let { g ->
                    put("guard", buildJsonObject {
                        put("kind", g.kind); put("singleItem", g.singleItem); put("onlyScreenshot", g.onlyScreenshot)
                        put("maxDeleted", g.maxDeleted); put("instructions", g.instructions)
                    })
                }
            } else {
                put("steps", JsonArray(ReuseRouter.planSteps(record).map { s ->
                    buildJsonObject {
                        put("n", s.n); put("action", s.action.name)
                        s.elementText?.let { put("elementText", it) }
                        // 不可逆步骤不给实参:必须在真实界面上重新定位并核对
                        if (s.destructive) put("destructive", true) else s.argsJson?.let { put("args", it) }
                        s.toPage?.let { put("arrivePage", it) }
                        s.verifyText?.let { put("verifyText", it) }
                        s.sourceMediaId?.let { put("sourceScreenshot", it) }
                    }
                }))
            }
            put("message", "run the steps with the phone tools; after each step report nav_report_step (final=true on the last one), and when a step does not match the real screen, stop and take over instead of forcing it" +
                if (quick?.guard != null) " Follow the guard strictly: re-resolve dynamic targets at runtime, never reuse stale ids or coordinates, and never widen the scope." else "")
        }
    }
}

/** 回放结果回写:边的置信度/热度、整趟成败与 stale。 */
internal object NavReportStep : AgentTool {
    override val verb = Verb.NavReportStep
    override val risk = Risk.Read
    override val concurrency = Concurrency.Serial
    override val def = ToolDef("nav_report_step", Prompts.tool("nav_report_step"),
        mapOf(
            "navId" to str("The navigation being replayed."),
            "step" to int("Which plan step this report is about (1 = first).", 1, Int.MAX_VALUE),
            "ok" to bool("Whether the step landed as the plan expected."),
            "final" to bool("True when this report closes the whole replay (the last step, or you gave up)."),
            "note" to str("Optional, up to 300 characters: what differed on the real screen."),
        ), listOf("navId", "step", "ok"))

    override fun available(ctx: ToolContext) = ctx.config.navGraph != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val navId = a.str("navId", max = 100)!!
        val step = a.int("step", 1, Int.MAX_VALUE)!!
        val ok = a.bool("ok", true)
        val final = a.bool("final", false)
        val note = a.str("note", max = 300)
        val store = ctx.config.navGraph!!
        val record = store.state().navigations[navId] ?: return fail("nav_not_found", "no such navigation", recoverable = true)
        // 步号是回放计划(nav_replay_plan 的 n)的编号;不存在的步骤号直接拒,不静默接受
        val count = ReuseRouter.planStepCount(record)
        if (step !in 1..count) {
            return fail("step_not_found", "step $step is out of range: this navigation's replay plan has $count step(s), numbered from 1 (see nav_replay_plan)", recoverable = true)
        }
        if (!store.append(ReuseRouter.reportEvent(System.currentTimeMillis(), navId, step, ok, final, note))) {
            return fail("nav_store_failed", "could not write the report; try again", recoverable = true)
        }
        val stats = store.state().navigations.getValue(navId).stats
        return okObj {
            put("navId", navId)
            put("conf", round2(stats.conf)); put("heat", stats.heat)
            put("stale", stats.stale); put("consecutiveFailRuns", stats.consecutiveFailRuns)
            if (stats.stale) put("message", "two failed replays in a row; this navigation is stale — next time re-learn it (do the task, then nav_build)")
        }.let { ToolExecution(it, committed = true) }
    }
}

/** 目标目录。 */
internal object NavTargets : AgentTool {
    override val verb = Verb.NavTargets
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("nav_targets", Prompts.tool("nav_targets"))

    override fun available(ctx: ToolContext) = ctx.config.navGraph != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val state = ctx.config.navGraph!!.state()
        return ok {
            put("targets", JsonArray(state.targets.values.sortedByDescending { it.createdAtMs }.map { t ->
                val navs = state.byTarget(t.targetId)
                buildJsonObject {
                    put("targetId", t.targetId); put("label", t.label); put("navigations", navs.size)
                    put("totalHeat", navs.sumOf { it.stats.heat })
                    put("createdAtMs", t.createdAtMs)
                    navs.mapNotNull { it.stats.lastUsedAtMs }.maxOrNull()?.let { put("lastUsedAtMs", it) }
                }
            }))
            if (state.targets.isEmpty()) put("message", "no navigations stored yet")
        }
    }
}

/** 删除一条导航或整个目标。 */
internal object NavDelete : AgentTool {
    override val verb = Verb.NavDelete
    override val risk = Risk.Read
    override val concurrency = Concurrency.Serial
    override val def = ToolDef("nav_delete", Prompts.tool("nav_delete"),
        mapOf(
            "navId" to str("One navigation to delete."),
            "targetId" to str("A whole target and all its navigations."),
        ))

    override fun available(ctx: ToolContext) = ctx.config.navGraph != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val navId = a.str("navId", max = 100)
        val targetId = a.str("targetId", max = 200)
        if ((navId == null) == (targetId == null)) return fail("invalid_arguments", "pass exactly one of navId or targetId", recoverable = true)
        val store = ctx.config.navGraph!!
        val state = store.state()
        val event = when {
            navId != null -> {
                if (navId !in state.navigations) return fail("nav_not_found", "no such navigation", recoverable = true)
                NavigationDeleted(System.currentTimeMillis(), navId)
            }
            else -> {
                if (targetId !in state.targets) return fail("target_not_found", "no such target", recoverable = true)
                TargetDeleted(System.currentTimeMillis(), targetId!!)
            }
        }
        if (!store.append(event)) return fail("nav_store_failed", "could not write the deletion; try again", recoverable = true)
        return okObj {
            put("deleted", navId ?: targetId!!)
            put("message", "deleted")
        }.let { ToolExecution(it, committed = true) }
    }
}

/** 通用工具组:截图导航图的事后整理与复用(目标目录、轨迹整理、匹配、回放计划、结果回写)。 */
internal object NavGroup {
    val tools: List<AgentTool> = listOf(
        NavResolve, NavListNavigations, NavMatch, NavReplayPlan, NavReportStep, NavTargets, NavDelete,
        NavTrace, NavViewScreens, NavBuildTool,
    )
}

/** nav 工具共用的端口;缺一样就整个不提供(轨迹类工具没有运行记录没法干活)。 */
private fun navBase(ctx: ToolContext): Triple<NavGraphStore, com.wangzan101.mika.core.run.record.RunRecords, String>? {
    val store = ctx.config.navGraph ?: return null
    val records = ctx.config.runRecords ?: return null
    // 本次运行记录(RunStore 目录编号);没带时退回 RunSpec.id(单测里的假记录用它当键)
    val runId = ctx.config.runSpec?.recordId ?: ctx.config.runSpec?.id?.value ?: return null
    return Triple(store, records, runId)
}

private suspend fun traceResult(store: NavGraphStore, records: com.wangzan101.mika.core.run.record.RunRecords, runId: String, extra: String?): ToolExecution {
    val trace = TraceDeriver.derive(runId, records.events(runId))
    val targetId = trace.guessTargetId()
    return ok {
        put("runId", runId); put("goal", trace.goal)
        targetId?.let { put("targetId", it) }
        put("screenshots", JsonArray(trace.mediaIds.map(::JsonPrimitive)))
        put("steps", JsonArray(trace.steps.map { s ->
            buildJsonObject {
                put("step", s.step); put("tool", s.tool)
                s.action?.let { put("action", it.name) }
                s.targetText?.let { put("target", it) }
                val media = listOfNotNull(s.beforeMediaId, s.afterMediaId, s.shotMediaId)
                if (media.isNotEmpty()) put("screens", JsonArray(media.map(::JsonPrimitive)))
                s.place?.let { put("place", it) }
                s.readText?.let { put("read", it) }
            }
        }))
        targetId?.let { t ->
            val navs = store.state().byTarget(t)
            if (navs.isNotEmpty()) {
                put("existingNavigations", JsonArray(navs.map { n ->
                    buildJsonObject {
                        put("navId", n.navId); put("goal", n.goal); put("version", n.version)
                        put("stale", n.stats.stale); put("lane", NavIndex.lane(n.stats).name)
                    }
                }))
            }
        }
        var note = "actions are the path to store; read steps carry the screenshots of the screens along it. Split screens into target regions (the elements this task used, modeled per element) and other regions (one aggregate bbox placeholder, no details), merge across screenshots, then submit drafts+mergedPages+design via nav_build."
        if (extra != null) note = "$extra $note"
        put("note", note)
    }
}

private fun briefJson(n: NavigationRecord) = buildJsonObject {
    put("navId", n.navId); put("goal", n.goal)
    if (n.title.isNotBlank()) put("title", n.title)
    if (n.quick != null) { put("kind", "quick"); put("entry", n.quick.entry) }
    put("version", n.version); put("pages", n.pages.size); put("steps", n.quick?.steps?.size ?: n.macro.size)
    put("conf", round2(n.stats.conf)); put("heat", n.stats.heat)
    put("stale", n.stats.stale); put("lane", NavIndex.lane(n.stats).name)
    if (ReuseRouter.isDestructive(n)) put("destructive", true)
    put("createdAtMs", n.createdAtMs); put("updatedAtMs", n.updatedAtMs)
    n.stats.lastUsedAtMs?.let { put("lastUsedAtMs", it) }
}

private fun jsonKind(el: JsonElement): String = when (el) {
    is JsonObject -> "an object"
    is JsonArray -> "an array"
    is JsonNull -> "null"
    is JsonPrimitive -> if (el.isString) "a string" else "a number or boolean"
}

private fun round2(v: Double) = Math.round(v * 100.0) / 100.0
