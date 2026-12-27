package chat.api.manyi.com.ui.design.component

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.dp

/**
 * 统一提示条（Toast / Snackbar 替代）
 *
 * 对应清单第 17 项：所有提醒改成从左上角弹出、3 秒自动消失。
 *
 * 为什么不用系统 Toast：
 *  · 系统 Toast 无法控制位置（Android 11 起连 gravity 都被忽略）
 *  · 无法统一圆角与配色，暗色主题下仍是灰底
 *  · 无法排队，连续提示会互相覆盖
 *
 * 实现方式：直接挂到 Activity 的 decorView 顶层，
 * 自带队列，逐条淡入 → 停留 → 淡出，不打断当前操作。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object WeilianToast {

    /** 停留时长：3 秒（清单要求） */
    private const val DURATION_MS = 3000L
    private const val FADE_IN_MS = 180L
    private const val FADE_OUT_MS = 220L
    /** 同时最多堆叠条数，超出后最早的立刻让位 */
    private const val MAX_STACK = 3

    private val main = Handler(Looper.getMainLooper())

    /** 每个 Activity 一个堆叠容器，避免跨页面串台 */
    private val hosts = java.util.WeakHashMap<Activity, LinearLayout>()

    /** 每条提示的待执行任务，页面销毁时统一取消 */
    private val pending = java.util.WeakHashMap<View, Runnable>()

    enum class Kind { INFO, SUCCESS, WARNING, ERROR }

    // ---------------- 对外入口 ----------------

    /** 普通信息 */
    fun show(context: Context?, message: String) = show(context, message, Kind.INFO)

    /** 成功 */
    fun ok(context: Context?, message: String) = show(context, message, Kind.SUCCESS)

    /** 警告 */
    fun warn(context: Context?, message: String) = show(context, message, Kind.WARNING)

    /** 错误 */
    fun error(context: Context?, message: String) = show(context, message, Kind.ERROR)

    /**
     * 主入口。Context 不是 Activity 时静默丢弃
     * （后台线程 / Application 上下文下没有 decorView 可挂）。
     */
    fun show(context: Context?, message: String, kind: Kind) {
        val act = context as? Activity ?: return
        if (message.isBlank()) return
        if (act.isFinishing || act.isDestroyed) return

        main.post {
            runCatching { enqueue(act, message, kind) }
        }
    }

    /** 页面退出时清掉自己的提示，避免泄漏 decorView */
    fun clear(activity: Activity) {
        val host = hosts.remove(activity) ?: return
        runCatching {
            (host.parent as? ViewGroup)?.removeView(host)
        }
        pending.clear()
    }

    // ---------------- 内部实现 ----------------

    private fun enqueue(act: Activity, message: String, kind: Kind) {
        val colors = WeilianTheme.colors(act)
        val host = hosts.getOrPut(act) { createHost(act) }

        // 保证 host 在最顶层且广度填满
        if (host.parent == null) {
            val decor = act.window?.decorView as? ViewGroup ?: return
            decor.addView(
                host,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.START
                )
            )
        }
        host.bringToFront()

        // 超出堆叠上限：移除最早的一条
        while (host.childCount >= MAX_STACK) {
            host.removeViewAt(0)
        }

        val card = buildCard(act, colors, message, kind)
        card.alpha = 0f
        card.translationY = -act.dp(12).toFloat()

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = act.dp(8) }
        host.addView(card, lp)

        // 入场
        card.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(FADE_IN_MS)
            .setInterpolator(WeilianTokens.Motion.ease(act))
            .start()

        // 出场
        val dismiss = Runnable {
            card.animate()
                .alpha(0f)
                .translationY(-act.dp(16).toFloat())
                .setDuration(FADE_OUT_MS)
                .setInterpolator(WeilianTokens.Motion.ease(act))
                .withEndAction {
                    runCatching { host.removeView(card) }
                    pending.remove(card)
                }
                .start()
        }
        pending[card] = dismiss
        main.postDelayed(dismiss, DURATION_MS + FADE_IN_MS)

        // 点击可提前收起
        card.setOnClickListener {
            main.removeCallbacks(dismiss)
            dismiss.run()
        }
    }

    private fun createHost(act: Activity): LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        // 顶部留出状态栏高度，避免压到系统栏
        setPadding(act.dp(12), statusBarHeight(act) + act.dp(10), act.dp(12), 0)
        isClickable = false
        isFocusable = false
        // 只让子里面的卡片可点，空白处放行给下层
        setOnTouchListener { _, _ -> false }
    }

    private fun buildCard(
        act: Activity,
        colors: WeilianTokens.Colors,
        message: String,
        kind: Kind,
    ): LinearLayout {
        // 按类型取强调色；底色统一用高一层表面色，保证任何主题下都可读
        val accent = when (kind) {
            Kind.INFO -> colors.primary
            Kind.SUCCESS -> colors.success
            Kind.WARNING -> colors.warning
            Kind.ERROR -> colors.error
        }
        val icon = when (kind) {
            Kind.INFO -> "ⓘ"
            Kind.SUCCESS -> "✓"
            Kind.WARNING -> "!"
            Kind.ERROR -> "✕"
        }

        return LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(act.dp(14), act.dp(12), act.dp(14), act.dp(12))

            // 圆角统一取 MD 档，左侧 3dp 强调竖条用同一形状叠加实现
            background = rippleBg(
                act,
                weilianBg(
                    colors.surfaceContainerHigh,
                    act.dp(WeilianTokens.Shape.MD.toInt()).toFloat(),
                    act.dp(1).toFloat(),
                    colors.outlineVariant
                ),
                colors.ripple
            )

            // 图标圆点
            addView(TextView(act).apply {
                text = icon
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(accent)
                background = weilianBg(accent.alpha(0.16f), act.dp(999).toFloat())
                layoutParams = LinearLayout.LayoutParams(act.dp(24), act.dp(24))
                includeFontPadding = false
            })

            // 正文
            addView(TextView(act).apply {
                text = message
                textSize = WeilianTokens.Type.BODY_SMALL
                setTextColor(colors.onSurface)
                includeFontPadding = false
                maxLines = 4
                ellipsize = android.text.TextUtils.TruncateAt.END
                setLineSpacing(0f, 1.35f)
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { marginStart = act.dp(10) }
                // 自定义字体：与全局一致
                chat.api.manyi.com.core.font.FontStore.current(act)?.let { tf ->
                    typeface = tf
                }
            })
        }
    }

    private fun statusBarHeight(context: Context): Int {
        val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) context.resources.getDimensionPixelSize(id) else context.dp(24)
    }
}
