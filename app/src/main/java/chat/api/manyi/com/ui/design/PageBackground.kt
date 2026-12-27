package chat.api.manyi.com.ui.design

import android.app.Activity
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.widget.LinearLayout
import chat.api.manyi.com.core.store.BackgroundStore

/**
 * 全局页面背景应用器
 *
 * 优先级（从高到低）：
 *  ① 用户显式选择的纯色预设
 *  ② 内置昔涟壁纸
 *  ③ 用户导入的本地图片
 *  ④ 主题背景色
 *
 * 注意顺序：纯色必须排在壁纸前面。
 * 壁纸有默认值，如果壁纸优先，用户点配色会毫无反应
 * （这正是之前「内置配色无法切换」的原因）。
 *
 * 支持主界面与聊天页使用不同背景（[Slot]），
 * 两者各自读取属于自己的壁纸、配色、图片与模糊参数。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object PageBackground {

    /** 背景用途：主界面 / 聊天页 */
    enum class Slot { HOME, CHAT }

    /**
     * 把背景应用到指定容器。
     *
     * @return true 表示套用了壁纸或图片（已加蒙层），false 表示走了纯色/主题色
     */
    /**
     * 把背景应用到指定容器。
     *
     * 严格按 [BackgroundStore.sourceFor] 记录的那一种来源执行，不再层层 fallback。
     *
     * 为什么改掉旧的多级 fallback：
     * 旧逻辑是「纯色 > 壁纸 > 图片 > 主题」，四种配置可以同时存在。
     * 用户选了一种，另一种仍留在存储里继续遮蔽它 ——
     * 于是「切了没反应」。最典型的是：先选壁纸、再导入自定义图片，
     * 图片永远不显示（壁纸优先级更高），看起来就是「自定义壁纸用不了」。
     *
     * 现在来源是显式且互斥的，选什么就是什么。
     *
     * @return true 表示套用了壁纸或图片（已加蒙层），false 表示走了纯色/主题色
     */
    fun apply(
        activity: Activity,
        target: LinearLayout,
        slot: Slot = Slot.CHAT,
    ): Boolean {
        val store = BackgroundStore(activity)
        val colors = WeilianTheme.colors(activity)
        val dark = WeilianTheme.isDark(activity)

        return when (store.sourceFor(slot)) {

            // ① 跟随主题：直接用主题背景色
            BackgroundStore.Source.THEME -> {
                target.setBackgroundColor(colors.background)
                false
            }

            // ② 内置纯色渐变
            BackgroundStore.Source.COLOR -> {
                val presetId = store.colorPresetIdFor(slot)
                val preset = BackgroundStore.PRESETS.firstOrNull { it.id == presetId }
                if (preset == null) {
                    target.setBackgroundColor(colors.background)
                    return false
                }
                val (s, e) = if (dark) {
                    BackgroundStore.DARK_PRESETS[presetId] ?: (preset.start to preset.end)
                } else {
                    preset.start to preset.end
                }
                target.background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(s, e)
                )
                false
            }

            // ③ 内置壁纸
            BackgroundStore.Source.BUILTIN -> {
                val wallId = store.wallpaperIdFor(slot)
                val bmp = runCatching { store.loadBuiltinBitmap(activity, wallId) }
                    .getOrNull()
                if (bmp == null) {
                    // 资源缺失时安全回落到主题色，绝不黑屏
                    target.setBackgroundColor(colors.background)
                    return false
                }
                val cfg = store.getFor(slot)
                val shown = store.blur(bmp, cfg.blur)
                target.background = LayerDrawable(
                    arrayOf<Drawable>(CoverDrawable(shown, cfg), veil(dark, cfg.dim))
                )
                true
            }

            // ④ 用户导入的本地图片
            BackgroundStore.Source.CUSTOM -> {
                val cfg = store.getFor(slot)
                val f = cfg.uri.takeIf { it.isNotBlank() }?.let { java.io.File(it) }
                val bmp = f?.takeIf { it.exists() }?.let {
                    runCatching {
                        android.graphics.BitmapFactory.decodeFile(it.absolutePath)
                    }.getOrNull()
                }
                if (bmp == null) {
                    // 图片被删/损坏：回落主题色，并给出可恢复的状态
                    target.setBackgroundColor(colors.background)
                    return false
                }
                val shown = store.blur(bmp, cfg.blur)
                target.background = LayerDrawable(
                    arrayOf<Drawable>(CoverDrawable(shown, cfg), veil(dark, cfg.dim))
                )
                true
            }
        }
    }

    /**
     * 等距铺满（center-crop）的位图背景。
     *
     * BitmapDrawable 默认会把图拉伸到容器尺寸，竖图放进横屏就严重变形；
     * 这里按短边等比放大再居中裁切，保证人像比例正确。
     * 同时支持用户设置的缩放倍数与上下左右偏移。
     */
    private class CoverDrawable(
        private val bmp: android.graphics.Bitmap,
        private val cfg: chat.api.manyi.com.core.model.ChatBackground,
    ) : Drawable() {
        private val paint = android.graphics.Paint().apply {
            isFilterBitmap = true
            isAntiAlias = true
            isDither = true
        }

        override fun draw(canvas: android.graphics.Canvas) {
            val vw = bounds.width().toFloat()
            val vh = bounds.height().toFloat()
            if (vw <= 0 || vh <= 0 || bmp.width <= 0 || bmp.height <= 0) return

            val baseScale = maxOf(vw / bmp.width, vh / bmp.height)
            val scale = baseScale * cfg.scale.coerceIn(0.5f, 2f)
            val dw = bmp.width * scale
            val dh = bmp.height * scale

            // 水平居中 + 偏移；垂直方向优先对齐顶部（竖构图人像的脸在上面）
            val extraX = (dw - vw) * (cfg.offsetX / 200f)
            val extraY = (dh - vh) * (cfg.offsetY / 200f)
            val left = bounds.left + (vw - dw) / 2f + extraX
            val top = bounds.top + extraY

            canvas.save()
            canvas.clipRect(bounds)
            canvas.drawBitmap(bmp, null, android.graphics.RectF(left, top, left + dw, top + dh), paint)
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }

    /** 压暗蒙层：让前景文字在任何壁纸上都能看清 */
    /**
     * 压暗 / 提亮蒙层。
     *
     * 壁纸本身是彩色插画，正文直接压上去几乎读不清（实测就是这样）。
     * 所以给一个足够强的基线：
     *  · 深色模式：黑蒙层从 0.45 起步，用户调浓度可继续加深
     *  · 浅色模式：白蒙层从 0.35 起步
     * 浓度滑块 0 时也能保证基本可读，往上调则进一步淡化壁纸。
     */
    private fun veil(dark: Boolean, dim: Int): Drawable {
        val ratio = (dim.coerceIn(0, 100) / 100f) * 0.45f
        val base = if (dark) 0.45f else 0.35f
        val alpha = ((base + ratio).coerceIn(0f, 0.95f) * 255).toInt()
        val color = if (dark) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            this.alpha = alpha
        }
    }
}
