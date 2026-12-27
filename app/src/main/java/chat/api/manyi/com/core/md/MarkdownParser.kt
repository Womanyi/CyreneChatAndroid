package chat.api.manyi.com.core.md

/**
 * Markdown 块级解析器
 * 参考原版 MarkdownParser 的行为，简化但覆盖常用语法
 */
sealed class MdBlock {
    data class Paragraph(val spans: List<MdSpan>) : MdBlock()
    data class Heading(val level: Int, val spans: List<MdSpan>) : MdBlock()
    data class CodeBlock(val lang: String, val code: String) : MdBlock()
    data class Quote(val blocks: List<MdBlock>) : MdBlock()
    data class BulletList(val items: List<List<MdSpan>>, val ordered: Boolean) : MdBlock()
    data class TableBlock(val header: List<String>, val rows: List<List<String>>) : MdBlock()
    data class MathBlock(val formula: String) : MdBlock()
    object Divider : MdBlock()
    object Blank : MdBlock()
}

/** 行内样式片段 */
sealed class MdSpan {
    data class Text(val text: String) : MdSpan()
    data class Bold(val text: String) : MdSpan()
    data class Italic(val text: String) : MdSpan()
    data class Strikethrough(val text: String) : MdSpan()
    data class InlineCode(val code: String) : MdSpan()
    data class Link(val text: String, val url: String) : MdSpan()
    data class Image(val alt: String, val url: String) : MdSpan()
    data class Math(val formula: String) : MdSpan()
}

object MarkdownParser {

    // ---------------- 预编译正则 ----------------
    //
    // 【13.3 性能优化】原来这些正则全部写在解析循环里（`Regex("...").find(line)`）。
    // 每次调用都重新编译一个 Pattern，而流式渲染每帧都要重跑一次整份文本的解析
    // —— 长回答几百行时，等于每帧编译上千个正则，主线程被解析本身吃掉。
    // 预编译到伴生对象里，只编译一次，后续每次匹配都是纯查找。
    private val RE_DIVIDER = Regex("^\\s*([-*_])\\1{2,}\\s*$")
    private val RE_HEADING = Regex("^(#{1,6})\\s+(.*)$")
    private val RE_HEADING_PREFIX = Regex("^(#{1,6})\\s+")
    private val RE_TABLE_SEP = Regex("^\\s*\\|?[\\s:-]+\\|[\\s:|-]*$")
    private val RE_BULLET = Regex("^(\\s*)([-*+]|\\d+\\.)\\s+(.*)$")
    private val RE_BULLET_PREFIX = Regex("^(\\s*)([-*+]|\\d+\\.)\\s+")

    /** 解析整段文本为块列表 */
    fun parse(text: String): List<MdBlock> {
        val lines = text.replace("\r\n", "\n").split("\n")
        val out = ArrayList<MdBlock>()
        var i = 0

        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trimEnd()

            // 空行
            if (trimmed.isBlank()) {
                out.add(MdBlock.Blank)
                i++
                continue
            }

            // 代码块 ```lang
            if (trimmed.trimStart().startsWith("```")) {
                val lang = trimmed.trimStart().removePrefix("```").trim()
                val sb = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                    sb.append(lines[i]).append('\n')
                    i++
                }
                if (i < lines.size) i++   // 跳过结束 ```
                out.add(MdBlock.CodeBlock(lang, sb.toString().trimEnd('\n')))
                continue
            }

            // $$ 数学块
            // \[ ... \] 数学块（LaTeX 标准写法，模型常输出这种）
            if (trimmed.trimStart().startsWith("\\[")) {
                val body = trimmed.trimStart().removePrefix("\\[")
                // 单行 \[ ... \]
                if (body.trimEnd().endsWith("\\]")) {
                    out.add(MdBlock.MathBlock(body.trimEnd().removeSuffix("\\]").trim()))
                    i++
                    continue
                }
                val sb = StringBuilder(body)
                i++
                var closed = false
                while (i < lines.size) {
                    val l = lines[i]
                    if (l.trimEnd().endsWith("\\]")) {
                        sb.append('\n').append(l.trimEnd().removeSuffix("\\]"))
                        i++
                        closed = true
                        break
                    }
                    sb.append('\n').append(l)
                    i++
                }
                out.add(MdBlock.MathBlock(sb.toString().trim()))
                continue
            }

            if (trimmed.trimStart().startsWith("$$")) {
                val rest = trimmed.trimStart().removePrefix("$$")
                if (rest.trimEnd().endsWith("$$") && rest.trim() != "") {
                    // 单行 $$...$$
                    out.add(MdBlock.MathBlock(rest.trimEnd().removeSuffix("$$").trim()))
                    i++
                    continue
                }
                val sb = StringBuilder(rest)
                i++
                while (i < lines.size) {
                    val l = lines[i]
                    if (l.trimEnd().endsWith("$$")) {
                        sb.append('\n').append(l.trimEnd().removeSuffix("$$"))
                        i++
                        break
                    }
                    sb.append('\n').append(l)
                    i++
                }
                out.add(MdBlock.MathBlock(sb.toString().trim()))
                continue
            }

            // 分割线
            if (RE_DIVIDER.matches(line)) {
                out.add(MdBlock.Divider)
                i++
                continue
            }

            // 标题
            val h = RE_HEADING.find(line)
            if (h != null) {
                out.add(MdBlock.Heading(h.groupValues[1].length, parseInline(h.groupValues[2])))
                i++
                continue
            }

            // 表格：当前行含 | 且下一行是分隔行
            if (line.contains("|") && i + 1 < lines.size &&
                RE_TABLE_SEP.matches(lines[i + 1])) {
                val header = splitRow(line)
                i += 2
                val rows = ArrayList<List<String>>()
                while (i < lines.size && lines[i].contains("|") && lines[i].isNotBlank()) {
                    rows.add(splitRow(lines[i]))
                    i++
                }
                out.add(MdBlock.TableBlock(header, rows))
                continue
            }

            // 引用
            if (trimmed.trimStart().startsWith(">")) {
                val sb = StringBuilder()
                while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                    sb.append(lines[i].trimStart().removePrefix(">").removePrefix(" "))
                        .append('\n')
                    i++
                }
                out.add(MdBlock.Quote(parse(sb.toString())))
                continue
            }

            // 列表
            val bullet = RE_BULLET.find(line)
            if (bullet != null) {
                val ordered = bullet.groupValues[2].first().isDigit()
                val items = ArrayList<List<MdSpan>>()
                while (i < lines.size) {
                    val m = RE_BULLET.find(lines[i])
                    if (m == null) break
                    items.add(parseInline(m.groupValues[3]))
                    i++
                }
                out.add(MdBlock.BulletList(items, ordered))
                continue
            }

            // 普通段落：合并连续非空行
            val sb = StringBuilder()
            while (i < lines.size) {
                val l = lines[i]
                if (l.isBlank()) break
                if (l.trimStart().startsWith("```") || l.trimStart().startsWith(">")) break
                if (RE_HEADING_PREFIX.containsMatchIn(l)) break
                if (RE_BULLET_PREFIX.containsMatchIn(l)) break
                if (RE_DIVIDER.matches(l)) break
                if (l.contains("|") && i + 1 < lines.size &&
                    RE_TABLE_SEP.matches(lines[i + 1])) break
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(l)
                i++
            }
            if (sb.isNotEmpty()) {
                out.add(MdBlock.Paragraph(parseInline(sb.toString())))
            }
        }

        // 去掉首尾多余空块
        while (out.isNotEmpty() && out.first() is MdBlock.Blank) out.removeAt(0)
        while (out.isNotEmpty() && out.last() is MdBlock.Blank) out.removeAt(out.size - 1)
        return out
    }

    private fun splitRow(line: String): List<String> {
        var s = line.trim()
        if (s.startsWith("|")) s = s.substring(1)
        if (s.endsWith("|")) s = s.dropLast(1)
        return s.split("|").map { it.trim() }
    }

    /** 行内解析 */
    fun parseInline(text: String): List<MdSpan> {
        val out = ArrayList<MdSpan>()
        val sb = StringBuilder()
        var i = 0

        fun flush() {
            if (sb.isNotEmpty()) {
                out.add(MdSpan.Text(sb.toString()))
                sb.clear()
            }
        }

        while (i < text.length) {
            val c = text[i]

            // 行内代码
            if (c == '`') {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    flush()
                    out.add(MdSpan.InlineCode(text.substring(i + 1, end)))
                    i = end + 1
                    continue
                }
            }

            // 图片 ![alt](url)
            if (c == '!' && i + 1 < text.length && text[i + 1] == '[') {
                val close = text.indexOf(']', i + 2)
                if (close > 0 && close + 1 < text.length && text[close + 1] == '(') {
                    val rp = text.indexOf(')', close + 2)
                    if (rp > 0) {
                        flush()
                        out.add(MdSpan.Image(
                            text.substring(i + 2, close),
                            text.substring(close + 2, rp)
                        ))
                        i = rp + 1
                        continue
                    }
                }
            }

            // 链接 [text](url)
            if (c == '[') {
                val close = text.indexOf(']', i + 1)
                if (close > 0 && close + 1 < text.length && text[close + 1] == '(') {
                    val rp = text.indexOf(')', close + 2)
                    if (rp > 0) {
                        flush()
                        out.add(MdSpan.Link(
                            text.substring(i + 1, close),
                            text.substring(close + 2, rp)
                        ))
                        i = rp + 1
                        continue
                    }
                }
            }

            // 行内公式 \( ... \) 与 \[ ... \]
            if (c == '\\' && i + 1 < text.length && (text[i + 1] == '(' || text[i + 1] == '[')) {
                val opener = text[i + 1]
                val closer = if (opener == '(') "\\)" else "\\]"
                val end = text.indexOf(closer, i + 2)
                if (end > i + 2) {
                    flush()
                    out.add(MdSpan.Math(text.substring(i + 2, end)))
                    i = end + closer.length
                    continue
                }
            }

            if (c == '$') {
                if (i + 1 < text.length && text[i + 1] == '$') {
                    val end = text.indexOf("$$", i + 2)
                    if (end > i + 2) {
                        flush()
                        out.add(MdSpan.Math(text.substring(i + 2, end)))
                        i = end + 2
                        continue
                    }
                }
                val end = text.indexOf('$', i + 1)
                if (end > i + 1) {
                    flush()
                    out.add(MdSpan.Math(text.substring(i + 1, end)))
                    i = end + 1
                    continue
                }
            }

            // 粗体 ** 或 __
            if (i + 1 < text.length && (c == '*' || c == '_') && text[i + 1] == c) {
                val marker = "$c$c"
                val end = text.indexOf(marker, i + 2)
                if (end > i + 2) {
                    flush()
                    out.add(MdSpan.Bold(text.substring(i + 2, end)))
                    i = end + 2
                    continue
                }
            }

            // 删除线 ~~
            if (i + 1 < text.length && c == '~' && text[i + 1] == '~') {
                val end = text.indexOf("~~", i + 2)
                if (end > i + 2) {
                    flush()
                    out.add(MdSpan.Strikethrough(text.substring(i + 2, end)))
                    i = end + 2
                    continue
                }
            }

            // 斜体 *
            if (c == '*') {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1 && !text.substring(i + 1, end).contains(' ')) {
                    flush()
                    out.add(MdSpan.Italic(text.substring(i + 1, end)))
                    i = end + 1
                    continue
                }
            }

            sb.append(c)
            i++
        }
        flush()
        return out
    }

    /** 提取纯文本（用于分享 / TTS） */
    fun toPlainText(text: String): String {
        val blocks = parse(text)
        val sb = StringBuilder()
        for (b in blocks) {
            when (b) {
                is MdBlock.Paragraph -> sb.append(spansText(b.spans)).append('\n')
                is MdBlock.Heading -> sb.append(spansText(b.spans)).append('\n')
                is MdBlock.CodeBlock -> sb.append("（代码 ${b.lang}，共 ${b.code.lines().size} 行）\n")
                is MdBlock.Quote -> sb.append(b.blocks.joinToString("\n")).append('\n')
                is MdBlock.BulletList -> b.items.forEach { sb.append("· ").append(spansText(it)).append('\n') }
                is MdBlock.TableBlock -> {
                    sb.append(b.header.joinToString(" | ")).append('\n')
                    b.rows.forEach { sb.append(it.joinToString(" | ")).append('\n') }
                }
                is MdBlock.MathBlock -> sb.append("（公式）\n")
                MdBlock.Divider -> sb.append("———\n")
                MdBlock.Blank -> sb.append('\n')
            }
        }
        return sb.toString().trim()
    }

    private fun spansText(spans: List<MdSpan>): String = spans.joinToString("") {
        when (it) {
            is MdSpan.Text -> it.text
            is MdSpan.Bold -> it.text
            is MdSpan.Italic -> it.text
            is MdSpan.Strikethrough -> it.text
            is MdSpan.InlineCode -> it.code
            is MdSpan.Link -> it.text
            is MdSpan.Image -> it.alt
            is MdSpan.Math -> it.formula
        }
    }
}
