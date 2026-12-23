package com.wangzan101.mika.chat

import com.wangzan101.mika.core.agent.TaskState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneId

class DailySessionTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dayMs = java.time.Instant.parse("2026-12-23T04:00:00Z").toEpochMilli() // 2026-12-23 12:00 Asia/Shanghai
    private val zone = ZoneId.of("Asia/Shanghai")

    @Test fun storeEnsuresOneDayAndKeepsTasksAcrossReplacedMain() {
        val store = DailySessionStore(tmp.newFolder(), { dayMs }, zone)
        assertEquals("2026-12-23", store.dateOf())
        var created = 0
        val (first, new1) = store.ensureDay("2026-12-23", dayMs, alive = { false }, create = { "main-${++created}" })
        assertTrue(new1)
        assertEquals("main-1", first.mainConversationId)
        val (same, new2) = store.ensureDay("2026-12-23", dayMs + 1, alive = { it == "main-1" }, create = { "main-${++created}" })
        assertFalse(new2)
        assertEquals("main-1", same.mainConversationId)
        // 主会话删掉后换一个新的,当天已有的任务索引保留
        store.registerTask("t1", "查导航", "main-1", dayMs, DailyStatus.DONE)
        val (replaced, new3) = store.ensureDay("2026-12-23", dayMs + 2, alive = { false }, create = { "main-${++created}" })
        assertTrue(new3)
        assertEquals("main-2", replaced.mainConversationId)
        assertEquals(listOf("t1"), replaced.tasks.map { it.taskId })
    }

    @Test fun tasksIndexSearchSummaryAndRender() {
        val store = DailySessionStore(tmp.newFolder(), { dayMs }, zone)
        store.ensureDay("2026-12-23", dayMs, alive = { false }, create = { "main-1" })
        val t1 = store.registerTask("t1", "检查导航测试报告", "main-1", dayMs, DailyStatus.RUNNING)!!
        assertEquals("running", t1.status)
        val t2 = store.registerTask("t2", "订明天会议室", "other-chat", dayMs, DailyStatus.PENDING)!!
        // 非主会话派的任务也记到当天索引
        assertEquals("pending", t2.status)
        // 重复登记不重复加
        assertEquals(t1, store.registerTask("t1", "换个标题", "main-1", dayMs + 50, DailyStatus.RUNNING))
        store.updateTask("t1", dayMs + 100) { it.copy(status = DailyStatus.DONE, summary = "报告已整理完，两项问题已修复") }
        val done = store.task("t1")!!
        assertEquals(DailyStatus.DONE, done.status)
        assertEquals("报告已整理完，两项问题已修复", done.summary)
        assertEquals(dayMs, done.createdAtMs)
        assertEquals(dayMs + 100, done.updatedAtMs)
        // 检索:关键词、状态、日期
        assertEquals(listOf("t1"), store.search("导航").map { it.second.taskId })
        assertEquals(listOf("t2"), store.search("会议室").map { it.second.taskId })
        assertEquals(listOf("t1"), store.search(null, status = DailyStatus.DONE).map { it.second.taskId })
        assertTrue(store.search("导航", date = "2026-12-24").isEmpty())
        val session = store.day("2026-12-23")!!
        val index = store.renderIndex(session)
        assertTrue(index.contains("Daily main session 2026-12-23"))
        assertTrue(index.contains("task_id t1 · done"))
        assertTrue(index.contains("检查导航测试报告"))
        assertTrue(index.contains("报告已整理完"))
        assertTrue(index.contains("task_id t2 · pending"))
        val summary = store.summaryText(session)
        assertTrue(summary.contains("2 task(s)"))
        assertTrue(summary.contains("done 1"))
        assertTrue(summary.contains("pending 1"))
        // 一行概要压空白并截断
        val long = "一".repeat(200)
        val one = DailySessionStore.oneLine("a\nb   c $long")
        assertEquals(DailySessionStore.SUMMARY_MAX, one.length)
        assertTrue(one.startsWith("a b c"))
        assertTrue(one.endsWith("…"))
    }

    @Test fun runtimeCreatesMainConversationWithOpeningAndIndexBackground() {
        val conversations = ConversationStore(tmp.newFolder())
        val store = DailySessionStore(tmp.newFolder(), { dayMs }, zone)
        val runtime = DailySessionRuntime(conversations, store, titleOf = { "主对话 · $it" }, openingOf = { "今日主会话 $it\n任务清单：\n（暂无任务）" }, clock = { dayMs }, zone = zone)
        val main = runtime.ensureTodayMain()
        assertTrue(conversations.exists(main))
        assertEquals("主对话 · 2026-12-23", conversations.title(main))
        assertEquals("2026-12-23", conversations.mainDate(main))
        assertTrue(runtime.isMain(main))
        assertEquals("2026-12-23", store.day("2026-12-23")?.date)
        assertEquals(main, store.day("2026-12-23")?.mainConversationId)
        assertTrue(conversations.turns(main).any { it.outcome.contains("今日主会话 2026-12-23") })
        // 再次调用不重复建、不重复加首轮
        val turnsBefore = conversations.turns(main).size
        assertEquals(main, runtime.ensureTodayMain())
        assertEquals(turnsBefore, conversations.turns(main).size)
        // 主会话能看到当天任务索引;别的对话(子会话隔离)看不到
        runtime.onTaskDispatched(main, "t1", "检查导航报告")
        assertTrue(runtime.backgroundIndex(main)!!.contains("检查导航报告"))
        assertNull(runtime.backgroundIndex("child-1"))
        assertNull(runtime.backgroundIndex(null.let { "other" }))
        // 任务收尾:只回写状态和一行概要
        runtime.onTaskState("t1", TaskState.Succeeded("已检查完导航报告，发现两个问题并全部修复。\n详细过程很长……"))
        val task = store.task("t1")!!
        assertEquals(DailyStatus.DONE, task.status)
        assertEquals("已检查完导航报告，发现两个问题并全部修复。 详细过程很长……", task.summary)
        assertEquals(1, store.day("2026-12-23")!!.tasks.size)
        assertTrue(runtime.backgroundIndex(main)!!.contains("done"))
        // 查询端口:列表、单件、汇总
        assertEquals(listOf("t1"), runtime.list("导航", null, null, 10).map { it.taskId })
        assertEquals("done", runtime.task("t1")!!.status)
        assertTrue(runtime.summary(null)!!.contains("检查导航报告"))
        // 回滚:状态改为 rolled_back,之后的取消状态不覆盖
        val rolled = runtime.markRolledBack("t1", "已按主会话要求停止并回滚未确认的写入")!!
        assertEquals("rolled_back", rolled.status)
        runtime.onTaskState("t1", TaskState.Cancelled)
        assertEquals(DailyStatus.ROLLED_BACK, store.task("t1")!!.status)
        // 失败任务:记失败原因一行
        runtime.onTaskDispatched(main, "t2", "订会议室")
        runtime.onTaskState("t2", TaskState.Failed("会议室已满", com.wangzan101.mika.core.agent.FailKind.Environment))
        assertEquals(DailyStatus.FAILED, store.task("t2")!!.status)
        assertTrue(store.task("t2")!!.summary.contains("会议室已满"))
        // 主会话被删后:换一个新的当天主会话,任务索引还在
        conversations.delete(main)
        val next = runtime.ensureTodayMain()
        assertNotEquals(main, next)
        assertEquals("2026-12-23", conversations.mainDate(next))
        assertNotNull(store.day("2026-12-23")!!.tasks.firstOrNull { it.taskId == "t1" })
        assertFalse(runtime.isMain("not-a-main"))
    }
}
