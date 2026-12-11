package com.wangzan101.mika.settings.ui

/**
 * 设置里能进入的子页面,三层结构:[Home] 是设置首页,[Actions]/[Skills]/[PersonaCategory]/[AdvancedCategory]
 * 是四个类目页(模型类由 Activity 的 Route.Models 承担,通话设置随模型类走 Activity 的 Route.Calls),
 * 其余是挂在类目页下的子页面。
 */
internal enum class SettingsPage {
    Home, Actions, Skills, PersonaCategory, AdvancedCategory,
    AppAccess, SmsLogin, PhoneOps, MessagingChannels, Wechat, Telegram, Discord, Slack,
    DuringWork, AppPace, Capsule, CapsuleEntries, Language, Notifications, Recommendations,
    Checklists, Workflows, Sandbox, Plugins, EnvVars, Recovery, SelfCheck, ComputerAccess,
    McpServers, Root, Developer, DeviceDirectories, RunStats, Proactive, Backup, Pause,
}

/**
 * 子页的上一层。顶栏返回按钮和系统返回键都按这张表走,不要在各子页各记一遍——
 * 两处各写一套就会漏,返回时直接跳回所属类目页。[Home] 没有上一层,返回自己。
 */
internal fun SettingsPage.parent(): SettingsPage = when (this) {
    SettingsPage.Home -> SettingsPage.Home
    SettingsPage.Actions, SettingsPage.Skills, SettingsPage.PersonaCategory, SettingsPage.AdvancedCategory -> SettingsPage.Home
    // 行动类:手机操作、定时任务、消息渠道、主动能力、任务运行、通知、应用访问、短信验证码登录
    SettingsPage.PhoneOps, SettingsPage.MessagingChannels, SettingsPage.Proactive, SettingsPage.DuringWork,
    SettingsPage.Notifications, SettingsPage.AppAccess, SettingsPage.SmsLogin -> SettingsPage.Actions
    // 技能类:任务推荐、插件、电脑访问/MCP、沙箱与环境变量(小应用走 Activity 的 Route.MiniApps)
    SettingsPage.Recommendations, SettingsPage.Sandbox, SettingsPage.Plugins, SettingsPage.EnvVars,
    SettingsPage.ComputerAccess, SettingsPage.McpServers -> SettingsPage.Skills
    // 人格类:记忆、备份(人设走 Activity 的 Route.Persona)
    SettingsPage.Backup -> SettingsPage.PersonaCategory
    // 高级类:语言与外观、胶囊、恢复、Root、开发者选项(暂停与关于暂时仍在首页,Task 7 随高级页编排)
    SettingsPage.Language, SettingsPage.Capsule, SettingsPage.Recovery, SettingsPage.Root,
    SettingsPage.Developer -> SettingsPage.AdvancedCategory
    SettingsPage.Pause -> SettingsPage.Home
    SettingsPage.Wechat, SettingsPage.Telegram, SettingsPage.Discord, SettingsPage.Slack -> SettingsPage.MessagingChannels
    SettingsPage.AppPace -> SettingsPage.DuringWork
    SettingsPage.CapsuleEntries -> SettingsPage.Capsule
    SettingsPage.Checklists, SettingsPage.Workflows -> SettingsPage.Recommendations
    SettingsPage.SelfCheck -> SettingsPage.Recovery
    SettingsPage.DeviceDirectories, SettingsPage.RunStats -> SettingsPage.Developer
}

/** Depth in the settings hierarchy for directional NavSlide transitions. */
internal fun SettingsPage.depth(): Int = when (this) {
    SettingsPage.Home -> 0
    else -> 1 + parent().depth()
}
