package com.wangzan101.mika.core.navgraph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavIndexTest {
    private fun nav(navId: String, goal: String, conf: Double = 1.0, heat: Int = 0, stale: Boolean = false) =
        NavigationRecord(navId, "com.example.shop", goal, title = if (navId == "nav-2") "Return an order" else "",
            createdAtMs = 1, updatedAtMs = 1, entryPageId = "p1",
            pages = listOf(PageNode("p1")), edges = emptyList(), macro = emptyList(),
            stats = NavStats(conf = conf, heat = heat, stale = stale))

    private val state = NavGraphState(
        targets = mapOf("com.example.shop" to TargetEntry("com.example.shop", "Shop", 1, listOf("nav-1", "nav-2"))),
        navigations = mapOf("nav-1" to nav("nav-1", "buy coffee"), "nav-2" to nav("nav-2", "return an order")),
    )

    @Test fun tokensSplitEnglishAndChinese() {
        assertEquals(setOf("buy", "支付宝", "支", "付", "宝"), NavIndex.tokens("Buy 支付宝"))
    }

    @Test fun laneFollowsConfidenceAndStale() {
        assertEquals(Lane.fast, NavIndex.lane(NavStats(conf = 0.9)))
        assertEquals(Lane.hybrid, NavIndex.lane(NavStats(conf = 0.6)))
        assertEquals(Lane.learn, NavIndex.lane(NavStats(conf = 0.2)))
        assertEquals(Lane.learn, NavIndex.lane(NavStats(conf = 0.9, stale = true)))
    }

    @Test fun matchRanksByOverlapAndStats() {
        val best = NavIndex.matchNavigation(state, "com.example.shop", "帮我把订单退了 return")
        assertEquals("nav-2", best!!.first.navId)
        assertNull(NavIndex.matchNavigation(state, "com.example.shop", "completely unrelated words"))
        assertNull(NavIndex.matchNavigation(state, "com.example.other", "buy coffee"))
    }

    @Test fun resolveTargetsFindsAndRanks() {
        val hits = NavIndex.resolveTargets(state, "在 shop 里买咖啡 buy")
        assertEquals("com.example.shop", hits.first().first.targetId)
        // 目标名命中有加成;完全无关的意图不给目标
        assertTrue(NavIndex.resolveTargets(state, "no relation at all here").isEmpty())
    }

    @Test fun relearnUsesPureOverlap() {
        // 置信度掉了不影响重学认定;换了说法重合不够就另建
        val dropped = NavGraphState(
            targets = state.targets,
            navigations = mapOf("nav-1" to nav("nav-1", "buy coffee", conf = 0.4)),
        )
        assertEquals("nav-1", NavIndex.relearnTarget(dropped, "com.example.shop", "buy coffee")?.navId)
        assertNull(NavIndex.relearnTarget(dropped, "com.example.shop", "track a parcel"))
    }

    @Test fun staleAndLowHeatPenalizeScore() {
        val fresh = nav("nav-1", "buy coffee")
        val stale = nav("nav-1", "buy coffee", conf = 0.6, heat = 5, stale = true)
        val tokens = NavIndex.tokens("buy coffee")
        assertTrue(NavIndex.score(stale, tokens) < NavIndex.score(fresh, tokens))
        assertEquals(0.0, NavIndex.score(fresh, emptySet()), 1e-9)
    }
}
