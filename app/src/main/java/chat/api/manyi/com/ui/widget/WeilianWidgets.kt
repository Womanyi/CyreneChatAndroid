package chat.api.manyi.com.ui.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import chat.api.manyi.com.ui.design.WeilianTokens
import kotlin.math.PI
import kotlin.math.sin

/**
 * Weilian settings icon.
 * Ring + center dot + three fading ripple arcs. Pure canvas drawing.
 */
class WeilianSettingsIcon(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    private var _tint: Int = WeilianTokens.Light.primary

    var tintColor: Int
        get() = _tint
        set(v) {
            _tint = v
            strokePaint.color = v
            dotPaint.color = v
            invalidate()
        }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = _tint
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = _tint
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val oval = RectF()
    private var phase = 0f
    private var animator: ValueAnimator? = null

    fun startBreathing() {
        if (animator?.isRunning == true) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = WeilianTokens.Motion.BREATH_MS.toLong() * 3
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun stopBreathing() {
        animator?.cancel()
        animator = null
        phase = 0f
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animator?.cancel()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) / 2f * 0.82f

        strokePaint.strokeWidth = r * 0.13f
        strokePaint.alpha = 255
        canvas.drawCircle(cx, cy, r, strokePaint)

        canvas.drawCircle(cx, cy, r * 0.30f, dotPaint)

        val levels = floatArrayOf(0.52f, 0.72f, 0.92f)
        val alphas = intArrayOf(190, 120, 60)
        for (i in levels.indices) {
            arcPaint.color = _tint
            arcPaint.alpha = alphas[i]
            arcPaint.strokeWidth = r * (0.075f - i * 0.015f)

            val ang = ((phase + i * 0.25f) * 2f * PI).toDouble()
            val off = if (phase > 0f) sin(ang).toFloat() * 0.03f else 0f
            val rad = r * (levels[i] + off)

            oval.set(cx - rad, cy - rad, cx + rad, cy + rad)
            canvas.drawArc(oval, -45f, 90f, false, arcPaint)
        }
    }
}

/**
 * Ripple background for home / empty states.
 */
class WeilianRippleBackground(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    private var _base: Int = WeilianTokens.Light.primary

    var baseColor: Int
        get() = _base
        set(v) {
            _base = v
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val oval = RectF()
    private var phase = 0f

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 4000
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isStarted) animator.start()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animator.cancel()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val maxR = minOf(width, height) * 0.46f

        for (i in 0 until 3) {
            val p = (phase + i / 3f) % 1f
            val r = maxR * (0.35f + 0.65f * p)
            paint.color = _base
            paint.alpha = ((1f - p) * 48f).toInt().coerceAtLeast(0)
            paint.strokeWidth = 2f
            oval.set(cx - r, cy - r, cx + r, cy + r)
            canvas.drawCircle(cx, cy, r, paint)
        }
    }
}

/**
 * Breathing dot for generating state.
 */
class WeilianBreathingDot(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    private var _dot: Int = WeilianTokens.Light.primary

    var dotColor: Int
        get() = _dot
        set(v) {
            _dot = v
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var scale = 1f

    private val animator = ValueAnimator.ofFloat(0.96f, 1.04f).apply {
        duration = WeilianTokens.Motion.BREATH_MS.toLong()
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener {
            scale = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isStarted) animator.start()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animator.cancel()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) / 2f * 0.42f * scale

        paint.color = _dot
        paint.alpha = 70
        canvas.drawCircle(cx, cy, r * 1.8f, paint)

        paint.alpha = 255
        canvas.drawCircle(cx, cy, r, paint)
    }
}

/**
 * Three-dot thinking indicator.
 */
class WeilianThinkingDots(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    private var _dot: Int = WeilianTokens.Light.primary

    var dotColor: Int
        get() = _dot
        set(v) {
            _dot = v
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var phase = 0f

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1200
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isStarted) animator.start()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animator.cancel()
    }

    override fun onDraw(canvas: Canvas) {
        val n = 3
        val gap = width / (n + 1f)
        val cy = height / 2f
        val r = minOf(width / (n + 1f), height.toFloat()) * 0.22f

        for (i in 0 until n) {
            val p = (phase + i * 0.22f) % 1f
            val lift: Float = sin((p * PI).toDouble()).toFloat()
            val a = 0.35f + 0.65f * lift
            paint.color = _dot
            paint.alpha = (a * 255f).toInt()
            canvas.drawCircle(gap * (i + 1), cy - lift * r * 0.9f, r, paint)
        }
    }
}
