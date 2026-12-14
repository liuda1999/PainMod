package com.wangzan101.mika.chat.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.graphics.drawable.toBitmap
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.uiLocale
import kotlin.math.max
import kotlin.random.Random
import com.wangzan101.mika.settings.RecommendedTask
import com.wangzan101.mika.ui.theme.MikaIcons

/**
 * 一条输入框上方建议栏里的示例:点了把 [task] 的提示词填进输入框;[app] 是手机上对应 App 的图标,
 * 没有时用 [fallback]。
 */
internal data class Idea(val task: RecommendedTask, val app: ImageBitmap?, val fallback: ImageVector)

/** 内置的灵感示例:文字 + 用哪类系统动作找到接它的 App。找不到 App 的不显示。 */
private class Seed(val id: String, val text: Int, val intent: () -> Intent, val fallback: ImageVector)

private val seeds = listOf(
    Seed("maps", R.string.chat_idea_maps, { Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=coffee")) }, MikaIcons.Globe),
    Seed("camera", R.string.chat_idea_camera, { Intent(MediaStore.ACTION_IMAGE_CAPTURE) }, MikaIcons.Camera),
    Seed("sms", R.string.chat_idea_sms, { Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")) }, MikaIcons.Message),
    Seed("news", R.string.chat_idea_news, { Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")) }, MikaIcons.Search),
    Seed("dark", R.string.chat_idea_dark, { Intent(Settings.ACTION_SETTINGS) }, MikaIcons.Moon),
    Seed("music", R.string.chat_idea_music, { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC) }, MikaIcons.Spark),
    Seed("email", R.string.chat_idea_email, { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_EMAIL) }, MikaIcons.Message),
    Seed("screenshot", R.string.chat_idea_screenshot, { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY) }, MikaIcons.Photo),
    Seed("meeting", R.string.chat_idea_meeting, { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR) }, MikaIcons.Calendar),
)

/** 案例库里手机装了的少于这么多条,就拿系统动作的示例补上。 */
private const val MIN_LIBRARY = 8

private const val ICON_PX = 128

/**
 * 输入框上方建议栏的示例:案例库里手机装了的,按场景错开取前几条;装得不够多时拿系统动作的示例补上。
 * 读 PackageManager、画图标,放在后台线程调用。
 */
internal fun loadSuggestions(context: Context, random: Random): List<Idea> {
    val pm = context.packageManager
    fun iconOf(pkg: String): ImageBitmap? = icons.getOrPut(pkg) {
        runCatching { renderIcon(pm.getApplicationIcon(pkg)).asImageBitmap() }.getOrNull() ?: return null
    }
    fun handler(intent: Intent): String? = runCatching {
        pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .map { it.activityInfo.packageName }.firstOrNull { it != "android" && !isOwn(context, it) }
    }.getOrNull()

    val library = IdeaLibrary.load(context, uiLocale()).mapIndexedNotNull { i, e ->
        val pkg = e.packages.firstOrNull { iconOf(it) != null } ?: return@mapIndexedNotNull null
        Triple(e, pkg, Idea(RecommendedTask("idea-lib-$i", e.text, e.text), iconOf(pkg), MikaIcons.Spark))
    }
    val filler = if (library.size >= MIN_LIBRARY) emptyList() else seeds.mapNotNull { seed ->
        val pkg = handler(seed.intent()) ?: return@mapNotNull null
        val text = tr(seed.text)
        pkg to Idea(RecommendedTask("idea-${seed.id}", text, text), iconOf(pkg), seed.fallback)
    }
    val rows = IdeaLibrary.arrange(library.map { it.first.scene to it.third } + filler.map { "system" to it.second }, { it.first }, random)
    return (0 until (rows.maxOfOrNull { it.size } ?: 0)).flatMap { i -> rows.mapNotNull { it.getOrNull(i)?.second } }.take(8)
}

/**
 * 把 App 图标画成一张铺满的方图,建议栏里统一裁成同一种圆角。
 * 自适应图标直接画前景和背景两层(外圈本来就是给系统裁形状用的,裁掉);老式图标去掉四周的透明留白。
 */
private fun renderIcon(d: android.graphics.drawable.Drawable): Bitmap {
    val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    if (d is android.graphics.drawable.AdaptiveIconDrawable && (d.background != null || d.foreground != null)) {
        // 两层是 108dp,能看见的是中间 72dp:每边多出 18/72 = 25%
        val pad = ICON_PX / 4
        listOf(d.background, d.foreground).forEach { layer ->
            layer ?: return@forEach
            layer.setBounds(-pad, -pad, ICON_PX + pad, ICON_PX + pad)
            layer.draw(canvas)
        }
        return bmp
    }
    val raw = d.toBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
    val px = IntArray(ICON_PX * ICON_PX).also { raw.getPixels(it, 0, ICON_PX, 0, 0, ICON_PX, ICON_PX) }
    var l = ICON_PX; var t = ICON_PX; var r = -1; var b = -1
    for (y in 0 until ICON_PX) for (x in 0 until ICON_PX) if ((px[y * ICON_PX + x] ushr 24) > 24) {
        if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
    }
    if (r < l || b < t) return raw
    val side = max(r - l, b - t) + 1
    val cx = (l + r) / 2; val cy = (t + b) / 2
    val src = android.graphics.Rect(cx - side / 2, cy - side / 2, cx - side / 2 + side, cy - side / 2 + side)
    canvas.drawBitmap(raw, src, android.graphics.Rect(0, 0, ICON_PX, ICON_PX), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
    return bmp
}

/** PainMod 自己(以及开发版、测试版)不进示例。 */
private fun isOwn(context: Context, pkg: String) = pkg == context.packageName || pkg.startsWith("com.wangzan101.mika")

/** 已经画好的 App 图标,按包名;App 换了图标要等进程重启才更新,够用。 */
private val icons = java.util.concurrent.ConcurrentHashMap<String, ImageBitmap>()
