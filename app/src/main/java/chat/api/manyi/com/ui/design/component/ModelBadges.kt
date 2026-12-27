package chat.api.manyi.com.ui.design.component

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import chat.api.manyi.com.core.model.ModelCap
import chat.api.manyi.com.core.model.ModelCapability
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.dp

/**
 * 模型能力徽章
 *
 * 用小胶囊把「视觉 / 语音 / 识别 / 生图 / 多模态 / 向量」标在模型行上，
 * 让用户一眼看出这是哪类模型 —— 而不是把 TTS 模型和一整排对话模型
 * 混在同一个列表里靠 id 猜。
 *
 * 颜色策略：全部走主题色系的容器色，不引入额外色板，
 * 保证任意主题色 / 深浅模式下都协调。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object ModelBadges {

    /**
     * 生成一组徽章。
     *
     * @param caps 该模型的能力集合
     * @param max  最多显示几个（0 表示不限），超出部分折成「+N」
     */
    fun build(
        context: Context,
        colors: WeilianTokens.Colors,
        caps: Set<ModelCap>,
        max: Int = 3,
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val ordered = ModelCapability.badges(caps)
        if (ordered.isEmpty()) return row

        val shown = if (max > 0) ordered.take(max) else ordered
        shown.forEach { cap ->
            row.addView(chip(context, colors, cap))
        }
        if (ordered.size > shown.size) {
            row.addView(chip(context, colors, null, "+${ordered.size - shown.size}"))
        }
        return row
    }

    /** 单个徽章；[cap] 为 null 时表示「+N」这种计数徽章 */
    private fun chip(
        context: Context,
        colors: WeilianTokens.Colors,
        cap: ModelCap?,
        overrideText: String? = null,
    ): TextView {
        // 不同能力用不同的容器色，靠明度差异区分，不新增色板
        val bg = when (cap) {
            ModelCap.MULTIMODAL, ModelCap.VISION ->
                colors.primaryContainer.let { it }
            ModelCap.TTS, ModelCap.ASR ->
                colors.surfaceContainerHigh
            ModelCap.IMAGE_GEN ->
                colors.tertiaryContainer
            else -> colors.surfaceContainer
        }
        val fg = when (cap) {
            ModelCap.MULTIMODAL, ModelCap.VISION -> colors.onPrimaryContainer
            ModelCap.IMAGE_GEN -> colors.onTertiaryContainer
            else -> colors.onSurfaceVariant
        }

        return TextView(context).apply {
            text = overrideText ?: cap?.badge.orEmpty()
            textSize = 10f
            includeFontPadding = false
            gravity = Gravity.CENTER
            setTextColor(fg)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.02f
            setPadding(context.dp(6), context.dp(2), context.dp(6), context.dp(2))
            background = weilianBg(bg, context.dp(WeilianTokens.Shape.XS.toInt()).toFloat())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = context.dp(4) }
        }
    }
}
