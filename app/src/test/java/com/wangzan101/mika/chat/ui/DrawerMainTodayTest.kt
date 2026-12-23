package com.wangzan101.mika.chat.ui

import com.wangzan101.mika.chat.ConversationSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class DrawerMainTodayTest {
    @Test fun todayMainChatIsMarkedAndNeverFoldedIntoSystemRows() {
        val main = ConversationSummary("main", "主对话 · 2026-12-23", 2_000L, systemOnly = true, mainToday = true)
        val normal = ConversationSummary("other", "查天气", 1_000L)
        val system = ConversationSummary("sys", "任务完成", 900L, systemOnly = true)
        val sections = drawerSections(
            all = listOf(main, normal, system),
            current = CurrentConversation(null, running = false, title = "", subtitle = ""),
            others = emptyList(),
            otherTitle = { null },
            now = 2_000L,
            zone = ZoneOffset.UTC,
        )
        val row = sections.recent.firstOrNull { it.id == "main" }
        assertTrue(row != null && row.mainToday)
        assertFalse(sections.systemOnly.any { it.id == "main" })
        assertTrue(sections.systemOnly.any { it.id == "sys" })
        // 搜索结果/其它入口共用的行转换也保留标记
        val entry = drawerEntry(main, currentId = null, running = false, time = "", systemOnly = false)
        assertTrue(entry.mainToday)
        assertFalse(entry.systemOnly)
    }
}
