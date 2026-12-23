package com.wangzan101.mika.core.navgraph

import com.wangzan101.mika.core.learn.replay.Anchors
import com.wangzan101.mika.core.learn.replay.Selector
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.screen.observation.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoNavTest {
    private val label: (String) -> String = { if (it == "com.miui.gallery") "相册" else it }

    @Test fun buildsGuardedQuickIndexForRecentScreenshotDeletion() {
        val outcome = AutoNav.build("20261224-020500-3sfla8", "删除相册中最近的一张截图",
            NavFixtures.mediaDeleteEvents(), NavGraphState(), 100L, label)
        assertNotNull(outcome)
        val state = project(outcome!!.events)
        val rec = state.navigations.getValue(outcome.navId)
        assertEquals("com.miui.gallery", rec.targetId)
        assertEquals("删除相册中最近的一张截图", rec.goal)
        assertEquals("相册", state.targets.getValue("com.miui.gallery").label)
        assertTrue(outcome.events.any { it is TargetUpserted })
        assertTrue(outcome.events.any { it is NavigationAdded })
        val quick = rec.quick!!
        assertTrue(quick.entry, quick.entry.contains("相册") && quick.entry.contains("Pictures/Screenshots"))
        assertEquals(3, quick.steps.size)
        assertEquals("phone_launch_app", quick.steps[0].tool)
        assertTrue(quick.steps[0].argsJson!!, quick.steps[0].argsJson!!.contains("com.miui.gallery"))
        assertEquals("phone_data_read", quick.steps[1].tool)
        assertTrue(quick.steps[1].argsJson!!, quick.steps[1].argsJson!!.contains("\"query\":\"screenshot\""))
        assertEquals("phone_data_write", quick.steps[2].tool)
        assertTrue(quick.steps[2].argsJson!!, quick.steps[2].argsJson!!.contains("{{step2.newestScreenshot.id}}"))
        assertTrue(quick.steps[2].destructive)
        // 索引里不固化本次的媒体 id 或一次性说明
        quick.steps.forEach { s ->
            assertFalse("must not pin run-specific media id: ${s.argsJson}", s.argsJson.orEmpty().contains("1000016692"))
            assertFalse("must not keep reason: ${s.argsJson}", s.argsJson.orEmpty().contains("reason"))
        }
        val guard = quick.guard!!
        assertEquals("delete_newest_screenshot", guard.kind)
        assertTrue(guard.singleItem)
        assertTrue(guard.onlyScreenshot)
        assertEquals(1, guard.maxDeleted)
        assertTrue(guard.instructions.contains("最多只允许删除 1 个 media id"))
        assertEquals(emptyList<MacroStep>(), rec.macro)
        assertTrue(rec.pages.isNotEmpty())
    }

    @Test fun quickIndexMatchesOpeningAndWithholdsDangerousDetailsFromBlindReplay() {
        val first = AutoNav.build("r1", "删除相册中最近的一张截图", NavFixtures.mediaDeleteEvents(), NavGraphState(), 100L, label)!!
        val state = project(first.events)
        val hit = NavOpening.find(state, "帮我删除相册中最近的一张截图")!!
        assertEquals(first.navId, hit.record.navId)
        val text = NavOpening.text(hit)
        assertTrue(text, text.contains("Guard (delete_newest_screenshot)"))
        assertTrue(text, text.contains("{{step2.newestScreenshot.id}}"))
        assertTrue(text, text.contains("SAFETY: this navigation contains irreversible steps"))
        assertTrue(text, text.contains("[irreversible]"))
        assertFalse(text, text.contains("1000016692"))
        assertTrue(ReuseRouter.isDestructive(hit.record))
        assertEquals(3, ReuseRouter.planStepCount(hit.record))

        // 同一目标同一件事再次完成:整条替换(版本 +1),不堆叠重复导航
        val second = AutoNav.build("r2", "删除相册中最近的一张截图", NavFixtures.mediaDeleteEvents(), state, 200L, label)!!
        assertTrue(second.replaced)
        assertEquals(first.navId, second.navId)
        val rec2 = project(first.events + second.events).navigations.getValue(first.navId)
        assertEquals(2, rec2.version)
        assertEquals(100L, rec2.createdAtMs)
        assertEquals(200L, rec2.updatedAtMs)
    }

    @Test fun buildsUiNavigationFromActionTrace() {
        val outcome = AutoNav.build("r", "buy coffee", NavFixtures.traceEvents(), NavGraphState(), 100L)
        assertNotNull(outcome)
        val rec = project(outcome!!.events).navigations.getValue(outcome.navId)
        assertEquals("com.example.shop", rec.targetId)
        assertEquals("buy coffee", rec.goal)
        assertNull(rec.quick)
        assertTrue(rec.macro.any { it.elementText == "Coffee" })
        assertTrue(rec.macro.none { it.argsJson.orEmpty().contains("ref") })
        assertFalse(ReuseRouter.isDestructive(rec))
    }

    @Test fun destructiveUiMacroStepKeepsTargetHintButDropsArgs() {
        val events = listOf(
            RunEvent.TaskStarted(1, "删除相册里的一张照片", "m"),
            RunEvent.State(2, "app_candidates", "com.miui.gallery"),
            RunEvent.ModelReply(3, 1, "点删除", "phone_tap", """{"x":100,"y":200,"reason":"点删除"}""", null, null, null),
            RunEvent.ToolResult(4, 1, "phone_tap", """{"ok":true}""", true, null),
            RunEvent.ActionTarget(5, 1, "phone_tap", """{"x":100,"y":200,"reason":"点删除"}""",
                Selector("button", "删除", null, emptyList(), 1), Anchors(null, listOf("相册")), Anchors("com.miui.gallery", listOf("确认删除")), true),
            RunEvent.Observed(6, 1, "相册列表", id = 1, place = Place.app("com.miui.gallery")),
            RunEvent.Media(7, 1, 11, "com.miui.gallery"),
            RunEvent.TaskEnded(8, "succeeded", "已删除"),
        )
        val outcome = AutoNav.build("r", "删除相册里的一张照片", events, NavGraphState(), 100L, label)!!
        val rec = project(outcome.events).navigations.getValue(outcome.navId)
        val step = rec.macro.single()
        assertEquals("删除", step.elementText)
        assertTrue(step.destructive)
        assertNull(step.argsJson)
        assertTrue(ReuseRouter.isDestructive(rec))
        // 回放文案不得照抄原坐标参数
        val text = NavOpening.text(NavOpening.find(project(outcome.events), "删除相册里的一张照片")!!)
        assertTrue(text, text.contains("SAFETY"))
        assertFalse(text, text.contains(""""x":100"""))
        assertFalse(text, text.contains(""""y":200"""))
    }

    @Test fun skipsAutoIndexWhenModelAlreadyBuiltNavigation() {
        val events = NavFixtures.mediaDeleteEvents() + RunEvent.ToolResult(99, 99, "nav_build", """{"ok":true,"navId":"nav-model1"}""", null, null)
        assertNull(AutoNav.build("r", "删除相册中最近的一张截图", events, NavGraphState(), 100L, label))
    }

    @Test fun skipsTasksWithoutActionsOrDataSteps() {
        val chat = listOf(
            RunEvent.TaskStarted(1, "你好", "m"),
            RunEvent.ModelReply(2, 1, "你好，有什么可以帮你？", null, null, null, null, null),
            RunEvent.TaskEnded(3, "succeeded", "你好，有什么可以帮你？"),
        )
        assertNull(AutoNav.build("r", "你好", chat, NavGraphState(), 100L))
    }
}
