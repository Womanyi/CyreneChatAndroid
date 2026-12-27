package chat.api.manyi.com.ui.design.component

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 推理等级滑条 · 复刻 DSH 的 `dsh-better-panel` 那套视觉
 *
 * ## 为什么长这样
 *
 * 这个控件的形状、配色、动效都不是随手画的，而是逐项对照 DSH 里
 * 「推理等级」那一行（Codex 风格）复刻过来的：
 *
 * ```
 * 轨道高 20dp，圆角全圆
 * 填充 = 横向渐变 rgb(77,147,248) → rgb(147,51,234) → rgb(76,29,149)
 *   · t ≤ 1/3  纯蓝
 *   · 1/3～2/3 蓝→紫
 *   · ≥ 2/3    紫→深紫
 * 刻度点 3dp 圆点，越过它的变白（rgba(255,255,255,.5)）
 * 旋钮 28dp 白色圆 + 0 1px 3px rgba(0,0,0,.16) 阴影
 * 高能态（≥2/3 位置）轨道外发光 rgba(168,85,247,.5) + 星尘流动
 * ```
 *
 * ## 为什么自己画而不用 SeekBar
 *
 * 系统 SeekBar 改不出这套渐变轨道 + 白色实心旋钮 + 星尘，而且
 * 各家 ROM 的 SeekBar 默认样式差异极大（有的带刻度槽、有的带上下 padding），
 * 在深色主题下还会露出一圈系统色。自绘一遍所有像素都可控。
 *
 * ## 交互
 *
 *  · 拖动 / 点击轨道都能改档，且有最少 1px 的触控容差
 *  · 落点吸附到最近档位（不是连续值），松手回调
 *  · 拖动中实时画「吸附后」的位置，跟手但不漂移
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class ReasoningSliderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    // ---------------- 几何 ----------------

    /**
     * dp → px。
     *
     * ⚠️ 这里**直接读** `resources.displayMetrics`，不缓存到字段。
     *
     * 踩过的坑：原先写的是
     * ```
     * private val trackHeight = dp(20f)          // 先算
     * private val density = resources...density  // 后算
     * ```
     * Kotlin 的属性按**声明顺序**初始化，所以 `dp()` 执行时 `density` 还是
     * 默认值 0f —— 轨道高、旋钮直径、刻度点全部算成了 0，
     * 界面上只剩几个半透明小点，看起来像「控件没渲染」。
     *
     * 走函数就不用担心谁先谁后。
     */
    private fun dp(v: Float) = v * resources.displayMetrics.density

    private val trackHeight = dp(20f)
    private val knobSize = dp(28f)
    private val tickSize = dp(3f)

    // ---------------- 绘制物 ----------------

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val knobShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x1A000000          // rgba(0,0,0,.10)，柔和但不硬
        maskFilter = android.graphics.BlurMaskFilter(dp(2.5f), android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    /** 高能态的紫色外发光 */
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x80A855F7.toInt()  // rgba(168,85,247,.5)
        maskFilter = android.graphics.BlurMaskFilter(dp(6f), android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    /** 星尘粒子（高能态才动） */
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    private val trackRect = RectF()

    // ---------------- 状态 ----------------

    /**
     * 档位值（wire 取值），顺序即档位顺序。
     *
     * 例：Loomy 是 `["none","low","medium","high","xhigh"]`，
     * Raccoon 是 `["Minimal","Low","Medium","High","Max"]`。
     * 控件只认位置，具体发什么是外部的事。
     */
    var levels: List<String> = emptyList()
        set(value) {
            field = value
            if (index >= value.size) index = (value.size - 1).coerceAtLeast(0)
            invalidate()
        }

    /** 当前档位下标 */
    var index: Int = 0
        set(value) {
            val clamped = value.coerceIn(0, (levels.size - 1).coerceAtLeast(0))
            if (field == clamped) return
            val from = field
            field = clamped
            animateTo(from, clamped)
        }

    /**
     * 位置过渡动画。
     *
     * 档位是**离散**的，直接改 index 会让旋钮瞬移 —— 尤其在 5 档滑条上，
     * 瞬移看起来很生硬，也不容易判断「到底走了几格」。
     *
     * 这里只插值一个 0..1 的偏移量给绘制用，真实 index 立刻更新
     * （否则回调会被动画拖住）。
     */
    private var animFrom: Float = -1f
    private var animTo: Float = -1f
    private var animT: Float = 1f
    private var animator: android.animation.ValueAnimator? = null

    /** 绘制用的「视觉位置」：动画中取插值，静止时就是 index */
    private fun visualProgress(): Float {
        if (animT >= 1f || animFrom < 0f) return progressOf(index)
        val fromP = progressOf(animFrom.toInt())
        val toP = progressOf(animTo.toInt())
        return fromP + (toP - fromP) * animT
    }

    private fun animateTo(from: Int, to: Int) {
        animator?.cancel()
        animFrom = from.toFloat()
        animTo = to.toFloat()
        animT = 0f
        animator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220L
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener {
                animT = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /** 档位变化回调（拖动中连续回调，调用方自行决定是否落盘） */
    var onLevelChange: ((Int) -> Unit)? = null

    /**
     * 是否可交互。
     *
     * 不能叫 `enabled` —— 那会和 [View.setEnabled] 撞 JVM 签名，
     * 编译期直接报 Accidental override。
     */
    var interactive: Boolean = true
        set(value) {
            field = value
            alpha = if (value) 1f else 0.45f
            invalidate()
        }

    // ---------------- 动效 ----------------

    /** 星尘推进相位，高能态下持续增长 */
    private var phase = 0f
    private val frameIntervalMs = 33L

    private val ticker = object : Runnable {
        override fun run() {
            phase += 0.016f
            invalidate()
            if (isEnergy()) postDelayed(this, frameIntervalMs) else phase = 0f
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    // ---------------- 位置换算 ----------------

    private fun progressOf(i: Int): Float {
        val n = levels.size
        if (n <= 1) return if (n == 1) 1f else 0f
        return i.coerceIn(0, n - 1).toFloat() / (n - 1)
    }

    /**
     * 旋钮中心 x。
     *
     * 两端各留半个旋钮半径 —— 否则 off 档时旋钮会有一半探出轨道左端，
     * 看起来像画歪了（DSH 那边也是这么处理的）。
     */
    private fun knobX(progress: Float): Float {
        val half = knobSize / 2f
        return half + (width - knobSize) * progress
    }

    private fun indexFromX(x: Float): Int {
        val n = levels.size
        if (n <= 1) return 0
        val half = knobSize / 2f
        val usable = (width - knobSize).coerceAtLeast(1f)
        val p = ((x - half) / usable).coerceIn(0f, 1f)
        return (p * (n - 1)).roundToInt().coerceIn(0, n - 1)
    }

    /** 是否处于「高能态」：位置过了 2/3 能量阈值 */
    private fun isEnergy(): Boolean = progressOf(index) >= ENERGY_END

    // ---------------- 测量 ----------------

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // ⚠️ 高度必须是**固定值**，不能交给 resolveSize 去「适配父容器给的 spec」。
        //
        // 实测坑：放在 LinearLayout 里时父容器给的是 AT_MOST(24px)，
        // resolveSize 会把我们量成 24px —— 而旋钮本身就有 28dp。
        // 结果 height/2f 算出来的轨道 top/bottom 直接反了（top > bottom），
        // drawRoundRect 画出来是空矩形：轨道、填充、旋钮全都不可见，
        // 只剩几个 3dp 的刻度点还看得见。
        //
        // 所以这里无条件用旋钮高度 + 发光余量，忽略 spec。
        val desiredH = (knobSize + dp(12f)).toInt()
        val w = resolveSize(dp(160f).toInt(), widthMeasureSpec)
        setMeasuredDimension(w, desiredH)
    }

    // ---------------- 绘制 ----------------

    override fun onDraw(canvas: Canvas) {
        if (levels.isEmpty()) return

        val cy = height / 2f
        val half = knobSize / 2f
        val left = half
        val right = width - half
        val top = cy - trackHeight / 2f
        val bottom = cy + trackHeight / 2f
        trackRect.set(left, top, right, bottom)

        val progress = visualProgress()
        val kx = knobX(progress)
        val radius = trackHeight / 2f

        // ---- 1. 高能态的紫色外发光（画在轨道下层）----
        if (isEnergy()) {
            val bodyRect = RectF(left, top, kx, bottom)
            canvas.drawRoundRect(bodyRect, radius, radius, glowPaint)
        }

        // ---- 2. 轨道底色 ----
        // 深色下用白色低透明度；浅色下用黑色低透明度。
        // 不用系统的 colorBackground，它在不同主题下对比度会翻车。
        trackPaint.color = if (isDark()) 0x1AFFFFFF else 0x14000000
        canvas.drawRoundRect(trackRect, radius, radius, trackPaint)

        // ---- 3. 已选区间填充（横向渐变）----
        //
        // ⚠️ LinearGradient 的 positions 必须**严格递增**：
        // 最高档时 progress = 1.0，直接拼进去会得到 [0, 1.0, 1.0]，
        // 重复端点会让整个 shader 不渲染 —— 表现为「轨道整条消失，
        // 只剩几个白点」。所以这里把中段位置夹到 (0,1) 开区间内。
        if (kx > left + 0.5f) {
            val midStop = progress.coerceIn(0.001f, 0.999f)
            fillPaint.shader = LinearGradient(
                left, 0f, right, 0f,
                intArrayOf(COLOR_BLUE, fillColorFor(progress), COLOR_DEEP),
                floatArrayOf(0f, midStop, 1f),
                Shader.TileMode.CLAMP,
            )
            val fillRect = RectF(left, top, kx, bottom)
            canvas.drawRoundRect(fillRect, radius, radius, fillPaint)
            fillPaint.shader = null
        }

        // ---- 4. 刻度点 ----
        val n = levels.size
        if (n > 1) {
            for (i in 0 until n) {
                val tx = knobX(progressOf(i))
                val on = i <= index
                tickPaint.color = if (on) 0x80FFFFFF.toInt() else 0x33FFFFFF
                // 当前档位那一点被旋钮盖住，跳过（省一次绘制，视觉无差）
                if (i == index) continue
                canvas.drawCircle(tx, cy, tickSize / 2f, tickPaint)
            }
        }

        // ---- 5. 高能态星尘 ----
        if (isEnergy()) drawStars(canvas, left, right, cy)

        // ---- 6. 旋钮（阴影 + 白色实心）----
        canvas.drawCircle(kx, cy + dp(1f), knobSize / 2f, knobShadowPaint)
        canvas.drawCircle(kx, cy, knobSize / 2f, knobPaint)
    }

    /**
     * 星尘：几颗白点从右往左飘，只在已选区间内可见。
     *
     * DSH 原版是 22 颗 CSS 粒子，这里用相位偏移画 7 颗 —— 手机上
     * 22 颗在 20dp 高的轨道里会糊成一条白线，看起来像渲染错误。
     */
    private fun drawStars(canvas: Canvas, left: Float, right: Float, cy: Float) {
        val span = (width - knobSize).coerceAtLeast(1f)
        val count = 7
        for (i in 0 until count) {
            // 每颗有自己的相位偏移与竖向位置，避免同步得像列队
            val offset = (i * 0.37f + phase * (0.5f + i * 0.06f)) % 1f
            val x = left + span * (1f - offset)
            if (x > knobX(visualProgress())) continue
            val y = cy + sin(i * 1.7f + phase * 3f) * (trackHeight * 0.22f)
            val r = dp(0.7f + (i % 3) * 0.35f)
            starPaint.color = (0x66 + (i % 4) * 0x22).shl(24) or 0xFFFFFF
            canvas.drawCircle(x, y, r, starPaint)
        }
    }

    private fun isDark(): Boolean {
        val night = (resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        return night
    }

    // ---------------- 触摸 ----------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!interactive || levels.size <= 1) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val target = indexFromX(event.x)
                if (target != index) {
                    index = target
                    onLevelChange?.invoke(index)
                    syncTicker()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                // 松手时再确认一次（点击轨道也算一次选择）
                val target = indexFromX(event.x)
                if (target != index) {
                    index = target
                    onLevelChange?.invoke(index)
                    syncTicker()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    /** 切换到高能态时启动星尘，离开时停掉（不停会白烧电） */
    private fun syncTicker() {
        removeCallbacks(ticker)
        if (isEnergy()) post(ticker) else phase = 0f
    }

    companion object {
        /** 填充色起点：蓝 */
        private val COLOR_BLUE = 0xFF4D93F8.toInt()
        /** 填充色中段：紫罗兰 */
        private val COLOR_VIOLET = 0xFF9333EA.toInt()
        /** 填充色终点：深紫 */
        private val COLOR_DEEP = 0xFF4C1D95.toInt()

        /** 能量起点 1/3、终点 2/3（与 DSH 一致） */
        private const val ENERGY_START = 1f / 3f
        private const val ENERGY_END = 2f / 3f

        /**
         * 位置 → 填充色。
         *
         * 三段：≤1/3 纯蓝、1/3～2/3 蓝→紫、≥2/3 紫→深紫。
         * 这样「高档」在颜色上就是**能看出来更热**的，
         * 而不是只靠位置暗示。
         */
        private fun fillColorFor(t: Float): Int {
            val c = t.coerceIn(0f, 1f)
            return when {
                c <= ENERGY_START -> COLOR_BLUE
                c <= ENERGY_END -> mixColor(
                    COLOR_BLUE, COLOR_VIOLET,
                    (c - ENERGY_START) / (ENERGY_END - ENERGY_START),
                )
                else -> mixColor(
                    COLOR_VIOLET, COLOR_DEEP,
                    (c - ENERGY_END) / (1f - ENERGY_END),
                )
            }
        }

        private fun mixColor(a: Int, b: Int, t: Float): Int {
            val r = (Color.red(a) + (Color.red(b) - Color.red(a)) * t).roundToInt()
            val g = (Color.green(a) + (Color.green(b) - Color.green(a)) * t).roundToInt()
            val bl = (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).roundToInt()
            return Color.rgb(r, g, bl)
        }
    }
}
