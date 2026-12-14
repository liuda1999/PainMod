package com.wangzan101.mika.about

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import java.net.URLEncoder

/** PainMod 对外的联系方式:反馈邮箱。仓库地址只随更新渠道用(关于页不放仓库链接)。换地址只改这一处。 */
object MikaLinks {
    /** 反馈邮箱:关于页与自检页的「反馈问题」都发到这里。 */
    const val CONTACT_EMAIL = "sou21458932@163.com"

    /** 检查更新指向本定制版仓库的发布页(2026-12-14 恢复,原指向上游 wangzan101/Mika);
     *  直连 GitHub API 不登录,每小时有次数限制,镜像设置照常可用。 */
    const val LATEST_RELEASE_API = "https://api.github.com/repos/liuda1999/PainMod/releases/latest"
    const val RELEASES = "https://github.com/liuda1999/PainMod/releases"

    /** 反馈时预先填进邮件正文的设备与版本信息。 */
    data class Device(
        val manufacturer: String,
        val model: String,
        val androidRelease: String,
        val sdk: Int,
        val versionName: String,
        val build: String,
    )

    /** 预先填好的邮件正文:机型、安卓版本、PainMod 版本三行,下面留空几段给用户写。 */
    fun feedbackBody(d: Device): String {
        val model = if (d.model.startsWith(d.manufacturer, ignoreCase = true)) d.model else "${d.manufacturer} ${d.model}"
        return buildString {
            append(tr(R.string.issue_body, model.trim(), d.androidRelease, d.sdk, d.versionName, d.build))
        }
    }

    /**
     * 反馈邮件的 mailto 地址:收件人是 [CONTACT_EMAIL],主题带应用名,正文预填设备信息;
     * 参数按 URL 编码(空格写成 %20)。系统会弹邮件 App,没有邮件 App 时调用方提示兜底。
     */
    fun feedbackMailto(d: Device): String =
        feedbackMailto(CONTACT_EMAIL, "PainMod ${d.versionName} 反馈", feedbackBody(d))

    /** 纯函数版(不读 Android 资源),便于单测直接校验收件人与编码。 */
    internal fun feedbackMailto(email: String, subject: String, body: String): String =
        "mailto:$email?subject=${encode(subject)}&body=${encode(body)}"

    private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
