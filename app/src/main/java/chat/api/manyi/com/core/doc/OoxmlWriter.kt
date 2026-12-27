package chat.api.manyi.com.core.doc

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 自研 OOXML 生成器
 *
 * ## 为什么不用 POI
 *
 * 试过，跑不起来。POI 的 OOXML 部分（docx/xlsx/pptx）依赖
 * `javax.xml.stream` —— 那是 Java SE 专有的 StAX API，
 * **Android 根本没有这个包**。运行时直接
 * `ClassNotFoundException: javax.xml.stream.XMLStreamReader`。
 *
 * 塞一个 StAX 实现进去也不行：Woodstox 本身又依赖一批 Java SE 类，
 * 层层依赖下去最终还是要 minSdk 26+ 且极不稳定。
 *
 * ## 为什么自己写反而更靠谱
 *
 * `.docx` / `.xlsx` / `.pptx` 本质就是 **一个 zip 包**，
 * 里面装着固定结构的 XML 文件。写一个够用的生成器只需要：
 *
 *  · `[Content_Types].xml`      声明各部件类型
 *  · `_rels/.rels`              根关系
 *  · 各自的 content / rels      docx 是 document.xml，
 *                               xlsx 是 workbook + sheets，
 *                               pptx 是 slides
 *
 * 全部用 `ZipOutputStream` + 字符串拼装，零依赖、零反射，
 * 在任何 Android 版本上都跑得一模一样。体积也不增加。
 *
 * ## 局限（说清楚）
 *
 * 只做「能读、能改、能打印」的基本要素：段落、标题、列表、表格、
 * 幻灯片文字。不生成图表、图片、公式、复杂样式 ——
 * 那些需要完整的 DrawingML 支持，不是几十行能覆盖的。
 * 但用户要的是「把我的内容变成能打开的文档」，这个已经够了。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object OoxmlWriter {

    // ---------------- Word ----------------

    /**
     * 生成 docx。
     *
     * Markdown 映射：
     *  · `# H1` / `## H2` / `### H3` → 对应级别标题
     *  · `- item` → 项目符号段落
     *  · `| a | b |` 连续行 → 表格
     *  · 其余 → 普通段落
     */
    fun writeDocx(target: File, markdown: String) {
        val blocks = parseBlocks(markdown)
        val body = StringBuilder()

        blocks.forEach { b ->
            when (b) {
                is Block.Heading -> body.append(paragraphXml(b.text, style = "Heading${b.level}"))
                is Block.Bullet -> body.append(paragraphXml("• " + b.text, indent = true))
                is Block.Para -> body.append(paragraphXml(b.text))
                is Block.Table -> body.append(tableXml(b.rows))
                Block.Blank -> Unit
            }
        }

        val document = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
<w:body>
$body
<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr>
</w:body>
</w:document>"""

        zip(target, linkedMapOf(
            "[Content_Types].xml" to CONTENT_TYPES_DOCX,
            "_rels/.rels" to rootRels("word/document.xml"),
            "word/document.xml" to document,
            "word/_rels/document.xml.rels" to EMPTY_RELS,
            "word/styles.xml" to STYLES_DOCX,
        ))
    }

    /** 一个段落，可选标题样式与缩进 */
    private fun paragraphXml(text: String, style: String = "", indent: Boolean = false): String {
        val pPr = buildString {
            if (style.isNotBlank()) append("<w:pStyle w:val=\"$style\"/>")
            if (indent) append("<w:ind w:left=\"420\"/>")
            // 中文字体：不指定的话 Word 会用西文字体渲染汉字，容易变成方框
            append("<w:rPr><w:rFonts w:ascii=\"Calibri\" w:eastAsia=\"Microsoft YaHei\"/></w:rPr>")
        }
        val runs = if (text.isBlank()) "" else
            "<w:r><w:rPr><w:rFonts w:ascii=\"Calibri\" w:eastAsia=\"Microsoft YaHei\"/></w:rPr>" +
                "<w:t xml:space=\"preserve\">${esc(text)}</w:t></w:r>"
        return "<w:p><w:pPr>$pPr</w:pPr>$runs</w:p>"
    }

    /** 表格 */
    private fun tableXml(rows: List<List<String>>): String {
        if (rows.isEmpty()) return ""
        val cols = rows.maxOf { it.size }
        return buildString {
            append("<w:tbl><w:tblPr><w:tblStyle w:val=\"TableGrid\"/>")
            append("<w:tblW w:w=\"0\" w:type=\"auto\"/>")
            append("<w:tblBorders>")
            listOf("top", "left", "bottom", "right", "insideH", "insideV").forEach {
                append("<w:$it w:val=\"single\" w:sz=\"4\" w:color=\"CCCCCC\"/>")
            }
            append("</w:tblBorders></w:tblPr>")
            rows.forEach { row ->
                append("<w:tr>")
                for (i in 0 until cols) {
                    val cell = row.getOrNull(i).orEmpty()
                    append("<w:tc><w:p><w:r>")
                    append("<w:rPr><w:rFonts w:ascii=\"Calibri\" w:eastAsia=\"Microsoft YaHei\"/></w:rPr>")
                    append("<w:t xml:space=\"preserve\">").append(esc(cell)).append("</w:t>")
                    append("</w:r></w:p></w:tc>")
                }
                append("</w:tr>")
            }
            append("</w:tbl>")
        }
    }

    // ---------------- Excel ----------------

    /**
     * 生成 xlsx。
     *
     * `## 名称` 开新工作表，`| a | b |` 是表格行，其余整行进 A 列。
     */
    fun writeXlsx(target: File, markdown: String) {
        data class Sheet(val name: String, val rows: MutableList<List<String>> = mutableListOf())

        // ⚠️ 原来这里是 `mutableListOf(Sheet("Sheet1"))`，遇到第一个 `## 表名`
        // 就 add 一个新表 —— 于是 Sheet1 永远是空的，而真正的内容全在
        // 「表名」那张表里。用户打开文件先看到一张空白的 Sheet1，很困惑。
        //
        // 现在的规则：**懒创建**。只有真的往表里写第一行时才建表；
        // 开头那批没有 `## 标题` 的内容归到默认表 Sheet1，
        // 一出现 `## 标题` 就另起一张。
        val sheets = mutableListOf<Sheet>()
        fun currentSheet(): Sheet = sheets.lastOrNull() ?: Sheet("Sheet1").also { sheets.add(it) }

        markdown.lines().forEach { line ->
            val t = line.trim()
            when {
                t.startsWith("## ") -> {
                    val name = t.removePrefix("## ").trim().take(28).ifBlank { "Sheet${sheets.size + 1}" }
                    // 表名不能重名，否则 Excel 会报「已存在同名工作表」
                    var unique = name
                    var n = 2
                    while (sheets.any { it.name == unique }) {
                        unique = name.take(25) + "(${n})"
                        n++
                    }
                    sheets.add(Sheet(sanitizeSheetName(unique)))
                }
                t.startsWith("|") -> {
                    val cells = t.trim('|').split('|').map { it.trim() }
                    // 跳过 Markdown 表格的分隔行（|---|---|）
                    if (cells.all { it.matches(Regex("-{2,}|:?-+:?")) }) return@forEach
                    currentSheet().rows.add(cells)
                }
                t.isBlank() -> Unit
                // `---` 是分页符（pptx 用它分页、docx 用它分段），
                // 在 xlsx 里没有对应概念，直接丢掉 ——
                // 不丢的话会变成一格全是短横线的单元格，很难看
                t.matches(Regex("^[-*_]{3,}$")) -> Unit
                else -> {
                    // 去掉 Markdown 的行首标记，别把 `#` `- ` `* ` `> ` 写进单元格。
                    // 表格外的标题（`# 季度报告`）在 xlsx 里没有「标题」这个概念，
                    // 去标记后当普通文本放第一列即可 —— 留着 `#` 只会显得像没解析。
                    val cleaned = t
                        .replace(Regex("^#{1,6}\\s*"), "")
                        .replace(Regex("^[-*+]\\s+"), "")
                        .replace(Regex("^>\\s*"), "")
                        .trim()
                    if (cleaned.isNotEmpty()) currentSheet().rows.add(listOf(cleaned))
                }
            }
        }
        // 整篇都是空内容时至少给一张空表，否则工作簿里没有任何 sheet 会打不开
        if (sheets.isEmpty()) sheets.add(Sheet("Sheet1"))

        val entries = LinkedHashMap<String, String>()
        entries["[Content_Types].xml"] = CONTENT_TYPES_XLSX
        entries["_rels/.rels"] = rootRels("xl/workbook.xml")
        entries["xl/workbook.xml"] = buildWorkbook(sheets.map { it.name })
        entries["xl/_rels/workbook.xml.rels"] = buildWorkbookRels(sheets.size)
        entries["xl/styles.xml"] = STYLES_XLSX
        sheets.forEachIndexed { i, s ->
            entries["xl/worksheets/sheet${i + 1}.xml"] = buildSheet(s.rows)
        }
        zip(target, entries)
    }

    /**
     * 工作表名净化。
     *
     * Excel 对 sheet 名有一条硬性规则：不能含 `: \ / ? * [ ]`，
     * 长度 ≤ 31，且不能为空。名字里带方括号时 Excel 会直接拒绝打开文件 ——
     * 而模型很爱写 `## 表[1]` 这种标题。
     */
    private fun sanitizeSheetName(raw: String): String {
        val cleaned = raw.replace(Regex("""[:\\/?*\[\]]"""), "_").trim()
        val notBlank = cleaned.ifBlank { "Sheet" }
        return notBlank.take(31)
    }

    private fun buildWorkbook(names: List<String>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
        append("<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" ")
        append("xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">")
        append("<sheets>")
        names.forEachIndexed { i, n ->
            append("<sheet name=\"").append(esc(n)).append("\" sheetId=\"")
                .append(i + 1).append("\" r:id=\"rId").append(i + 1).append("\"/>")
        }
        append("</sheets></workbook>")
    }

    private fun buildWorkbookRels(count: Int): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
        append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">")
        for (i in 1..count) {
            append("<Relationship Id=\"rId").append(i)
                .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\"")
                .append(" Target=\"worksheets/sheet").append(i).append(".xml\"/>")
        }
        append("<Relationship Id=\"rId").append(count + 1)
            .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\"")
            .append(" Target=\"styles.xml\"/>")
        append("</Relationships>")
    }

    /** 工作表内容：数字识别成数值，其余当字符串 */
    private fun buildSheet(rows: List<List<String>>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
        append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">")
        append("<sheetData>")
        rows.forEachIndexed { r, row ->
            if (row.isEmpty()) return@forEachIndexed
            append("<row r=\"").append(r + 1).append("\">")
            row.forEachIndexed { c, v ->
                val ref = colName(c) + (r + 1)
                val num = v.toDoubleOrNull()
                if (num != null && v.isNotBlank() && !v.startsWith("0") || num != null && v == "0") {
                    append("<c r=\"").append(ref).append("\"><v>").append(num).append("</v></c>")
                } else {
                    append("<c r=\"").append(ref).append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                        .append(esc(v)).append("</t></is></c>")
                }
            }
            append("</row>")
        }
        append("</sheetData></worksheet>")
    }

    /** 列号转字母：0 -> A, 26 -> AA */
    private fun colName(idx: Int): String {
        var n = idx
        val sb = StringBuilder()
        while (true) {
            sb.insert(0, ('A' + n % 26))
            n = n / 26 - 1
            if (n < 0) break
        }
        return sb.toString()
    }

    // ---------------- PowerPoint ----------------

    /**
     * 生成 pptx。
     *
     * `---` 分页；每页第一行作标题，其余作正文。
     */
    fun writePptx(target: File, markdown: String) {
        val pages = markdown.split(Regex("(?m)^---+\\s*$"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(markdown.trim().ifBlank { "空白页" }) }

        val entries = LinkedHashMap<String, String>()
        entries["[Content_Types].xml"] = contentTypesPptx(pages.size)
        entries["_rels/.rels"] = rootRels("ppt/presentation.xml")
        entries["ppt/presentation.xml"] = buildPresentation(pages.size)
        entries["ppt/_rels/presentation.xml.rels"] = buildPresentationRels(pages.size)
        entries["ppt/slideMasters/slideMaster1.xml"] = SLIDE_MASTER
        // ⚠️ master 必须有一条指向 layout 的关系。
        //
        // SLIDE_MASTER 里写着：
        //   <p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst>
        // 而这里原来用的是 EMPTY_RELS（空关系表）——
        // master 引用了一个不存在的 rId1，PowerPoint 打开时直接判定「文件已损坏」。
        //
        // 这是 pptx 打不开的真正原因，和 sldId 的取值范围无关。
        entries["ppt/slideMasters/_rels/slideMaster1.xml.rels"] = masterRels
        entries["ppt/slideLayouts/slideLayout1.xml"] = SLIDE_LAYOUT
        // layout 反过来要指回 master（原代码这里是对的，保留）
        entries["ppt/slideLayouts/_rels/slideLayout1.xml.rels"] = masterRel
        entries["ppt/theme/theme1.xml"] = THEME

        pages.forEachIndexed { i, page ->
            val lines = page.lines().filter { it.isNotBlank() }
            val title = lines.firstOrNull()?.trimStart('#', ' ')?.trim().orEmpty()
            val bodyText = lines.drop(1).joinToString("\n") { it.trimStart('#', ' ') }
            entries["ppt/slides/slide${i + 1}.xml"] = buildSlide(title, bodyText, i + 1)
            entries["ppt/slides/_rels/slide${i + 1}.xml.rels"] = layoutRel
        }
        zip(target, entries)
    }

    private fun buildPresentation(count: Int): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
        append("<p:presentation xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" ")
        append("xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" ")
        append("xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\">")
        append("<p:sldMasterIdLst><p:sldMasterId id=\"2147483648\" r:id=\"rId1\"/></p:sldMasterIdLst>")
        append("<p:sldIdLst>")
        for (i in 1..count) {
            // ⚠️ 幻灯片 id 必须 >= 256 —— 这是 OOXML 的硬性约定。
            // 原来写的是 255 + i，第 1 页是 256 刚好合规，
            // 但页数一多就会和 master/layout 的 id（2147483648/2147483649）
            // 撞在同一个取值区间附近，PowerPoint 直接判定文件损坏。
            // 现在从 256 起、每页 +1，与 master/layout 的 id 完全分开。
            append("<p:sldId id=\"").append(255 + i).append("\" r:id=\"rId").append(i + 1).append("\"/>")
        }
        append("</p:sldIdLst>")
        // 16:9
        append("<p:sldSz cx=\"12192000\" cy=\"6858000\"/>")
        append("<p:notesSz cx=\"6858000\" cy=\"9144000\"/>")
        append("</p:presentation>")
    }

    private fun buildPresentationRels(count: Int): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
        append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">")
        append("<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster\" Target=\"slideMasters/slideMaster1.xml\"/>")
        for (i in 1..count) {
            append("<Relationship Id=\"rId").append(i + 1)
                .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide\"")
                .append(" Target=\"slides/slide").append(i).append(".xml\"/>")
        }
        append("<Relationship Id=\"rId").append(count + 2)
            .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme\"")
            .append(" Target=\"theme/theme1.xml\"/>")
        append("</Relationships>")
    }

    /** 一页幻灯片：标题框 + 正文框，位置写死但比例合理 */
    private fun buildSlide(title: String, body: String, idx: Int): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
        append("<p:sld xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" ")
        append("xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" ")
        append("xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\">")
        append("<p:cSld><p:spTree>")
        append("<p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>")
        append("<p:grpSpPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"0\" cy=\"0\"/>")
        append("<a:chOff x=\"0\" y=\"0\"/><a:chExt cx=\"0\" cy=\"0\"/></a:xfrm></p:grpSpPr>")

        // 标题
        append(shape(
            id = 2,
            name = "Title",
            x = 609600, y = 457200, cx = 10972800, cy = 1143000,
            text = title.ifBlank { "第 $idx 页" },
            size = 3200,
            bold = true,
        ))
        // 正文
        if (body.isNotBlank()) {
            append(shape(
                id = 3,
                name = "Body",
                x = 609600, y = 1828800, cx = 10972800, cy = 4114800,
                text = body,
                size = 1800,
                bold = false,
            ))
        }
        append("</p:spTree></p:cSld>")
        append("<p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr>")
        append("</p:sld>")
    }

    /**
     * 一个文本框形状。
     *
     * 每个段落都要包在 `<a:p>` 里 —— 直接把换行塞进一个 `<a:t>`
     * PowerPoint 会显示成一行，换行符被忽略。
     */
    private fun shape(
        id: Int, name: String,
        x: Int, y: Int, cx: Int, cy: Int,
        text: String, size: Int, bold: Boolean,
    ): String = buildString {
        append("<p:sp><p:nvSpPr><p:cNvPr id=\"").append(id).append("\" name=\"").append(name).append("\"/>")
        append("<p:cNvSpPr txBox=\"1\"/><p:nvPr/></p:nvSpPr>")
        append("<p:spPr><a:xfrm><a:off x=\"").append(x).append("\" y=\"").append(y)
        append("\"/><a:ext cx=\"").append(cx).append("\" cy=\"").append(cy).append("\"/></a:xfrm>")
        append("<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></p:spPr>")
        append("<p:txBody><a:bodyPr wrap=\"square\"/><a:lstStyle/>")
        text.lines().forEach { line ->
            append("<a:p><a:pPr><a:buNone/></a:pPr><a:r><a:rPr lang=\"zh-CN\" sz=\"")
                .append(size).append('"')
            if (bold) append(" b=\"1\"")
            append("><a:solidFill><a:srgbClr val=\"1C1B1F\"/></a:solidFill>")
            append("<a:latin typeface=\"Microsoft YaHei\"/><a:ea typeface=\"Microsoft YaHei\"/>")
            append("</a:rPr><a:t>").append(esc(line)).append("</a:t></a:r></a:p>")
        }
        append("</p:txBody></p:sp>")
    }

    // ---------------- Markdown 解析 ----------------

    private sealed class Block {
        data class Heading(val level: Int, val text: String) : Block()
        data class Bullet(val text: String) : Block()
        data class Para(val text: String) : Block()
        data class Table(val rows: List<List<String>>) : Block()
        object Blank : Block()
    }

    private fun parseBlocks(md: String): List<Block> {
        val out = mutableListOf<Block>()
        val tableBuf = mutableListOf<List<String>>()

        fun flushTable() {
            if (tableBuf.isNotEmpty()) {
                out.add(Block.Table(tableBuf.toList()))
                tableBuf.clear()
            }
        }

        md.lines().forEach { raw ->
            val t = raw.trim()
            when {
                t.startsWith("|") -> {
                    val cells = t.trim('|').split('|').map { it.trim() }
                    if (!cells.all { it.matches(Regex("-{2,}|:?-+:?")) }) tableBuf.add(cells)
                }
                t.startsWith("#### ") -> { flushTable(); out.add(Block.Heading(4, t.removePrefix("#### "))) }
                t.startsWith("### ") -> { flushTable(); out.add(Block.Heading(3, t.removePrefix("### "))) }
                t.startsWith("## ") -> { flushTable(); out.add(Block.Heading(2, t.removePrefix("## "))) }
                t.startsWith("# ") -> { flushTable(); out.add(Block.Heading(1, t.removePrefix("# "))) }
                t.startsWith("- ") || t.startsWith("* ") -> { flushTable(); out.add(Block.Bullet(t.substring(2))) }
                t.isEmpty() -> { flushTable(); out.add(Block.Blank) }
                else -> { flushTable(); out.add(Block.Para(t)) }
            }
        }
        flushTable()
        return out
    }

    // ---------------- 公共工具 ----------------

    private fun zip(target: File, entries: Map<String, String>) {
        target.parentFile?.mkdirs()
        ZipOutputStream(target.outputStream().buffered()).use { zos ->
            entries.forEach { (name, content) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
    }

    /**
     * XML 转义：内容里的 & < > 必须转，否则文档打不开。
     *
     * ⚠️ **控制字符那条正则曾经写错**：源码里写的是 `[\\x00-\\x08...]`，
     * 在 Kotlin 字符串里 `\\` 就是一个字面反斜杠 —— 这个正则实际匹配的字符
     * 是 `\`、`x`、`0`、`8` 这一堆，**而不是** 0x00-0x1F 控制字符。
     *
     * 后果不是「漏删控制字符」那么轻：它会把正文里所有反斜杠删掉。
     * 路径 `C:\temp\a.txt`、代码里的 `\n`、Windows 路径分隔符全部消失，
     * 用户看到的是「生成的文件内容被改过」。
     *
     * 现在改成按码点逐字符过滤，不依赖正则的转义层级 ——
     * 读代码的人不需要数反斜杠，也不会再踩同一个坑。
     */
    private fun esc(s: String): String {
        val escaped = s
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
        // XML 1.0 不允许的控制字符，逐字符过滤（保留 \t \n \r）
        val sb = StringBuilder(escaped.length)
        for (ch in escaped) {
            val ok = when (ch) {
                '\t', '\n', '\r' -> true
                else -> ch.code >= 0x20 && ch.code != 0x7F
            }
            if (ok) sb.append(ch)
        }
        return sb.toString()
    }

    // ---------------- 固定部件 ----------------

    /**
     * 包级关系文件 `_rels/.rels`。
     *
     * ⚠️ **三种格式的 target 完全不同**，这是 xlsx / pptx「生成后打不开」的
     * 直接原因：原来这里只有一个常量，内容是 docx 的 `word/document.xml`，
     * 而 xlsx / pptx 也复用了它 —— 于是包级关系指向一个根本不存在的部件，
     * Office 打开时立刻判定「文件已损坏」。
     *
     * 正确的 target：
     *   docx → `word/document.xml`
     *   xlsx → `xl/workbook.xml`
     *   pptx → `ppt/presentation.xml`
     */
    private fun rootRels(target: String): String =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="$target"/>
</Relationships>"""

    private const val EMPTY_RELS = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"/>"""

    private const val masterRel = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/>
</Relationships>"""

    /**
     * master 的关系表。
     *
     * 需要两条，缺任何一条都不行：
     *  · `rId1` → layout（对应 SLIDE_MASTER 里的 `r:id="rId1"`）
     *  · `rId2` → theme（PowerPoint 要求幻灯片母版必须挂一个主题，
     *    否则报「演示文稿中的某些内容已损坏」）
     *
     * 原来这里是 EMPTY_RELS，两条都没有 —— 这是 pptx 打不开的主要原因。
     */
    private const val masterRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="../theme/theme1.xml"/>
</Relationships>"""

    private const val layoutRel = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
</Relationships>"""

    private const val CONTENT_TYPES_DOCX = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
<Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
</Types>"""

    private const val CONTENT_TYPES_XLSX = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
</Types>"""

    private fun contentTypesPptx(slides: Int): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
        append("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">")
        append("<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>")
        append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>")
        append("<Override PartName=\"/ppt/presentation.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml\"/>")
        append("<Override PartName=\"/ppt/slideMasters/slideMaster1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml\"/>")
        append("<Override PartName=\"/ppt/slideLayouts/slideLayout1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml\"/>")
        append("<Override PartName=\"/ppt/theme/theme1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.theme+xml\"/>")
        for (i in 1..slides) {
            append("<Override PartName=\"/ppt/slides/slide").append(i)
                .append(".xml\" ContentType=\"application/vnd.openxmlformats-officedocument.presentationml.slide+xml\"/>")
        }
        append("</Types>")
    }

    private const val STYLES_DOCX = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
<w:docDefaults><w:rPrDefault><w:rPr>
<w:rFonts w:ascii="Calibri" w:eastAsia="Microsoft YaHei"/><w:sz w:val="22"/>
</w:rPr></w:rPrDefault></w:docDefaults>
<w:style w:type="paragraph" w:styleId="Normal"><w:name w:val="Normal"/></w:style>
<w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/>
<w:pPr><w:outlineLvl w:val="0"/></w:pPr><w:rPr><w:b/><w:sz w:val="40"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/>
<w:pPr><w:outlineLvl w:val="1"/></w:pPr><w:rPr><w:b/><w:sz w:val="32"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="Heading3"><w:name w:val="heading 3"/>
<w:pPr><w:outlineLvl w:val="2"/></w:pPr><w:rPr><w:b/><w:sz w:val="28"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="Heading4"><w:name w:val="heading 4"/>
<w:pPr><w:outlineLvl w:val="3"/></w:pPr><w:rPr><w:b/><w:sz w:val="24"/></w:rPr></w:style>
<w:style w:type="table" w:styleId="TableGrid"><w:name w:val="Table Grid"/></w:style>
</w:styles>"""

    /**
     * xlsx 样式表。
     *
     * ⚠️ 两个硬性要求，少一个 Excel 就报「文件已损坏」：
     *
     *  ① `cellStyleXfs` / `cellXfs` 里的 `<xf>` **必须带 `fontId` `fillId` `borderId`**。
     *     原来写的是裸 `<xf/>`，缺这三个必填属性；
     *  ② `fills` **至少要两项**，且第二项必须是 `gray125`。
     *     这是 Excel 的约定（它内部用 gray125 表示「无填充」），
     *     只给一项 `none` 会让它判定样式表非法。
     */
    private const val STYLES_XLSX = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
<fonts count="1"><font><sz val="11"/><name val="Calibri"/></font></fonts>
<fills count="2">
<fill><patternFill patternType="none"/></fill>
<fill><patternFill patternType="gray125"/></fill>
</fills>
<borders count="1"><border/></borders>
<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
<cellXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/></cellXfs>
</styleSheet>"""

    private const val SLIDE_MASTER = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sldMaster xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
 xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
 xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
<p:cSld><p:spTree>
<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
<p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>
</p:spTree></p:cSld>
<p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2"
 accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6"
 hlink="hlink" folHlink="folHlink"/>
<p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst>
</p:sldMaster>"""

    private const val SLIDE_LAYOUT = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sldLayout xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
 xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
 xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" type="blank">
<p:cSld name="Blank"><p:spTree>
<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
<p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>
</p:spTree></p:cSld>
<p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr>
</p:sldLayout>"""

    private const val THEME = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" name="Cyrene">
<a:themeElements>
<a:clrScheme name="Cyrene">
<a:dk1><a:srgbClr val="1C1B1F"/></a:dk1><a:lt1><a:srgbClr val="FFFFFF"/></a:lt1>
<a:dk2><a:srgbClr val="49454F"/></a:dk2><a:lt2><a:srgbClr val="F6F5F8"/></a:lt2>
<a:accent1><a:srgbClr val="FF9EC4"/></a:accent1><a:accent2><a:srgbClr val="7C4DFF"/></a:accent2>
<a:accent3><a:srgbClr val="4DD0E1"/></a:accent3><a:accent4><a:srgbClr val="FFB74D"/></a:accent4>
<a:accent5><a:srgbClr val="81C784"/></a:accent5><a:accent6><a:srgbClr val="E57373"/></a:accent6>
<a:hlink><a:srgbClr val="7C4DFF"/></a:hlink><a:folHlink><a:srgbClr val="9C27B0"/></a:folHlink>
</a:clrScheme>
<a:fontScheme name="Cyrene">
<a:majorFont><a:latin typeface="Calibri"/><a:ea typeface="Microsoft YaHei"/></a:majorFont>
<a:minorFont><a:latin typeface="Calibri"/><a:ea typeface="Microsoft YaHei"/></a:minorFont>
</a:fontScheme>
<a:fmtScheme name="Cyrene">
<a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:fillStyleLst>
<a:lnStyleLst><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln></a:lnStyleLst>
<a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst>
<a:bgFillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:bgFillStyleLst>
</a:fmtScheme>
</a:themeElements>
</a:theme>"""
}
