package com.wangzan101.mika.core.self

import com.wangzan101.mika.core.capability.Capability
import com.wangzan101.mika.core.capability.CapabilityStatus
import com.wangzan101.mika.core.capability.PromptEnv
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.ToolContext

/**
 * 自身工具能力:低频(用户问 PainMod 自己、要开自己的页面或改自己的设置时才用),
 * 收着只给入口(mika_status 单用就够、mika_open_screen 展开整组),用法行在 capabilities/groups.md 的 self 行,
 * 详细说明仍是各工具的 description(tools/mika_*.md)。各工具可用性看 ToolConfig 的 self/selfOperate
 * (UI 任务才有端口);没有端口时全组不可用,组即空,不进工具列表。
 */
internal class SelfCapability : Capability {
    override val id = "self"
    override val folds = true
    override fun status() = CapabilityStatus.Available
    override fun tools(): List<AgentTool> = SelfGroup.tools

    /** self 组收着时不给(用法行由 groups.md 的 self 行承担);展开后给 capabilities/self.md 的各工具用法行。 */
    override fun sections(env: PromptEnv): List<String> =
        if (env.isOpen(id) && SelfGroup.tools.any { it.name in env.offered }) listOf(env.gate(Prompts.capability("self"))) else emptyList()
}

/** [ToolContext] 侧的可用性哨兵:无 UI 端口时 self 组整体缺席(见 SelfTool.available)。 */
internal fun selfToolsUsable(ctx: ToolContext): Boolean = ctx.config.self != null
