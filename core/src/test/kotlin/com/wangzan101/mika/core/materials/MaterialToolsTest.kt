package com.wangzan101.mika.core.materials

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.tool.ActionPass
import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.tool.ToolDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MaterialToolsTest {
    private class FakeLibrary : MaterialLibrary {
        val items = mutableListOf<Pair<MaterialBrief, String>>()
        override fun search(query: String?, sinceMs: Long?, untilMs: Long?, limit: Int): List<MaterialBrief> =
            items.asSequence().map { it.first }.filter { m ->
                (sinceMs == null || m.createdAtMs >= sinceMs) && (untilMs == null || m.createdAtMs <= untilMs) &&
                    (query.isNullOrBlank() || query.lowercase().split(" ").all { w ->
                        w in m.title.lowercase() || w in m.summary.lowercase() || w in m.tags.joinToString(" ").lowercase() ||
                            w in (items.first { it.first.id == m.id }.second.lowercase())
                    })
            }.take(limit).toList()

        override fun read(id: String, offset: Int, maxChars: Int): MaterialRead? {
            val (brief, text) = items.firstOrNull { it.first.id == id } ?: return null
            val start = offset.coerceIn(0, text.length)
            val end = (start + maxChars).coerceAtMost(text.length)
            return MaterialRead(brief, start, text.length, text.substring(start, end), if (end < text.length) end else null)
        }

        override fun save(content: String, title: String?, sourceConversationId: String?): MaterialSaveOutcome {
            val clean = content.trim()
            items.firstOrNull { it.second == clean }?.let { return MaterialSaveOutcome(it.first, deduped = true) }
            val id = "mat-0${items.size + 1}"
            val brief = MaterialBrief(
                id = id, title = title ?: clean.lineSequence().first(), summary = clean.take(40),
                tags = listOf("报告", "导航"), createdAtMs = 1_000L + items.size, chars = clean.length, sourceConversationId = sourceConversationId,
            )
            items += brief to clean
            return MaterialSaveOutcome(brief, deduped = false)
        }
    }

    private fun dispatcher(lib: MaterialLibrary?) = toolDispatcher(FakeScreen(), materials = lib)

    private fun call(d: ToolDispatcher, name: String, args: String = "{}"): JsonObject = runBlocking {
        d.execute(Part.ToolCall("h", name, args), ActionPass())
    }.content

    @Test fun offeredOnlyWithALibrary() {
        val names = { d: ToolDispatcher -> d.definitions().map { it.name } }
        assertTrue(names(dispatcher(FakeLibrary())).containsAll(listOf("material_search", "material_read", "material_save")))
        assertFalse(names(dispatcher(null)).any { it.startsWith("material_") })
    }

    @Test fun saveSearchReadAndDedupe() {
        val lib = FakeLibrary()
        val d = dispatcher(lib)
        val text = "导航测试报告\n第一行正文，包含关键结论。\n" + "详细内容".repeat(1000)
        val saved = call(d, "material_save", """{"content": ${quote(text)},"title":"导航测试报告"}""")
        assertTrue(saved["ok"]!!.jsonPrimitive.boolean)
        val id = saved["id"]!!.jsonPrimitive.content
        assertFalse(saved["deduped"]!!.jsonPrimitive.boolean)
        // 同一份内容再存一次:不重复建,返回原条目
        val again = call(d, "material_save", """{"content": ${quote(text)}}""")
        assertTrue(again["deduped"]!!.jsonPrimitive.boolean)
        assertEquals(id, again["id"]!!.jsonPrimitive.content)
        assertEquals(1, lib.items.size)
        // 检索命中
        val search = call(d, "material_search", """{"query":"关键结论"}""")
        assertEquals(1, search["count"]!!.jsonPrimitive.int)
        val hit = search["materials"]!!.jsonArray[0].jsonObject
        assertEquals(id, hit["id"]!!.jsonPrimitive.content)
        assertEquals("导航测试报告", hit["title"]!!.jsonPrimitive.content)
        // 分页读原文
        val first = call(d, "material_read", """{"id":"$id"}""")
        assertTrue(first["ok"]!!.jsonPrimitive.boolean)
        assertEquals(4000, first["text"]!!.jsonPrimitive.content.length)
        val next = first["nextOffset"]!!.jsonPrimitive.int
        val second = call(d, "material_read", """{"id":"$id","offset":$next}""")
        assertEquals(text.length, first["text"]!!.jsonPrimitive.content.length + second["text"]!!.jsonPrimitive.content.length)
        assertFalse("nextOffset" in second)
        // 找不到的材料
        val missing = call(d, "material_read", """{"id":"mat-none"}""")
        assertFalse(missing["ok"]!!.jsonPrimitive.boolean)
        assertEquals("material_not_found", missing["error"]!!.jsonPrimitive.content)
    }

    @Test fun blankContentIsRejected() {
        val r = call(dispatcher(FakeLibrary()), "material_save", """{"content":"   "}""")
        assertFalse(r["ok"]!!.jsonPrimitive.boolean)
    }

    private fun quote(s: String) = kotlinx.serialization.json.JsonPrimitive(s).toString()
}
