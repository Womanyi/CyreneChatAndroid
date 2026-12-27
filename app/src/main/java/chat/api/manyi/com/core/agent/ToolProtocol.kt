package chat.api.manyi.com.core.agent

import org.json.JSONObject

/**
 * 工具调用协议
 *
 * ## 为什么需要两条通道
 *
 * 标准的 function calling（`tools[]` + `tool_calls`）是最干净的做法，
 * 但它**不是所有上游都支持**：
 *
 *  · DeepSeek / OpenAI / 小米 MiMo —— 支持，走原生
 *  · MiniMax / Qoder / Trae / ZCode 等本项目接入的渠道 —— 大多不解析 tools，
 *    发了也白发，有的还会直接 400
 *
 * 前车之鉴就在搜索功能上：当初只做 tool_calls，结果「官方 API 能用、渠道全废」。
 * 所以这里从一开始就准备两条腿：
 *
 *  原生通道  请求带 `tools[]`，响应读 `tool_calls[].function`
 *  标记通道  提示词里约定 `[[TOOL: 名字 {参数}]]`，从正文里抠出来
 *
 * 两条通道产出同一个 [Call] 结构，执行器不关心它从哪来。
 *
 * ## 为什么标记要基于「整个缓冲区」匹配
 *
 * 流式分片会把 `[[TOOL: write_file {"path":"a.md"}]]` 切成七八段，
 * 逐 delta 正则永远匹配不到完整标记 —— 搜索功能踩过这个坑。
 * 这里只提供「从完整文本里找」的能力，由调用方在合适的时机用整个缓冲区来调。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object ToolProtocol {

    /** 标记前缀 */
    const val MARKER_PREFIX = "[[TOOL:"

    /** 标记后缀 */
    const val MARKER_SUFFIX = "]]"

    /** 完整标记的正则：`[[TOOL: 名字 {json}]]` */
    private val FULL = Regex(
        """\[\[TOOL:\s*([A-Za-z_][A-Za-z0-9_]*)\s*(\{[\s\S]*?\})?\s*\]\]"""
    )

    /**
     * XML 风格的调用：`<tool_call>{"name":..,"arguments":{..}}</tool_call>`
     *
     * 【为什么需要这个】
     * 有的渠道（实测 MiniMax）不吃我们约定的 `[[TOOL: …]]`，
     * 而是自作主张吐 XML 风格的 tool_call 块。不认它的话，
     * 这段标记会原样漏进气泡，用户看到的就是一堆 `</tool_call>` —— 
     * 既露了内部协议，又完全没法用。
     *
     * 所以多认一种方言。解析方式：先抠出标签内的 JSON，
     * 再按 {name, arguments} 或 {function:{name, arguments}} 两种形状取。
     */
    private val XML_CALL = Regex(
        """<tool_call>\s*(\{[\s\S]*?\})\s*</tool_call>""",
        RegexOption.IGNORE_CASE,
    )

    /** 只认前缀，用来判断「是不是开始输出标记了」 */
    private val PARTIAL = Regex("""\[\[\s*T?O?O?L?:?[^\]]*$|</?tool_call[^>]*$""")

    /** 一次工具调用 */
    data class Call(
        val name: String,
        val args: JSONObject,
        val raw: String,
    )

    /**
     * 从完整文本里找出所有工具调用。
     *
     * 两种方言都认：我们约定的 `[[TOOL: …]]`，和部分渠道自发的
     * `<tool_call>{json}</tool_call>`。先按约定的找，找到就不再看 XML ——
     * 同一条消息里两种都出现说明模型自己也很混乱，按约定的那份执行更可靠。
     *
     * @param text 通常是整轮的 streamBuf
     */
    fun parseAll(text: String): List<Call> {
        val ours = if (text.contains(MARKER_PREFIX)) {
            FULL.findAll(text).mapNotNull { m ->
                val name = m.groupValues[1]
                val jsonText = m.groupValues[2]
                val args = if (jsonText.isBlank()) {
                    JSONObject()
                } else {
                    runCatching { JSONObject(jsonText) }.getOrNull() ?: return@mapNotNull null
                }
                Call(name, args, m.value)
            }.toList()
        } else emptyList()
        if (ours.isNotEmpty()) return ours

        return XML_CALL.findAll(text).mapNotNull { m ->
            val obj = runCatching { JSONObject(m.groupValues[1]) }.getOrNull()
                ?: return@mapNotNull null
            val fn = obj.optJSONObject("function") ?: obj
            val name = fn.optString("name", "").takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val rawArgs = fn.opt("arguments") ?: fn.opt("parameters")
            val args = when (rawArgs) {
                is JSONObject -> rawArgs
                is String -> runCatching { JSONObject(rawArgs) }.getOrNull() ?: JSONObject()
                else -> JSONObject()
            }
            Call(name, args, m.value)
        }.toList()
    }

    /** 文本里有没有任何工具标记（含未闭合的残片） */
    fun looksLikeToolCall(text: String): Boolean =
        text.contains(MARKER_PREFIX) ||
            text.contains("<tool_call", ignoreCase = true) ||
            text.contains("</tool_call", ignoreCase = true) ||
            PARTIAL.containsMatchIn(text.takeLast(24))

    /**
     * 把文本里的工具标记全部剥掉。
     *
     * 界面上绝不能出现 `[[TOOL: ...]]` 或 `</tool_call>` 这种内部协议 ——
     * 那会让用户以为程序坏了。剥完可能变成空串，调用方要自己兜一句过渡语。
     *
     * 【13.9.2 修复「句子被缝在一起」】
     *
     * 原来是把标记直接替换成空串。当模型在**同一条消息里连着写多个
     * 工具调用**时，正文长这样：
     *
     * ```
     * 第一句正文[[TOOL: write_file {...}]]第二句正文[[TOOL: ...]]第三句
     * ```
     *
     * 全部替换成空串之后变成 `第一句正文第二句正文第三句` ——
     * 前后两段被硬缝在一起，读起来就是「句子断裂、像乱码」。
     *
     * 现在把标记换成**换行**，段落结构得以保留；再把连续空行压成一个，
     * 避免留一堆空档。
     */
    fun strip(text: String): String {
        val withBreaks = text
            .replace(FULL, "\n")
            .replace(XML_CALL, "\n")
            // 残留的孤立标签也要清：模型有时只吐开标签就停了
            .replace(Regex("""</?tool_call[^>]*>""", RegexOption.IGNORE_CASE), "\n")
        return withBreaks
            // 3 个以上换行（含空白行）压成 2 个
            .replace(Regex("""\n[ \t]*(?:\n[ \t]*)+\n"""), "\n\n")
            .replace(Regex("""[ \t]+\n"""), "\n")
            .trim()
    }

    /**
     * 从原生 tool_calls 数组解析。
     *
     * 兼容两种形状：
     *  · `[{function:{name,arguments}}]`  标准 OpenAI
     *  · `[{name, arguments}]`            部分厂商扁平化
     */
    fun parseNative(arr: org.json.JSONArray?): List<Call> {
        if (arr == null || arr.length() == 0) return emptyList()
        val out = mutableListOf<Call>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val fn = o.optJSONObject("function") ?: o
            // 名字为空就跳过这条（不是 break —— 后面可能还有合法调用）。
            // 用 takeIf 而不是 continue，是因为 continue 在内联 lambda 里不可用。
            val name = fn.optString("name", "").takeIf { it.isNotBlank() } ?: continue
            val rawArgs = fn.opt("arguments")
            val args = when (rawArgs) {
                is JSONObject -> rawArgs
                is String -> runCatching { JSONObject(rawArgs) }.getOrNull() ?: JSONObject()
                else -> JSONObject()
            }
            out.add(Call(name, args, o.toString()))
        }
        return out
    }

    /**
     * 生成提示词里的工具说明段。
     *
     * 只在「走标记通道」时需要 —— 原生通道靠 `tools[]` 数组，
     * 模型自己就知道格式，不必再讲一遍。
     *
     * 13.3 起**按分类分段**：文件 / 命令 / 联网 / 任务 / 记忆。
     * 一长串平铺的 21 个工具，模型容易只记住前几个；
     * 分组之后它知道「查资料」有一整类、「动文件」有另一整类，
     * 该用哪一类是先想清楚再挑，而不是从列表头部开始试。
     */
    fun promptBlock(tools: List<ToolSpec>, permission: ToolPermission): String {
        if (tools.isEmpty()) return ""
        return buildString {
            append("## 工作区与工具\n\n")
            append("你有一个工作区，可以真正读写文件、查资料、交付成果 —— ")
            append("不是只能嘴上说「你可以这么做」。\n\n")
            append("当前权限：**").append(permission.label).append("** — ")
            append(permission.summary).append("\n\n")

            // 按分类列出：顺序固定，空分类跳过
            tools.groupBy { it.category }.forEach { (category, list) ->
                append("### ").append(category).append('\n')
                list.forEach { append(it.promptBlock()) }
                append('\n')
            }

            append("### 怎么调用\n\n")
            append("需要调用工具时，**单独输出一行**，格式如下：\n\n")
            append("```\n")
            append(tools.first().usageLine()).append("\n")
            append("```\n\n")
            append("参数必须是合法 JSON，字符串要用双引号。\n")
            append("发出这一行之后**立刻停下**，不要在同一轮里继续往下写 —— ")
            append("你写下的内容会保留，等工具跑完我会把结果交还给你，你再接着写。\n")
            append("**一轮只发一个工具调用**，需要多步就连着几轮做，每轮看清结果再决定下一步。\n\n")

            append("### 交付文件的要求\n\n")
            append("· 用户要成品时，真的用 write_file 写到工作区，而不是把内容贴在聊天里\n")
            append("· 写完用 list_files 或 glob_files 确认文件确实在，这是「检查」这一步，别省\n")
            append("· 确认无误后用 present_file 把它标成交付物，用户会看到一张带「打开」的卡片\n")
            append("· 多个文件要打包时用 archive 压成 zip\n\n")

            append("### 改文件优先用 edit_file\n\n")
            append("只改一两行时**不要**用 write_file 重写整份 —— 长文件重写几乎必然丢内容。\n")
            append("用 edit_file 把旧的一段换成新的一段，其余原样保留；")
            append("`old_string` 要带够上下文，确保在文件里只出现一次。\n\n")

            append("### 能生成真正的 Office 文档\n\n")
            append("`write_file` 写 `.docx` / `.xlsx` / `.pptx` 时会生成**真格式**，")
            append("用 Word / Excel / PowerPoint 能直接打开和编辑。内容用 Markdown 写法：\n\n")
            append("· **docx**：`# 标题` 变大标题，`- 项` 变列表，其余是正文\n")
            append("· **xlsx**：`| a | b |` 是表格行，`## 表名` 开新工作表\n")
            append("· **pptx**：`---` 分页，每页第一段是标题、其余是正文\n\n")

            append("### 能读各种文档\n\n")
            append("`read_file` 支持 docx / xlsx / pptx / pdf / doc / xls / csv / 代码文件，")
            append("会自动提取文字和表格。**不要**因为「这是二进制文件」就拒绝读取 —— ")
            append("直接 read_file 就行。文件很长时可以先用 offset / limit 读一段看结构。\n\n")

            append("### 长任务放后台\n\n")
            append("要跑几十秒以上的命令（批量转换、大目录处理），用 `run_background` 启动，")
            append("它会立刻返回一个任务 id。之后用 `job_output` 查进度，")
            append("需要中止就用 `job_kill`。这样用户不用干等。\n\n")

            append("### 多步任务先列清单\n\n")
            append("要做三步以上的事，先用 `todo_write` 把计划写下来，")
            append("每完成一步更新一次状态。这既是给你自己看的进度表，也是给用户看的。\n\n")

            append("### 关于 Python\n\n")
            append("`run_script` 支持 `lang=\"python\"`，应用内置了 Python 运行时（设置里可检测/下载）。")
            append("如果执行时提示找不到运行时，**不要反复重试** —— ")
            append("直接告诉用户「需要在 设置 → 高级 → Python 运行环境 里下载」，")
            append("并把逻辑改写成 sh 能做的方式（awk / sed / bc 系统里都有）。\n\n")

            append("### 出错了自己修\n\n")
            append("工具调用失败是正常的事，不是终点：\n\n")
            append("· 报「文件不存在」→ 先用 list_files / glob_files 看实际有哪些文件，别猜路径\n")
            append("· 报「不是目录」→ 那个路径是文件，想列目录就换成父目录\n")
            append("· 报「拒绝访问工作区外」→ 路径越界了，改用工作区内的相对路径\n")
            append("· 报「old_string 找不到」→ 先 read_file 看原文，注意缩进和空格\n")
            append("· 参数填错 → 对照上面的参数表重填\n\n")
            append("**不要因为一次失败就停下来向用户道歉。** 先自己重试，")
            append("大多数失败改一个参数就能过。确实做不到时再说明原因。")
        }
    }
}
