package chat.api.manyi.com.core.md

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.style.ReplacementSpan

/**
 * 行内代码背景（圆角 + 内边距，自绘文字）。
 *
 * ## 为什么不再用 BackgroundColorSpan
 *
 * 原先的写法是「原样 append 文字 + BackgroundColorSpan 铺底色」，看起来最省事，
 * 但这个 span 画的矩形**严格贴着字形的排版框**：
 *
 *  · 宽度 = 这一段文字的 advance 宽度，一点内边距都没有，
 *    所以底色会紧贴前后字符 —— 中文标点（（）、，）的字形只占方格左半边，
 *    底色正好盖住它的右半边空白，看上去像「色块压到了文字上」；
 *  · 高度 = 整行的 ascent+descent，行距 1.6 倍时这块会被拉得很高，
 *    在壁纸背景上就是一条突兀的实心色带；
 *  · 四角是直角，和全局 Shape.XS 的圆角规范完全不一致。
 *
 * 用户截图里那些「白块/黑块盖住字」就是这个原因：色块本身没有圆角、
 * 没有内边距，又是纯色实心，视觉上就成了一块不要紧的补丁。
 *
 * ## 现在的做法
 *
 * 用 [ReplacementSpan] 接管这一段：
 *  · [getSize] 里自己量宽，额外加上左右内边距，让底色和文字之间留出呼吸；
 *  · [draw] 里先画一枚圆角矩形，再把文字按同一基线画上去；
 *  · 文字颜色用 [fg] 直接画，不再依赖 ForegroundColorSpan ——
 *    少一层 span，也避免了「底色铺了、字色没跟上」导致的白底白字。
 *
 * 这段文字本身仍然留在 Spannable 里，所以长按复制、选中都不受影响。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class InlineCodeSpan(
    private val code: CharSequence,
    private val bg: Int,
    private val fg: Int,
    /** 圆角半径（px） */
    private val radius: Float,
    /** 左右内边距（px） */
    private val padH: Float,
    /** 上下内边距（px） */
    private val padV: Float,
) : ReplacementSpan() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun getSize(
        p: Paint,
        text: CharSequence?,
        start: Int,
        end: Int,
        fm: Paint.FontMetricsInt?,
    ): Int {
        // 用宿主 paint 的字号与字体去量，缩放（uiScale）与自定义字体都能对上
        paint.typeface = p.typeface
        paint.textSize = p.textSize
        val tw = paint.measureText(code, 0, code.length)

        // ReplacementSpan 不参与常规排版，上下留白要自己让出来，
        // 否则色块会压到上一行/下一行的字形
        fm?.let {
            val m = p.fontMetricsInt
            it.ascent = m.ascent - padV.toInt() - 1
            it.top = it.ascent
            it.descent = m.descent + padV.toInt() + 1
            it.bottom = it.descent
        }
        return kotlin.math.ceil((tw + padH * 2f).toDouble()).toInt()
            .coerceAtLeast(padH.toInt() * 2 + 1)
    }

    override fun draw(
        canvas: Canvas,
        text: CharSequence?,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int,
        bottom: Int,
        p: Paint,
    ) {
        paint.typeface = p.typeface
        paint.textSize = p.textSize
        val w = paint.measureText(code, 0, code.length) + padH * 2f
        val fm = p.fontMetrics

        // 只贴着一个字高画背景：不跟 lineSpacing 一起变高，
        // 这样 1.6 倍行距下底色仍是一条细细的圆角条
        val rTop = y + fm.ascent - padV
        val rBottom = y + fm.descent + padV
        rect.set(x, rTop, x + w, rBottom)

        paint.color = bg
        paint.style = Paint.Style.FILL
        canvas.drawRoundRect(rect, radius, radius, paint)

        paint.color = fg
        paint.style = Paint.Style.FILL
        canvas.drawText(code, 0, code.length, x + padH, y.toFloat(), paint)
    }
}
