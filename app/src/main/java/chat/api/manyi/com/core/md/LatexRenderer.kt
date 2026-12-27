package chat.api.manyi.com.core.md

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.ReplacementSpan

/**
 * LaTeX 绘图层
 *
 * 用 ReplacementSpan 在 Canvas 上真正画出纵向结构：
 *  · 分数：上下两行 + 中间横线
 *  · 根号：√ 加延展上划线
 *  · 上下标：缩小字号并调整基线（不再用 SuperscriptSpan，那个在中文行高下会飘）
 *  · 矩阵：多行多列 + 括号
 *
 * 解析交给 [LatexParser]，这一层只负责「怎么画」。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object LatexRenderer {

    /**
     * 把公式渲染成 CharSequence。
     *
     * 行内公式与块级公式的区别：块级给上下限更多空间、字号更大。
     *
     * @param latex 公式源码
     * @param color 文字颜色（跟随主题）
     * @param textSizePx 兜底字号（像素）。正常情况绘制时会改用宿主 TextView
     *                   的 paint.textSize，保证与正文完全一致
     * @param display 是否为块级（独立成行）公式
     */
    fun render(
        latex: String,
        color: Int,
        textSizePx: Float,
        display: Boolean = false,
    ): CharSequence {
        val node = runCatching { LatexParser.parse(latex) }
            .getOrElse { LatexParser.Node.Text(latex) }
        val sb = SpannableStringBuilder()
        // 【14.6】占位字符改用零宽 \u200B：ReplacementSpan 自己负责宽度与高度，
        // 占位字符只要「存在」即可。以前用 \u2002 再在 getSize 里扣它的宽度，
        // 但 TextView 的排版/选择/换行仍按 \u2002 的宽度算，导致行内公式与前后文字错位。
        val start = sb.length
        sb.append("\u200B")
        sb.setSpan(
            MathSpan(node, color, textSizePx, display),
            start, sb.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return sb
    }

    /**
     * 承载整棵公式树的 Span。
     *
     * 尺寸在 onCreate 里一次算好，绘制时按算好的基线摆。
     */
    private class MathSpan(
        private val node: LatexParser.Node,
        /** 公式墨色。⚠️ 不能叫 color：在 Paint.apply 里 this.color 会解析成 Paint 自己的属性，
         *  导致构造时一直把公式画成默认黑色（暗色主题下几乎看不见）—— 这就是 14.6 修的对比度根因。 */
        private val ink: Int,
        private val textSize: Float,
        private val display: Boolean,
    ) : ReplacementSpan() {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = ink
            textSize = this@MathSpan.textSize
            isSubpixelText = true
            typeface = android.graphics.Typeface.SANS_SERIF
        }

        /** 整块宽高与基线偏移 */
        private var boxW: Float = 0f
        private var boxH: Float = 0f
        private var baseline: Float = 0f

        /**
         * 解析实际使用字号。
         *
         * 一律以宿主 TextView 的 paint.textSize 为准 ——
         * 之前用 Resources.getSystem().displayMetrics 自己换算 sp→px，
         * 但模拟器常有 Override density（实测 240 vs 物理 320），
         * 系统资源与 Activity 资源不一致，算出来的字号比正文小一大截。
         * 直接跟随 paint，任何缩放/密度设置下都和正文严丝合缝。
         */
        private fun sizeOf(p: Paint): Float {
            val t = p.textSize
            if (t.isFinite() && t > 0f) return t
            return if (textSize.isFinite() && textSize > 0f) textSize else 14f
        }

        override fun getSize(
            p: Paint,
            text: CharSequence?,
            start: Int,
            end: Int,
            fm: Paint.FontMetricsInt?,
        ): Int {
            val hostSize = sizeOf(p)
            val m = measure(node, hostSize)
            boxW = m.width
            boxH = m.height

            // 【14.6】测量与基线重算：
            //  · 普通文字：ascent / descent 用字体真实值，与正文基线对齐
            //  · 分数 / 上下标 / 根号 / 大运算符：用 measure() 算出的整块上下沿
            //    再各加一点留白，保证不会被 TextView 的行高或容器裁掉
            val safeSize = hostSize
            var asc = if (m.ascent.isFinite() && m.ascent > 0f) m.ascent else safeSize * 0.8f
            var desc = if (m.descent.isFinite() && m.descent > 0f) m.descent else safeSize * 0.3f

            // 上下留白：ReplacementSpan 不像普通文字那样自动留行距
            asc += safeSize * 0.18f
            desc += safeSize * 0.18f

            // 高度下限：至少一个字高，避免任何情况下塌缩
            val minH = safeSize * 1.25f
            if (asc + desc < minH) {
                val extra = (minH - (asc + desc)) / 2f
                asc += extra
                desc += extra
            }

            // 基线 = 从行顶到基线的距离（ascent 是负数，取正）
            baseline = asc

            fm?.let {
                it.ascent = -Math.ceil(asc.toDouble()).toInt()
                it.descent = Math.ceil(desc.toDouble()).toInt()
                it.top = it.ascent
                it.bottom = it.descent
            }
            // 【14.6】直接返回公式真实宽度：占位字符是零宽 \u200B，不再扣减。
            // 旧代码用 \u2002 再扣它的宽度，但 TextView 排版时仍按 \u2002 占宽，
            // 结果行内公式与后面的文字重叠 / 错位。
            return kotlin.math.ceil(boxW.toDouble()).toInt().coerceAtLeast(1) + 2
        }

        override fun draw(
            canvas: Canvas,
            text: CharSequence?,
            start: Int,
            end: Int,
            x: Float,
            top: Int,
            y: Int,
            bottom: Int,
            p: Paint,
        ) {
            // 【14.6】以传入的行基线 y 为基准绘制，字号跟随宿主 TextView
            val cy = y.toFloat()
            drawNode(canvas, node, x + 1f, cy, sizeOf(p))
        }

        // ---------------- 测量 ----------------

        private data class Box(
            val width: Float,
            /** 基线以上的高度 */
            val ascent: Float,
            /** 基线以下的高度 */
            val descent: Float,
        ) {
            val height: Float get() = ascent + descent
        }

        private fun measure(n: LatexParser.Node, size: Float = this.textSize): Box = when (n) {
            is LatexParser.Node.Row -> measureRow(n, size)

            is LatexParser.Node.Text -> {
                paint.textSize = size
                val w = paint.measureText(n.text)
                val fm = paint.fontMetrics
                Box(w, -fm.ascent, fm.descent)
            }

            is LatexParser.Node.Script -> {
                val baseBox = measure(n.base, size)
                var w = baseBox.width
                var asc = baseBox.ascent
                var desc = baseBox.descent
                val scriptSize = size * SCRIPT_SCALE

                n.sup?.let {
                    val b = measure(it, scriptSize)
                    w += b.width + SCRIPT_GAP
                    // 上标要抬升
                    asc = Math.max(asc, b.ascent + size * SCRIPT_RAISE)
                }
                n.sub?.let {
                    val b = measure(it, scriptSize)
                    w += b.width + SCRIPT_GAP
                    // 下标要下沉
                    desc = Math.max(desc, b.descent + size * SCRIPT_DROP)
                }
                Box(w, asc, desc)
            }

            is LatexParser.Node.Fraction -> {
                val numBox = measure(n.num, size * FRAC_SCALE)
                val denBox = measure(n.den, size * FRAC_SCALE)
                val w = Math.max(numBox.width, denBox.width)
                // 分子在上、横线居中、分母在下
                val pad = size * 0.12f
                val asc = numBox.height + pad + size * 0.32f
                val desc = denBox.height + pad + size * 0.16f
                Box(w, asc, desc)
            }

            is LatexParser.Node.Sqrt -> {
                val indexW = n.index?.let { measure(it, size * 0.55f).width + size * 0.06f } ?: (size * 0.22f)
                val bodyBox = measure(n.body, size)
                // 宽度要含「勾」的左侧余量 + 上划线右端余量，否则 getSize 会裁掉笔画
                val w = size * 0.16f + indexW + bodyBox.width + size * 0.34f
                // 高度：上方留出根指数与上划线的空间
                val asc = bodyBox.ascent + size * (if (n.index != null) 0.52f else 0.26f)
                val desc = bodyBox.descent + size * 0.14f
                Box(w, asc, desc)
            }

            is LatexParser.Node.BigOp -> {
                paint.textSize = size * 1.45f
                val w = paint.measureText(n.symbol)
                val fm = paint.fontMetrics
                val baseAsc = -fm.ascent
                val baseDesc = fm.descent
                if (!n.limits) {
                    Box(w, baseAsc, baseDesc)
                } else if (n.sideLimits) {
                    // 积分类：上下限挂在符号右侧，只占横向空间
                    val limSize = size * 0.62f
                    var width = w
                    n.upper?.let { width += measure(it, limSize).width + size * 0.04f }
                    n.lower?.let { width += measure(it, limSize).width + size * 0.04f }
                    Box(width, baseAsc, baseDesc)
                } else {
                    val limSize = size * 0.62f
                    var asc = baseAsc
                    var desc = baseDesc
                    var width = w
                    n.upper?.let {
                        val b = measure(it, limSize)
                        asc += b.height + size * 0.06f
                        width = Math.max(width, b.width)
                    }
                    n.lower?.let {
                        val b = measure(it, limSize)
                        desc += b.height + size * 0.06f
                        width = Math.max(width, b.width)
                    }
                    Box(width, asc, desc)
                }
            }

            is LatexParser.Node.Matrix -> {
                val cellSize = size * 0.92f
                var maxW = 0f
                var totalH = 0f
                val rowHeights = ArrayList<Float>()
                n.rows.forEach { row ->
                    var rowW = 0f
                    var rowH = 0f
                    row.forEachIndexed { idx, cell ->
                        val b = measure(cell, cellSize)
                        rowW += b.width
                        if (idx < row.size - 1) rowW += size * 0.85f
                        rowH = Math.max(rowH, b.height)
                    }
                    maxW = Math.max(maxW, rowW)
                    rowHeights.add(rowH)
                    totalH += rowH + size * 0.30f
                }
                totalH = (totalH - size * 0.30f).coerceAtLeast(size)
                val bracketW = size * 0.42f
                val extra = if (n.open.isNotBlank() || n.close.isNotBlank()) bracketW * 2 else 0f
                Box(maxW + extra, totalH * 0.62f, totalH * 0.38f)
            }

            is LatexParser.Node.Delimited -> {
                val bodyBox = measure(n.body, size)
                val bw = if (n.open.isNotBlank()) size * 0.34f else 0f
                val bw2 = if (n.close.isNotBlank()) size * 0.34f else 0f
                Box(bodyBox.width + bw + bw2, bodyBox.ascent, bodyBox.descent)
            }

            is LatexParser.Node.Accent -> {
                val bodyBox = measure(n.body, size)
                Box(bodyBox.width, bodyBox.ascent + size * 0.20f, bodyBox.descent)
            }

            is LatexParser.Node.Newline -> {
                paint.textSize = size
                Box(0f, size * 0.4f, size * 0.4f)
            }
        }

        private fun measureRow(row: LatexParser.Node.Row, size: Float): Box {
            var w = 0f
            var asc = 0f
            var desc = 0f
            row.items.forEach { item ->
                val b = measure(item, size)
                w += b.width
                asc = Math.max(asc, b.ascent)
                desc = Math.max(desc, b.descent)
            }
            // 空行给一点高度
            if (asc == 0f && desc == 0f) {
                paint.textSize = size
                val fm = paint.fontMetrics
                asc = -fm.ascent
                desc = fm.descent
            }
            return Box(w, asc, desc)
        }

        // ---------------- 绘制 ----------------

        private fun drawNode(
            canvas: Canvas,
            n: LatexParser.Node,
            x: Float,
            baselineY: Float,
            size: Float,
        ): Float = when (n) {
            is LatexParser.Node.Row -> {
                var cx = x
                n.items.forEach { item ->
                    cx = drawNode(canvas, item, cx, baselineY, size)
                }
                cx
            }

            is LatexParser.Node.Text -> {
                paint.textSize = size
                canvas.drawText(n.text, x, baselineY, paint)
                x + paint.measureText(n.text)
            }

            is LatexParser.Node.Script -> {
                var cx = drawNode(canvas, n.base, x, baselineY, size)
                val scriptSize = size * SCRIPT_SCALE
                n.sup?.let {
                    val b = measure(it, scriptSize)
                    // 上标上移，基线抬高
                    drawNode(canvas, it, cx + SCRIPT_GAP, baselineY - size * SCRIPT_RAISE - b.descent * 0.2f, scriptSize)
                    cx += b.width + SCRIPT_GAP
                }
                n.sub?.let {
                    val b = measure(it, scriptSize)
                    drawNode(canvas, it, cx + SCRIPT_GAP, baselineY + size * SCRIPT_DROP, scriptSize)
                    cx += b.width + SCRIPT_GAP
                }
                cx
            }

            is LatexParser.Node.Fraction -> {
                val numBox = measure(n.num, size * FRAC_SCALE)
                val denBox = measure(n.den, size * FRAC_SCALE)
                val totalW = Math.max(numBox.width, denBox.width)

                // 横线位置：基线往上约 0.32em
                val lineY = baselineY - size * 0.32f

                // 分子：底边贴着横线
                val numBaseline = lineY - size * 0.10f - (numBox.descent * 0.2f)
                val numX = x + (totalW - numBox.width) / 2f
                drawNode(canvas, n.num, numX, numBaseline, size * FRAC_SCALE)

                // 横线
                val linePaint = Paint(paint).apply {
                    strokeWidth = Math.max(1.2f, size * 0.045f)
                    style = Paint.Style.STROKE
                }
                canvas.drawLine(x, lineY, x + totalW, lineY, linePaint)

                // 分母：顶边贴着横线
                val denBaseline = lineY + size * 0.14f + denBox.ascent
                val denX = x + (totalW - denBox.width) / 2f
                drawNode(canvas, n.den, denX, denBaseline, size * FRAC_SCALE)

                x + totalW
            }

            is LatexParser.Node.Sqrt -> {
                val indexSize = size * 0.52f
                val bodyBox = measure(n.body, size)
                val bodyX = x + size * 0.34f
                val bodyBaseline = baselineY

                // 根号符号：画一个折线（勾 + 延展上划线）
                //
                // 起点必须留足左侧余量：笔画有宽度，若贴着 x 画，
                // 竖勾会被 getSize 的裁剪边界切掉，实测只剩一条横线。
                val top = bodyBaseline - bodyBox.ascent - size * 0.14f
                val bottom = bodyBaseline + bodyBox.descent * 0.6f
                val signPath = Path().apply {
                    val inset = size * 0.10f
                    val sx = x + inset
                    val midY = (top + bottom) / 2f
                    // 起笔在勾的左上，向下折到底，再斜上到肩部
                    moveTo(sx, midY)
                    lineTo(sx + size * 0.09f, bottom)
                    lineTo(sx + size * 0.19f, top)
                    lineTo(x + size * 0.34f + bodyBox.width + size * 0.05f, top)
                }
                val signPaint = Paint(paint).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = Math.max(1.2f, size * 0.05f)
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                }
                canvas.drawPath(signPath, signPaint)

                // 根指数：画在勾的左上方，稍微内收避免被裁
                n.index?.let {
                    drawNode(canvas, it, x + size * 0.02f, top - size * 0.10f, indexSize)
                }

                drawNode(canvas, n.body, bodyX, bodyBaseline, size)
                x + bodyX + bodyBox.width + size * 0.10f
            }

            is LatexParser.Node.BigOp -> {
                val bigSize = size * 1.45f
                paint.textSize = bigSize
                val symbolW = paint.measureText(n.symbol)
                val centerX = x + symbolW / 2f

                val limSize = size * 0.62f
                val y = baselineY

                // 先画符号本体，再按模式摆上下限
                paint.textSize = bigSize
                canvas.drawText(n.symbol, x, y, paint)

                if (n.limits && n.sideLimits) {
                    // 积分类：上限贴右上、下限贴右下。
                    // 两者紧贴符号右侧、垂直方向略微超出符号本体的上下沿，
                    // 这是 LaTeX 对 \int_a^b 的标准处理方式。
                    // 符号本体的实际上下沿
                    paint.textSize = bigSize
                    val sfm = paint.fontMetrics
                    val symTop = y + sfm.ascent        // 负值，向上
                    val symBottom = y + sfm.descent    // 正值，向下

                    var cx = x + symbolW + size * 0.06f
                    n.upper?.let {
                        val b = measure(it, limSize)
                        // 上标：让它的底边落在符号顶部附近
                        drawNode(canvas, it, cx, symTop + b.ascent, limSize)
                        cx += b.width + size * 0.06f
                    }
                    n.lower?.let {
                        val b = measure(it, limSize)
                        // 下标：让它的顶边落在符号底部附近
                        drawNode(canvas, it, cx, symBottom + b.ascent * 0.62f, limSize)
                        cx += b.width + size * 0.06f
                    }
                    cx
                } else {
                    if (n.limits) {
                        n.upper?.let {
                            val b = measure(it, limSize)
                            drawNode(canvas, it, centerX - b.width / 2f, y - bigSize * 0.62f - b.descent, limSize)
                        }
                        n.lower?.let {
                            val b = measure(it, limSize)
                            drawNode(canvas, it, centerX - b.width / 2f, y + b.ascent + size * 0.18f, limSize)
                        }
                    }
                    x + symbolW
                }
            }

            is LatexParser.Node.Matrix -> {
                val cellSize = size * 0.92f
                val rowGap = size * 0.30f
                val colGap = size * 0.85f
                val bracketW = size * 0.42f

                // 计算每行高度与每列宽度
                val rowHeights = ArrayList<Float>()
                val colWidths = HashMap<Int, Float>()
                var maxCols = 0
                n.rows.forEach { row ->
                    var h = 0f
                    row.forEachIndexed { idx, cell ->
                        val b = measure(cell, cellSize)
                        h = Math.max(h, b.height)
                        colWidths[idx] = Math.max(colWidths[idx] ?: 0f, b.width)
                        maxCols = Math.max(maxCols, idx + 1)
                    }
                    rowHeights.add(h)
                }
                val totalH = rowHeights.sum() + rowGap * (rowHeights.size - 1).coerceAtLeast(0)
                var contentW = 0f
                for (c in 0 until maxCols) {
                    contentW += (colWidths[c] ?: 0f) + if (c < maxCols - 1) colGap else 0f
                }

                val startX = x + if (n.open.isNotBlank()) bracketW else 0f
                var rowTop = baselineY - totalH / 2f

                n.rows.forEachIndexed { rIdx, row ->
                    val rowH = rowHeights[rIdx]
                    var cx = startX
                    row.forEachIndexed { cIdx, cell ->
                        val b = measure(cell, cellSize)
                        val colW = colWidths[cIdx] ?: b.width
                        val cellBaseline = rowTop + (rowH - b.height) / 2f + b.ascent
                        drawNode(canvas, cell, cx + (colW - b.width) / 2f, cellBaseline, cellSize)
                        cx += colW + colGap
                    }
                    rowTop += rowH + rowGap
                }

                // 左右大括号
                val bracketPaint = Paint(paint).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = Math.max(1.4f, size * 0.055f)
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                }
                val topY = baselineY - totalH / 2f - size * 0.10f
                val botY = baselineY + totalH / 2f + size * 0.10f

                if (n.open.isNotBlank()) {
                    drawBracket(canvas, n.open, x + size * 0.04f, topY, botY, bracketW, bracketPaint)
                }
                if (n.close.isNotBlank()) {
                    drawBracket(canvas, n.close, startX + contentW + size * 0.02f, topY, botY, bracketW, bracketPaint)
                }

                startX + contentW + (if (n.close.isNotBlank()) bracketW else 0f) + size * 0.06f
            }

            is LatexParser.Node.Delimited -> {
                val bodyBox = measure(n.body, size)
                val bw = size * 0.34f
                var cx = x
                if (n.open.isNotBlank()) {
                    paint.textSize = size * 1.08f
                    canvas.drawText(n.open, cx, baselineY, paint)
                    cx += bw
                }
                cx = drawNode(canvas, n.body, cx, baselineY, size)
                if (n.close.isNotBlank()) {
                    paint.textSize = size * 1.08f
                    canvas.drawText(n.close, cx, baselineY, paint)
                    cx += bw
                }
                cx
            }

            is LatexParser.Node.Accent -> {
                val bodyBox = measure(n.body, size)
                val endX = drawNode(canvas, n.body, x, baselineY, size)
                val accentPaint = Paint(paint).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = Math.max(1.1f, size * 0.045f)
                }
                when (n.kind) {
                    LatexParser.AccentKind.OVERLINE -> {
                        val y = baselineY - bodyBox.ascent - size * 0.10f
                        canvas.drawLine(x, y, endX, y, accentPaint)
                    }
                    LatexParser.AccentKind.UNDERLINE -> {
                        val y = baselineY + bodyBox.descent * 0.55f
                        canvas.drawLine(x, y, endX, y, accentPaint)
                    }
                    LatexParser.AccentKind.VEC -> {
                        val y = baselineY - bodyBox.ascent - size * 0.10f
                        canvas.drawLine(x, y, endX, y, accentPaint)
                        val ax = endX
                        val path = Path().apply {
                            moveTo(ax - size * 0.14f, y - size * 0.10f)
                            lineTo(ax, y)
                            lineTo(ax - size * 0.14f, y + size * 0.10f)
                        }
                        canvas.drawPath(path, accentPaint)
                    }
                    LatexParser.AccentKind.HAT -> {
                        val y = baselineY - bodyBox.ascent - size * 0.06f
                        val mid = (x + endX) / 2f
                        val path = Path().apply {
                            moveTo(x, y)
                            lineTo(mid, y - size * 0.12f)
                            lineTo(endX, y)
                        }
                        canvas.drawPath(path, accentPaint)
                    }
                }
                endX
            }

            is LatexParser.Node.Newline -> {
                // 行内换行用空格代替，避免撑破布局
                paint.textSize = size
                canvas.drawText("  ", x, baselineY, paint)
                x + paint.measureText("  ")
            }
        }

        /** 画矩阵括号 */
        private fun drawBracket(
            canvas: Canvas,
            symbol: String,
            x: Float,
            top: Float,
            bottom: Float,
            w: Float,
            p: Paint,
        ) {
            val mid = (top + bottom) / 2f
            when (symbol) {
                "(" -> {
                    val path = Path().apply {
                        moveTo(x + w * 0.8f, top)
                        cubicTo(x - w * 0.1f, top + (mid - top) * 0.5f, x - w * 0.1f, mid + (bottom - mid) * 0.5f, x + w * 0.8f, bottom)
                    }
                    canvas.drawPath(path, p)
                }
                ")" -> {
                    val path = Path().apply {
                        moveTo(x + w * 0.2f, top)
                        cubicTo(x + w * 1.1f, top + (mid - top) * 0.5f, x + w * 1.1f, mid + (bottom - mid) * 0.5f, x + w * 0.2f, bottom)
                    }
                    canvas.drawPath(path, p)
                }
                "[" -> {
                    val path = Path().apply {
                        moveTo(x + w * 0.8f, top)
                        lineTo(x + w * 0.15f, top)
                        lineTo(x + w * 0.15f, bottom)
                        lineTo(x + w * 0.8f, bottom)
                    }
                    canvas.drawPath(path, p)
                }
                "]" -> {
                    val path = Path().apply {
                        moveTo(x + w * 0.2f, top)
                        lineTo(x + w * 0.85f, top)
                        lineTo(x + w * 0.85f, bottom)
                        lineTo(x + w * 0.2f, bottom)
                    }
                    canvas.drawPath(path, p)
                }
                "{" -> {
                    val path = Path().apply {
                        moveTo(x + w * 0.85f, top)
                        cubicTo(x + w * 0.25f, top + (mid - top) * 0.6f, x + w * 0.25f, mid - (mid - top) * 0.2f, x + w * 0.1f, mid)
                        cubicTo(x + w * 0.25f, mid + (bottom - mid) * 0.2f, x + w * 0.25f, mid + (bottom - mid) * 0.4f, x + w * 0.85f, bottom)
                    }
                    canvas.drawPath(path, p)
                }
                "}" -> {
                    val path = Path().apply {
                        moveTo(x + w * 0.15f, top)
                        cubicTo(x + w * 0.75f, top + (mid - top) * 0.6f, x + w * 0.75f, mid - (mid - top) * 0.2f, x + w * 0.9f, mid)
                        cubicTo(x + w * 0.75f, mid + (bottom - mid) * 0.2f, x + w * 0.75f, mid + (bottom - mid) * 0.4f, x + w * 0.15f, bottom)
                    }
                    canvas.drawPath(path, p)
                }
                "|" -> {
                    canvas.drawLine(x + w * 0.5f, top, x + w * 0.5f, bottom, p)
                }
                "‖" -> {
                    canvas.drawLine(x + w * 0.35f, top, x + w * 0.35f, bottom, p)
                    canvas.drawLine(x + w * 0.65f, top, x + w * 0.65f, bottom, p)
                }
                "⟨" -> {
                    val path = Path().apply {
                        moveTo(x + w * 0.8f, top)
                        lineTo(x + w * 0.2f, mid)
                        lineTo(x + w * 0.8f, bottom)
                    }
                    canvas.drawPath(path, p)
                }
                "⟩" -> {
                    val path = Path().apply {
                        moveTo(x + w * 0.2f, top)
                        lineTo(x + w * 0.8f, mid)
                        lineTo(x + w * 0.2f, bottom)
                    }
                    canvas.drawPath(path, p)
                }
            }
        }
    }

    // ---------------- 常量 ----------------

    private const val SCRIPT_SCALE = 0.68f
    private const val SCRIPT_RAISE = 0.42f
    private const val SCRIPT_DROP = 0.26f
    private const val SCRIPT_GAP = 0.06f
    private const val FRAC_SCALE = 0.90f

    /** 纯文本降级：给语音朗读用，不涉及绘制 */
    fun toPlainText(latex: String): String {
        val node = runCatching { LatexParser.parse(latex) }
            .getOrElse { return latex }
        val sb = StringBuilder()
        flatten(node, sb)
        return sb.toString().replace(Regex("[ \\t]{2,}"), " ").trim()
    }

    private fun flatten(n: LatexParser.Node, sb: StringBuilder) {
        when (n) {
            is LatexParser.Node.Row -> n.items.forEach { flatten(it, sb) }
            is LatexParser.Node.Text -> sb.append(n.text)
            is LatexParser.Node.Script -> {
                flatten(n.base, sb)
                n.sup?.let { sb.append("的"); flatten(it, sb); sb.append("次方") }
                n.sub?.let { sb.append("下标"); flatten(it, sb) }
            }
            is LatexParser.Node.Fraction -> {
                flatten(n.num, sb); sb.append(" 除以 "); flatten(n.den, sb)
            }
            is LatexParser.Node.Sqrt -> {
                sb.append("根号 ")
                flatten(n.body, sb)
            }
            is LatexParser.Node.BigOp -> {
                val name = when (n.symbol) {
                    "∑" -> "求和"
                    "∏" -> "连乘"
                    "∫" -> "积分"
                    "∬" -> "二重积分"
                    "∮" -> "环路积分"
                    "⋃" -> "并集"
                    "⋂" -> "交集"
                    else -> n.symbol
                }
                sb.append(name)
                n.lower?.let { sb.append("，从 "); flatten(it, sb) }
                n.upper?.let { sb.append(" 到 "); flatten(it, sb) }
            }
            is LatexParser.Node.Matrix -> {
                sb.append("矩阵，")
                n.rows.forEachIndexed { r, row ->
                    if (r > 0) sb.append("；")
                    row.forEachIndexed { c, cell ->
                        if (c > 0) sb.append("，")
                        flatten(cell, sb)
                    }
                }
            }
            is LatexParser.Node.Delimited -> {
                flatten(n.body, sb)
            }
            is LatexParser.Node.Accent -> flatten(n.body, sb)
            is LatexParser.Node.Newline -> sb.append(" ")
        }
    }
}
