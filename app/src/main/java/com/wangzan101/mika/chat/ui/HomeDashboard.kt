package com.wangzan101.mika.chat.ui

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.core.frontdesk.DeskTaskPhase
import com.wangzan101.mika.core.frontdesk.DeskTaskView
import com.wangzan101.mika.core.model.usage.UsageQuery
import com.wangzan101.mika.core.model.usage.UsageRange
import com.wangzan101.mika.core.model.usage.UsageTotals
import com.wangzan101.mika.core.trigger.upcoming
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.trPlural
import com.wangzan101.mika.i18n.uiLocale
import com.wangzan101.mika.settings.MikaPause
import com.wangzan101.mika.setup.ui.OnboardingBackground
import com.wangzan101.mika.setup.ui.OnboardingSkin
import com.wangzan101.mika.settings.ui.UsageCopy
import com.wangzan101.mika.task.QueuedFollowUp
import com.wangzan101.mika.task.TriggerRuntime
import com.wangzan101.mika.task.ui.PlanTimeFormat
import com.wangzan101.mika.task.ui.systemUses24Hour
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.IconTile
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.ValueTone
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 首页仪表盘:空对话里原来的星云和问候换成了设备、性能、今日用量、待处理任务和定时任务,
 * 一组 [GroupCard],每两秒在后台重读一份 [HomeInfo]。
 */
@Composable
internal fun HomeDashboard(
    info: HomeInfo,
    mainModel: MainModelUi,
    deskTasks: List<DeskTaskView>,
    queued: List<QueuedFollowUp>,
    othersCount: Int,
    onOpenUsage: () -> Unit,
    onOpenMainModel: () -> Unit,
    onOpenConversation: (String) -> Unit,
    modifier: Modifier = Modifier,
) = HomePanel(modifier) {
    HomeDashboardBody(info, mainModel, deskTasks, queued, othersCount, onOpenUsage, onOpenMainModel, onOpenConversation, Modifier)
}

/** 主界面面板皮肤(2026-12-14 问题 4):上手引导同款的深空星云底与玻璃卡片,上面再铺一层微光粒子。
 *  只换视觉——卡片风格(OnboardingSkin)、页面底(OnboardingBackground)、粒子层([DashParticles])
 *  与顶部提示卡([VoiceHintCard]);面板的数据读取、各行交互与数据流保持原样。 */
@Composable
private fun HomePanel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    OnboardingSkin {
        Box(modifier.fillMaxSize()) {
            OnboardingBackground {
                DashParticles(Modifier.fillMaxSize())
                content()
            }
        }
    }
}

/** 主界面面板本体:设备、性能、今日用量、待处理任务和定时任务,一组 [GroupCard],每两秒重读一份 [HomeInfo]。 */
@Composable
private fun HomeDashboardBody(
    info: HomeInfo,
    mainModel: MainModelUi,
    deskTasks: List<DeskTaskView>,
    queued: List<QueuedFollowUp>,
    othersCount: Int,
    onOpenUsage: () -> Unit,
    onOpenMainModel: () -> Unit,
    onOpenConversation: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MikaTheme.colors
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).testTag("home-dashboard")) {
        // 语音唤醒提示卡(2026-12-14 问题 4,新增):常驻告知「后台监听+唤醒词」,纯展示不承载交互
        VoiceHintCard()
        // 唤醒就绪横幅(2026-12-15 荣耀实测):语音包缺失/麦克风受限时主动引导,不再只靠通知
        WakeReadinessBanner()
        // 设备体检状态卡(2026-12-14 用户要求):首次启动「体检中,请稍候」;完成短暂提示后收起
        SurveyBanner()
        GroupLabel(tr(R.string.dash_device))
        GroupCard {
            ListRow(null, info.deviceModel, tr(R.string.dash_model_name), first = true, titleMaxLines = 1)
            ListRow(null, info.android, tr(R.string.dash_device_system), titleMaxLines = 1)
            ListRow(null, info.soc, tr(R.string.dash_soc), titleMaxLines = 1)
            ListRow(null, info.ram, tr(R.string.dash_ram), titleMaxLines = 1)
            ListRow(null, info.storage, tr(R.string.dash_storage), titleMaxLines = 1)
            ListRow(null, info.screen, tr(R.string.dash_screen), titleMaxLines = 1)
        }
        GroupLabel(tr(R.string.dash_performance))
        GroupCard {
            BarRow(tr(R.string.dash_memory), info.memoryPct, first = true)
            BarRow(tr(R.string.dash_storage_use), info.storagePct)
            BarRow(
                tr(R.string.dash_battery_level), info.batteryPct,
                valueSuffix = if (info.charging) tr(R.string.dash_charging) else null,
                tone = if (info.charging) ValueTone.Ok else null,
            )
            ListRow(null, tr(R.string.dash_network)) { RowValue(info.network ?: tr(R.string.dash_offline)) }
            ListRow(null, tr(R.string.dash_state)) {
                RowValue(tr(if (info.paused) R.string.chat_paused else R.string.drawer_running), if (info.paused) ValueTone.Warn else ValueTone.Ok)
            }
            ListRow(null, tr(R.string.dash_uptime)) { RowValue(info.uptime) }
        }
        GroupLabel(tr(R.string.dash_today_usage))
        UsageCard(info.usage, mainModel, onOpenUsage, onOpenMainModel)
        GroupLabel(tr(R.string.dash_pending_tasks))
        PendingCard(deskTasks, queued, othersCount)
        GroupLabel(tr(R.string.dash_scheduled_tasks))
        PlansCard(info.plans, onOpenConversation)
        // 底部留出建议栏(键盘弹起时盖在最下面)的空间
        Spacer(Modifier.height(56.dp))
    }
}

/** 设备体检横幅:体检中常驻,完成(本进程跑过)短暂提示后自动收起,失败给重试提示。 */
@Composable
private fun SurveyBanner() {
    val context = LocalContext.current
    val manual = remember(context) { (context.applicationContext as? com.wangzan101.mika.MikaApp)?.deviceManual } ?: return
    val phase by manual.phase.collectAsState()
    var showDone by remember { mutableStateOf(false) }
    LaunchedEffect(phase) {
        if (phase == com.wangzan101.mika.knowledge.DeviceManualStore.ManualPhase.Done && manual.surveyedThisProcess) {
            showDone = true
            kotlinx.coroutines.delay(6000)
            showDone = false
        }
    }
    val c = MikaTheme.colors
    when (phase) {
        com.wangzan101.mika.knowledge.DeviceManualStore.ManualPhase.Running -> GroupCard {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = c.accent)
                Text(
                    tr(R.string.dash_survey_running), Modifier.padding(start = 10.dp),
                    style = MikaType.Body, color = c.ink,
                )
            }
        }
        com.wangzan101.mika.knowledge.DeviceManualStore.ManualPhase.Failed -> GroupCard {
            Text(
                tr(R.string.dash_survey_failed),
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
                style = MikaType.Hint, color = c.warn,
            )
        }
        com.wangzan101.mika.knowledge.DeviceManualStore.ManualPhase.Done -> if (showDone) {
            GroupCard {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(MikaIcons.Spark, null, Modifier.size(16.dp), tint = c.ok)
                    Text(
                        tr(R.string.dash_survey_done, manual.sectionCount()),
                        Modifier.padding(start = 8.dp), style = MikaType.Hint, color = c.ink2,
                    )
                }
            }
        }
        else -> Unit
    }
}

/** 一行占用率:右边的百分比,下面一条细进度条;[tone] 给值上色,条的颜色跟值走。 */
@Composable
private fun BarRow(label: String, pct: Int?, first: Boolean = false, valueSuffix: String? = null, tone: ValueTone? = null) {
    val c = MikaTheme.colors
    val level = when {
        pct == null -> ValueTone.Plain
        pct >= 90 -> ValueTone.Bad
        pct >= 70 -> ValueTone.Warn
        else -> ValueTone.Plain
    }
    val shown = tone ?: level
    ListRow(null, label, first = first) {
        RowValue(pct?.let { "$it%" + (valueSuffix?.let { s -> " · $s" } ?: "") } ?: "—", shown)
    }
    val bar = when (shown) {
        ValueTone.Bad -> c.bad
        ValueTone.Warn -> c.warn
        ValueTone.Ok -> c.ok
        else -> c.accent
    }
    Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp).height(4.dp).clip(CircleShape).background(c.hair)) {
        if (pct != null && pct > 0) Box(
            Modifier.fillMaxWidth(pct.coerceIn(1, 100) / 100f).fillMaxHeight().clip(CircleShape).background(bar),
        )
    }
}

/** 今日用量卡:当前主模型(点开换),输入、输出、缓存命中率和请求次数;底部一行去对话用量面板。 */
@Composable
private fun UsageCard(usage: UsageTotals?, mainModel: MainModelUi, onOpenUsage: () -> Unit, onOpenMainModel: () -> Unit) {
    val c = MikaTheme.colors
    GroupCard {
        ListRow(null, tr(R.string.chat_current_model), first = true, titleMaxLines = 1, onClick = onOpenMainModel) {
            RowValue(mainModel.label ?: mainModel.globalLabel ?: tr(R.string.dash_model_none))
            RowChevron()
        }
        val u = usage
        if (u == null) {
            Text(
                tr(R.string.dash_usage_empty),
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
                style = MikaType.Hint, color = c.ink3,
            )
        } else {
            ListRow(null, tr(R.string.metrics_input_tokens)) { RowValue(UsageCopy.compactTokens(u.input)) }
            ListRow(null, tr(R.string.metrics_output_tokens)) { RowValue(UsageCopy.compactTokens(u.output)) }
            ListRow(null, tr(R.string.chat_cache_rate)) {
                RowValue(if (u.input > 0) UsageCopy.percent(u.cached.toDouble() / u.input) else stringResource(R.string.trace_unknown))
            }
            ListRow(null, tr(R.string.dash_calls)) { RowValue(trPlural(R.plurals.times, u.calls.toInt())) }
        }
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = tr(R.string.chat_usage_view_details)) { onOpenUsage() }
                .padding(horizontal = 16.dp, vertical = 11.dp).testTag("home-usage-detail"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(tr(R.string.chat_usage_view_details), Modifier.weight(1f), style = MikaType.Caption, color = c.ink2)
            RowChevron()
        }
    }
}

/** 待处理任务卡:这个对话在办、要你处理、排队的,加上别的对话在跑的;都没有时写「暂无」。 */
@Composable
private fun PendingCard(deskTasks: List<DeskTaskView>, queued: List<QueuedFollowUp>, othersCount: Int) {
    val c = MikaTheme.colors
    val running = remember(deskTasks) {
        deskTasks.filter { it.state in setOf(DeskTaskPhase.Running, DeskTaskPhase.Queued, DeskTaskPhase.NeedsYou) }
    }
    GroupCard {
        if (running.isEmpty() && queued.isEmpty() && othersCount == 0) {
            Text(
                tr(R.string.dash_tasks_none),
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
                style = MikaType.Hint, color = c.ink3,
            )
        } else {
            running.forEachIndexed { i, task ->
                val waiting = task.state == DeskTaskPhase.NeedsYou
                ListRow(null, task.title.ifBlank { tr(R.string.chat_new) }, first = i == 0, titleMaxLines = 1) {
                    RowValue(tr(if (waiting) R.string.chat_waiting_for_you else R.string.drawer_running), if (waiting) ValueTone.Warn else ValueTone.Plain)
                }
            }
            queued.forEach { item ->
                ListRow(null, item.text, titleMaxLines = 1) { RowValue(tr(R.string.chat_queued)) }
            }
            if (othersCount > 0) {
                ListRow(null, tr(R.string.dash_other_tasks, othersCount), titleMaxLines = 1)
            }
        }
    }
}

/** 定时任务卡:已启用的最近三条(按下次触发时间),点一行打开它的对话。 */
@Composable
private fun PlansCard(plans: List<HomePlan>, onOpenConversation: (String) -> Unit) {
    val c = MikaTheme.colors
    GroupCard {
        if (plans.isEmpty()) {
            Text(
                tr(R.string.dash_plans_none),
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
                style = MikaType.Hint, color = c.ink3,
            )
        } else {
            plans.forEachIndexed { i, plan ->
                ListRow(null, plan.title, first = i == 0, titleMaxLines = 1, onClick = { onOpenConversation(plan.threadId) }) {
                    RowValue(tr(R.string.dash_next, nextTimeText(plan.nextAtMs)))
                }
            }
        }
    }
}

/** 下次触发时间:今天只写钟点,往后的补上「月/日」。 */
@Composable
private fun nextTimeText(nextAtMs: Long): String {
    val use24 = systemUses24Hour()
    val locale = uiLocale()
    return remember(nextAtMs, use24, locale) {
        val zdt = Instant.ofEpochMilli(nextAtMs).atZone(ZoneId.systemDefault())
        val time = PlanTimeFormat.formatTime(zdt.toLocalTime(), use24, locale)
        val today = LocalDate.now(ZoneId.systemDefault())
        val date = zdt.toLocalDate().takeIf { it != today }
        if (date == null) time else "${date.monthValue}/${date.dayOfMonth} $time"
    }
}

// ---------- 数据 ----------

/** 定时任务卡里的一行:[title] 用提醒语或原话,[nextAtMs] 是下一次触发。 */
internal data class HomePlan(val id: String, val threadId: String, val title: String, val nextAtMs: Long)

/** 首页仪表盘的一份快照;[memoryPct]/[storagePct]/[batteryPct] 读不出来时为 null。 */
internal data class HomeInfo(
    val deviceModel: String,
    val android: String,
    val soc: String,
    val ram: String,
    val storage: String,
    val screen: String,
    val memoryPct: Int?,
    val storagePct: Int?,
    val batteryPct: Int?,
    val charging: Boolean,
    val uptime: String,
    val network: String?,
    val paused: Boolean,
    /** 今天的全部用量(输入含缓存命中);一天一笔都没有时为 null。 */
    val usage: UsageTotals?,
    /** 已启用的定时任务,按下次触发时间,最多三条。 */
    val plans: List<HomePlan>,
)

private const val REFRESH_MS = 2_000L
private const val GB = 1L shl 30

/** 读设备、性能、今日用量与定时任务;读盘和系统服务,放到后台线程调。读不出核心信息时为 null。 */
internal fun loadHomeInfo(context: Context): HomeInfo? {
    val app = context.applicationContext as? MikaApp ?: return null
    val mem = runCatching {
        ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
    }.getOrNull()
    val stat = runCatching { StatFs(Environment.getDataDirectory().path) }.getOrNull()
    val display = runCatching {
        context.getSystemService(DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)
    }.getOrNull()
    val mode = display?.mode
    val battery = runCatching { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
    val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
    val batteryPct = if (level >= 0 && scale > 0) level * 100 / scale else null
    val charging = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) > 0

    val network = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        when {
            caps == null -> tr(R.string.dash_offline)
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> tr(R.string.dash_wifi)
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> tr(R.string.dash_cellular)
            else -> tr(R.string.dash_offline)
        }
    }.getOrNull()

    val uptimeMs = SystemClock.elapsedRealtime()
    val days = (uptimeMs / 86_400_000L).toInt()
    val hours = (uptimeMs % 86_400_000L / 3_600_000L).toInt()
    val minutes = (uptimeMs % 3_600_000L / 60_000L).toInt()
    val uptime = when {
        days > 0 -> tr(R.string.dash_uptime_dh, days, hours)
        hours > 0 -> tr(R.string.dash_uptime_h, hours)
        else -> tr(R.string.dash_uptime_m, minutes.coerceAtLeast(1))
    }

    val usage = runCatching {
        UsageQuery.report(app.usage.snapshot(), UsageRange.LastDays(1), Instant.now(), ZoneId.systemDefault(), emptyMap()).totals
    }.getOrNull()?.takeIf { it.tokens > 0 || it.calls > 0 }

    val plans = runCatching {
        TriggerRuntime.snapshot(context).triggers
            .filter { it.enabled }
            .sortedBy { it.nextAtMs }
            .take(3)
            .map { plan ->
                HomePlan(
                    plan.id, plan.threadId,
                    (plan.reminderText ?: plan.goal).ifBlank { tr(R.string.chat_new) },
                    upcoming(plan, System.currentTimeMillis(), 1).firstOrNull() ?: plan.nextAtMs,
                )
            }
    }.getOrDefault(emptyList())

    return HomeInfo(
        deviceModel = listOf(Build.MANUFACTURER, Build.MODEL).filter { it.isNotBlank() }.joinToString(" ").ifBlank { Build.DEVICE },
        android = "Android ${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}",
        soc = (if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else "").ifBlank { Build.HARDWARE }.ifBlank { "—" },
        ram = mem?.takeIf { it.totalMem > 0 }?.let { gb(it.totalMem) } ?: "—",
        storage = stat?.takeIf { it.totalBytes > 0 }?.let { gb(it.totalBytes) } ?: "—",
        screen = mode?.let { "${it.physicalWidth}×${it.physicalHeight} · ${it.refreshRate.roundToInt()}Hz" } ?: "—",
        memoryPct = mem?.takeIf { it.totalMem > 0 }?.let { ((it.totalMem - it.availMem) * 100 / it.totalMem).toInt() },
        storagePct = stat?.takeIf { it.totalBytes > 0 }?.let { ((it.totalBytes - it.availableBytes) * 100 / it.totalBytes).toInt() },
        batteryPct = batteryPct,
        charging = charging,
        uptime = uptime,
        network = network,
        paused = MikaPause.get(context).paused(),
        usage = usage,
        plans = plans,
    )
}

/** 字节数 → 「512 GB」「9.5 GB」;数字走 ASCII,不随语言变。 */
private fun gb(bytes: Long): String {
    val whole = bytes / GB
    val tenth = bytes % GB * 10 / GB
    return if (whole >= 10 || tenth == 0L) "$whole GB" else "$whole.$tenth GB"
}

/** 语音唤醒提示卡(问题 4):面板顶部常驻一块玻璃卡,告知「智能体默认在后台监听,
 *  用户只需说出唤醒词,即可随时与智能体对话」。纯展示,无点击、无状态。 */
@Composable
private fun VoiceHintCard() {
    val c = MikaTheme.colors
    GroupCard(Modifier.padding(top = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconTile(MikaIcons.Mic)
            Text(tr(R.string.dash_voice_hint), style = MikaType.Caption, color = c.ink2)
        }
    }
}

/** 唤醒就绪横幅(2026-12-15 荣耀实测):唤醒服务在跑但语音包缺失/麦克风受限时,首页主动引导——
 *  点击直达语音模型设置页(经 MainActivity 的 EXTRA_OPEN_VOICE_MODELS)。服务没跑或已就绪时不显示。 */
@Composable
private fun WakeReadinessBanner() {
    val state by com.wangzan101.mika.wake.WakeService.speechReadiness.collectAsState()
    if (!com.wangzan101.mika.wake.WakeService.isRunning || state == com.wangzan101.mika.wake.WakeService.Readiness.Ready) return
    val c = MikaTheme.colors
    val context = LocalContext.current
    GroupCard(Modifier.padding(top = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) {
                context.startActivity(
                    Intent(context, com.wangzan101.mika.ui.MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra(com.wangzan101.mika.ui.MainActivity.EXTRA_OPEN_VOICE_MODELS, true),
                )
            }.padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(MikaIcons.Mic, null, Modifier.size(18.dp), tint = c.warn)
            Text(
                tr(if (state == com.wangzan101.mika.wake.WakeService.Readiness.MicDenied) R.string.wake_mic_restricted_body else R.string.wake_voice_pack_banner),
                Modifier.padding(start = 10.dp).weight(1f), style = MikaType.Caption, color = c.ink,
            )
        }
    }
}

/** 面板粒子层(问题 4):缓慢上浮的微光粒子,多数是星尘白、少数带强调色,轻微横摆+明暗闪烁;
 *  关动效(reduceMotion)时不跑帧循环,粒子停在初始相位当静态星空。纯 Canvas 绘制,不拦触摸。 */
@Composable
private fun DashParticles(modifier: Modifier = Modifier) {
    val c = MikaTheme.colors
    val reduce = MikaTheme.reduceMotion
    val particles = remember {
        val r = kotlin.random.Random(20261214L)
        List(DASH_PARTICLE_COUNT) {
            DashParticle(
                x = r.nextFloat(),
                y0 = r.nextFloat(),
                drift = 0.016f + r.nextFloat() * 0.030f,
                wobble = 0.5f + r.nextFloat() * 1.1f,
                phase = r.nextFloat() * 2f * PI.toFloat(),
                radius = 1.2f + r.nextFloat() * 2.1f,
                alpha = 0.22f + r.nextFloat() * 0.42f,
                twinkle = 0.7f + r.nextFloat() * 1.8f,
                accent = r.nextFloat() < 0.25f,
            )
        }
    }
    // 连续时间(秒):每帧推进一次;关动效不启动循环,t 恒为 0
    var t by remember { mutableStateOf(0f) }
    LaunchedEffect(reduce) {
        if (reduce) return@LaunchedEffect
        val start = withFrameNanos { it }
        while (true) {
            withFrameNanos { t = (it - start) / 1_000_000_000f }
        }
    }
    Canvas(modifier) {
        particles.forEach { p ->
            // 上浮:相位随时间推进,模 1 循环;横向正弦轻摆,不越出画面
            val y = ((p.y0 - t * p.drift) % 1f + 1f) % 1f
            val x = (p.x + 0.025f * sin(t * p.wobble + p.phase)).coerceIn(0.01f, 0.99f)
            val alpha = (p.alpha * (0.55f + 0.45f * sin(t * p.twinkle + p.phase))).coerceIn(0f, 1f)
            val color = if (p.accent) c.accent else Color(0xFFDCE6FF)
            drawCircle(color.copy(alpha = alpha), p.radius.dp.toPx(), Offset(x * size.width, y * size.height))
        }
    }
}

/** 一颗粒子的固定参数:种子固定,重组不重排;运动只由时间 [DashParticles.t] 驱动。 */
private data class DashParticle(
    val x: Float,
    val y0: Float,
    val drift: Float,
    val wobble: Float,
    val phase: Float,
    val radius: Float,
    val alpha: Float,
    val twinkle: Float,
    val accent: Boolean,
)

private const val DASH_PARTICLE_COUNT = 38
