package chat.api.manyi.com.ui.widget

import android.content.Context
import android.widget.ScrollView

/**
 * 有最大高度限制的 ScrollView。
 *
 * ## 为什么需要它
 *
 * 思考过程是一段会持续变长的文字。如果直接放进普通 TextView：
 *
 *  · 长思考时整块高度会一直涨，最后把正文和输入框全部顶出屏幕，
 *    用户既看不见回答，也点不到发送键；
 *  · 每帧都要测量一个越来越高的 View，行数越多排版越慢，
 *    几十 KB 的思考内容会实打实地掉帧；
 *  · 内容变高会顶动 ScrollView 的滚动位置，
 *    表现为「思考内容在跳」。
 *
 * 给一个高度上限后，这三个问题一起消失：高度到此为止、
 * 排版只算可视区内的行、滚动位置也稳定了。
 *
 * ## 为什么不用 addOnLayoutChangeListener 改 layoutParams
 *
 * 试过那种写法，但监听器里改 layoutParams 会再触发一次布局，
 * 高度在 WRAP_CONTENT 与上限之间来回摆，日志里能看到连续的
 * onLayout，属于典型的布局抖动。
 *
 * 正确的位置是 [onMeasure]：量完之后直接把结果夹到上限，
 * 一次成型，不会反过来触发新的布局。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class MaxHeightScrollView(
    context: Context,
    private val maxHeightPx: Int,
) : ScrollView(context) {

    init {
        isFillViewport = false
        isVerticalScrollBarEnabled = true
        // 内容超出时不拦截外层滚动？这里要拦：思考块内部先滚完再交给外层
        isNestedScrollingEnabled = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // 先按「内容想要多高」量一遍，再夹到上限
        val capped = MeasureSpec.makeMeasureSpec(
            maxHeightPx,
            MeasureSpec.AT_MOST
        )
        super.onMeasure(widthMeasureSpec, capped)
    }
}
