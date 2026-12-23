package com.wangzan101.mika.core.materials

import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.Args
import com.wangzan101.mika.core.tool.Concurrency
import com.wangzan101.mika.core.tool.Risk
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolDef
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.tool.fail
import com.wangzan101.mika.core.tool.int
import com.wangzan101.mika.core.tool.ok
import com.wangzan101.mika.core.tool.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val MATERIAL_SEARCH = "material_search"
const val MATERIAL_READ = "material_read"
const val MATERIAL_SAVE = "material_save"

/**
 * 共享材料库的工具:检索存档、读原文、主动存档。材料包括用户在任一对话里发来的长文/报告(应用收到就自动存档),
 * 以及任务/前台用 material_save 存下的重要内容。只在给了 [MaterialLibrary] 时提供。
 */
internal object MaterialSearchTool : AgentTool {
    override val verb = Verb.MaterialSearch
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef(
        MATERIAL_SEARCH,
        Prompts.tool(MATERIAL_SEARCH),
        mapOf(
            "query" to str("What to look for: words from the title, topic or content (for example a report name or a key phrase). Leave out to list the most recent materials."),
            "days" to int("Only materials archived within the last N days (1-3650). Leave out for any time.", 1, 3650),
            "limit" to int("At most how many materials to return (1-30, default 10).", 1, 30),
        ),
        emptyList(),
    )

    override fun available(ctx: ToolContext) = ctx.config.materials != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val library = ctx.config.materials!!
        val query = a.str("query", max = 300)?.trim()?.takeIf { it.isNotEmpty() }
        val days = a.int("days", 1, 3650)
        val limit = a.int("limit", 1, 30) ?: 10
        val now = System.currentTimeMillis()
        val since = days?.let { now - it * DAY_MS }
        val hits = library.search(query = query, sinceMs = since, limit = limit)
        return ok {
            if (query != null) put("query", query)
            put("count", hits.size)
            put("materials", JsonArray(hits.map { briefJson(it) }))
            if (hits.isEmpty()) put("message", "no archived material matches; nothing has been stored for this search")
        }
    }
}

internal object MaterialReadTool : AgentTool {
    override val verb = Verb.MaterialRead
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef(
        MATERIAL_READ,
        Prompts.tool(MATERIAL_READ, "page" to PAGE_CHARS),
        mapOf(
            "id" to str("Material id from material_search (or from the archive receipt in the conversation), e.g. mat-abc123."),
            "offset" to int("Character to start reading from (default 0; take nextOffset from the previous call to read on).", 0),
        ),
        listOf("id"),
    )

    override fun available(ctx: ToolContext) = ctx.config.materials != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val id = a.str("id", max = 100)!!.trim()
        val offset = a.int("offset", 0, Int.MAX_VALUE) ?: 0
        val read = ctx.config.materials!!.read(id, offset, PAGE_CHARS)
            ?: return fail("material_not_found", "no archived material with id $id; list them with material_search", recoverable = true)
        return ok {
            put("id", read.brief.id); put("title", read.brief.title)
            put("offset", read.offset); put("totalChars", read.totalChars)
            put("text", read.text)
            read.nextOffset?.let { put("nextOffset", it) }
        }
    }
}

internal object MaterialSaveTool : AgentTool {
    override val verb = Verb.MaterialSave
    /** 只写 PainMod 自己的材料存档(和 memory_save 一样不动外部世界),不算对外写操作。 */
    override val risk = Risk.Read
    override val concurrency = Concurrency.Serial
    override val def = ToolDef(
        MATERIAL_SAVE,
        Prompts.tool(MATERIAL_SAVE),
        mapOf(
            "content" to str("The full material text to archive (a report, a summary the user asked to keep, notes worth reusing)."),
            "title" to str("Optional short title; when left out the first line of the content is used."),
        ),
        listOf("content"),
    )

    override fun available(ctx: ToolContext) = ctx.config.materials != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val content = a.str("content", max = MAX_MATERIAL_CHARS)!!
        if (content.trim().isEmpty()) return fail("material_empty", "content is blank, nothing to archive")
        val title = a.str("title", max = 120)?.trim()?.takeIf { it.isNotEmpty() }
        val outcome = ctx.config.materials!!.save(content, title, ctx.config.conversationId)
        return ok {
            put("id", outcome.material.id); put("title", outcome.material.title)
            put("chars", outcome.material.chars)
            put("deduped", outcome.deduped)
            put("message", if (outcome.deduped) "the same content was already archived; this is the existing material" else "archived; any conversation can find it with material_search")
        }
    }
}

internal object MaterialGroup {
    val tools: List<AgentTool> = listOf(MaterialSearchTool, MaterialReadTool, MaterialSaveTool)
}

const val MAX_MATERIAL_CHARS = 200_000
const val PAGE_CHARS = 4_000
private const val DAY_MS = 24L * 60 * 60 * 1000

internal fun briefJson(m: MaterialBrief) = buildJsonObject {
    put("id", m.id); put("title", m.title); put("summary", m.summary)
    put("tags", JsonArray(m.tags.map { kotlinx.serialization.json.JsonPrimitive(it) }))
    put("createdAtMs", m.createdAtMs); put("chars", m.chars)
    m.sourceConversationId?.let { put("sourceConversationId", it) }
}
