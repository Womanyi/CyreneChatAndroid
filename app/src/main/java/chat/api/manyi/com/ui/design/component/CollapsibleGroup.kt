package chat.api.manyi.com.ui.design.component

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import chat.api.manyi.com.R
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.dp

/**
 * 可折叠的服务商分组
 *
 * ## 为什么要折叠
 *
 * 接入的第三方渠道越来越多之后，模型选择器从「十几行」变成了「上百行」：
 * Cline 一家上游就有 447 个条目，TRAE 有 42 个。全部平铺的后果是
 * **别的服务商被挤到屏幕外**，用户想切回自己的 DeepSeek 要滑很久。
 *
 * 折叠后每个服务商只占一行 —— 左边名字、右边「当前模型 / 模型数」，
 * 点一下才展开。这样「找服务商」和「找模型」变成了两步，各自都很短。
 *
 * ## 版式
 *
 * ```
 * ┌──────────────────────────────────────────┐
 * │ DeepSeek              DeepSeek V4 Pro  › │  ← 收起
 * └──────────────────────────────────────────┘
 * ┌──────────────────────────────────────────┐
 * │ Loomy (讯飞)              7 个模型    ⌄ │  ← 展开
 * │   ○ 自动                                  │
 * │   ● DeepSeek V4.1 Flash 1017             │
 * │   ○ GLM 5.3 Flash                        │
 * └──────────────────────────────────────────┘
 * ```
 *
 * ## 交互约定
 *
 *  · 点标题行展开/收起，箭头同步转 90°
 *  · **搜索时强制展开**所有命中的分组 —— 否则用户搜完还得一个个点开，
 *    等于把折叠的收益又还回去了
 *  · 选中某个模型后**自动收起该组**，让下一轮选择回到「找服务商」这一步
 *
 * @author ManYi（LuLu） · womanyi2023@example.com
 */
class CollapsibleGroup(
    private val context: Context,
    private val colors: WeilianTokens.Colors,
) {

    /**
     * 构建一个分组。
     *
     * @param title       服务商名
     * @param subtitle    右侧的摘要（当前模型名 / 「N 个模型」）
     * @param highlight   是否高亮（当前正在使用的服务商）
     * @param initiallyOpen 初始是否展开
     * @param forceOpen   强制展开（搜索命中时用），会覆盖折叠状态
     * @param onToggle    展开/收起时的回调（用于持久化状态，可为空）
     * @param content     模型行的构建器，返回一组 View
     */
    fun build(
        title: String,
        subtitle: String,
        highlight: Boolean,
        initiallyOpen: Boolean,
        forceOpen: Boolean = false,
        onToggle: ((Boolean) -> Unit)? = null,
        content: () -> List<View>,
    ): View {
        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        // ---- 标题行 ----
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                context.dp(12), context.dp(13),
                context.dp(12), context.dp(13)
            )
            background = if (highlight) {
                weilianBg(colors.primaryContainer, context.dp(12).toFloat())
            } else {
                rippleBg(
                    context,
                    weilianBg(0, context.dp(12).toFloat()),
                    colors.ripple
                )
            }
        }

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(context).apply {
            text = title
            textSize = WeilianTokens.Type.BODY
            setTextColor(if (highlight) colors.onPrimaryContainer else colors.onSurface)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        if (subtitle.isNotBlank()) {
            textCol.addView(TextView(context).apply {
                text = subtitle
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant.alpha(0.85f))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(context.dp(8), 0, 0, 0)
            })
        }
        header.addView(textCol)

        // ---- 折叠箭头 ----
        //
        // 用 ic_chevron_right 旋转 90° 表示展开，而不是换图标 ——
        // 换图标要准备两张 drawable，旋转只要一个动画，还能顺带做出过渡感。
        val arrow = ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right)
            setColorFilter(colors.onSurfaceVariant)
            layoutParams = LinearLayout.LayoutParams(context.dp(18), context.dp(18))
            rotation = if (initiallyOpen) 90f else 0f
        }
        header.addView(arrow)

        wrap.addView(header)

        // ---- 内容区 ----
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(4), 0, 0, context.dp(2))
        }
        wrap.addView(body)

        var built = false
        var open = initiallyOpen || forceOpen

        /**
         * 应用展开/收起状态。
         *
         * 高度动画：直接切 `visibility` 会让列表「啪」地跳一下，
         * 尤其在长列表里会丢失视觉位置。改成先把高度从 0 量到
         * 真实值再补间，观感平滑很多。
         *
         * 实现上**不计算具体像素**：先临时设为可见并 measure 取
         * `measuredHeight`，再以它为终点跑 ValueAnimator。
         * 这样内容高度随字体缩放变化时也不用改代码。
         */
        fun applyState(animate: Boolean) {
            if (open && !built) {
                content().forEach { body.addView(it) }
                built = true
            }

            if (!animate) {
                body.visibility = if (open) View.VISIBLE else View.GONE
                body.layoutParams = body.layoutParams?.also { it.height = ViewGroup.LayoutParams.WRAP_CONTENT }
                arrow.rotation = if (open) 90f else 0f
                return
            }

            // 起点：当前实际高度（首次展开时为 0）
            val start = if (body.visibility == View.VISIBLE) body.height.coerceAtLeast(0) else 0

            // 终点：让内容自由测量一次拿到自然高度
            body.layoutParams = body.layoutParams?.also {
                it.height = ViewGroup.LayoutParams.WRAP_CONTENT
            }
            body.visibility = View.VISIBLE
            body.measure(
                View.MeasureSpec.makeMeasureSpec(wrap.width, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            val end = body.measuredHeight

            val anim = android.animation.ValueAnimator.ofInt(start, if (open) end else 0).apply {
                duration = 200L
                interpolator = DecelerateInterpolator()
                addUpdateListener { va ->
                    val h = va.animatedValue as Int
                    body.layoutParams = body.layoutParams?.also { it.height = h }
                    body.requestLayout()
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        body.layoutParams = body.layoutParams?.also {
                            it.height = ViewGroup.LayoutParams.WRAP_CONTENT
                        }
                        body.visibility = if (open) View.VISIBLE else View.GONE
                        body.requestLayout()
                    }
                })
            }
            anim.start()

            arrow.animate()
                .rotation(if (open) 90f else 0f)
                .setDuration(200)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }

        applyState(animate = false)

        header.setOnClickListener {
            // 搜索态下强制展开的内容不允许收起 ——
            // 否则用户搜到的东西点一下标题就消失了，像是搜索坏了
            if (forceOpen) return@setOnClickListener
            open = !open
            applyState(animate = true)
            onToggle?.invoke(open)
        }

        return wrap
    }
}
