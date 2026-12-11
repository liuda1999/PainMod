package com.wangzan101.mika.about

import org.junit.Rule
import com.wangzan101.mika.i18n.ChineseTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

class MikaLinksTest {
    @get:Rule val texts = ChineseTexts()

    private val device = MikaLinks.Device("Google", "Pixel 8", "14", 34, "0.1.0", "65fcf92")

    @Test
    fun bodyHasThreePrefilledLines() {
        val lines = MikaLinks.issueBody(device).lines()
        assertEquals("- 机型：Google Pixel 8", lines[0])
        assertEquals("- 安卓版本：14（SDK 34）", lines[1])
        assertEquals("- 痛苦模组 版本：0.1.0（构建 65fcf92）", lines[2])
        assertTrue(lines.contains("### 遇到了什么问题"))
        assertTrue(lines.contains("### 做了哪几步"))
        assertTrue(lines.contains("### 期望是什么样"))
        // 诊断信息不自动带上:只提示用户去哪里复制
        assertTrue(lines.contains("### 诊断信息"))
        assertTrue(lines.contains("（可选）在 痛苦模组「关于 › 反馈问题 › 复制诊断信息」复制后粘贴在这里"))
    }

    /** 型号里已经带厂商名时不重复写。 */
    @Test
    fun modelNotDoubled() {
        val body = MikaLinks.issueBody(device.copy(manufacturer = "samsung", model = "SAMSUNG SM-S9180"))
        assertTrue(body.startsWith("- 机型：SAMSUNG SM-S9180\n"))
    }

    /** 更新渠道已摘除:仓库地址暂空,等本项目仓库就绪再填回这里。 */
    @Test
    fun updateChannelIsBlankedOut() {
        for (link in listOf(
            MikaLinks.REPO, MikaLinks.REPO_LABEL, MikaLinks.README, MikaLinks.RELEASES,
            MikaLinks.NEW_ISSUE, MikaLinks.X, MikaLinks.X_HANDLE, MikaLinks.LATEST_RELEASE_API,
        )) {
            assertEquals("", link)
        }
    }

    @Test
    fun issueUrlIsEncoded() {
        val url = MikaLinks.issueUrl(device)
        // 更新渠道暂空:NEW_ISSUE 前缀为空,这里只验证「标题与正文走 URL 编码」的行为
        assertTrue(url.startsWith("${MikaLinks.NEW_ISSUE}?title=&body="))
        val query = url.substringAfter('?')
        assertFalse("no raw spaces or newlines", query.any { it == ' ' || it == '\n' || it == '+' })
        assertFalse("no raw non-ASCII", query.any { it.code > 127 })
        val body = URLDecoder.decode(query.substringAfter("body="), "UTF-8")
        assertEquals(MikaLinks.issueBody(device), body)
    }
}
