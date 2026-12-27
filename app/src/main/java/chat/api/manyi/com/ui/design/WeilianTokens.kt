package chat.api.manyi.com.ui.design

import android.content.Context
import android.graphics.Color
import android.util.TypedValue

/**
 * 微涟 M3 · 昔涟粉
 * 设计令牌（Design Tokens）
 *
 * 浅色：昔涟（Dawn）
 * 深色：夜汐（Night Tide）
 */
object WeilianTokens {

    // ---------------- 色彩 ----------------
    data class Colors(
        val primary: Int,
        val onPrimary: Int,
        val primaryContainer: Int,
        val onPrimaryContainer: Int,
        val secondary: Int,
        val onSecondary: Int,
        val secondaryContainer: Int,
        val onSecondaryContainer: Int,
        val tertiary: Int,
        val onTertiary: Int,
        val tertiaryContainer: Int,
        val onTertiaryContainer: Int,
        val background: Int,
        val onBackground: Int,
        val surface: Int,
        val onSurface: Int,
        val surfaceVariant: Int,
        val onSurfaceVariant: Int,
        val surfaceContainer: Int,
        val surfaceContainerHigh: Int,
        val outline: Int,
        val outlineVariant: Int,
        val error: Int,
        val onError: Int,
        val errorContainer: Int,
        val success: Int,
        val warning: Int,
        val ripple: Int,
        val glow: Int,

        /**
         * 代码块 / 行内代码专用底色与字色。
         *
         * 单独成对的原因：此前内联代码直接借用 surfaceContainer + primary，
         * 暗色主题下这两色明度接近，出现「粉底粉字」几乎不可读（截图 4）。
         * 这里显式给出对比度 ≥ 4.5:1 的一对颜色。
         */
        val codeBg: Int,
        val codeOn: Int,
        /** 代码块顶部语言栏底色 */
        val codeHeader: Int,
        /** 引用块 / 思考过程底色 */
        val reasonBg: Int,
        val reasonOn: Int,
    )

    /** 浅色 · 昔涟 */
    val Light = Colors(
        primary = 0xFFE8A0BF.toInt(),
        onPrimary = 0xFF3D1226.toInt(),
        primaryContainer = 0xFFFFD9E7.toInt(),
        onPrimaryContainer = 0xFF3D1226.toInt(),

        secondary = 0xFFC4788F.toInt(),
        onSecondary = 0xFFFFFFFF.toInt(),
        secondaryContainer = 0xFFFFE3EC.toInt(),
        onSecondaryContainer = 0xFF3D1226.toInt(),

        tertiary = 0xFFB892C8.toInt(),
        onTertiary = 0xFF2E1638.toInt(),
        tertiaryContainer = 0xFFF2DFF8.toInt(),
        onTertiaryContainer = 0xFF2E1638.toInt(),

        background = 0xFFFFF8FA.toInt(),
        onBackground = 0xFF241A1E.toInt(),
        surface = 0xFFFFF8FA.toInt(),
        onSurface = 0xFF241A1E.toInt(),
        surfaceVariant = 0xFFF0DEE4.toInt(),
        // 次要文字从 0xFF524349 加深到 0xFF473A40：
        // 叠在粉色壁纸/浅色容器上时原值对比勉强，实测工具行文字发虚
        onSurfaceVariant = 0xFF473A40.toInt(),
        surfaceContainer = 0xFFFCEEF3.toInt(),
        surfaceContainerHigh = 0xFFF6E4EA.toInt(),

        outline = 0xFF8C737B.toInt(),
        outlineVariant = 0xFFE4CDD5.toInt(),

        error = 0xFFBA1A1A.toInt(),
        onError = 0xFFFFFFFF.toInt(),
        errorContainer = 0xFFFFDAD6.toInt(),
        success = 0xFF4C8C6A.toInt(),
        warning = 0xFFC77B32.toInt(),

        ripple = 0x33E8A0BF,
        glow = 0x4DE8A0BF,

        // 亮色下用深墨字配浅粉底，对比度约 9:1
        codeBg = 0xFFF7E8EE.toInt(),
        codeOn = 0xFF3D1226.toInt(),
        codeHeader = 0xFFF0DCE4.toInt(),
        reasonBg = 0xFFFBEEF3.toInt(),
        reasonOn = 0xFF6B4A55.toInt(),
    )

    /** 深色 · 夜汐 */
    val Dark = Colors(
        primary = 0xFFFFB0CE.toInt(),
        onPrimary = 0xFF571D37.toInt(),
        primaryContainer = 0xFF72334B.toInt(),
        onPrimaryContainer = 0xFFFFD9E7.toInt(),

        secondary = 0xFFE5B3C2.toInt(),
        onSecondary = 0xFF44252F.toInt(),
        secondaryContainer = 0xFF5C3B46.toInt(),
        onSecondaryContainer = 0xFFFFD9E4.toInt(),

        tertiary = 0xFFD7BDE4.toInt(),
        onTertiary = 0xFF3B2848.toInt(),
        tertiaryContainer = 0xFF533E60.toInt(),
        onTertiaryContainer = 0xFFF2DFF8.toInt(),

        background = 0xFF1A1114.toInt(),
        onBackground = 0xFFF0DEE4.toInt(),
        surface = 0xFF22171B.toInt(),
        onSurface = 0xFFF0DEE4.toInt(),
        surfaceVariant = 0xFF3A2C31.toInt(),
        onSurfaceVariant = 0xFFD6C2C8.toInt(),
        surfaceContainer = 0xFF2A1F23.toInt(),
        surfaceContainerHigh = 0xFF332529.toInt(),

        outline = 0xFF9E8A91.toInt(),
        outlineVariant = 0xFF524349.toInt(),

        error = 0xFFFFB4AB.toInt(),
        onError = 0xFF690005.toInt(),
        errorContainer = 0xFF93000A.toInt(),
        success = 0xFF7FB894.toInt(),
        warning = 0xFFE0A874.toInt(),

        ripple = 0x40FFB0CE,
        glow = 0x66FFB0CE,

        // 暗色下用低明度中性底配高明度暖白字，对比度约 11:1
        // 绝不能再取 primary 当字色——那正是「粉底粉字」的根源
        codeBg = 0xFF20171A.toInt(),
        codeOn = 0xFFEBD8DF.toInt(),
        codeHeader = 0xFF2B1F23.toInt(),
        reasonBg = 0xFF241A1E.toInt(),
        reasonOn = 0xFFC4B0B6.toInt(),
    )

    fun colorsFor(dark: Boolean): Colors = if (dark) Dark else Light

    /**
     * 按用户选择的主题色生成配色。
     *
     * @param dark 是否深色
     * @param themeColor 主题色标识：blue/cyan/purple/red/orange/pink/gray/teal
     *                   或 #RRGGBB 自定义色
     */
    fun colorsFor(dark: Boolean, themeColor: String): Colors {
        val base = if (dark) Dark else Light
        // 默认色直接返回，避免无谓计算
        if (themeColor.isBlank() || themeColor == "default") return base

        val seed = when (themeColor) {
            "blue" -> 0xFF4C6EF5.toInt()
            "cyan" -> 0xFF22B8CF.toInt()
            "purple" -> 0xFF9C36B5.toInt()
            "red" -> 0xFFE03131.toInt()
            "orange" -> 0xFFF76707.toInt()
            "pink" -> 0xFFE8A0BF.toInt()
            "gray" -> 0xFF868E96.toInt()
            "teal" -> 0xFF0CA678.toInt()
            else -> parseHex(themeColor) ?: return base
        }
        return deriveFrom(base, seed, dark)
    }

    /** 解析 #RRGGBB 或 RRGGBB */
    private fun parseHex(s: String): Int? = runCatching {
        val h = s.trim().removePrefix("#")
        if (h.length == 6) (0xFF000000.toInt() or h.toLong(16).toInt()) else null
    }.getOrNull()

    /** 由种子色推导整套配色 */
    private fun deriveFrom(base: Colors, seed: Int, dark: Boolean): Colors {
        fun blend(c: Int, with: Int, ratio: Float): Int {
            val r = ((c shr 16 and 0xFF) * (1 - ratio) + (with shr 16 and 0xFF) * ratio).toInt()
            val g = ((c shr 8 and 0xFF) * (1 - ratio) + (with shr 8 and 0xFF) * ratio).toInt()
            val b = ((c and 0xFF) * (1 - ratio) + (with and 0xFF) * ratio).toInt()
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()

        val primary = if (dark) blend(seed, white, 0.25f) else seed
        val onPrimary = if (dark) blend(seed, black, 0.75f) else white
        val primaryContainer = if (dark) blend(seed, black, 0.55f) else blend(seed, white, 0.82f)
        val onPrimaryContainer = if (dark) blend(seed, white, 0.85f) else blend(seed, black, 0.72f)

        return base.copy(
            primary = primary,
            onPrimary = onPrimary,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            secondary = if (dark) blend(seed, white, 0.45f) else blend(seed, black, 0.18f),
            secondaryContainer = if (dark) blend(seed, black, 0.45f) else blend(seed, white, 0.80f),
            onSecondaryContainer = if (dark) blend(seed, white, 0.85f) else blend(seed, black, 0.70f),
            ripple = blend(seed, if (dark) black else white, 0.75f),

            // 代码色跟随种子色，但始终保持「暗底亮字 / 亮底暗字」的方向，
            // 且与底色拉开足够明度差，换任何主题色都不会回到粉底粉字
            codeBg = if (dark) blend(seed, black, 0.90f) else blend(seed, white, 0.92f),
            codeOn = if (dark) blend(seed, white, 0.88f) else blend(seed, black, 0.80f),
            codeHeader = if (dark) blend(seed, black, 0.84f) else blend(seed, white, 0.86f),
            reasonBg = if (dark) blend(seed, black, 0.88f) else blend(seed, white, 0.94f),
            reasonOn = if (dark) blend(seed, white, 0.62f) else blend(seed, black, 0.48f),
        )
    }

    // ---------------- 形状 ----------------
    /**
     * 统一圆角档位。
     *
     * 规则（全应用只允许用这 6 档，禁止再写字面量）：
     *  · XS   8dp  —— 小角标、徽标、缩略图
     *  · SM  12dp  —— 输入框、小卡片、代码块
     *  · MD  16dp  —— 常规卡片、气泡
     *  · LG  20dp  —— 大卡片、面板
     *  · XL  28dp  —— 底部抽屉顶角、弹窗
     *  · FULL     —— 药丸按钮、圆形按钮、头像
     */
    object Shape {
        const val XS = 8f
        const val SM = 12f
        const val MD = 16f
        const val LG = 20f
        const val XL = 28f
        const val FULL = 999f

        /** 顺位取最近档，供旧调用点平滑迁移 */
        fun nearest(radiusDp: Float): Float = when {
            radiusDp <= 10f -> XS
            radiusDp <= 14f -> SM
            radiusDp <= 18f -> MD
            radiusDp <= 24f -> LG
            radiusDp <= 40f -> XL
            else -> FULL
        }
    }

    // ---------------- 间距 ----------------
    /**
     * 统一间距刻度（dp）。
     *
     * 一级设置页此前偏挤，改用 [PAGE_SECTION] 作为区块标题上间距、
     * [ROW_GAP] 作为行间距（对应清单第 15 项）。
     */
    object Space {
        const val XS = 4
        const val S = 8
        const val M = 12
        const val L = 16
        const val XL = 20
        const val XXL = 24
        const val XXXL = 32

        /** 一级页左右留白 */
        const val PAGE_H = 16
        /** 区块标题与上一块的距离 */
        const val PAGE_SECTION = 28
        /** 区块标题与卡片之间的距离 */
        const val SECTION_GAP = 10
        /** 卡片之间距离 */
        const val CARD_GAP = 14
        /** 同一卡片内两行之间距离 */
        const val ROW_GAP = 16
        /** 卡片内边距 */
        const val CARD_PAD_H = 16
        const val CARD_PAD_V = 14
    }

    // ---------------- 字体 ----------------
    object Type {
        const val CAPTION = 11f
        const val LABEL = 12f
        const val BODY_SMALL = 13f
        const val BODY = 14f
        const val BODY_LARGE = 16f
        const val TITLE = 20f
        const val HEADLINE = 24f
        const val DISPLAY = 28f

        /**
         * Markdown 标题字号（对应清单第 10 项）。
         *
         * 原来 H1/H2/H3 只比正文大一档，和正文拉不开层次，
         * 这里加大到 26 / 22 / 19，并给出配套行距。
         */
        const val MD_H1 = 26f
        const val MD_H2 = 22f
        const val MD_H3 = 19f
        const val MD_H4 = 17f
        const val MD_H5 = 15.5f
        const val MD_H6 = 14.5f

        const val LINE_BODY = 1.6f
        const val LINE_HEADING = 1.35f
        const val LINE_CODE = 1.45f
    }

    // ---------------- 动效 ----------------
    /**
     * 统一动效时长与曲线（对应清单第 33 项）。
     *
     * 之前各处 animate() 时长 70/120/140/180/220ms 混用，
     * 观感零散。这里收敛成三档 + 一条曲线。
     */
    object Motion {
        /** 即时反馈：按下缩放、开关切换 */
        const val FAST = 120
        /** 常规过渡：淡入淡出、位移 */
        const val NORMAL = 220
        /** 大面板：抽屉、页面切换 */
        const val SLOW = 320

        const val RIPPLE_MS = 600
        const val BREATH_MS = 1000
        const val TRANSITION_MS = NORMAL
        const val STAGGER_MS = 60

        /** 流式渲染节流间隔：约 60fps，兼顾流畅与省电 */
        const val STREAM_THROTTLE_MS = 60

        /** 柔滑曲线 CubicBezier(0.2, 0, 0, 1) */
        fun ease(context: Context): android.animation.TimeInterpolator =
            android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)

        /** 回弹曲线：用于按下缩放恢复 */
        fun spring(): android.animation.TimeInterpolator =
            android.view.animation.OvershootInterpolator(1.6f)
    }
}

/** dp -> px */
fun Context.dp(v: Int): Int = TypedValue.applyDimension(
    TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
).toInt()

fun Context.dpF(v: Float): Float = TypedValue.applyDimension(
    TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics
)

/** 颜色透明度调整 */
fun Int.alpha(a: Float): Int {
    val na = (Color.alpha(this) * a).toInt().coerceIn(0, 255)
    return Color.argb(na, Color.red(this), Color.green(this), Color.blue(this))
}
