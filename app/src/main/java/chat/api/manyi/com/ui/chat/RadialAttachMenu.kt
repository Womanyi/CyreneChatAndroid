package chat.api.manyi.com.ui.chat

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import chat.api.manyi.com.R
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.component.rippleBg
import chat.api.manyi.com.ui.design.component.weilianBg
import chat.api.manyi.com.ui.design.dp

/**
 * 附件菜单
 *
 * 点 ＋ 后，在输入框上方横向展开一排图标（拍照 / 相册 / 文件），
 * 间距均匀不拥挤；同时 ＋ 自身旋转 45° 变成 ×，作为展开状态的提示。
 *
 * 版式参照主流聊天应用：一排三格，每格是圆角卡片 + 图标 + 文字。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class RadialAttachMenu(
    private val context: Context,
    private val colors: WeilianTokens.Colors,
    private val anchor: View,
    private val parent: FrameLayout,
    private val onImage: () -> Unit,
    private val onCamera: () -> Unit,
    private val onFile: () -> Unit,
) {

    /** 三个入口：拍照 / 相册 / 文件 */
    private data class Node(
        val iconRes: Int,
        val label: String,
        val onClick: () -> Unit,
    )

    private val nodes = listOf(
        Node(R.drawable.ic_camera, "拍照") { onCamera() },
        Node(R.drawable.ic_image, "相册") { onImage() },
        Node(R.drawable.ic_paperclip, "文件") { onFile() },
    )

    /** 整排容器的引用，用于展开/收回 */
    private var panel: LinearLayout? = null
    private var expanded = false

    fun isExpanded(): Boolean = expanded

    /**
     * 展开 / 收回。
     * 调用前宿主必须已 VISIBLE 并完成布局。
     */
    fun toggle() {
        if (expanded) collapse() else expand()
    }

    fun collapse() {
        if (!expanded) return
        expanded = false
        panel?.let { p ->
            p.animate()
                .alpha(0f)
                .translationY(context.dp(10).toFloat())
                .setDuration(140)
                .withEndAction {
                    p.visibility = View.GONE
                    // 收回时转回 0°
                    anchor.animate().rotation(0f).setDuration(180).start()
                }
                .start()
        } ?: run { anchor.animate().rotation(0f).setDuration(180).start() }
    }

    private fun expand() {
        expanded = true
        // ＋ 旋转 45° 变成 ×，给用户「再点一次可收起」的提示
        anchor.animate().rotation(45f).setDuration(180).start()

        val p = panel ?: buildPanel().also { panel = it }
        p.visibility = View.VISIBLE
        p.alpha = 0f
        p.translationY = context.dp(12).toFloat()
        p.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(180)
            .start()
    }

    /**
     * 构建横排面板。
     *
     * 定位：贴在 ＋ 上方，左右留 16dp，
     * 三格等宽（weight=1），间距 8dp —— 不拥挤也不断开。
     */
    private fun buildPanel(): LinearLayout {
        val a = IntArray(2)
        anchor.getLocationOnScreen(a)
        val p = IntArray(2)
        parent.getLocationOnScreen(p)

        // 锚点在宿主中的位置
        val anchorTop = a[1] - p[1]
        val anchorLeft = a[0] - p[0]

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // 左右 8dp；配合每格 4dp margin，最终视觉边距 12dp，不会贴边也不会溢出
            setPadding(context.dp(8), 0, context.dp(8), context.dp(8))
        }

        nodes.forEach { node ->
            row.addView(buildCell(node))
        }

        // 宽度取宿主实际宽度：
        // displayMetrics.widthPixels 在旋转后的设备上可能还是竖屏值，
        // 直接用会算错，导致卡片溢出屏幕
        val hostWidth = if (parent.width > 0) parent.width else context.resources.displayMetrics.widthPixels

        row.layoutParams = FrameLayout.LayoutParams(
            hostWidth,
            context.dp(80)
        ).apply {
            topMargin = (anchorTop - context.dp(96)).coerceAtLeast(context.dp(8))
            leftMargin = 0
            gravity = Gravity.TOP
        }
        parent.addView(row)
        return row
    }

    /** 单个入口：圆角卡片 + 图标 + 文字 */
    private fun buildCell(node: Node): View {
        val radius = context.dp(18).toFloat()
        val cell = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            // 背景直接给 GradientDrawable；ripple 放到 foreground，
            // 否则 RippleDrawable 会把圆角吃掉，显示成直角
            background = weilianBg(colors.surfaceContainerHigh, radius)
            foreground = rippleBg(
                context,
                weilianBg(0, radius),
                colors.ripple
            )
            clipToOutline = true
            setPadding(0, context.dp(12), 0, context.dp(10))
            // 不吃 weight：交给父容器按屏幕宽度均分，避免 margin 被算进剩余空间导致溢出
            layoutParams = LinearLayout.LayoutParams(0, context.dp(72), 1f).apply {
                marginStart = context.dp(4)
                marginEnd = context.dp(4)
            }
            setOnClickListener {
                collapse()
                // 【14.2】点完入口后把宿主浮层一起收起：
                // 以前只收起了面板，宿主那层半透明底还留在屏幕上，
                // 选完文件回来就盖着一层蒙层，而且还在拦截点击。
                // 注意这里必须写 this@RadialAttachMenu.parent：
                // 在 apply 块里直接写 parent 会解析成 View.getParent()（ViewParent 类型）
                val host = this@RadialAttachMenu.parent
                host.isClickable = false
                host.postDelayed({
                    if (!expanded) host.visibility = View.GONE
                }, 200)
                node.onClick()
            }
        }

        cell.addView(ImageView(context).apply {
            setImageResource(node.iconRes)
            setColorFilter(colors.onSurface)
            layoutParams = LinearLayout.LayoutParams(context.dp(24), context.dp(24))
        })

        cell.addView(TextView(context).apply {
            text = node.label
            textSize = 12f
            setTextColor(colors.onSurfaceVariant)
            gravity = Gravity.CENTER
            setPadding(0, context.dp(5), 0, 0)
        })

        return cell
    }
}
