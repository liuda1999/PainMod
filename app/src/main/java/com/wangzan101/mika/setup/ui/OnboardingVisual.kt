package com.wangzan101.mika.setup.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.ui.theme.LocalMikaColors
import com.wangzan101.mika.ui.theme.MikaColors
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 首次上手三步专用的「深空星云」视觉:深空渐变底、缓慢漂移的星云光晕、玻璃质感卡片、发光分页点。
 * 皮肤开关([com.wangzan101.mika.ui.components.LocalOnboardingSkin])由 [OnboardingSkin] 提供,
 * 只在三屏里开着;深空配色见 [forOnboarding],页面底见 [OnboardingBackground]。
 */

/** 向导皮肤:深空配色 + 玻璃卡片开关。内容里的颜色从 [MikaTheme.colors] 取到的是深空版。 */
@Composable
fun OnboardingSkin(content: @Composable () -> Unit) {
    val base = MikaTheme.colors
    val skin = remember(base.accent, base.onAccent) { base.forOnboarding() }
    CompositionLocalProvider(LocalMikaColors provides skin, content = content)
}

/** 深空星云版配色:固定深色基调(不跟系统深浅色走),保留用户选的强调色。 */
fun MikaColors.forOnboarding(): MikaColors = MikaColors(
    bg = Color(0xFF070A14),
    // 不透明:弹窗(MikaDialog 用 surface 当容器色)必须挡住下层,半透明会透出下面的表单内容
    surface = Color(0xFF1A1D27),
    fill = Color(0x16FFFFFF),
    ink = Color(0xFFF2F4FA),
    ink2 = Color(0xFFA9B2C6),
    ink3 = Color(0xFF79839C),
    inkSoft = Color(0xFFCBD3E4),
    hair = Color(0x1FFFFFFF),
    edge = Color.Transparent,
    cardTop = Color(0x14FFFFFF),
    cardBottom = Color(0x0FFFFFFF),
    cardBorder = Color(0x2BFFFFFF),
    cardHighlight = Color(0x40FFFFFF),
    accent = accent,
    accentSoft = accent.copy(alpha = 0x33 / 255f),
    onAccent = onAccent,
    ok = Color(0xFF3CCF7A),
    okSoft = Color(0x243CCF7A),
    warn = Color(0xFFFFB340),
    warnSolid = Color(0xFFFF9F0A),
    warnSoft = Color(0x29FF9F0A),
    bad = Color(0xFFFF6961),
    badSoft = Color(0x24FF6961),
    neutralSoft = Color(0x12FFFFFF),
    answer = Color(0x0DFFFFFF),
    greySoft = Color(0x38767680),
    glass = Color(0x1FFFFFFF),
    glassEdge = Color(0x2BFFFFFF),
    cardShadow = Color.Transparent,
    floatShadow = Color(0xFF000000),
    thumb = Color(0xFFFFFFFF),
    series = series,
    seriesOther = seriesOther,
    grid = Color(0x12FFFFFF),
    isDark = true,
)

/** 向导页底:深空垂直渐变 + 三团缓慢漂移的星云光晕(紫、蓝、一抹暖红);关动效时静止。 */
@Composable
fun OnboardingBackground(content: @Composable BoxScope.() -> Unit) {
    val reduce = MikaTheme.reduceMotion
    val t1 = remember { Animatable(0.9f) }
    val t2 = remember { Animatable(2.4f) }
    LaunchedEffect(reduce) {
        if (reduce) return@LaunchedEffect
        launch {
            while (true) t1.animateTo(t1.value + (2f * PI).toFloat(), tween(27_000, easing = LinearEasing))
        }
        launch {
            while (true) t2.animateTo(t2.value + (2f * PI).toFloat(), tween(19_000, easing = LinearEasing))
        }
    }
    Box(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF0B1020), Color(0xFF05070E))))
            .drawBehind {
                glow(Offset(size.width * (0.28f + 0.10f * sin(t1.value)), size.height * (0.14f + 0.06f * cos(t1.value))), size.width * 0.72f, Color(0x387B5CFF))
                glow(Offset(size.width * (0.74f + 0.12f * cos(t2.value)), size.height * (0.30f + 0.08f * sin(t2.value))), size.width * 0.66f, Color(0x2B2E6BFF))
                glow(Offset(size.width * (0.50f + 0.16f * sin(t1.value * 0.6f + t2.value * 0.4f)), size.height * (0.84f + 0.06f * cos(t2.value))), size.width * 0.82f, Color(0x1FFF5A4E))
            },
        content = content,
    )
}

/** 一团柔光:径向渐变,从 [color] 淡到透明。 */
private fun DrawScope.glow(center: Offset, radius: Float, color: Color) {
    drawCircle(
        Brush.radialGradient(listOf(color, Color.Transparent), center = center, radius = radius),
        radius = radius,
        center = center,
    )
}

/** 向导分页点:当前一步是发光的强调色长条,其余是暗点;切换时长度平滑过渡。 */
@Composable
fun OnboardingProgressDots(count: Int, current: Int, modifier: Modifier = Modifier) {
    val c = MikaTheme.colors
    Row(modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(7.dp, androidx.compose.ui.Alignment.CenterHorizontally)) {
        repeat(count) { i ->
            val on = i == current
            val w by animateDpAsState(if (on) 22.dp else 6.dp, spring(dampingRatio = 0.75f, stiffness = 500f), label = "onb-dot")
            Box(
                Modifier.height(6.dp).width(w)
                    .drawBehind {
                        if (on) {
                            val center = Offset(size.width / 2f, size.height / 2f)
                            drawCircle(
                                Brush.radialGradient(listOf(c.accent.copy(alpha = 0.45f), Color.Transparent), center = center, radius = size.width),
                                radius = size.width, center = center,
                            )
                        }
                    }
                    .background(if (on) c.accent else Color(0x28FFFFFF), CircleShape),
            )
        }
    }
}

/** 向导内容的入场动效:渐显 + 上浮;[index] 交错延迟。关动效时直接显示。 */
fun Modifier.onboardingEnter(index: Int = 0): Modifier = composed {
    val reduce = MikaTheme.reduceMotion
    var shown by rememberSaveable { mutableStateOf(reduce) }
    LaunchedEffect(Unit) { if (!shown) { delay(index * 70L); shown = true } }
    val t by animateFloatAsState(if (shown) 1f else 0f, tween(420, easing = FastOutSlowInEasing), label = "onb-enter")
    graphicsLayer {
        alpha = t
        translationY = (1f - t) * 26f
    }
}
