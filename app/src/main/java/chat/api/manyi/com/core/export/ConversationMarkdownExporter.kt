package chat.api.manyi.com.core.export

import chat.api.manyi.com.core.model.ChatMessage
import chat.api.manyi.com.core.model.Conversation
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 把对话导出成 Markdown（清单第 27 项 · 首页出口）
 *
 * 输出格式固定为：
 *
 * ```
 * # {对话标题}
 *
 * > 模型：{model} · 创建：{yyyy-MM-dd HH:mm} · 消息数：{N}
 *
 * ## 用户
 *
 * {正文原文}
 *
 * ## 助手
 *
 * {正文原文，保留 Markdown 原文}
 * ```
 *
 * 设计取舍：
 *  · 正文一律原样直出，不做任何转义 / 截断 —— 助手回复本身就是 Markdown，
 *    再包一层代码块会毁掉标题、列表、表格，导出后就没法读了；
 *  · 只导出正文，不带思考过程与 token 统计，那是应用内调试信息；
 *  · 合并导出用 `---` 分隔，单个文件里的标题层级保持 `#` → `##`。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object ConversationMarkdownExporter {

    /** 文件名里不能出现的字符（Android / FAT32 / exFAT 交集） */
    private val ILLEGAL = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

    /** 文件名最大长度，避免超出文件系统 255 字节限制 */
    private const val MAX_NAME_LEN = 80

    /**
     * 生成安全的文件名（不含扩展名）。
     *
     * 中文要原样保留 —— 只在 MediaStore / SAF 不认的字符上替换成下划线，
     * 再把控制字符、首尾空白、结尾的点都清掉（Windows 侧同样安全）。
     */
    fun safeFileName(title: String, fallback: String = "对话"): String {
        var name = title.ifBlank { fallback }
        ILLEGAL.forEach { name = name.replace(it, '_') }
        // 控制字符（含换行、制表符）一律清掉
        name = name.filter { it.code >= 0x20 && it.code != 0x7F }
        // 折叠连续空格，裁掉首尾空白和结尾的点
        name = name.replace(Regex("[ \t]{2,}"), " ").trim().trimEnd('.')
        if (name.length > MAX_NAME_LEN) name = name.take(MAX_NAME_LEN).trim()
        return name.ifBlank { fallback }
    }

    /** 单个对话 → Markdown 文本 */
    fun toMarkdown(c: Conversation): String {
        val model = c.model.ifBlank {
            c.messages.lastOrNull { it.isAssistant && it.model.isNotBlank() }?.model.orEmpty()
        }.ifBlank { "未记录" }

        val sb = StringBuilder()
        sb.append("# ").append(c.title.ifBlank { "未命名对话" }).append("\n\n")
        sb.append("> 模型：").append(model)
            .append(" · 创建：").append(formatTime(c.createdAt))
            .append(" · 消息数：").append(c.messages.size)
            .append("\n\n")

        c.messages.forEach { m ->
            sb.append("## ").append(roleLabel(m)).append("\n\n")
            sb.append(m.content.trimEnd()).append("\n\n")
        }
        return sb.toString().trimEnd() + "\n"
    }

    /**
     * 多个对话合并成一个 Markdown。
     *
     * @param conversations 已按列表当前顺序排好的对话
     */
    fun mergeMarkdown(conversations: List<Conversation>): String {
        if (conversations.isEmpty()) return ""
        val sb = StringBuilder()
        sb.append("# 微涟对话导出\n\n")
        sb.append("> 共 ").append(conversations.size).append(" 个对话 · 导出于 ")
            .append(formatTime(System.currentTimeMillis()))
            .append(" · 由微涟 Chat 导出\n\n")

        conversations.forEachIndexed { idx, c ->
            if (idx > 0) sb.append("\n---\n\n")
            // 合并时把每个对话的一级标题降为二级，避免整份文件出现多个 H1
            sb.append(demoteHeading(toMarkdown(c)))
        }
        return sb.toString().trimEnd() + "\n"
    }

    /** 把正文里的一级 `# ` 标题降成 `## `，只有出现在行首时才处理 */
    private fun demoteHeading(md: String): String =
        md.lineSequence().joinToString("\n") { line ->
            if (line.startsWith("# ")) "#" + line else line
        }

    private fun roleLabel(m: ChatMessage): String = when (m.role) {
        "user" -> "用户"
        "assistant" -> "助手"
        "system" -> "系统"
        else -> "消息"
    }

    private fun formatTime(ts: Long): String {
        if (ts <= 0) return "未知"
        return runCatching {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(ts))
        }.getOrDefault("未知")
    }
}
