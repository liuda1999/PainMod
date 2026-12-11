package com.wangzan101.mika.miniapp

import org.junit.Assert.assertEquals
import org.junit.Test

/** 删小应用的几步：先撤计划，撤不掉就整个不删。 */
class MiniAppDeleteTest {
    @Test fun stepsRunInOrder() {
        val done = mutableListOf<String>()
        MiniApps.deleteSteps({ done += "feeds" }, { done += "shortcut" }, { done += "store" })
        assertEquals(listOf("feeds", "shortcut", "store"), done)
    }

    @Test fun feedsThatCannotBeRemovedStopTheDelete() {
        // 计划撤不掉还删存储的话，计划会以「不在了」的小应用一次次跑：整个不删、往外抛
        val done = mutableListOf<String>()
        val thrown = runCatching {
            MiniApps.deleteSteps({ error("triggers file locked") }, { done += "shortcut" }, { done += "store" })
        }.exceptionOrNull()
        assertEquals("triggers file locked", thrown?.message)
        assertEquals(emptyList<String>(), done)
    }
}
