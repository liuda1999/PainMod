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
        val best = NavIndex.matchNavigation(state, "com.example.shop", "return an order 退单")
        assertEquals("nav-2", best!!.first.navId)
        // 只重合一个词的噪声分(约 0.11)低于 MIN_MATCH_SCORE,不算命中
        assertNull(NavIndex.matchNavigation(state, "com.example.shop", "帮我把订单退了 return"))
        assertNull(NavIndex.matchNavigation(state, "com.example.shop", "completely unrelated words"))
        assertNull(NavIndex.matchNavigation(state, "com.example.other", "buy coffee"))
    }

    @Test fun minMatchScoreFiltersNoise() {
        assertEquals(0.30, NavIndex.MIN_MATCH_SCORE, 1e-9)
        // 目标名命中加成后过门槛,低分噪声被过滤
        assertEquals(listOf("com.example.shop"), NavIndex.resolveTargets(state, "在 shop 里买咖啡 buy").map { it.first.targetId })
        assertTrue(NavIndex.resolveTargets(state, "completely unrelated words").isEmpty())
    }

    @Test fun overlapWinsOverHeatWithinTarget() {
        // 同目标两条导航:一条热度高但重合低,一条热度为零但意图明确指着它 —— 按「最像」应选中后者
        val twoNavs = NavGraphState(
            targets = mapOf("com.example.shop" to TargetEntry("com.example.shop", "Shop", 1, listOf("nav-1", "nav-2"))),
            navigations = mapOf(
                // 高热度(用过 8 次)但 goal 与意图重合低
                "nav-1" to nav("nav-1", "打开设置应用并点按进入设备信息页", heat = 8),
                // 零热度但 goal 与意图重合高
                "nav-2" to nav("nav-2", "打开设置并进入WLAN页面查看当前网络连接"),
            ),
        )
        val intent = "打开设置里的WLAN页面，告诉我现在连的是什么网络"
        val best = NavIndex.matchNavigation(twoNavs, "com.example.shop", intent)
        assertEquals("nav-2", best!!.first.navId)
        // 语义几乎同样重合时才按分数(置信度/热度)挑
        val equalA = nav("nav-1", "buy coffee", heat = 8)
        val equalB = nav("nav-2", "buy coffee")
        val tie = NavGraphState(
            targets = mapOf("com.example.shop" to TargetEntry("com.example.shop", "Shop", 1, listOf("nav-1", "nav-2"))),
            navigations = mapOf("nav-1" to equalA, "nav-2" to equalB),
        )
        assertEquals("nav-1", NavIndex.matchNavigation(tie, "com.example.shop", "buy coffee")!!.first.navId)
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
