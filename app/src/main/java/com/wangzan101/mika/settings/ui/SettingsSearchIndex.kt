package com.wangzan101.mika.settings.ui

import com.wangzan101.mika.R
import com.wangzan101.mika.settings.ui.SettingsDestination.ModelRoute
import com.wangzan101.mika.settings.ui.SettingsDestination.Page

/**
 * 设置搜索能找到的页面和页内条目。顺序就是同分时的先后,按设置首页从上到下(模型/行动/技能/人格/高级五类)、再到各级子页排。
 *
 * 加了新的设置子页([SettingsPage]),在这里登记一条,或者在 [unindexedPages] 写明为什么不登记;
 * `SettingsSearchIndexTest` 会核对两边。条目的标题、所在位置和同义选项都用设置里本来的字符串资源,
 * 所以 13 种界面语言自动跟上,不另写关键词。
 */
internal object SettingsSearchIndex {
    private val MODEL = R.string.settings_model
    private val ACTIONS = R.string.settings_actions
    private val SKILLS = R.string.settings_skills
    private val PERSONA = R.string.persona_title
    private val ADVANCED = R.string.settings_advanced

    private fun pageItem(
        page: SettingsPage,
        key: String,
        title: Int,
        path: List<Int>,
        requires: SettingsRequirement? = null,
        aliases: List<Int> = emptyList(),
    ) = SettingsSearchEntry(key, Page(page, key), title, path, requires, aliases)

    private fun modelRoute(
        id: String,
        route: SettingsModelRoute,
        title: Int,
        path: List<Int> = listOf(MODEL),
    ) = SettingsSearchEntry(id, ModelRoute(route), title, path, SettingsRequirement.ModelSubPages)

    val entries: List<SettingsSearchEntry> = listOf(
        SettingsSearchEntry("models", SettingsDestination.Models, MODEL),
        modelRoute("usage", SettingsModelRoute.Usage, R.string.usage_title),
        modelRoute("voice_stt", SettingsModelRoute.Speech, R.string.voice_hub_stt, listOf(MODEL, R.string.voice_hub_group)),
        modelRoute("voice_tts", SettingsModelRoute.Voice, R.string.voice_hub_tts, listOf(MODEL, R.string.voice_hub_group)),
        modelRoute("call_mode", SettingsModelRoute.CallMode, R.string.voice_hub_call_mode, listOf(MODEL, R.string.voice_hub_group)),
        modelRoute("voice_services", SettingsModelRoute.VoiceServices, R.string.voice_hub_services, listOf(MODEL, R.string.voice_hub_group)),
        modelRoute("image_model", SettingsModelRoute.Image, R.string.role_image),
        modelRoute("video_model", SettingsModelRoute.Video, R.string.role_video),
        // 通话设置随模型类归 Activity 的 Route.Calls,搜索结果也从模型类目页这一路进
        SettingsSearchEntry("calls_settings", SettingsDestination.Calls, R.string.calls_title, listOf(MODEL), SettingsRequirement.CallsSettings),

        SettingsSearchEntry("actions", Page(SettingsPage.Actions), ACTIONS),
        SettingsSearchEntry("phone_ops", Page(SettingsPage.PhoneOps), R.string.settings_phone_ops, listOf(ACTIONS)),
        pageItem(SettingsPage.PhoneOps, SettingsFocusKey.ACCESSIBILITY, R.string.settings_a11y, listOf(ACTIONS, R.string.settings_phone_ops)),
        pageItem(SettingsPage.PhoneOps, SettingsFocusKey.SHIZUKU, R.string.phone_shizuku_group, listOf(ACTIONS, R.string.settings_phone_ops), SettingsRequirement.Recovery),
        pageItem(
            SettingsPage.PhoneOps,
            SettingsFocusKey.SHELL_TRANSPORT,
            R.string.phone_transport_title,
            listOf(ACTIONS, R.string.settings_phone_ops),
            SettingsRequirement.Recovery,
            aliases = listOf(R.string.phone_transport_wireless),
        ),
        SettingsSearchEntry("plans", SettingsDestination.Plans, R.string.drawer_plans, listOf(ACTIONS)),
        SettingsSearchEntry("messaging_channels", Page(SettingsPage.MessagingChannels), R.string.messaging_channels_title, listOf(ACTIONS)),
        SettingsSearchEntry("wechat", Page(SettingsPage.Wechat), R.string.wechat_title, listOf(ACTIONS, R.string.messaging_channels_title)),
        SettingsSearchEntry("telegram", Page(SettingsPage.Telegram), R.string.telegram_title, listOf(ACTIONS, R.string.messaging_channels_title)),
        SettingsSearchEntry("discord", Page(SettingsPage.Discord), R.string.discord_title, listOf(ACTIONS, R.string.messaging_channels_title)),
        SettingsSearchEntry("slack", Page(SettingsPage.Slack), R.string.slack_title, listOf(ACTIONS, R.string.messaging_channels_title)),
        SettingsSearchEntry("proactive", Page(SettingsPage.Proactive), R.string.proactive_title, listOf(ACTIONS)),
        SettingsSearchEntry("during_work", Page(SettingsPage.DuringWork), R.string.settings_during_work, listOf(ACTIONS)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.AUTONOMOUS, R.string.dev_autonomy, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.KEEP_SCREEN_ON, R.string.settings_keep_on, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.POCKET_GUARD, R.string.pocket_guard_title, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.POCKET_COMPLETION_LOCK, R.string.pocket_completion_lock_title, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.MUTE_TARGET, R.string.settings_mute, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.ANIMATIONS_OFF, R.string.settings_animations_off, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.STEP_LIMIT, R.string.settings_step_limit, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.TRIGGER_RUN_LIMIT, R.string.settings_trigger_run_limit, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.SANDBOX_BUDGET, R.string.settings_sandbox_budget, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.ATTACHMENT_LIMIT, R.string.settings_attachment_file_limit, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.WORKSPACE_LIMIT, R.string.settings_workspace_size_limit, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.TOKEN_BUDGET, R.string.settings_task_token_budget, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.SHOW_TASK_COST, R.string.settings_show_task_cost, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.PARALLEL_TASKS, R.string.settings_parallel, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.LOCK_SCREEN_TASKS, R.string.device_local_title, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.LOCK_SCREEN_CREDENTIAL, R.string.device_access_credential, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.SELF_CONFIG, R.string.settings_self_config, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.SELF_OPERATE, R.string.settings_self_operate, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.PIP_OPERATE, R.string.settings_pip_operate, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.EXTERNAL_SCHEDULE, R.string.settings_external_schedule, listOf(ACTIONS, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.OPERATING_PACE, R.string.settings_pace, listOf(ACTIONS, R.string.settings_during_work)),
        SettingsSearchEntry("app_pace", Page(SettingsPage.AppPace), R.string.settings_pace_per_app, listOf(ACTIONS, R.string.settings_during_work)),
        SettingsSearchEntry("notifications", Page(SettingsPage.Notifications), R.string.notifications_title, listOf(ACTIONS)),
        pageItem(SettingsPage.Notifications, SettingsFocusKey.SCHEDULED_QUIET, R.string.settings_scheduled_quiet, listOf(ACTIONS, R.string.notifications_title)),
        pageItem(SettingsPage.Notifications, SettingsFocusKey.LIVE_TASK_UPDATES, R.string.settings_live_task_updates, listOf(ACTIONS, R.string.notifications_title), SettingsRequirement.LiveTaskUpdates),
        SettingsSearchEntry("app_access", Page(SettingsPage.AppAccess), R.string.appaccess_title, listOf(ACTIONS)),
        SettingsSearchEntry("sms_login", Page(SettingsPage.SmsLogin), R.string.sms_login_title, listOf(ACTIONS)),

        SettingsSearchEntry("skills", Page(SettingsPage.Skills), SKILLS),
        SettingsSearchEntry("miniapps", SettingsDestination.MiniApps, R.string.miniapp_flag_title, listOf(SKILLS)),
        SettingsSearchEntry("recommendations", Page(SettingsPage.Recommendations), R.string.recommendations_title, listOf(SKILLS)),
        SettingsSearchEntry("checklists", Page(SettingsPage.Checklists), R.string.checklists_title, listOf(SKILLS, R.string.recommendations_title)),
        SettingsSearchEntry("workflows", Page(SettingsPage.Workflows), R.string.workflows_title, listOf(SKILLS, R.string.recommendations_title)),
        SettingsSearchEntry("plugins", Page(SettingsPage.Plugins), R.string.plugins_title, listOf(SKILLS, R.string.settings_extensions)),
        SettingsSearchEntry("computer_access", Page(SettingsPage.ComputerAccess), R.string.mcp_title, listOf(SKILLS, R.string.settings_extensions)),
        pageItem(SettingsPage.ComputerAccess, SettingsFocusKey.MCP_HISTORY, R.string.mcp_history_title, listOf(SKILLS, R.string.mcp_title)),
        pageItem(SettingsPage.ComputerAccess, SettingsFocusKey.REMOTE_DEVICE_ACCESS, R.string.device_access_title, listOf(SKILLS, R.string.mcp_title)),
        SettingsSearchEntry("mcp_servers", Page(SettingsPage.McpServers), R.string.mcp_servers_title, listOf(SKILLS, R.string.settings_extensions), SettingsRequirement.McpServers),
        SettingsSearchEntry("sandbox", Page(SettingsPage.Sandbox), R.string.settings_sandbox, listOf(SKILLS, R.string.settings_runtime), SettingsRequirement.Sandbox),
        pageItem(SettingsPage.Sandbox, SettingsFocusKey.SANDBOX_NETWORK, R.string.sandbox_network, listOf(SKILLS, R.string.settings_sandbox), SettingsRequirement.Sandbox),
        pageItem(SettingsPage.Sandbox, SettingsFocusKey.SANDBOX_USAGE, R.string.sandbox_usage, listOf(SKILLS, R.string.settings_sandbox), SettingsRequirement.Sandbox),
        pageItem(SettingsPage.Sandbox, SettingsFocusKey.SANDBOX_RESET, R.string.sandbox_reset, listOf(SKILLS, R.string.settings_sandbox), SettingsRequirement.Sandbox),
        SettingsSearchEntry("env_vars", Page(SettingsPage.EnvVars), R.string.env_vars_title, listOf(SKILLS)),

        SettingsSearchEntry("persona_category", Page(SettingsPage.PersonaCategory), PERSONA),
        SettingsSearchEntry("personas", SettingsDestination.Personas, R.string.persona_title, listOf(PERSONA), SettingsRequirement.Personas),
        SettingsSearchEntry("memory", SettingsDestination.Memory, R.string.memory_and_skills, listOf(PERSONA), SettingsRequirement.Memory),
        SettingsSearchEntry("backup", Page(SettingsPage.Backup), R.string.backup_title, listOf(PERSONA)),
        SettingsSearchEntry("auto_archive", SettingsDestination.AutoArchive, R.string.settings_auto_archive, listOf(PERSONA)),

        SettingsSearchEntry("advanced", Page(SettingsPage.AdvancedCategory), ADVANCED),
        SettingsSearchEntry("files", SettingsDestination.Files, R.string.file_library_title, listOf(ADVANCED)),
        SettingsSearchEntry("capsule", Page(SettingsPage.Capsule), R.string.capsule_settings_title, listOf(ADVANCED)),
        pageItem(SettingsPage.Capsule, SettingsFocusKey.CAPSULE_IDLE_OPACITY, R.string.capsule_idle_opacity, listOf(ADVANCED, R.string.capsule_settings_title)),
        pageItem(SettingsPage.Capsule, SettingsFocusKey.CAPSULE_CARD_SIZE, R.string.capsule_card_size, listOf(ADVANCED, R.string.capsule_settings_title)),
        pageItem(SettingsPage.Capsule, SettingsFocusKey.CAPSULE_HIDE_AT_EDGE, R.string.capsule_hide_at_edge, listOf(ADVANCED, R.string.capsule_settings_title)),
        pageItem(SettingsPage.Capsule, SettingsFocusKey.CAPSULE_HIDE_FULLSCREEN, R.string.capsule_hide_fullscreen, listOf(ADVANCED, R.string.capsule_settings_title)),
        pageItem(SettingsPage.Capsule, SettingsFocusKey.CAPSULE_QUICK_SETTINGS, R.string.capsule_tile_enabled, listOf(ADVANCED, R.string.capsule_settings_title)),
        SettingsSearchEntry("capsule_entries", Page(SettingsPage.CapsuleEntries), R.string.capsule_entries_title, listOf(ADVANCED, R.string.capsule_settings_title)),
        pageItem(SettingsPage.CapsuleEntries, SettingsFocusKey.CAPSULE_HOLD_TO_TALK, R.string.capsule_entries_hold_to_talk, listOf(ADVANCED, R.string.capsule_settings_title, R.string.capsule_entries_title)),
        SettingsSearchEntry("language", Page(SettingsPage.Language), R.string.settings_language_appearance, listOf(ADVANCED)),
        pageItem(
            SettingsPage.Language,
            SettingsFocusKey.APPEARANCE,
            R.string.appearance_group,
            listOf(ADVANCED, R.string.settings_language_appearance),
            aliases = listOf(R.string.appearance_light, R.string.appearance_dark),
        ),
        pageItem(SettingsPage.Language, SettingsFocusKey.ACCENT_COLOR, R.string.accent_group, listOf(ADVANCED, R.string.settings_language_appearance)),
        pageItem(SettingsPage.Language, SettingsFocusKey.BACKGROUND_SKIN, R.string.skin_group, listOf(ADVANCED, R.string.settings_language_appearance)),
        pageItem(SettingsPage.Language, SettingsFocusKey.CUSTOM_LOGO, R.string.logo_group, listOf(ADVANCED, R.string.settings_language_appearance)),
        pageItem(SettingsPage.Language, SettingsFocusKey.APP_LANGUAGE, R.string.language_title, listOf(ADVANCED, R.string.settings_language_appearance)),
        SettingsSearchEntry("personal", SettingsDestination.Personal, R.string.drawer_personal, listOf(ADVANCED), SettingsRequirement.PersonalStart),
        pageItem(SettingsPage.AdvancedCategory, SettingsFocusKey.PERSONAL_START, R.string.settings_personal_start, listOf(ADVANCED)),
        SettingsSearchEntry("proxy", SettingsDestination.Proxy, R.string.net_proxy, listOf(ADVANCED, R.string.settings_network)),
        SettingsSearchEntry("web_search", SettingsDestination.WebSearch, R.string.web_search_title, listOf(ADVANCED, R.string.settings_network)),
        SettingsSearchEntry("pause", Page(SettingsPage.Pause), R.string.pause_title),
        SettingsSearchEntry("root", Page(SettingsPage.Root), R.string.phone_root_group, listOf(ADVANCED, R.string.settings_developer_group), SettingsRequirement.Root),
        SettingsSearchEntry("recovery", Page(SettingsPage.Recovery), R.string.settings_recovery, listOf(ADVANCED, R.string.settings_maintenance), SettingsRequirement.Recovery),
        pageItem(SettingsPage.Recovery, SettingsFocusKey.RECENTS_EXCLUSION, R.string.rec_exclude_recents, listOf(ADVANCED, R.string.settings_recovery), SettingsRequirement.Recovery),
        pageItem(SettingsPage.Recovery, SettingsFocusKey.RECOVERY_A11Y, R.string.rec_a11y, listOf(ADVANCED, R.string.settings_recovery), SettingsRequirement.Recovery),
        pageItem(SettingsPage.Recovery, SettingsFocusKey.RECOVERY_BATTERY, R.string.rec_battery, listOf(ADVANCED, R.string.settings_recovery), SettingsRequirement.Recovery),
        pageItem(SettingsPage.Recovery, SettingsFocusKey.RECOVERY_BOOT, R.string.rec_boot, listOf(ADVANCED, R.string.settings_recovery), SettingsRequirement.Recovery),
        pageItem(SettingsPage.Recovery, SettingsFocusKey.RECOVERY_AUTO_WIRELESS, R.string.rec_auto_wireless, listOf(ADVANCED, R.string.settings_recovery), SettingsRequirement.Recovery),
        SettingsSearchEntry("self_check", Page(SettingsPage.SelfCheck), R.string.selfcheck_title, listOf(ADVANCED, R.string.settings_recovery), SettingsRequirement.Recovery),
        SettingsSearchEntry("developer", Page(SettingsPage.Developer), R.string.settings_developer, listOf(ADVANCED, R.string.settings_developer_group), SettingsRequirement.Developer),
        SettingsSearchEntry("device_directories", Page(SettingsPage.DeviceDirectories), R.string.device_dirs_entry, listOf(ADVANCED, R.string.settings_developer), SettingsRequirement.Developer),
        SettingsSearchEntry("run_stats", Page(SettingsPage.RunStats), R.string.metrics_title, listOf(ADVANCED, R.string.settings_developer), SettingsRequirement.Developer),
        SettingsSearchEntry("quit", SettingsDestination.Quit, R.string.quit_title, listOf(ADVANCED)),

        SettingsSearchEntry("about", SettingsDestination.About, R.string.settings_about),
    )

    /** 设置里有、但不进搜索的子页,和不登记的原因。 */
    val unindexedPages: Map<SettingsPage, String> = mapOf(
        SettingsPage.Home to "设置首页本身,搜索框就在这一页",
    )

    /** 在 [have] 这些能力下设置里看得到的条目。 */
    fun available(have: Set<SettingsRequirement>): List<SettingsSearchEntry> =
        entries.filter { e -> e.requires.let { it == null || it in have } }

    /** 按当前界面语言取字([text] 由字符串资源编号取字)。 */
    fun resolve(entries: List<SettingsSearchEntry>, text: (Int) -> String): List<SettingsSearchItem> =
        entries.map { e ->
            SettingsSearchItem(e, text(e.title), e.path.joinToString(PATH_SEPARATOR) { text(it) }, e.aliases.map(text))
        }

    private const val PATH_SEPARATOR = " › "
}
