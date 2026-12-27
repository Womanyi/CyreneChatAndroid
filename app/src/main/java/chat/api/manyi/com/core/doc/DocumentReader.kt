package chat.api.manyi.com.core.doc

import android.util.Log
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.hwpf.HWPFDocument
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.WorkbookFactory
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.apache.poi.xwpf.usermodel.XWPFDocument
import java.io.File

/**
 * 文档解析
 *
 * 把 docx / xlsx / pptx / pdf / doc / xls 变成模型能读的纯文本。
 *
 * ## 为什么要「转文本」而不是直接把文件丢给模型
 *
 * 绝大多数模型不接受二进制文档。能接受图片的（视觉模型）也不能读 docx。
 * 所以上传这类文件时，客户端必须自己先「读出来」——
 * 否则模型只会说「我看不到你的附件」，用户白等。
 *
 * ## 每种格式输出成什么样
 *
 * 目标不是「忠实还原排版」，而是**让模型看懂内容和结构**：
 *
 *  · **Word** 逐段输出正文，标题加 `#` 前缀，列表保留符号
 *  · **Excel** 每个 sheet 一段，用 Markdown 表格输出前 N 行
 *    （表格是模型最擅长读的格式，比 `a, b, c` 强得多）
 *  · **PPT** 每页一段，标出页码和标题，再列正文
 *  · **PDF** 按页提文本，页与页之间加分隔
 *
 * ## 为什么读表格要截断
 *
 * 一个 5 万行的 xlsx 全吐出来会瞬间撑爆上下文（几十万 token）。
 * 所以默认每个 sheet 只读前 200 行，并明确告诉模型「后面还有 N 行没读」——
 * 模型据此可以选择用别的工具去读特定区域，而不是假装看完了全部。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object DocumentReader {

    private const val TAG = "DocumentReader"

    /** 每个 sheet 最多读多少行 */
    private const val MAX_ROWS = 200

    /** 每段最多多少字符（防止一个巨型 docx 撑爆） */
    private const val MAX_CHARS = 60_000

    /** 支持的扩展名 */
    val SUPPORTED = setOf(
        "docx", "doc", "xlsx", "xls", "pptx", "ppt", "pdf",
        "md", "txt", "csv", "json", "html", "htm",
        "py", "kt", "java", "cpp", "c", "h", "js", "ts", "xml", "yaml", "yml",
    )

    /**
     * 解析结果。
     *
     * @param text 提取出的文本（已经是给模型看的格式）
     * @param truncated 是否被截断（要告诉模型）
     * @param note 额外说明（如「PDF 是扫描件，没有文字层」）
     */
    data class Parsed(
        val text: String,
        val kind: String,
        val truncated: Boolean = false,
        val note: String = "",
    ) {
        val ok: Boolean get() = text.isNotBlank()
    }

    /** 是否支持这个文件 */
    fun supports(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in SUPPORTED
    }

    /**
     * 解析一个文件。
     *
     * 不抛异常 —— 所有失败都收进 [Parsed.note]，调用方据此决定
     * 「提示用户」还是「静默跳过」。
     */
    fun read(file: File): Parsed {
        if (!file.isFile) return Parsed("", "unknown", note = "文件不存在")
        val ext = file.name.substringAfterLast('.', "").lowercase()
        return runCatching {
            when (ext) {
                "docx" -> readDocx(file)
                "doc" -> readDoc(file)
                "xlsx", "xls" -> readExcel(file)
                "pptx", "ppt" -> readPptx(file)
                "pdf" -> readPdf(file)
                "csv" -> readCsv(file)
                // 纯文本类：直接读，注意编码可能是 GBK
                else -> readPlainText(file)
            }
        }.getOrElse { t ->
            Log.w(TAG, "解析 ${file.name} 失败：${t.message}")
            Parsed(
                text = "",
                kind = ext,
                note = "解析失败：${t.javaClass.simpleName}: ${t.message ?: "未知错误"}",
            )
        }
    }

    // ---------------- Word ----------------

    private fun readDocx(file: File): Parsed {
        val out = StringBuilder()
        var chars = 0
        var truncated = false

        file.inputStream().buffered().use { input ->
            XWPFDocument(input).use { doc ->
                // 标题样式：POI 里 heading 的 style 形如 "Heading1" / "1"，
                // 用包含关系判断，避免不同 Word 版本拼法不一致
                doc.paragraphs.forEach { p ->
                    if (chars >= MAX_CHARS) { truncated = true; return@forEach }
                    val raw = p.text?.trim().orEmpty()
                    if (raw.isEmpty()) return@forEach
                    val style = runCatching { p.style?.lowercase().orEmpty() }.getOrDefault("")
                    val level = when {
                        style.contains("heading1") || style == "1" -> 1
                        style.contains("heading2") || style == "2" -> 2
                        style.contains("heading3") || style == "3" -> 3
                        else -> 0
                    }
                    if (level > 0) {
                        out.append("#".repeat(level)).append(' ').append(raw).append('\n')
                    } else {
                        out.append(raw).append('\n')
                    }
                    chars += raw.length
                }
                // 表格单独抽：写成 Markdown 表格，模型读起来最准
                doc.tables.forEachIndexed { ti, table ->
                    if (chars >= MAX_CHARS) { truncated = true; return@forEachIndexed }
                    out.append("\n[表格 ${ti + 1}]\n")
                    table.rows.forEach { row ->
                        val cells = row.tableCells.map { it.text?.trim().orEmpty() }
                        if (cells.any { it.isNotEmpty() }) {
                            out.append("| ").append(cells.joinToString(" | ")).append(" |\n")
                            chars += cells.sumOf { it.length }
                        }
                    }
                }
            }
        }
        return Parsed(out.toString().trim(), "docx", truncated)
    }

    private fun readDoc(file: File): Parsed {
        val out = StringBuilder()
        file.inputStream().buffered().use { input ->
            HWPFDocument(input).use { doc ->
                // HWPF 的 range.text 是方法不是属性（Java 侧 getText()），
                // Kotlin 里必须写成 text()
                val text = doc.range.text()
                out.append(text.replace(Regex("[\r\u0007]"), "\n").trim())
            }
        }
        val s = out.toString()
        val cut = s.length > MAX_CHARS
        return Parsed(
            if (cut) s.take(MAX_CHARS) else s,
            "doc",
            cut,
            // 老 .doc 是二进制格式，只能拿到纯文本，样式信息全丢 —— 要说明
            if (cut) "内容过长已截断" else "",
        )
    }

    // ---------------- Excel ----------------

    private fun readExcel(file: File): Parsed {
        val out = StringBuilder()
        var truncated = false
        var totalRows = 0

        file.inputStream().buffered().use { input ->
            WorkbookFactory.create(input).use { wb ->
                for (si in 0 until wb.numberOfSheets) {
                    if (totalRows >= MAX_ROWS * 3) { truncated = true; break }
                    val sheet = wb.getSheetAt(si)
                    out.append("\n## 工作表：").append(sheet.sheetName).append('\n')

                    val lastRow = sheet.lastRowNum
                    val limit = minOf(lastRow, MAX_ROWS - 1)
                    for (r in 0..limit) {
                        val row = sheet.getRow(r) ?: continue
                        val cells = mutableListOf<String>()
                        for (c in 0 until row.lastCellNum.coerceAtLeast(0)) {
                            val cell = row.getCell(c)
                            cells.add(cellToText(cell))
                        }
                        if (cells.any { it.isNotBlank() }) {
                            out.append("| ").append(cells.joinToString(" | ")).append(" |\n")
                            totalRows++
                        }
                    }
                    if (lastRow > limit) {
                        truncated = true
                        out.append("\n（该工作表共 ${lastRow + 1} 行，上面只读了前 ${limit + 1} 行）\n")
                    }
                }
            }
        }
        return Parsed(out.toString().trim(), "excel", truncated)
    }

    /** 单元格转文本，数字不要带 ".0" 尾巴 */
    private fun cellToText(cell: org.apache.poi.ss.usermodel.Cell?): String {
        if (cell == null) return ""
        return runCatching {
            when (cell.cellType) {
                CellType.STRING -> cell.stringCellValue?.trim().orEmpty()
                CellType.NUMERIC -> {
                    val d = cell.numericCellValue
                    if (d == d.toLong().toDouble()) d.toLong().toString()
                    else "%.4f".format(d).trimEnd('0').trimEnd('.')
                }
                CellType.BOOLEAN -> if (cell.booleanCellValue) "TRUE" else "FALSE"
                CellType.FORMULA -> runCatching { cell.stringCellValue }.getOrElse {
                    cell.numericCellValue.toString()
                }
                else -> ""
            }
        }.getOrDefault("")
    }

    // ---------------- PowerPoint ----------------

    private fun readPptx(file: File): Parsed {
        val out = StringBuilder()
        var truncated = false
        var chars = 0

        file.inputStream().buffered().use { input ->
            XMLSlideShow(input).use { ppt ->
                ppt.slides.forEachIndexed { idx, slide ->
                    if (chars >= MAX_CHARS) { truncated = true; return@forEachIndexed }
                    out.append("\n## 第 ").append(idx + 1).append(" 页\n")
                    slide.shapes.forEach { shape ->
                        // 只抽文字形状；图片/线条没有文本可抽。
                        // 注意 TextShape 带两个泛型参数，写裸类名在 Kotlin 里会报错。
                        val tx = runCatching {
                            (shape as? org.apache.poi.sl.usermodel.TextShape<*, *>)?.text
                        }.getOrNull()
                        if (!tx.isNullOrBlank()) {
                            out.append(tx.trim()).append('\n')
                            chars += tx.length
                        }
                    }
                }
            }
        }
        return Parsed(out.toString().trim(), "pptx", truncated)
    }

    // ---------------- PDF ----------------

    private fun readPdf(file: File): Parsed {
        val out = StringBuilder()
        var chars = 0
        var truncated = false
        var pages = 0

        // pdfbox-android 必须先加载字体资源，否则提字时会崩
        runCatching { com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(null) }

        file.inputStream().buffered().use { input ->
            com.tom_roush.pdfbox.pdmodel.PDDocument.load(input).use { doc ->
                pages = doc.numberOfPages
                val stripper = com.tom_roush.pdfbox.text.PDFTextStripper()
                for (p in 1..pages) {
                    if (chars >= MAX_CHARS) { truncated = true; break }
                    stripper.startPage = p
                    stripper.endPage = p
                    val txt = runCatching { stripper.getText(doc) }.getOrNull().orEmpty()
                    if (txt.isNotBlank()) {
                        out.append("\n--- 第 ").append(p).append(" 页 ---\n")
                        out.append(txt.trim()).append('\n')
                        chars += txt.length
                    }
                }
            }
        }

        val text = out.toString().trim()
        // 扫描件（图片型 PDF）没有文字层，提出来是空的 —— 这种情况要明确说
        val note = if (text.isBlank()) {
            "这份 PDF 没有可提取的文字（可能是扫描件或纯图片），无法读取内容。"
        } else ""
        return Parsed(text, "pdf", truncated, note)
    }

    // ---------------- 纯文本类 ----------------

    private fun readCsv(file: File): Parsed {
        val raw = readTextSmart(file)
        val lines = raw.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return Parsed("", "csv")
        val out = StringBuilder()
        lines.take(MAX_ROWS + 1).forEach { line ->
            // CSV 逗号分隔 -> Markdown 表格
            out.append("| ").append(line.split(',').joinToString(" | ")).append(" |\n")
        }
        val truncated = lines.size > MAX_ROWS + 1
        if (truncated) out.append("\n（共 ${lines.size} 行，只读了前 ${MAX_ROWS + 1} 行）")
        return Parsed(out.toString(), "csv", truncated)
    }

    private fun readPlainText(file: File): Parsed {
        val raw = readTextSmart(file)
        val truncated = raw.length > MAX_CHARS
        return Parsed(
            if (truncated) raw.take(MAX_CHARS) else raw,
            "text",
            truncated,
            if (truncated) "内容过长已截断" else "",
        )
    }

    /**
     * 读文本，自动处理编码。
     *
     * 中文环境里 txt/csv 很可能是 GBK —— 直接按 UTF-8 读会得到一屏乱码，
     * 模型看到乱码会开始瞎猜内容。所以先试 UTF-8，出现替换字符就换 GBK。
     */
    private fun readTextSmart(file: File): String {
        val bytes = file.readBytes()
        val utf8 = String(bytes, Charsets.UTF_8)
        // U+FFFD 是解码失败的信号
        return if (utf8.contains('\uFFFD')) {
            val gbk = runCatching { String(bytes, charset("GBK")) }.getOrNull()
            if (gbk != null && !gbk.contains('\uFFFD')) gbk else utf8
        } else utf8
    }
}
