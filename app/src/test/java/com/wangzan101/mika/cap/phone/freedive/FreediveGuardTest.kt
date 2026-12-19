package com.wangzan101.mika.cap.phone.freedive

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 敏感词表与坐标补点拦截(改编自 Freedive)的纯 JVM 回归。 */
class FreediveGuardTest {
    @Test
    fun riskyControlsAreCaughtAcrossLanguages() {
        // protectedLabel:中英日韩等
        assertTrue(riskyControl("Enter password", null))
        assertTrue(riskyControl("请输入验证码", "com.app:id/auth_code_input"))
        assertTrue(riskyControl("認証コード", null))
        assertTrue(riskyControl(null, "com.bank:id/card_number"))
        // 已知边界:上游词表没有日文「カード番号」(只有 暗証番号/パスワード/認証コード)
        assertFalse(riskyControl("カード番号", null))
        // consequential:删除/支付/发送…
        assertTrue(riskyControl("Delete", null))
        assertTrue(riskyControl("确认付款", null))
        assertTrue(riskyControl("Send", null))
        // externalAction:subscribe / place order 等
        assertTrue(riskyControl("Subscribe now", null))
        assertTrue(riskyControl("Place order", null))
    }

    @Test
    fun harmlessControlsPass() {
        assertFalse(riskyControl("Settings", null))
        assertFalse(riskyControl("首页", null))
        assertFalse(riskyControl("每日精选", null))
        assertFalse(riskyControl("Refresh", "com.app:id/refresh_button"))
        assertFalse(riskyControl("", null))
        assertFalse(riskyControl(null, null))
    }

    @Test
    fun wordBoundariesDoNotOverreach() {
        // "Newsletter" 含 "email" 词根但不是独立词;assword 片段不算 password
        assertFalse(riskyControl("Newsletter updates", null))
        assertFalse(riskyControl("Passion fruit", null))
        // 短动词词边界(组合记号):sil 只在整词命中
        assertTrue(riskyControl("Sil", null))
        assertFalse(riskyControl("Silikon", null))
    }

    @Test
    fun coordinateFallbackBlocksEditorsAndStates() {
        assertTrue(coordinateFallbackBlocked("标题", null, editor = true, checked = null))
        assertTrue(coordinateFallbackBlocked("开关", "com.app:id/sw", editor = false, checked = false))
        assertTrue(coordinateFallbackBlocked("删除", null, editor = false, checked = null))
        assertFalse(coordinateFallbackBlocked("Home", "com.app:id/nav_home", editor = false, checked = null))
    }

    @Test
    fun swipeBlocksCatchSlidersAndSensitiveTargets() {
        fun bar(editor: Boolean, checked: Boolean?, clickable: Boolean, long: Boolean, scroll: Boolean): Boolean =
            blocksSwipe(
                label = "亮度", resourceId = null, className = "android.widget.SeekBar",
                editor = editor, checked = checked, clickable = clickable,
                longClickable = long, scrollable = scroll, draggable = false, available = true,
            )
        // SeekBar 类名一律绕开(拖它会改变值)
        assertTrue(bar(editor = false, checked = null, clickable = true, long = false, scroll = false))
        // 普通容器不拦
        assertFalse(
            blocksSwipe(
                label = "列表", resourceId = null, className = "android.view.View",
                editor = false, checked = null, clickable = false,
                longClickable = false, scrollable = true, draggable = false, available = true,
            )
        )
        // 可拖拽元素绕开
        assertTrue(
            blocksSwipe(
                label = "拖我", resourceId = null, className = "android.view.View",
                editor = false, checked = null, clickable = false,
                longClickable = false, scrollable = false, draggable = true, available = true,
            )
        )
    }

    @Test
    fun verificationPromptsNeedAPerson() {
        assertTrue(verificationCue("Verify you are human"))
        assertTrue(verificationCue("人机验证"))
        assertFalse(verificationCue("Verizon store"))
        assertFalse(verificationCue(null))
    }

    @Test
    fun navigationAndSearchRecognition() {
        assertTrue(isNavigation("首页", null))
        assertTrue(isNavigation(null, "com.app:id/tab_messages"))
        assertFalse(isNavigation("转账给好友", null))
        assertTrue(isSearch("Search", null))
        assertTrue(isSearch("Search history", null))
        // 已知边界:mentions 按词边界设计,中文复合词「搜索历史」里的「搜索」不整词命中(上游原行为)
        assertFalse(isSearch("搜索历史", null))
        assertFalse(isSearch("设置", null))
    }
}
