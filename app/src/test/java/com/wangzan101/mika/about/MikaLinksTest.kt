package com.wangzan101.mika.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 反馈入口回归(2026-12-13 关于页改邮箱反馈):
 * 收件人必须是作者邮箱,不再出现 GitHub 提问题的地址;中文主题与正文按 URL 编码。
 */
class MikaLinksTest {
    @Test fun feedbackMailtoTargetsAuthorMailbox() {
        val url = MikaLinks.feedbackMailto("sou21458932@163.com", "PainMod 0.0.1 反馈", "机型：Redmi\n遇到了什么问题")
        assertTrue("收件人是作者邮箱", url.startsWith("mailto:sou21458932@163.com?"))
        assertTrue("带主题参数", url.contains("subject="))
        assertTrue("带正文参数", url.contains("body="))
        assertFalse("不再指向 GitHub 提问题", url.contains("github.com"))
        assertFalse("参数里不能有裸空格", url.contains(" "))
    }

    @Test fun contactEmailIsTheAuthorMailbox() {
        assertEquals("sou21458932@163.com", MikaLinks.CONTACT_EMAIL)
    }

    @Test fun feedbackMailtoEncodesChinese() {
        val url = MikaLinks.feedbackMailto(MikaLinks.CONTACT_EMAIL, "版本反馈", "机型：测试")
        // 中文按 UTF-8 百分号编码,不应原样留在地址里
        assertFalse(url.contains("版本"))
        assertTrue(url.contains("%E7%89%88%E6%9C%AC"))
    }
}
