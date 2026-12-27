package chat.api.manyi.com.ui.design.component

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.dp

/**
 * 微涟 M3 组件库
 * 全部代码构建，样式统一来自 WeilianTokens
 */

/** 圆角背景 */
fun weilianBg(color: Int, radiusDp: Float, strokeDp: Float = 0f, strokeColor: Int = 0): GradientDrawable =
    GradientDrawable().apply {
        cornerRadius = radiusDp
        setColor(color)
        if (strokeDp > 0) setStroke(strokeDp.toInt().coerceAtLeast(1), strokeColor)
    }

/**
 * 把 BottomSheetDialog 的「外壳」也刷成当前主题色。
 *
 * 为什么只给 panel 设底色不够：
 *
 * `BottomSheetDialog.setContentView(panel)` 并不是把 panel 直接放进窗口，
 * 而是塞进 Material 库自带的一层容器（`design_bottom_sheet` FrameLayout），
 * 这一层的底色来自 `Widget.Weilian.BottomSheet` 的 `backgroundTint`
 * —— 一个编译期写死的亮色 `@color/weilian_surface_container`。
 *
 * 于是深色模式下会看到：面板是深色，但它外面仍裹着一圈亮色，
 * 顶部圆角处尤其明显。这在截图里就是用户说的「弹窗问题」。
 *
 * 这里在 show() 之后把那层容器的背景整个换成主题色圆角，
 * 同时把窗口背景设为透明，避免任何残留的亮色边缘。
 */
fun applyBottomSheetTheme(
    dialog: android.app.Dialog,
    colors: WeilianTokens.Colors,
    cornerDp: Float,
) {
    runCatching {
        val topRadius = dialog.context.dp(cornerDp.toInt()).toFloat()

        fun themedBg(): GradientDrawable = GradientDrawable().apply {
            cornerRadii = floatArrayOf(
                topRadius, topRadius, topRadius, topRadius,
                0f, 0f, 0f, 0f
            )
            setColor(colors.surfaceContainer)
        }

        val decor = dialog.window?.decorView

        // 逐层处理：从上到下把「亮色实底」替换成主题色。
        // 注意 Material 的壳子用的是 MaterialShapeDrawable（带 tint），
        // 不是 ColorDrawable，所以不能只判断 ColorDrawable ——
        // 要先用 tint 解析出实际颜色再判断亮度。
        (decor as? ViewGroup)?.let {
            val screenH = dialog.context.resources.displayMetrics.heightPixels
            repaintBrightLayers(it, colors.surfaceContainer, screenH)
        }

        // 已知的壳子再显式刷一次，保证圆角正确。
        // 注意：不要动 id=container 那一层 —— 它是 BottomSheetDialog 的
        // 全屏容器，给它设实色会把整块屏幕盖住、遮罩失效
        // （我试过，结果面板外面变成和面板一样的实色，背景内容全被吃掉）。
        (decor as? ViewGroup)?.let { findBottomSheetShell(it)?.background = themedBg() }

        dialog.window?.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
        )
    }
}

/**
 * 递归把「明显比主题色亮」的实色背景替换成主题色。
 *
 * 覆盖两种背景：
 *  1. ColorDrawable —— 直接取 color
 *  2. 带 tint 的 drawable（MaterialShapeDrawable 等）—— 取 tint 的默认色
 *
 * 只处理不透明的层；半透明蒙层保持原样。
 *
 * 重要：跳过「铺满整屏」的层。那是 BottomSheetDialog 的全屏 container，
 * 给它上实色会把遮罩吃掉、把下面的内容整块盖住。
 */
private fun repaintBrightLayers(v: View, themeColor: Int, screenH: Int) {
    if (v is ViewGroup) {
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i)
            // 高度接近整屏 → 判定为遮罩/容器层，跳过
            val isFullHeight = c.layoutParams?.height == ViewGroup.LayoutParams.MATCH_PARENT
            val tooTall = c.height >= screenH * 0.95
            if (!isFullHeight && !tooTall) {
                c.background?.let { bg ->
                    val col = solidColorOf(bg)
                    if (col != 0 && android.graphics.Color.alpha(col) == 255 &&
                        isMuchBrighter(col, themeColor)
                    ) {
                        c.setBackgroundColor(themeColor)
                    }
                }
            }
            repaintBrightLayers(c, themeColor, screenH)
        }
    }
}

/** 尽力解析一个 drawable 的实色；拿不到返回 0 */
private fun solidColorOf(d: android.graphics.drawable.Drawable): Int {
    (d as? android.graphics.drawable.ColorDrawable)?.let { return it.color }
    // tint 型（MaterialShapeDrawable 走这里）
    runCatching {
        val tint = d.javaClass.getMethod("getTintList").invoke(d)
        (tint as? android.content.res.ColorStateList)?.defaultColor?.let { return it }
    }
    // Paint 型
    runCatching {
        val p = d.javaClass.getMethod("getPaint").invoke(d) as? android.graphics.Paint
        p?.color?.let { return it }
    }
    return 0
}

/** 递归按资源名找 View */
private fun findById(v: View, name: String): View? {
    if (v is ViewGroup) {
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i)
            val n = runCatching { c.resources.getResourceEntryName(c.id) }.getOrNull()
            if (n == name) return c
            findById(c, name)?.let { return it }
        }
    }
    return null
}

/**
 * 把「亮色但显然不对」的底色统一刷成主题色。
 *
 * 判定方式：拿当前背景色和主题底色比对，若背景明显比主题底色亮
 * 就认为它是 XML 里写死的壳子，替换掉。
 * 只处理有实色背景的 View，不动透明层。
 */
private fun clearBrightBackgrounds(v: View, themeColor: Int) {
    if (v is ViewGroup) {
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i)
            (c.background as? android.graphics.drawable.ColorDrawable)?.let { cd ->
                val col = runCatching { cd.color }.getOrDefault(0)
                val a = android.graphics.Color.alpha(col)
                if (a == 255 && isMuchBrighter(col, themeColor)) {
                    c.setBackgroundColor(themeColor)
                }
            }
            clearBrightBackgrounds(c, themeColor)
        }
    }
}

/** 判断 a 是否明显比 b 亮（感知亮度差 > 40） */
private fun isMuchBrighter(a: Int, b: Int): Boolean {
    fun lum(c: Int): Int {
        val r = android.graphics.Color.red(c)
        val g = android.graphics.Color.green(c)
        val bl = android.graphics.Color.blue(c)
        return (r * 299 + g * 587 + bl * 114) / 1000
    }
    return lum(a) - lum(b) > 40
}

/** 递归找 Material BottomSheet 的外壳（id 为 design_bottom_sheet） */
private fun findBottomSheetShell(v: View): View? {
    if (v is ViewGroup) {
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i)
            val name = runCatching { c.resources.getResourceEntryName(c.id) }.getOrNull()
            if (name == "design_bottom_sheet") return c
            findBottomSheetShell(c)?.let { return it }
        }
    }
    return null
}

/** 涟漪反馈 */
fun rippleBg(context: Context, content: GradientDrawable, rippleColor: Int): RippleDrawable =
    RippleDrawable(ColorStateList.valueOf(rippleColor), content, null)

/** 卡片：圆角 16dp + 1dp 描边 + 无阴影 */
fun weilianCard(
    context: Context,
    colors: WeilianTokens.Colors,
    vertical: Boolean = true,
): LinearLayout = LinearLayout(context).apply {
    orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
    background = weilianBg(
        colors.surface,
        context.dp(WeilianTokens.Shape.LG.toInt()).toFloat(),
        context.dp(1).toFloat(),
        colors.outlineVariant
    )
    setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
}

/** 主按钮：填充，圆角 full，高 48dp */
fun weilianButton(
    context: Context,
    colors: WeilianTokens.Colors,
    text: String,
    primary: Boolean = true,
): Button = Button(context).apply {
    this.text = text
    isAllCaps = false
    textSize = WeilianTokens.Type.BODY
    stateListAnimator = null
    minHeight = context.dp(48)
    val fill = if (primary) colors.primary else colors.surfaceContainerHigh
    val fg = if (primary) colors.onPrimary else colors.onSurface
    background = rippleBg(
        context,
        weilianBg(fill, context.dp(999).toFloat()),
        colors.ripple
    )
    setTextColor(fg)
    typeface = Typeface.create(Typeface.DEFAULT, if (primary) Typeface.BOLD else Typeface.NORMAL)
    setPadding(context.dp(20), 0, context.dp(20), 0)
}

/** 描边按钮 */
fun weilianOutlinedButton(
    context: Context,
    colors: WeilianTokens.Colors,
    text: String,
): Button = weilianButton(context, colors, text, primary = false).apply {
    background = rippleBg(
        context,
        weilianBg(
            colors.surface,
            context.dp(999).toFloat(),
            context.dp(1).toFloat(),
            colors.outlineVariant
        ),
        colors.ripple
    )
    setTextColor(colors.primary)
}

/** 文本输入框 */
fun weilianEditText(
    context: Context,
    colors: WeilianTokens.Colors,
    hint: String,
    multiline: Boolean = false,
): EditText = EditText(context).apply {
    this.hint = hint
    textSize = WeilianTokens.Type.BODY
    setTextColor(colors.onSurface)
    setHintTextColor(colors.onSurfaceVariant)
    background = weilianBg(
        colors.surfaceContainer,
        context.dp(WeilianTokens.Shape.MD.toInt()).toFloat(),
        context.dp(1).toFloat(),
        colors.outlineVariant
    )
    setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
    if (multiline) {
        inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        gravity = Gravity.TOP or Gravity.START
        minLines = 3
    } else {
        inputType = android.text.InputType.TYPE_CLASS_TEXT
        maxLines = 1
    }
    includeFontPadding = false
}

/** 文字 */
fun weilianText(
    context: Context,
    colors: WeilianTokens.Colors,
    text: String,
    sizeSp: Float = WeilianTokens.Type.BODY,
    color: Int? = null,
    bold: Boolean = false,
): TextView = TextView(context).apply {
    this.text = text
    textSize = sizeSp
    setTextColor(color ?: colors.onSurface)
    includeFontPadding = false
    if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
}

/** 标题栏 */
fun weilianTopBar(
    context: Context,
    colors: WeilianTokens.Colors,
    title: String,
    onBack: (() -> Unit)? = null,
    onAction: ((View) -> Unit)? = null,
    actionText: String = "",
): LinearLayout {
    val bar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(8), context.dp(10), context.dp(8), context.dp(10))
        background = GradientDrawable().also {
            it.setColor(colors.background)
        }
    }

    if (onBack != null) {
        val back = android.widget.ImageView(context).apply {
            setImageResource(chat.api.manyi.com.R.drawable.ic_arrow_back)
            setColorFilter(colors.primary)
            setPadding(context.dp(12), context.dp(12), context.dp(12), context.dp(12))
            layoutParams = LinearLayout.LayoutParams(context.dp(44), context.dp(44))
            background = weilianBg(colors.surfaceContainer, context.dp(22).toFloat())
            // 按压反馈：缩放回弹
            setOnClickListener { v ->
                v.animate().scaleX(0.88f).scaleY(0.88f).setDuration(70)
                    .withEndAction {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
                    }.start()
                onBack()
            }
        }
        bar.addView(back)
    } else {
        bar.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(context.dp(8), 1)
        })
    }

    bar.addView(TextView(context).apply {
        text = title
        textSize = WeilianTokens.Type.BODY_LARGE
        setTextColor(colors.onBackground)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        setPadding(context.dp(4), 0, context.dp(4), 0)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    })

    if (onAction != null) {
        bar.addView(TextView(context).apply {
            text = actionText
            textSize = WeilianTokens.Type.LABEL
            setTextColor(colors.primary)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                context.dp(44)
            )
            setPadding(context.dp(12), 0, context.dp(12), 0)
            setOnClickListener { v -> onAction(v) }
        })
    } else {
        bar.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(context.dp(8), 1)
        })
    }

    return bar
}

/** 分隔线 */
fun weilianDivider(
    context: Context,
    colors: WeilianTokens.Colors,
    startDp: Int = 16,
): View = View(context).apply {
    setBackgroundColor(colors.outlineVariant)
    layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        1
    ).apply {
        marginStart = context.dp(startDp)
        marginEnd = context.dp(16)
    }
}

/** 空状态 */
fun weilianEmpty(
    context: Context,
    colors: WeilianTokens.Colors,
    icon: String,
    title: String,
    subtitle: String = "",
    illustration: Int = 0,
): LinearLayout = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    gravity = Gravity.CENTER
    setPadding(context.dp(32), context.dp(80), context.dp(32), context.dp(80))

    if (illustration != 0) {
        // 昔涟主题插画
        addView(android.widget.ImageView(context).apply {
            setImageResource(illustration)
            layoutParams = LinearLayout.LayoutParams(
                context.dp(160), context.dp(160)
            )
        })
    } else {
        addView(TextView(context).apply {
            text = icon
            textSize = 48f
            gravity = Gravity.CENTER
            alpha = 0.35f
        })
    }

    addView(TextView(context).apply {
        text = title
        textSize = WeilianTokens.Type.BODY_LARGE
        setTextColor(colors.onSurface)
        gravity = Gravity.CENTER
        setPadding(0, context.dp(14), 0, 0)
    })
    if (subtitle.isNotBlank()) {
        addView(TextView(context).apply {
            text = subtitle
            textSize = WeilianTokens.Type.LABEL
            setTextColor(colors.onSurfaceVariant)
            gravity = Gravity.CENTER
            setPadding(0, context.dp(8), 0, 0)
        })
    }
}

/** 底部抽屉容器 */
class WeilianSheet(
    private val context: Context,
    private val colors: WeilianTokens.Colors,
) {
    val root: FrameLayout = FrameLayout(context)

    /** 创建抽屉内容容器（已有拖拽手柄 + 28dp 顶圆角） */
    fun content(): LinearLayout {
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().also { gd ->
                gd.cornerRadii = floatArrayOf(
                    context.dp(28).toFloat(), context.dp(28).toFloat(),
                    context.dp(28).toFloat(), context.dp(28).toFloat(),
                    0f, 0f, 0f, 0f
                )
                gd.setColor(colors.surfaceContainer)
            }
            setPadding(0, 0, 0, context.dp(20))
        }

        // 拖拽手柄
        panel.addView(FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, context.dp(24)
            )
            addView(View(context).apply {
                background = weilianBg(colors.outlineVariant, context.dp(2).toFloat())
                layoutParams = FrameLayout.LayoutParams(context.dp(36), context.dp(4)).apply {
                    gravity = Gravity.CENTER
                }
            })
        })

        return panel
    }
}
