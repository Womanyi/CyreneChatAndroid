package chat.api.manyi.com.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import chat.api.manyi.com.R
import chat.api.manyi.com.core.file.AttachmentStore
import chat.api.manyi.com.core.md.IncrementalMarkdown
import chat.api.manyi.com.core.md.MarkdownParser
import chat.api.manyi.com.core.md.MarkdownRenderer
import chat.api.manyi.com.core.model.ChatMessage
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.core.model.Pricing
import chat.api.manyi.com.core.model.SearchSource
import chat.api.manyi.com.core.store.FeedbackStore
import chat.api.manyi.com.ui.design.WeilianMotion
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.component.*
import chat.api.manyi.com.ui.design.dp
import chat.api.manyi.com.ui.widget.MaxHeightScrollView

/**
 * 消息气泡构建器
 *
 * 版式参照 DeepSeek 官方与昔涟 3.8：
 *  - 用户消息：右侧主题色药丸
 *  - AI 消息：无气泡，正文直接排在背景上
 *  - AI 底部：操作行（复制/赞/踩/朗读/分享/重新生成）+ 右侧 token 与费用
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class MessageBubbleBuilder(
    private val context: Context,
    private val colors: WeilianTokens.Colors,
    private val fontSize: Float,
    private val onRegenerate: (ChatMessage) -> Unit = {},
    private val onSwitchVersion: (ChatMessage, Int) -> Unit = { _, _ -> },
    /** 朗读回调：传入要朗读的文本 */
    private val onSpeak: ((String) -> Unit)? = null,
    /** 查询某条消息是否正在朗读 */
    private val isSpeaking: ((String) -> Boolean)? = null,
    /** 反馈存储；为空时不显示赞/踩 */
    private val feedback: FeedbackStore? = null,
    /**
     * 上下文累计 token（全文会话）。
     *
     * 用量抽屉底部要显示「截止到本轮，上下文已占用 N%」，
     * 这个数只有 ChatActivity 知道，所以用回调取而不是让本类去读磁盘。
     */
    private val ctxTokensProvider: (() -> Int)? = null,
    /** 当前模型的上下文窗口 */
    private val ctxWindowProvider: (() -> Int)? = null,
) {

    companion object {
        /**
         * 思考过程正文 TextView 的 tag。
         *
         * 流式期间思考内容每帧都在长，如果整条思考块都重建，
         * 折叠状态和展开动画会被打断。ChatActivity 用这个 tag
         * 找到那个 TextView 原地改字，其余部分留着不动。
         */
        const val TAG_REASONING = "weilian.reasoning.body"

        /** 思考块标题（「思考过程 · 2.3 s」）的 tag，同样供流式原位更新 */
        const val TAG_REASONING_LABEL = "weilian.reasoning.label"

        /**
         * 联网来源行的 tag（13.5）。
         *
         * 流式期间来源到达时，ChatActivity 用这个 tag 找到当前气泡里的
         * 来源行原位替换，而不是整页 renderMessages 重建所有历史消息。
         */
        const val TAG_SOURCES = "weilian.sources"

        /** 思考块外框的 tag（13.7：整块淡入用） */
        const val TAG_REASONING_BOX = "weilian.reasoning.box"

        /**
         * 思考块标题文案。
         *
         * 抽成静态函数，是为了让 ChatActivity 在流式原位更新时
         * 能算出与这里完全一致的文案，不必重建整块。
         */
        fun reasoningLabelText(
            thinking: Boolean,
            expanded: Boolean,
            thinkingMs: Long,
            createdAt: Long,
            now: Long,
        ): String {
            val t = when {
                thinking -> "%.1f s".format((now - createdAt) / 1000.0)
                thinkingMs > 0 -> "%.1f s".format(thinkingMs / 1000.0)
                else -> ""
            }
            val base = if (expanded) "收起思考" else "思考过程"
            return if (t.isBlank()) base else "$base · $t"
        }
    }

    /**
     * 构建一条消息的完整视图。
     * @param streaming true 时走增量 Markdown 渲染：已闭合的块渲染成真实格式，
     *        未闭合的尾巴用纯文本 + 光标显示（清单第 10 项）
     * @param prevTime 上一条消息的时间戳。
     *        与当前相距超过 5 分钟时，在上面插一条居中的时间标签（微信式）。
     *        传 0 表示不显示时间。
     * @param incremental 流式增量渲染器。同一个流式消息必须复用同一个实例，
     *        它内部缓存了已渲染的块，只有最后一块会重建；
     *        传 null 时流式分支退回纯文本。
     */
    fun build(
        m: ChatMessage,
        streaming: Boolean = false,
        prevTime: Long = 0L,
        incremental: IncrementalMarkdown? = null,
        /**
         * 这条消息所属的工作区 id（12.1）。
         *
         * 交付文件卡片要凭它拼出真实路径才能打开 ——
         * 消息里只存相对路径，不存绝对路径（换设备/重装后绝对路径会变）。
         */
        workspaceId: String = chat.api.manyi.com.core.workspace.WorkspaceStore.DEFAULT_ID,
    ): View {
        val isUser = m.isUser
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (isUser) Gravity.END else Gravity.START
            setPadding(0, context.dp(6), 0, context.dp(6))
        }

        // ---- 时间标签（微信风格）----
        // 时间标签固定在整行中间，但绝不能改 row 自己的 gravity ——
        // 一旦被改成 START，用户消息的气泡也会跟着跑到左边。
        // 正确做法：时间标签自己带居中的 LayoutParams。
        val timeLabel = buildTimeLabel(m.createdAt, prevTime)
        if (timeLabel != null) {
            // buildTimeLabel 自己已经带了 MATCH_PARENT 的居中 LayoutParams，
            // 直接 addView 即可；这里不要再塞一份参数覆盖它。
            row.addView(timeLabel)
        }

        // 气泡最大宽度：不超过屏幕 76%，且留出边距
        val screenW = context.resources.displayMetrics.widthPixels
        val maxW = minOf(
            (screenW * 0.76f).toInt(),
            screenW - context.dp(64)
        ).coerceAtLeast(context.dp(160))

        // ---- 思考过程（可折叠，带耗时）----
        if (m.reasoning.isNotBlank()) {
            row.addView(buildReasoning(m, streaming))
        }

        // 流式思考阶段（有思考内容但还没正文）不显示正文
        //
        // 【关键】这里不能直接 return —— 必须把增量容器挂进行里，哪怕它是隐藏的。
        //
        // updateStreamingView 判断「能否原位更新」时，要求增量容器挂在当前行下面
        // （isAttachedUnder）。原先思考阶段直接返回、容器没有父视图，于是每一帧
        // 都被判成「不能原位更新」，走整行销毁重建的兜底路径：
        //
        //   removeViewAt(idx) + addView(newView, idx)   ← 每 60ms 一次
        //
        // 思考内容越长，这一行重排越贵；而且视图被换掉后 ScrollView 的滚动位置
        // 随之复位，用户看到的就是「思考内容连续跳动 + 严重卡顿」。
        //
        // 现在改成：思考阶段也把容器挂上（GONE，不显示「…」占位），
        // 正文一开始就原地变可见，全程只改文字、不重建行。
        if (streaming && m.content.isBlank() && m.reasoning.isNotBlank()) {
            val inc = incremental ?: return row
            val holder = inc.container
            holder.visibility = View.GONE
            holder.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            row.addView(holder)
            return row
        }

        // ---- 正文 ----
        val content = if (isUser) {
            buildUserBody(m, maxW)
        } else {
            buildAiBody(m, streaming, maxW, incremental)
        }
        row.addView(content)

        // ---- 交付文件（12.1）----
        // 放在正文之后、来源之前：这是用户最想看的东西，
        // 「模型给了我一个文件」比「它查了几个网页」重要得多。
        val hostAct = context as? android.app.Activity
        if (!isUser && hostAct != null && m.deliverables.isNotEmpty()) {
            m.deliverables.forEach { d ->
                row.addView(
                    DeliverableCard.build(
                        act = hostAct,
                        colors = WeilianTheme.colors(context),
                        workspaceId = workspaceId,
                        d = d,
                    )
                )
            }
        }

        // ---- 工具步骤（12.1，折叠态）----
        if (!isUser && !streaming && hostAct != null && m.toolSteps.isNotEmpty()) {
            row.addView(
                DeliverableCard.buildSteps(
                    act = hostAct,
                    colors = WeilianTheme.colors(context),
                    steps = m.toolSteps,
                )
            )
        }

        // ---- 联网搜索来源（单开一行）----
        if (!isUser && m.sources.isNotEmpty()) {
            row.addView(buildSourcesRow(m.sources))
        }

        // ---- 底部操作行 + 用量 ----
        if (!isUser && !streaming) {
            row.addView(buildFooter(m))
        }

        // ---- 多版本翻页：单独一行 ‹ N / M › ----
        // 原来只在正文右上角挂一个 28dp 角标，看不出还能翻页。
        // 现在放到操作行下方独立一行，左右箭头直接切版本。
        if (!isUser && !streaming && m.alternatives.size > 1) {
            row.addView(buildVersionPager(m))
        }

        // ---- 失败重试 ----
        if (!isUser && m.error) {
            row.addView(TextView(context).apply {
                text = "重试"
                textSize = WeilianTokens.Type.BODY
                gravity = Gravity.CENTER
                setTextColor(colors.onPrimary)
                setPadding(context.dp(18), context.dp(7), context.dp(18), context.dp(7))
                background = weilianBg(colors.primary, context.dp(16).toFloat())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = context.dp(6) }
                setOnClickListener { onRegenerate(m) }
            })
        }

        return row
    }

    /**
     * 联网搜索来源行。
     *
     * 默认只显示一行摘要：「🌐 搜索到 3 个网页」，
     * 点击展开看具体条目；每条可点开 WebView 阅读原文，长按复制链接。
     */
    fun buildSourcesRow(sources: List<SearchSource>): View {
        val col = LinearLayout(context).apply {
            tag = TAG_SOURCES
            orientation = LinearLayout.VERTICAL
            background = weilianBg(colors.surfaceContainer.alpha(0.55f), context.dp(10).toFloat())
            setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = context.dp(6)
                bottomMargin = context.dp(2)
            }
        }

        // ---- 标题行（可点击展开）----
        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(TextView(context).apply {
            text = "搜索到 ${sources.size} 个网页"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.primary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val arrow = TextView(context).apply {
            text = "展开"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
        }
        head.addView(arrow)
        col.addView(head)

        // ---- 明细（默认收起）----
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, context.dp(6), 0, 0)
        }

        sources.forEachIndexed { idx, s ->
            val item = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(2), context.dp(5), context.dp(2), context.dp(5))
                // 点击 → 弹出操作菜单（应用内打开 / 浏览器打开 / 复制链接）
                setOnClickListener { showSourceMenu(s) }
                // 长按 → 直接复制链接（保留快捷路径）
                setOnLongClickListener {
                    copyToClipboard(s.url.ifBlank { s.title }, "已复制链接")
                    true
                }
            }

            // 序号
            item.addView(TextView(context).apply {
                text = "${idx + 1}"
                textSize = 10f
                gravity = Gravity.CENTER
                setTextColor(colors.onPrimary)
                background = weilianBg(colors.primary.alpha(0.75f), context.dp(8).toFloat())
                layoutParams = LinearLayout.LayoutParams(context.dp(15), context.dp(15)).apply {
                    marginEnd = context.dp(7)
                }
            })

            // 标题 + 站点/时间
            val info = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            info.addView(TextView(context).apply {
                text = s.title.ifBlank { s.url }
                textSize = 11.5f
                setTextColor(colors.onSurface)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })

            val sub = buildString {
                if (s.siteName.isNotBlank()) append(s.siteName)
                if (s.publishedAt.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(s.publishedAt.take(10))
                }
                if (isEmpty()) append(s.url.take(40))
            }
            if (sub.isNotBlank()) {
                info.addView(TextView(context).apply {
                    text = sub
                    textSize = 10f
                    setTextColor(colors.onSurfaceVariant.alpha(0.75f))
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, context.dp(1), 0, 0)
                })
            }
            item.addView(info)

            list.addView(item)
        }

        col.addView(list)

        // 展开 / 收起
        head.setOnClickListener {
            val show = list.visibility != View.VISIBLE
            list.visibility = if (show) View.VISIBLE else View.GONE
            arrow.text = if (show) "收起" else "展开"
        }

        return col
    }

    /** 用内置 WebView 打开来源页面 */
    private fun openInWebView(url: String, title: String) {
        runCatching {
            val i = android.content.Intent(context, SourceViewerActivity::class.java).apply {
                putExtra(SourceViewerActivity.EXTRA_URL, url)
                putExtra(SourceViewerActivity.EXTRA_TITLE, title)
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(i)
        }.onFailure {
            // 兜底走系统浏览器
            runCatching {
                context.startActivity(android.content.Intent(
                    android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)
                ))
            }
        }
    }

    /**
     * 微信式时间标签。
     *
     * 只有与上一条消息相隔超过 5 分钟才显示，
     * 避免每句话都挂一个时间，把界面弄得很吵。
     *
     * 格式规则：
     *  · 今天        → 14:23
     *  · 昨天        → 昨天 14:23
     *  · 本周内      → 周三 14:23
     *  · 更早        → 3月5日 14:23
     */
    private fun buildTimeLabel(ts: Long, prevTs: Long): View? {
        if (ts <= 0) return null
        // prevTs < 0 表示「强制不显示」（流式刷新时用）
        if (prevTs < 0) return null
        // 与上一条间隔不足 5 分钟就不显示
        if (prevTs > 0 && ts - prevTs < 5 * 60 * 1000L) return null

        val text = fmtChatTime(ts)

        // 居中的胶囊：整体占满宽度，内部文字居中
        val wrap = android.widget.FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = context.dp(4)
                bottomMargin = context.dp(6)
            }
        }
        wrap.addView(TextView(context).apply {
            this.text = text
            textSize = 11f
            setTextColor(colors.onSurfaceVariant.alpha(0.75f))
            gravity = Gravity.CENTER
            setPadding(context.dp(10), context.dp(3), context.dp(10), context.dp(3))
            background = weilianBg(colors.surfaceContainerHigh.alpha(0.7f), context.dp(10).toFloat())
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER }
        })
        return wrap
    }

    /** 时间格式化（与微信一致，精确到分钟） */
    private fun fmtChatTime(ts: Long): String {
        val now = java.util.Calendar.getInstance()
        val t = java.util.Calendar.getInstance().apply { timeInMillis = ts }

        val hm = "%02d:%02d".format(
            t.get(java.util.Calendar.HOUR_OF_DAY),
            t.get(java.util.Calendar.MINUTE)
        )

        // 同一天
        if (now.get(java.util.Calendar.YEAR) == t.get(java.util.Calendar.YEAR) &&
            now.get(java.util.Calendar.DAY_OF_YEAR) == t.get(java.util.Calendar.DAY_OF_YEAR)
        ) {
            return hm
        }

        // 昨天
        val yesterday = java.util.Calendar.getInstance().apply {
            add(java.util.Calendar.DAY_OF_YEAR, -1)
        }
        if (yesterday.get(java.util.Calendar.YEAR) == t.get(java.util.Calendar.YEAR) &&
            yesterday.get(java.util.Calendar.DAY_OF_YEAR) == t.get(java.util.Calendar.DAY_OF_YEAR)
        ) {
            return "昨天 $hm"
        }

        // 七天内显示星期
        val diffDays = ((now.timeInMillis - ts) / 86_400_000L).toInt()
        if (diffDays in 1..6) {
            val names = arrayOf("周日", "周一", "周二", "周三", "周四", "周五", "周六")
            return "${names[t.get(java.util.Calendar.DAY_OF_WEEK) - 1]} $hm"
        }

        // 更早：同年省掉年份
        val md = "${t.get(java.util.Calendar.MONTH) + 1}月${t.get(java.util.Calendar.DAY_OF_MONTH)}日"
        return if (now.get(java.util.Calendar.YEAR) == t.get(java.util.Calendar.YEAR)) {
            "$md $hm"
        } else {
            "${t.get(java.util.Calendar.YEAR)}年$md $hm"
        }
    }

    /** 用户消息：右侧主题色药丸，宽度随内容自适应 */
    /**
     * 用户消息：气泡左侧挂一个复制键。
     *
     * 位置上就是截图里红圈处——气泡左边、垂直居中，和气泡同属一行。
     * 功能是复制**这一条消息**的内容（也就是右边气泡里的文字），
     * 不是复制输入框。
     *
     * 为什么放在外面而不是塞进气泡里：
     *   · 气泡是主题色实心块，里面塞图标会破坏文字留白；
     *   · 用户消息右对齐，图标挂在左侧不会撑宽气泡；
     *   · 与 AI 消息底部操作行保持一致的「图标在气泡外」的语感。
     *
     * 长按气泡本身仍可选中文字，两个入口互不干扰。
     */
    private fun buildUserBody(m: ChatMessage, maxW: Int): View {
        // 气泡本体：保持原样（圆角 16、主题色、可选中）
        val bubble = TextView(context).apply {
            text = m.content
            textSize = fontSize
            setTextColor(colors.onPrimary)
            setLineSpacing(0f, WeilianTokens.Type.LINE_BODY)
            setTextIsSelectable(true)
            background = weilianBg(colors.primary, context.dp(16).toFloat())
            setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
            // 关键：wrap_content + maxWidth，短消息不撑满整行
            maxWidth = maxW
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // 图片：用户发出去的东西必须在气泡里看得见，
        // 否则他会怀疑「到底发没发出去」——这正是清单第 4 项的由来。
        val images = m.attachments.filter { it.isImage }
        val files = m.attachments.filter { !it.isImage }

        // 纯图片、无文字：直接给图片，不套透明气泡
        val hasText = m.content.isNotBlank()

        // 复制键：只在有可复制内容时出现（空消息/纯图片消息不挂）
        val copyIcon = if (hasText) buildCopyIcon(m, maxW) else null

        // 没有附件：完全走老路径，避免影响既有样式
        if (images.isEmpty() && files.isEmpty()) {
            if (copyIcon == null) return bubble
            return LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM or Gravity.END
                addView(bubble)
                addView(copyIcon)
            }
        }

        // 有附件：竖排（图片 → 文件标签 → 文字）
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        if (images.isNotEmpty()) {
            column.addView(buildBubbleImages(images, maxW, copyIcon != null))
        }
        if (files.isNotEmpty()) {
            column.addView(buildBubbleFileTags(files, maxW))
        }

        if (hasText) {
            bubble.maxWidth = (maxW - if (copyIcon != null) context.dp(38) else 0)
                .coerceAtLeast(context.dp(120))
            column.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM or Gravity.END
                setPadding(0, context.dp(6), 0, 0)
                addView(bubble)
                copyIcon?.let { addView(it) }
            })
        } else if (copyIcon != null) {
            // 只有附件、没文字：复制键挂在附件列下方，保持操作一致
            column.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, context.dp(2), 0, 0)
                addView(copyIcon)
            })
        }

        return column
    }

    /** 用户消息里的复制键（原逻辑抽出，样式不变） */
    private fun buildCopyIcon(m: ChatMessage, maxW: Int): android.widget.ImageView {
        // 图标本身占宽 34dp + 右外边距 4dp。气泡的 maxWidth 必须让出这部分，
        // 否则「图标 + 气泡」合起来会超过父行宽度，长消息会被裁掉右边一点。
        return android.widget.ImageView(context).apply {
            setImageResource(R.drawable.ic_copy)
            setColorFilter(colors.onSurfaceVariant)
            setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
            background = rippleBg(
                context,
                weilianBg(0, context.dp(17).toFloat()),
                colors.ripple
            )
            layoutParams = LinearLayout.LayoutParams(context.dp(34), context.dp(34))
                .apply { marginEnd = context.dp(4) }
            contentDescription = "复制这条消息"
            setOnClickListener { v ->
                WeilianMotion.pressBounce(v)
                copyToClipboard(m.content, "已复制这条消息")
            }
            // 长按：把纯文本（去掉 Markdown 记号）复制走，
            // 粘到别处时不会带一堆 * 和 #。
            setOnLongClickListener {
                val plain = MarkdownParser.toPlainText(m.content)
                copyToClipboard(plain, "已复制纯文本")
                true
            }
        }
    }

    /**
     * 气泡里的图片缩略图。
     *
     * 从 [AttachmentStore] 按 fileId 把 base64 读回来 —— 会话 JSON 里
     * 只存文件名（一张图 300KB+，全塞进 JSON 会让会话文件爆掉）。
     *
     * 读不到文件时显示一个「图片已失效」的占位块，而不是留白：
     * 用户需要知道是自己清理了数据，而不是应用出了 bug。
     */
    private fun buildBubbleImages(
        images: List<chat.api.manyi.com.core.model.Attachment>,
        maxW: Int,
        reserveIcon: Boolean,
    ): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        // 一屏最多摆 3 张，多了换行会太散；横向排布更接近聊天软件的观感
        val shown = images.take(3)
        val side = ((maxW - context.dp(8) * (shown.size - 1)) / shown.size.coerceAtLeast(1))
            .coerceAtMost(context.dp(180))
            .coerceAtLeast(context.dp(72))

        shown.forEachIndexed { idx, att ->
            val b64 = att.base64.ifBlank {
                if (att.fileId.isNotBlank()) AttachmentStore.load(context, att.fileId) else null
            }.orEmpty()

            val thumb = android.widget.ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(side, side).apply {
                    if (idx > 0) marginStart = context.dp(6)
                }
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                background = weilianBg(colors.surfaceContainerHigh, context.dp(12).toFloat())
                clipToOutline = true
                contentDescription = att.name.ifBlank { "图片" }
            }

            if (b64.isNotBlank()) {
                runCatching {
                    val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                    val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bmp != null) thumb.setImageBitmap(bmp)
                }
            } else {
                // 文件被清理或解码失败：给一个明确的占位
                thumb.setImageResource(R.drawable.ic_image)
                thumb.setColorFilter(colors.onSurfaceVariant)
                thumb.scaleType = android.widget.ImageView.ScaleType.CENTER
                thumb.setPadding(context.dp(20), context.dp(20), context.dp(20), context.dp(20))
            }

            row.addView(thumb)
        }

        // 超过 3 张：右下角标一个 +N
        if (images.size > shown.size) {
            row.addView(TextView(context).apply {
                text = "+${images.size - shown.size}"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(context.dp(30), context.dp(30))
                    .apply { marginStart = context.dp(4) }
            })
        }
        return row
    }

    /**
     * 气泡里的非图片文件：只显示名字标签。
     *
     * 文件正文已经拼进 `content` 一起发给模型了（见 ChatActivity 的
     * consumeAttachments），这里只负责让用户确认「我确实附了它」。
     */
    private fun buildBubbleFileTags(
        files: List<chat.api.manyi.com.core.model.Attachment>,
        maxW: Int,
    ): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, context.dp(4), 0, 0)
        }
        files.take(2).forEach { att ->
            row.addView(TextView(context).apply {
                text = att.name.take(18)
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                background = weilianBg(colors.surfaceContainerHigh, context.dp(8).toFloat())
                setPadding(context.dp(10), context.dp(5), context.dp(10), context.dp(5))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = context.dp(6) }
            })
        }
        if (files.size > 2) {
            row.addView(TextView(context).apply {
                text = "+${files.size - 2}"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant)
                setPadding(context.dp(6), context.dp(5), 0, context.dp(5))
            })
        }
        return row
    }

    /**
     * AI 正文：无气泡，直接排在背景上。
     *
     * 流式期间走 [IncrementalMarkdown]：已闭合的代码块 / 表格 / 公式
     * 立刻成形成真实格式，只有未闭合的尾巴是纯文本，
     * 所以格式是「边吐边成」，而不是等结束才一次性变过来。
     */
    private fun buildAiBody(
        m: ChatMessage,
        streaming: Boolean,
        maxW: Int,
        incremental: IncrementalMarkdown? = null,
    ): View {
        if (m.content.isBlank()) {
            return TextView(context).apply {
                text = "…"
                textSize = fontSize
                setTextColor(colors.onSurfaceVariant)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
        }

        if (streaming) {
            val inc = incremental
            if (inc != null) {
                inc.update(m.content, streaming = true)
                // 容器可能刚被从 FrameLayout 里摘下来，参数类型要复位成线性的，
                // 否则 addView 时宽度会退回 wrap_content，正文就缩成一条
                inc.container.layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                // 思考阶段它是 GONE 的（见 build 里的说明），正文一到就得显出来
                inc.container.visibility = View.VISIBLE
                return inc.container
            }
            // 没有增量渲染器时退回纯文本，行为与旧版一致，绝不会崩
            return TextView(context).apply {
                text = m.content
                textSize = fontSize
                setTextColor(colors.onSurface)
                setLineSpacing(0f, WeilianTokens.Type.LINE_BODY)
                setPadding(0, context.dp(2), 0, context.dp(2))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
        }

        // 结束：完整 Markdown 渲染（无气泡底色）
        val renderer = MarkdownRenderer(context, colors, fontSize)
        return renderer.render(m.content).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    /**
     * 思考过程条
     * - 思考中：自动展开，标题显示实时耗时
     * - 完成后：自动收起，标题保留最终耗时（1 位小数）
     *
     * 配色走 tokens 的 reasonBg / reasonOn（清单第 35 项）：
     * 此前借用 surfaceContainer + onSurfaceVariant，
     * 暗色下和正文糊在一起，引用/思考这类「次级内容」应有自己的底色。
     */
    private fun buildReasoning(m: ChatMessage, streaming: Boolean = false): View {
        val thinking = streaming && m.content.isBlank()
        val wrap = LinearLayout(context).apply {
            tag = TAG_REASONING_BOX
            orientation = LinearLayout.VERTICAL
            background = weilianBg(
                colors.reasonBg,
                context.dp(WeilianTokens.Shape.SM.toInt()).toFloat()
            )
            setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(8))
        }

        var expanded = thinking

        val content = TextView(context).apply {
            text = m.reasoning
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.reasonOn)
            setLineSpacing(0f, WeilianTokens.Type.LINE_BODY)
            setPadding(0, context.dp(4), 0, 0)
            visibility = if (expanded) View.VISIBLE else View.GONE
            tag = TAG_REASONING
        }

        // 思考内容不能无限长高。
        //
        // 之前思考块是裸 TextView，长思考时会一路把整行顶上去：
        // 屏幕只剩思考、正文和输入框都被挤出可视区，
        // 而且每帧都要重新测量一个越来越高的 View —— 越写越卡，
        // 滚动位置还因为内容变高被反复顶动，看起来就是「连续跳动」。
        //
        // 这里套一层带高度上限的 ScrollView（约 40% 屏高）：
        //  · 高度到此为止，正文和输入框位置稳定；
        //  · 排版只算可视区内的行，长思考不再拖慢帧率；
        //  · 内容超出时内部自己滚到最新一行。
        val maxReasonH = (context.resources.displayMetrics.heightPixels * 0.40f).toInt()
        val reasonBox = MaxHeightScrollView(context, maxReasonH).apply {
            visibility = if (expanded) View.VISIBLE else View.GONE
            addView(content)
        }

        val toggle = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val chevron = android.widget.ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_up)
            setColorFilter(colors.primary)
            rotation = if (expanded) 0f else 180f
            layoutParams = LinearLayout.LayoutParams(context.dp(15), context.dp(15))
        }
        toggle.addView(chevron)

        val label = TextView(context).apply {
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.primary)
            setPadding(context.dp(4), 0, 0, 0)
            tag = TAG_REASONING_LABEL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        toggle.addView(label)

        fun refreshLabel() {
            label.text = reasoningLabelText(
                thinking = thinking,
                expanded = expanded,
                thinkingMs = m.thinkingMs,
                createdAt = m.createdAt,
                now = System.currentTimeMillis(),
            )
        }
        refreshLabel()

        toggle.setOnClickListener {
            expanded = !expanded
            content.visibility = if (expanded) View.VISIBLE else View.GONE
            reasonBox.visibility = if (expanded) View.VISIBLE else View.GONE
            chevron.animate().rotation(if (expanded) 0f else 180f)
                .setDuration(WeilianTokens.Motion.FAST.toLong()).start()
            refreshLabel()
        }

        wrap.addView(toggle)
        wrap.addView(reasonBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        // 思考还在写的时候，内部跟着滚到最后一行
        if (thinking) {
            content.post { reasonBox.fullScroll(View.FOCUS_DOWN) }
        }

        wrap.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.dp(8) }
        return wrap
    }

    /**
     * 把正文包进 FrameLayout，右上角叠一枚版本角标（清单第 7 项）。
     *
     * 不再在消息下方排一行 `‹ 1/3 ›`：那行既占高度、又容易误触。
     * 角标 28×28dp、圆角走 XS 档，点开是完整的版本历史面板。
     *
     * 角标是浮在正文上的，所以给正文留一条右侧留白，
     * 免得第一行最后几个字被角标压住看不见。
     */
    private fun wrapWithVersionBadge(body: View, m: ChatMessage): View {
        val reserve = context.dp(34)
        body.setPadding(
            body.paddingLeft,
            body.paddingTop,
            maxOf(body.paddingRight, reserve),
            body.paddingBottom,
        )

        val box = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        box.addView(body, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        box.addView(buildVersionBadge(m), FrameLayout.LayoutParams(
            context.dp(28), context.dp(28)
        ).apply {
            gravity = Gravity.TOP or Gravity.END
        })
        return box
    }

    /**
     * 右上角版本角标：当前版本号 + 点击弹出版本历史。
     * 只有 alternatives.size > 1 时由调用方决定是否展示。
     */
    private fun buildVersionBadge(m: ChatMessage): View {
        val badge = TextView(context).apply {
            // 显示当前版本号（1 基）
            text = "${m.activeVersion + 1}"
            textSize = WeilianTokens.Type.LABEL
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextColor(colors.onPrimaryContainer)
            background = rippleBg(
                context,
                weilianBg(
                    colors.primaryContainer,
                    context.dp(WeilianTokens.Shape.XS.toInt()).toFloat()
                ),
                colors.ripple
            )
            contentDescription = "查看版本历史，共 ${m.alternatives.size} 版"
            setOnClickListener { v ->
                WeilianMotion.pressBounce(v) { showVersionPanel(m) }
            }
        }
        return badge
    }

    /**
     * 版本翻页控件：`‹  3 / 5  ›`
     *
     * 单独占一行，居中显示。
     *  · 点 ‹ / › 切上一版 / 下一版
     *  · 点中间「3 / 5」打开完整版本列表（能看每版的预览与时间）
     *
     * 只在 alternatives.size > 1 时出现，所以单版本回答不会多出一行。
     */
    private fun buildVersionPager(m: ChatMessage): View {
        val total = m.alternatives.size
        val cur = (m.activeVersion + 1).coerceIn(1, total)

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(4) }
        }

        fun arrow(symbol: String, enabled: Boolean, onClick: () -> Unit): View =
            TextView(context).apply {
                text = symbol
                textSize = 15f
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextColor(
                    if (enabled) colors.onSurfaceVariant
                    else colors.onSurfaceVariant.alpha(0.3f)
                )
                layoutParams = LinearLayout.LayoutParams(context.dp(30), context.dp(28))
                background = rippleBg(
                    context, weilianBg(0, context.dp(14).toFloat()), colors.ripple
                )
                isEnabled = enabled
                setOnClickListener { if (enabled) onClick() }
            }

        // 循环切换：第 1 版再往前回到最后一版，反之亦然。
        // 比「到头就灰掉」更好用 —— 用户不用记住自己在第几版。
        row.addView(arrow("‹", total > 1) {
            val next = (m.activeVersion - 1 + total) % total
            onSwitchVersion(m, next)
        })

        row.addView(TextView(context).apply {
            text = "$cur / $total"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.primary)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(context.dp(6), 0, context.dp(6), 0)
            // 点中间打开完整列表
            setOnClickListener { showVersionPanel(m) }
        })

        row.addView(arrow("›", total > 1) {
            val next = (m.activeVersion + 1) % total
            onSwitchVersion(m, next)
        })

        return row
    }

    /**
     * 打开「本轮用量」抽屉。
     *
     * 单轮数据全部来自这条消息自身（prompt/completion/cached），
     * 不是整段会话的累计值 —— 用户问的是「这一条花了多少」。
     */
    private fun showUsage(m: ChatMessage) {
        val activity = context as? android.app.Activity ?: return
        if (activity.isFinishing || activity.isDestroyed) return

        // 上下文累计用量：优先用外部传进来的（ChatActivity 知道全局），
        // 拿不到就用这条消息自身的输入 token 兜底。
        val used = ctxTokensProvider?.invoke() ?: m.promptTokens
        val window = ctxWindowProvider?.invoke() ?: 128_000

        chat.api.manyi.com.ui.settings.UsageSheet.show(
            activity = activity,
            m = m,
            presetId = m.presetId.ifBlank { "deepseek" },
            ctxUsed = used,
            ctxWindow = window,
        )
    }

    /**
     * 版本历史面板：每项「第 N 版 · 前 60 字预览 · 时间」，当前版本打勾。
     *
     * 必须拿到 Activity 才能弹 Dialog；构造参数只给了 Context，
     * 这里 as? Activity 兜一层，拿不到就静默跳过（比如预览环境）。
     */
    private fun showVersionPanel(m: ChatMessage) {
        val activity = context as? android.app.Activity ?: return
        if (activity.isFinishing || activity.isDestroyed) return

        val items = m.alternatives.mapIndexed { idx, v ->
            WeilianSheetDialog.Item(
                title = "第 ${idx + 1} 版 · ${previewOf(v.content)}",
                subtitle = fmtVersionTime(v.createdAt),
                checked = idx == m.activeVersion,
                trailing = if (v.model.isNotBlank()) v.model else "",
                onClick = { onSwitchVersion(m, idx) },
            )
        }
        WeilianSheetDialog.showSheet(
            activity = activity,
            title = "版本历史",
            items = items,
        )
    }

    /** 版本预览：压掉换行与多余空白，截前 60 字 */
    private fun previewOf(content: String): String {
        val flat = content.replace(Regex("\\s+"), " ").trim()
        if (flat.isEmpty()) return "（空）"
        return if (flat.length > 60) flat.take(60) + "…" else flat
    }

    /** 版本时间：当天只给时分，其余带日期 */
    private fun fmtVersionTime(ts: Long): String {
        if (ts <= 0L) return ""
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = ts }
        val hm = "%02d:%02d".format(
            cal.get(java.util.Calendar.HOUR_OF_DAY),
            cal.get(java.util.Calendar.MINUTE)
        )
        val now = java.util.Calendar.getInstance()
        val sameDay = now.get(java.util.Calendar.YEAR) == cal.get(java.util.Calendar.YEAR) &&
                now.get(java.util.Calendar.DAY_OF_YEAR) == cal.get(java.util.Calendar.DAY_OF_YEAR)
        return if (sameDay) {
            hm
        } else {
            "${cal.get(java.util.Calendar.MONTH) + 1}月${cal.get(java.util.Calendar.DAY_OF_MONTH)}日 $hm"
        }
    }

    /**
     * 底部一行：左侧操作图标，右侧 token 数量 + 费用（两行）。
     * 版式与截图一致。
     */
    private fun buildFooter(m: ChatMessage): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(6), 0, 0)
        }

        // ---- 左：操作图标 ----
        row.addView(mkActionIcon(R.drawable.ic_copy) { copyToClipboard(m.content) })

        // 赞 / 踩
        if (feedback != null) {
            val cur = feedback.get(m.id)
            row.addView(mkActionIcon(
                R.drawable.ic_thumb_up,
                active = cur == FeedbackStore.UP
            ) {
                feedback.toggle(m.id, FeedbackStore.UP)
                rebuildInPlace(m)
            })
            row.addView(mkActionIcon(
                R.drawable.ic_thumb_down,
                active = cur == FeedbackStore.DOWN
            ) {
                feedback.toggle(m.id, FeedbackStore.DOWN)
                rebuildInPlace(m)
            })
        }

        // 朗读
        if (onSpeak != null) {
            val speakingNow = isSpeaking?.invoke(m.id) == true
            row.addView(mkActionIcon(
                if (speakingNow) R.drawable.ic_stop else R.drawable.ic_speak
            ) { onSpeak.invoke(m.content) })
        }

        row.addView(mkActionIcon(R.drawable.ic_share) { shareMessage(m) })

        // 用量明细：点开「本轮用量」抽屉（版式对齐官方口径）。
        // 长按同样打开 —— 这个图标容易被当成「历史记录」，
        // 两个动作指向同一处，减少困惑。
        row.addView(mkActionIcon(R.drawable.ic_database) { showUsage(m) })

        row.addView(mkActionIcon(R.drawable.ic_regenerate) { onRegenerate(m) })

        // ---- 右：token + 费用 ----
        val stats = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val tokLine = buildString {
            if (m.promptTokens > 0 || m.completionTokens > 0) {
                append(fmtTok(m.promptTokens + m.completionTokens))
                append(" tokens")
            }
        }
        if (tokLine.isNotBlank()) {
            stats.addView(TextView(context).apply {
                text = tokLine
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant.alpha(0.85f))
                gravity = Gravity.END
                setPadding(0, context.dp(1), 0, context.dp(1))
            })
        }

        val cost = costOf(m)
        if (cost > 0) {
            stats.addView(TextView(context).apply {
                text = fmtCost(cost, m.presetId)
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant.alpha(0.85f))
                gravity = Gravity.END
                setPadding(0, context.dp(1), 0, context.dp(1))
            })
        }

        row.addView(stats)
        return row
    }

    /** 点击赞/踩后就地重建这一块，避免整页刷新 */
    private fun rebuildInPlace(m: ChatMessage) {
        val parent = (context as? android.app.Activity) ?: return
        // 通过 Activity 的公开方法重建，避免持有会话引用
        if (parent is ChatActivity) {
            parent.refreshMessages()
        }
    }

    /**
     * 图标操作按钮。
     * @param active 已选中（赞/踩点亮）时用主题色
     */
    private fun mkActionIcon(
        iconRes: Int,
        rotateDeg: Float = 0f,
        active: Boolean = false,
        onClick: () -> Unit,
    ): View = android.widget.ImageView(context).apply {
        setImageResource(iconRes)
        rotation = rotateDeg
        setColorFilter(if (active) colors.primary else colors.onSurfaceVariant)
        setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
        layoutParams = LinearLayout.LayoutParams(context.dp(34), context.dp(34))
            .apply { marginEnd = context.dp(2) }
        background = rippleBg(
            context,
            weilianBg(0, context.dp(17).toFloat()),
            colors.ripple
        )
        setOnClickListener { v ->
            WeilianMotion.pressBounce(v)
            onClick()
        }
    }

    /** 计算单条消息费用 */
    private fun costOf(m: ChatMessage): Double {
        if (m.promptTokens <= 0 && m.completionTokens <= 0) return 0.0
        return runCatching {
            Pricing.estimate(
                presetId = m.presetId,
                modelId = m.model,
                inputMiss = (m.promptTokens - m.cachedTokens).coerceAtLeast(0),
                inputHit = m.cachedTokens,
                output = m.completionTokens,
            ).total
        }.getOrDefault(0.0)
    }

    private fun fmtCost(v: Double, presetId: String): String {
        val sym = if (presetId in setOf("openai", "minimax")) "$" else "¥"
        return if (v >= 0.01) "%s%.4f".format(sym, v) else "%s%.6f".format(sym, v)
    }

    private fun fmtTok(n: Int): String = when {
        n >= 1_000_000 -> "%.1fM".format(n / 1_000_000.0)
        n >= 1000 -> "%.1fK".format(n / 1000.0)
        else -> n.toString()
    }

    /**
     * 搜索来源的操作菜单。
     *
     * 原来点一条来源只能进应用内 WebView，想用系统浏览器打开、
     * 或者只想把链接拷走都没有入口 —— 只能长按碰运气。
     * 现在点一下就给出三个明确动作。
     */
    private fun showSourceMenu(s: SearchSource) {
        val activity = context as? android.app.Activity
        val url = s.url
        if (url.isBlank()) {
            // 没有 URL 的来源（少数接口只给标题）只能复制文字
            copyToClipboard(s.title, "已复制标题")
            return
        }
        if (activity == null) {
            openInWebView(url, s.title)
            return
        }

        val items = ArrayList<WeilianSheetDialog.Item>()

        items.add(WeilianSheetDialog.Item(
            title = "在浏览器打开",
            subtitle = url.take(60),
        ) { openInBrowser(url) })

        items.add(WeilianSheetDialog.Item(
            title = "在应用内打开",
            subtitle = "不离开应用，适合快速浏览",
        ) { openInWebView(url, s.title) })

        items.add(WeilianSheetDialog.Item(
            title = "复制链接",
            subtitle = "拷到剪贴板，可粘到别处",
        ) { copyToClipboard(url, "已复制链接") })

        items.add(WeilianSheetDialog.Item(
            title = "复制标题与链接",
            subtitle = s.title.ifBlank { url }.take(50),
        ) { copyToClipboard("${s.title}\n$url".trim(), "已复制标题与链接") })

        WeilianSheetDialog.showSheet(
            activity,
            title = s.title.ifBlank { "网页来源" },
            items = items,
        )
    }

    /**
     * 用系统浏览器打开。
     *
     * 不强绑某一个浏览器：交给系统选的 chooser，
     * 用户装了多个浏览器时能自己挑。
     */
    private fun openInBrowser(url: String) {
        val i = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
        runCatching {
            context.startActivity(Intent.createChooser(i, "选择浏览器"))
        }.onFailure {
            // 设备完全没有浏览器时给一句可读提示，而不是静默失败
            WeilianToast.warn(context, "没有可用的浏览器")
        }
    }

    /**
     * 复制到剪贴板。
     *
     * @param toast 完成提示，默认「已复制」
     */
    private fun copyToClipboard(text: String, toast: String = "已复制") {
        if (text.isBlank()) {
            WeilianToast.warn(context, "没有可复制的内容")
            return
        }
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("message", text))
        WeilianToast.show(context, toast)
    }

    /**
     * 分享 / 导出这条回答。
     *
     * 【13.0】从「只能发纯文本」升级成「可以存成各种格式」。
     *
     * 选择面板里列出：md / html / docx / xlsx / pptx / py / cpp / java / js / kt / txt。
     * 代码类只抽代码块（用户要的是能跑的程序，不是带解释的长文），
     * Office 三种生成真文档，html 自带样式能直接双击打开。
     */
    private fun shareMessage(m: ChatMessage) {
        val act = context as? android.app.Activity
        if (act == null) {
            // 拿不到 Activity 时退回纯文本分享，至少不会什么都不发生
            val plain = MarkdownParser.toPlainText(m.content)
            runCatching {
                context.startActivity(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, plain)
                        }, "分享回答"
                    )
                )
            }
            return
        }

        val colors = WeilianTheme.colors(context)
        val items = chat.api.manyi.com.core.export.QuickExporter.FORMATS.map { (fmt, label) ->
            WeilianSheetDialog.Item(
                title = label,
                subtitle = ".$fmt",
                icon = R.drawable.ic_export_folder,
            ) {
                exportAs(act, colors, m, fmt)
            }
        }
        // 先给一条「纯文本分享」，有些场景对方就是要一条消息而不是文件
        val all = listOf(
            WeilianSheetDialog.Item(
                title = "纯文本分享",
                subtitle = "直接发出去，不生成文件",
                icon = R.drawable.ic_share,
            ) {
                val plain = MarkdownParser.toPlainText(m.content)
                runCatching {
                    act.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, plain)
                            }, "分享回答"
                        )
                    )
                }
            }
        ) + items

        WeilianSheetDialog.showSheet(activity = act, title = "导出为…", items = all)
    }

    /** 生成文件并交给系统分享 */
    private fun exportAs(
        act: android.app.Activity,
        colors: WeilianTokens.Colors,
        m: ChatMessage,
        format: String,
    ) {
        Thread {
            val file = chat.api.manyi.com.core.export.QuickExporter.build(
                context = act,
                markdown = m.content,
                format = format,
                baseName = "回答_" + formatTimeShort(m.createdAt),
            )
            act.runOnUiThread {
                if (file == null) {
                    WeilianToast.warn(act, "导出失败，这个格式可能不被支持")
                    return@runOnUiThread
                }
                runCatching {
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        act,
                        "${act.packageName}.fileprovider",
                        file,
                    )
                    val mime = when (format) {
                        "html" -> "text/html"
                        "md", "txt", "py", "cpp", "java", "js", "kt" -> "text/plain"
                        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                        else -> "*/*"
                    }
                    val i = Intent(Intent.ACTION_SEND).apply {
                        type = mime
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    act.startActivity(
                        Intent.createChooser(i, "导出 ${file.name}")
                    )
                    WeilianToast.ok(act, "已生成 ${file.name}")
                }.onFailure {
                    WeilianToast.warn(act, "分享失败：${it.message?.take(40)}")
                }
            }
        }.start()
    }

    /** 短时间戳，给文件名用 */
    private fun formatTimeShort(ts: Long): String =
        java.text.SimpleDateFormat("MMdd_HHmm", java.util.Locale.US)
            .format(java.util.Date(if (ts > 0) ts else System.currentTimeMillis()))
}
