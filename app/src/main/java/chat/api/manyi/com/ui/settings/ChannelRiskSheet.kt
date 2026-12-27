package chat.api.manyi.com.ui.settings

import android.app.Activity
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import chat.api.manyi.com.core.auth.ChannelRisk
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.component.WeilianSheetDialog
import chat.api.manyi.com.ui.design.component.weilianBg
import chat.api.manyi.com.ui.design.dp

/**
 * 第三方账号接入 · 风险提示面板
 *
 * 首次进入渠道页时**强制**弹出。四条风险逐条列出，
 * 用户必须勾选「我已阅读并理解」才能继续。
 *
 * ## 为什么不做成「一键同意」
 *
 * 这些渠道涉及用户自己的商业账号，账号被限制的后果是真实的。
 * 把四条风险折叠成一句话再配个「同意」按钮，等于帮用户跳过思考。
 * 所以这里逐条摊开、要求主动勾选，取消后无法添加账号。
 *
 * ## 交互细节
 *
 * · 未勾选时确认按钮是禁用态（降透明度 + 不响应点击），
 *   而不是点了再提示 —— 后者像在催用户点掉它。
 * · 「查看完整条款」跳协议页，不影响勾选状态。
 * · 勾选状态在本次会话内保留：用户看完协议回来不用重新勾。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object ChannelRiskSheet {

    /**
     * 弹出风险提示。
     *
     * @param onAccept 用户勾选并确认后回调（在主线程）
     */
    fun show(activity: Activity, onAccept: () -> Unit) {
        if (activity.isFinishing || activity.isDestroyed) return
        val colors = WeilianTheme.colors(activity)

        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(4), 0, activity.dp(4), 0)
        }

        // 分隔线：滚动区与固定区之间的视觉分界
        val divider = View(activity).apply {
            setBackgroundColor(colors.outlineVariant.alpha(0.5f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1
            ).apply { topMargin = activity.dp(2); bottomMargin = activity.dp(14) }
        }

        // ---- 勾选行 ----
        var agreed = false
        val checkRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = weilianBg(
                colors.surfaceContainer.alpha(0.75f),
                activity.dp(WeilianTokens.Shape.MD.toInt()).toFloat()
            )
            setPadding(activity.dp(12), activity.dp(12), activity.dp(12), activity.dp(12))
        }
        val boxView = TextView(activity).apply {
            text = "☐"
            textSize = 20f
            setTextColor(colors.onSurfaceVariant)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(activity.dp(26), activity.dp(26))
        }
        checkRow.addView(boxView)
        checkRow.addView(TextView(activity).apply {
            text = "我已阅读并理解上述风险，自愿承担相应后果"
            textSize = WeilianTokens.Type.BODY_SMALL
            setTextColor(colors.onSurface)
            setLineSpacing(0f, 1.4f)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = activity.dp(8) }
        })

        // ---- 底部说明 ----
        val footnote = TextView(activity).apply {
            text = ChannelRisk.FOOTNOTE
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant.alpha(0.8f))
            setLineSpacing(0f, 1.45f)
            setPadding(0, activity.dp(10), 0, 0)
        }

        // ================= 版式 =================
        //
        // 【关键】只有风险条目可以滚动，勾选行与说明**固定在滚动区之外**。
        //
        // 为什么不能全塞进一个 ScrollView：
        //   四条风险 + 勾选行 + 说明的总高会超出屏幕。
        //   若整体滚动，勾选行会落在屏幕外，而确认按钮又是禁用态
        //   （未勾选不可点），用户就卡死在弹窗里 —— 既退不出去，
        //   也够不到那个能解锁的勾选框。
        //
        // 所以版式拆成：
        //   ┌ 标题（showDialog 自带）
        //   ├ 滚动区：副标题 + 四条风险   ← 内容多时自己滚
        //   ├ 勾选行                      ← 永远可见
        //   └ 说明 + 按钮                 ← 永远可见
        val itemScroll = ScrollView(activity).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            addView(box)
        }
        box.removeAllViews()
        // box 现在只放「副标题 + 四条风险」（勾选行已经挪出去了）
        box.addView(TextView(activity).apply {
            text = ChannelRisk.SUBTITLE
            textSize = WeilianTokens.Type.BODY_SMALL
            setTextColor(colors.onSurfaceVariant)
            includeFontPadding = false
            setPadding(0, 0, 0, activity.dp(12))
        })
        ChannelRisk.ITEMS.forEachIndexed { index, (title, body) ->
            val item = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, activity.dp(2), 0, activity.dp(12))
            }
            item.addView(TextView(activity).apply {
                text = "${index + 1}"
                textSize = WeilianTokens.Type.LABEL
                setTextColor(colors.onPrimary)
                gravity = Gravity.CENTER
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                background = weilianBg(colors.primary, activity.dp(11).toFloat())
                layoutParams = LinearLayout.LayoutParams(activity.dp(22), activity.dp(22))
                    .apply { topMargin = activity.dp(2) }
            })
            val col = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { marginStart = activity.dp(10) }
            }
            col.addView(TextView(activity).apply {
                text = title
                textSize = WeilianTokens.Type.BODY
                setTextColor(colors.onSurface)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                includeFontPadding = false
            })
            col.addView(TextView(activity).apply {
                text = body
                textSize = WeilianTokens.Type.BODY_SMALL
                setTextColor(colors.onSurfaceVariant)
                setLineSpacing(0f, 1.5f)
                setPadding(0, activity.dp(4), 0, 0)
            })
            item.addView(col)
            box.addView(item)
        }

        // 外层容器：滚动区（占剩余空间）+ 固定区（勾选行 + 说明）
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(itemScroll, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0, 1f
            ))
            addView(divider)
            addView(checkRow, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            addView(footnote, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            layoutParams = LinearLayout.LayoutParams(
                contentWidth(activity),
                // 高度按屏高的 52% 取。
                //
                // 这个值是这样定的：卡片除内容外还要放
                // 标题（~34dp）+ 上下内边距（22+16dp）+ 按钮行（~60dp），
                // 在 161% 缩放的小屏上约合屏高的 30%。
                // 内容区再占 52%，合计 82%，剩余留给外边距，
                // 勾选行与按钮才都落得进屏幕。
                // 之前取 70% 时按钮被顶到屏幕外（实测 y>1600）。
                (activity.resources.displayMetrics.heightPixels * 0.52f).toInt()
            )
        }

        val dialog = WeilianSheetDialog.showDialog(
            activity,
            title = ChannelRisk.TITLE,
            contentCustom = column,
            confirmText = "同意并继续",
            cancelText = "暂不接入",
            contentWidthPx = contentWidth(activity),
        ) {
            if (!agreed) {
                // 兜底：按钮视觉上是禁用态，但绝不靠 isEnabled 拦人 ——
                // 一旦那份禁用没被正确解除，用户会彻底卡死在弹窗里。
                // 这里显式判一次，未勾选就提示，不往下走。
                android.widget.Toast.makeText(
                    activity, "请先勾选下方确认项", android.widget.Toast.LENGTH_SHORT
                ).show()
            } else {
                onAccept()
            }
        }

        // 勾选联动：未勾选时确认按钮是「看起来禁用」，而不是真的 isEnabled=false。
        //
        // 【踩坑记录】早先的实现把按钮 isEnabled 设成 false：
        // 按钮被禁用的同时，点击也被系统吞掉，onConfirm 根本不会回调。
        // 用户在勾选前收到"闪一下"就够了，之后松开勾选又会被禁用，
        // 一旦哪次禁用没被正确解除，就彻底卡死在弹窗里。
        // 所以这里只用 alpha 表达视觉状态，逻辑判定交给 onConfirm 内部。
        fun refreshButton() {
            val btn = findConfirmButton(dialog?.window?.decorView) ?: return
            btn.isEnabled = true
            btn.alpha = if (agreed) 1f else 0.42f
        }

        checkRow.setOnClickListener { v ->
            agreed = !agreed
            boxView.text = if (agreed) "☑" else "☐"
            boxView.setTextColor(
                if (agreed) colors.primary else colors.onSurfaceVariant
            )
            refreshButton()
            v.animate().scaleX(0.98f).scaleY(0.98f).setDuration(60)
                .withEndAction {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(110).start()
                }.start()
        }

        // 初始态为禁用。decorView 此时可能还没挂好，post 一帧后再刷。
        dialog?.window?.decorView?.post { refreshButton() }
    }

    /**
     * 内容宽度：屏幕宽减去弹窗两侧 32dp 外边距与卡片 22dp 内边距。
     *
     * 必须给确定宽度 —— 卡片默认是 WRAP_CONTENT，
     * 里面的换行文本会算成「不换行的单行宽度」，把弹窗撑出屏幕。
     */
    private fun contentWidth(activity: Activity): Int {
        val screen = activity.resources.displayMetrics.widthPixels
        return (screen - activity.dp(32) * 2 - activity.dp(22) * 2)
            .coerceAtLeast(activity.dp(240))
    }

    /**
     * 在弹窗视图树里找确认按钮。
     *
     * WeilianSheetDialog 的按钮是运行时构建的 TextView，
     * 没有 id 可查，所以按「文字匹配 + 可点击」找。
     */
    private fun findConfirmButton(root: View?): TextView? {
        if (root == null) return null
        if (root is TextView && root.isClickable) {
            val t = root.text?.toString().orEmpty()
            if (t == "同意并继续") return root
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findConfirmButton(root.getChildAt(i))?.let { return it }
            }
        }
        return null
    }
}
