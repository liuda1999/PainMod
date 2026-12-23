package com.wangzan101.mika.core.frontdesk

import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.materials.MaterialBrief
import com.wangzan101.mika.core.materials.MaterialLibrary
import com.wangzan101.mika.core.materials.MaterialRead
import com.wangzan101.mika.core.materials.MaterialSaveOutcome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskIndexToolsTest {
    private class FakePort : DeskTaskPort {
        val states = HashMap<String, MutableStateFlow<TaskState>>()
        val cancelled = mutableListOf<String>()
        override fun dispatch(words: String, note: String, parentConversation: String) = DispatchOutcome.Failed("unused")
        override fun state(taskId: String): StateFlow<TaskState>? = states[taskId]
        override fun queuePosition(taskId: String): Int? = null
        override fun steer(taskId: String, words: String) = false
        override fun answer(taskId: String, words: String) = false
        override fun cancel(taskId: String): Boolean {
            cancelled += taskId
            return true
        }
    }

    private class FakeIndex : DeskTaskIndex {
        val tasks = mutableListOf<DeskIndexedTask>()
        override fun list(query: String?, date: String?, status: String?, limit: Int): List<DeskIndexedTask> =
            tasks.filter { t ->
                (status == null || t.status == status) &&
                    (query.isNullOrBlank() || query.lowercase().split(" ").all { w -> w in t.title.lowercase() || w in t.summary.lowercase() || w in t.taskId.lowercase() })
            }.take(limit)

        override fun task(taskId: String): DeskIndexedTask? = tasks.firstOrNull { it.taskId == taskId }
        override fun summary(date: String?): String? = tasks.takeIf { it.isNotEmpty() }?.joinToString("\n") { "${it.taskId}:${it.status}:${it.summary}" }
        override fun markRolledBack(taskId: String, note: String): DeskIndexedTask? {
            val i = tasks.indexOfFirst { it.taskId == taskId }
            if (i < 0) return null
            val updated = tasks[i].copy(status = "rolled_back", summary = note)
            tasks[i] = updated
            return updated
        }
    }

    private class FakeMaterials : MaterialLibrary {
        override fun search(query: String?, sinceMs: Long?, untilMs: Long?, limit: Int): List<MaterialBrief> =
            listOf(MaterialBrief("mat-1", "导航测试报告", "报告摘要", listOf("导航"), 1_000L, 500, "c1")).filter { query == null || query in it.title }

        override fun read(id: String, offset: Int, maxChars: Int): MaterialRead? =
            if (id != "mat-1") null else MaterialRead(
                MaterialBrief("mat-1", "导航测试报告", "报告摘要", listOf("导航"), 1_000L, 10),
                0, 10, "0123456789", null,
            )

        override fun save(content: String, title: String?, sourceConversationId: String?) = MaterialSaveOutcome(MaterialBrief("mat-1", "t", "s"), false)
    }

    private val port = FakePort()
    private val index = FakeIndex()
    private val ledger = DeskLedger()
    private var saidNow: (String) -> String? = { it }

    private fun executor(materials: MaterialLibrary? = null, index: DeskTaskIndex? = this.index, words: (String) -> String? = this.saidNow): DeskToolExecutor {
        val w = object : DeskWords {
            override fun said(fragment: String) = fragment
            override fun saidNow(fragment: String) = words(fragment)
        }
        return DeskToolExecutor(port, ledger, w, { 1_000L }, "c1", index = index, materials = materials)
    }

    private fun call(e: DeskToolExecutor, name: String, args: String = "{}"): JsonObject =
        runBlocking { e.execute(name, kotlinx.serialization.json.Json.parseToJsonElement(args).jsonObject) }

    @Test fun listTasksAndStatusReadTheDailyIndex() {
        index.tasks += listOf(
            DeskIndexedTask("t1", "查导航测试报告", "done", 1_000L, "报告已整理"),
            DeskIndexedTask("t2", "订明天的会议室", "running", 2_000L, ""),
        )
        val all = call(executor(), DeskTools.LIST_TASKS)
        assertEquals("ok", all["status"]!!.jsonPrimitive.content)
        assertEquals(2, all["tasks"]!!.jsonArray.size)
        val filtered = call(executor(), DeskTools.LIST_TASKS, """{"query":"导航","status":"done"}""")
        val rows = filtered["tasks"]!!.jsonArray
        assertEquals(1, rows.size)
        assertEquals("t1", rows[0].jsonObject["task_id"]!!.jsonPrimitive.content)
        // 状态查询:索引里的状态与一行结论
        val st = call(executor(), DeskTools.TASK_STATUS, """{"task_id":"t1"}""")
        assertEquals("ok", st["status"]!!.jsonPrimitive.content)
        assertEquals("done", st["index_status"]!!.jsonPrimitive.content)
        assertEquals("报告已整理", st["summary"]!!.jsonPrimitive.content)
        // 实时状态也带上
        port.states["t2"] = MutableStateFlow(TaskState.Running(1, "正在订会议室"))
        val live = call(executor(), DeskTools.TASK_STATUS, """{"task_id":"t2"}""")
        assertEquals("running", live["live_state"]!!.jsonPrimitive.content)
        // 不认识的编号
        assertEquals("unknown_task", call(executor(), DeskTools.TASK_STATUS, """{"task_id":"nope"}""")["status"]!!.jsonPrimitive.content)
    }

    @Test fun daySummaryReturnsAggregatedReport() {
        index.tasks += DeskIndexedTask("t1", "查导航", "done", 1_000L, "好了")
        val r = call(executor(), DeskTools.DAY_SUMMARY)
        assertEquals("ok", r["status"]!!.jsonPrimitive.content)
        assertTrue(r["summary"]!!.jsonPrimitive.content.contains("t1:done:好了"))
        assertEquals("bad_date", call(executor(), DeskTools.DAY_SUMMARY, """{"date":"2026/12/23"}""")["status"]!!.jsonPrimitive.content)
    }

    @Test fun rollbackRequiresUserWordsThenCancelsAndMarks() {
        index.tasks += DeskIndexedTask("t1", "订会议室", "running", 1_000L, "")
        // 原话对不上:拒绝
        val rejected = call(executor(words = { null }), DeskTools.ROLLBACK_TASK, """{"task_id":"t1","words":"撤回"}""")
        assertEquals("rejected", rejected["status"]!!.jsonPrimitive.content)
        assertTrue(port.cancelled.isEmpty())
        // 原话对上:取消任务并把索引标成已回滚
        val ok = call(executor(), DeskTools.ROLLBACK_TASK, """{"task_id":"t1","words":"把刚才那个任务撤回"}""")
        assertEquals("ok", ok["status"]!!.jsonPrimitive.content)
        assertTrue(ok["cancelled"]!!.jsonPrimitive.boolean)
        assertTrue(ok["rolled_back"]!!.jsonPrimitive.boolean)
        assertEquals(listOf("t1"), port.cancelled)
        assertEquals("rolled_back", index.task("t1")!!.status)
        // 已经收尾办完的任务:没有未确认写入可回滚,如实说明,不改已完成状态
        index.tasks += DeskIndexedTask("t2", "已完成任务", "done", 1_000L, "已办完")
        port.states["t2"] = MutableStateFlow(TaskState.Succeeded("已办完"))
        val finished = call(executor(), DeskTools.ROLLBACK_TASK, """{"task_id":"t2","words":"把那个撤回"}""")
        assertEquals("already_finished", finished["status"]!!.jsonPrimitive.content)
        assertEquals("done", index.task("t2")!!.status)
        assertFalse("t2" in port.cancelled)
    }

    @Test fun materialToolsSearchAndReadTheSharedArchive() {
        val e = executor(materials = FakeMaterials())
        val search = call(e, DeskTools.SEARCH_MATERIALS, """{"query":"导航"}""")
        assertEquals("ok", search["status"]!!.jsonPrimitive.content)
        assertEquals("mat-1", search["materials"]!!.jsonArray[0].jsonObject["id"]!!.jsonPrimitive.content)
        val read = call(e, DeskTools.READ_MATERIAL, """{"id":"mat-1"}""")
        assertEquals("0123456789", read["text"]!!.jsonPrimitive.content)
        assertEquals("not_found", call(e, DeskTools.READ_MATERIAL, """{"id":"mat-x"}""")["status"]!!.jsonPrimitive.content)
        // 没接材料库时返回 unavailable
        assertEquals("unavailable", call(executor(materials = null), DeskTools.SEARCH_MATERIALS)["status"]!!.jsonPrimitive.content)
        assertFalse(buildJsonObject { put("x", 1) }.isEmpty())
    }
}
