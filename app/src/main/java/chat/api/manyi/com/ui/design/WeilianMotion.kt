package chat.api.manyi.com.ui.design

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

/**
 * 微涟 M3 动效
 *
 * 统一的动画工具：入场、按压回弹、呼吸、展开折叠。
 * 遵循 Material 3 motion：短促、克制、有回弹但不浮夸。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object WeilianMotion {

    /** 标准时长 */
    const val FAST = 150L
    const val MEDIUM = 250L
    const val SLOW = 400L

    /** 淡入 + 轻微上移（消息入场） */
    fun enterUp(view: View, delay: Long = 0L) {
        view.alpha = 0f
        view.translationY = view.context.dp(12).toFloat()
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(delay)
            .setDuration(MEDIUM)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    /**
     * 流式块入场：淡入 + 轻微上移（13.7）。
     *
     * 比 [enterUp] 更克制：位移只有 4dp、时长 200ms。
     * 流式输出会连续出现很多块，动作太大反而显得吵。
     *
     * 只用 alpha / translationY 这两个**渲染变换**，不触发 layout ——
     * 所以不会把刚修好的流式流畅度打回去。
     */
    fun fadeInBlock(
        view: View,
        duration: Long = 200L,
        translateDp: Int = 4,
    ) {
        view.alpha = 0f
        view.translationY = view.context.dp(translateDp).toFloat()
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(duration)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    /** 从下方弹出（气泡、卡片） */
    fun popIn(view: View, delay: Long = 0L) {        view.alpha = 0f
        view.scaleX = 0.92f
        view.scaleY = 0.92f
        view.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setStartDelay(delay)
            .setDuration(MEDIUM)
            .setInterpolator(OvershootInterpolator(1.2f))
            .start()
    }

    /** 按压回弹（按钮反馈） */
    fun pressBounce(view: View, onEnd: (() -> Unit)? = null) {
        val down = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.SCALE_X, 1f, 0.90f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, 1f, 0.90f)
            )
            duration = 80
        }
        val up = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(view, View.SCALE_X, 0.90f, 1f),
                ObjectAnimator.ofFloat(view, View.SCALE_Y, 0.90f, 1f)
            )
            duration = 160
            interpolator = OvershootInterpolator(2f)
        }
        val all = AnimatorSet().apply {
            playSequentially(down, up)
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    onEnd?.invoke()
                }
            })
            start()
        }
    }

    /** 呼吸（生成中指示） */
    fun breathe(view: View): ValueAnimator {
        return ValueAnimator.ofFloat(1f, 0.55f, 1f).apply {
            duration = 1100
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { view.alpha = it.animatedValue as Float }
            start()
        }
    }

    /** 旋转（加载） */
    fun spin(view: View): ObjectAnimator {
        return ObjectAnimator.ofFloat(view, View.ROTATION, 0f, 360f).apply {
            duration = 900
            repeatCount = ObjectAnimator.INFINITE
            start()
        }
    }

    /** 展开（高度动画） */
    fun expand(view: View) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(view.width, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val target = view.measuredHeight
        view.layoutParams.height = 0
        view.visibility = View.VISIBLE
        view.animate()
            .alpha(1f)
            .setDuration(MEDIUM)
            .setUpdateListener { v ->
                val h = (target * v.animatedFraction).toInt()
                view.layoutParams.height = h
                view.requestLayout()
            }
            .start()
    }

    /** 折叠（高度动画） */
    fun collapse(view: View, onEnd: (() -> Unit)? = null) {
        val start = view.height
        view.animate()
            .alpha(0f)
            .setDuration(FAST)
            .setUpdateListener { v ->
                val h = (start * (1f - v.animatedFraction)).toInt()
                view.layoutParams.height = h
                view.requestLayout()
            }
            .withEndAction {
                view.visibility = View.GONE
                view.alpha = 1f
                onEnd?.invoke()
            }
            .start()
    }

    /** 滑入（底栏面板） */
    fun slideUp(view: View) {
        view.translationY = view.context.dp(60).toFloat()
        view.alpha = 0f
        view.visibility = View.VISIBLE
        view.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(MEDIUM)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    /** 滑出 */
    fun slideDown(view: View, onEnd: (() -> Unit)? = null) {
        view.animate()
            .translationY(view.context.dp(60).toFloat())
            .alpha(0f)
            .setDuration(FAST)
            .withEndAction {
                view.visibility = View.GONE
                onEnd?.invoke()
            }
            .start()
    }

    /** 数值滚动（token 计数） */
    fun countTo(from: Int, to: Int, onUpdate: (Int) -> Unit): ValueAnimator {
        return ValueAnimator.ofInt(from, to).apply {
            duration = 400
            addUpdateListener { onUpdate(it.animatedValue as Int) }
            start()
        }
    }
}
