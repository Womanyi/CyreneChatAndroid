package chat.api.manyi.com.ui.widget

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.dp

/**
 * 聊天页底部状态栏
 *
 * 版式（从左到右）：
 *   `35.2 tok/s   ¥0.0074   3.9K tok   缓存 17%` ……… `○ 0%`
 *
 * 等宽字体保证数字跳动时不抖。
 * 点击右侧圆环区域弹出上下文详情。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class ChatStatusBar(
    private val context: Context,
    private val colors: WeilianTokens.Colors,
) {

    val view: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(20), context.dp(5), context.dp(14), context.dp(5))
    }

    private val speedText = item()
    private val costText = item()
    private val tokenText = item()
    private val cacheText = item()

    private val spacer = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
    }

    /** 上下文占用圆环 */
    val ring = ContextRingView(context).apply {
        layoutParams = LinearLayout.LayoutParams(context.dp(20), context.dp(20))
        trackColor = colors.surfaceVariant
        fillColor = colors.onSurfaceVariant
    }

    /** 百分比文字 */
    private val percentText = TextView(context).apply {
        textSize = 11f
        setTextColor(colors.onSurfaceVariant)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(5), context.dp(4), 0, context.dp(4))
    }

    /** 上下文详情弹窗回调（由外部提供数据） */
    var onShowDetail: (() -> Unit)? = null

    init {
        view.addView(speedText)
        view.addView(costText)
        view.addView(tokenText)
        view.addView(cacheText)
        view.addView(spacer)
        view.addView(ring)
        view.addView(percentText)

        val clickTarget = View.OnClickListener { onShowDetail?.invoke() }
        ring.setOnClickListener(clickTarget)
        percentText.setOnClickListener(clickTarget)
    }

    private fun item(): TextView = TextView(context).apply {
        textSize = 11f
        setTextColor(colors.onSurfaceVariant)
        // 等宽字体：数字变化时列宽稳定，不会左右抖
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        maxLines = 1
        gravity = Gravity.CENTER_VERTICAL
    }

    fun setVisible(v: Boolean) {
        view.visibility = if (v) View.VISIBLE else View.GONE
    }

    /**
     * 更新状态栏。
     *
     * 各项为 0 或空时对应文字隐藏，避免出现 "0 tok/s" 这类噪声。
     *
     * @param tokensPerSec 生成速度，0 表示空闲
     * @param cost 本次费用
     * @param totalTokens 累计 token
     * @param cacheRate 缓存命中率 0~1
     * @param contextPercent 上下文占用 0~1
     * @param showCost 是否显示费用
     * @param showUsage 是否显示用量
     * @param currency 货币单位
     */
    fun update(
        tokensPerSec: Double = 0.0,
        cost: Double = 0.0,
        totalTokens: Int = 0,
        cacheRate: Double = 0.0,
        contextPercent: Double = 0.0,
        showCost: Boolean = true,
        showUsage: Boolean = true,
        currency: String = "CNY",
    ) {
        speedText.text = if (tokensPerSec > 0) "%.1f tok/s".format(tokensPerSec) else ""
        speedText.visibility = if (tokensPerSec > 0) View.VISIBLE else View.GONE

        costText.text = if (showCost && cost > 0) {
            if (currency == "USD") "$%.4f".format(cost) else "¥%.4f".format(cost)
        } else ""
        costText.visibility = if (costText.text.isNotEmpty()) View.VISIBLE else View.GONE

        tokenText.text = if (showUsage && totalTokens > 0) fmtTokens(totalTokens) else ""
        tokenText.visibility = if (tokenText.text.isNotEmpty()) View.VISIBLE else View.GONE

        cacheText.text = if (showUsage && cacheRate > 0) {
            "缓存 %.0f%%".format(cacheRate * 100)
        } else ""
        cacheText.visibility = if (cacheText.text.isNotEmpty()) View.VISIBLE else View.GONE

        // 可见项之间补 10dp 间距
        listOf(speedText, costText, tokenText, cacheText).forEach {
            val lp = it.layoutParams as LinearLayout.LayoutParams
            lp.marginEnd = context.dp(10)
            it.layoutParams = lp
        }

        val pct = contextPercent.coerceIn(0.0, 1.0)
        ring.progress = pct.toFloat()
        percentText.text = "%.0f%%".format(pct * 100)
        percentText.setTextColor(
            when {
                pct >= 0.9 -> colors.error
                pct >= 0.75 -> colors.warning
                else -> colors.onSurfaceVariant
            }
        )
    }

    private fun fmtTokens(n: Int): String = when {
        n >= 1_000_000 -> "%.1fM tok".format(n / 1_000_000.0)
        n >= 1000 -> "%.1fK tok".format(n / 1000.0)
        else -> "$n tok"
    }
}
