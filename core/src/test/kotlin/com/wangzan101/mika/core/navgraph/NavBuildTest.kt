package com.wangzan101.mika.core.navgraph

import com.wangzan101.mika.core.learn.replay.Anchors
import com.wangzan101.mika.core.learn.replay.Selector
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.screen.observation.Place
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavBuildTest {
    private fun sub() = NavFixtures.submission()

    @Test fun cleanSubmissionPasses() {
        assertEquals(emptyList<String>(), NavBuild.validate(sub(), null))
        assertEquals(emptyList<String>(), NavBuild.validate(sub(), TraceDeriver.derive("r", NavFixtures.traceEvents())))
    }

    @Test fun otherRegionMustStayAggregate() {
        val s = sub().copy(drafts = sub().drafts.map { d ->
            d.copy(regions = d.regions.map { r -> if (r.role == "other") r.copy(elements = listOf(DraftElement("x1", "icon", "Trash"))) else r })
        })
        assertTrue(NavBuild.validate(s, null).any { "other region" in it && "must not carry element details" in it })
    }

    @Test fun uiTreeMustCoverExactlyTargetElements() {
        val s = sub().copy(drafts = sub().drafts.map { d ->
            if (d.draftId == "d1") d.copy(uiTree = d.uiTree.dropLast(1)) else d
        })
        assertTrue(NavBuild.validate(s, null).any { "uiTree" in it })
    }

    @Test fun sourceImageMustBelongToTheTrace() {
        val trace = TraceDeriver.derive("r", NavFixtures.traceEvents())
        assertTrue(NavBuild.validate(sub(), trace).none { "sourceImage" in it })
        val bad = sub().copy(drafts = sub().drafts.map { if (it.draftId == "d2") it.copy(sourceImage = "999") else it })
        assertTrue(NavBuild.validate(bad, trace).any { "not a screenshot" in it })
        val notANumber = sub().copy(drafts = sub().drafts.map { if (it.draftId == "d2") it.copy(sourceImage = "shot.png") else it })
        assertTrue(NavBuild.validate(notANumber, trace).any { "must be a screenshot id" in it })
    }

    @Test fun referencesMustResolve() {
        val s = sub().copy(design = sub().design!!.copy(
            entryPageId = "pX",
            transitions = sub().design!!.transitions.map { it.copy(toPage = "pZ", status = "maybe", elementId = "eX") },
        ))
        val problems = NavBuild.validate(s, null)
        assertTrue(problems.any { "entryPageId" in it })
        assertTrue(problems.any { "unknown to page" in it })
        assertTrue(problems.any { "status" in it })
        assertTrue(problems.any { "elementId" in it })
    }

    @Test fun depthIsBounded() {
        val pages = (1..10).map { i -> MergedPage(pageId = "x$i", title = "x$i", draftIds = listOf("d1"), uiTree = listOf(UiNode("e1", "button", "Menu"))) }
        val hierarchy = (0..9).map { i ->
            if (i == 0) PageHierarchy("x1", 0) else PageHierarchy("x${i + 1}", i, "x$i")
        }
        val s = sub().copy(mergedPages = sub().mergedPages + pages,
            design = sub().design!!.copy(pageHierarchy = sub().design!!.pageHierarchy + hierarchy))
        assertTrue(NavBuild.validate(s, null).any { "depth" in it })
    }

    @Test fun draftsMustLandInAPage() {
        val s = sub().copy(mergedPages = sub().mergedPages.map { if (it.pageId == "p2") it.copy(draftIds = emptyList()) else it })
        assertTrue(NavBuild.validate(s, null).any { "not merged into any page" in it })
    }

    @Test fun buildAddsNavigationUnderDerivedTarget() = runBlocking {
        val trace = TraceDeriver.derive("r", NavFixtures.traceEvents())
        val outcome = NavBuild.build(sub().copy(targetId = null, goal = null), trace, NavGraphState(), 100L, hashOf = { null })
        val nav = project(outcome.events).navigations.getValue(outcome.navId)
        assertEquals("com.example.shop", nav.targetId)
        assertEquals("buy coffee", nav.goal)
        assertEquals(1, nav.version)
        assertEquals("p1", nav.entryPageId)
        assertEquals(2, nav.pages.size)
        assertEquals(1, nav.edges.size)
        assertEquals("Coffee", nav.edges[0].elementText)
        // 宏:跳转和轨迹里的 tap 对上,带上脱敏参数、目标文字与到达后的画面
        assertEquals(1, nav.macro.size)
        assertEquals(TraceAction.tap, nav.macro[0].action)
        assertEquals("Coffee", nav.macro[0].elementText)
        // 一次性的 ref/snapshotId 不进宏;剥完没有可复用参数时为 null
        assertNull(nav.macro[0].argsJson)
        assertEquals(3, nav.macro[0].sourceMediaId)
        assertEquals("Coffee list", nav.macro[0].verifyText)
        assertEquals("p2", nav.macro[0].toPage)
        assertEquals(listOf(1, 2), nav.mediaIds)
    }

    @Test fun stableArgsDropsOneShotKeysOnly() {
        assertEquals("""{"text":"美式"}""", NavBuild.stableArgs("""{"text":"美式","ref":"@e2","snapshotId":"1","reason":"点单"}"""))
        assertNull(NavBuild.stableArgs("""{"ref":"@e2","snapshotId":"1"}"""))
        assertNull(NavBuild.stableArgs(null))
        assertNull(NavBuild.stableArgs(""))
        assertNull(NavBuild.stableArgs("not json"))
    }

    @Test fun sourceImageAcceptsNumberOrString() {
        val numeric = NavFixtures.SUBMISSION_JSON.replace("\"sourceImage\": \"1\"", "\"sourceImage\": 1")
        val parsed = NavJson.decodeFromString(NavSubmission.serializer(), numeric)
        assertEquals("1", parsed.drafts[0].sourceImage)
        val missing = NavFixtures.SUBMISSION_JSON.replace("\"sourceImage\": \"1\",", "")
        assertTrue(missing != NavFixtures.SUBMISSION_JSON)
        try {
            NavJson.decodeFromString(NavSubmission.serializer(), missing)
            org.junit.Assert.fail("should throw")
        } catch (e: Exception) {
            assertTrue(e.message!!, "sourceImage" in e.message!!)
        }
        val wrong = NavFixtures.SUBMISSION_JSON.replace("\"sourceImage\": \"1\"", "\"sourceImage\": {\"id\":1}")
        try {
            NavJson.decodeFromString(NavSubmission.serializer(), wrong)
            org.junit.Assert.fail("should throw")
        } catch (e: Exception) {
            assertTrue(e.message!!, "screenshot id" in e.message!!)
        }
    }

    @Test fun macroAlignsByActionAndTextAndStripsVolatileArgs() = runBlocking {
        val events = listOf(
            RunEvent.TaskStarted(1, "buy coffee\n第二行很长的补充说明", "m"),
            RunEvent.ModelReply(2, 1, "打开", "phone_launch_app", """{"package":"com.example.shop"}""", null, null, null),
            RunEvent.ToolResult(3, 1, "phone_launch_app", "{}", true, 1, durationMs = 10),
            RunEvent.Media(4, 1, 1, "com.example.shop"),
            RunEvent.Observed(5, 1, "Home screen", id = 1, place = Place.app("com.example.shop")),
            // 探索时先点了一下别的(Latte):只按动作顺序配会把参数串到这一步
            RunEvent.ModelReply(6, 2, "先看看拿铁", "phone_tap", """{"ref":"@e1","text":"拿铁"}""", null, null, null),
            RunEvent.ToolResult(7, 2, "phone_tap", "{}", true, null, durationMs = 10),
            RunEvent.ActionTarget(8, 2, "phone_tap", """{"ref":"@e1","text":"拿铁"}""",
                Selector("button", "Latte", null, emptyList(), 1), Anchors(null, listOf("Home")), Anchors("com.example.shop", listOf("Latte")), true),
            RunEvent.ModelReply(9, 3, "点咖啡", "phone_tap", """{"ref":"@e2","text":"美式","snapshotId":"1","reason":"下单"}""", null, null, null),
            RunEvent.ToolResult(10, 3, "phone_tap", "{}", true, null, durationMs = 10),
            RunEvent.ActionTarget(11, 3, "phone_tap", """{"ref":"@e2","text":"美式","snapshotId":"1","reason":"下单"}""",
                Selector("button", "Coffee", null, emptyList(), 1), Anchors(null, listOf("Home")), Anchors("com.example.shop", listOf("Coffee list")), true),
            RunEvent.TaskPlayback(12, 3, "phone_tap", "h", 2, 3, com.wangzan101.mika.core.run.record.PlaybackMark("tap", 100, 200), true),
            RunEvent.Media(13, 3, 2, "com.example.shop"),
            RunEvent.Media(14, 3, 3, "com.example.shop"),
            RunEvent.TaskEnded(15, "succeeded", "办好了"),
        )
        val trace = TraceDeriver.derive("r", events)
        // goal 归一化:只留首行
        assertEquals("buy coffee", trace.goal)
        val outcome = NavBuild.build(NavFixtures.submission(), trace, NavGraphState(), 100L)
        val nav = project(outcome.events).navigations.getValue(outcome.navId)
        assertEquals(1, nav.macro.size)
        assertEquals("Coffee", nav.macro[0].elementText)
        // 宏配到的是「Coffee」那一下:参数保留业务键,剥掉 ref/snapshotId/reason;来源画面也是那一步之后的
        assertEquals("""{"text":"美式"}""", nav.macro[0].argsJson)
        assertEquals(3, nav.macro[0].sourceMediaId)
    }

    @Test fun sameGoalReplacesWithDiff() = runBlocking {
        val trace = TraceDeriver.derive("r", NavFixtures.traceEvents())
        val first = NavBuild.build(sub(), trace, NavGraphState(), 100L)
        val second = NavBuild.build(sub(), trace, project(first.events), 200L)
        assertTrue(second.replaced)
        assertEquals(first.navId, second.navId)
        val nav = project(second.events).navigations.getValue(first.navId)
        assertEquals(2, nav.version)
        assertEquals(100L, nav.createdAtMs)
        assertEquals(200L, nav.updatedAtMs)
        assertFalse(second.diff!!.changed)
        // 改了一页的标题 → 重学带得出变化
        val changed = sub().copy(mergedPages = sub().mergedPages.map { if (it.pageId == "p1") it.copy(title = "Home v2") else it })
        val third = NavBuild.build(changed, trace, project(first.events + second.events), 300L)
        assertTrue(third.replaced)
        assertTrue("p1" in third.diff!!.changedPages)
    }

    @Test fun differentGoalAddsNewNavigationUnderSameTarget() = runBlocking {
        val trace = TraceDeriver.derive("r", NavFixtures.traceEvents())
        val first = NavBuild.build(sub(), trace, NavGraphState(), 100L)
        val second = NavBuild.build(sub().copy(goal = "return an order"), trace, project(first.events), 200L)
        assertFalse(second.replaced)
        assertTrue(second.navId != first.navId)
    }

    @Test fun dhashLandsOnPagesWhenDecoderGivesBytes() = runBlocking {
        val trace = TraceDeriver.derive("r", NavFixtures.traceEvents())
        val outcome = NavBuild.build(sub(), trace, NavGraphState(), 1L,
            hashOf = { DHash.hash(TEST_DECODER.gray(it)!!) },
            mediaOf = { if (it == "1") byteArrayOf(7) else null })
        val nav = project(outcome.events).navigations.getValue(outcome.navId)
        assertNotNull(nav.pages[0].dhash)
        assertNull(nav.pages[1].dhash)
    }

    @Test fun invalidSubmissionThrowsWithProblems() = runBlocking {
        val broken = sub().copy(design = sub().design!!.copy(entryPageId = "pX"))
        try {
            NavBuild.build(broken, null, NavGraphState(), 1L)
            org.junit.Assert.fail("should throw")
        } catch (e: NavBuild.Invalid) {
            assertTrue(e.problems.any { "entryPageId" in it })
        }
    }

    @Test fun targetCapacityIsBounded() {
        var state = NavGraphState()
        val events = mutableListOf<GraphEvent>()
        repeat(NavBuild.MAX_NAVS_PER_TARGET) { i ->
            events += NavigationAdded(i.toLong(), NavigationRecord(
                navId = "nav-$i", targetId = "com.example.shop", goal = "goal $i", createdAtMs = 1, updatedAtMs = 1,
                entryPageId = "p1", pages = listOf(PageNode("p1")), edges = emptyList(), macro = emptyList()))
        }
        state = project(events)
        // validate 看不到 state;容量在 build 里拒
        try {
            runBlocking { NavBuild.build(sub(), TraceDeriver.derive("r", NavFixtures.traceEvents()), state, 1L) }
            org.junit.Assert.fail("should throw")
        } catch (e: NavBuild.Invalid) {
            assertTrue(e.problems.any { "navigations" in it })
        }
    }

    @Test fun navDiffReportsEdgeChanges() {
        val old = NavigationRecord("n", "t", "goal", createdAtMs = 1, updatedAtMs = 1, entryPageId = "p1",
            pages = listOf(PageNode("p1"), PageNode("p2")),
            edges = listOf(EdgeNode("p1", TraceAction.tap, "Coffee", "p2", "confirmed")))
        val fresh = old.copy(
            pages = listOf(PageNode("p1"), PageNode("p3")),
            edges = listOf(EdgeNode("p1", TraceAction.tap, "Coffee", "p3", "confirmed"), EdgeNode("p2", TraceAction.back, null, "p1", "confirmed")))
        val d = NavDiffer.diff(old, fresh)
        assertTrue("p2" in d.removedPages && "p3" in d.addedPages)
        assertTrue("p1|tap|Coffee|p3" in d.addedEdges)
        assertTrue("p2|back||p1" in d.addedEdges)
        assertTrue("p1|tap|Coffee|p2" in d.removedEdges)
        assertFalse(d.changedEdges.isNotEmpty())
    }
}
