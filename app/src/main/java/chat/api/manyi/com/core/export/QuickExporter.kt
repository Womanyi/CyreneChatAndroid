package chat.api.manyi.com.core.export

import android.content.Context
import android.net.Uri
import chat.api.manyi.com.core.doc.DocumentWriter
import java.io.File

/**
 * 单条回答的快捷导出
 *
 * 对齐「聊天内容随手变成文件」这件事：模型写了一整篇，
 * 用户想存成 docx 交给同事、存成 py 直接跑、存成 html 丢浏览器里看。
 *
 * ## 格式从哪来
 *
 * 模型回答本身就是 Markdown。所以：
 *
 *  · `.md`    原样保存
 *  · `.html`  Markdown → HTML，自带最小样式，双击就能在浏览器里看
 *  · `.py` / `.cpp` / `.java` / `.js` / `.kt`
 *            **只抽出代码块**（用户要的是能跑的程序，不是带解释的长文）
 *  · `.docx` / `.xlsx` / `.pptx`
 *            交给 [DocumentWriter]，生成真正的 Office 文档
 *
 * ## 为什么代码类只抽代码块
 *
 * 模型答「帮我写一个爬虫」时，回答里 80% 是解释文字、20% 是代码。
 * 全导出成 .py 会得到一堆 `#` 注释和中文说明混在一起的东西 ——
 * 跑不起来。所以只取围栏代码块，多个块就按顺序拼，中间加分隔注释。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object QuickExporter {

    /** 支持的目标格式 */
    val FORMATS = listOf(
        "md" to "Markdown",
        "html" to "网页 HTML",
        "docx" to "Word 文档",
        "xlsx" to "Excel 表格",
        "pptx" to "PPT 演示",
        "py" to "Python 脚本",
        "cpp" to "C++ 源码",
        "java" to "Java 源码",
        "js" to "JavaScript",
        "kt" to "Kotlin 源码",
        "txt" to "纯文本",
    )

    /**
     * 生成导出文件。
     *
     * @return 生成的文件；失败返回 null
     */
    fun build(context: Context, markdown: String, format: String, baseName: String): File? =
        runCatching {
            val safe = baseName.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(40)
                .ifBlank { "回答" }
            val target = File(context.cacheDir, "$safe.$format")
            when (format) {
                // Office 三种走真正的文档生成器
                "docx", "xlsx", "pptx" -> {
                    val err = DocumentWriter.write(target, markdown)
                    if (err != null) return null
                }
                "py", "cpp", "java", "js", "kt" -> {
                    target.writeText(extractCode(markdown, format), Charsets.UTF_8)
                }
                "html" -> {
                    target.writeText(markdownToHtml(markdown), Charsets.UTF_8)
                }
                "txt" -> {
                    target.writeText(stripMarkdown(markdown), Charsets.UTF_8)
                }
                else -> {
                    target.writeText(markdown, Charsets.UTF_8)
                }
            }
            target
        }.getOrNull()

    /**
     * 抽取代码块。
     *
     * 优先取与目标语言匹配的块（```python / ```py / ```cpp…）；
     * 一个都没有时退回所有块；完全没有代码块就把全文当注释包起来 ——
     * 至少用户拿到的是一个语法合法、能打开看的文件。
     */
    fun extractCode(markdown: String, lang: String): String {
        val all = Regex("```([a-zA-Z0-9_+-]*)\\n([\\s\\S]*?)```")
            .findAll(markdown)
            .map { it.groupValues[1].lowercase() to it.groupValues[2] }
            .toList()

        if (all.isEmpty()) {
            return "# 这条回答里没有代码块，下面是原文\n\n" +
                markdown.lineSequence().joinToString("\n") { "# $it" }
        }

        val aliases = when (lang) {
            "py" -> setOf("python", "py", "python3")
            "cpp" -> setOf("cpp", "c++", "cc", "cxx")
            "js" -> setOf("js", "javascript", "node")
            "kt" -> setOf("kt", "kotlin")
            "java" -> setOf("java")
            else -> setOf(lang)
        }

        val matched = all.filter { it.first in aliases || it.first.isBlank() }
        val picked = if (matched.isNotEmpty()) matched else all

        return buildString {
            if (picked.size > 1) {
                append("// 本条回答共 ").append(picked.size).append(" 段代码，按出现顺序拼接\n\n")
            }
            picked.forEachIndexed { i, (blockLang, code) ->
                if (i > 0) {
                    append("\n\n// ---- 第 ").append(i + 1).append(" 段 ----\n\n")
                }
                append(code.trimEnd())
                if (blockLang.isNotBlank() && blockLang !in aliases) {
                    append("\n// （原代码块标注语言：").append(blockLang).append("）")
                }
            }
        }
    }

    /** Markdown -> 一份能直接打开的 HTML */
    fun markdownToHtml(md: String): String {
        val body = StringBuilder()
        var inCode = false
        var codeLang = ""
        val codeBuf = StringBuilder()

        md.lines().forEach { line ->
            if (line.trimStart().startsWith("```")) {
                if (!inCode) {
                    inCode = true
                    codeLang = line.trim().removePrefix("```").trim()
                    codeBuf.clear()
                } else {
                    inCode = false
                    body.append("<pre><code data-lang=\"").append(esc(codeLang))
                        .append("\">").append(esc(codeBuf.toString()))
                        .append("</code></pre>\n")
                }
                return@forEach
            }
            if (inCode) {
                codeBuf.append(line).append('\n')
                return@forEach
            }
            val t = line.trim()
            when {
                t.startsWith("#### ") -> body.append("<h4>").append(inline(t.removePrefix("#### "))).append("</h4>\n")
                t.startsWith("### ") -> body.append("<h3>").append(inline(t.removePrefix("### "))).append("</h3>\n")
                t.startsWith("## ") -> body.append("<h2>").append(inline(t.removePrefix("## "))).append("</h2>\n")
                t.startsWith("# ") -> body.append("<h1>").append(inline(t.removePrefix("# "))).append("</h1>\n")
                t.startsWith("- ") || t.startsWith("* ") ->
                    body.append("<li>").append(inline(t.substring(2))).append("</li>\n")
                t.startsWith("|") -> {
                    // 表格行：转成 <tr><td>
                    val cells = t.trim('|').split('|').map { it.trim() }
                    if (cells.all { it.matches(Regex("-{2,}|:?-+:?")) }) return@forEach
                    body.append("<tr>")
                    cells.forEach { body.append("<td>").append(inline(it)).append("</td>") }
                    body.append("</tr>\n")
                }
                t.isEmpty() -> body.append("<p></p>\n")
                else -> body.append("<p>").append(inline(t)).append("</p>\n")
            }
        }
        if (inCode) {
            body.append("<pre><code>").append(esc(codeBuf.toString())).append("</code></pre>")
        }

        return """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Cyrene 导出的回答</title>
<style>
  body { max-width: 780px; margin: 40px auto; padding: 0 20px;
         font-family: -apple-system, "Segoe UI", "Microsoft YaHei", sans-serif;
         line-height: 1.75; color: #1c1b1f; }
  h1,h2,h3,h4 { line-height: 1.3; margin-top: 1.6em; }
  pre { background: #f6f5f8; border-radius: 10px; padding: 14px 16px; overflow-x: auto; }
  code { font-family: "JetBrains Mono", Consolas, monospace; font-size: 0.92em; }
  p > code { background: #f0eef3; padding: 2px 5px; border-radius: 4px; }
  table { border-collapse: collapse; margin: 1em 0; }
  td, th { border: 1px solid #dcd9e0; padding: 7px 12px; }
  li { margin: 4px 0; }
  blockquote { border-left: 3px solid #d0a0c0; margin-left: 0; padding-left: 16px; color: #555; }
</style>
</head>
<body>
$body
</body>
</html>
        """.trimIndent()
    }

    private fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    /** 行内格式：粗体、行内代码、链接 */
    private fun inline(s: String): String {
        var t = esc(s)
        t = t.replace(Regex("`([^`]*)`"), "<code>$1</code>")
        t = t.replace(Regex("\\*\\*([^*]+)\\*\\*"), "<strong>$1</strong>")
        t = t.replace(Regex("!\\[([^\\]]*)\\]\\(([^)]*)\\)"), "<em>[图片：$1]</em>")
        t = t.replace(Regex("\\[([^\\]]*)\\]\\(([^)]*)\\)"), "<a href=\"$2\">$1</a>")
        return t
    }

    /** 去掉 Markdown 记号，留纯文字 */
    fun stripMarkdown(md: String): String = md
        .replace(Regex("```[a-zA-Z0-9_+-]*\\n"), "")
        .replace("```", "")
        .replace(Regex("(?m)^#{1,6}\\s*"), "")
        .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
        .replace(Regex("`([^`]*)`"), "$1")
        .replace(Regex("!\\[([^\\]]*)\\]\\([^)]*\\)"), "[图片：$1]")
        .replace(Regex("\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
        .trim()
}
