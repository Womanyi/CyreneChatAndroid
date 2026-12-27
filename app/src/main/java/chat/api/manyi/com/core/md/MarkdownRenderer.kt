package chat.api.manyi.com.core.md

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.component.weilianBg
import chat.api.manyi.com.ui.design.dp

/**
 * Markdown 渲染器
 * 把 MdBlock 列表转成原生 View 树
 *
 * 配色约定（清单第 35 项）：代码、公式、引用一律走 tokens 里的
 * [WeilianTokens.Colors.codeBg] / [WeilianTokens.Colors.codeOn] /
 * [WeilianTokens.Colors.codeHeader] / [WeilianTokens.Colors.reasonBg] /
 * [WeilianTokens.Colors.reasonOn] 这几组专用色，不再借用 primary 与
 * surfaceContainer —— 那正是暗色下「粉底粉字」的来源。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class MarkdownRenderer(
    private val context: Context,
    private val colors: WeilianTokens.Colors,
    private val bodySizeSp: Float = 15f,
) {

    /**
     * 标题相对正文字号的缩放。
     *
     * 用户把正文字号调大时，标题如果写死就会反过来比正文还小，
     * 这里统一按「正文 / 15sp」等比缩放，H1 始终明显大于正文。
     */
    private val headingScale: Float = (bodySizeSp / 15f).coerceIn(0.85f, 1.6f)

    /**
     * 行内代码能用的最大宽度（px）。
     *
     * 取值依据：消息正文可用宽度 ≈ 屏宽 - 左右边距(16dp×2) - 气泡/图标让位。
     * 这里保守地按「屏宽 - 96dp」算，宁可早一点退回可换行方案，
     * 也不要让一个胶囊刚好卡在边线上被裁掉半个字。
     */
    private val maxInlineCodeW: Int by lazy {
        val w = context.resources.displayMetrics.widthPixels
        (w - context.dp(96)).coerceAtLeast(context.dp(120))
    }

    /**
     * 量一段行内代码的实际绘制宽度（含左右内边距）。
     *
     * 用一支临时 Paint 按正文字号去量 —— 与 [InlineCodeSpan.draw] 里
     * 用的是同一套字号与字体，量出来的宽度才能和实际绘制严格一致。
     */
    private fun inlineCodeWidthPx(code: String): Float {
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        p.textSize = context.resources.displayMetrics.scaledDensity * bodySizeSp
        return p.measureText(code) + context.dp(10)   // 左右各 5dp 内边距
    }

    /** 渲染为 View 容器 */
    fun render(markdown: String): LinearLayout {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val blocks = MarkdownParser.parse(markdown)
        for (b in blocks) {
            buildBlock(b)?.let { root.addView(it) }
        }
        return root
    }

    /**
     * 渲染单个块。
     *
     * 供 [IncrementalMarkdown] 逐块增量渲染使用：
     * 它需要能单独构建某一块，而不是一次性铺满整段 Markdown。
     *
     * @param withCursor true 时在文字末尾挂一枚输入光标。
     *        流式尾巴为空（即所有内容都已闭合）时，光标就贴在最后一段正文的
     *        句尾，而不是另起一行孤零零地闪。
     */
    fun renderBlock(block: MdBlock, withCursor: Boolean = false): View? =
        buildBlock(block, cursor = withCursor)

    /** 该块能否把光标内联到文字末尾 */
    fun supportsInlineCursor(block: MdBlock): Boolean =
        block is MdBlock.Paragraph || block is MdBlock.Heading

    /**
     * 构建单个块。
     * @param ink 该块正文的墨色，引用块内部会换成 reasonOn
     * @param cursor true 时在段落 / 标题末尾追加输入光标（仅流式增量渲染用）
     */
    private fun buildBlock(
        b: MdBlock,
        ink: Int = colors.onSurface,
        cursor: Boolean = false,
    ): View? = when (b) {
        is MdBlock.Blank -> View(context).apply {
            layoutParams = LinearLayout.LayoutParams(1, context.dp(6))
        }

        is MdBlock.Paragraph -> TextView(context).apply {
            text = if (cursor) withCursor(buildSpans(b.spans)) else buildSpans(b.spans)
            textSize = bodySizeSp
            setTextColor(ink)
            setLineSpacing(0f, WeilianTokens.Type.LINE_BODY)
            setPadding(0, context.dp(3), 0, context.dp(3))
            movementMethod = LinkMovementMethod.getInstance()
            // 正文可长按选中复制。
            //
            // 以前只有代码块和表格开了选择，段落不开 —— 用户想复制一段
            // 回答里的普通文字时完全没反应，只能整条复制再自己剪。
            setTextIsSelectable(true)
        }

        // 标题：字号走 tokens，行距走 LINE_HEADING（清单第 10 项）
        is MdBlock.Heading -> TextView(context).apply {
            text = if (cursor) withCursor(buildSpans(b.spans)) else buildSpans(b.spans)
            val base = when (b.level) {
                1 -> WeilianTokens.Type.MD_H1
                2 -> WeilianTokens.Type.MD_H2
                3 -> WeilianTokens.Type.MD_H3
                4 -> WeilianTokens.Type.MD_H4
                5 -> WeilianTokens.Type.MD_H5
                else -> WeilianTokens.Type.MD_H6
            }
            textSize = base * headingScale
            setTextColor(ink)
            setTypeface(typeface, Typeface.BOLD)
            setLineSpacing(0f, WeilianTokens.Type.LINE_HEADING)
            setPadding(0, context.dp(WeilianTokens.Space.M), 0, context.dp(WeilianTokens.Space.XS))
            setTextIsSelectable(true)
        }

        is MdBlock.CodeBlock -> buildCodeBlock(b)

        is MdBlock.Quote -> buildQuote(b)

        is MdBlock.BulletList -> LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.dp(4), 0, context.dp(4))
            b.items.forEachIndexed { idx, spans ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(context.dp(4), context.dp(2), 0, context.dp(2))
                }
                row.addView(TextView(context).apply {
                    text = if (b.ordered) "${idx + 1}." else "·"
                    textSize = bodySizeSp
                    setTextColor(colors.primary)
                    setPadding(0, 0, context.dp(8), 0)
                    minWidth = context.dp(20)
                })
                row.addView(TextView(context).apply {
                    text = buildSpans(spans)
                    textSize = bodySizeSp
                    setTextColor(ink)
                    setLineSpacing(0f, WeilianTokens.Type.LINE_BODY)
                    setTextIsSelectable(true)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(row)
            }
        }

        is MdBlock.TableBlock -> buildTable(b)

        is MdBlock.MathBlock -> buildMathBlock(b.formula)

        MdBlock.Divider -> View(context).apply {
            setBackgroundColor(colors.outlineVariant)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, context.dp(1)
            ).apply {
                topMargin = context.dp(10)
                bottomMargin = context.dp(10)
            }
        }
    }

    private fun renderBlocksOf(blocks: List<MdBlock>, ink: Int = colors.onSurface): LinearLayout {
        val c = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        blocks.forEach { b -> buildBlock(b, ink)?.let { c.addView(it) } }
        return c
    }

    /**
     * 在文字末尾追加一枚主题色输入光标。
     *
     * 只是个视觉暗示「还在写」，所以做得很轻：不用闪烁动画，
     * 半透明主题色，跟着文字基线走。
     */
    fun withCursor(text: CharSequence): CharSequence {
        val sb = SpannableStringBuilder(text)
        val start = sb.length
        sb.append(IncrementalMarkdown.CURSOR)
        sb.setSpan(
            ForegroundColorSpan(colors.primary.alpha(0.85f)),
            start, sb.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return sb
    }

    /**
     * 引用块：左侧主题竖线 + reasonBg 底 + reasonOn 字。
     *
     * 旧实现里竖线虽然 new 出来了但没 addView，等于白算一遍，
     * 这里补上：外层横向容器，左 3dp 竖线，右侧内容列。
     */
    private fun buildQuote(b: MdBlock.Quote): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().also {
                it.cornerRadius = context.dp(WeilianTokens.Shape.SM.toInt()).toFloat()
                it.setColor(colors.reasonBg)
            }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = context.dp(WeilianTokens.Space.S)
                bottomMargin = context.dp(WeilianTokens.Space.S)
            }
        }

        row.addView(View(context).apply {
            setBackgroundColor(colors.primary.alpha(0.55f))
            layoutParams = LinearLayout.LayoutParams(
                context.dp(3), ViewGroup.LayoutParams.MATCH_PARENT
            )
        })

        row.addView(renderBlocksOf(b.blocks, colors.reasonOn).apply {
            setPadding(context.dp(WeilianTokens.Space.M), context.dp(WeilianTokens.Space.XS),
                context.dp(WeilianTokens.Space.M), context.dp(WeilianTokens.Space.XS))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })

        return row
    }

    private fun buildCodeBlock(b: MdBlock.CodeBlock): View {
        // 代码块底色走 codeBg，不再借用 surfaceContainer
        val wrap = boxedContainer(colors.codeBg)

        // 顶部栏：语言 + 复制，底色 codeHeader
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(colors.codeHeader)
            setPadding(context.dp(12), context.dp(5), context.dp(6), context.dp(5))
        }
        header.addView(TextView(context).apply {
            text = if (b.lang.isNotBlank()) b.lang else "代码"
            textSize = WeilianTokens.Type.CAPTION
            // 语言名用主题色强调，这里是唯一允许的「粉」点缀
            setTextColor(colors.primary)
            typeface = Typeface.MONOSPACE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(copyChip(b.code))
        wrap.addView(header)

        // 分隔线
        wrap.addView(View(context).apply {
            setBackgroundColor(colors.outlineVariant)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
        })

        // 代码正文：codeOn，与 codeBg 拉开明度差
        val codeTv = TextView(context).apply {
            text = b.code
            textSize = bodySizeSp - 2
            setTextColor(colors.codeOn)
            // 只在纯 ASCII 时用等宽字体。
            // 等宽族（monospace）不含中文字形，中文全靠 fallback，
            // 混排时逐字回退容易算错宽度、出现方块或错位
            // （用户截图里行内代码整段变白块就是这个原因）。
            // 纯代码用等宽更好读，含中文就退回系统默认字体。
            typeface = if (b.code.all { it.code < 128 }) {
                Typeface.MONOSPACE
            } else {
                typeface
            }
            setLineSpacing(0f, WeilianTokens.Type.LINE_CODE)
            setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(10))
            setTextIsSelectable(true)
        }
        wrap.addView(HorizontalScrollView(context).apply {
            addView(codeTv)
            isHorizontalScrollBarEnabled = false
        })

        return wrap
    }

    /** 统一的带框容器（代码块 / 公式 / 表格共用） */
    private fun boxedContainer(fill: Int = colors.codeBg): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().also {
            it.cornerRadius = context.dp(WeilianTokens.Shape.SM.toInt()).toFloat()
            it.setColor(fill)
            it.setStroke(context.dp(1), colors.outlineVariant)
        }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = context.dp(6)
            bottomMargin = context.dp(6)
        }
        clipToOutline = true
    }

    /** 右上角复制按钮 */
    private fun copyChip(text: String): View = TextView(context).apply {
        val label = "复制"
        this.text = label
        textSize = WeilianTokens.Type.CAPTION
        setTextColor(colors.onSurfaceVariant)
        setPadding(context.dp(10), context.dp(3), context.dp(10), context.dp(3))
        background = GradientDrawable().also {
            it.cornerRadius = context.dp(WeilianTokens.Shape.SM.toInt()).toFloat()
            it.setColor(colors.surfaceContainerHigh)
        }
        setOnClickListener {
            runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("code", text))
            }
            this.text = "已复制"
            postDelayed({ this.text = label }, 1200)
        }
    }

    /** LaTeX 公式块：渲染后放入带框容器 */
    private fun buildMathBlock(formula: String): View {
        val wrap = boxedContainer(colors.codeBg)

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(colors.codeHeader)
            setPadding(context.dp(12), context.dp(5), context.dp(6), context.dp(5))
        }
        header.addView(TextView(context).apply {
            text = "公式"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.primary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(copyChip(formula))
        wrap.addView(header)

        wrap.addView(View(context).apply {
            setBackgroundColor(colors.outlineVariant)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
        })

        // 【14.6】块级公式：横向可滚动，避免长公式被卡片右边界裁掉；
        // 颜色用 codeOn（暗底亮字 / 亮底暗字），并关闭字体额外留白防止底部被裁。
        val formulaTv = TextView(context).apply {
            text = Latex.render(
                latex = formula,
                color = colors.codeOn,
                textSizeSp = bodySizeSp + 2f,
                display = true,
            )
            textSize = bodySizeSp + 2
            setTextColor(colors.codeOn)
            includeFontPadding = false
            setLineSpacing(0f, WeilianTokens.Type.LINE_BODY)
            setPadding(context.dp(12), context.dp(12), context.dp(12), context.dp(12))
            setTextIsSelectable(true)
        }
        wrap.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(formulaTv)
        })

        return wrap
    }

    private fun buildTable(b: MdBlock.TableBlock): View {
        // 表格保留 surfaceContainer 底：它是「面板」而不是代码
        val wrap = boxedContainer(colors.surfaceContainer)

        // 转成 Markdown 表格文本，便于复制
        val plain = buildString {
            append("| ")
            append(b.header.joinToString(" | "))
            append(" |\n")
            append("|")
            b.header.forEach { _ -> append(" --- |") }
            append("\n")
            b.rows.forEach { row ->
                append("| ")
                append(row.joinToString(" | "))
                append(" |\n")
            }
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(12), context.dp(5), context.dp(6), context.dp(5))
        }
        header.addView(TextView(context).apply {
            text = "表格"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.primary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })

        // 布局开关：单行横向滑动 ⇄ 自动换行
        //
        // 两种需求是对立的：核对参数时想「一眼看全不折行」，读结论时
        // 想「不用滑」。硬替他选一个总有一半场景难受，所以做成可点切换。
        val modeChip = TextView(context).apply {
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            setPadding(context.dp(8), context.dp(3), context.dp(8), context.dp(3))
            background = weilianBg(colors.surfaceContainerHigh, context.dp(9).toFloat())
        }
        fun syncModeChip() {
            modeChip.text = if (TableLayoutPref.singleLine) "单行 ⇄" else "换行 ⇄"
        }
        syncModeChip()
        modeChip.setOnClickListener {
            val next = TableLayoutPref.toggle()
            syncModeChip()
            runCatching {
                chat.api.manyi.com.ui.design.component.WeilianToast.show(
                    context,
                    if (next) "表格：单行横向滑动" else "表格：自动换行"
                )
            }
            // 通过宿主 Activity 重建消息列表，让所有表格统一换成新布局
            runCatching {
                (context as? chat.api.manyi.com.ui.chat.ChatActivity)?.refreshMessages()
            }
        }
        header.addView(modeChip)
        header.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(context.dp(4), 1)
        })
        header.addView(copyChip(plain))
        wrap.addView(header)

        wrap.addView(View(context).apply {
            setBackgroundColor(colors.outlineVariant)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
        })

        val table = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        // ---- 列宽 ----
        //
        // 之前每个单元格都是 minWidth=70dp + WRAP_CONTENT，各列各算各的，
        // 于是同一列在每一行的宽度都不一样，整张表是「锯齿状」的 ——
        // 用户看到的「表格各行没有对齐」就是这个。
        //
        // 现在按模式分两条路：
        //
        //  ① 单行模式（默认）：列宽 = 该列「整格内容一行放得下」的宽度。
        //     文字不折行、单词不拆开，整表套横向滑动。
        //     适合核对参数 —— 每格都是完整的一行。
        //
        //  ② 换行模式：列宽 = 该列「最长不可断片段」的宽度，
        //     再按可用宽度等比分摊。表格压进一屏不用滑，
        //     内容是折行的。
        val cellSizePx = context.resources.displayMetrics.scaledDensity * (bodySizeSp - 2)
        val measurePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = cellSizePx
        }
        val colCount = b.header.size.coerceAtLeast(1)
        val cellPadH = context.dp(8) * 2
        // 纯 CJK 单元格没有空格可切，按 3 个字宽给下限
        val cjkMin = (cellSizePx * 3).toInt() + cellPadH

        val ideal = IntArray(colCount)      // 整格一行的宽度
        val floor = IntArray(colCount)      // 最长不可断片段的宽度

        fun measureRow(cells: List<String>) {
            cells.forEachIndexed { idx, raw ->
                if (idx >= colCount) return@forEachIndexed
                // 量纯文本（去掉 ** 之类的记号），与实际渲染宽度一致
                val plainText = MarkdownParser.toPlainText(raw)
                val full = measurePaint.measureText(plainText).toInt() + cellPadH
                if (full > ideal[idx]) ideal[idx] = full

                plainText.split(Regex("[\\s，。、；：（）()【】\\[\\]]+")).forEach { seg ->
                    if (seg.isBlank()) return@forEach
                    val sw = measurePaint.measureText(seg).toInt() + cellPadH
                    if (sw > floor[idx]) floor[idx] = sw
                }
            }
        }
        measureRow(b.header)
        b.rows.forEach { measureRow(it) }
        for (i in 0 until colCount) {
            floor[i] = floor[i].coerceAtLeast(cjkMin).coerceAtMost(ideal[i].coerceAtLeast(cjkMin))
            if (ideal[i] < cjkMin) ideal[i] = cjkMin
        }

        val dividerW = context.dp(1).coerceAtLeast(1)
        val screenW = context.resources.displayMetrics.widthPixels
        val available = (screenW - context.dp(34) - (colCount - 1) * dividerW)
            .coerceAtLeast(context.dp(120))

        val singleLine = TableLayoutPref.singleLine
        val colWidths = IntArray(colCount)

        if (singleLine) {
            // 单行：各列按内容给足，不压缩
            for (i in 0 until colCount) colWidths[i] = ideal[i]
        } else {
            // 换行：以 floor 为下限，按理想宽度比例分摊可用宽度
            val floorTotal = floor.sum()
            if (floorTotal >= available) {
                // 连不折断都放不下：只能按 floor 等比压（此时会长词折行）
                val spare = (available - cjkMin * colCount).coerceAtLeast(0)
                val weightTotal = floor.sum().coerceAtLeast(1)
                for (i in 0 until colCount) {
                    colWidths[i] = cjkMin + (spare.toLong() * floor[i] / weightTotal).toInt()
                }
            } else {
                val spare = available - floorTotal
                val weightTotal = (ideal.sum() - floorTotal).coerceAtLeast(1)
                for (i in 0 until colCount) {
                    colWidths[i] = floor[i] +
                            (spare.toLong() * (ideal[i] - floor[i]) / weightTotal).toInt()
                }
            }
            // 取整余量补到余量最大的列，避免总和差几像素
            val leftover = available - colWidths.sum()
            if (leftover > 0) {
                var best = 0
                for (i in 1 until colCount) {
                    if (ideal[i] - colWidths[i] > ideal[best] - colWidths[best]) best = i
                }
                colWidths[best] += leftover
            }
        }

        // 表头
        table.addView(
            tableRow(
                b.header, header = true, widths = colWidths,
                dividerW = dividerW, singleLine = singleLine,
            )
        )

        // 数据行
        b.rows.forEach { row ->
            table.addView(View(context).apply {
                setBackgroundColor(colors.outlineVariant)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, context.dp(1).coerceAtLeast(1)
                )
            })
            table.addView(
                tableRow(
                    row, header = false, widths = colWidths,
                    dividerW = dividerW, singleLine = singleLine,
                )
            )
        }

        val tableW = colWidths.sum() + (colCount - 1) * dividerW
        val needScroll = tableW > available

        if (needScroll) {
            table.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            wrap.addView(HorizontalScrollView(context).apply {
                addView(table)
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                // 起点固定在左端：不会一进来就停在中间看不到前几列
                scrollTo(0, 0)
            })
        } else {
            table.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            wrap.addView(table)
        }
        return wrap
    }

    /**
     * 一行表格单元格。
     *
     * @param widths 各列固定宽度（px），由 buildTable 统一算好，
     *               保证同一列在每一行宽度一致 —— 这是「表格对齐」的关键。
     * @param dividerW 列间竖线宽度（px）。0 表示不画竖线。
     * @param singleLine true 时单元格强制单行不换行（配合横向滑动）。
     */
    private fun tableRow(
        cells: List<String>,
        header: Boolean,
        widths: IntArray,
        dividerW: Int = 0,
        singleLine: Boolean = true,
    ): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(if (header) colors.surfaceContainerHigh else Color.TRANSPARENT)
        }
        cells.forEachIndexed { idx, cell ->
            if (idx > 0 && dividerW > 0) {
                // 列间竖线：表格的「骨架」。
                //
                // 之前完全没有竖线，只有横线，三列以上的表格很难看出
                // 某一格到底属于哪一列 —— 用户要的「表格缺少竖线」就是这个。
                // 用 outlineVariant（与横线同色），保持克制的观感。
                row.addView(View(context).apply {
                    setBackgroundColor(colors.outlineVariant)
                    layoutParams = LinearLayout.LayoutParams(
                        dividerW,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                })
            }
            row.addView(TextView(context).apply {
                // 【关键】单元格必须走行内解析。
                //
                // 之前是 text = cell，直接塞纯文本，于是 `**+24.8%**` 这种
                // 加粗单元格会把星号原样显示出来 —— 用户截图里红圈那两处
                // `**+24.8%**`、`**大幅提升**` 就是这么来的。
                text = buildSpans(MarkdownParser.parseInline(cell))
                textSize = bodySizeSp - 2
                setTextColor(if (header) colors.primary else colors.onSurface)
                setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
                setTextIsSelectable(true)
                if (header) setTypeface(typeface, Typeface.BOLD)
                if (singleLine) {
                    // 单行模式：不折行，宽度已按整格内容算好
                    maxLines = 1
                    isSingleLine = false   // 允许横向溢出而不是省略号截断
                    ellipsize = null
                } else {
                    // 换行模式：正常折行
                    maxLines = Int.MAX_VALUE
                }
                layoutParams = LinearLayout.LayoutParams(
                    if (idx < widths.size) widths[idx] else context.dp(80),
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            })
        }
        return row
    }

    /** 行内 span 构建 */
    private fun buildSpans(spans: List<MdSpan>): CharSequence {
        val sb = SpannableStringBuilder()
        for (s in spans) {
            val start = sb.length
            when (s) {
                is MdSpan.Text -> sb.append(s.text)
                is MdSpan.Bold -> {
                    sb.append(s.text)
                    sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MdSpan.Italic -> {
                    sb.append(s.text)
                    sb.setSpan(StyleSpan(Typeface.ITALIC), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MdSpan.Strikethrough -> {
                    sb.append(s.text)
                    sb.setSpan(StrikethroughSpan(), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MdSpan.InlineCode -> {
                    // 行内代码：自绘圆角底色（见 [InlineCodeSpan]）。
                    //
                    // 历史：
                    //  · 最早用 TypefaceSpan("monospace") —— 等宽族不含中文字形，
                    //    逐字回退时宽度算错，整段变成白块；
                    //  · 改成 BackgroundColorSpan —— 字是能看见了，但那个 span
                    //    只按字形框铺一层直角实色，没有内边距，
                    //    于是色块会盖住后面的中文标点（（）、，只占半格），
                    //    在壁纸背景上就是一块突兀的补丁。
                    //
                    // 现在短代码交给 ReplacementSpan：自己量宽、留内边距、画圆角，
                    // 文字也用同一支 Paint 画，不会出现「铺了底色字却没跟上」。
                    //
                    // 【但长代码不能走 ReplacementSpan】
                    //
                    // ReplacementSpan 在排版眼里是「一个字」，TextView 不会在它内部换行。
                    // 实测一个超长 URL（一百多字符）会直接冲出右边界被裁掉，
                    // 后面紧跟的文字还会被挤到下一行 —— 边界用例截图里就是这样。
                    //
                    // 所以量一下：放得下就用胶囊，放不下就退回可换行的底色方案。
                    // 后者能正常折行，只是没有内边距与圆角 —— 对超长代码这是对的取舍，
                    // 显示完整信息比修饰更重要。
                    val start = sb.length
                    sb.append(s.code)
                    if (inlineCodeWidthPx(s.code) > maxInlineCodeW) {
                        sb.setSpan(
                            BackgroundColorSpan(colors.codeBg), start, sb.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                        sb.setSpan(
                            ForegroundColorSpan(colors.codeOn), start, sb.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    } else {
                        sb.setSpan(
                            InlineCodeSpan(
                                code = s.code,
                                bg = colors.codeBg,
                                fg = colors.codeOn,
                                radius = context.dp(WeilianTokens.Shape.XS.toInt()).toFloat() / 2f,
                                padH = context.dp(5).toFloat(),
                                padV = context.dp(1).toFloat(),
                            ),
                            start, sb.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    }
                }
                is MdSpan.Link -> {
                    sb.append(s.text)
                    sb.setSpan(object : ClickableSpan() {
                        override fun onClick(w: View) {
                            runCatching {
                                context.startActivity(android.content.Intent(
                                    android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse(s.url)
                                ))
                            }
                        }
                    }, start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(colors.primary), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MdSpan.Image -> {
                    sb.append("[图片] ${s.alt}")
                    sb.setSpan(ForegroundColorSpan(colors.onSurfaceVariant), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MdSpan.Math -> {
                    // 【14.6】行内公式：字号与正文一致，颜色跟随正文墨色（onSurface）；
                    // 之前用 codeOn，在亮色主题下和正文颜色不一致、暗色下又被 Paint 属性遮蔽成黑色。
                    sb.append(
                        Latex.render(
                            latex = s.formula,
                            color = colors.onSurface,
                            textSizeSp = bodySizeSp,
                            display = false,
                        )
                    )
                    sb.setSpan(
                        ForegroundColorSpan(colors.onSurface), start, sb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
            }
        }
        return sb
    }
}
