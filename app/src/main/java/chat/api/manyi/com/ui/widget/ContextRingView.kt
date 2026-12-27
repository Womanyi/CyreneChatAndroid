package chat.api.manyi.com.ui.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import chat.api.manyi.com.ui.design.WeilianTokens

/**
 * 上下文占用圆环
 * 显示当前对话占用上下文窗口的百分比
 */
class ContextRingView(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    private var _progress: Float = 0f
    private var _trackColor: Int = WeilianTokens.Light.surfaceVariant
    private var _fillColor: Int = WeilianTokens.Light.primary
    private var _warnColor: Int = WeilianTokens.Light.warning
    private var _errorColor: Int = WeilianTokens.Light.error

    var progress: Float
        get() = _progress
        set(v) {
            animateTo(v.coerceIn(0f, 1f))
        }

    var trackColor: Int
        get() = _trackColor
        set(v) { _trackColor = v; invalidate() }

    var fillColor: Int
        get() = _fillColor
        set(v) { _fillColor = v; invalidate() }

    /** 当前正在跑的动画。同一时刻只允许一个，否则多套 500ms 动画会叠在一起 */
    private var anim: ValueAnimator? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val oval = RectF()

    private fun animateTo(target: Float) {
        // 目标与当前几乎一致：不动画，省掉一次 invalidate。
        // 流式期间状态栏会频繁刷新，这个早退能挡掉大量「数字几乎没变」的帧。
        if (kotlin.math.abs(target - _progress) < 0.002f) return

        // 【13.5 性能】同一时刻只保留一个动画。
        // 原来每次设值都起一个新的 500ms ValueAnimator，状态栏每几帧刷一次，
        // 于是同时有好几套动画在跑、互相覆盖 _progress，圆环看起来在抖，
        // 主线程也白白多了一堆 invalidate。
        anim?.cancel()
        anim = ValueAnimator.ofFloat(_progress, target).apply {
            duration = 500
            addUpdateListener {
                _progress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (anim === animation) anim = null
                }
            })
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val size = minOf(width, height).toFloat()
        val stroke = size * 0.10f
        val pad = stroke / 2f + size * 0.02f
        val cx = width / 2f
        val cy = height / 2f
        val r = size / 2f - pad

        oval.set(cx - r, cy - r, cx + r, cy + r)

        // 轨道
        trackPaint.strokeWidth = stroke
        trackPaint.color = _trackColor
        canvas.drawArc(oval, -90f, 360f, false, trackPaint)

        // 进度
        if (_progress > 0f) {
            fillPaint.strokeWidth = stroke
            fillPaint.color = when {
                _progress >= 0.9f -> _errorColor
                _progress >= 0.75f -> _warnColor
                else -> _fillColor
            }
            canvas.drawArc(oval, -90f, 360f * _progress, false, fillPaint)
        }
    }
}
