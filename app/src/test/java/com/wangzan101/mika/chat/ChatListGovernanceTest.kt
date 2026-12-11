package com.wangzan101.mika.chat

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
}