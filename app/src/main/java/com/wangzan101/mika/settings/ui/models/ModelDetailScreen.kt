package com.wangzan101.mika.settings.ui.models

import com.wangzan101.mika.R
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.i18n.tr
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.RoleChoice
import com.wangzan101.mika.settings.choose
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.ValueTone
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import com.wangzan101.mika.voice.model.ThinkModel
import com.wangzan101.mika.voice.model.VoiceModelEnvironment

/** 详情页里的一行:哪个功能在用(或可以用)这个模型、改动会影响什么、从哪里改。 */
private data class ModelDetailRow(
    val title: String,
    val note: String,
    val inUse: Boolean,
    /** 行点下去去的设置页;在用的行为 null。 */
    val open: (() -> Unit)? = null,
    /** 未在用且模型已有配置时,行尾给「改为该模型」直接接手这个角色。 */
    val role: ModelRole? = null,
)

/**
 * 模型详情页:这个模型被哪些功能引用(影响关系视图)。每行写明功能与「改动会影响什么」,并给改的入口:
 * 在用的行标「在用」;没在用的行点整行去对应的设置页,模型已有配置时行尾还能「改为该模型」直接接手。
 * 模型身份按「服务商 + 模型名」(见 [com.wangzan101.mika.core.model.MemberKey] 的说法),配置删了重建也不变。
 * 语音听/说与图像、视频模型是独立的目录和设置,不引用对话模型配置,不在这一页。
 */
@Composable
fun ModelDetailScreen(
    store: ProviderStore,
    providerId: String,
    model: String,
    onBack: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenCallThink: () -> Unit,
) {
    val configs by store.configs.collectAsState()
    val roles by store.roles.collectAsState()
    val groups by store.groups.collectAsState()
    val providers by store.providers.collectAsState()
    val context = LocalContext.current
    val voiceModels = remember(context) { VoiceModelEnvironment.get(context) }
    val snapshot by voiceModels.catalog.state.collectAsState()
    val provider = providers.firstOrNull { it.id == providerId }
    // 这家这一模型名对应的配置(通常一条;备援里同一模型名可以重复)
    val configIds = remember(configs, providerId, model) {
        configs.filter { it.providerId == providerId && it.model == model }.map { it.id }
    }
    val c = MikaTheme.colors
    val selections = snapshot.selections

    val rows = buildList {
        for (role in ModelRole.entries) {
            val used = roles.resolveConfig(role)?.let { it in configIds } == true
            if (used) {
                add(ModelDetailRow(ModelsCopy.roleName(role), ModelsCopy.roleWhat(role), true))
            } else {
                add(ModelDetailRow(ModelsCopy.roleName(role), ModelsCopy.roleWhat(role), false, onOpenModels, role))
            }
            val slot = roles.fallbacks(role).indexOfFirst { it in configIds }
            if (slot >= 0) {
                add(ModelDetailRow(ModelsCopy.fallbackLabel(role, slot), tr(R.string.main_fallback_what), true))
            }
        }
        for (g in groups) {
            if (g.members.any { it.configId in configIds }) {
                val usedBy = ModelsCopy.groupRoles(roles, g.id)
                val note = listOfNotNull(ModelsCopy.strategyTitle(g.strategy), usedBy.takeIf { it.isNotBlank() }).joinToString(" · ")
                add(ModelDetailRow(g.name, note, true))
            }
        }
        when {
            // 通话思考用「自己的模型」:直接引用对话模型配置,备援同样按配置 id 记
            selections.think == ThinkModel.Own -> when {
                selections.thinkOwnConfigId?.let { it in configIds } == true ->
                    add(ModelDetailRow(tr(R.string.call_mode_think), tr(R.string.call_think_lead), true))
                selections.thinkOwnFallbacks.any { it in configIds } ->
                    add(ModelDetailRow(tr(R.string.call_think_backups_title), tr(R.string.call_think_use_fallback_note), true))
                else ->
                    add(ModelDetailRow(tr(R.string.call_mode_think), tr(R.string.call_think_lead), false, onOpenCallThink))
            }
            // 跟随主模型/轻量模型:那个模型就是这一个时,通话思考也在用着它
            selections.think == ThinkModel.Main && roles.resolveConfig(ModelRole.Main)?.let { it in configIds } == true ->
                add(ModelDetailRow(tr(R.string.call_mode_think), tr(R.string.call_think_source_main), true))
            selections.think == ThinkModel.Light && roles.resolveConfig(ModelRole.Light)?.let { it in configIds } == true ->
                add(ModelDetailRow(tr(R.string.call_mode_think), tr(R.string.call_think_source_light), true))
        }
    }

    Page(ModelsCopy.detailTitle(model), onBack) {
        provider?.let { p ->
            FooterNote(ModelsCopy.providerName(p), Modifier.padding(bottom = 4.dp))
        }
        GroupCard(Modifier.testTag("model-detail-uses")) {
            rows.forEachIndexed { i, row ->
                ListRow(null, row.title, row.note, first = i == 0, onClick = row.open) {
                    if (row.inUse) {
                        RowValue(ModelsCopy.IN_USE, ValueTone.Ok)
                    } else {
                        // 「改为该模型」只在模型已有配置时给(没配置的模型先去设置页里建一条)
                        val role = row.role
                        if (role != null && configIds.isNotEmpty()) {
                            Text(
                                ModelsCopy.DETAIL_SET_HERE,
                                color = c.accent, style = MikaType.Caption,
                                modifier = Modifier
                                    .clickable { configIds.firstOrNull()?.let { id -> store.choose(role, RoleChoice.Model(id)) } }
                                    .padding(start = 12.dp, top = 2.dp, bottom = 2.dp)
                                    .testTag("model-detail-set-${role.name.lowercase()}"),
                            )
                        }
                        RowChevron()
                    }
                }
            }
        }
        if (rows.none { it.inUse }) {
            FooterNote(tr(R.string.models_delete_unused), Modifier.testTag("model-detail-unused"))
        }
        FooterNote(tr(R.string.models_lead), Modifier.padding(top = 10.dp))
    }
}
