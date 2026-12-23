package com.wangzan101.mika.core.navgraph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavOpeningTest {
    private fun nav(id: String = "nav-abc123", goal: String = "buy coffee", stale: Boolean = false, conf: Double = 1.0) =
        NavigationRecord(
            navId = id, targetId = "com.example.shop", goal = goal, title = "Buy coffee",
            createdAtMs = 1, updatedAtMs = 1, entryPageId = "p1",
            pages = listOf(PageNode("p1", title = "Home"), PageNode("p2", title = "Coffee list")),
            edges = listOf(EdgeNode("p1", TraceAction.tap, "Coffee", "p2", "confirmed")),
            macro = listOf(MacroStep(1, TraceAction.tap, "Coffee", argsJson = """{"text":"美式"}""", fromPage = "p1", toPage = "p2", verifyText = "Coffee list")),
            stats = NavStats(conf = conf, stale = stale),
        )

    private fun state(rec: NavigationRecord = nav()) = NavGraphState(
        targets = mapOf("com.example.shop" to TargetEntry("com.example.shop", "Example Shop", 1, listOf(rec.navId))),
        navigations = mapOf(rec.navId to rec),
    )

    @Test fun findsMatchingNavigationAndIgnoresNoise() {
        val hit = NavOpening.find(state(), "帮我 buy coffee")
        assertNotNull(hit)
        assertEquals("nav-abc123", hit!!.record.navId)
        assertEquals(Lane.fast, hit.lane)
        assertTrue(hit.score >= NavIndex.MIN_MATCH_SCORE)
        // 无关请求不命中(分数过不了门槛)
        assertNull(NavOpening.find(state(), "帮我订一张去上海的机票"))
        assertNull(NavOpening.find(state(), "   "))
    }

    @Test fun planTextCarriesStepsAndReportInstruction() {
        val hit = NavOpening.find(state(), "帮我 buy coffee")!!
        val text = NavOpening.text(hit)
        assertTrue(text, text.contains("Navigation nav-abc123 (lane fast, confidence 1.00)"))
        assertTrue(text, text.contains("target: Example Shop"))
        assertTrue(text, text.contains("""1. launch_app args={"package":"com.example.shop"}"""))
        assertTrue(text, text.contains("""2. tap 「Coffee」 args={"text":"美式"} → verify "Coffee list""""))
        assertTrue(text, text.contains("nav_report_step"))
        assertTrue(text, !text.contains("stale"))
    }

    @Test fun staleNavigationGetsWarningLine() {
        val hit = NavOpening.find(state(nav(stale = true, conf = 0.9)), "buy coffee")!!
        assertEquals(Lane.learn, hit.lane)
        val text = NavOpening.text(hit)
        assertTrue(text, text.contains("This navigation is stale"))
        // 警告单独一行,不粘到 Plan: 上
        assertTrue(text, text.contains("clear the stale mark.\nPlan:"))
    }

    @Test fun destructiveNavigationWithholdsArgsAndWarnsBeforeReplay() {
        val danger = nav(goal = "delete newest screenshot", id = "nav-del001").copy(
            title = "Delete newest screenshot",
            macro = listOf(MacroStep(1, TraceAction.tap, "删除", argsJson = """{"x":100,"y":200,"id":"1000016692"}""",
                fromPage = "p1", toPage = "p2")),
        )
        val st = NavGraphState(
            targets = mapOf("com.example.shop" to TargetEntry("com.example.shop", "Example Shop", 1, listOf(danger.navId))),
            navigations = mapOf(danger.navId to danger),
        )
        val hit = NavOpening.find(st, "delete newest screenshot")!!
        assertTrue(ReuseRouter.isDestructive(hit.record))
        val steps = ReuseRouter.planSteps(hit.record)
        val tap = steps.single { it.action == TraceAction.tap }
        assertTrue(tap.destructive)
        assertNull(tap.argsJson)
        val text = NavOpening.text(hit)
        assertTrue(text, text.contains("[irreversible: re-locate and verify target; args withheld]"))
        assertTrue(text, text.contains("SAFETY: this navigation contains irreversible steps"))
        assertFalse(text, text.contains("1000016692"))
        assertFalse(text, text.contains(""""x":100"""))
    }
}
