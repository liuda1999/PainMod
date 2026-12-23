package com.wangzan101.mika.core.navgraph

import com.wangzan101.mika.core.tool.PACKAGE_NAME_RE
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * 截图导航图的数据结构(见交付说明的三阶段与 L0–L4):
 * 记录态([OperationTrace]/[TraceStep])、三阶段产物([PageDraft]→[MergedPage]→[NavigationDesign])、
 * 落库后的图([TargetEntry]→[NavigationRecord]→[PageNode]/[EdgeNode])与回放([MacroStep])。
 * 一条导航按目标(应用/程序/界面域)归类,目标 id 是包名或 web:域名。
 */

/** 一次屏幕动作的种类;交付说明的动作枚举,加上本机实际会出现的几类。 */
@Serializable
enum class TraceAction {
    tap, double_tap, right_click, input, swipe, scroll, back, press_key, launch_app, open_link, wait, other
}

/** 导航边上的状态。 */
@Serializable
enum class TransitionStatus { confirmed, uncertain, local_state_change }

/** 记录态的一步:[action] 为 null 是读屏/查列表那类(只带画面与读到的原文),不为 null 是实际动作。 */
@Serializable
data class TraceStep(
    val step: Int,
    val tool: String,
    val action: TraceAction? = null,
    val targetText: String? = null,
    val argsJson: String? = null,
    val effective: Boolean? = null,
    val succeeded: Boolean = true,
    val beforeMediaId: Int? = null,
    val afterMediaId: Int? = null,
    val shotMediaId: Int? = null,
    val place: String? = null,
    val readText: String? = null,
)

/** 一次运行的旁路记录:做一步、记一步,任务结束后交给三阶段整理。 */
@Serializable
data class OperationTrace(
    val runId: String,
    val goal: String,
    val startedAtMs: Long = 0,
    val endedAtMs: Long? = null,
    val steps: List<TraceStep> = emptyList(),
) {
    /** 轨迹里出现过的所有画面编号(供回看)。 */
    val mediaIds: List<Int> get() = steps.flatMap { listOfNotNull(it.beforeMediaId, it.afterMediaId, it.shotMediaId) }.distinct()

    /** 动作步(轨迹的主干)。 */
    val actions: List<TraceStep> get() = steps.filter { it.action != null }

    /** 最常见的前台包名,作目标归类的默认值;识别不出为 null。 */
    fun guessTargetId(): String? = steps.mapNotNull { s -> s.place?.takeIf { PACKAGE_NAME_RE.matches(it) } }
        .groupBy { it }.maxByOrNull { it.value.size }?.key
}

// ---------- 阶段1:单截图观察提取 ----------

/** 只关注与本次任务相关的目标;轨迹入口由实际操作过的元素推导,截图入口必须显式传入。 */
@Serializable
data class FocusHint(val elementIds: List<String> = emptyList(), val note: String? = null)

@Serializable
data class PageIdentity(val title: String = "", val stableFeatures: List<String> = emptyList())

@Serializable
data class DraftElement(val elementId: String, val role: String, val text: String = "", val bbox: List<Int> = emptyList())

/** 画面区域:[role] = target 的逐元素解析,other 的只留一个聚合占位(不给元素明细)。 */
@Serializable
data class DraftRegion(val regionId: String, val role: String, val bbox: List<Int> = emptyList(), val elements: List<DraftElement> = emptyList())

@Serializable
data class UiNode(val id: String, val role: String, val text: String = "", val bbox: List<Int> = emptyList())

@Serializable
data class InteractionClue(val elementId: String? = null, val action: String? = null)

@Serializable
data class NavigationClue(val elementId: String? = null, val intent: String? = null)

/** sourceImage 兼容整数与字符串:模型常把截图号写成整数,统一按字符串存。 */
object SourceImageSerializer : KSerializer<String> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("sourceImage", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: String) = encoder.encodeString(value)
    override fun deserialize(decoder: Decoder): String {
        if (decoder !is JsonDecoder) return decoder.decodeString()
        val el = decoder.decodeJsonElement()
        if (el is JsonNull) throw SerializationException("sourceImage is required")
        if (el !is JsonPrimitive) throw SerializationException("sourceImage must be a screenshot id (number or string)")
        return el.content
    }
}

/** 阶段1产物:一张截图的观察。other 区域不进 uiTree、不给元素明细。 */
@Serializable
data class PageDraft(
    val draftId: String,
    /** 来源画面:轨迹画面编号(整数或字符串都收,统一存字符串)。 */
    @Serializable(with = SourceImageSerializer::class) val sourceImage: String,
    val pageIdentity: PageIdentity = PageIdentity(),
    val visiblePageFrame: List<Int> = emptyList(),
    val regions: List<DraftRegion> = emptyList(),
    /** 只收录 target 区域的元素;id 与 regions[].elements 指向同一元素。 */
    val uiTree: List<UiNode> = emptyList(),
    val interactionClues: List<InteractionClue> = emptyList(),
    val navigationClues: List<NavigationClue> = emptyList(),
    val mergeClues: List<String> = emptyList(),
    val subpageClues: List<String> = emptyList(),
    val overlayClues: List<String> = emptyList(),
    val stateClues: List<String> = emptyList(),
    val uncertainElements: List<String> = emptyList(),
)

// ---------- 阶段2:跨截图页面合并 ----------

@Serializable
data class MergeGroup(val pageId: String, val draftIds: List<String>, val relation: String)

@Serializable
data class MergeIndex(val groups: List<MergeGroup> = emptyList())

/** 阶段2产物:合并后的一个页面(骨架取最丰富的草稿,其余增量补充)。 */
@Serializable
data class MergedPage(
    val pageId: String,
    val title: String = "",
    val draftIds: List<String> = emptyList(),
    val uiTree: List<UiNode> = emptyList(),
    val frameBlocks: List<String> = emptyList(),
    val interactions: List<InteractionClue> = emptyList(),
    val stateVariants: List<String> = emptyList(),
    val overlays: List<String> = emptyList(),
    val visualStyleHints: List<String> = emptyList(),
    val implementationHints: List<String> = emptyList(),
    val blockLayoutHints: List<String> = emptyList(),
)

// ---------- 阶段3:导航规划 ----------

@Serializable
data class Transition(
    val fromPage: String,
    val action: TraceAction,
    val elementId: String? = null,
    val toPage: String,
    val status: String,
)

@Serializable
data class PageHierarchy(val pageId: String, val depth: Int, val parentId: String? = null)

@Serializable
data class GlobalGraph(val nodes: List<String> = emptyList(), val edges: List<String> = emptyList())

/** 阶段3产物:入口页、层级与跳转。 */
@Serializable
data class NavigationDesign(
    val entryPageId: String,
    val pageHierarchy: List<PageHierarchy> = emptyList(),
    val transitions: List<Transition> = emptyList(),
    val globalGraph: GlobalGraph = GlobalGraph(),
)

@Serializable
data class PageNavigationContexts(
    val pageId: String,
    val incomingEdges: List<String> = emptyList(),
    val outgoingEdges: List<String> = emptyList(),
    val reachablePaths: List<List<String>> = emptyList(),
)

/** nav_build 收到的三阶段产物整体;targetId/label/goal/title 不给时按轨迹推断或取默认。 */
@Serializable
data class NavSubmission(
    val targetId: String? = null,
    val label: String? = null,
    val goal: String? = null,
    val title: String? = null,
    val drafts: List<PageDraft> = emptyList(),
    val mergeIndex: MergeIndex = MergeIndex(),
    val mergedPages: List<MergedPage> = emptyList(),
    val design: NavigationDesign? = null,
    val contexts: List<PageNavigationContexts> = emptyList(),
)

// ---------- 落库后的图 ----------

/** L0 目标(应用/程序/界面域):归类的唯一轴。 */
@Serializable
data class TargetEntry(val targetId: String, val label: String, val createdAtMs: Long, val navigations: List<String> = emptyList())

/** 图的一个页面(L2):title/元素文本/画面引用都取自三阶段产物。 */
@Serializable
data class PageNode(
    val pageId: String,
    val title: String = "",
    val depth: Int = 0,
    val parentPageId: String? = null,
    val elementTexts: List<String> = emptyList(),
    val mediaIds: List<Int> = emptyList(),
    /** 语义键 + 感知哈希,双重去重用。 */
    val semanticKey: String? = null,
    val dhash: Long? = null,
)

/** 图的一条边(L3–L4 的跳转):置信度与热度由回放回报更新。 */
@Serializable
data class EdgeNode(
    val fromPage: String,
    val action: TraceAction,
    val elementText: String? = null,
    val toPage: String,
    val status: String,
    val conf: Double = 1.0,
    val heat: Int = 0,
)

/** 回放用的宏:按轨迹顺序的可执行步骤(argsJson 已脱敏,直接交给动作工具)。 */
@Serializable
data class MacroStep(
    val n: Int,
    val action: TraceAction,
    val elementText: String? = null,
    val argsJson: String? = null,
    val fromPage: String,
    val toPage: String? = null,
    /** 到页要核对的字(页面标题或元素文本);回放时逐步验证。 */
    val verifyText: String? = null,
    val sourceMediaId: Int? = null,
    /** 不可逆步骤(删除/卸载/支付等):回放只保留定位线索,不照抄实参,必须先核对现场。 */
    val destructive: Boolean = false,
)

/** 数据接口型任务的快捷步骤:工具名 + 参数模板(可含 {{stepN.xxx}} 动态占位,不固化一次性的 id)。 */
@Serializable
data class QuickStep(
    val n: Int,
    val tool: String,
    val argsJson: String? = null,
    val note: String = "",
    val destructive: Boolean = false,
)

/** 快捷索引的安全守卫:声明可复用的范围与限制,回放前必须按它重新核对。 */
@Serializable
data class QuickGuard(
    val kind: String,
    val singleItem: Boolean = true,
    val onlyScreenshot: Boolean = false,
    val maxDeleted: Int = 1,
    val instructions: String = "",
)

/**
 * 快速索引(数据接口型任务):记录如何进入、如何定位、如何执行与安全边界。
 * 与截图导航图并存:有界面动作时走 macro,数据工具型任务走 quick。
 */
@Serializable
data class QuickIndex(
    val entry: String = "",
    val steps: List<QuickStep> = emptyList(),
    val guard: QuickGuard? = null,
)

/** 使用情况:置信度按 conf = 0.7*conf + 0.3*成功 更新;连续 2 次整趟失败标 stale。 */
@Serializable
data class NavStats(
    val conf: Double = 1.0,
    val heat: Int = 0,
    val consecutiveFailRuns: Int = 0,
    val stale: Boolean = false,
    val lastUsedAtMs: Long? = null,
)

/** L1 一条导航:同一目标下的一个任务链路,重学整条替换(版本 +1)。 */
@Serializable
data class NavigationRecord(
    val navId: String,
    val targetId: String,
    val goal: String,
    val title: String = "",
    val version: Int = 1,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val entryPageId: String,
    val pages: List<PageNode> = emptyList(),
    val edges: List<EdgeNode> = emptyList(),
    val macro: List<MacroStep> = emptyList(),
    /** 来源轨迹的画面(回看用;总量受上限约束)。 */
    val mediaIds: List<Int> = emptyList(),
    val traceRunId: String? = null,
    val stats: NavStats = NavStats(),
    /** 数据接口型任务的快捷索引(步骤模板 + 安全守卫);界面轨迹导航为 null。 */
    val quick: QuickIndex? = null,
)

/** nav_build 的结果:新增还是替换(replace 表示重学了已有导航),替换时带与旧图的 diff。 */
data class BuildOutcome(val events: List<GraphEvent>, val navId: String, val replaced: Boolean, val diff: NavDiff? = null)

/** 导航图的 JSON(事件落盘与载荷解析共用):type 区分事件种类,容忍提交方多给的字段。 */
val NavJson: Json = Json { classDiscriminator = "type"; ignoreUnknownKeys = true; encodeDefaults = false }
