package com.wangzan101.mika.cap.phone.freedive

import android.graphics.Path
import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityWindowInfo
import com.wangzan101.mika.cap.phone.a11y.AndroidScreen
import com.wangzan101.mika.cap.phone.a11y.ScreenReader
import com.wangzan101.mika.core.screen.uistate.UiStates
import com.wangzan101.mika.settings.FeatureFlags
import kotlin.math.abs

private const val TAG = "PhoneFreedive"

/**
 * Freedive 执行前端(动作级优先):直线滑动先经它的遮挡计算与走廊规划,
 * 全部通过才发出手势;任何一步不满足都返回 false,由调用方回退原链
 * (节奏注入 → 无障碍手势 → shell 注入)。改编自 Freedive(MIT),见 THIRD_PARTY_NOTICES。
 *
 * 长按(两点重合)、多点、弧线不走这里:那是原链有明确语义的路径。
 */
internal suspend fun AndroidScreen.freediveSwipePreferred(points: List<Pair<Int, Int>>, durationMs: Long): Boolean {
    if (!FeatureFlags.get(a11y).freediveExec()) return skip("switch_off")
    if (!hasDisplay || displayId < 0 || handedOver()) return skip("no_display")
    if (points.size != 2 || points[0] == points[1]) return skip("not_straight_swipe")
    val (x1, y1) = points[0]
    val (x2, y2) = points[1]
    if (abs(x2 - x1) < 8 && abs(y2 - y1) < 8) return skip("too_short")
    return try {
        val windows = a11y.windowsOn(displayId)
        if (windows.isEmpty() || hasKeyboardOnDisplay(windows, displayId)) return skip("keyboard_or_no_windows")
        if (!magnificationNormal(a11y)) return skip("magnified")
        // Android 把手势发给落点处最上层可触摸窗口:起点必须唯一命中一个 active+focused 的应用窗口。
        val app = appWindowAt(windows, x1, y1) ?: return skip("no_single_app_window")
        val area = Rect(0, 0, screenWidth, screenHeight)
        val region = injectedRegion(windows, app, displayId, area, strip = null) ?: return skip("no_region")
        val horizontal = abs(x2 - x1) >= abs(y2 - y1)
        val forward = if (horizontal) x2 > x1 else y2 > y1
        val margin = minOf(screenWidth, screenHeight) / 5
        val blocks = swipeBlocks(windows)
        val swipe = routeSwipe(region, horizontal, forward, area, margin, scope = null, blocks = blocks)
            ?: return skip("no_corridor")
        // 终点也必须落在可注入区域内(滑进更高层窗口会误触它)。
        if (!region.coversRect(Rect(x2 - 4, y2 - 4, x2 + 4, y2 + 4))) return skip("endpoint_covered")
        val path = Path().apply {
            moveTo(swipe.start.x, swipe.start.y)
            lineTo(swipe.end.x, swipe.end.y)
        }
        val sent = a11y.gesture(displayId, path, durationMs.coerceIn(200L, 3_000L))
        if (sent) Log.i(TAG, "swipe injected via corridor lane=$durationMs")
        sent
    } catch (_: RuntimeException) {
        skip("error")
    }
}

/** 回退原因只记枚举短词,不含页面内容与坐标。 */
private fun skip(reason: String): Boolean {
    Log.i(TAG, "skip: $reason")
    return false
}

/** 坐标补点(ClickFallback)要不要拦:Freedive 的敏感控件词表叠加在原有 mayBeOutward 之上。 */
internal fun AndroidScreen.freediveFallbackBlocked(
    label: String?, resourceId: String?, editor: Boolean, checked: Boolean?,
): Boolean = FeatureFlags.get(a11y).freediveExec() &&
    coordinateFallbackBlocked(label, resourceId, editor, checked)

/** 起点唯一命中的 active+focused 应用窗口 id;系统弹层/多命中/无命中都不注入。 */
private fun appWindowAt(windows: List<AccessibilityWindowInfo>, x: Int, y: Int): Int? {
    val rect = Rect()
    val hits = windows.filter { w ->
        if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION || !w.isActive || !w.isFocused) return@filter false
        w.getBoundsInScreen(rect)
        rect.contains(x, y)
    }
    return hits.singleOrNull()?.id
}

/** 该绕开的元素区域(blocksSwipe 词表 + SeekBar/RatingBar 类名),供走廊规划挖除。 */
private fun AndroidScreen.swipeBlocks(windows: List<AccessibilityWindowInfo>): List<Rect> {
    val read = ScreenReader.read(windows, screenWidth, screenHeight)
    val rect = Rect()
    return read.entries.mapNotNull { entry ->
        val el = entry.element
        val className = entry.node.className?.toString()
        val checked = if (UiStates.CHECKED in el.states) true else null
        val blocked = blocksSwipe(
            label = el.name, resourceId = entry.locator?.resourceId, className = className,
            editor = el.editable, checked = checked, clickable = el.clickable,
            longClickable = false, scrollable = el.scrollable, draggable = false, available = true,
        ) || verificationCue(el.name)
        if (!blocked) return@mapNotNull null
        entry.node.getBoundsInScreen(rect)
        if (rect.isEmpty || !rect.intersect(0, 0, screenWidth, screenHeight)) null else Rect(rect)
    }
}
