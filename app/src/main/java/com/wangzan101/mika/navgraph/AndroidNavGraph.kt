package com.wangzan101.mika.navgraph

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.wangzan101.mika.core.navgraph.GrayDecoder
import com.wangzan101.mika.core.navgraph.GrayImage
import com.wangzan101.mika.core.navgraph.NavGraphStore
import java.io.File

/**
 * 截图导航图存处的 Android 装配:事件落在 `files/navgraph/events.jsonl`,
 * 画面解码用 BitmapFactory(感知哈希去重用;解不出为 null,只少一路校验)。
 */
object AndroidNavGraph {

    /** JPEG → 9×8 灰度。 */
    private val decoder = GrayDecoder { bytes ->
        runCatching {
            val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@runCatching null
            val small = if (src.width == com.wangzan101.mika.core.navgraph.DHash.W && src.height == com.wangzan101.mika.core.navgraph.DHash.H) src
            else Bitmap.createScaledBitmap(src, com.wangzan101.mika.core.navgraph.DHash.W, com.wangzan101.mika.core.navgraph.DHash.H, true)
            try {
                val w = small.width
                val h = small.height
                val px = IntArray(w * h)
                small.getPixels(px, 0, w, 0, 0, w, h)
                GrayImage(w, h, IntArray(px.size) { i ->
                    val p = px[i]
                    // 亮度 = R*299 + G*587 + B*114,取整(0–255)
                    ((p shr 16 and 0xFF) * 299 + (p shr 8 and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
                })
            } finally {
                if (small !== src) small.recycle()
                src.recycle()
            }
        }.getOrNull()
    }

    /** 每个任务一份实例(无状态,事件文件每次现读);主任务装配时传给工具分发器。 */
    fun store(context: Context): NavGraphStore =
        NavGraphStore(File(context.applicationContext.filesDir, "navgraph"), decoder)

    /**
     * 任务/阶段完成后由代码确定性生成并落库快速索引(不依赖模型自觉调 nav_build)。
     * 失败返回 null 且不抛异常,不影响任务结局。
     */
    fun autoIndex(context: Context, runId: String, goal: String, events: List<com.wangzan101.mika.core.run.record.RunEvent>): com.wangzan101.mika.core.navgraph.BuildOutcome? =
        runCatching {
            val store = store(context)
            val pm = context.applicationContext.packageManager
            val labelOf: (String) -> String = { pkg ->
                runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
            }
            val outcome = com.wangzan101.mika.core.navgraph.AutoNav.build(runId, goal, events, store.state(), System.currentTimeMillis(), labelOf) ?: return@runCatching null
            if (!store.appendAll(outcome.events)) return@runCatching null
            outcome
        }.getOrNull()
}
