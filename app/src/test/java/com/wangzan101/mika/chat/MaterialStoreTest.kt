package com.wangzan101.mika.chat

import com.wangzan101.mika.core.materials.MaterialBrief
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MaterialStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun store(clock: () -> Long = { 1_000L }) = MaterialStore(tmp.newFolder(), clock)

    @Test fun archiveDedupesAndExtractsMetadata() {
        val store = store()
        val content = "# 导航测试报告\n\n第一段：nav_match 缺少最低分门槛，需要 0.30 的门槛。\n第二段：删除导航后目标标签残留。" + " 详细说明".repeat(40)
        val first = store.archive(content, "c1", 100L)
        assertFalse(first.deduped)
        assertEquals("导航测试报告", first.material.title)
        assertTrue(first.material.summary.contains("导航测试报告 第一段"))
        assertTrue(first.material.tags.isNotEmpty())
        assertTrue(first.material.tags.all { it.length <= 24 })
        assertEquals(content.trim().length, first.material.chars)
        assertEquals("c1", first.material.sourceConversationId)
        // 同一份内容再存:去重,返回同一条
        val again = store.archive(content, "c2", 200L)
        assertTrue(again.deduped)
        assertEquals(first.material.id, again.material.id)
        assertEquals(1, store.recent(10).size)
        // 不同内容新开一条
        val other = store.archive("另一份材料\n内容不同", "c3", 300L)
        assertEquals(2, store.recent(10).size)
        assertTrue(other.material.id != first.material.id)
    }

    @Test fun searchMatchesTitleTagsAndBody() {
        val store = store()
        val a = store.archive("导航测试报告\n报告里提到 WLAN 开关和回放计划", "c1", 100L)
        val b = store.archive("购物清单\n牛奶 鸡蛋 面包", null, 200L)
        val byTitle = store.search("导航")
        assertEquals(listOf(a.material.id), byTitle.map { it.id })
        val byBody = store.search("WLAN")
        assertEquals(listOf(a.material.id), byBody.map { it.id })
        val byOther = store.search("鸡蛋")
        assertEquals(listOf(b.material.id), byOther.map { it.id })
        assertTrue(store.search("没有的词").isEmpty())
        // 时间窗过滤
        assertTrue(store.search(null, sinceMs = 150L).map { it.id } == listOf(b.material.id))
        assertEquals(2, store.search(null).size)
        assertEquals(1, store.search(null, limit = 1).size)
    }

    @Test fun readPaginatesWithSurrogateSafety() {
        val store = store()
        val content = "报告开头😀" + "正".repeat(10_000)
        val saved = store.archive(content, null, 1L)
        val id = saved.material.id
        val first = store.read(id, 0, 4000)!!
        assertEquals(0, first.offset)
        assertEquals(content.length, first.totalChars)
        assertEquals(4000, first.text.length)
        assertEquals(4000, first.nextOffset)
        val next = store.read(id, first.nextOffset!!, 4000)!!
        assertEquals(4000, next.offset)
        val tail = store.read(id, content.length - 5, 4000)!!
        assertEquals(content.takeLast(5), tail.text)
        assertNull(tail.nextOffset)
        assertNull(store.read("mat-nope", 0, 100))
    }

    @Test fun archiveServiceOnlyHandlesLongContentAndRemembersOnce() {
        val store = store()
        val remembered = mutableListOf<MaterialBrief>()
        val service = MaterialArchiveService(store, onArchived = { m, _, _, _ -> remembered += m }, clock = { 500L })
        assertNull(service.archive("短消息", "c1", null))
        assertTrue(store.recent(10).isEmpty())
        val long = "测试报告\n" + "这是一段很长的测试报告内容。".repeat(40)
        val result = service.archive(long, "c1", "主对话")
        assertNotNull(result)
        assertEquals(1, remembered.size)
        // 同一份再发一次:去重,不重复写记忆
        val again = service.archive(long, "c2", null)
        assertTrue(again!!.deduped)
        assertEquals(1, remembered.size)
    }
}
