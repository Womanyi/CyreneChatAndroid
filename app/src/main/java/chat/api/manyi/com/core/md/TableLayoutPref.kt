package chat.api.manyi.com.core.md

import android.content.Context

/**
 * 表格布局偏好：**单行横向滑动** 还是 **自动换行**。
 *
 * ## 为什么需要这个开关
 *
 * 两种需求是对立的，没法用一套布局同时满足：
 *
 *  · 单行 —— `7025mAh`、`+24.8%` 完整一行显示，信息不残缺，
 *    但四列表格必然比手机屏幕宽，得横向滑；
 *  · 换行 —— 表格压进一屏、不用滑，代价是长内容折成两三行，
 *    有些词还可能被拆开。
 *
 * 哪个更好取决于用户当时在干什么：核对参数时想「一眼看全」，
 * 读结论时想「不用滑」。所以做成开关，而不是替他选一个。
 *
 * ## 为什么不用 SettingsStore
 *
 * 表格渲染发生在消息重建的高频路径上，SettingsStore 每次 new 都会
 * 开一次 SharedPreferences。这里只需要一个布尔值，用独立的小对象
 * 缓存住实例，避免在渲染循环里反复开销。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object TableLayoutPref {

    private const val PREFS = "chatsuper_table"
    private const val KEY_SINGLE_LINE = "single_line"

    /** 默认单行：信息完整优先，滑动可接受 */
    private const val DEFAULT_SINGLE_LINE = true

    @Volatile
    private var cached: Boolean? = null

    private var appContext: Context? = null

    /** 在 Application/Activity 早期调一次即可，也可以懒加载 */
    fun attach(context: Context) {
        appContext = context.applicationContext
    }

    private fun prefs(): android.content.SharedPreferences? {
        val ctx = appContext ?: return null
        return runCatching { ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }.getOrNull()
    }

    /** 当前是否「单行 + 横向滑动」 */
    var singleLine: Boolean
        get() {
            cached?.let { return it }
            val v = prefs()?.getBoolean(KEY_SINGLE_LINE, DEFAULT_SINGLE_LINE)
                ?: DEFAULT_SINGLE_LINE
            cached = v
            return v
        }
        set(value) {
            cached = value
            runCatching {
                prefs()?.edit()?.putBoolean(KEY_SINGLE_LINE, value)?.apply()
            }
        }

    /** 切换并返回切换后的值 */
    fun toggle(): Boolean {
        val next = !singleLine
        singleLine = next
        return next
    }
}
