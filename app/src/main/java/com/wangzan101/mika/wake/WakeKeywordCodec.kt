package com.wangzan101.mika.wake

import android.content.Context

/** 自定义唤醒词校验不通过的原因(UI 据此显示文案)。 */
sealed interface KeywordProblem {
    /** 输入里有汉字不在拼音字典里(生僻字)。[chars] 按输入顺序列出。 */
    data class UnknownChars(val chars: List<Char>) : KeywordProblem
    data object NotChinese : KeywordProblem
    data object TooShort : KeywordProblem
    data object TooLong : KeywordProblem
    /** 每个字都认识,但拼出来的读音模型音素表覆盖不了(极罕见读音)。 */
    data object UnsupportedReading : KeywordProblem
}

/**
 * 自定义唤醒词 → sherpa-onnx 词表行。
 *
 * 词表行的音素是「声母 + 带调韵母」(模型 tokens.txt 的音素体系),用户输入的是汉字,
 * 中间经 assets 的 pinyin-dict.txt(字→TONE3 读音列表,pypinyin 生成)和这里的手写映射:
 * - y/w 系音节还原成语音韵母(ya→ia、you→iu、wu→u…),y/w 本身不出现在音素里;
 * - ü 系按模型实际覆盖给候选(üe→üe/ue、üan→üan/uan、ün→ün/un、ü→ü/u),逐个对照 tokens 留能用的;
 * - 轻声(5)落无调韵母 token。
 *
 * 生成的每行都逐 token 对照模型 tokens.txt,含 OOV 的行整行丢弃——词表带不认识的 token 会让
 * 原生侧崩溃(见 [com.wangzan101.mika.voice.ondevice.OnDeviceKws] 的注释)。主行(每字首选读音、
 * boost 3.0)立不住时整词判为不支持;变体(无调、多音字次读音,boost 2.5)能立几行算几行。
 */
object WakeKeywordCodec {
    /** 未自定义时的唤醒词,与 assets/voice-models/wake-keywords.txt 的内置行同词。 */
    const val DEFAULT_KEYWORD = "爱丽丝"
    const val MIN_LEN = 2
    const val MAX_LEN = 6

    private const val DICT_ASSET = "voice-models/pinyin-dict.txt"
    @Volatile private var dictCache: Map<Char, List<String>>? = null

    /** 字→TONE3 读音列表(首选在前)。assets 字典 190KB,进程内缓存一份。 */
    fun loadDict(context: Context): Map<Char, List<String>> {
        dictCache?.let { return it }
        val map = HashMap<Char, List<String>>(24_000)
        context.assets.open(DICT_ASSET).bufferedReader().useLines { lines ->
            lines.forEach { line ->
                val parts = line.split(' ')
                if (parts.size >= 2) map[parts[0][0]] = parts.drop(1)
            }
        }
        dictCache = map
        return map
    }

    /** 校验输入:纯汉字、长度合适、每个字都在字典里。通过返回 null。 */
    fun validate(keyword: String, dict: Map<Char, List<String>>): KeywordProblem? {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return KeywordProblem.TooShort
        if (!trimmed.all { it in '\u4E00'..'\u9FFF' }) return KeywordProblem.NotChinese
        if (trimmed.length < MIN_LEN) return KeywordProblem.TooShort
        if (trimmed.length > MAX_LEN) return KeywordProblem.TooLong
        val unknown = trimmed.filter { it !in dict }
        return if (unknown.isNotEmpty()) KeywordProblem.UnknownChars(unknown.toSet().toList()) else null
    }

    /** 校验并生成词表内容(多行文本,直接写进 keywords 文件);失败时 second 给出原因。 */
    fun build(keyword: String, dict: Map<Char, List<String>>, tokens: Set<String>): Pair<String, KeywordProblem?> {
        validate(keyword, dict)?.let { return "" to it }
        val name = keyword.trim()
        val readings = name.map { dict[it]!! }
        val primary = tokenLine(readings.map { it.first() }, tokens)
        if (primary == null) return "" to KeywordProblem.UnsupportedReading
        val rows = StringBuilder(primary).append(" :3.0 @").append(name).append('\n')
        // 变体 1:全部轻声(无调韵母)——对声调不敏感的口音
        tokenLine(readings.map { it.first() }, tokens, forceNeutral = true)?.let {
            rows.append(it).append(" :2.5 @").append(name).append('\n')
        }
        // 变体 2/3:多音字的次读音(每行只换一个字,防组合爆炸)
        var variants = 0
        for (i in readings.indices) {
            if (variants >= 2) break
            val alt = readings[i].getOrNull(1) ?: continue
            val syllables = readings.mapIndexed { j, r -> if (j == i) alt else r.first() }
            tokenLine(syllables, tokens)?.let {
                rows.append(it).append(" :2.5 @").append(name).append('\n')
                variants++
            }
        }
        return rows.toString() to null
    }

    /** 一组音节 → 一行音素串(空格分隔);任一音节找不到能过 [tokens] 校验的候选时返回 null。 */
    private fun tokenLine(syllables: List<String>, tokens: Set<String>, forceNeutral: Boolean = false): String? {
        val parts = mutableListOf<String>()
        for (syl in syllables) {
            val tone = if (forceNeutral) 5 else syl.last() - '0'
            val candidates = syllableTokens(syl.dropLast(1), tone)
            val chosen = candidates.firstOrNull { seq -> seq.all { it in tokens } } ?: return null
            parts += chosen
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" ")
    }

    /** 音节的全部可行 token 序列(ü 系给多个候选,调用方逐个对照 tokens)。 */
    private fun syllableTokens(base: String, tone: Int): List<List<String>> {
        var initial = ""
        var final = base
        for (ini in INITIALS) if (base.startsWith(ini)) { initial = ini; final = base.substring(ini.length); break }
        val finals: List<String> = when (initial) {
            "y" -> listOfNotNull(Y_FINALS[final])
            "w" -> listOfNotNull(W_FINALS[final])
            else -> FINAL_FALLBACKS[final] ?: listOf(final)
        }
        if (initial == "y" || initial == "w") initial = ""
        return finals.mapNotNull { f -> markedFinal(f, tone)?.let { listOf(initial, it).filter(String::isNotEmpty) } }
    }

    /** 给韵母加调号;该调在这个韵母上标不出来时返回 null。 */
    private fun markedFinal(final: String, tone: Int): String? {
        if (tone == 5) return final
        val target = when {
            final.endsWith("iu") -> 'u'
            final.endsWith("ui") -> 'i'
            final.contains('a') -> 'a'
            final.contains('o') -> 'o'
            final.contains('e') -> 'e'
            final.contains('ü') -> 'ü'
            final.contains('u') -> 'u'
            final.contains('i') -> 'i'
            else -> return null
        }
        val marks = MARKS.getValue(target)
        return final.replaceFirst(target, marks[tone - 1])
    }

    /** 声母,长的在前(zh/ch/sh 先于 z/c/s/h)。 */
    private val INITIALS = listOf(
        "zh", "ch", "sh", "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h",
        "j", "q", "x", "r", "z", "c", "s", "y", "w",
    )

    /** y 系音节剥掉 y 后的韵母 → 语音韵母。 */
    private val Y_FINALS = mapOf(
        "a" to "ia", "ao" to "iao", "an" to "ian", "ang" to "iang", "e" to "ie",
        "i" to "i", "in" to "in", "ing" to "ing", "ong" to "iong", "ou" to "iu",
        "u" to "ü", "ue" to "üe", "uan" to "üan", "un" to "ün",
    )

    /** w 系音节剥掉 w 后的韵母 → 语音韵母。 */
    private val W_FINALS = mapOf(
        "a" to "ua", "ai" to "uai", "an" to "uan", "ang" to "uang", "ei" to "ui",
        "en" to "un", "o" to "uo", "u" to "u",
    )

    /** 模型音素表里 ü 系可能合并在 u 系:两个候选都试,能过 tokens 校验的留下。 */
    private val FINAL_FALLBACKS = mapOf(
        "ü" to listOf("ü", "u"),
        "üe" to listOf("üe", "ue"),
        "üan" to listOf("üan", "uan"),
        "ün" to listOf("ün", "un"),
    )

    /** 韵母加调对照:每种主要元音的 1–4 声。 */
    private val MARKS = mapOf(
        'a' to "āáǎà", 'o' to "ōóǒò", 'e' to "ēéěè",
        'i' to "īíǐì", 'u' to "ūúǔù", 'ü' to "ǖǘǚǜ",
    )
}
