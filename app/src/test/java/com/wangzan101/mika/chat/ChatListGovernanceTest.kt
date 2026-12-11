package com.wangzan101.mika.chat

import com.wangzan101.mika.core.agent.NoticeTurn
import com.wangzan101.mika.core.agent.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 对话列表空对话治理(2026-12-11):
 * - 任务收尾/提醒轮以 userText="" 落盘时,列表标题回退到 outcome/note 并标记 systemOnly(折叠分组);
 * - 有用户轮的对话照常显示;AutoArchive 空对话快速归档(1 天);
 * - ArchiveIndex 双索引(按任务/按时间)与任务链跨日延续。
 */
class ChatListGovernanceTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun store() = ConversationStore(tmp.newFolder())

    /** 存量形态:老版本任务收尾/提醒轮,userText 为空串(内容在 outcome 里)。 */
    private fun legacySystemTurn(outcome: String, atMs: Long? = null) =
        Turn(userText = "", outcome = outcome, status = "succeeded", atMs = atMs, deskTasks = listOf("task-" + outcome.hashCode()))

    /** 新形态(方案 B 后):收尾轮 userText=任务名,列表可直接显示。 */
    private fun newSystemTurn(title: String, outcome: String, atMs: Long? = null) =
        Turn(userText = title, outcome = outcome, status = "succeeded", atMs = atMs, deskTasks = listOf("task-" + title.hashCode()))

    private fun userTurn(text: String, atMs: Long? = null) = Turn(userText = text, outcome = "done", status = "succeeded", atMs = atMs)

    @Test
    fun systemOnlyConversationIsMarkedAndTitledByOutcome() {
        val store = store()
        val id = store.newConversation()
        // 存量形态:收尾轮 userText 为空串,列表标题回退到 outcome 并标记 systemOnly(折叠分组)
        store.append(id, legacySystemTurn("天气任务办好了:晴,25 度", atMs = 1000))
        val page = store.listPage(0, 50)
        assertEquals(1, page.size)
        assertTrue(page[0].systemOnly)
        assertEquals("天气任务办好了:晴,25 度", page[0].title)
        assertTrue(store.isSystemOnly(id))
    }

    @Test
    fun conversationWithUserTurnIsNormal() {
        val store = store()
        val id = store.newConversation()
        // 用户轮在前、收尾轮在后:标题取第一条用户的话,systemOnly=false
        store.append(id, userTurn("你好", atMs = 1000))
        store.append(id, legacySystemTurn("收尾:已完成", atMs = 2000))
        val page = store.listPage(0, 50)
        assertEquals(1, page.size)
        assertFalse(page[0].systemOnly)
        assertEquals("你好", page[0].title)
        assertFalse(store.isSystemOnly(id))
    }

    @Test
    fun newFormSystemTurnShowsTaskTitle() {
        val store = store()
        val id = store.newConversation()
        // 新形态(方案 B 后):收尾轮 userText=任务名,标题即任务名,systemOnly=false
        store.append(id, newSystemTurn(title = "查天气", outcome = "办好了", atMs = 1000))
        val page = store.listPage(0, 50)
        assertEquals(1, page.size)
        assertFalse(page[0].systemOnly)
        assertEquals("查天气", page[0].title)
    }

    @Test
    fun emptyFileIsNotListed() {
        val store = store()
        val id = store.newConversation()
        store.append(id, userTurn("x", atMs = 1))
        store.truncateFrom(id, 0)
        assertTrue(store.listPage(0, 50).isEmpty())
        assertFalse(store.isSystemOnly(id))
    }

    @Test
    fun systemOnlyArchivesAfterOneDay() {
        val store = store()
        val id = store.newConversation()
        store.append(id, legacySystemTurn("收尾", atMs = 1000))
        val now = 1000 + 2L * 24 * 60 * 60 * 1000
        assertEquals(1, AutoArchive.runSystemOnly(store, now = now))
        assertTrue(store.archivedAt(id) != null)
        assertTrue(store.listPage(0, 50).isEmpty())
    }

    @Test
    fun normalConversationNotArchivedBySystemOnlyPass() {
        val store = store()
        val id = store.newConversation()
        store.append(id, userTurn("正文", atMs = 1000))
        val now = 1000 + 2L * 24 * 60 * 60 * 1000
        assertEquals(0, AutoArchive.runSystemOnly(store, now = now))
        assertTrue(store.archivedAt(id) == null)
    }

    @Test
    fun systemTurnCannotBeEdited() {
        val store = store()
        val id = store.newConversation()
        store.append(id, legacySystemTurn("收尾", atMs = 1000))
        assertTrue(store.isSystemTurn(id, 0))
        assertFalse(store.editTurnUserText(id, 0, "hack"))
    }

    @Test
    fun noticeTurnCannotBeEdited() {
        val store = store()
        val id = store.newConversation()
        // 每日提醒轮没有 deskTasks,靠 NoticeTurn 前缀纳入系统轮守卫(2026-12-11)
        store.append(id, Turn(userText = "", outcome = "今天的提醒:喝水", status = "succeeded", runId = NoticeTurn.RUN_PREFIX + "n1", atMs = 1000))
        assertFalse(store.isSystemTurn(id, 0))
        assertFalse(store.editTurnUserText(id, 0, "hack"))
    }

    @Test
    fun taskTurnsBuildChainsThroughStore() {
        val store = store()
        val c1 = store.newConversation()
        store.append(c1, newSystemTurn(title = "查天气", outcome = "第一天:晴", atMs = 1000))
        // 同标签跨对话并入同一条链(链延续判定走生产接线,不再是休眠代码)
        val c2 = store.newConversation()
        store.append(c2, newSystemTurn(title = "查天气", outcome = "第二天:多云", atMs = 1000 + 86_400_000))
        val chains = store.taskArchive().snapshot().first
        assertEquals(1, chains.size)
        assertEquals(2, chains[0].refs.size)
        // 不同标签开新链
        store.append(c1, newSystemTurn(title = "查汇率", outcome = "6.9", atMs = 1000 + 86_400_000))
        assertEquals(2, store.taskArchive().snapshot().first.size)
    }

    @Test
    fun deletingConversationRebuildsTaskIndex() {
        val store = store()
        val c1 = store.newConversation()
        store.append(c1, newSystemTurn(title = "查天气", outcome = "晴", atMs = 1000))
        val c2 = store.newConversation()
        store.append(c2, newSystemTurn(title = "查汇率", outcome = "6.9", atMs = 1000))
        assertEquals(2, store.taskArchive().snapshot().first.size)
        store.delete(c1)
        val chains = store.taskArchive().snapshot().first
        assertEquals(1, chains.size)
        assertEquals("查汇率", chains[0].title)
    }

    @Test
    fun shortDeadConversationArchivesAfterOneDay() {
        val store = store()
        // 问了一句没有回复、没有任何产出:1 天后收进归档(短对话治理)
        val dead = store.newConversation()
        store.append(dead, Turn(userText = "在吗", outcome = "", status = "succeeded", atMs = 1000))
        // 正常问答(有回复)不在快速归档之列
        val answered = store.newConversation()
        store.append(answered, userTurn("你好", atMs = 1000))
        val now = 1000 + 2L * 24 * 60 * 60 * 1000
        assertEquals(1, AutoArchive.runShortDead(store, now = now))
        assertTrue(store.archivedAt(dead) != null)
        assertTrue(store.archivedAt(answered) == null)
        assertEquals(1, store.listPage(0, 50).size)
    }
}