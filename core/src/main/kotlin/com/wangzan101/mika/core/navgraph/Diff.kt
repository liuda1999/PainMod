package com.wangzan101.mika.core.navgraph

/**
 * 两条导航的结构差异(重学时给智能体看改了什么):页与边的增删改。
 * 页按 pageId 比(标题或元素文本变了算改),边按 from+action+to+element 比。
 */
data class NavDiff(
    val addedPages: List<String> = emptyList(),
    val removedPages: List<String> = emptyList(),
    val changedPages: List<String> = emptyList(),
    val addedEdges: List<String> = emptyList(),
    val removedEdges: List<String> = emptyList(),
    val changedEdges: List<String> = emptyList(),
) {
    val changed: Boolean get() = addedPages.isNotEmpty() || removedPages.isNotEmpty() || changedPages.isNotEmpty() ||
        addedEdges.isNotEmpty() || removedEdges.isNotEmpty() || changedEdges.isNotEmpty()

    override fun toString(): String = buildString {
        fun part(label: String, items: List<String>) {
            if (items.isNotEmpty()) append("$label: ${items.joinToString(", ")}; ")
        }
        part("+page", addedPages); part("-page", removedPages); part("~page", changedPages)
        part("+edge", addedEdges); part("-edge", removedEdges); part("~edge", changedEdges)
    }.trimEnd(' ', ';')
}

object NavDiffer {
    private fun edgeKey(e: EdgeNode) = "${e.fromPage}|${e.action.name}|${e.elementText.orEmpty()}|${e.toPage}"

    fun diff(old: NavigationRecord, fresh: NavigationRecord): NavDiff {
        val oldPages = old.pages.associateBy { it.pageId }
        val newPages = fresh.pages.associateBy { it.pageId }
        val changedPages = newPages.values.filter { p ->
            val o = oldPages[p.pageId] ?: return@filter false
            o.title != p.title || o.elementTexts != p.elementTexts
        }.map { it.pageId }
        val oldEdges = old.edges.associateBy(::edgeKey)
        val newEdges = fresh.edges.associateBy(::edgeKey)
        return NavDiff(
            addedPages = (newPages.keys - oldPages.keys).sorted(),
            removedPages = (oldPages.keys - newPages.keys).sorted(),
            changedPages = changedPages.sorted(),
            addedEdges = (newEdges.keys - oldEdges.keys).sorted(),
            removedEdges = (oldEdges.keys - newEdges.keys).sorted(),
            changedEdges = newEdges.values.filter { e ->
                val o = oldEdges[edgeKey(e)] ?: return@filter false
                o.status != e.status
            }.map(::edgeKey).sorted(),
        )
    }
}
