package com.wangzan101.mika.cap.phone.freedive

import android.accessibilityservice.AccessibilityService
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.Region
import android.os.Build
import android.view.accessibility.AccessibilityWindowInfo

/**
 * 手势可注入区域与滑动走廊规划:改编自 Freedive(github.com/LarryWg/freedive,MIT License,Copyright LarryWg)。
 * 安卓把手势发给坐标处最上层可触摸窗口;这里先算出「目标 App 窗口里、不被更高层窗口(弹窗、IME、覆盖层)盖住」的区域,
 * 再在其中规划一条不擦到任何该绕开元素的直线走廊。走廊盖不全就不滑(宁可回退,不盲划)。
 */

/** 放大镜开着、键盘顶着时不注入:落点会落到被放大的界面或输入法上。 */
internal fun magnificationNormal(service: AccessibilityService): Boolean = try {
    val magnifier = service.magnificationController
    @Suppress("DEPRECATION")
    when {
        Build.VERSION.SDK_INT >= 34 -> magnifier.magnificationConfig?.isActivated == false
        Build.VERSION.SDK_INT >= 33 -> magnifier.magnificationConfig?.scale == 1f
        else -> magnifier.scale == 1f
    }
} catch (_: RuntimeException) {
    false
}

internal fun hasKeyboardOnDisplay(windows: List<AccessibilityWindowInfo>, displayId: Int): Boolean =
    windows.any { it.displayId == displayId && it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

/**
 * 目标窗口在 [displayId] 上可注入的区域:窗口区域 ∩ [area] − [strip] − 同屏更高层的其他窗口。
 * 目标窗口必须 active、focused、TYPE_APPLICATION、非画中画;找不到或区域为空返回 null。
 */
internal fun injectedRegion(
    windows: List<AccessibilityWindowInfo>,
    appWindowId: Int,
    displayId: Int,
    area: Rect,
    strip: Rect?,
): Region? = try {
    val app = windows.singleOrNull {
        it.id == appWindowId && it.isActive && it.isFocused &&
            it.displayId == displayId && it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
            !it.isInPictureInPictureMode
    } ?: return null
    val region = Region().also(app::getRegionInScreen)
    region.op(area, Region.Op.INTERSECT)
    if (strip != null && !strip.isEmpty) region.op(strip, Region.Op.DIFFERENCE)
    for (other in windows) {
        if (other.id != app.id && other.displayId == displayId && other.layer >= app.layer) {
            region.op(Region().also(other::getRegionInScreen), Region.Op.DIFFERENCE)
        }
    }
    region.takeUnless { it.isEmpty }
} catch (_: RuntimeException) {
    null
}

/** [rect] 整个落在这个区域内(不是相交)。 */
internal fun Region.coversRect(rect: Rect): Boolean =
    !rect.isEmpty && !Region(rect).op(this, Region.Op.DIFFERENCE)

/** 一条规划好的直线滑动:起点、终点与必须完整落在可注入区域里的走廊。 */
internal data class FreediveSwipe(val start: PointF, val end: PointF, val corridor: Rect)

/**
 * 在 [region] 里规划一条沿 [horizontal] 方向的直线滑动。做法(与上游一致):
 * 区域按 [margin] 内缩;把 [blocks](该绕开的元素区域)从区域里挖掉;
 * 中间一条走廊,上下(左右)各一条偏移走廊,第一条完整落在区域里的就出发。
 * [scope] 非空时走廊必须与其相交;找不到走廊返回 null(调用方回退原链)。
 */
internal fun routeSwipe(
    region: Region,
    horizontal: Boolean,
    forward: Boolean,
    area: Rect,
    margin: Int,
    scope: Rect?,
    blocks: List<Rect>,
): FreediveSwipe? {
    if (margin <= 0) return null
    if (scope != null && !region.op(scope, Region.Op.INTERSECT)) return null
    val safe = Rect(area).apply { inset(margin, margin) }
    val length = if (horizontal) safe.width() else safe.height()
    val breadth = if (horizontal) safe.height() else safe.width()
    if (safe.isEmpty || length < 4 * margin || scope == null && breadth < 4 * margin) return null
    for (block in blocks) region.op(block, Region.Op.DIFFERENCE)
    for (lane in listOf(0, -1, 1)) {
        val cx = safe.centerX() + if (horizontal) 0 else lane * safe.width() / 4
        val cy = safe.centerY() + if (horizontal) lane * safe.height() / 4 else 0
        val dx = if (horizontal) safe.width() / 4 else 0
        val dy = if (horizontal) 0 else safe.height() / 4
        val path = Rect(cx - dx, cy - dy, cx + dx, cy + dy)
        val corridor = Rect(path).apply { inset(-margin / 2, -margin / 2) }
        if (!region.coversRect(corridor)) continue
        val low = PointF(path.left.toFloat(), path.top.toFloat())
        val high = PointF(path.right.toFloat(), path.bottom.toFloat())
        return when {
            horizontal && forward -> FreediveSwipe(low, high, corridor)
            horizontal -> FreediveSwipe(high, low, corridor)
            forward -> FreediveSwipe(low, high, corridor)
            else -> FreediveSwipe(high, low, corridor)
        }
    }
    return null
}
