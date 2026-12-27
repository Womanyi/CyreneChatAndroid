package chat.api.manyi.com.core.md

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan

/**
 * LaTeX 渲染入口（兼容层）
 *
 * 5.2 起真正的渲染交给：
 *  · [LatexParser]   把源码解析成语法树（纯 Kotlin，与 Android 无关）
 *  · [LatexRenderer] 用 ReplacementSpan 在 Canvas 上绘制
 *
 * 本文件保留旧的 [render] 签名，避免已有调用点全部要改；
 * 内部转发到新引擎，并按「块级 / 行内」给出合适的绘制参数。
 *
 * 相比旧实现的关键改进：
 *  · \frac 画成真正的上下两行 + 横线，不再是 "a/b"
 *  · \sqrt[n]{x} 画成真正的根号，不再是 "√(x)根指数n" 这种乱码
 *  · 上下标自己算基线，不再用 SuperscriptSpan（中文行高下会飘）
 *  · 支持矩阵、\left( \right)、\overline、向量箭头
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object Latex {

    /** 行内公式的默认字号（sp），调用方可覆盖 */
    private const val DEFAULT_SIZE_SP = 15f

    /**
     * 兼容入口：不带颜色与字号的调用。
     *
     * 会用一个中性色渲染；优先使用下面带参数的版本，才能跟随主题。
     */
    fun render(latex: String): CharSequence {
        return render(
            latex = latex,
            color = android.graphics.Color.DKGRAY,
            textSizeSp = DEFAULT_SIZE_SP,
            display = false,
        )
    }

    /**
     * 推荐入口：跟随主题色与字号。
     *
     * @param latex 公式源码（可含 $ / $$ 包裹，内部会剥掉）
     * @param color 文字颜色
     * @param textSizeSp 基准字号（sp）
     * @param display true 表示块级公式（独立成行，上下限给更多空间）
     */
    fun render(
        latex: String,
        color: Int,
        textSizeSp: Float,
        display: Boolean,
    ): CharSequence {
        val trimmed = latex.trim()
        if (trimmed.isEmpty()) return ""
        // 这里给的只是「兜底字号」：真正绘制时 MathSpan 会改用宿主 TextView
        // 的 paint.textSize，所以任何密度/缩放设置下都与正文等大。
        // 仍按密度粗算一个值，是为了 TextUnit 尚未生效的极端场景下不至于为 0。
        val density = android.content.res.Resources.getSystem().displayMetrics.scaledDensity
            .takeIf { it.isFinite() && it > 0f } ?: 1f
        val sp = textSizeSp.takeIf { it.isFinite() && it > 0f } ?: DEFAULT_SIZE_SP
        val px = (sp * density).takeIf { it.isFinite() && it > 0f } ?: (14f * density)
        return runCatching {
            LatexRenderer.render(trimmed, color, px, display)
        }.getOrElse {
            // 极端情况下解析失败，退回显示源码而不是空白
            SpannableStringBuilder(trimmed).apply {
                setSpan(
                    ForegroundColorSpan(color), 0, length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }
    }

    /**
     * 纯文本降级：给语音朗读用。
     *
     * 把公式读成「三分之二」「根号 五」这种人话，
     * 比直接念 "\\frac{2}{3}" 强得多。
     */
    fun toText(latex: String): String = LatexRenderer.toPlainText(latex)
}
