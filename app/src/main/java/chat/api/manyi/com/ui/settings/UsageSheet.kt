package chat.api.manyi.com.ui.settings

import android.app.Activity
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import chat.api.manyi.com.core.model.ChatMessage
import chat.api.manyi.com.core.model.Pricing
import chat.api.manyi.com.core.model.Presets
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.component.WeilianSheetDialog
import chat.api.manyi.com.ui.design.component.rippleBg
import chat.api.manyi.com.ui.design.component.weilianBg
import chat.api.manyi.com.ui.design.dp

/**
 * 单轮用量抽屉
 *
 * 版式（沿用 DeepSeek 官方口径）：
 *
 *   🪙 本轮消耗额度 [空闲时段]                 0.000609 元
 *      按「空闲时段」价格估算
 *   ┌──────────────────────────────────────┐
 *   │ 输入  单价        1 元 / 百万 tokens    │
 *   │ 缓存未命中 用量           61 tokens     │
 *   │       金额          0.000061 元        │
 *   ├──────────────────────────────────────┤
 *   │ 输出  单价        4 元 / 百万 tokens    │
 *   │       用量          137 tokens         │
 *   │       金额          0.000548 元        │
 *   └──────────────────────────────────────┘
 *      ◯ 截止到本轮，上下文已占用 0%
 *
 * 为什么要单独做这一层：
 *
 * 之前只有「上下文详情」，而且是**整段会话累计**的数字。
 * 用户想知道「这一条回答花了多少」只能自己减 —— 实际上减不出来，
 * 因为累计值里混了每轮的输入 token。单轮明细必须按消息取。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object UsageSheet {

    /**
     * 展示某一条消息的用量明细。
     *
     * @param m          目标消息（通常是刚生成完的那条 AI 回答）
     * @param presetId   该消息使用的供应商 id
     * @param ctxUsed    截止到本轮的累计上下文 token（用于底部占用条）
     * @param ctxWindow  该模型的上下文窗口
     */
    fun show(
        activity: Activity,
        m: ChatMessage,
        presetId: String,
        ctxUsed: Int,
        ctxWindow: Int,
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val colors = WeilianTheme.colors(activity)

        val preset = runCatching { Presets.byId(presetId) }.getOrNull()
        val currency = Pricing.defaultCurrency(presetId)
        val sym = if (currency == "USD") "$" else "¥"

        // ---- 单轮 token ----
        val inAll = m.promptTokens.coerceAtLeast(0)
        val cached = m.cachedTokens.coerceIn(0, inAll)
        val miss = (inAll - cached).coerceAtLeast(0)
        val out = m.completionTokens.coerceAtLeast(0)

        // ---- 单价：用户的覆盖价优先，回落内置表 ----
        val rate = runCatching { Pricing.rateFor(presetId, m.model) }.getOrNull()

        // 空闲时段（只有 DeepSeek 有半价）
        val offPeak = rate?.hasOffPeak == true && !Pricing.isPeakNow()

        fun unit(d: Double): Double = if (offPeak) d / 2.0 else d

        val missRate = unit(rate?.inputMiss ?: 0.0)
        val hitRate = unit(rate?.inputHit ?: 0.0)
        val outRate = unit(rate?.output ?: 0.0)

        val missCost = miss / 1_000_000.0 * missRate
        val hitCost = cached / 1_000_000.0 * hitRate
        val outCost = out / 1_000_000.0 * outRate
        val total = missCost + hitCost + outCost

        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(18), activity.dp(6), activity.dp(18), activity.dp(10))
            // 显式确定宽度：权重排版的前提。showDialog 会按 contentWidthPx
            // 再覆盖一次，这里给个合理初值，避免任何路径下退化成 wrap_content。
            layoutParams = LinearLayout.LayoutParams(
                usageContentWidth(activity),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // ================= 顶部：总额 =================
        // 【6.2 修复】版式责任划分：
        //
        //   第一行  ◉ 本轮消耗额度 [标准时段]         ← 只放这两件，不再塞金额
        //   第二行  ¥0.000123 元                      ← 金额独占一行，右对齐
        //   第三行  按标准价格估算                     ← 说明
        //
        // 原来把「金额」放进第一行并给 weight=1，而 showDialog 的卡片是
        // WRAP_CONTENT（父宽不确定）—— 权重子项在这种父容器里测不出宽度，
        // 实测被压到 0：金额整块溢出到屏幕外（截图里只剩 1.5 那半个数字），
        // 同时「标准时段」标签被挤成竖排。
        // 现在不再依赖权重，任何父宽下都排得开。
        val headRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headRow.addView(TextView(activity).apply {
            text = "◉ 本轮消耗额度"
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            // 允许在极窄屏上折行，但绝不竖排单字
            isSingleLine = false
        })
        // 价格档位标签：必须单行，且宽度自适应文字
        headRow.addView(TextView(activity).apply {
            text = if (offPeak) "空闲时段" else "标准时段"
            textSize = 10f
            includeFontPadding = false
            isSingleLine = true
            setTextColor(
                if (offPeak) colors.onTertiaryContainer else colors.onSurfaceVariant
            )
            background = weilianBg(
                if (offPeak) colors.tertiaryContainer else colors.surfaceContainerHigh,
                activity.dp(WeilianTokens.Shape.XS.toInt()).toFloat()
            )
            setPadding(activity.dp(6), activity.dp(2), activity.dp(6), activity.dp(2))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = activity.dp(6) }
        })
        box.addView(headRow)

        // 金额：独占一行，右对齐（不再和标题抢第一行空间，
        // 也就不再依赖权重去挤宽度）
        box.addView(TextView(activity).apply {
            text = "$sym%.6f 元".format(total)
            textSize = 20f
            includeFontPadding = false
            setTextColor(colors.onSurface)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.END
            isSingleLine = true
            setPadding(0, activity.dp(4), 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        })

        box.addView(TextView(activity).apply {
            text = if (offPeak) "按「空闲时段」价格估算" else "按标准价格估算"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant.alpha(0.8f))
            setPadding(0, activity.dp(3), 0, activity.dp(12))
        })

        // ================= 明细卡片 =================
        // 宽度链必须是「确定宽度」到底，否则任何一层退化成 wrap_content，
        // 它内部的权重子项就会被压成 0（标签竖排、数值溢出）。
        //   box（EXACTLY，由 contentWidthPx 给定）
        //    └ card（MATCH_PARENT）
        //       └ section 行（MATCH_PARENT）→ 左右两列按权重分
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = weilianBg(
                colors.surfaceContainer.alpha(0.6f),
                activity.dp(WeilianTokens.Shape.LG.toInt()).toFloat()
            )
            setPadding(activity.dp(16), activity.dp(14), activity.dp(16), activity.dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        /**
         * 一段明细：左侧标题（可带副标题），右侧三行「单价 / 用量 / 金额」。
         *
         * 【6.2 修复】右侧数值列不再写死 40dp + 150dp。
         *
         * 原来左侧标题用 weight=1、右侧数值用固定 150dp，在内容宽被算成
         * 260dp 左右时：40 + 150 已经占满，「输入」二字被挤成竖排，
         * 而「元 / 百万 tokens」这种长文本又在 150dp 里被截断。
         *
         * 现在两侧都用【权重】：标题区 1 份、数值区 1.35 份。
         * 权重只在父宽确定时成立，所以调用处必须传 contentWidthPx。
         */
        fun section(
            title: String,
            sub: String,
            rateText: String,
            usageText: String,
            amountText: String,
        ) {
            val r = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, activity.dp(4), 0, activity.dp(4))
            }

            // 左：标题在上，副标题在下
            val left = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            }
            left.addView(TextView(activity).apply {
                text = title
                textSize = 14f
                setTextColor(colors.onSurface)
                isSingleLine = true
            })
            if (sub.isNotBlank()) {
                left.addView(TextView(activity).apply {
                    text = sub
                    textSize = 11.5f
                    setTextColor(colors.onSurfaceVariant.alpha(0.8f))
                    setPadding(0, activity.dp(2), 0, 0)
                    isSingleLine = false
                })
            }
            r.addView(left)

            // 右：单价 / 用量 / 金额 三行右对齐，整体按权重分宽
            val right = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f
                )
            }
            listOf(
                "单价" to rateText,
                "用量" to usageText,
                "金额" to amountText,
            ).forEach { (label, value) ->
                val line = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, activity.dp(1), 0, activity.dp(1))
                }
                // 标签：宽度按「金额」二字自适应，不写死
                line.addView(TextView(activity).apply {
                    text = label
                    textSize = 12f
                    isSingleLine = true
                    setTextColor(colors.onSurfaceVariant.alpha(0.75f))
                    layoutParams = LinearLayout.LayoutParams(
                        activity.dp(34), ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                })
                // 数值：占满剩余宽度，右对齐；允许折行，不再被截断
                line.addView(TextView(activity).apply {
                    text = value
                    textSize = 12.5f
                    isSingleLine = false
                    setTextColor(colors.onSurface)
                    gravity = Gravity.END
                    layoutParams = LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                    )
                })
                right.addView(line)
            }
            r.addView(right)
            card.addView(r)
        }

        // 输入（缓存未命中）
        section(
            title = "输入",
            sub = if (cached > 0) "缓存未命中 $miss · 命中 $cached" else "缓存未命中",
            rateText = "${fmtRate(missRate)} 元 / 百万 tokens",
            usageText = "$miss tokens",
            amountText = "$sym%.6f 元".format(missCost),
        )

        // 缓存命中部分单独列：DeepSeek 命中价远低于未命中，混在一起算不准
        if (cached > 0) {
            card.addView(divider(activity, colors))
            section(
                title = "缓存命中",
                sub = "重复上下文享受折扣价",
                rateText = "${fmtRate(hitRate)} 元 / 百万 tokens",
                usageText = "$cached tokens",
                amountText = "$sym%.6f 元".format(hitCost),
            )
        }

        card.addView(divider(activity, colors))

        // 输出
        section(
            title = "输出",
            sub = "模型生成的回复",
            rateText = "${fmtRate(outRate)} 元 / 百万 tokens",
            usageText = "$out tokens",
            amountText = "$sym%.6f 元".format(outCost),
        )

        box.addView(card)

        // ================= 底部：上下文占用 =================
        val pct = if (ctxWindow > 0) ctxUsed * 100.0 / ctxWindow else 0.0
        val footRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(2), activity.dp(14), activity.dp(2), 0)
        }
        footRow.addView(ProgressBar(
            activity, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 1000
            progress = (pct * 10).toInt().coerceIn(0, 1000)
            progressTintList = android.content.res.ColorStateList.valueOf(colors.primary)
            layoutParams = LinearLayout.LayoutParams(
                activity.dp(20), activity.dp(20)
            ).apply { marginEnd = activity.dp(8) }
        })
        footRow.addView(TextView(activity).apply {
            text = "截止到本轮，上下文已占用 %.0f%%".format(pct)
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
        })
        box.addView(footRow)

        // 模型标识，方便确认这轮用的是谁
        if (m.model.isNotBlank()) {
            box.addView(TextView(activity).apply {
                text = "${preset?.name ?: presetId} · ${m.model}"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant.alpha(0.65f))
                gravity = Gravity.CENTER
                setPadding(0, activity.dp(8), 0, 0)
            })
        }

        WeilianSheetDialog.showDialog(
            activity,
            title = "本轮用量",
            contentCustom = box,
            confirmText = "知道了",
            cancelText = "",
            // 明确算出一个确定宽度交给内容容器。
            //
            // 不传的话卡片走 WRAP_CONTENT，权重子项测不出宽度（见 showDialog 注释），
            // 表现就是标签竖排 + 数值跑到屏幕外。
            // 这里按「屏幕宽 - 左右各 32dp 外边距 - 卡片 22dp×2 内边距」取值。
            contentWidthPx = usageContentWidth(activity),
        )
    }

    /**
     * 用量抽屉的内容宽度（px）。
     *
     * 与 [WeilianSheetDialog.showDialog] 的卡片外边距保持一致：
     * 屏幕宽减去两侧各 32dp 的 margin，再减去卡片左右各 22dp 的 padding。
     * 下限兜 240dp，避免极窄分屏下算出个负数宽度。
     */
    private fun usageContentWidth(activity: Activity): Int {
        val screen = activity.resources.displayMetrics.widthPixels
        val margins = activity.dp(32) * 2 + activity.dp(22) * 2
        return (screen - margins).coerceAtLeast(activity.dp(240))
    }

    /** 单价显示：整数不带小数，小数保留 4 位再去尾零 */
    private fun fmtRate(v: Double): String {
        if (v <= 0.0) return "—"
        return if (v == v.toLong().toDouble()) v.toLong().toString()
        else "%.4f".format(v).trimEnd('0').trimEnd('.')
    }

    private fun divider(activity: Activity, colors: WeilianTokens.Colors): View =
        View(activity).apply {
            setBackgroundColor(colors.outlineVariant.alpha(0.45f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1
            ).apply {
                topMargin = activity.dp(10)
                bottomMargin = activity.dp(10)
            }
        }
}
