package chat.api.manyi.com.ui.design.component

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import chat.api.manyi.com.core.font.FontStore
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.dp

/**
 * 主题化弹层：WeilianSheet（底部抽屉）与 WeilianDialog（居中卡片）
 *
 * 对应清单第 22 项：所有「框框」的样式都和主题一致，不再出现系统原生样式；
 * 同时解决第 32 项 —— 200% 缩放下原生 AlertDialog 列表错位的问题
 * （高度改为按屏幕比例计算，会跟着 densityDpi 缩放走）。
 *
 * 关键点：颜色全部在运行时从 [WeilianTheme.colors] 取，
 * 不再依赖 XML 静态色，所以暗色/任意主题色下外观都正确。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object WeilianSheetDialog {

    /** 一个菜单项 */
    data class Item(
        val title: String,
        val subtitle: String = "",
        /** 图标资源，0 表示不显示 */
        val icon: Int = 0,
        /** 危险操作：文字标红 */
        val danger: Boolean = false,
        /** 选中态（用于排序、单选） */
        val checked: Boolean = false,
        /** 右侧附加文字，如箭头、计数 */
        val trailing: String = "",
        val onClick: () -> Unit,
    )

    // ---------------- 底部抽屉 ----------------

    /**
     * 从底部滑出的操作菜单。
     *
     * @param title 顶部标题，空则不显示
     * @param items 菜单项
     * @param cancelText 取消按钮文字，空字符串表示不显示
     */
    fun showSheet(
        activity: Activity,
        title: String = "",
        items: List<Item>,
        cancelText: String = "取消",
    ): Dialog? {
        if (activity.isFinishing || activity.isDestroyed) return null
        val colors = WeilianTheme.colors(activity)
        val tf = FontStore.current(activity)

        val dialog = Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(true)

        // 外层：半透明遮罩 + 底部对齐容器
        val outer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // 遮罩本体单独一层，点击关闭
        val scrim = View(activity).apply {
            setBackgroundColor(0x99000000.toInt())
            alpha = 0f
            setOnClickListener { dialog.dismiss() }
        }

        val wrap = FrameLayout(activity).apply {
            addView(scrim, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }

        // 面板
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            // 顶角 28dp，底角 0 —— 统一走 XL 档
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadii = floatArrayOf(
                    activity.dp(WeilianTokens.Shape.XL.toInt()).toFloat(),
                    activity.dp(WeilianTokens.Shape.XL.toInt()).toFloat(),
                    activity.dp(WeilianTokens.Shape.XL.toInt()).toFloat(),
                    activity.dp(WeilianTokens.Shape.XL.toInt()).toFloat(),
                    0f, 0f, 0f, 0f
                )
                setColor(colors.surfaceContainer)
            }
            translationY = activity.dp(40).toFloat()
            alpha = 0f
        }

        // 拖拽把手
        panel.addView(FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(22)
            )
            addView(View(activity).apply {
                background = weilianBg(colors.outlineVariant, activity.dp(2).toFloat())
                layoutParams = FrameLayout.LayoutParams(activity.dp(36), activity.dp(4))
                    .apply { gravity = Gravity.CENTER }
            })
        })

        // 标题
        if (title.isNotBlank()) {
            panel.addView(TextView(activity).apply {
                text = title
                textSize = WeilianTokens.Type.BODY_LARGE
                setTextColor(colors.onSurface)
                typeface = android.graphics.Typeface.create(tf ?: android.graphics.Typeface.DEFAULT,
                    android.graphics.Typeface.BOLD)
                setPadding(activity.dp(20), activity.dp(4), activity.dp(20), activity.dp(10))
                includeFontPadding = false
            })
        }

        // 列表（可滚动，最多占屏高 62%，缩放后依然正确）
        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(8), 0, activity.dp(8), activity.dp(8))
        }
        items.forEach { item -> list.addView(sheetRow(activity, colors, tf, item, dialog)) }

        val scroll = ScrollView(activity).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isVerticalScrollBarEnabled = true
            addView(list)
        }
        panel.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        // 内容超过屏高 62% 时才限高，否则按内容自然高度
        val maxH = (activity.resources.displayMetrics.heightPixels * 0.62f).toInt()
        scroll.post {
            val contentH = list.measuredHeight.coerceAtLeast(list.height)
            val lp = scroll.layoutParams
            if (contentH > maxH) {
                lp.height = maxH
                scroll.layoutParams = lp
            }
        }

        // 取消按钮
        if (cancelText.isNotBlank()) {
            panel.addView(View(activity).apply {
                setBackgroundColor(colors.outlineVariant.alpha(0.5f))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 1
                ).apply { marginStart = activity.dp(8); marginEnd = activity.dp(8) }
            })
            panel.addView(TextView(activity).apply {
                text = cancelText
                textSize = WeilianTokens.Type.BODY
                gravity = Gravity.CENTER
                setTextColor(colors.onSurfaceVariant)
                includeFontPadding = false
                typeface = tf
                setPadding(0, activity.dp(16), 0, activity.dp(16))
                background = rippleBg(
                    activity,
                    weilianBg(Color.TRANSPARENT, activity.dp(WeilianTokens.Shape.MD.toInt()).toFloat()),
                    colors.ripple
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = activity.dp(8); marginEnd = activity.dp(8)
                    bottomMargin = activity.dp(8)
                }
                setOnClickListener { dialog.dismiss() }
            })
        }

        wrap.addView(panel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.BOTTOM })

        dialog.setContentView(wrap)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            // 让内容延伸到导航栏下方，底部再加内边距
            addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            statusBarColor = Color.TRANSPARENT
            navigationBarColor = Color.TRANSPARENT
        }

        dialog.setOnShowListener {
            // 遮罩淡入 + 面板上滑
            scrim.animate().alpha(1f)
                .setDuration(WeilianTokens.Motion.NORMAL.toLong()).start()
            panel.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(WeilianTokens.Motion.NORMAL.toLong())
                .setInterpolator(WeilianTokens.Motion.ease(activity))
                .start()
        }

        // 面板底部避开导航栏
        applyBottomInset(activity, panel)

        dialog.show()
        return dialog
    }

    /** 抽屉里的一行 */
    private fun sheetRow(
        act: Activity,
        colors: WeilianTokens.Colors,
        tf: android.graphics.Typeface?,
        item: Item,
        dialog: Dialog,
    ): View {
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // 圆角统一 SM 档
            background = rippleBg(
                act,
                weilianBg(
                    Color.TRANSPARENT,
                    act.dp(WeilianTokens.Shape.SM.toInt()).toFloat()
                ),
                colors.ripple
            )
            setPadding(act.dp(12), act.dp(14), act.dp(12), act.dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = act.dp(2) }
        }

        // 图标
        if (item.icon != 0) {
            row.addView(android.widget.ImageView(act).apply {
                setImageResource(item.icon)
                setColorFilter(if (item.danger) colors.error else colors.onSurfaceVariant)
                layoutParams = LinearLayout.LayoutParams(act.dp(22), act.dp(22))
                    .apply { marginEnd = act.dp(14) }
            })
        }

        // 文字区
        val textBox = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        textBox.addView(TextView(act).apply {
            text = item.title
            textSize = WeilianTokens.Type.BODY_LARGE
            setTextColor(if (item.danger) colors.error else colors.onSurface)
            includeFontPadding = false
            typeface = tf
        })
        if (item.subtitle.isNotBlank()) {
            textBox.addView(TextView(act).apply {
                text = item.subtitle
                textSize = WeilianTokens.Type.LABEL
                setTextColor(colors.onSurfaceVariant)
                includeFontPadding = false
                setPadding(0, act.dp(3), 0, 0)
                typeface = tf
            })
        }
        row.addView(textBox)

        // 右侧：勾选 / 尾随文字
        if (item.checked) {
            row.addView(TextView(act).apply {
                text = "✓"
                textSize = WeilianTokens.Type.BODY_LARGE
                setTextColor(colors.primary)
                includeFontPadding = false
                setPadding(act.dp(10), 0, act.dp(4), 0)
            })
        } else if (item.trailing.isNotBlank()) {
            row.addView(TextView(act).apply {
                text = item.trailing
                textSize = WeilianTokens.Type.LABEL
                setTextColor(colors.onSurfaceVariant)
                includeFontPadding = false
                setPadding(act.dp(10), 0, act.dp(4), 0)
                typeface = tf
            })
        }

        row.setOnClickListener {
            // 必须先把点击事件交给主线程队列，再关抽屉。
            //
            // 这里的坑很隐蔽：原来写的是
            //     dialog.dismiss()
            //     row.postDelayed({ item.onClick() }, 120L)
            // 而 dialog.dismiss() → removeViewImmediate 是同步摘掉 decor 的，
            // 此时 row 已经 detach。View.postDelayed 在未 attach 时不会执行，
            // 而是把 Runnable 塞进 HandlerActionQueue，等下次 dispatchAttachedToWindow
            // 才跑 —— 这个 Dialog 已经被丢弃，永远不会再 attach。
            //
            // 结果就是：所有抽屉菜单项（隐藏供应商 / 修改显示名 / 删除模型 /
            // 自定义参数 / 排序 / 切换背景……）点了都没反应，且不报任何异常。
            // 这类「静默失效」比崩溃更难查，所以这里改成投递到 Activity 的
            // decorView（始终 attached），并在 dismiss 之后再用 post 触发。
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            main.post {
                dialog.dismiss()
                // 120ms 让收起动画播完，但不依赖任何会 detach 的 View
                main.postDelayed({
                    runCatching { item.onClick() }
                }, 120L)
            }
        }
        return row
    }

    // ---------------- 居中对话框 ----------------

    /**
     * 居中确认框，替代全部 MaterialAlertDialog。
     *
     * @param confirmText 确认按钮文字
     * @param danger 确认按钮用错误色
     * @param contentCustom 自定义内容视图（与 message 二选一，优先 custom）
     * @param contentWidthPx 自定义内容的**确定宽度**（px）。
     *
     *   传 0（默认）时沿用原来的 MATCH_PARENT —— 卡片是 WRAP_CONTENT，
     *   内容宽度会退化成「按内容撑开」。这对纯文本没问题，但只要内容里
     *   用了 layout_weight（例如「左标题 + 右三行数值」的用量明细），
     *   父宽不确定就测不出权重子项的宽度，实测会被压成 0：
     *   标签竖排、右侧数值整块溢出到屏幕外。
     *
     *   需要权重排版时传一个确定值，内容容器就会拿到 EXACTLY 约束，
     *   权重、MATCH_PARENT 才会按预期生效。
     */
    fun showDialog(
        activity: Activity,
        title: String,
        message: String = "",
        contentCustom: View? = null,
        confirmText: String = "确定",
        cancelText: String = "取消",
        danger: Boolean = false,
        contentWidthPx: Int = 0,
        onConfirm: (() -> Unit)? = null,
    ): Dialog? {
        if (activity.isFinishing || activity.isDestroyed) return null
        val colors = WeilianTheme.colors(activity)
        val tf = FontStore.current(activity)

        val dialog = Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(true)

        val wrap = FrameLayout(activity)
        val scrim = View(activity).apply {
            setBackgroundColor(0x99000000.toInt())
            alpha = 0f
            setOnClickListener { dialog.dismiss() }
        }
        wrap.addView(scrim, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            // 弹窗统一 XL 档圆角
            background = weilianBg(
                colors.surfaceContainer,
                activity.dp(WeilianTokens.Shape.XL.toInt()).toFloat(),
                activity.dp(1).toFloat(),
                colors.outlineVariant
            )
            setPadding(activity.dp(22), activity.dp(22), activity.dp(22), activity.dp(16))
            scaleX = 0.94f
            scaleY = 0.94f
            alpha = 0f
        }

        // 标题
        card.addView(TextView(activity).apply {
            text = title
            textSize = WeilianTokens.Type.TITLE
            setTextColor(colors.onSurface)
            includeFontPadding = false
            typeface = android.graphics.Typeface.create(tf ?: android.graphics.Typeface.DEFAULT,
                android.graphics.Typeface.BOLD)
        })

        // 内容
        if (contentCustom != null) {
            // 内容宽度：调用方给了确定值就用它（权重排版才成立），否则撑满。
            //
            // 高度：调用方如果在自己的 layoutParams 里给了**确定高度**，
            // 就沿用 —— 例如风险告知面板需要「滚动区 + 固定勾选行」的
            // 确定高度布局，若这里强行改成 WRAP_CONTENT，
            // 高度约束会丢失，卡片一路长到屏幕外，按钮点不到。
            // 否则维持原来的 WRAP_CONTENT。
            val callerH = (contentCustom.layoutParams as? LinearLayout.LayoutParams)?.height ?: -2
            val height = if (callerH > 0) callerH else ViewGroup.LayoutParams.WRAP_CONTENT
            val contentLp = LinearLayout.LayoutParams(
                if (contentWidthPx > 0) contentWidthPx else ViewGroup.LayoutParams.MATCH_PARENT,
                height
            ).apply { topMargin = activity.dp(14) }
            card.addView(contentCustom, contentLp)
        } else if (message.isNotBlank()) {
            val body = TextView(activity).apply {
                text = message
                textSize = WeilianTokens.Type.BODY
                setTextColor(colors.onSurfaceVariant)
                includeFontPadding = false
                setLineSpacing(0f, 1.5f)
                typeface = tf
                // 长按可选中复制。
                //
                // 这条主要是给「导出完成」那种带**文件路径**的弹窗用的：
                // 用户需要把路径拷到文件管理器或电脑上，而路径又长又没法输入，
                // 只能靠复制。其它弹窗也不会因此变难用。
                setTextIsSelectable(true)
                movementMethod = android.text.method.LinkMovementMethod.getInstance()
            }
            val scroll = ScrollView(activity).apply {
                isVerticalScrollBarEnabled = true
                addView(body)
            }
            card.addView(scroll, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = activity.dp(12) })
        }

        // 按钮行：两枚药丸，圆角 FULL
        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = activity.dp(20) }
        }

        if (cancelText.isNotBlank()) {
            btnRow.addView(dialogBtn(activity, colors, tf, cancelText, false, false) {
                dialog.dismiss()
            })
        }
        btnRow.addView(dialogBtn(activity, colors, tf, confirmText, true, danger) {
            dialog.dismiss()
            onConfirm?.invoke()
        })
        card.addView(btnRow)

        wrap.addView(card, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
            // 左右留白，窄屏上不顶边
            marginStart = activity.dp(32)
            marginEnd = activity.dp(32)
        })

        // 【高度兜底】自定义内容可能很长（例如四条风险告知 + 勾选行 +
        // 说明文字），WRAP_CONTENT 的卡片会一路长到屏幕外，
        // 结果标题在上面、按钮在下面，用户点不到任何东西，也退不出去。
        //
        // 这里在布局完成后量一次：若卡片高度超过「屏幕高 - 上下各 24dp」，
        // 就把内容区压缩到剩余高度，让它在自己内部滚动，
        // 标题与按钮始终留在屏幕内。
        if (contentCustom != null) {
            wrap.post {
                runCatching {
                    val screenH = activity.resources.displayMetrics.heightPixels
                    val available = screenH - activity.dp(48)
                    val cardH = card.height
                    if (cardH > available && available > 0) {
                        // 卡片里除内容外的固定开销 = 总高 - 内容高
                        val chrome = cardH - contentCustom.height - activity.dp(14)
                        val contentMax = (available - chrome).coerceAtLeast(activity.dp(160))
                        val lp = contentCustom.layoutParams
                        lp.height = contentMax
                        contentCustom.layoutParams = lp
                    }
                }
            }
        }

        dialog.setContentView(wrap)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            statusBarColor = Color.TRANSPARENT
            navigationBarColor = Color.TRANSPARENT
        }

        dialog.setOnShowListener {
            scrim.animate().alpha(1f)
                .setDuration(WeilianTokens.Motion.FAST.toLong()).start()
            card.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(WeilianTokens.Motion.NORMAL.toLong())
                .setInterpolator(WeilianTokens.Motion.ease(activity))
                .start()
        }

        dialog.show()
        return dialog
    }

    private fun dialogBtn(
        act: Activity,
        colors: WeilianTokens.Colors,
        tf: android.graphics.Typeface?,
        text: String,
        filled: Boolean,
        danger: Boolean,
        onClick: () -> Unit,
    ): TextView = TextView(act).apply {
        this.text = text
        textSize = WeilianTokens.Type.BODY
        gravity = Gravity.CENTER
        includeFontPadding = false
        typeface = if (filled) {
            android.graphics.Typeface.create(tf ?: android.graphics.Typeface.DEFAULT,
                android.graphics.Typeface.BOLD)
        } else tf
        val fill = when {
            danger -> colors.error
            filled -> colors.primary
            else -> Color.TRANSPARENT
        }
        val fg = when {
            filled || danger -> if (danger) colors.onError else colors.onPrimary
            else -> colors.onSurfaceVariant
        }
        setTextColor(fg)
        background = rippleBg(
            act,
            weilianBg(fill, act.dp(WeilianTokens.Shape.FULL.toInt()).toFloat()),
            colors.ripple
        )
        setPadding(act.dp(20), act.dp(11), act.dp(20), act.dp(11))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = act.dp(8) }
        setOnClickListener { onClick() }
    }

    /** 给面板底部加导航栏高度的内边距 */
    private fun applyBottomInset(act: Activity, panel: View) {
        runCatching {
            val id = act.resources.getIdentifier("navigation_bar_height", "dimen", "android")
            val h = if (id > 0) act.resources.getDimensionPixelSize(id) else 0
            panel.setPadding(0, 0, 0, h)
        }
    }
}
