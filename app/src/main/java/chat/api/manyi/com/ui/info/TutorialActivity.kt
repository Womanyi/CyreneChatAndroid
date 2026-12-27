package chat.api.manyi.com.ui.info

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import chat.api.manyi.com.App
import chat.api.manyi.com.core.store.SettingsStore
import chat.api.manyi.com.ui.chat.ConversationListActivity
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.applyEdgeToEdge
import chat.api.manyi.com.ui.design.component.*
import chat.api.manyi.com.ui.design.dp
import chat.api.manyi.com.ui.widget.WeilianSettingsIcon

/**
 * 首次启动引导（清单第 28 项）
 *
 * 相比旧版：
 *  · 页数 3 → 5，补上「数据只在本机」「界面可以调」两页
 *  · 最后一页必须勾选同意《用户协议》与《免责声明》才能进入
 *  · 提供正文字号实时调节（拖动即刻预览）
 *  · 支持从「设置 → 使用教程」重复打开（[EXTRA_REPLAY]）
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class TutorialActivity : ScaledActivity() {

    companion object {
        const val PREF = "chatsuper_onboarding"
        const val KEY_DONE = "done"
        /** 已同意的协议版本，协议内容更新后重新要求同意 */
        const val KEY_AGREED_VERSION = "agreed_version"

        /** 协议版本号：内容有实质改动时 +1 */
        const val AGREEMENT_VERSION = 2

        /** 从设置页重复查看时传 true，不写 done 标记 */
        const val EXTRA_REPLAY = "replay"

        /** 保存当前步骤：页面因字号/缩放重建时不丢失进度 */
        private const val KEY_STEP = "tutorial_step"
    }

    private lateinit var colors: WeilianTokens.Colors
    private lateinit var settings: SettingsStore
    private var step = 0
    private var replay = false
    private var agreed = false

    /** 正文字号，拖动滑块实时变更 */
    private var demoFontSize = 14f

    /** 拖动中的字号，松手才写盘 */
    private var pendingFontSize: Int? = null

    private val pages = listOf(
        Page(
            icon = "◌",
            title = "欢迎来到微涟",
            desc = "一个干净的 AI 客户端。\n对话、密钥、设置，全部只存在你自己的设备上。"
        ),
        Page(
            icon = "◈",
            title = "数据不会离开这台设备",
            desc = "本应用不设服务器，也不收集任何数据。\n你说的话只在你和服务商之间传递。\n卸载应用即彻底清除。"
        ),
        Page(
            icon = "✦",
            title = "先配置 API",
            desc = "你需要自己的 API Key。\n进入「设置 → API 与模型」填入即可。\n支持 17 家服务商，也能接本地 Ollama。"
        ),
        Page(
            icon = "✧",
            title = "调成你喜欢的模样",
            desc = "字号、界面缩放、主题色、字体、背景都能改。\n下面拖动试试，调整会立刻生效。",
            adjustable = true
        ),
        Page(
            icon = "❋",
            title = "开始之前",
            desc = "请阅读并同意下面的条款。\n本应用是纯本地第三方客户端，与任何 AI 服务商无关联，\n不提供模型服务，也不对生成内容负责。",
            needAgree = true
        ),
    )

    private data class Page(
        val icon: String,
        val title: String,
        val desc: String,
        /** 是否展示字号调节滑块 */
        val adjustable: Boolean = false,
        /** 是否需要勾选同意协议 */
        val needAgree: Boolean = false,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        colors = WeilianTheme.colors(this)
        settings = SettingsStore(this)
        WeilianTheme.applyChrome(this)
        applyEdgeToEdge()

        replay = intent?.getBooleanExtra(EXTRA_REPLAY, false) ?: false
        // 页面可能因字号/缩放变更被 recreate，恢复当前步骤，
        // 否则用户拖完字号就被打回第一页，看起来像「设置无效」。
        step = savedInstanceState?.getInt(KEY_STEP, 0) ?: 0
            .coerceIn(0, pages.size - 1)
        demoFontSize = settings.fontSize.toFloat()

        // 已经同意过当前版本的，直接认为已勾选
        agreed = getSharedPreferences(PREF, MODE_PRIVATE)
            .getInt(KEY_AGREED_VERSION, 0) >= AGREEMENT_VERSION

        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_STEP, step)
    }

    private fun render() {
        val page = pages[step]

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }

        // ---- 顶部：关闭（仅重看时）----
        //
        // 首次引导**不给**跳过键。
        //
        // 引导是为了让用户知道渠道怎么接、密钥怎么填。给了「跳过」，
        // 大多数人会一路点掉，然后在聊天页对着空白界面发呆，
        // 再回来问「为什么不能用」。宁可多走三步，也别让人卡在第一步。
        //
        // 重看模式（replay）必须留关闭 —— 那时用户已经会用了，不该被锁住。
        if (replay) {
            root.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(dp(8), dp(10), dp(8), 0)
                addView(TextView(this@TutorialActivity).apply {
                    text = "关闭"
                    textSize = WeilianTokens.Type.LABEL
                    setTextColor(colors.onSurfaceVariant)
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    setOnClickListener { finish() }
                })
            })
        }

        // ---- 中部内容（可滚动，防止小屏溢出）----
        // 这里刻意**不**用 gravity=CENTER_VERTICAL：
        // LinearLayout 的 CENTER_VERTICAL 配合 ScrollView 的 fillViewport
        // 会让子 View 在测量时按「wrap」处理，多行 TextView 的高度被压成 1 行，
        // 标题和描述就整块消失了（截图实测的正是这个现象）。
        // 改用「上下留白 + 顶部对齐」，视觉上同样居中，但测量稳定。
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(32), dp(12), dp(32), dp(12))
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        // 插图尺寸按屏幕高度自适应。
        //
        // 原来是死值 150dp，在 161% 界面缩放下会变成 ~240px；
        // 加上标题 144 + 图标 82 + 描述 214 + 圆点 + 按钮，
        // 总高超过 900px 的横屏高度，标题和描述被挤出可视区
        // （实测 content 高 944 > 屏高 900）。
        // 现在按屏高取比例，小屏自动收缩，大屏保持饱满。
        val screenH = resources.displayMetrics.heightPixels
        val artSide = (screenH * 0.20f).toInt().coerceIn(dp(72), dp(150))

        if (step == 0) {
            content.addView(android.widget.ImageView(this).apply {
                setImageResource(chat.api.manyi.com.R.drawable.il_cyrene_flower)
                layoutParams = LinearLayout.LayoutParams(artSide, artSide)
            })
        } else {
            content.addView(WeilianSettingsIcon(this).apply {
                tintColor = colors.primary
                val side = (screenH * 0.13f).toInt().coerceIn(dp(56), dp(90))
                layoutParams = LinearLayout.LayoutParams(side, side)
            })
        }

        content.addView(TextView(this).apply {
            text = page.icon
            textSize = 30f
            setTextColor(colors.primary.alpha(0.6f))
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(4))
        })

        content.addView(TextView(this).apply {
            text = page.title
            textSize = 22f
            setTextColor(colors.onBackground)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            letterSpacing = 0.06f
            // 显式给高度：ScrollView + fillViewport 下，多行 TextView 的
            // 测量高度会被压扁（实测文字只剩 1~2 像素高，肉眼看不见）。
            // wrap_content 在这里不可靠，给足两行高度最稳。
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
            minHeight = dp(34)
            includeFontPadding = true
        })

        val descView = TextView(this).apply {
            text = page.desc
            textSize = demoFontSize
            setTextColor(colors.onSurfaceVariant)
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.7f)
            setPadding(0, dp(14), 0, 0)
            // 同上：描述是多行文本，必须保证有实际高度
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            minHeight = dp(40)
            includeFontPadding = true
        }
        content.addView(descView)


        // ---- 字号调节（第 4 页）----
        if (page.adjustable) {
            content.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(24), 0, dp(8))
                addView(TextView(this@TutorialActivity).apply {
                    text = "小"
                    textSize = 12f
                    setTextColor(colors.onSurfaceVariant)
                })
                addView(android.widget.SeekBar(this@TutorialActivity).apply {
                    max = 14  // 12sp ~ 26sp
                    progress = (demoFontSize.toInt() - 12).coerceIn(0, 14)
                    setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(
                            sb: android.widget.SeekBar?, p: Int, fromUser: Boolean,
                        ) {
                            if (!fromUser) return
                            val sp = p + 12
                            demoFontSize = sp.toFloat()
                            // 只做即时预览，不写盘：
                            // 拖动过程中每变一次都写 settings 会触发
                            // ScaledActivity 的重建检测，页面被反复重建，观感像卡死。
                            descView.textSize = demoFontSize
                            pendingFontSize = sp
                        }
                        override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                        override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {
                            // 松手才落盘
                            pendingFontSize?.let { settings.fontSize = it }
                        }
                    })
                    layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
                })
                addView(TextView(this@TutorialActivity).apply {
                    text = "大"
                    textSize = 20f
                    setTextColor(colors.onSurfaceVariant)
                })
            })
        }

        // ---- 协议勾选（最后一页）----
        // 注意：这一行要放在**底部固定区**，不能留在可滚动的 content 里。
        // 之前它跟在描述文字后面进入 ScrollView，而 ScrollView 占了全部
        // 剩余高度 —— 内容不满屏时它会被顶出可视区域，
        // 用户完全看不到协议链接（截图里就没有这一行）。
        // 协议是必须能被看见、被点开的东西，所以固定在按钮上方。
        val agreeHolder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        if (page.needAgree) {
            agreeHolder.addView(buildAgreeRow())
        }

        // fillViewport 保持 true：内容矮时铺满，背景色连续。
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // ---- 底部：步骤指示 + 主按钮 ----
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(32), 0, dp(32), dp(24))
        }

        val dots = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(20))
        }
        repeat(pages.size) { i ->
            dots.addView(View(this).apply {
                background = weilianBg(
                    if (i == step) colors.primary else colors.outlineVariant,
                    dp(WeilianTokens.Shape.FULL.toInt()).toFloat()
                )
                layoutParams = LinearLayout.LayoutParams(
                    if (i == step) dp(20) else dp(8), dp(8)
                ).apply { marginEnd = dp(6) }
            })
        }
        bottom.addView(dots)

        // 协议行固定在按钮上方，无论内容多长都可见
        bottom.addView(agreeHolder)

        val isLast = step == pages.size - 1
        val btn = weilianButton(this, colors, if (isLast) "同意并开始使用" else "下一步").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50)
            )
            // 最后一页未勾选时禁用
            if (isLast && !agreed) {
                isEnabled = false
                alpha = 0.45f
            }
            setOnClickListener {
                if (!isLast) {
                    step++
                    render()
                } else {
                    if (!agreed) {
                        WeilianToast.warn(this@TutorialActivity, "请先阅读并同意下方条款")
                        return@setOnClickListener
                    }
                    finishTutorial()
                }
            }
        }
        bottom.addView(btn)

        root.addView(bottom)
        setContentView(root)
    }

    /** 「我已阅读并同意…」一行 */
    private fun buildAgreeRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(20), 0, dp(4))
        }

        // 圆形勾选框
        val box = TextView(this).apply {
            text = if (agreed) "✓" else ""
            textSize = 13f
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextColor(colors.onPrimary)
            background = if (agreed) {
                weilianBg(colors.primary, dp(WeilianTokens.Shape.FULL.toInt()).toFloat())
            } else {
                // 未选：空心描边圆
                weilianBg(
                    colors.surface,
                    dp(WeilianTokens.Shape.FULL.toInt()).toFloat(),
                    dp(1).toFloat(),
                    colors.outline
                )
            }
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
                .apply { marginEnd = dp(10) }
            setOnClickListener {
                agreed = !agreed
                // 重绘本页，让勾选框和按钮状态一起更新
                render()
            }
        }
        row.addView(box)

        // 说明文字（含可点击的协议链接）
        val text = TextView(this).apply {
            textSize = WeilianTokens.Type.LABEL
            setTextColor(colors.onSurfaceVariant)
            includeFontPadding = false
            val span = android.text.SpannableStringBuilder("我已阅读并同意")
            val start1 = span.length
            span.append("《用户协议》")
            span.setSpan(
                android.text.style.ForegroundColorSpan(colors.primary),
                start1, span.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            // 点击《用户协议》要打开协议正文。
            //
            // 这里原来写的是 `agreed = !agreed; render()` ——
            // 点协议只会切换勾选状态，永远打不开页面。
            // 勾选是左边复选框的职责，文字链接应该打开内容。
            span.setSpan(
                object : android.text.style.ClickableSpan() {
                    override fun onClick(w: View) {
                        startActivity(
                            Intent(this@TutorialActivity, AgreementActivity::class.java)
                                .putExtra(AgreementActivity.EXTRA_KIND, AgreementActivity.KIND_TOS)
                        )
                    }
                    override fun updateDrawState(ds: android.text.TextPaint) {
                        ds.color = colors.primary
                    }
                },
                start1, span.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            span.append(" 与 ")
            val start2 = span.length
            span.append("《免责声明》")
            span.setSpan(
                android.text.style.ForegroundColorSpan(colors.primary),
                start2, span.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            span.setSpan(
                object : android.text.style.ClickableSpan() {
                    override fun onClick(w: View) {
                        startActivity(
                            Intent(this@TutorialActivity, AgreementActivity::class.java)
                                .putExtra(AgreementActivity.EXTRA_KIND, AgreementActivity.KIND_DISCLAIMER)
                        )
                    }
                    override fun updateDrawState(ds: android.text.TextPaint) {
                        ds.color = colors.primary
                    }
                },
                start2, span.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            setText(span)
            setLineSpacing(0f, 1.4f)
            movementMethod = android.text.method.LinkMovementMethod.getInstance()
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(text)

        return row
    }

    private fun finishTutorial() {
        pendingFontSize?.let { settings.fontSize = it }
        // 记录同意状态与版本
        val editor = getSharedPreferences(PREF, MODE_PRIVATE).edit()
        if (!replay) editor.putBoolean(KEY_DONE, true)
        if (agreed) editor.putInt(KEY_AGREED_VERSION, AGREEMENT_VERSION)
        editor.apply()

        if (!replay) {
            startActivity(Intent(this, ConversationListActivity::class.java))
        }
        finish()
    }
}
