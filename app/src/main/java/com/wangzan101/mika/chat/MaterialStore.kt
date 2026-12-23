package com.wangzan101.mika.chat

import com.wangzan101.mika.core.materials.MaterialBrief
import com.wangzan101.mika.core.materials.MaterialLibrary
import com.wangzan101.mika.core.materials.MaterialRead
import com.wangzan101.mika.core.materials.MaterialSaveOutcome
import com.wangzan101.mika.core.workspace.AtomicFiles
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/** 存档结果:[record] 是库里的完整记录,[deduped] 为真表示同一份内容之前存过。 */
data class MaterialArchiveResult(val material: MaterialBrief, val deduped: Boolean)

@Serializable
private data class MaterialRecord(
    val id: String,
    val title: String,
    val summary: String,
    val tags: List<String> = emptyList(),
    val createdAtMs: Long = 0,
    val chars: Int = 0,
    val sourceConversationId: String? = null,
    val hash: String = "",
)

@Serializable
private data class MaterialIndexFile(val version: Int = 1, val materials: List<MaterialRecord> = emptyList())

/**
 * 共享材料存档库:`files/materials/` 下一个索引 `index.json` 和每份材料一个正文文件 `content/<id>.txt`。
 * 用户在任一对话里发来的长文/报告由聊天发送侧自动存进来(内容相同按 SHA-256 去重),
 * 任务通过 material_search / material_read / material_save 检索和读取;前台也在每轮背景里看到最近的材料。
 * 所有写盘原子替换,写失败不影响调用方(存档失败时返回的内存记录仍可用于本次回执)。
 */
class MaterialStore(
    private val dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
) : MaterialLibrary {
    private val indexFile = File(dir, "index.json")
    private val contentDir = File(dir, "content")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()
    private var records: List<MaterialRecord>? = null

    /** 聊天发送侧用:归档一段长内容,返回存档回执需要的信息。 */
    fun archive(content: String, sourceConversationId: String? = null, now: Long = clock()): MaterialArchiveResult = synchronized(lock) {
        val raw = trimMaterial(content)
        val clean = capContent(raw.trim())
        val hash = sha256(clean)
        val current = load()
        current.firstOrNull { it.hash == hash }?.let { return MaterialArchiveResult(it.brief(), deduped = true) }
        val id = newId(current)
        val title = titleOf(clean)
        val record = MaterialRecord(
            id = id, title = title, summary = summaryOf(clean), tags = tagsOf(clean),
            createdAtMs = now, chars = clean.length, sourceConversationId = sourceConversationId, hash = hash,
        )
        writeContent(id, clean)
        save(current + record)
        MaterialArchiveResult(record.brief(), deduped = false)
    }

    /** 最近存下的材料(前台背景/对话界面用),新的在前。 */
    fun recent(limit: Int = 5): List<MaterialBrief> = synchronized(lock) {
        load().sortedByDescending { it.createdAtMs }.take(limit.coerceAtLeast(0)).map { it.brief() }
    }

    override fun search(query: String?, sinceMs: Long?, untilMs: Long?, limit: Int): List<MaterialBrief> = synchronized(lock) {
        val all = load().filter { r ->
            (sinceMs == null || r.createdAtMs >= sinceMs) && (untilMs == null || r.createdAtMs <= untilMs)
        }
        val q = query?.trim().orEmpty()
        if (q.isEmpty()) return all.sortedByDescending { it.createdAtMs }.take(limit.coerceAtLeast(0)).map { it.brief() }
        val terms = termsOf(q)
        if (terms.isEmpty()) return emptyList()
        all.mapNotNull { r ->
            val title = r.title.lowercase()
            val summary = r.summary.lowercase()
            val tags = r.tags.joinToString(" ").lowercase()
            val body by lazy { readContent(r.id)?.lowercase().orEmpty() }
            var score = 0
            for (t in terms) {
                val tl = t.lowercase()
                if (tl in title) score += 5
                if (tl in tags) score += 4
                if (tl in summary) score += 3
                if (tl in body) score += 1
            }
            // 每个词都至少在一处出现才算命中
            val hitAll = terms.all { t ->
                val tl = t.lowercase()
                tl in title || tl in tags || tl in summary || tl in body
            }
            if (!hitAll) null else r to score
        }.sortedWith(compareByDescending<Pair<MaterialRecord, Int>> { it.second }.thenByDescending { it.first.createdAtMs })
            .take(limit.coerceAtLeast(0)).map { it.first.brief() }
    }

    override fun read(id: String, offset: Int, maxChars: Int): MaterialRead? = synchronized(lock) {
        val record = load().firstOrNull { it.id == id } ?: return null
        val text = readContent(id) ?: return null
        val start = offset.coerceIn(0, text.length)
        val cap = maxChars.coerceIn(1, MAX_READ_CHARS)
        var end = (start + cap).coerceAtMost(text.length)
        if (end < text.length && end > start && Character.isLowSurrogate(text[end]) && Character.isHighSurrogate(text[end - 1])) end--
        // 起点落在低位代理上时往前挪一位,别把 emoji 切成半个
        val safeStart = if (start in 1 until text.length && Character.isLowSurrogate(text[start]) && Character.isHighSurrogate(text[start - 1])) start - 1 else start
        val piece = text.substring(safeStart, end.coerceAtLeast(safeStart))
        MaterialRead(record.brief(), safeStart, text.length, piece, if (end < text.length) end else null)
    }

    override fun save(content: String, title: String?, sourceConversationId: String?): MaterialSaveOutcome = synchronized(lock) {
        val result = archive(content, sourceConversationId)
        val explicit = title?.trim()?.takeIf { it.isNotEmpty() }
        if (explicit == null || result.deduped) return MaterialSaveOutcome(result.material, result.deduped)
        // 显式给了标题:改那条记录的标题(内容不变)
        val updated = load().map { if (it.id == result.material.id) it.copy(title = explicit.take(TITLE_MAX)) else it }
        save(updated)
        MaterialSaveOutcome(updated.first { it.id == result.material.id }.brief(), deduped = false)
    }

    private fun load(): List<MaterialRecord> {
        records?.let { return it }
        val loaded = runCatching {
            if (!indexFile.isFile) emptyList()
            else json.decodeFromString<MaterialIndexFile>(indexFile.readText()).materials
        }.getOrElse { emptyList() }
        records = loaded
        return loaded
    }

    private fun save(list: List<MaterialRecord>) {
        dir.mkdirs()
        runCatching {
            AtomicFiles.write(indexFile, json.encodeToString(MaterialIndexFile(materials = list)), durable = false)
        }
        records = list
    }

    private fun contentFile(id: String) = File(contentDir, "$id.txt")

    private fun readContent(id: String): String? = runCatching {
        contentFile(id).takeIf { it.isFile }?.readText()
    }.getOrNull()

    private fun writeContent(id: String, text: String) {
        runCatching {
            contentDir.mkdirs()
            AtomicFiles.write(contentFile(id), text, durable = false)
        }
    }

    private fun newId(existing: List<MaterialRecord>): String {
        val used = existing.map { it.id }.toSet()
        while (true) {
            val id = "mat-" + (1..6).map { ID_ALPHABET[random.nextInt(ID_ALPHABET.length)] }.joinToString("")
            if (id !in used && !contentFile(id).exists()) return id
        }
    }

    private val random = kotlin.random.Random.Default

    private fun MaterialRecord.brief() = MaterialBrief(id, title, summary, tags, createdAtMs, chars, sourceConversationId)

    companion object {
        const val MAX_CHARS = 200_000
        const val MAX_READ_CHARS = 20_000
        const val TITLE_MAX = 60
        const val SUMMARY_MAX = 160
        private const val ID_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
        private val SPACE = Regex("\\s+")
        private val LINE_PREFIX = Regex("^[#>*\\-\\s`]+")
        private val CJK = Regex("[\\u4e00-\\u9fff]+")
        private val WORD = Regex("[A-Za-z][A-Za-z0-9]{2,}")
        private val STOP = setOf("the", "and", "for", "with", "that", "this", "from", "are", "was", "were", "have", "has", "not", "but", "you", "your", "can", "will", "would", "should", "there", "their", "they", "them", "then", "than", "into", "out", "about", "after", "before", "when", "what", "which", "who", "how", "why", "all", "any", "its", "it's", "also", "more", "one", "two", "use", "used", "using")

        internal fun trimMaterial(text: String): String = text.trim()

        internal fun capContent(text: String): String {
            if (text.length <= MAX_CHARS) return text
            var end = MAX_CHARS
            if (end > 0 && Character.isHighSurrogate(text[end - 1]) && Character.isLowSurrogate(text[end])) end--
            return text.substring(0, end)
        }

        internal fun titleOf(text: String): String {
            val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            val clean = LINE_PREFIX.replace(line, "").trim().ifEmpty { "材料" }
            return takeWhole(clean, TITLE_MAX)
        }

        internal fun summaryOf(text: String): String {
            val flat = SPACE.replace(text.trim(), " ")
            return if (flat.length <= SUMMARY_MAX) flat else takeWhole(flat, SUMMARY_MAX - 1).trimEnd() + "…"
        }

        internal fun tagsOf(text: String): List<String> {
            val counts = LinkedHashMap<String, Int>()
            fun add(t: String, weight: Int = 1) {
                if (t.length < 2) return
                counts[t] = (counts[t] ?: 0) + weight
            }
            WORD.findAll(text).forEach { m ->
                val w = m.value.lowercase()
                // 超长串(没有空格的长标识符/粘贴文本)不当关键词,免得标签变成一大段原文
                if (w.length in 3..24 && w !in STOP) add(w)
            }
            // 中文连续串:整串太长时取双字片段计数(标题/摘要里的短词自然重复出现)
            CJK.findAll(text).forEach { m ->
                val run = m.value
                if (run.length in 2..6) add(run, 3)
                if (run.length > 2) for (i in 0 until run.length - 1) add(run.substring(i, i + 2))
            }
            return counts.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .take(8).map { it.key }
        }

        private fun termsOf(query: String): List<String> =
            query.lowercase().split(Regex("[\\s,，。;；、]+")).map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(8)

        private fun takeWhole(s: String, max: Int): String {
            if (s.length <= max) return s
            val end = if (max > 0 && s[max - 1].isHighSurrogate() && s[max].isLowSurrogate()) max - 1 else max
            return s.substring(0, end)
        }

        internal fun sha256(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
