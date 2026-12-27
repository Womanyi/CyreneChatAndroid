package chat.api.manyi.com.core.md

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import chat.api.manyi.com.ui.design.WeilianMotion
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.dp
import chat.api.manyi.com.ui.widget.MaxHeightScrollView

/**
 * 流式 Markdown 增量渲染（清单第 10 项）
 *
 * 思路：把还在生长的 buffer 切成两半 ——
 *  · 「已闭合块」：已经完整的段落 / 列表 / 代码块 / 表格 / 公式，
 *    直接交给 [MarkdownRenderer] 渲染成真实格式；
 *  · 「尾巴」：还没闭合的 ``` 围栏代码块、$$ 公式块，
 *    只用纯文本显示，末尾挂一枚很轻的输入光标。
 *
 * ## 【13.3 性能优化】为什么必须做成「增量解析」
 *
 * 12.x 的做法是：每帧把**整篇已闭合的正文**重新交给 `MarkdownParser.parse()`，
 * 再靠「块相等性前缀比对」复用没变的 View。
 *
 * 前缀比对只省掉了**渲染**，没省掉**解析**。而解析才是大头：
 *
 * ```
 *   一篇 3000 字的回答 = 60 帧
 *   每帧重新解析 3000 字  =  18 万字的解析量
 *   每字都要跑一遍正则、建一堆 MdSpan 对象
 * ```
 *
 * 这是**平方级**的：回答越长，每一帧要重解析的东西就越多，
 * 所以用户的主观感受是「越输出越卡」，最后几秒几乎不动。
 *
 * ## 现在的做法：把正文切成「已定型的块」与「正在长的块」
 *
 * 切分点是**空行**（段落 / 列表 / 表格 / 引用的天然边界）。
 * 在空行前切开，两边单独解析的结果与合在一起解析**完全一致**。
 *
 * ```
 *   已定型： Paragraph A · Blank · Paragraph B · Blank   ← 只解析一次
 *   正在长： Paragraph C（还在写）                        ← 每帧重解析
 * ```
 *
 * 于是每帧的解析量从 O(全文) 降到 O(一个段落)，
 * 整体从平方级回到线性级。
 *
 * ## 为什么「已定型的块」的前缀比对是 O(1)
 *
 * 比对时用的是 `renderedBlocks[i] == newBlocks[i]`。
 * 已定型的块是**同一个对象**（不会重新解析），
 * 而 Kotlin 的 data class `equals()` 开头就有 `if (this === other) return true` ——
 * 所以每个已定型的块只花一次指针比较，不是逐字比内容。
 *
 * ## 边界情况
 *
 *  · 代码围栏 / 公式块：整块攒齐了才定型，中途以纯文本尾巴显示
 *  · 表格：表头与分隔行必然相邻，不会被切开
 *  · 缓冲区被整体改写（联网接管 / 工具接管会重写正文）：
 *    用「开头 64 字比对」识别出来，丢弃全部增量状态重来
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class IncrementalMarkdown(
    private val context: Context,
    private val colors: WeilianTokens.Colors,
    /** 正文字号，必须与 [MarkdownRenderer] 一致，否则块与尾巴字号会跳 */
    val bodySizeSp: Float = 15f,
    /** 新块是否做淡入入场（13.7）。关掉则直接出现 */
    private val animateBlocks: Boolean = true,
) {

    companion object {
        /** 输入光标：一个窄条，比整块闪烁的方块克制得多 */
        const val CURSOR = "▍"

        /**
         * 尾巴最多显示多少字。
         *
         * 尾巴 = 正在写的代码围栏 / 公式块。
         * 它每帧都要 setText + 重新排版，长度不可控 ——
         * 一个正在写的 500 行代码块，每帧排版 500 行是几十毫秒，
         * 光标会明显卡住。
         *
         * 【13.5 性能】从 12000 降到 3000。
         * 12000 字每帧重排一次就是几十毫秒，写长代码块时直接卡死。
         * 3000 字足够看出「代码正在长出来」，写完闭合后整块会完整渲染。
         */
        const val TAIL_MAX_CHARS = 3000

        /**
         * 未闭合段落超过多少字就不再每帧做 Markdown 解析。
         *
         * 段落是「正在长」的那一块，每帧都要重新 parse。
         * 段落越大解析越慢（长回答会退化成 O(n²)）。
         * 超过这个长度先按纯文本渲染，等空行把它定型时再正式解析一次。
         */
        private const val CHUNK_PARSE_MAX_CHARS = 4000

        /** 判定「缓冲区被整体改写」时，比对开头的字符数 */
        private const val HEAD_CHECK_CHARS = 64
    }

    /** 跨帧复用的正文容器，由调用方负责挂到气泡里 */
    val container: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private val renderer = MarkdownRenderer(context, colors, bodySizeSp)

    // ---------------- 渲染态 ----------------

    /** 已渲染进去的块（与 [renderedViews] 一一对应） */
    private val renderedBlocks = ArrayList<MdBlock>()
    private val renderedViews = ArrayList<View>()

    /** 尾巴的纯文本视图，始终排在最后一位 */
    private var tailView: TextView? = null

    /**
     * 上一帧把光标内联到了哪一块（-1 表示没有）。
     *
     * 光标是「跟着最后一块走」的，块一旦不再是最后一块，
     * 那个旧光标就得抹掉 —— 靠这个下标强制重建那一块。
     */
    private var settledCursorAt = -1

    /** 尾巴的外层限高容器（与思考块同款，避免长代码把气泡顶到很高） */
    private var tailBox: MaxHeightScrollView? = null

    /** 尾巴的增量文本缓冲：只追加新内容，避免每帧重建整段字符串 */
    private var tailSb: SpannableStringBuilder? = null

    /** 当前 [tailSb] 末尾是否挂着一枚光标字符 */
    private var tailHasCursor = false

    // ---------------- 增量解析态 ----------------

    /**
     * 已定型的块 —— **只解析一次**，之后对象不再变。
     *
     * 保持对象不变有两个好处：
     *  ① 重新解析时不必再跑一遍 MarkdownParser
     *  ② 前缀比对时命中 data class 的 identity 快路径，O(1)
     */
    private val committedBlocks = ArrayList<MdBlock>()

    /** 当前块的完整行（还没定型的那一段） */
    private val chunkLines = ArrayList<String>()

    /** 正在写的那一行（还没有换行符） */
    private val curLine = StringBuilder()

    /** 代码围栏状态 */
    private var fenceOpen = false
    private val fenceLines = ArrayList<String>()

    /** 公式块状态 */
    private var mathOpen = false
    private var mathClose = ""
    private val mathLines = ArrayList<String>()

    /** 已经喂进来的字符数（用来算这一帧新增了多少） */
    private var fedLength = 0

    /** 上一帧 buffer 的开头若干字（识别「缓冲区被整体改写」） */
    private var lastHead = ""

    /** 上一帧的 buffer 长度（廉价快路径） */
    private var lastLen = -1

    /** 上一帧是否仍在流式（光标要跟着它消失） */
    private var lastStreaming = false

    /**
     * 增量刷新到 [container]。
     *
     * @param buffer 当前流式 buffer 全文
     * @param streaming 是否仍在生成（决定要不要显示光标）
     */
    fun update(buffer: String, streaming: Boolean = true) {
        // ① 缓冲区被整体改写了吗？
        //
        // 联网接管 / 工具接管会重写正文（把标记剥掉、把过渡语换掉），
        // 这时不能按「纯追加」处理，否则新内容会接在旧内容后面。
        // 判据：开头若干字对不上。
        val head = if (buffer.length <= HEAD_CHECK_CHARS) buffer
        else buffer.substring(0, HEAD_CHECK_CHARS)
        val rewritten = fedLength > 0 && head != lastHead

        // 快路径：长度没变（流式输出是纯追加的，长度不变就说明没变）
        if (!rewritten && buffer.length == lastLen && streaming == lastStreaming) return

        if (rewritten) hardReset()

        // ② 只处理新增的部分
        val newText: String
        if (buffer.length < fedLength) {
            hardReset()
            newText = buffer
        } else {
            newText = buffer.substring(fedLength)
        }
        fedLength = buffer.length
        lastLen = buffer.length
        lastHead = head
        lastStreaming = streaming
        if (newText.isNotEmpty()) feed(newText)

        // ③ 当前应该显示的块 = 已定型的 + 正在长的
        val blocks = currentBlocks()

        // ④ 前缀比对：找出内容没变的块，这些 View 原样留着
        var common = 0
        val limit = minOf(renderedBlocks.size, blocks.size)
        while (common < limit && renderedBlocks[common] == blocks[common]) common++

        // 上一帧带光标的那一块可能已经不再是末块（或流式已结束），
        // 必须从它开始重建，否则旧的输入光标会残留
        if (settledCursorAt in 0 until common) common = settledCursorAt

        // ⑤ 把 common 之后的旧块撤掉（通常只撤最后一块）
        var i = renderedViews.size - 1
        while (i >= common) {
            container.removeView(renderedViews[i])
            renderedViews.removeAt(i)
            i--
        }
        while (renderedBlocks.size > common) {
            renderedBlocks.removeAt(renderedBlocks.size - 1)
        }

        // ⑥ 只重建变化的块
        //
        // 尾巴为空时（没有正在写的围栏 / 公式），光标要贴在最后一段正文的句尾，
        // 而不是另起一行孤零零地闪。所以末块需要带光标重建。
        val tail = tailText()
        val cursorInline = streaming && tail.isBlank()
        var cursorAt = -1
        for (idx in common until blocks.size) {
            val block = blocks[idx]
            val inline = cursorInline && idx == blocks.lastIndex &&
                renderer.supportsInlineCursor(block)
            val v = renderer.renderBlock(block, withCursor = inline) ?: View(context)
            settleTail()
            container.addView(v, tailIndex())
            renderedViews.add(v)
            renderedBlocks.add(block)
            if (inline) cursorAt = idx
            // 【13.7】新定型的块淡入入场。
            // 只对「已经定型」的块做（idx < lastIndex）——
            // 正在长的尾块每帧都会重建，动画它只会变成持续闪烁。
            if (animateBlocks && idx < blocks.lastIndex) {
                WeilianMotion.fadeInBlock(v)
            }
        }
        settledCursorAt = cursorAt

        // ⑦ 尾巴：纯文本 + 光标
        applyTail(tail, streaming, inlineCursorUsed = cursorAt >= 0)
    }

    /** 清空重来（切换消息 / 重新生成时用） */
    fun clear() {
        hardReset()
        container.removeAllViews()
    }

    // ---------------- 增量解析 ----------------

    /** 全部状态归零 */
    private fun hardReset() {
        renderedBlocks.clear()
        renderedViews.forEach { container.removeView(it) }
        renderedViews.clear()
        // 尾巴容器也要摘掉，否则整体重写（联网/工具接管）会留下一个旧尾巴视图
        tailBox?.let { container.removeView(it) }
        tailBox = null
        tailView = null
        tailSb = null
        tailHasCursor = false
        settledCursorAt = -1
        fedLength = 0
        lastHead = ""
        lastLen = -1
        lastStreaming = false
        committedBlocks.clear()
        chunkLines.clear()
        curLine.setLength(0)
        fenceOpen = false
        fenceLines.clear()
        mathOpen = false
        mathClose = ""
        mathLines.clear()
    }

    /**
     * 把新增的文本按行喂进来。
     *
     * 不整篇切分 —— 只处理这一帧新到的那一段。
     */
    private fun feed(text: String) {
        var start = 0
        while (true) {
            val nl = text.indexOf('\n', start)
            if (nl < 0) {
                curLine.append(text, start, text.length)
                break
            }
            curLine.append(text, start, nl)
            val line = curLine.toString().removeSuffix("\r")
            curLine.setLength(0)
            handleLine(line)
            start = nl + 1
        }
    }

    /**
     * 处理一行完整文本。
     *
     * 这一层决定「哪里是闭合点」——
     * 闭合点之前的块从此定型，不再重新解析。
     */
    private fun handleLine(line: String) {
        // ---- 围栏内部 ----
        if (fenceOpen) {
            fenceLines.add(line)
            if (line.trimStart().startsWith("```")) {
                // 围栏闭合：整段代码块定型
                commitChunk(fenceLines)
                fenceOpen = false
                fenceLines.clear()
            }
            return
        }

        // ---- 公式块内部 ----
        if (mathOpen) {
            mathLines.add(line)
            if (line.trimEnd().endsWith(mathClose)) {
                commitChunk(mathLines)
                mathOpen = false
                mathClose = ""
                mathLines.clear()
            }
            return
        }

        val t = line.trimStart()

        // ---- 围栏开始 ----
        if (t.startsWith("```")) {
            // 前面的文字先定型，围栏单独成块
            commitChunk(chunkLines)
            chunkLines.clear()
            fenceOpen = true
            fenceLines.clear()
            fenceLines.add(line)
            return
        }

        // ---- 公式块开始（单行 $$...$$ / \[...\] 除外）----
        if (t.startsWith("$$") && !t.removePrefix("$$").contains("$$")) {
            commitChunk(chunkLines)
            chunkLines.clear()
            mathOpen = true
            mathClose = "$$"
            mathLines.clear()
            mathLines.add(line)
            return
        }
        if (t.startsWith("\\[") && !t.removePrefix("\\[").contains("\\]")) {
            commitChunk(chunkLines)
            chunkLines.clear()
            mathOpen = true
            mathClose = "\\]"
            mathLines.clear()
            mathLines.add(line)
            return
        }

        // ---- 空行：段落 / 列表 / 表格的天然边界 ----
        //
        // 这里是唯一会让内容「定型」的地方。
        // 空行之前的所有行合起来解析，结果与整篇一起解析完全一致。
        if (line.isBlank()) {
            commitChunk(chunkLines)
            chunkLines.clear()
            // 空行本身是一个分隔块（与整篇解析的结果一致）
            if (committedBlocks.isNotEmpty()) committedBlocks.add(MdBlock.Blank)
            return
        }

        // ---- 普通行：留在当前块里 ----
        //
        // 段落（多行）、列表（多项）、表格（多行）都要**一起**解析，
        // 不能一行一行切开 —— 否则多行段落会被拆成好几个段落，
        // 列表会被拆成一堆单项列表。
        chunkLines.add(line)
    }

    /** 把一段已经完整的块定型（只解析这一次） */
    private fun commitChunk(lines: List<String>) {
        if (lines.isEmpty()) return
        val text = lines.joinToString("\n")
        if (text.isBlank()) return
        committedBlocks.addAll(MarkdownParser.parse(text))
    }

    /**
     * 当前应该显示的块列表 = 已定型的 + 正在长的。
     */
    private fun currentBlocks(): List<MdBlock> {
        // 围栏 / 公式正在写的时候，它们是「尾巴」（纯文本），
        // 不作为块出现，否则会和尾巴重复显示一遍。
        val active: List<MdBlock> = if (fenceOpen || mathOpen) {
            emptyList()
        } else {
            val text = buildChunkText()
            when {
                text.isBlank() -> emptyList()
                // 【13.5 性能】超长未闭合段落先按纯文本渲染。
                //
                // 段落是「正在长」的那一块，每帧都要重新 MarkdownParser.parse，
                // 解析量随段落长度线性增长（长回答会退化成 O(n²)，越写越卡）。
                // 超过阈值就不做行内解析，等空行把它定型时再正式解析一次。
                text.length > CHUNK_PARSE_MAX_CHARS ->
                    listOf(MdBlock.Paragraph(listOf(MdSpan.Text(text))))
                else -> MarkdownParser.parse(text)
            }
        }

        if (active.isEmpty()) return trimBlanks(committedBlocks)

        val out = ArrayList<MdBlock>(committedBlocks.size + active.size)
        out.addAll(committedBlocks)
        out.addAll(active)
        return trimBlanks(out)
    }

    /** 当前块的完整文本（含正在写的那一行） */
    private fun buildChunkText(): String {
        if (chunkLines.isEmpty() && curLine.isEmpty()) return ""
        val sb = StringBuilder()
        chunkLines.forEach { sb.append(it).append('\n') }
        sb.append(curLine)
        return sb.toString()
    }

    /**
     * 去掉首尾的空块 —— 与整篇解析的结果保持一致。
     */
    private fun trimBlanks(list: List<MdBlock>): List<MdBlock> {
        var start = 0
        var end = list.size
        while (start < end && list[start] is MdBlock.Blank) start++
        while (end > start && list[end - 1] is MdBlock.Blank) end--
        if (start == 0 && end == list.size) return list
        return list.subList(start, end)
    }

    /** 尾巴文本（正在写的围栏 / 公式块） */
    private fun tailText(): String {
        if (!fenceOpen && !mathOpen) return ""
        val sb = StringBuilder()
        val lines = if (fenceOpen) fenceLines else mathLines
        lines.forEach { sb.append(it).append('\n') }
        sb.append(curLine)
        return sb.toString()
    }

    // ---------------- 内部 ----------------

    /** 尾巴视图占位：它必须一直存在且排在最后，插入块时才有稳定的锚点 */
    private fun settleTail() {
        if (tailView != null) return
        val tv = TextView(context).apply {
            textSize = bodySizeSp
            setLineSpacing(0f, WeilianTokens.Type.LINE_BODY)
            setPadding(0, context.dp(3), 0, context.dp(3))
        }
        tailView = tv
        // 限高：写长代码块时尾巴会一路长高，把正文和输入框顶出屏幕，
        // 而且外层容器每帧都要重新测量一个越来越高的视图。
        // 套一层 MaxHeightScrollView（与思考块同款），高度到此为止。
        val maxH = (context.resources.displayMetrics.heightPixels * 0.42f).toInt()
        val box = MaxHeightScrollView(context, maxH).apply {
            isFillViewport = false
            addView(tv)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        tailBox = box
        container.addView(box)
    }

    private fun tailIndex(): Int {
        val box = tailBox ?: return container.childCount
        if (box.parent !== container) return container.childCount
        return container.indexOfChild(box).coerceAtLeast(0)
    }

    private fun applyTail(text: String, streaming: Boolean, inlineCursorUsed: Boolean = false) {
        settleTail()
        val tv = tailView ?: return
        val box = tailBox

        // 尾巴为空：光标要么已经贴在末块句尾，要么流式已结束，都不用再画
        if (text.isBlank()) {
            tv.visibility = View.GONE
            box?.visibility = View.GONE
            tv.text = ""
            tailSb = null
            tailHasCursor = false
            return
        }

        tv.visibility = View.VISIBLE
        box?.visibility = View.VISIBLE
        // 未闭合的围栏里用等宽字，看起来就像「代码块正在长出来」。
        //
        // 但只在纯 ASCII 时才用：等宽族（monospace）不含中文字形，
        // 中文注释全靠逐字 fallback，宽度算错会把整段撑成方块
        // —— 与 6.1 修过的行内代码白块是同一个坑。
        if (fenceOpen && text.all { it.code < 128 }) {
            tv.typeface = Typeface.MONOSPACE
            tv.setTextColor(colors.codeOn)
        } else {
            tv.typeface = null
            tv.setTextColor(if (fenceOpen) colors.codeOn else colors.onSurface)
        }

        // 太长的尾巴只显示最后一截（见 TAIL_MAX_CHARS 的说明）
        val shown = if (text.length > TAIL_MAX_CHARS) {
            "…（前面还有 ${text.length - TAIL_MAX_CHARS} 字，写完后会完整显示）\n\n" +
                text.takeLast(TAIL_MAX_CHARS)
        } else text

        // 【13.5 性能】增量追加，不再每帧重建整段字符串。
        //
        // 原来每帧 `tv.text = SpannableStringBuilder(全量尾巴)`，
        // 写长代码块时每帧都要复制 + 重排上万个字符，主线程直接卡死。
        // 现在只把「新增的那一段」append 进去，字符串构建量与尾巴长度无关。
        val sb = tailSb ?: SpannableStringBuilder().also { tailSb = it }
        // 上一帧的光标字符不参与增量比较，先摘掉
        if (tailHasCursor && sb.isNotEmpty()) {
            sb.delete(sb.length - 1, sb.length)
            tailHasCursor = false
        }
        if (sb.isEmpty()) {
            sb.append(shown)
        } else if (shown.length >= sb.length && shown.startsWith(sb)) {
            // 纯追加：只补新增部分
            sb.append(shown, sb.length, shown.length)
        } else {
            // 结构变了（滑动窗口 / 被整体改写）：整段替换
            sb.replace(0, sb.length, shown)
        }
        // 光标贴在末尾
        if (streaming && !inlineCursorUsed) {
            val start = sb.length
            sb.append(CURSOR)
            sb.setSpan(
                ForegroundColorSpan(colors.primary.alpha(0.85f)),
                start, sb.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            tailHasCursor = true
        }
        tv.text = sb
    }
}
