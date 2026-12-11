package com.wangzan101.mika.chat

import com.wangzan101.mika.core.agent.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** ArchiveIndex 双索引:按任务链分组、跨月/跨日延续、时间桶追溯、重建幂等。 */
class ArchiveIndexTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun systemTurn(title: String, outcome: String, atMs: Long? = null) =
        Turn(userText = title, outcome = outcome, status = "succeeded", atMs = atMs, deskTasks = listOf("task-" + title.hashCode()))

    @Test
    fun groupsByChainAndTime() {
        val dir = tmp.newFolder()
        val store = ConversationStore(dir)
        val index = ArchiveIndex(File(dir, "archive.index.json"), store)
        val day = 24L * 60 * 60 * 1000
        store.append(store.newConversation(), systemTurn(title = "查天气", outcome = "任务A完成", atMs = 1 * day))
        index.rebuild()
        assertEquals(1, index.snapshot().first.size)
        val c2 = store.newConversation()
        store.append(c2, systemTurn(title = "查天气", outcome = "任务A补充说明", atMs = 40 * day))
        index.refresh(c2)
        val chains = index.snapshot().first
        assertEquals(1, chains.size)
        assertEquals(2, chains[0].refs.size)
        assertEquals("finished", chains[0].state)
        val byTime = index.snapshot().second
        assertEquals(2, byTime.keys.filter { it.matches(Regex("\\d{4}-\\d{2}")) }.size)
    }

    @Test
    fun sameTaskJoinsSameChainAcrossDays() {
        val dir = tmp.newFolder()
        val store = ConversationStore(dir)
        val index = ArchiveIndex(File(dir, "archive.index.json"), store)
        val day = 24L * 60 * 60 * 1000
        val c1 = store.newConversation()
        store.append(c1, systemTurn(title = "查天气", outcome = "第一天:晴", atMs = 0 * day))
        store.append(c1, systemTurn(title = "查天气", outcome = "第二天:多云", atMs = 1 * day))
        val c2 = store.newConversation()
        store.append(c2, systemTurn(title = "查天气", outcome = "第三天:雨", atMs = 3 * day))
        index.rebuild()
        val chains = index.snapshot().first
        assertEquals(1, chains.size)
        assertEquals(3, chains[0].refs.size)
        assertEquals(3 * day, chains[0].toMs)
        listOf(0, 1, 3).forEach { d ->
            val key = index.bucketKey(ArchiveIndex.Bucket.Day, d * day)
            assertEquals(1, index.chainsInBucket(ArchiveIndex.Bucket.Day, key).size)
        }
    }

    @Test
    fun rebuildIsIdempotent() {
        val dir = tmp.newFolder()
        val store = ConversationStore(dir)
        val index = ArchiveIndex(File(dir, "archive.index.json"), store)
        store.append(store.newConversation(), systemTurn(title = "查天气", outcome = "完成", atMs = 1000))
        index.rebuild()
        val first = index.snapshot()
        index.rebuild()
        assertEquals(first, index.snapshot())
    }
}
