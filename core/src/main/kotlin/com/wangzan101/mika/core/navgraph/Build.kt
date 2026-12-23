package com.wangzan101.mika.core.navgraph

import kotlinx.serialization.json.JsonObject

/**
 * 三阶段产物的校验与落库。校验是入库的闸门:结构、交叉引用、区域二分的规矩(other 区域不留元素明细)、
 * uiTree 只收 target 区域、容量上限;全过才落库,任何一条不过都整条拒绝。
 */
object NavBuild {
    const val MAX_DRAFTS = 200
    const val MAX_PAGES = 500
    const val MAX_DEPTH = 8
    const val MAX_MEDIA_PER_NAV = 2000
    const val MAX_NAVS_PER_TARGET = 100
    const val MAX_EDGES = 500
    private val TARGET_ID = Regex("""^[A-Za-z0-9._:-]{1,200}$""")
    private val ROLES = setOf("target", "other")
    private val RELATIONS = setOf("same_page", "state_variant", "overlay", "standalone")

    class Invalid(val problems: List<String>) : Exception(problems.joinToString("; "))

    /** 校验;返回问题清单(空 = 通过)。[trace] 缺了时跳过与轨迹画面相关的检查。 */
    fun validate(s: NavSubmission, trace: OperationTrace?): List<String> {
        val p = mutableListOf<String>()
        val draftById = s.drafts.associateBy { it.draftId }
        // 目标与说明
        val targetId = s.targetId ?: trace?.guessTargetId()
        if (targetId == null) p += "target unknown: pass targetId (package name or web:domain)"
        if (s.targetId != null && !TARGET_ID.matches(s.targetId!!)) p += "targetId: up to 200 chars of letters, digits, . _ : -"
        s.label?.let { if (it.length > 200) p += "label: at most 200 characters" }
        val goal = s.goal ?: trace?.goal
        if (goal.isNullOrBlank()) p += "goal unknown: pass goal or build from a trace"
        if (s.goal != null && s.goal.length > 300) p += "goal: at most 300 characters"
        s.title?.let { if (it.length > 200) p += "title: at most 200 characters" }
        // 阶段1:草稿
        if (s.drafts.isEmpty()) p += "drafts: at least one page draft is required"
        if (s.drafts.size > MAX_DRAFTS) p += "drafts: at most $MAX_DRAFTS per navigation"
        if (s.drafts.size != draftById.size) p += "drafts: draftId must be unique"
        for (d in s.drafts) {
            val tag = "draft ${d.draftId}"
            if (d.sourceImage.isBlank()) p += "$tag: sourceImage is required"
            else {
                val id = d.sourceImage.toIntOrNull()
                if (id == null) p += "$tag: sourceImage must be a screenshot id from the trace"
                else if (trace != null && id !in trace.mediaIds) p += "$tag: sourceImage $id is not a screenshot of this run"
            }
            for (r in d.regions) {
                if (r.role !in ROLES) p += "$tag: region ${r.regionId} role must be target or other"
                if (r.bbox.isNotEmpty() && r.bbox.size != 4) p += "$tag: region ${r.regionId} bbox must be [x,y,w,h]"
                if (r.role == "other" && r.elements.isNotEmpty()) p += "$tag: other region ${r.regionId} must not carry element details"
                val ids = r.elements.map { it.elementId }
                if (ids.size != ids.toSet().size) p += "$tag: duplicate elementId in region ${r.regionId}"
                for (el in r.elements) {
                    if (el.bbox.isNotEmpty() && el.bbox.size != 4) p += "$tag: element ${el.elementId} bbox must be [x,y,w,h]"
                }
            }
            val regionIds = d.regions.filter { it.role == "target" }.flatMap { it.elements }.map { it.elementId }.toSet()
            val treeIds = d.uiTree.map { it.id }.toSet()
            if (treeIds != regionIds) {
                p += "$tag: uiTree must cover exactly the target-region elements (no more, no fewer)"
            } else {
                val byId = d.regions.filter { it.role == "target" }.flatMap { it.elements }.associateBy { it.elementId }
                for (node in d.uiTree) {
                    val el = byId[node.id]
                    if (el != null && el.text != node.text) p += "$tag: uiTree node ${node.id} text differs from its region element"
                }
            }
        }
        // 阶段2:合并
        val mergedById = s.mergedPages.associateBy { it.pageId }
        if (s.mergedPages.isEmpty()) p += "mergedPages: at least one page is required"
        if (s.mergedPages.size > MAX_PAGES) p += "mergedPages: at most $MAX_PAGES per navigation"
        if (s.mergedPages.size != mergedById.size) p += "mergedPages: pageId must be unique"
        for (g in s.mergeIndex.groups) {
            if (g.pageId !in mergedById) p += "mergeIndex group ${g.pageId}: no such merged page"
            if (g.relation !in RELATIONS) p += "mergeIndex group ${g.pageId}: relation must be one of $RELATIONS"
            g.draftIds.filter { it !in draftById }.forEach { p += "mergeIndex group ${g.pageId}: unknown draft $it" }
        }
        val mergedDraftIds = s.mergedPages.flatMap { it.draftIds }.toSet()
        val orphan = s.drafts.map { it.draftId }.filter { it !in mergedDraftIds }
        if (orphan.isNotEmpty()) p += "drafts not merged into any page: ${orphan.joinToString()}"
        s.mergedPages.flatMap { it.draftIds }.filter { it !in draftById }.forEach { p += "mergedPages: unknown draft $it" }
        // 阶段3:设计
        val design = s.design
        if (design == null) p += "design: NavigationDesign is required"
        else {
            if (design.entryPageId !in mergedById) p += "design: entryPageId ${design.entryPageId} is not a merged page"
            val hierarchyIds = design.pageHierarchy.map { it.pageId }
            if (hierarchyIds.size != hierarchyIds.toSet().size) p += "design: pageHierarchy repeats a page"
            if (hierarchyIds.toSet() != mergedById.keys) p += "design: pageHierarchy must cover exactly the merged pages"
            val depthById = design.pageHierarchy.associate { it.pageId to it.depth }
            val parentById = design.pageHierarchy.associate { it.pageId to it.parentId }
            for (h in design.pageHierarchy) {
                if (h.depth !in 0..MAX_DEPTH) p += "design: page ${h.pageId} depth ${h.depth} exceeds $MAX_DEPTH"
                if (h.depth == 0 && h.parentId != null) p += "design: page ${h.pageId} at depth 0 must not have a parent"
                if (h.depth > 0) {
                    val parent = h.parentId
                    if (parent == null || parent !in depthById) p += "design: page ${h.pageId} needs a parent from the hierarchy"
                    else {
                        if (depthById[parent] != h.depth - 1) p += "design: page ${h.pageId} parent depth must be depth-1"
                        parentById[h.pageId]?.let { if (it == h.pageId) p += "design: page ${h.pageId} is its own parent" }
                    }
                }
            }
            if (design.transitions.size > MAX_EDGES) p += "design: at most $MAX_EDGES transitions"
            for (t in design.transitions) {
                if (t.fromPage !in mergedById) p += "design transition: unknown from page ${t.fromPage}"
                if (t.toPage !in mergedById) p += "design transition: unknown to page ${t.toPage}"
                if (t.status !in TransitionStatus.entries.map { it.name }) {
                    p += "design transition ${t.fromPage}->${t.toPage}: status must be one of ${TransitionStatus.entries.map { it.name }}"
                }
                t.elementId?.let { id ->
                    val ids = mergedById[t.fromPage]?.uiTree?.map { it.id }.orEmpty()
                    if (id !in ids) p += "design transition ${t.fromPage}->${t.toPage}: elementId $id is not on the from page"
                }
            }
        }
        for (c in s.contexts) if (c.pageId !in mergedById) p += "contexts: unknown page ${c.pageId}"
        // 容量
        val mediaCount = s.mergedPages.flatMap { it.draftIds }.mapNotNull { draftById[it]?.sourceImage?.toIntOrNull() }.distinct().size
        if (mediaCount > MAX_MEDIA_PER_NAV) p += "screenshots referenced: at most $MAX_MEDIA_PER_NAV per navigation"
        return p
    }

    /**
     * 校验通过后组装事件:目标 upsert(新目标或换了名字)+ 新增或整条替换(重学)。
     * [hashOf] 把画面字节变成感知哈希(没有解码器时传 null);[mediaOf] 按画面编号取字节(读盘,挂起)。
     */
    suspend fun build(s: NavSubmission, trace: OperationTrace?, state: NavGraphState, nowMs: Long,
                      hashOf: ((ByteArray) -> Long?)? = null, mediaOf: (suspend (String) -> ByteArray?)? = null): BuildOutcome {
        val problems = validate(s, trace)
        if (problems.isNotEmpty()) throw Invalid(problems)
        val targetId = s.targetId ?: trace!!.guessTargetId()!!
        val goal = (s.goal ?: trace!!.goal).trim()
        // 同一目标下的导航条数有上限;满了让智能体先删一条
        if ((state.targets[targetId]?.navigations?.size ?: 0) >= MAX_NAVS_PER_TARGET) {
            throw Invalid(listOf("target $targetId already has $MAX_NAVS_PER_TARGET navigations; delete one with nav_delete first"))
        }
        val title = (s.title ?: "").trim()
        val draftById = s.drafts.associateBy { it.draftId }
        val mergedById = s.mergedPages.associateBy { it.pageId }
        val design = s.design!!

        suspend fun dhashOf(page: MergedPage): Long? {
            if (hashOf == null || mediaOf == null) return null
            val mediaId = page.draftIds.firstNotNullOfOrNull { draftById[it]?.sourceImage?.toIntOrNull() } ?: return null
            val bytes = mediaOf(mediaId.toString()) ?: return null
            return runCatching { hashOf(bytes) }.getOrNull()
        }

        val pages = design.pageHierarchy.map { h ->
            val mp = mergedById.getValue(h.pageId)
            val media = mp.draftIds.mapNotNull { draftById[it]?.sourceImage?.toIntOrNull() }.distinct()
            val features = mp.draftIds.firstNotNullOfOrNull { draftById[it]?.pageIdentity?.stableFeatures }.orEmpty()
            PageNode(
                pageId = h.pageId, title = mp.title, depth = h.depth, parentPageId = h.parentId,
                elementTexts = mp.uiTree.map { it.text }.filter { it.isNotBlank() }.map { it.take(200) },
                mediaIds = media,
                semanticKey = DHash.semanticKey(mp.title, features).takeIf { it.isNotBlank() },
                dhash = dhashOf(mp),
            )
        }
        val edges = design.transitions.map { t ->
            val text = t.elementId?.let { id -> mergedById[t.fromPage]?.uiTree?.firstOrNull { it.id == id }?.text?.take(200) }
            EdgeNode(fromPage = t.fromPage, action = t.action, elementText = text, toPage = t.toPage, status = t.status)
        }
        val acts = trace?.actions.orEmpty().toMutableList()
        val macro = design.transitions.mapIndexed { i, t ->
            val text = t.elementId?.let { id -> mergedById[t.fromPage]?.uiTree?.firstOrNull { it.id == id }?.text?.take(200) }
            // 轨迹里常有探索时多出来的同类动作(如多点了几下):只按动作顺序配会串台,
            // 先按「同类动作 + 元素文字」配,配不上再退同类动作顺序;对不上的步就没有参数
            val ts = (if (text != null) acts.firstOrNull { it.action == t.action && it.targetText?.trim() == text.trim() }?.also { acts.remove(it) } else null)
                ?: acts.firstOrNull { it.action == t.action }?.also { acts.remove(it) }
            val elementText = text ?: ts?.targetText
            val destructive = NavRisk.isDestructive(t.action, elementText, ts?.argsJson)
            MacroStep(
                n = i + 1, action = t.action, elementText = elementText,
                // 不可逆步骤不保留实参(坐标/媒体 id 等一次值):回放时必须在真实界面上重新定位并核对
                argsJson = if (destructive) null else stableArgs(ts?.argsJson),
                fromPage = t.fromPage,
                toPage = t.toPage.takeIf { t.status != TransitionStatus.local_state_change.name },
                verifyText = mergedById[t.toPage]?.title?.takeIf { it.isNotBlank() },
                sourceMediaId = ts?.afterMediaId ?: ts?.shotMediaId ?: ts?.beforeMediaId,
                destructive = destructive,
            )
        }
        val mediaIds = pages.flatMap { it.mediaIds }.distinct().take(MAX_MEDIA_PER_NAV)

        val relearn = NavIndex.relearnTarget(state, targetId, goal)
        val replaced = relearn != null
        val navId = relearn?.navId ?: newNavId(state)
        val existing = relearn
        val record = NavigationRecord(
            navId = navId, targetId = targetId, goal = goal, title = title.ifBlank { existing?.title.orEmpty() },
            version = (existing?.version ?: 0) + 1,
            createdAtMs = existing?.createdAtMs ?: nowMs, updatedAtMs = nowMs,
            entryPageId = design.entryPageId, pages = pages, edges = edges, macro = macro,
            mediaIds = mediaIds, traceRunId = trace?.runId ?: existing?.traceRunId,
            stats = existing?.stats ?: NavStats(),
        )
        val events = mutableListOf<GraphEvent>()
        val target = state.targets[targetId]
        val label = s.label?.trim()?.takeIf { it.isNotEmpty() }
        // 新目标:建条目并取显式 label(没给用 targetId);已有目标:只有显式给了不同的 label 才改名,
        // 不带 label 的后续导航不再把目录标签冲成 targetId
        if (target == null) events += TargetUpserted(nowMs, targetId, label ?: targetId)
        else if (label != null && label != target.label) events += TargetUpserted(nowMs, targetId, label)
        events += if (replaced) NavigationReplaced(nowMs, record) else NavigationAdded(nowMs, record)
        val diff = existing?.let { NavDiffer.diff(it, record) }
        return BuildOutcome(events, navId, replaced, diff)
    }

    /** 回放宏里只留可复用参数:ref/snapshotId 是一次读屏的编号、reason 是一句话说明,回放时必过期,不进宏。 */
    private val VOLATILE_ARGS = setOf("ref", "snapshotId", "reason")

    internal fun stableArgs(argsJson: String?): String? {
        val raw = argsJson?.takeIf { it.isNotBlank() } ?: return null
        val obj = runCatching { NavJson.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        val kept = JsonObject(obj.filterKeys { it !in VOLATILE_ARGS })
        return kept.takeIf { it.isNotEmpty() }?.toString()
    }

    /** 新导航 id:nav- 加 6 位小写随机,撞了已有的就再取。 */
    private fun newNavId(state: NavGraphState, random: kotlin.random.Random = kotlin.random.Random.Default): String {
        val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
        while (true) {
            val id = "nav-" + (1..6).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
            if (id !in state.navigations) return id
        }
    }
}
