package com.wangzan101.mika.wake

import android.content.Context
import android.os.Environment
import com.wangzan101.mika.voice.model.VoiceModelEnvironment
import com.wangzan101.mika.voice.ondevice.OnDeviceKws
import java.io.File

/**
 * 唤醒功能的设置与模型解析。模型正式路径走语音包体系(VoicePackCatalog/Store,设置页的语音包卡片
 * 管下载);开发阶段再留一个外部存储目录的兜底(adb 直接 push 进去就能用,不用打包清单)。
 *
 * 唤醒词只有一个来源:[keyword](设置页与首次引导共用);改词 [setKeyword] 会推进 [configVersion],
 * 监听中的服务看到版本变了就重建引擎(词表由 [prepareKeywordsFile] 现场生成),不用重启应用。
 * 词表文件落在 cacheDir,每次解析引擎都重写——包目录/开发目录里的旧 keywords.txt 不再被读取,
 * 避免旧文件把新词表遮住(此前「新词不触发」的根因)。
 */
object WakeStore {
    private const val PREFS = "wake"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_KEYWORD = "keyword"
    private const val KEY_VERSION = "config_version"

    /** catalog.json 里唤醒词模型的包 id */
    const val PACK_ID = "kws-zh-en-3m"

    /** 开发兜底目录的提示文案(通知里展示两个候选位置)。 */
    const val DEV_DIR_HINT = "外部存储 MikaWake/ 或应用 files/wake/"

    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, value: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // 同步落盘:开关/版本必须原子生效,避免进程马上被杀时磁盘与内存不一致
        prefs.edit().putBoolean(KEY_ENABLED, value)
            .putInt(KEY_VERSION, prefs.getInt(KEY_VERSION, 0) + 1).commit()
    }

    /** 当前唤醒词:用户改过用用户的,否则 [WakeKeywordCodec.DEFAULT_KEYWORD]。 */
    fun keyword(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_KEYWORD, null)
            ?.takeIf { it.isNotBlank() }
            ?: WakeKeywordCodec.DEFAULT_KEYWORD

    /** 改唤醒词:校验通过才落盘;失败给原因(UI 显示)。词与版本同一次同步提交。 */
    fun setKeyword(context: Context, value: String): KeywordProblem? {
        val dict = WakeKeywordCodec.loadDict(context)
        val trimmed = value.trim()
        WakeKeywordCodec.validate(trimmed, dict)?.let { return it }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val unchanged = prefs.getString(KEY_KEYWORD, null) == trimmed
        val editor = prefs.edit().putString(KEY_KEYWORD, trimmed)
        if (!unchanged) editor.putInt(KEY_VERSION, prefs.getInt(KEY_VERSION, 0) + 1)
        val ok = editor.commit()
        if (!ok) android.util.Log.w("WakeStore", "setKeyword commit failed (len=${trimmed.length})")
        return null
    }

    /**
     * 深度校验:称呼能不能真正用作唤醒词——先过字典(中文/长度/生僻字),再对照已安装唤醒模型
     * 的 tokens.txt 试生成词表;找不到模型(还没装语音包)时只按字典校验,词表兜底在解析引擎时进行。
     * 防止把一个引擎读不出的名字写进唤醒词,造成「显示新词、实际按旧内置词表唤醒」的新不一致。
     */
    private fun keywordUsable(context: Context, name: String): Boolean {
        val dict = runCatching { WakeKeywordCodec.loadDict(context) }.getOrNull() ?: return false
        if (WakeKeywordCodec.validate(name, dict) != null) return false
        val tokensFile = runCatching {
            val env = VoiceModelEnvironment.get(context)
            env.voicePackCatalog?.invoke()?.entry(PACK_ID)?.let { entry ->
                env.voicePacks?.installedAny(entry)?.let { pack -> File(pack.dir, "tokens.txt") }
            } ?: devModelDirs(context).firstOrNull { File(it, "tokens.txt").isFile }?.let { File(it, "tokens.txt") }
        }.getOrNull()
        if (tokensFile == null) return true
        return runCatching {
            val tokens = HashSet<String>(600)
            tokensFile.useLines { lines ->
                lines.forEach { line ->
                    val token = line.substringBefore(' ').trim()
                    if (token.isNotEmpty()) tokens += token
                }
            }
            val (content, problem) = WakeKeywordCodec.build(name, dict, tokens)
            problem == null && content.isNotEmpty()
        }.getOrDefault(false)
    }

    /**
     * 从当前人格的称呼同步唤醒词。人格页改的是「怎么称呼智能体」,用户期待重新喊新名字就能唤醒;
     * 之前只改提示词,KWS 仍读另一份旧词,于是出现「改名后怎么喊都没反应」。
     *
     * 只同步引擎确实能生成的中文词:空称呼(表示继续跟随唤醒词)、英文名、超长或生僻字保持原样,
     * 避免为了同步一个无法识别的名字把原本可用的唤醒词覆盖掉。返回是否已更新。
     */
    fun syncFromPersona(context: Context, rawName: String?): Boolean {
        val name = rawName?.trim().orEmpty()
        if (name.isEmpty()) return false
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_KEYWORD, null) == name) return true
        if (!keywordUsable(context, name)) {
            android.util.Log.i("WakeStore", "persona nickname not usable as a wake word (len=${name.length})")
            return false
        }
        val ok = prefs.edit().putString(KEY_KEYWORD, name)
            .putInt(KEY_VERSION, prefs.getInt(KEY_VERSION, 0) + 1).commit()
        if (ok) {
            android.util.Log.i("WakeStore", "wake word synced from persona (len=${name.length})")
        } else {
            android.util.Log.w("WakeStore", "syncFromPersona commit failed (len=${name.length})")
        }
        return ok
    }

    /**
     * 启动校准(2026-12-13 用户反馈):称呼改了但唤醒词还留着旧值——不一致来自旧版本
     * (旧版只改提示词、不碰 KWS),而新版的同步只在「保存动作」时触发,升级后不重新保存就永远对不齐。
     * 服务启动时以当前人格称呼为准校准一次;称呼不可用作唤醒词(英文名/生僻字)时保留现有词并留日志。
     */
    fun reconcileWithPersona(context: Context, nickname: String?): Boolean {
        val name = nickname?.trim().orEmpty()
        if (name.isEmpty()) return false
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_KEYWORD, null) == name) return false
        android.util.Log.i("WakeStore", "reconcile: wake word follows persona nickname (len=${name.length})")
        return syncFromPersona(context, name)
    }

    /** 配置版本:唤醒词/开关一变就 +1;监听服务用它感知变化并重建引擎。 */
    fun configVersion(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_VERSION, 0)

    /**
     * 生成当前唤醒词的词表文件(cacheDir/wake/keywords.txt),逐 token 对照 [modelDir] 的
     * tokens.txt——模型音素表覆盖不了的行会被去掉,主行立不住时返回 null(引擎解析方决定回退到内置词表)。
     * 任何 IO 失败(外部存储没授权、文件损坏)都返回 null,不让异常逃出去——调用方在协程里,顶层抛出就是进程崩溃。
     */
    fun prepareKeywordsFile(context: Context, modelDir: File): File? = runCatching {
        val tokensFile = File(modelDir, "tokens.txt").takeIf { it.isFile } ?: return null
        val tokens = HashSet<String>(600)
        tokensFile.useLines { lines ->
            lines.forEach { line ->
                val token = line.substringBefore(' ').trim()
                if (token.isNotEmpty()) tokens += token
            }
        }
        val dict = WakeKeywordCodec.loadDict(context)
        val kw = keyword(context)
        val (content, problem) = WakeKeywordCodec.build(kw, dict, tokens)
        if (problem != null || content.isEmpty()) {
            // 少见但必须留痕:用户存了词、模型却读不出来时,运行时只能回退内置词表——
            // 不写日志的话表现就是「新词怎么喊都不应」,又回到盲查
            android.util.Log.w("WakeEval", "custom keyword unsupported by model tokens (len=${kw.length})")
            return null
        }
        val dir = File(context.cacheDir, "wake").apply { mkdirs() }
        val out = File(dir, "keywords.txt")
        out.writeText(content)
        out
    }.getOrNull()

    /**
     * 解析可用的唤醒模型:先语音包体系(装好了就用),不行再退外部存储的开发目录。
     * 都没有就 null,服务会提示模型未就位。词表一律由 [prepareKeywordsFile] 生成;
     * 自定义词生成不了(罕见读音)时回退 assets 的内置爱丽丝词表。
     */
    fun resolveEngine(context: Context, threads: Int = 2): OnDeviceKws? {
        runCatching {
            val env = VoiceModelEnvironment.get(context)
            val entry = env.voicePackCatalog?.invoke()?.entry(PACK_ID)
            if (entry != null) env.voicePacks?.installedAny(entry)?.let { pack ->
                packEngine(context, pack, threads)?.let { engine -> return engine }
            }
        }
        // 开发兜底:按候选目录逐个试,第一个能出词表+模型的目录胜出
        // (MikaWake 可能因「所有文件访问」没授权而读不了,不能卡死在它上面)
        runCatching {
            for (dir in devModelDirs(context)) {
                val keywords = prepareKeywordsFile(context, dir)
                    ?: assetFallback(context, dir) ?: continue
                OnDeviceKws.fromDir(dir, keywords, threads)?.let { return it }
            }
        }
        return null
    }

    /** 开发兜底的候选目录:外部存储的 MikaWake/(要「所有文件访问」权限)→ 应用内部 files/wake/(零权限)。 */
    private fun devModelDirs(context: Context): List<File> = listOf(
        File(Environment.getExternalStorageDirectory(), "MikaWake"),
        File(context.filesDir, "wake"),
    )

    /** 语音包路径:词表文件 + 包内模型;词表立不住(罕见读音/缺 tokens)时返回 null,由调用方兜底。 */
    private fun packEngine(context: Context, pack: com.wangzan101.mika.voice.ondevice.InstalledVoicePack, threads: Int): OnDeviceKws? =
        runCatching {
            val keywords = prepareKeywordsFile(context, pack.dir) ?: assetFallback(context, pack.dir)
                ?: return null
            OnDeviceKws.fromPack(pack, keywords, threads)
        }.getOrNull()

    /** 兜底词表:自定义词生成失败时用 assets 的内置词表(爱丽丝),拷到 cacheDir 再交给引擎。 */
    private fun assetFallback(context: Context, modelDir: File): File? {
        val tokensFile = File(modelDir, "tokens.txt").takeIf { it.isFile } ?: return null
        return runCatching {
            val dir = File(context.cacheDir, "wake").apply { mkdirs() }
            val out = File(dir, "keywords-builtin.txt")
            context.assets.open("voice-models/wake-keywords.txt").use { input ->
                out.outputStream().use { input.copyTo(it) }
            }
            out
        }.getOrNull()
    }
}
