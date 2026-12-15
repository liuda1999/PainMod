package com.wangzan101.mika.wake

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility

/**
 * 唤醒对话浮层:「灵动岛」式对话条——扩散涟漪 + 连续波形 + 对话气泡。
 *
 * 窗口通道两级:
 * - 无障碍服务活着时用它加 [TYPE_ACCESSIBILITY_OVERLAY]:z 序高于锁屏,息屏点亮后的锁屏界面上直接可见
 *   (「劫持解锁屏」的浮层版);服务断开退回应用层 overlay。
 * - 没有无障碍(服务被关)时 [TYPE_APPLICATION_OVERLAY]:锁屏上会被 keyguard 遮住,只在解锁状态可见。
 *
 * 动效:浮层出现时从中心扩涟漪,波形是两条相位差的正弦曲线,振幅随麦克风/播放电平实时起伏;
 * 听=快呼吸、想=细脉冲、说=大摆幅。位置自适应:锁屏居中(唤醒动效区),解锁在顶部(不挡屏幕中心)。
 * 所有公开方法任意线程可调,内部汇到主线程。
 */
class WakeOverlay(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var root: LinearLayout? = null
    private var rootBackground: GradientDrawable? = null
    private var assistantBackground: GradientDrawable? = null
    private var wave: WaveView? = null
    private var userBubble: TextView? = null
    private var assistantBubble: TextView? = null
    /** 浮层状态色:正常蓝紫 / 加载中灰色 / 出错红色(2026-12-15 用户要求,能一眼看出现在能不能说话)。 */
    private enum class Tone { Normal, Loading, Error }
    private var tone = Tone.Normal
    /** 当前 assistantBubble 显示的是加载/错误状态文案,进入正常收听时要收起。 */
    private var statusShowing = false
    /** 当前窗口挂在哪个通道上:false=应用层 overlay,true=无障碍 overlay。 */
    private var viaAccessibility = false
    private var attached = false

    /** 对话开始:弹出浮层(带缩放淡入 + 涟漪);已显示则只刷新通道和位置。 */
    fun show() = main.post {
        val wm = pickWindowManager()
        if (wm == null) return@post
        var view = root
        if (view == null) {
            view = buildView()
            root = view
        }
        val params = layout()
        if (attached) {
            runCatching { wm.updateViewLayout(view, params) }
        } else {
            runCatching {
                view.alpha = 0f
                view.scaleX = 0.88f
                view.scaleY = 0.88f
                wm.addView(view, params)
                attached = true
                // T8.2(D10 同款透明度降档,2026-12-10):常驻 65% 不透明(35% 透明)——
                // 对话浮层少遮挡锁屏/桌面,气泡文字仍可读;淡入终点从 1f 降到 0.65f
                view.animate().alpha(0.65f).scaleX(1f).scaleY(1f).setDuration(280).start()
            }
        }
        resetBubbles()
    }

    /** 对话结束:渐出并收起浮层(2026-12-12 用户实测:220ms 太急,对话结束观感是「突然消失」)。 */
    fun hide() = main.post {
        if (!attached) return@post
        val view = root ?: return@post
        view.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(420)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .withEndAction {
            val wm = currentWindowManager() ?: return@withEndAction
            runCatching { wm.removeView(view) }
            attached = false
        }
    }

    /** 麦克风电平 0..1,驱动波形振幅。 */
    fun level(value: Float) = main.post { wave?.level(value.coerceIn(0f, 1f)) }

    /** 模型/识别正在加载:浮层变灰 + 显示等待文案,提示现在还不能说话(2026-12-15 用户要求)。 */
    fun loading(message: String) = main.post {
        applyTone(Tone.Loading)
        statusShowing = true
        assistantBubble?.apply {
            text = message
            alpha = 1f
            visibility = View.VISIBLE
        }
        wave?.mode = WaveView.Mode.Thinking
    }

    /** 加载/识别失败:浮层变红 + 显示错误文案。 */
    fun error(message: String) = main.post {
        applyTone(Tone.Error)
        statusShowing = true
        assistantBubble?.apply {
            text = message
            alpha = 1f
            visibility = View.VISIBLE
        }
        wave?.mode = WaveView.Mode.Thinking
    }

    /** 已可对话但需要提示一句(如离线模型加载失败后切了系统识别):正常颜色 + 保留提示气泡。 */
    fun notice(message: String) = main.post {
        applyTone(Tone.Normal)
        statusShowing = false
        assistantBubble?.apply {
            text = message
            alpha = 1f
            visibility = View.VISIBLE
        }
        wave?.mode = WaveView.Mode.Listening
    }

    /** 助理在等你说:波形快呼吸 + 涟漪;恢复正常蓝紫色,收起加载/错误状态文案。 */
    fun listening() = main.post {
        if (statusShowing) {
            statusShowing = false
            assistantBubble?.visibility = View.GONE
        }
        applyTone(Tone.Normal)
        wave?.mode = WaveView.Mode.Listening
    }

    /** 正在识别/思考:细脉冲。 */
    fun thinking() = main.post {
        if (statusShowing) {
            statusShowing = false
            assistantBubble?.visibility = View.GONE
        }
        applyTone(Tone.Normal)
        wave?.mode = WaveView.Mode.Thinking
        userBubble?.alpha = 1f
    }

    /** 助理在说:大摆幅。 */
    fun speaking() = main.post {
        applyTone(Tone.Normal)
        wave?.mode = WaveView.Mode.Speaking
    }

    /** 你说的话:[final=false] 时还在变(半透明),final 落定。 */
    fun user(text: String, final: Boolean) = main.post {
        if (text.isBlank()) return@post
        userBubble?.apply {
            this.text = text
            alpha = if (final) 1f else 0.62f
            visibility = View.VISIBLE
        }
    }

    /** 助理的回答:[final=false] 时流式追加中,final 落定。 */
    fun assistant(text: String, final: Boolean) = main.post {
        if (text.isBlank()) return@post
        assistantBubble?.apply {
            this.text = text
            alpha = if (final) 1f else 0.62f
            visibility = View.VISIBLE
        }
    }

    /** 选窗口通道:无障碍服务活着优先(锁屏可见),否则应用层。返回 null = 两个都挂不了。 */
    private fun pickWindowManager(): WindowManager? {
        val service = ScreenAccessibility.instance.value
        if (service != null) {
            viaAccessibility = true
            return service.getSystemService(WindowManager::class.java)
        }
        viaAccessibility = false
        return context.getSystemService(WindowManager::class.java)
    }

    private fun currentWindowManager(): WindowManager? =
        (if (viaAccessibility) ScreenAccessibility.instance.value?.getSystemService(WindowManager::class.java)
        else context.getSystemService(WindowManager::class.java))

    private fun resetBubbles() {
        userBubble?.visibility = View.GONE
        assistantBubble?.visibility = View.GONE
        wave?.mode = WaveView.Mode.Listening
        statusShowing = false
        applyTone(Tone.Normal)
    }

    private fun applyTone(value: Tone) {
        tone = value
        val (top, bottom, stroke) = when (value) {
            Tone.Normal -> Triple(0xF0161822.toInt(), 0xE81C2438.toInt(), 0x2EFFFFFF)
            Tone.Loading -> Triple(0xF03A3D46.toInt(), 0xE8484D5A.toInt(), 0x669AA3B2)
            Tone.Error -> Triple(0xF04A1C22.toInt(), 0xE86B242C.toInt(), 0x99FF8A8A.toInt())
        }
        rootBackground?.apply {
            colors = intArrayOf(top, bottom)
            setStroke(dp(1), stroke)
        }
        val (bubbleA, bubbleB) = when (value) {
            Tone.Normal -> 0xFF3B6EF3.toInt() to 0xFF2554C9.toInt()
            Tone.Loading -> 0xFF5A5F6B.toInt() to 0xFF444852.toInt()
            Tone.Error -> 0xFFB93A3A.toInt() to 0xFF8E2626.toInt()
        }
        assistantBackground?.colors = intArrayOf(bubbleA, bubbleB)
        wave?.setTone(loading = value == Tone.Loading, error = value == Tone.Error)
        root?.invalidate()
    }

    private fun layout(): WindowManager.LayoutParams {
        val locked = context.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (viaAccessibility) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                // 对话激活期间屏幕保持常亮(2026-12-12 用户实测):锁屏上对话也常亮,
                // 直到浮层隐藏(hide 里移除窗口时该标志随窗口一起失效),对话状态结束才允许灭屏
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT,
        )
        if (locked) {
            params.gravity = Gravity.CENTER
            params.horizontalMargin = 0.06f
        } else {
            params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            params.y = dp(16)
            params.horizontalMargin = 0.035f
        }
        params.layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        return params
    }

    private fun buildView(): LinearLayout {
        val waveView = WaveView(context)
        wave = waveView
        val user = TextView(context).apply {
            setTextColor(0xFFE8E8ED.toInt())
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = bubble(0x26FFFFFF, 16)
            visibility = View.GONE
        }
        val assistantBg = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            colors = intArrayOf(0xFF3B6EF3.toInt(), 0xFF2554C9.toInt())
            orientation = GradientDrawable.Orientation.TL_BR
        }
        val assistant = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            setPadding(dp(15), dp(11), dp(15), dp(11))
            background = assistantBg
            visibility = View.GONE
        }
        val panelBg = GradientDrawable().apply {
            cornerRadius = dp(26).toFloat()
            colors = intArrayOf(0xF0161822.toInt(), 0xE81C2438.toInt())
            orientation = GradientDrawable.Orientation.TL_BR
            setStroke(dp(1), 0x2EFFFFFF)
        }
        rootBackground = panelBg
        assistantBackground = assistantBg
        userBubble = user
        assistantBubble = assistant
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
            background = panelBg
            elevation = dp(8).toFloat()
            addView(waveView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(64)))
            addView(user, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
            addView(assistant, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        }
    }

    private fun bubble(color: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color)
        setStroke(dp(1), 0x24FFFFFF)
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    /**
     * 波形 + 涟漪:
     * - 背景:唤醒后持续往外扩的两圈涟漪(锁屏「唤醒区」的呼吸感)
     * - 主体:两条相位差 90° 的正弦曲线,两端收敛、中间鼓,振幅 = 模式基线 + 实时电平
     * - 颜色:蓝→紫渐变,发光描边
     */
    private class WaveView(context: Context) : View(context) {
        enum class Mode { Listening, Thinking, Speaking }

        private val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val echoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0x554C8DFF
        }
        private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

        private var level = 0.12f
        private var levelSmooth = 0.12f
        private var loadingTone = false
        private var errorTone = false
        var mode: Mode = Mode.Listening
            set(value) {
                field = value
                postInvalidateOnAnimation()
            }

        fun setTone(loading: Boolean, error: Boolean) {
            loadingTone = loading
            errorTone = error
            postInvalidateOnAnimation()
        }

        fun level(value: Float) {
            level = value
            postInvalidateOnAnimation()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val mid = h / 2f
            val t = System.currentTimeMillis() / 1000.0

            drawRipples(canvas, w, mid, t)
            // 电平平滑:说话时快速跟上,静音时缓缓落回
            levelSmooth += (level - levelSmooth) * 0.25f
            drawWave(canvas, w, h, mid, t, mainCurve = true)
            drawWave(canvas, w, h, mid, t + 0.22, mainCurve = false)
            postInvalidateOnAnimation()
        }

        /** 涟漪:两圈循环扩散,唤醒后一直有(低透明度,只做呼吸感)。 */
        private fun drawRipples(canvas: Canvas, w: Float, mid: Float, t: Double) {
            val maxR = w * 0.34f
            val base = when {
                errorTone -> 0xFF6B6B.toInt()
                loadingTone -> 0x9AA3B2.toInt()
                else -> 0x4C8DFF.toInt()
            }
            for (i in 0 until 2) {
                val phase = ((t + i * 0.75) % 1.5) / 1.5
                ripplePaint.strokeWidth = dp(1.6f)
                ripplePaint.color = fade((0x66 shl 24) or base, (1 - phase).toFloat() * 0.5f)
                canvas.drawCircle(w / 2f, mid, (phase * maxR).toFloat() + dp(6f), ripplePaint)
            }
        }

        /** 一条波形曲线:[main] 是主曲线(粗、亮),副曲线细、淡、相位错开。 */
        private fun drawWave(canvas: Canvas, w: Float, h: Float, mid: Float, t: Double, mainCurve: Boolean) {
            val (base, speed) = when (mode) {
                Mode.Listening -> 0.30f to 4.6
                Mode.Thinking -> 0.12f to 9.0
                Mode.Speaking -> 0.34f to 6.2
            }
            val amplitude = ((base + levelSmooth * 0.9f) * h * 0.5).toFloat()
            val c1 = when {
                errorTone -> if (mainCurve) 0xFFFF6B6B.toInt() else 0xCCC94A4A.toInt()
                loadingTone -> if (mainCurve) 0xFF9AA3B2.toInt() else 0xCC6F7785.toInt()
                else -> if (mainCurve) 0xFF4C8DFF.toInt() else 0x667A5CF0.toInt()
            }
            val c2 = when {
                errorTone -> if (mainCurve) 0xFFFFA08A.toInt() else 0x66C94A4A.toInt()
                loadingTone -> if (mainCurve) 0xFFC3CAD6.toInt() else 0x667C8494.toInt()
                else -> if (mainCurve) 0xFF9A6CFF.toInt() else 0x449A6CFF.toInt()
            }
            val gradient = LinearGradient(
                0f, mid - amplitude, w, mid + amplitude,
                c1,
                c2,
                Shader.TileMode.CLAMP,
            )
            curvePaint.shader = gradient
            curvePaint.strokeWidth = if (mainCurve) dp(2.6f) else dp(1.4f)
            if (mainCurve) {
                curvePaint.maskFilter = BlurMaskFilter(dp(2.5f), BlurMaskFilter.Blur.NORMAL)
            } else {
                curvePaint.maskFilter = null
            }
            val path = android.graphics.Path()
            val steps = 48
            for (i in 0..steps) {
                val x = w * i / steps
                // 两端收敛、中间鼓;电平抬振幅,静音时回到呼吸基线
                val envelope = Math.pow(Math.sin(Math.PI * i / steps), 0.8)
                val y = mid + Math.sin(i / steps.toDouble() * Math.PI * 3.2 + t * speed) *
                    amplitude * envelope * (0.55 + levelSmooth * 0.8)
                if (i == 0) path.moveTo(x, y.toFloat()) else path.lineTo(x, y.toFloat())
            }
            canvas.drawPath(path, curvePaint)
        }

        private fun fade(color: Int, alphaScale: Float): Int {
            val a = (color ushr 24) * alphaScale.coerceIn(0f, 1f)
            return (a.toInt() shl 24) or (color and 0xFFFFFF)
        }

        private fun dp(v: Float): Float = v * resources.displayMetrics.density
    }
}
