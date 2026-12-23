package com.wangzan101.mika.core.navgraph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NavStoreTest {
    private fun record(navId: String = "nav-1", goal: String = "buy coffee", conf: Double = 1.0, stale: Boolean = false) =
        NavigationRecord(navId, "com.example.shop", goal, createdAtMs = 1, updatedAtMs = 1, entryPageId = "p1",
            pages = listOf(PageNode("p1", title = "Home")), edges = listOf(EdgeNode("p1", TraceAction.tap, "Coffee", "p2", "confirmed")),
            macro = listOf(MacroStep(1, TraceAction.tap, "Coffee", argsJson = "{}", fromPage = "p1", toPage = "p2")),
            stats = NavStats(conf = conf, stale = stale))

    private fun events(): MutableList<GraphEvent> = mutableListOf(NavigationAdded(1, record()))

    @Test fun eventsProjectIntoState() {
        val s = project(listOf(
            TargetUpserted(1, "com.example.shop", "Shop"),
            NavigationAdded(2, record()),
            NavigationAdded(3, record("nav-2", goal = "return an order")),
            ReplayReported(4, "nav-1", 1, ok = true),
            ReplayReported(5, "nav-1", 1, ok = true, final = true),
        ))
        assertEquals(1, s.targets.size)
        assertEquals("Shop", s.targets.getValue("com.example.shop").label)
        assertEquals(setOf("nav-1", "nav-2"), s.targets.getValue("com.example.shop").navigations.toSet())
        val nav = s.navigations.getValue("nav-1")
        // 边:一次逐步成功 + 一次整趟成功 → 置信度保持 1.0,热度 +2
        assertEquals(1.0, nav.edges[0].conf, 1e-9)
        assertEquals(2, nav.edges[0].heat)
        assertEquals(1, nav.stats.heat)
        assertEquals(0, nav.stats.consecutiveFailRuns)
        assertFalse(nav.stats.stale)
        assertEquals(5L, nav.stats.lastUsedAtMs)
    }

    @Test fun failuresUpdateConfidenceAndMarkStale() {
        val events = events()
        events += ReplayReported(2, "nav-1", 1, ok = false)
        var nav = project(events).navigations.getValue("nav-1")
        // 逐步失败只动边:conf = 0.7,整趟计数不动
        assertEquals(0.7, nav.edges[0].conf, 1e-9)
        assertEquals(0, nav.stats.consecutiveFailRuns)
        events += ReplayReported(3, "nav-1", 1, ok = false, final = true)
        nav = project(events).navigations.getValue("nav-1")
        assertEquals(0.49, nav.edges[0].conf, 1e-9)
        assertEquals(0.7, nav.stats.conf, 1e-9)
        assertEquals(1, nav.stats.consecutiveFailRuns)
        assertFalse(nav.stats.stale)
        // 再失败一趟 → 连续 2 次 → stale
        events += ReplayReported(4, "nav-1", 1, ok = false, final = true)
        nav = project(events).navigations.getValue("nav-1")
        assertTrue(nav.stats.stale)
        assertEquals(2, nav.stats.consecutiveFailRuns)
        // 成功一趟 → 清 stale、重置计数、置信度回升
        events += ReplayReported(5, "nav-1", 1, ok = true, final = true)
        nav = project(events).navigations.getValue("nav-1")
        assertFalse(nav.stats.stale)
        assertEquals(0, nav.stats.consecutiveFailRuns)
        assertEquals(0.7 * 0.49 + 0.3, nav.stats.conf, 1e-9)
    }

    @Test fun replaceKeepsIdentityDeleteRemoves() {
        val events = events()
        events += listOf(NavigationReplaced(2, record().copy(version = 2)))
        var s = project(events)
        assertEquals(2, s.navigations.getValue("nav-1").version)
        assertEquals(1, s.navigations.getValue("nav-1").createdAtMs)
        // 删导航:目标目录里的清单跟着删
        events += listOf(NavigationDeleted(3, "nav-1"))
        s = project(events)
        assertNull(s.navigations["nav-1"])
        assertEquals(emptyList<String>(), s.targets.getValue("com.example.shop").navigations)
        // 删目标:它名下的导航一起没了
        val events2 = mutableListOf<GraphEvent>(
            TargetUpserted(1, "t", "T"), NavigationAdded(2, record().copy(targetId = "t")), NavigationDeleted(3, "nav-1"))
        events2 += listOf(NavigationAdded(4, record().copy(targetId = "t")), TargetDeleted(5, "t"))
        val s2 = project(events2)
        assertTrue(s2.targets.isEmpty())
        assertTrue(s2.navigations.isEmpty())
    }

    @Test fun storeRoundTripsThroughDisk() {
        val dir = File(java.nio.file.Files.createTempDirectory("navstore").toString())
        val store = NavGraphStore(dir, TEST_DECODER)
        assertTrue(store.appendAll(listOf(TargetUpserted(1, "com.example.shop", "Shop"), NavigationAdded(2, record()))))
        assertTrue(store.append(ReplayReported(3, "nav-1", 1, ok = true, final = true)))
        val state = store.state()
        assertEquals(1, state.navigations.size)
        assertEquals(1.0, state.navigations.getValue("nav-1").stats.conf, 1e-9)
        // 坏行跳过,其余照读
        File(dir, "events.jsonl").appendText("not json\n")
        assertEquals(1, store.state().navigations.size)
    }

    @Test fun unknownNavigationReportIsIgnored() {
        val s = project(listOf(ReplayReported(1, "gone", 1, ok = true, final = true)))
        assertTrue(s.navigations.isEmpty())
    }
}
