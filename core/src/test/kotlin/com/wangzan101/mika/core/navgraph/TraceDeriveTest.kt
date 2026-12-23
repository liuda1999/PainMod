package com.wangzan101.mika.core.navgraph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TraceDeriveTest {
    private fun derive() = TraceDeriver.derive("r1", NavFixtures.traceEvents())

    @Test fun actionsAndScreensFollowTheEvents() {
        val t = derive()
        assertEquals("buy coffee", t.goal)
        assertEquals(1L, t.startedAtMs)
        assertEquals(12L, t.endedAtMs)
        assertEquals(listOf(1, 2), t.steps.map { it.step })
        val launch = t.steps[0]
        assertEquals("phone_launch_app", launch.tool)
        assertEquals(TraceAction.launch_app, launch.action)
        assertEquals(1, launch.shotMediaId)
        assertEquals("com.example.shop", launch.place)
        val tap = t.steps[1]
        assertEquals(TraceAction.tap, tap.action)
        assertEquals(2, tap.beforeMediaId)
        assertEquals(3, tap.afterMediaId)
        assertEquals("Coffee", tap.targetText)
        assertEquals("""{"ref":"@e2","snapshotId":"1"}""", tap.argsJson)
        assertEquals(true, tap.effective)
        assertEquals(true, tap.succeeded)
    }

    @Test fun targetIsTheMostCommonPackage() {
        assertEquals("com.example.shop", derive().guessTargetId())
    }

    @Test fun readsCarryTextWithoutAction() {
        val events = listOf(
            com.wangzan101.mika.core.run.record.RunEvent.TaskStarted(1, "look", "m"),
            com.wangzan101.mika.core.run.record.RunEvent.ToolResult(2, 1, "phone_observe", "{}", null, 5),
            com.wangzan101.mika.core.run.record.RunEvent.Observed(3, 1, "the menu", id = 2),
        )
        val t = TraceDeriver.derive("r", events)
        assertEquals(1, t.steps.size)
        val s = t.steps[0]
        assertNull(s.action)
        assertEquals(5, s.shotMediaId)
        assertEquals("the menu", s.readText)
    }

    @Test fun playbackMarkGuessesUnknownTools() {
        val events = listOf(
            com.wangzan101.mika.core.run.record.RunEvent.TaskPlayback(1, 1, "phone_weird_gesture", "c", 4, 5,
                com.wangzan101.mika.core.run.record.PlaybackMark("swipe", 1, 2, 3, 4), true),
        )
        val t = TraceDeriver.derive("r", events)
        assertEquals(TraceAction.swipe, t.steps.single().action)
    }

    @Test fun mediaIdsCoverAllFrames() {
        assertTrue(derive().mediaIds.containsAll(listOf(1, 2, 3)))
    }

    @Test fun goalIsNormalizedToFirstLineWithinLimit() {
        // 整条用户消息(常带引用长文)不原样进 goal:只留首个非空行、压缩空白、超长截断
        assertEquals("buy coffee", TraceDeriver.normalizeGoal("  buy   coffee \n\n第二行  "))
        assertEquals("", TraceDeriver.normalizeGoal(" \n \n"))
        val long = "一".repeat(200)
        val short = TraceDeriver.normalizeGoal(long)
        assertEquals(TraceDeriver.GOAL_MAX, short.length)
        assertTrue(short.endsWith("…"))
        val t = TraceDeriver.derive("r", listOf(
            com.wangzan101.mika.core.run.record.RunEvent.TaskStarted(1, "帮我 $long\n附言很长", "m"),
        ))
        assertTrue(t.goal.length <= TraceDeriver.GOAL_MAX)
        assertTrue(t.goal.startsWith("帮我 一"))
    }
}
