package com.wangzan101.mika.core.general

import com.wangzan101.mika.core.tool.AgentTool

/** 通用工具(不属于哪块屏):等待、回看、问用户、确认、交给用户、处理障碍、没办成就结束、查读知识与技能、按用户要求写下技能、记忆、查这个对话之前几轮的记录。按发给模型的顺序。 */
internal object GeneralGroup {
    val tools: List<AgentTool> = listOf(
        Wait, ViewPastScreens, ViewUserScreen, AskUser, RequestConfirmation, HandToUser, HandleObstacle, EndNotDone,
        KnowledgeSearch, KnowledgeRead, SkillSearch, SkillRead, SkillSave, SkillImportTool, MemorySearch, MemorySave, MemoryEdit, ProfileEdit, HistoryRead, NoticesRead,
        com.wangzan101.mika.core.materials.MaterialSearchTool, com.wangzan101.mika.core.materials.MaterialReadTool, com.wangzan101.mika.core.materials.MaterialSaveTool,
        WebSearchTool, WebFetchTool, ScheduleTask, SpawnAgent,
        TaskMemorySearch, TaskMemoryTimeline, TaskMemoryStepRead,
        com.wangzan101.mika.core.self.SettingsList, com.wangzan101.mika.core.self.SettingsSet,
    )
    // 自身工具(mika_*)已移入 SelfCapability(id="self", folds=true):低频,收着只给入口,用到才展开
}
