package chat.api.manyi.com.ui.design.component

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView

/**
 * 可拖动的纵向滚动条
 *
 * ## 为什么需要它
 *
 * 系统 `ScrollView` 默认的滚动条只是**指示器** —— 能看见位置，但抓不住。
 * 内容一长（几百条消息、几十个模型），用户只能一屏屏刷，想跳到中间某处非常难。
 *
 * DSH 那种桌面级体验里滚动条是可以抓的：按住拖，直接到任意位置。
 *
 * ## 做法
 *
 * 不动 ScrollView 内部绘制，而是在它右侧叠一个细长自绘条 `BarView`：
 * 拖动时按比例换算成 `scrollY`；按在轨道空白处也算「跳过去」，粗手指也能用。
 *
 * 关键细节：**只有按下点落在轨道内才接管触摸**。
 * 否则用户想滑动内容、手指恰好压在轨道上会被误抓，表现为「滑不动了」。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class DragScrollbar(
    private val scroll: ScrollView,
    trackWidthPx: Int,
) {

    /** 叠在滚动区域右侧的轨道 */
    val view: BarView = BarView(scroll.context, scroll).apply {
        layoutParams = ViewGroup.LayoutParams(trackWidthPx, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    /**
     * 注意：**这里不注册 ScrollView 的滚动监听器**。
     *
     * ScrollView 只有一个 `mOnScrollChangeListener` 槽位，
     * 谁最后 set 谁生效。宿主（聊天页）必须自己用那个槽位做
     * 「是否跟随到底」的判断，所以由宿主在它的监听器里调用 [sync]。
     *
     * 早先这里自己 set 了一次，被宿主覆盖后表现为
     * 「拖动内容时滚动条不动」—— 排查了很久才发现是槽位被抢。
     */
    init {
        // 初始同步一次：控件刚挂上去时 thumb 需要按当前内容算出来
        view.post { view.sync() }
    }

    /** 内容变高/变矮（流式追加、列表重建）后调用 */
    fun sync() = view.sync()

    /**
     * 轨道本体。
     *
     * 写成具名类而不是匿名对象，是为了让 [sync] 是真正的方法调用，
     * 而不是靠反射去拿 —— 反射在混淆/内联之后非常脆。
     */
    class BarView(
        context: Context,
        private val scroll: ScrollView,
    ) : View(context) {

        private val density = context.resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        private var thumbTop = 0f
        private var thumbH = 0f
        private var dragging = false
        private var dragOffset = 0f

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            sync()
        }

        /** 根据 scroll 现状重算 thumb */
        fun sync() {
            val child = scroll.getChildAt(0)
            if (child == null || child.height <= 0 || height <= 0) {
                thumbH = 0f
                invalidate()
                return
            }
            val viewH = scroll.height.toFloat()
            val contentH = child.height.toFloat()
            if (contentH <= viewH) {
                // 内容没超出视口：没有滚动条
                thumbH = 0f
                invalidate()
                return
            }
            val ratio = (viewH / contentH).coerceIn(0f, 1f)
            // 太短的 thumb 抓不住，给一个下限
            thumbH = (height * ratio).coerceAtLeast(density * 32f).coerceAtMost(height.toFloat())
            val maxScroll = (contentH - viewH).coerceAtLeast(1f)
            val progress = (scroll.scrollY / maxScroll).coerceIn(0f, 1f)
            thumbTop = progress * (height - thumbH)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            if (thumbH <= 0f) return
            // 轨道
            paint.color = 0x22FFFFFF
            canvas.drawRoundRect(
                width * 0.36f, 0f, width * 0.64f, height.toFloat(),
                width * 0.14f, width * 0.14f, paint,
            )
            // thumb：拖动中更实
            paint.color = if (dragging) 0xE6FF9EC4.toInt() else 0x99FF9EC4.toInt()
            canvas.drawRoundRect(
                width * 0.20f, thumbTop, width * 0.80f, thumbTop + thumbH,
                width * 0.30f, width * 0.30f, paint,
            )
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val child = scroll.getChildAt(0) ?: return false
            if (child.height <= scroll.height || thumbH <= 0f) return false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // 只接管落在轨道内的按下，其余交还给内容滑动
                    if (event.x < 0 || event.x > width) return false
                    val inThumb = event.y >= thumbTop && event.y <= thumbTop + thumbH
                    dragging = true
                    dragOffset = if (inThumb) event.y - thumbTop else thumbH / 2f
                    applyDrag(event.y)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging) return false
                    applyDrag(event.y)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!dragging) return false
                    dragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                    return true
                }
            }
            return false
        }

        /** 把手指位置换算成 scrollY */
        private fun applyDrag(y: Float) {
            val child = scroll.getChildAt(0) ?: return
            val contentH = child.height.toFloat()
            val viewH = scroll.height.toFloat()
            if (contentH <= viewH || thumbH <= 0f) return
            val travel = height - thumbH
            if (travel <= 0f) return
            val top = (y - dragOffset).coerceIn(0f, travel)
            val progress = top / travel
            scroll.scrollTo(0, (progress * (contentH - viewH)).toInt())
            thumbTop = top
            invalidate()
        }
    }
}
