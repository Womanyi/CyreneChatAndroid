package chat.api.manyi.com.ui.design

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import chat.api.manyi.com.core.store.SettingsStore

/**
 * 微涟主题管理器
 * 统一分发色彩、应用系统栏、控制明暗模式
 *
 * 【深色模式实现说明】
 *
 * 按需求采用「纯运行时套色」：不调用 AppCompatDelegate.setDefaultNightMode，
 * 不依赖 values-night 资源，所有颜色都在运行时从 [colors] 取。
 *
 * 因此必须遵守两条纪律：
 *  1) 任何 View 的底色/字色都从 WeilianTokens.Colors 取，不写死颜色、不引用 @color/weilian_*
 *     （XML 里的 weilian_* 是编译期定值，不会跟着运行时主题变）；
 *  2) Activity 的窗口底色要在 onCreate 里用 [applyWindowColors] 运行时覆盖，
 *     否则切到深色时会先闪一下亮色底（manifest 里的 windowBackground 是亮色）。
 *
 * 跨页面生效机制：全局版本戳 [themeStamp]。任何主题变更都 +1，
 * 每个页面在 onCreate 记下自己的戳，onResume 时发现不一致就重建。
 * 这比原先的「字符串签名 + 单页 recreate」可靠得多 ——
 * 后者正是「深浅色无法手动切换」的根因（返回上一页时还是旧配色）。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object WeilianTheme {

    /** 全局主题版本戳。任何主题相关设置变更时递增 */
    @Volatile
    var themeStamp: Int = 0
        private set

    /**
     * 通知全局：主题已变更。
     *
     * 注意不要在这里直接 recreate 当前页 ——
     * 调用方（设置页）自己会 recreate，其余页面在 onResume 时按戳重建。
     */
    fun notifyChanged(context: Context?) {
        themeStamp++
    }

    /** 页面创建时记录自己是用哪一版主题渲染的 */
    fun rememberStamp(): Int = themeStamp

    /** 页面 onResume 时判断是否该重建 */
    fun stampOutdated(builtWith: Int): Boolean = builtWith != themeStamp

    /** 是否深色 */
    fun isDark(context: Context): Boolean = when (SettingsStore(context).themeMode) {
        // 1 = 浅色，2 = 深色，其它 = 跟随系统
        1 -> false
        2 -> true
        else -> {
            val mode = context.resources.configuration.uiMode and
                    android.content.res.Configuration.UI_MODE_NIGHT_MASK
            mode == android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
    }

    /** 当前配色（读取用户选择的主题色） */
    fun colors(context: Context): WeilianTokens.Colors {
        val sp = SettingsStore(context)
        return WeilianTokens.colorsFor(isDark(context), sp.themeColor)
    }

    /**
     * 运行时覆盖窗口底色。
     *
     * 必须调用，否则：
     *  · manifest 的 windowBackground（亮色）会在切深色时先闪一下
     *  · 对话框、Toast、下拉刷新等由 Window 自己绘制的区域仍是亮色
     */
    fun applyWindowColors(activity: Activity) {
        runCatching {
            val colors = colors(activity)
            activity.window?.setBackgroundDrawable(ColorDrawable(colors.background))
        }
    }

    /**
     * 应用系统栏样式（透明 + 图标明暗）。
     *
     * 注意：不能直接用 window.insetsController。
     * 在 Activity.onCreate 早期 decorView 尚未挂载时，PhoneWindow.getInsetsController()
     * 会对 null 的 mDecor 解引用而抛 NPE（MuMu 等模拟器上必现）。
     * 这里改用 WindowInsetsControllerCompat，它内部会先判断 decorView 是否存在。
     */
    fun applySystemBars(activity: Activity) {
        runCatching {
            val dark = isDark(activity)
            val window = activity.window ?: return
            val colors = colors(activity)

            // 与窗口底色保持一致，避免状态栏下方出现色差带
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT

            val decor = window.peekDecorView()
            if (decor == null) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    runCatching { applySystemBars(activity) }
                }
                return
            }

            val ctl = androidx.core.view.WindowCompat.getInsetsController(window, decor)
            ctl.isAppearanceLightStatusBars = !dark
            ctl.isAppearanceLightNavigationBars = !dark
        }.onFailure {
            android.util.Log.w("WeilianTheme", "applySystemBars failed: ${it.message}")
        }
    }

    /**
     * 一次性把「窗口底色 + 系统栏」都套好。
     * 页面 onCreate 里调用这一句即可，无需分别调用两个方法。
     */
    fun applyChrome(activity: Activity) {
        applyWindowColors(activity)
        applySystemBars(activity)
    }

    /** 当前字号（sp） */
    fun fontSize(context: Context): Float =
        SettingsStore(context).fontSize.toFloat()

    /** 界面缩放系数 */
    fun uiScale(context: Context): Float =
        SettingsStore(context).uiScale.coerceIn(40, 300) / 100f
}
