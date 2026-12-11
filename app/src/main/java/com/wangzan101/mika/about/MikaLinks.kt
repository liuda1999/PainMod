package com.wangzan101.mika.about

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import java.net.URLEncoder

/** PainMod 对外的地址都在这里:仓库、问题、检查更新用的两个来源。换地址只改这一处。 */
object MikaLinks {
    // 暂时空缺:后续填本项目 GitHub 仓库地址
    const val REPO = ""
    // 暂时空缺:后续填本项目 GitHub 仓库地址
    const val REPO_LABEL = ""
    // 暂时空缺:后续填本项目 GitHub 仓库地址
    const val README = ""
    // 暂时空缺:后续填本项目 GitHub 仓库地址
    const val RELEASES = ""
    // 暂时空缺:后续填本项目 GitHub 仓库地址
    const val NEW_ISSUE = ""
    // 暂时空缺:后续填本项目 GitHub 仓库地址
    const val X = ""
    // 暂时空缺:后续填本项目 GitHub 仓库地址
    const val X_HANDLE = ""
    // 暂时空缺:后续填本项目 GitHub 仓库地址
    /** 检查更新只问 GitHub 发布页(不登录,每小时有次数限制)。 */
    const val LATEST_RELEASE_API = ""

    /** 反馈时预先填进问题模板的设备与版本信息。 */
    data class Device(
        val manufacturer: String,
        val model: String,
        val androidRelease: String,
        val sdk: Int,
        val versionName: String,
        val build: String,
    )

    /** 预先填好的问题正文:机型、安卓版本、PainMod 版本三行,下面留空几段给用户写。 */
    fun issueBody(d: Device): String {
        val model = if (d.model.startsWith(d.manufacturer, ignoreCase = true)) d.model else "${d.manufacturer} ${d.model}"
        return buildString {
            append(tr(R.string.issue_body, model.trim(), d.androidRelease, d.sdk, d.versionName, d.build))
        }
    }

    /** 新建问题的地址,标题留空、正文预先填好;参数按 URL 编码(空格写成 %20)。 */
    fun issueUrl(d: Device): String = "$NEW_ISSUE?title=&body=${encode(issueBody(d))}"

    private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
