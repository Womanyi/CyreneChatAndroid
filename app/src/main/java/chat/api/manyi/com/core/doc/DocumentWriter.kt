package chat.api.manyi.com.core.doc

import android.util.Log
import org.apache.poi.xslf.usermodel.SlideLayout
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.apache.poi.xwpf.usermodel.XWPFDocument
import java.io.File

/**
 * 文档生成
 *
 * 把模型给的文本写成真正的 docx / xlsx / pptx —— 不是改了扩展名的纯文本。
 *
 * ## 为什么必须生成「真格式」
 *
 * 用户要的是能用 Word 打开、能编辑、能打印的东西。
 * 如果只是把文本存成 `.docx`，Office 打开时会报「文件已损坏」，
 * 那种「交付」比不交付更糟 —— 用户以为拿到了，其实一堆打不开的垃圾。
 *
 * ## 输入约定
 *
 * 统一收 Markdown 风格的结构，因为它天然表达层级：
 *
 *  · docx  `# 标题` → Heading1，`- 项` → 项目符号，其余为正文
 *  · xlsx  `| a | b |` 表格行 → 单元格；`## 表名` 开新 sheet
 *  · pptx  `---` 分页；每页第一段作标题，其余作正文
 *
 * 这样模型不需要学一套专用 DSL，它本来就在用 Markdown 写东西。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object DocumentWriter {

    private const val TAG = "DocumentWriter"

    /**
     * 生成文档。
     *
     * 【13.0 关键决策】docx / xlsx / pptx 全部交给自研的 [OoxmlWriter]，
     * 不用 POI 生成。
     *
     * 原因：POI 的 OOXML 部分依赖 `javax.xml.stream`（Java SE 专有的 StAX），
     * Android 没有这个包，运行时直接 ClassNotFoundException。
     * 实测确认过，不是配置问题。
     *
     * OOXML 本质就是 zip + 固定结构 XML，自己写完全可行，
     * 而且零依赖、体积不涨、在任何 Android 版本上行为一致。
     *
     * @param target 目标文件（扩展名决定格式）
     * @param content Markdown 风格内容
     * @return null 表示成功，否则是失败原因
     */
    fun write(target: File, content: String): String? {
        val ext = target.name.substringAfterLast('.', "").lowercase()
        return runCatching {
            target.parentFile?.mkdirs()
            when (ext) {
                "docx" -> { OoxmlWriter.writeDocx(target, content); null }
                "xlsx" -> { OoxmlWriter.writeXlsx(target, content); null }
                "pptx" -> { OoxmlWriter.writePptx(target, content); null }
                else -> "不支持生成 .$ext 文档（支持 docx / xlsx / pptx）"
            }
        }.getOrElse { t ->
            Log.w(TAG, "生成 ${target.name} 失败：${t.message}")
            "${t.javaClass.simpleName}: ${t.message ?: "未知错误"}"
        }
    }

    /** 能否生成这种格式 */
    fun canWrite(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in setOf("docx", "xlsx", "pptx")
    }

    // ---------------- Word ----------------

    private fun writeDocx(target: File, content: String) {
        XWPFDocument().use { doc ->
            content.lines().forEach { line ->
                val t = line.trimEnd()
                when {
                    t.startsWith("### ") -> addHeading(doc, t.removePrefix("### "), 3)
                    t.startsWith("## ") -> addHeading(doc, t.removePrefix("## "), 2)
                    t.startsWith("# ") -> addHeading(doc, t.removePrefix("# "), 1)
                    // 列表项：保留符号，用普通段落 + 缩进近似
                    t.startsWith("- ") || t.startsWith("* ") -> {
                        val p = doc.createParagraph()
                        p.indentationLeft = 420   // 约 0.42cm，看起来像缩进
                        p.createRun().setText("• " + t.substring(2))
                    }
                    t.isBlank() -> doc.createParagraph()   // 空行保留视觉间隔
                    else -> doc.createParagraph().createRun().setText(t)
                }
            }
            target.outputStream().buffered().use { doc.write(it) }
        }
    }

    private fun addHeading(doc: XWPFDocument, text: String, level: Int) {
        val p = doc.createParagraph()
        // 用样式名而不是手动设字号：这样在 Word 里还能用「导航窗格」跳转
        runCatching { p.style = "Heading$level" }
        val r = p.createRun()
        r.setText(text)
        r.isBold = true
        // 样式没生效时至少有字号差异
        r.fontSize = when (level) { 1 -> 20; 2 -> 16; else -> 14 }
    }

    // ---------------- Excel ----------------

    private fun writeXlsx(target: File, content: String) {
        XSSFWorkbook().use { wb ->
            var sheet = wb.createSheet("Sheet1")
            var rowIdx = 0
            var sheetCount = 1

            fun newSheet(name: String) {
                sheet = wb.createSheet(name.take(28))
                sheetCount++
                rowIdx = 0
            }

            content.lines().forEach { line ->
                val t = line.trim()
                when {
                    // "## 名称" 开一个新工作表
                    t.startsWith("## ") -> newSheet(t.removePrefix("## ").trim())
                    // Markdown 表格行
                    t.startsWith("|") -> {
                        val cells = t.trim('|').split('|').map { it.trim() }
                        // 跳过分隔行 |---|---|
                        if (cells.all { it.matches(Regex("-{2,}|:?-+:?")) }) return@forEach
                        val row = sheet.createRow(rowIdx++)
                        cells.forEachIndexed { i, v ->
                            row.createCell(i).setCellValue(v)
                        }
                    }
                    t.isBlank() -> Unit
                    // 非表格内容：整行放进一个单元格，别丢信息
                    else -> {
                        val row = sheet.createRow(rowIdx++)
                        row.createCell(0).setCellValue(t)
                    }
                }
            }

            // 按内容估个列宽，否则默认 8 字符宽什么都看不见
            for (i in 0 until sheetCount) Unit
            runCatching {
                val s = wb.getSheetAt(0)
                if (s.physicalNumberOfRows > 0) {
                    val cols = s.getRow(0)?.lastCellNum?.toInt() ?: 1
                    for (c in 0 until cols) s.setColumnWidth(c, 4000)
                }
            }
            target.outputStream().buffered().use { wb.write(it) }
        }
    }

    // ---------------- PowerPoint ----------------

    private fun writePptx(target: File, content: String) {
        XMLSlideShow().use { ppt ->
            // 用「标题 + 内容」版式；拿不到就退回空白版式手动加文本框
            val layout = runCatching {
                ppt.slideMasters.firstOrNull()?.getLayout(SlideLayout.TITLE_AND_CONTENT)
            }.getOrNull()

            // "---" 分页；没有分隔符就整篇一页
            val pages = content.split(Regex("(?m)^---+\\s*$"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .ifEmpty { listOf(content.trim()) }

            pages.forEachIndexed { pageIdx, page ->
                val slide = if (layout != null) ppt.createSlide(layout) else ppt.createSlide()
                val lines = page.lines().filter { it.isNotBlank() }
                val title = lines.firstOrNull()
                    ?.trimStart('#', ' ')?.trim()
                    .orEmpty()
                    .ifBlank { "第 ${pageIdx + 1} 页" }
                val body = lines.drop(1).joinToString("\n") { it.trimStart('#', ' ') }

                // 按占位符顺序填：第一个放标题，其余放正文。
                // 不用 java.awt.Rectangle —— Android 上根本没有 AWT，
                // 那个包依赖 java.desktop 模块，编译期就会报
                // "Cannot access class java.awt.geom.Rectangle2D"。
                // 版式自带的占位符已经定好位置，比手动画框更好：
                // 用户在 PowerPoint 里能直接编辑，样式也统一。
                var idx = 0
                slide.placeholders.forEach { ph ->
                    val text = when (idx) {
                        0 -> title
                        else -> body
                    }
                    if (text.isNotBlank()) {
                        runCatching { ph.text = text }
                    }
                    idx++
                }
            }
            target.outputStream().buffered().use { ppt.write(it) }
        }
    }
}
