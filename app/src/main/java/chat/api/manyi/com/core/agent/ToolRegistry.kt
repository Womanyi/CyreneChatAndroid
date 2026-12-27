package chat.api.manyi.com.core.agent

/**
 * 工具注册表 —— 对齐 DSH 的工具集（13.3）
 *
 * ## 为什么这一版把工具重排了一遍
 *
 * 12.x 的工具是「想到一个加一个」攒出来的：12 个工具里 8 个在动文件，
 * 联网只有 fetch_url，没有任务清单、没有记忆、没有交付动作。
 * 结果模型的行为也跟着偏 —— 它只会读写文件，遇到该查的就干等。
 *
 * DSH 的工具集分成几类（文件 / 命令 / 联网 / 任务 / 记忆），
 * 每类都能独立完成一件事。这一版按同样的分类补齐，共 21 个：
 *
 * ```
 *   文件   list_files read_file write_file edit_file glob_files grep_files delete_file archive
 *   命令   run_script run_background job_output job_kill job_list
 *   联网   web_search research fetch_url weather
 *   任务   todo_write present_file
 *   记忆   memory_add memory_search
 * ```
 *
 * ## 为什么按权限过滤发生在「声明阶段」而不是「执行阶段」
 *
 * 只读模式下，如果还把 write_file 列给模型看，它会一次次尝试调用、
 * 一次次被拒绝 —— 既浪费 token，也让对话变得莫名其妙。
 * 正确做法是**根本不告诉它有这么个工具存在**：
 * 模型看到的工具列表就是它当前被允许做的事。
 *
 * 这比「允许调用但拒绝执行」干净得多，也和 DSH 的做法一致。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object ToolRegistry {

    // ================= 文件 =================

    val LIST_FILES = ToolSpec(
        name = "list_files",
        category = "文件",
        description = "列出工作区某个目录下有哪些文件和子目录。想知道手头有什么文件、或者确认自己刚写的文件在不在时用。",
        params = listOf(
            ToolParam(
                name = "path", type = "string",
                desc = "相对路径，留空表示工作区根目录",
                required = false, example = "\"\"",
            ),
            ToolParam(
                name = "recursive", type = "boolean",
                desc = "是否递归列出子目录，默认 false",
                required = false, example = "false",
            ),
        ),
        mutates = false,
    )

    val READ_FILE = ToolSpec(
        name = "read_file",
        category = "文件",
        description = "读取工作区里某个文件的文本内容。支持 docx / xlsx / pptx / pdf / doc / xls 等文档（会自动提取文字与表格），也支持代码和纯文本。文件很长时可以先用 offset / limit 读一段，看开头判断结构，再决定读哪里。",
        params = listOf(
            ToolParam(name = "path", type = "string", desc = "相对路径，如 docs/a.md 或 report.docx", example = "\"notes.md\""),
            ToolParam(
                name = "offset", type = "integer",
                desc = "从第几行开始读（1 开始），留空表示从头",
                required = false, example = "1",
            ),
            ToolParam(
                name = "limit", type = "integer",
                desc = "最多读多少行，留空表示整份（上限 2000 行）",
                required = false, example = "200",
            ),
        ),
        mutates = false,
    )

    val WRITE_FILE = ToolSpec(
        name = "write_file",
        category = "文件",
        description = "把内容写进工作区里的文件，文件不存在会自动创建（含父目录）。写 .docx / .xlsx / .pptx 时会生成**真正的 Office 文档**（不是改扩展名的纯文本）。内容用 Markdown 写法即可：docx 里 # 是标题、- 是列表；xlsx 里 | a | b | 是表格行、## 名称 会开新工作表；pptx 里 --- 分页。",
        params = listOf(
            ToolParam(name = "path", type = "string", desc = "相对路径，如 report.docx / data.xlsx / slides.pptx", example = "\"report.md\""),
            ToolParam(name = "content", type = "string", desc = "要写入的完整内容（Markdown 风格）", example = "\"# 标题\\n正文\""),
            ToolParam(
                name = "append", type = "boolean",
                desc = "true = 追加到文件末尾，默认 false（覆盖）。仅对纯文本有效",
                required = false, example = "false",
            ),
        ),
        mutates = true,
    )

    /**
     * 局部修改（13.3 新增，对齐 DSH 的 edit）。
     *
     * 为什么不能只靠 write_file：整份重写要求模型把文件内容完整复述一遍，
     * 长文件几乎必然丢内容。改一个词却重写整篇，是 12.x 最常见的「改坏了」来源。
     */
    val EDIT_FILE = ToolSpec(
        name = "edit_file",
        category = "文件",
        description = "对文件做**局部替换**：把 old_string 换成 new_string，其余内容一个字都不动。适合改一两行、修个错字、调个参数 —— 不要为了改一处就用 write_file 重写整份。old_string 要带足够上下文，确保在文件里**只出现一次**；确实要多处一起换时把 replace_all 设成 true。",
        params = listOf(
            ToolParam(name = "path", type = "string", desc = "要修改的文件相对路径", example = "\"notes.md\""),
            ToolParam(name = "old_string", type = "string", desc = "要被替换的原文（必须与文件里完全一致，含缩进）", example = "\"温度：26\""),
            ToolParam(name = "new_string", type = "string", desc = "替换成的新内容；留空表示删掉这段", example = "\"温度：24\""),
            ToolParam(
                name = "replace_all", type = "boolean",
                desc = "true = 替换全部出现的地方，默认 false（只允许唯一匹配）",
                required = false, example = "false",
            ),
        ),
        mutates = true,
    )

    val GLOB_FILES = ToolSpec(
        name = "glob_files",
        category = "文件",
        description = "按**文件名模式**找工作区里的文件，支持通配符：* 匹配任意字符、** 匹配多层目录、? 匹配单个字符。例：**/*.md、*.kt、src/**。只关心「有哪些这种文件」时用它，比 list_files 递归更精确。",
        params = listOf(
            ToolParam(name = "pattern", type = "string", desc = "通配符模式，如 **/*.md", example = "\"**/*.md\""),
            ToolParam(
                name = "path", type = "string",
                desc = "从哪个子目录开始找，留空表示工作区根目录",
                required = false, example = "\"docs\"",
            ),
        ),
        mutates = false,
    )

    val GREP_FILES = ToolSpec(
        name = "grep_files",
        category = "文件",
        description = "在工作区文件的**内容里**按正则搜索，返回命中的「文件:行号: 那一行」。想找「哪个文件提到过某个词 / 哪个函数定义在哪」时用。默认忽略大小写。",
        params = listOf(
            ToolParam(name = "pattern", type = "string", desc = "正则或普通关键词，如 TODO、fun\\s+main", example = "\"TODO\""),
            ToolParam(
                name = "path", type = "string",
                desc = "只在这个子目录里搜，留空表示整个工作区",
                required = false, example = "\"\"",
            ),
            ToolParam(
                name = "include", type = "string",
                desc = "只搜这类文件，如 *.kt 或 *.md，留空表示全部",
                required = false, example = "\"*.md\"",
            ),
        ),
        mutates = false,
    )

    val DELETE_FILE = ToolSpec(
        name = "delete_file",
        category = "文件",
        description = "删除工作区里的文件或目录。删除后文件会先进回收站，不是立刻永久消失。",
        params = listOf(
            ToolParam(name = "path", type = "string", desc = "要删除的相对路径", example = "\"old.txt\""),
        ),
        mutates = true,
    )

    val ARCHIVE = ToolSpec(
        name = "archive",
        category = "文件",
        description = "压缩或解压。把多个文件打包成一个 .zip 交付，或者解开用户上传的压缩包。",
        params = listOf(
            ToolParam(
                name = "action", type = "string",
                desc = "zip = 压缩，unzip = 解压",
                example = "\"zip\"", enumValues = listOf("zip", "unzip"),
            ),
            ToolParam(name = "path", type = "string", desc = "压缩时的目标 .zip 路径，或解压时的源 .zip 路径", example = "\"output.zip\""),
            ToolParam(
                name = "sources", type = "string",
                desc = "仅压缩时需要：要打包的路径，多个用逗号分隔；留空表示整个工作区",
                required = false, example = "\"a.md,b.md\"",
            ),
            ToolParam(
                name = "dest", type = "string",
                desc = "仅解压时需要：解压到哪个目录，留空表示解压到压缩包所在目录",
                required = false, example = "\"unpacked\"",
            ),
        ),
        mutates = true,
    )

    // ================= 命令 =================

    /**
     * 运行脚本（12.3）。
     *
     * 只对「完全权限」开放 —— 执行任意脚本等于把设备交出去，
     * 这一档之外不该有这种能力。
     */
    val RUN_SCRIPT = ToolSpec(
        name = "run_script",
        category = "命令",
        description = "在工作区里执行一段 shell 命令（sh）。适合批量改名、统计文件、做简单计算、跑现成的脚本文件。也可以 lang=python 跑 Python（应用内置的运行时）。注意 Android 的 sh 是精简版，没有 bash 和大部分 GNU 工具。",
        params = listOf(
            ToolParam(
                name = "script", type = "string",
                desc = "要执行的命令，如 \"echo hi > a.txt\"",
                example = "\"ls -la\"",
            ),
            ToolParam(
                name = "lang", type = "string",
                desc = "sh（默认）或 python",
                required = false, example = "\"sh\"",
                enumValues = listOf("sh", "python"),
            ),
        ),
        mutates = true,
    )

    /**
     * 后台任务（13.0）。
     *
     * 长命令扔到后台跑，主流程不等 —— 对齐 DSH 的后台任务模型。
     */
    val RUN_BACKGROUND = ToolSpec(
        name = "run_background",
        category = "命令",
        description = "在后台启动一段 shell 命令，立刻返回任务 id 而不等它跑完。适合耗时的批量操作（转几十个文件、清理大目录）。之后用 job_output 查进度。",
        params = listOf(
            ToolParam(name = "command", type = "string", desc = "要执行的命令", example = "\"sleep 5; echo done\""),
            ToolParam(
                name = "label", type = "string",
                desc = "给这个任务起个名字，方便之后认出来",
                required = false, example = "\"批量转换\"",
            ),
        ),
        mutates = true,
    )

    /** 查后台任务（对齐 DSH 的 job_output） */
    val JOB_OUTPUT = ToolSpec(
        name = "job_output",
        category = "命令",
        description = "查看后台任务的进度和输出。不传 task_id 就列出全部任务；传了就返回那一个的详情。任务还在跑的时候可以反复查，两次调用之间新增的输出会全部给你。",
        params = listOf(
            ToolParam(
                name = "task_id", type = "string",
                desc = "任务 id（可以只给前几位）。留空则列出全部",
                required = false, example = "\"a1b2c3\"",
            ),
        ),
        mutates = false,
    )

    /** 取消后台任务（对齐 DSH 的 job_kill） */
    val JOB_KILL = ToolSpec(
        name = "job_kill",
        category = "命令",
        description = "取消一个正在运行的后台任务。",
        params = listOf(
            ToolParam(name = "task_id", type = "string", desc = "任务 id", example = "\"a1b2c3\""),
        ),
        mutates = true,
    )

    /** 列出全部后台任务（对齐 DSH 的 job_list） */
    val JOB_LIST = ToolSpec(
        name = "job_list",
        category = "命令",
        description = "列出当前所有的后台任务及其状态（等待中 / 运行中 / 已完成 / 失败 / 已取消）。不确定有哪些任务在跑时先看这里。",
        params = emptyList(),
        mutates = false,
    )

    // ================= 联网 =================

    /**
     * 主动搜索（13.3 新增）。
     *
     * 11.0 起用的是「模型输出 [[SEARCH: 词]] → 客户端代搜」的被动通道，
     * 那条路一轮只能搜一次。改成工具之后，模型能在一轮里连着搜三四次、
     * 换关键词再搜 —— 这才是查资料的实际样子。
     */
    val WEB_SEARCH = ToolSpec(
        name = "web_search",
        category = "联网",
        description = "联网搜索，返回若干条结果摘要与来源链接。需要外部信息（新闻、价格、文档、别人的结论）时用它。一轮里可以多次调用，换关键词继续查；拿到链接后想看全文就用 fetch_url。",
        params = listOf(
            ToolParam(name = "query", type = "string", desc = "搜索词，越具体越好", example = "\"Kotlin 协程 超时取消\""),
        ),
        mutates = false,
        needsNet = true,
    )

    /** 多源调研：搜索 + 读正文，一次给一份证据包 */
    val RESEARCH = ToolSpec(
        name = "research",
        category = "联网",
        description = "围绕一个问题做多源调研：先搜，再挑最相关的几篇**读全文**，最后合成一份带来源的要点。适合「帮我查清楚某件事」这类需要交叉验证的问题，比单次 web_search 更完整，也更慢。",
        params = listOf(
            ToolParam(name = "question", type = "string", desc = "要查清的问题", example = "\"Android 15 的后台限制有哪些变化\""),
        ),
        mutates = false,
        needsNet = true,
    )

    /**
     * 抓取单个网页全文（13.1）。
     *
     * 搜索只给摘要；想读某一篇的正文时用这个。
     */
    val FETCH_URL = ToolSpec(
        name = "fetch_url",
        category = "联网",
        description = "读取某个网页的完整正文（不是摘要）。搜索结果只给了一句话、想看清那篇文章到底怎么写的时用它。只支持 http/https，纯 JS 渲染的站点可能拿不到内容。",
        params = listOf(
            ToolParam(
                name = "url", type = "string",
                desc = "完整的网页地址",
                example = "\"https://example.com/article\"",
            ),
        ),
        mutates = false,
    )

    /** 天气（对齐 DSH 的 weather，用 Open-Meteo，不需要 key） */
    val WEATHER = ToolSpec(
        name = "weather",
        category = "联网",
        description = "查某个城市的当前天气和未来几天预报（温度、体感、湿度、风速、降水概率）。用户问天气、或者要安排户外的事时用。",
        params = listOf(
            ToolParam(name = "location", type = "string", desc = "城市名，中文英文都行", example = "\"北京\""),
            ToolParam(
                name = "days", type = "integer",
                desc = "预报几天（1-7），默认 3",
                required = false, example = "3",
            ),
        ),
        mutates = false,
    )

    // ================= 任务 =================

    /**
     * 待办清单（对齐 DSH 的 todo_write）。
     *
     * 多步任务最怕「做着做着忘了还剩什么」。把计划写下来，
     * 每完成一步改一次状态，模型和用户都能看见进度。
     */
    val TODO_WRITE = ToolSpec(
        name = "todo_write",
        category = "任务",
        description = "创建或更新当前对话的任务清单。做需要三步以上的事情时，先列清单再动手，每完成一步就更新一次状态。整个清单每次都要完整传（不是只传变化的那一项）。status 只能是 pending / in_progress / completed。",
        params = listOf(
            ToolParam(
                name = "todos", type = "array",
                desc = "任务项数组，每项是 {\"content\":\"做什么\",\"status\":\"pending\"}",
                example = "[{\"content\":\"读取原始数据\",\"status\":\"completed\"},{\"content\":\"生成报告\",\"status\":\"in_progress\"}]",
            ),
        ),
        mutates = false,
    )

    /** 标记交付物（对齐 DSH 的 present） */
    val PRESENT_FILE = ToolSpec(
        name = "present_file",
        category = "任务",
        description = "把工作区里的某个文件标记为**交付物**，界面会给用户一张带「打开」按钮的卡片。文件做完后调用它，让用户一眼看到成品在哪。只标记，不改内容。",
        params = listOf(
            ToolParam(name = "path", type = "string", desc = "要交付的文件相对路径", example = "\"报告.docx\""),
            ToolParam(
                name = "note", type = "string",
                desc = "一句话说明这是什么",
                required = false, example = "\"三页的周报，含数据表\"",
            ),
        ),
        mutates = false,
    )

    // ================= 记忆 =================

    val MEMORY_ADD = ToolSpec(
        name = "memory_add",
        category = "记忆",
        description = "把值得长期记住的事记下来（用户的稳定偏好、约定、纠正过你的地方）。一条只写一件事，要能独立读懂。不要记临时信息、对话过程或敏感内容。",
        params = listOf(
            ToolParam(name = "text", type = "string", desc = "要记住的那件事，一句话说清", example = "\"用户偏好深色主题\""),
            ToolParam(
                name = "tags", type = "string",
                desc = "标签，多个用逗号分隔，方便以后检索",
                required = false, example = "\"偏好,界面\"",
            ),
        ),
        mutates = false,
    )

    val MEMORY_SEARCH = ToolSpec(
        name = "memory_search",
        category = "记忆",
        description = "在长期记忆里找旧事。用户说「你还记得…」、或者要接着以前做过的约定时，先查这里，别凭印象猜。",
        params = listOf(
            ToolParam(
                name = "query", type = "string",
                desc = "关键词；留空则返回最近记下的几条",
                required = false, example = "\"主题\"",
            ),
            ToolParam(
                name = "limit", type = "integer",
                desc = "最多返回几条，默认 8",
                required = false, example = "8",
            ),
        ),
        mutates = false,
    )

    /** 全部工具（顺序即提示词里的顺序，按分类聚在一起） */
    val ALL: List<ToolSpec> = listOf(
        // 文件
        LIST_FILES, READ_FILE, WRITE_FILE, EDIT_FILE,
        GLOB_FILES, GREP_FILES, DELETE_FILE, ARCHIVE,
        // 命令
        RUN_SCRIPT, RUN_BACKGROUND, JOB_OUTPUT, JOB_KILL, JOB_LIST,
        // 联网
        WEB_SEARCH, RESEARCH, FETCH_URL, WEATHER,
        // 任务
        TODO_WRITE, PRESENT_FILE,
        // 记忆
        MEMORY_ADD, MEMORY_SEARCH,
    )

    /** 分类顺序（提示词与设置页共用） */
    val CATEGORIES: List<String> = listOf("文件", "命令", "联网", "任务", "记忆")

    /** 旧名字 -> 新名字。老对话、老提示词里用过的那几个不能突然失效 */
    private val ALIASES: Map<String, String> = mapOf(
        "check_task" to "job_output",
        "cancel_task" to "job_kill",
    )

    /** 名字归一化（把旧名映射到新名） */
    fun canonicalName(name: String): String = ALIASES[name] ?: name

    /**
     * 按权限模式筛出「模型现在能看到」的工具。
     *
     * 规则很直白：
     *  · 对话模式：**只给联网类**（搜索 / 调研 / 读网页 / 天气）——
     *    它和「仅读取」不是同一件事，见下方说明
     *  · 仅读取：只给只读类（含文件读取）
     *  · 工作区修改：只读 + 写（沙箱内），**不含会执行命令的** ——
     *    写文件是可控的，跑任意命令不是
     *  · 完全权限：全部
     *
     * @param webEnabled 联网总开关。关着时**不列**搜索类工具 ——
     *   列出来它就会调，调了必然失败，然后它开始解释「我没有联网能力」，
     *   那段话会流进正文，用户就以为整个应用不能联网。
     */
    fun available(permission: ToolPermission, webEnabled: Boolean = true): List<ToolSpec> {
        // 这几种都是「跑命令」，只能完全权限用
        val execTools = setOf(RUN_SCRIPT.name, RUN_BACKGROUND.name, JOB_KILL.name)
        // 【13.9】对话模式 = 纯问答，只留联网。
        //
        // 原来 CHAT 和 READ_ONLY 走同一个分支（`ALL.filter { !it.mutates }`），
        // 两者给模型的工具完全一样 —— 那这个档位就没有存在的意义。
        //
        // 现在按名字区分：
        //  · 对话模式：只有联网类。它对应「我就想聊聊天、查点东西」，
        //    不该让模型去翻用户的工作区文件；
        //  · 仅读取：联网 + 文件读取。用户想让模型看资料时用这一档。
        //
        // 顺带把提示词里的工具说明也按同一份列表生成（见 ChatActivity），
        // 于是「对话模式下不告诉模型有文件工具」这件事自动成立 ——
        // 不列举、不描述、不提，模型根本不会想到去碰文件。
        val base = when (permission) {
            ToolPermission.CHAT -> ALL.filter { it.needsNet }
            ToolPermission.READ_ONLY -> ALL.filter { !it.mutates }
            ToolPermission.WORKSPACE -> ALL.filter { it.name !in execTools }
            ToolPermission.FULL -> ALL
        }
        return if (webEnabled) base else base.filter { !it.needsNet }
    }

    /** 按分类分组（设置页展示「支持哪些工具」用） */
    fun byCategory(permission: ToolPermission, webEnabled: Boolean = true): List<Pair<String, List<ToolSpec>>> =
        CATEGORIES.map { cat ->
            cat to available(permission, webEnabled).filter { it.category == cat }
        }.filter { it.second.isNotEmpty() }

    fun byName(name: String): ToolSpec? {
        val n = canonicalName(name)
        return ALL.firstOrNull { it.name == n }
    }
}
