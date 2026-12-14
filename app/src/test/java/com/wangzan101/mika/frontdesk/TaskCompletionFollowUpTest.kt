package com.wangzan101.mika.frontdesk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 任务完成落盘记录:读后即清、追加合并、损坏容错(下次对话开场告知的数据源)。 */
class TaskCompletionFollowUpTest {
    @get:Rule
    val dir = TemporaryFolder()

    private fun pending(id: String, title: String = "查天气") =
        TaskCompletionFollowUp.Pending(id, "conv-$id", title, "办好了:今天晴,28 度", 1_000L + id.hashCode())

    @Test
    fun storedRecordIsReturnedOnceThenCleared() {
        val file = File(dir.root, "task-completions.json")
        TaskCompletionFollowUp.storeTo(file, pending("1"))
        val first = TaskCompletionFollowUp.takeFrom(file)
        assertEquals(1, first.size)
        assertEquals("查天气", first[0].title)
        // 读后即清:第二次为空,开场不会重复念
        assertTrue(TaskCompletionFollowUp.takeFrom(file).isEmpty())
    }

    @Test
    fun multipleResultsAccumulateAndAreAllDeliveredNextSession() {
        val file = File(dir.root, "task-completions.json")
        TaskCompletionFollowUp.storeTo(file, pending("1", "查天气"))
        TaskCompletionFollowUp.storeTo(file, pending("2", "给妈妈发短信"))
        val all = TaskCompletionFollowUp.takeFrom(file)
        assertEquals(listOf("查天气", "给妈妈发短信"), all.map { it.title })
    }

    @Test
    fun missingFileYieldsEmptyList() {
        assertTrue(TaskCompletionFollowUp.takeFrom(File(dir.root, "absent.json")).isEmpty())
    }

    @Test
    fun corruptedFileIsTreatedAsEmptyAndOverwritten() {
        val file = File(dir.root, "task-completions.json")
        file.writeText("{not json")
        assertTrue(TaskCompletionFollowUp.takeFrom(file).isEmpty())
        TaskCompletionFollowUp.storeTo(file, pending("3"))
        assertEquals(1, TaskCompletionFollowUp.takeFrom(file).size)
    }
}
