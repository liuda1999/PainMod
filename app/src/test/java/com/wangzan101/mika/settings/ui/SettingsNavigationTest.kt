package com.wangzan101.mika.settings.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置子页的上一层:顶栏返回按钮和系统返回键共用 [parent] 这一张表。
 * 五类信息架构:首页 → 类目页(行动/技能/人格/高级) → 子页面;类目页的上一层是首页。
 */
class SettingsNavigationTest {
    @Test
    fun subPagesReturnToThePageTheyCameFrom() {
        assertEquals(SettingsPage.Home, SettingsPage.Home.parent())

        // 模型类与通话设置由 Activity 的 Route.Models / Route.Calls 承担;四个类目页加上暂留首页的暂停都回到首页
        for (page in listOf(
            SettingsPage.Actions, SettingsPage.Skills, SettingsPage.PersonaCategory, SettingsPage.AdvancedCategory,
            SettingsPage.Pause,
        )) assertEquals("$page 应返回设置首页", SettingsPage.Home, page.parent())

        for (page in listOf(
            SettingsPage.PhoneOps, SettingsPage.MessagingChannels, SettingsPage.Proactive, SettingsPage.DuringWork,
            SettingsPage.Notifications, SettingsPage.AppAccess, SettingsPage.SmsLogin,
        )) assertEquals("$page 应返回行动类目页", SettingsPage.Actions, page.parent())

        for (page in listOf(
            SettingsPage.Recommendations, SettingsPage.Sandbox, SettingsPage.Plugins, SettingsPage.EnvVars,
            SettingsPage.ComputerAccess, SettingsPage.McpServers,
        )) assertEquals("$page 应返回技能类目页", SettingsPage.Skills, page.parent())

        assertEquals(SettingsPage.PersonaCategory, SettingsPage.Backup.parent())

        for (page in listOf(
            SettingsPage.Language, SettingsPage.Capsule, SettingsPage.Recovery, SettingsPage.Root, SettingsPage.Developer,
        )) assertEquals("$page 应返回高级类目页", SettingsPage.AdvancedCategory, page.parent())

        for (page in listOf(
            SettingsPage.Wechat, SettingsPage.Telegram, SettingsPage.Discord, SettingsPage.Slack,
        )) assertEquals("$page 应返回消息渠道", SettingsPage.MessagingChannels, page.parent())

        assertEquals(SettingsPage.DuringWork, SettingsPage.AppPace.parent())
        assertEquals(SettingsPage.Capsule, SettingsPage.CapsuleEntries.parent())
        assertEquals(SettingsPage.Recommendations, SettingsPage.Checklists.parent())
        assertEquals(SettingsPage.Recommendations, SettingsPage.Workflows.parent())
        assertEquals(SettingsPage.Recovery, SettingsPage.SelfCheck.parent())
        assertEquals(SettingsPage.Developer, SettingsPage.DeviceDirectories.parent())
        assertEquals(SettingsPage.Developer, SettingsPage.RunStats.parent())
    }

    /** 每一页都能顺着上一层回到设置首页,没有环,也不会卡在中间。 */
    @Test
    fun everyPageReachesHomeWithoutCycles() {
        for (page in SettingsPage.entries) {
            var current = page
            val seen = mutableSetOf<SettingsPage>()
            while (current != SettingsPage.Home) {
                assertTrue("$page 的返回链有环:$seen", seen.add(current))
                current = current.parent()
            }
        }
    }
}
