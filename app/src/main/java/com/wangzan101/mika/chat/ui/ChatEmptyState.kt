package com.wangzan101.mika.chat.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.settings.RecommendedTask
import com.wangzan101.mika.ui.components.keepsKeyboard
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 空对话(首页):设备与性能、今日用量、待处理任务、定时任务的一屏仪表盘。
 * 键盘弹起、输入框还空着时,最下面出一排示例(跟着输入框,点一条填进输入框)。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EmptyState(
    conversation: String?,
    modifier: Modifier = Modifier,
    inputEmpty: Boolean = true,
    /** 输入框此刻有焦点:失焦的那一刻建议栏就开始退,不等收键盘的动画放完。 */
    fieldFocused: Boolean = false,
    onPick: (RecommendedTask) -> Unit,
    /** 正在办、要你处理、排队的几件(这条会话前台派出的)。 */
    deskTasks: List<com.wangzan101.mika.core.frontdesk.DeskTaskView> = emptyList(),
    queued: List<com.wangzan101.mika.task.QueuedFollowUp> = emptyList(),
    /** 另有几个对话有任务在跑或排队。 */
    othersCount: Int = 0,
    mainModel: MainModelUi = MainModelUi(),
    /** 今日用量卡底的「查看明细」:打开对话用量面板。 */
    onOpenUsage: (() -> Unit)? = null,
    /** 当前主模型行:打开主模型选择面板。 */
    onOpenMainModel: () -> Unit = {},
    /** 定时任务行:打开它所属的对话。 */
    onOpenConversation: (String) -> Unit = {},
) {
    val context = LocalContext.current
    // 每次打开一个空对话换一种排法
    val seed = remember(conversation) { System.nanoTime() }
    val suggestions by produceState(emptyList<Idea>(), seed) {
        value = withContext(Dispatchers.IO) { loadSuggestions(context, kotlin.random.Random(seed)) }
    }
    // 仪表盘数据每两秒在后台重读一份;首次读出前先空着,不闪骨架
    val info by produceState<HomeInfo?>(null, conversation) {
        while (true) {
            value = withContext(Dispatchers.IO) { loadHomeInfo(context) }
            kotlinx.coroutines.delay(HOME_REFRESH_MS)
        }
    }
    val density = LocalDensity.current
    // 键盘动画的目标高度:开始收起时它先变 0(焦点还在),建议栏跟着这一刻退,和收键盘的动画一起放
    val keyboardStaying = WindowInsets.imeAnimationTarget.getBottom(density) > 0
    val active = fieldFocused && keyboardStaying
    Column(modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            info?.let {
                HomeDashboard(
                    it, mainModel, deskTasks, queued, othersCount,
                    onOpenUsage = { onOpenUsage?.invoke() },
                    onOpenMainModel = onOpenMainModel,
                    onOpenConversation = onOpenConversation,
                )
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = active && inputEmpty && suggestions.isNotEmpty(),
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                Row(
                    // 建议栏是输入的一部分:在上面滑动、点选都不收起键盘
                    Modifier.fillMaxWidth().keepsKeyboard().horizontalScroll(rememberScrollState())
                        .padding(horizontal = ComposerInset).padding(bottom = 8.dp).testTag("empty-suggestions"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) { suggestions.forEach { Pill(it, onPick) } }
            }
        }
    }
}

private const val HOME_REFRESH_MS = 2_000L

/** App 图标;手机上没有对应 App 时是浅灰底上的线性图标。 */
@Composable
private fun AppMark(idea: Idea, size: androidx.compose.ui.unit.Dp, tile: androidx.compose.ui.graphics.Color = MikaTheme.colors.fill) {
    val c = MikaTheme.colors
    val shape = RoundedCornerShape(size * 0.26f)
    val app: ImageBitmap? = idea.app
    if (app != null) {
        Image(app, null, Modifier.size(size).clip(shape))
    } else {
        Box(Modifier.size(size).clip(shape).background(tile), contentAlignment = Alignment.Center) {
            Icon(idea.fallback, null, Modifier.size(size * 0.5f), tint = c.ink2)
        }
    }
}

/** 一颗示例:App 图标 + 一句话。 */
@Composable
private fun Pill(idea: Idea, onPick: (RecommendedTask) -> Unit) {
    val c = MikaTheme.colors
    Row(
        Modifier.height(40.dp).clip(CircleShape).background(c.fill)
            .clickable(role = Role.Button) { onPick(idea.task) }
            .padding(start = 7.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppMark(idea, 26.dp)
        Spacer(Modifier.width(8.dp))
        Text(idea.task.title, style = MikaType.Hint, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
