package com.wangzan101.mika.core.navgraph

import kotlin.math.ln

/** 复用的车道:直接回放 / 回放加验证 / 重学 / 没有导航新建一条。 */
enum class Lane { fast, hybrid, learn, new_navigation }

/**
 * 两级检索:先在目标目录里定位「哪一类」([resolveTargets]),再在类内清单里选「哪一件事」([matchNavigation])。
 * 评分只用字面词与使用情况(词重合、置信度、热度、stale 惩罚),不引入外部模型。
 */
object NavIndex {
    /** 置信度到这两个数之间回放时逐步验证(fast 之上直接放,learn 之下不如重学)。 */
    const val FAST_CONF = 0.75
    const val LEARN_CONF = 0.4
    /** 同目标下语义重合到这个分,视为同一条导航的重学(整条替换),不再另建。 */
    const val RELEARN_SCORE = 0.8
    /** 匹配最低分门槛:低于它视为不匹配(词表小,零点几的噪声分不能当命中);nav_match 与 nav_resolve 同用。 */
    const val MIN_MATCH_SCORE = 0.30

    private val WORD = Regex("[a-z0-9]+|[\\u4e00-\\u9fff]+")

    /** 检索词:英文按词,中文按单字(整串也留着,重合时占大分)。 */
    fun tokens(text: String): Set<String> {
        val out = HashSet<String>()
        for (m in WORD.findAll(text.lowercase())) {
            val run = m.value
            out += run
            if (run.length > 1 && run.first().code in 0x4e00..0x9fff) run.forEach { out += it.toString() }
        }
        return out
    }

    /** 车道判定。 */
    fun lane(stats: NavStats): Lane = when {
        stats.stale -> Lane.learn
        stats.conf >= FAST_CONF -> Lane.fast
        stats.conf < LEARN_CONF -> Lane.learn
        else -> Lane.hybrid
    }

    private fun navTokens(r: NavigationRecord): Set<String> = tokens(r.goal) + tokens(r.title)

    /** 一条导航与意图的重合分:0–1,词重合为主,置信度、热度加成,stale 打折。 */
    fun score(r: NavigationRecord, intentTokens: Set<String>): Double {
        if (intentTokens.isEmpty()) return 0.0
        val nav = navTokens(r)
        if (nav.isEmpty()) return 0.0
        val hit = intentTokens.count { it in nav }
        val overlap = hit.toDouble() / intentTokens.size
        val boost = 0.5 + 0.5 * r.stats.conf.coerceIn(0.0, 1.0)
        val stale = if (r.stats.stale) 0.5 else 1.0
        return (overlap * boost + 0.05 * ln(1.0 + r.stats.heat)) * stale
    }

    /** 目标候选:按目标下最好的一条导航评分,再加目标名命中的加成;降序,最多 [limit] 个。 */
    fun resolveTargets(state: NavGraphState, intent: String, limit: Int = 5): List<Pair<TargetEntry, Double>> {
        val intentTokens = tokens(intent)
        val scored = state.targets.values.map { t ->
            val best = state.byTarget(t.targetId).maxOfOrNull { score(it, intentTokens) } ?: 0.0
            val labelHit = if (tokens(t.label).any { it.length > 1 && it in intentTokens }) 0.3 else 0.0
            t to (best + labelHit)
        }.filter { it.second >= MIN_MATCH_SCORE }
        return scored.sortedByDescending { it.second }.take(limit)
    }

    /**
     * 一个目标下最像的那条导航;低于 [MIN_MATCH_SCORE] 视为无匹配。
     * 「最像」按纯语义重合([overlap])排序,分数只做门槛与平手裁决:置信度与热度代表「好不好用」,
     * 不该让一条用得多的旧导航压过意图明确指着的另一条(真机 E2E:WLAN 任务被高热度的「我的设备」导航抢先)。
     */
    fun matchNavigation(state: NavGraphState, targetId: String, intent: String): Pair<NavigationRecord, Double>? {
        val intentTokens = tokens(intent)
        return state.byTarget(targetId).map { it to score(it, intentTokens) }
            .filter { it.second >= MIN_MATCH_SCORE }
            .maxWithOrNull(compareBy({ overlap(it.first, intentTokens) }, { it.second }))
    }

    /** 纯语义重合(不带置信度与热度的加成):重学认的是「同一件事」,不是「好用的导航」。 */
    fun overlap(r: NavigationRecord, intentTokens: Set<String>): Double {
        val nav = tokens(r.goal) + tokens(r.title)
        if (intentTokens.isEmpty() || nav.isEmpty()) return 0.0
        return intentTokens.count { it in nav }.toDouble() / intentTokens.size
    }

    /** 同目标下语义几乎相同的导航(重合 ≥ [RELEARN_SCORE])→ 重学整条替换;没有为 null。 */
    fun relearnTarget(state: NavGraphState, targetId: String, intent: String): NavigationRecord? {
        val intentTokens = tokens(intent)
        return state.byTarget(targetId).maxByOrNull { overlap(it, intentTokens) }
            ?.takeIf { overlap(it, intentTokens) >= RELEARN_SCORE }
    }
}
