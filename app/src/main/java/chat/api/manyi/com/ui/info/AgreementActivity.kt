package chat.api.manyi.com.ui.info

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import chat.api.manyi.com.App
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.applyEdgeToEdge
import chat.api.manyi.com.ui.design.component.weilianBg
import chat.api.manyi.com.ui.design.component.weilianTopBar
import chat.api.manyi.com.ui.design.dp
import chat.api.manyi.com.ui.settings.AGREEMENT

/**
 * 用户协议与免责声明
 *
 * 对应清单第 13 项：关于卡片里的「用户协议」不再指向「关于」页，
 * 而是独立成页。文案与设置页的 [AGREEMENT] 共用一份，避免两处内容走样。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class AgreementActivity : ScaledActivity() {

    companion object {
        /** 打开时先定位到哪一段：一 = 用户协议，二 = 免责声明 */
        const val EXTRA_KIND = "agreement_kind"
        const val KIND_TOS = 1
        const val KIND_DISCLAIMER = 2
    }

    /** 需要滚动到的目标视图（协议 / 免责声明对应的标题行） */
    private var scrollTarget: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val colors = WeilianTheme.colors(this)
        WeilianTheme.applyChrome(this)
        applyEdgeToEdge()

        val kind = intent.getIntExtra(EXTRA_KIND, 0)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }
        root.addView(weilianTopBar(this, colors, "用户协议与免责声明", onBack = { finish() }))

        val host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                dp(WeilianTokens.Space.PAGE_H),
                dp(WeilianTokens.Space.S),
                dp(WeilianTokens.Space.PAGE_H),
                dp(WeilianTokens.Space.XXXL)
            )
        }

        // 条款正文：整段渲染，按小标题断行加粗，读起来比一整坨文字清楚
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = weilianBg(
                colors.surface,
                dp(WeilianTokens.Shape.LG.toInt()).toFloat(),
                dp(1).toFloat(),
                colors.outlineVariant
            )
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.CARD_PAD_V),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.CARD_PAD_V)
            )
        }

        AGREEMENT.lines().forEach { line ->
            val text = line.trimEnd()
            if (text.isBlank()) {
                card.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(WeilianTokens.Space.S)
                    )
                })
                return@forEach
            }

            val isTitle = text == "用户协议与免责声明"
            val isHeading = text.matches(Regex("^[一二三四五六七八九十]+、.*"))

            // 记住要定位的目标：协议看「一、」，免责看「五、」
            val isTargetHeading = when (kind) {
                KIND_TOS -> text.startsWith("一、")
                KIND_DISCLAIMER -> text.startsWith("五、")
                else -> false
            }

            val lineView = TextView(this).apply {
                this.text = text
                textSize = when {
                    isTitle -> WeilianTokens.Type.TITLE
                    isHeading -> WeilianTokens.Type.BODY_LARGE
                    else -> WeilianTokens.Type.BODY
                }
                setTextColor(
                    when {
                        isTitle -> colors.primary
                        isHeading -> colors.onSurface
                        else -> colors.onSurfaceVariant
                    }
                )
                if (isTitle || isHeading) {
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                }
                setLineSpacing(0f, if (isTitle) 1.3f else 1.65f)
                includeFontPadding = false
                gravity = Gravity.START
                setPadding(0, 0, 0, dp(WeilianTokens.Space.XS))
            }

            card.addView(lineView)
            if (isTargetHeading) scrollTarget = lineView
        }

        host.addView(card)

        host.addView(TextView(this).apply {
            text = "开发者：${App.AUTHOR}\n${App.EMAIL}"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant.alpha(0.75f))
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.6f)
            setPadding(0, dp(WeilianTokens.Space.XXL), 0, 0)
        })

        val scroll = ScrollView(this).apply { addView(host) }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)

        // 从引导页点「用户协议」或「免责声明」进来时，
        // 直接滚到对应段落，而不是让用户自己从头翻到尾。
        // post 是必须的：此时视图还没完成测量，getTop() 全是 0。
        scrollTarget?.let { target ->
            scroll.post {
                runCatching { scroll.smoothScrollTo(0, (target.top - dp(8)).coerceAtLeast(0)) }
            }
        }
    }
}
