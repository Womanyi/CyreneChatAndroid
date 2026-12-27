package chat.api.manyi.com.core.md

/**
 * LaTeX 轻量渲染器 —— 词法 + 语法分析
 *
 * 只做「解析」，不碰 Android 的任何绘制 API，
 * 这样既能在单元测试里跑，也方便绘图层复用同一份结果。
 *
 * 为什么不再用字符串替换：
 * 旧实现把 \frac{a}{b} 直接替换成 "a/b"、把 \sqrt[n]{x} 替换成
 * "√(x)根指数n" —— 后者直接是乱码。
 * 分数、根号、矩阵本质上需要「纵向排版」（上下两行 + 横线），
 * 纯文本替换永远表达不出来，必须解析成树再由绘制层画。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object LatexParser {

    // ---------------- 语法树 ----------------

    /** 公式节点 */
    sealed class Node {
        /** 一串顺序排列的子节点 */
        data class Row(val items: List<Node>) : Node()

        /** 普通文本（已替换成 Unicode 的符号、数字、字母） */
        data class Text(val text: String) : Node()

        /** 上下标：base 是底数，sup / sub 至多有一个非空 */
        data class Script(
            val base: Node,
            val sup: Node? = null,
            val sub: Node? = null,
        ) : Node()

        /** 分数 */
        data class Fraction(val num: Node, val den: Node) : Node()

        /** 根号，index 为根指数（平方根时为空） */
        data class Sqrt(val index: Node?, val body: Node) : Node()

        /**
         * 大运算符（∑ ∏ ∫ ∮）带上下限。
         *
         * @param sideLimits true 时上下限「侧挂」在符号右侧（积分类），
         *                   false 时上下堆叠在符号上下（求和类）
         */
        data class BigOp(
            val symbol: String,
            val lower: Node? = null,
            val upper: Node? = null,
            val limits: Boolean = true,
            val sideLimits: Boolean = false,
        ) : Node()

        /** 矩阵 / 多行环境 */
        data class Matrix(
            val rows: List<List<Node>>,
            /** 左右括号类型："(" "[" "{" "|" "" */
            val open: String = "(",
            val close: String = ")",
        ) : Node()

        /** 带括号的分组（\left( ... \right)），保留视觉效果 */
        data class Delimited(
            val open: String,
            val close: String,
            val body: Node,
        ) : Node()

        /** 上划线（\overline）、下划线（\underline）、向量箭头 */
        data class Accent(val kind: AccentKind, val body: Node) : Node()

        /** 换行 */
        object Newline : Node()
    }

    enum class AccentKind { OVERLINE, UNDERLINE, VEC, HAT }

    // ---------------- 符号表 ----------------

    private val GREEK = mapOf(
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ",
        "epsilon" to "ε", "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η",
        "theta" to "θ", "vartheta" to "ϑ", "iota" to "ι", "kappa" to "κ",
        "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
        "pi" to "π", "varpi" to "ϖ", "rho" to "ρ", "sigma" to "σ",
        "tau" to "τ", "upsilon" to "υ", "phi" to "φ", "varphi" to "ϕ",
        "chi" to "χ", "psi" to "ψ", "omega" to "ω",
        "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ",
        "Xi" to "Ξ", "Pi" to "Π", "Sigma" to "Σ", "Upsilon" to "Υ",
        "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
    )

    private val SYMBOLS = mapOf(
        // 运算
        "times" to "×", "cdot" to "·", "div" to "÷", "pm" to "±", "mp" to "∓",
        "oplus" to "⊕", "otimes" to "⊗", "ominus" to "⊖", "odot" to "⊙",
        // 关系
        "leq" to "≤", "le" to "≤", "geq" to "≥", "ge" to "≥",
        "neq" to "≠", "ne" to "≠", "approx" to "≈", "equiv" to "≡",
        "cong" to "≅", "sim" to "∼", "simeq" to "≃", "propto" to "∝",
        "ll" to "≪", "gg" to "≫",
        // 集合与逻辑
        "in" to "∈", "notin" to "∉", "subset" to "⊂", "supset" to "⊃",
        "subseteq" to "⊆", "supseteq" to "⊇", "cup" to "∪", "cap" to "∩",
        "emptyset" to "∅", "varnothing" to "∅", "forall" to "∀", "exists" to "∃",
        "neg" to "¬", "lnot" to "¬", "land" to "∧", "lor" to "∨",
        "wedge" to "∧", "vee" to "∨",
        "therefore" to "∴", "because" to "∵",
        // 其它
        "infty" to "∞", "partial" to "∂", "nabla" to "∇", "angle" to "∠",
        "perp" to "⊥", "parallel" to "∥", "circ" to "∘", "bullet" to "•",
        "ldots" to "…", "cdots" to "⋯", "vdots" to "⋮", "ddots" to "⋱",
        "prime" to "′", "degree" to "°",
        "triangle" to "△", "square" to "□", "star" to "⋆", "dagger" to "†",
        "hbar" to "ℏ", "ell" to "ℓ", "Re" to "ℜ", "Im" to "ℑ",
        "aleph" to "ℵ", "wp" to "℘",
        // 箭头
        "rightarrow" to "→", "to" to "→", "leftarrow" to "←", "gets" to "←",
        "leftrightarrow" to "↔", "Rightarrow" to "⇒", "Leftarrow" to "⇐",
        "Leftrightarrow" to "⇔", "longrightarrow" to "⟶", "longleftarrow" to "⟵",
        "longleftrightarrow" to "⟷", "uparrow" to "↑", "downarrow" to "↓",
        "updownarrow" to "↕", "Uparrow" to "⇑", "Downarrow" to "⇓",
        "rightleftharpoons" to "⇌", "rightleftarrows" to "⇄",
        "nearrow" to "↗", "searrow" to "↘", "mapsto" to "↦",
        "implies" to "⟹", "iff" to "⟺",
        // 空格
        "quad" to " ", "qquad" to "  ", " " to " ",
    )

    /** 大运算符：单独处理上下限排版 */
    private val BIG_OPS = mapOf(
        "sum" to "∑", "prod" to "∏", "coprod" to "∐",
        "int" to "∫", "iint" to "∬", "iiint" to "∭", "oint" to "∮",
        "bigcup" to "⋃", "bigcap" to "⋂",
        "bigoplus" to "⨁", "bigotimes" to "⨂",
    )

    private val FUNCTIONS = setOf(
        "sin", "cos", "tan", "cot", "sec", "csc",
        "arcsin", "arccos", "arctan", "sinh", "cosh", "tanh",
        "log", "lg", "ln", "exp", "lim", "max", "min", "sup", "inf",
        "det", "dim", "gcd", "ker", "deg", "arg", "mod", "Pr",
    )

    /** 直接取内容的字体命令 */
    private val FONT_CMDS = setOf(
        "text", "mathrm", "mathbf", "mathit", "mathsf", "mathtt",
        "mathbb", "mathcal", "mathfrak", "operatorname", "textbf", "textit",
        "boxed", "displaystyle", "textstyle", "scriptstyle", "boldsymbol",
        "overrightarrow", "pmb",
    )

    /** 括号映射 */
    private val BRACKETS = mapOf(
        "(" to "(", ")" to ")", "[" to "[", "]" to "]",
        "\\{" to "{", "\\}" to "}", "|" to "|", "\\|" to "‖",
        "\\langle" to "⟨", "\\rangle" to "⟩",
        "\\lfloor" to "⌊", "\\rfloor" to "⌋",
        "\\lceil" to "⌈", "\\rceil" to "⌉",
        "." to "",
    )

    private val MATRIX_ENVS = setOf(
        "matrix", "pmatrix", "bmatrix", "Bmatrix", "vmatrix", "Vmatrix",
        "smallmatrix", "array", "cases", "aligned", "align", "gathered",
        "split", "eqnarray",
    )

    // ---------------- 对外入口 ----------------

    /** 解析公式源码，返回根节点 */
    fun parse(latex: String): Node {
        val src = stripDelimiters(latex)
        if (src.isEmpty()) return Node.Row(emptyList())
        return runCatching { Parser(src).parseRow(topLevel = true) }
            .getOrElse { Node.Text(src) }
    }

    /** 去掉 $、$$、\( \)、\[ \] 包裹 */
    private fun stripDelimiters(s: String): String {
        var r = s.trim()
        var guard = 0
        while (guard++ < 8) {
            val before = r
            r = r.removePrefix("$$").removeSuffix("$$")
                .removePrefix("\\[").removeSuffix("\\]")
                .removePrefix("\\(").removeSuffix("\\)")
                .removePrefix("$").removeSuffix("$")
                .trim()
            if (r == before) break
        }
        return r
    }

    // ---------------- 解析器 ----------------

    private class Parser(private val s: String) {
        private var i = 0

        /** 解析一串节点，直到遇到终止符或末尾 */
        fun parseRow(topLevel: Boolean = false): Node {
            val items = ArrayList<Node>()
            val text = StringBuilder()

            fun flush() {
                if (text.isNotEmpty()) {
                    items.add(Node.Text(text.toString()))
                    text.clear()
                }
            }

            while (i < s.length) {
                val c = s[i]
                when {
                    // 结束符号：只有 '}' 是分组的收尾。
                    //
                    // ')' 和 ']' 绝不能无条件当终止符 ——
                    // n(n+1) 里的 ')' 是普通括号，一旦在这里 break，
                    // 解析会提前截断，外层再补一个 '}' 就错位，
                    // 表现就是 \frac{n(n+1)}{2} 的分数结构整个塌掉。
                    !topLevel && c == '}' -> break

                    c == '{' -> {
                        flush()
                        i++ // 跳过 {
                        items.add(parseRow())
                        if (i < s.length && s[i] == '}') i++
                    }

                    c == '}' -> {
                        // 顶层多余的 }
                        flush()
                        i++
                    }

                    c == '^' || c == '_' -> {
                        flush()
                        // 关键：必须先把指针推过 '^' / '_' 本身，
                        // 否则 parseScriptArg 读到的就是 '^' 这个字符，
                        // 上层再把真正的指数当成普通文本 —— 这正是
                        // 「x^2 显示成 x^2」的根因。
                        i++
                        // 上下标挂到前一个节点上
                        val base = if (items.isNotEmpty()) items.removeAt(items.size - 1)
                        else Node.Text("")
                        val sup: Node?
                        val sub: Node?
                        if (c == '^') {
                            sup = parseScriptArg(); sub = null
                        } else {
                            sup = null; sub = parseScriptArg()
                        }
                        // 连续的 _{}^{} / ^{}_{} 合并成同一个上下标对。
                        // C_n^k 这种写法必须先 _ 再 ^，两次都要吃掉。
                        var finalSup = sup
                        var finalSub = sub
                        var guardScript = 0
                        while (guardScript++ < 4 && i < s.length &&
                            (s[i] == '^' || s[i] == '_')
                        ) {
                            val c2 = s[i]
                            i++   // 同样要先推过符号本身
                            if (c2 == '^' && finalSup == null) {
                                finalSup = parseScriptArg()
                            } else if (c2 == '_' && finalSub == null) {
                                finalSub = parseScriptArg()
                            } else {
                                // 重复的同类上下标：读掉丢弃，避免死循环
                                parseScriptArg()
                            }
                        }
                        items.add(Node.Script(base, finalSup, finalSub))
                    }

                    c == '\\' -> {
                        flush()
                        val node = parseCommand()
                        if (node != null) items.add(node)
                    }

                    c == '~' -> { text.append(' '); i++ }
                    c == '\n' -> { flush(); items.add(Node.Newline); i++ }
                    c == '&' -> { i++ } // 对齐符号，矩阵里忽略
                    else -> { text.append(c); i++ }
                }
            }
            flush()
            return Node.Row(items)
        }

        /** 解析 ^ 或 _ 后面的一坨：{...} 或单个字符 */
        private fun parseScriptArg(): Node {
            if (i >= s.length) return Node.Row(emptyList())
            if (s[i] == '{') {
                i++
                val r = parseRow()
                if (i < s.length && s[i] == '}') i++
                return r
            }
            if (s[i] == '\\') {
                return parseCommand() ?: Node.Row(emptyList())
            }
            // 单个字符
            val ch = s[i]
            i++
            return Node.Text(ch.toString())
        }

        /** 读取一个 { ... } 参数；没有花括号时读单个 token */
        private fun parseArg(): Node {
            // 跳过空格
            while (i < s.length && s[i] == ' ') i++
            if (i >= s.length) return Node.Row(emptyList())
            if (s[i] == '{') {
                i++
                val r = parseRow()
                if (i < s.length && s[i] == '}') i++
                return r
            }
            if (s[i] == '\\') {
                return parseCommand() ?: Node.Row(emptyList())
            }
            val ch = s[i]
            i++
            return Node.Text(ch.toString())
        }

        /** 读取可选的 [ ... ] 参数 */
        private fun parseOptionalArg(): Node? {
            var p = i
            while (p < s.length && s[p] == ' ') p++
            if (p >= s.length || s[p] != '[') return null
            i = p + 1
            val start = i
            var depth = 0
            while (i < s.length) {
                when (s[i]) {
                    '{' -> depth++
                    '}' -> depth--
                    ']' -> if (depth == 0) break
                }
                i++
            }
            val content = s.substring(start, i)
            if (i < s.length && s[i] == ']') i++
            return Parser(content).parseRow(topLevel = true)
        }

        /** 解析一个反斜杠命令 */
        private fun parseCommand(): Node? {
            i++ // 跳过反斜杠
            if (i >= s.length) return null

            // 控制符号：\, \; \!  \\ 等
            val ch = s[i]
            if (!ch.isLetter()) {
                i++
                return when (ch) {
                    '\\' -> Node.Newline
                    ',', ';', ':', ' ' -> Node.Text(" ")
                    '!' -> null
                    '{', '}', '$', '%', '&', '#', '_' -> Node.Text(ch.toString())
                    else -> Node.Text(ch.toString())
                }
            }

            // 读取命令名
            val start = i
            while (i < s.length && s[i].isLetter()) i++
            val name = s.substring(start, i)

            // ---- 分数 ----
            if (name == "frac" || name == "dfrac" || name == "tfrac" || name == "cfrac") {
                val num = parseArg()
                val den = parseArg()
                return Node.Fraction(num, den)
            }

            // ---- 组合数 / 二项式系数：\binom{n}{k} 画成上下两行并加括号 ----
            if (name == "binom" || name == "dbinom" || name == "tbinom" || name == "choose") {
                val top = parseArg()
                val bottom = parseArg()
                // 用矩阵承载：一行一列，外加圆括号
                return Node.Matrix(listOf(listOf(top), listOf(bottom)), "(", ")")
            }

            // ---- 根号 ----
            if (name == "sqrt") {
                val index = parseOptionalArg()
                val body = parseArg()
                return Node.Sqrt(index, body)
            }

            // ---- 上下标式大运算符 ----
            if (BIG_OPS.containsKey(name)) {
                // 积分类（∫ ∬ ∭ ∮）的上下限在 LaTeX 里默认是「侧挂」的，
                // 只有求和类（∑ ∏ ⋃ ⋂）才上下堆叠。
                val isIntegral = name.startsWith("int") || name == "oint"

                // 关键：上下限必须在这里就地吃掉，挂到符号自身上。
                // 之前直接 return BigOp，导致 ^/_ 被交给 parseRow 处理、
                // 结果挂到了「下一个字符」上 —— 表现就是 ∑ 上下限跑到右边、
                // 后面的 n(n+1)/2 结构塌掉。
                var lower: Node? = null
                var upper: Node? = null
                var guard = 0
                while (guard++ < 4 && i < s.length &&
                    (s[i] == '^' || s[i] == '_' || s[i] == ' ')
                ) {
                    if (s[i] == ' ') { i++; continue }
                    val c = s[i]
                    i++
                    if (c == '^' && upper == null) {
                        upper = parseScriptArg()
                    } else if (c == '_' && lower == null) {
                        lower = parseScriptArg()
                    } else {
                        parseScriptArg()  // 多余的同类，读掉丢弃
                    }
                }

                return Node.BigOp(
                    symbol = BIG_OPS[name]!!,
                    lower = lower,
                    upper = upper,
                    sideLimits = isIntegral,
                )
            }

            // ---- 左右括号 ----
            if (name == "left") {
                val open = readDelimiter()
                val body = parseRow()
                // 吃掉 \right
                if (i < s.length - 5 && s.startsWith("\\right", i)) {
                    i += 6
                    val close = readDelimiter()
                    // 跳过可能存在的剩余部分
                    return Node.Delimited(open, close, body)
                }
                return Node.Delimited(open, "", body)
            }
            if (name == "right") {
                val close = readDelimiter()
                return Node.Text(close)
            }

            // ---- 上划线 / 下划线 / 向量 ----
            if (name == "overline") return Node.Accent(AccentKind.OVERLINE, parseArg())
            if (name == "underline") return Node.Accent(AccentKind.UNDERLINE, parseArg())
            if (name == "vec" || name == "overrightarrow") return Node.Accent(AccentKind.VEC, parseArg())
            if (name == "hat" || name == "widehat") return Node.Accent(AccentKind.HAT, parseArg())

            // ---- 矩阵 / 多行环境 ----
            if (name == "begin") {
                return parseEnvironment()
            }

            // ---- 字体 / 文本类：直接取内容 ----
            if (FONT_CMDS.contains(name)) {
                // \boxed 保留一个视觉提示
                return parseArg()
            }

            // ---- 函数名 ----
            if (FUNCTIONS.contains(name)) {
                return Node.Text(name)
            }

            // ---- 希腊字母与符号 ----
            GREEK[name]?.let { return Node.Text(it) }
            SYMBOLS[name]?.let { return Node.Text(it) }

            // ---- 换行命令 ----
            if (name == "cr") return Node.Newline

            // 未知命令：丢弃命令名，不显示反斜杠（与旧行为一致，但不再把内容弄乱）
            return null
        }

        /** 读 \left 或 \right 后面的括号符号 */
        private fun readDelimiter(): String {
            while (i < s.length && s[i] == ' ') i++
            if (i >= s.length) return ""
            // \{ \} \| \langle ...
            if (s[i] == '\\') {
                val start = i
                i++
                while (i < s.length && s[i].isLetter()) i++
                if (i == start + 1) i++ // 非字母，吃掉一个字符
                val raw = s.substring(start, i)
                return BRACKETS[raw] ?: when (raw) {
                    "\\langle" -> "⟨"
                    "\\rangle" -> "⟩"
                    "\\lfloor" -> "⌊"
                    "\\rfloor" -> "⌋"
                    "\\lceil" -> "⌈"
                    "\\rceil" -> "⌉"
                    "\\vert" -> "|"
                    "\\Vert" -> "‖"
                    else -> ""
                }
            }
            val c = s[i]
            i++
            return BRACKETS[c.toString()] ?: c.toString()
        }

        /** 解析 \begin{env} ... \end{env} */
        private fun parseEnvironment(): Node {
            // 环境名
            while (i < s.length && s[i] == ' ') i++
            if (i >= s.length || s[i] != '{') return Node.Row(emptyList())
            i++
            val nameStart = i
            while (i < s.length && s[i] != '}') i++
            val env = s.substring(nameStart, i).trim()
            if (i < s.length && s[i] == '}') i++

            // array 的列格式参数：{cc} 之类，直接吃掉
            if (env == "array") {
                while (i < s.length && s[i] == ' ') i++
                if (i < s.length && s[i] == '{') {
                    var depth = 0
                    do {
                        if (s[i] == '{') depth++
                        if (s[i] == '}') depth--
                        i++
                    } while (i < s.length && depth > 0)
                }
            }

            // 收集环境体，直到 \end{env}
            val bodyStart = i
            val endTag = "\\end{$env}"
            val endIdx = s.indexOf(endTag, i)
            val rawBody = if (endIdx >= 0) s.substring(bodyStart, endIdx) else s.substring(bodyStart)
            if (endIdx >= 0) i = endIdx + endTag.length else i = s.length

            // 按 \\ 分行、按 & 分列
            val rows = splitMatrixRows(rawBody)
            return when (env) {
                "cases" -> Node.Matrix(rows, "{", "")
                "pmatrix" -> Node.Matrix(rows, "(", ")")
                "bmatrix" -> Node.Matrix(rows, "[", "]")
                "Bmatrix" -> Node.Matrix(rows, "{", "}")
                "vmatrix" -> Node.Matrix(rows, "|", "|")
                "Vmatrix" -> Node.Matrix(rows, "‖", "‖")
                else -> Node.Matrix(rows, "", "")
            }
        }

        /** 把矩阵体切成 行 × 列 */
        private fun splitMatrixRows(raw: String): List<List<Node>> {
            val rows = ArrayList<List<Node>>()
            // 先按 \\ 切行（注意 \\ 可能出现在嵌套环境里，这里做简化处理）
            val lineParts = ArrayList<String>()
            var k = 0
            val sb = StringBuilder()
            while (k < raw.length) {
                if (raw[k] == '\\' && k + 1 < raw.length && raw[k + 1] == '\\') {
                    lineParts.add(sb.toString())
                    sb.clear()
                    k += 2
                    // 跳过 \\[2pt] 之类
                    if (k < raw.length && raw[k] == '[') {
                        while (k < raw.length && raw[k] != ']') k++
                        if (k < raw.length) k++
                    }
                } else {
                    sb.append(raw[k])
                    k++
                }
            }
            if (sb.isNotBlank()) lineParts.add(sb.toString())

            lineParts.forEach { line ->
                if (line.isBlank()) return@forEach
                val cells = ArrayList<Node>()
                var m = 0
                val cell = StringBuilder()
                var depth = 0
                while (m < line.length) {
                    val c = line[m]
                    when {
                        c == '{' -> { depth++; cell.append(c); m++ }
                        c == '}' -> { depth--; cell.append(c); m++ }
                        c == '&' && depth == 0 -> {
                            cells.add(Parser(cell.toString()).parseRow(topLevel = true))
                            cell.clear()
                            m++
                        }
                        else -> { cell.append(c); m++ }
                    }
                }
                cells.add(Parser(cell.toString()).parseRow(topLevel = true))
                rows.add(cells)
            }
            return rows
        }
    }
}
