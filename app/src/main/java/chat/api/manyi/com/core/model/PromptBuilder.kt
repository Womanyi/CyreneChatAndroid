package chat.api.manyi.com.core.model

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 系统提示词组装
 *
 * 为什么需要单独一层：
 *
 * 模型没有「现在几点」的概念。不告诉它时间，它遇到任何时效性问题
 * （「原神最新版本」「今天天气」「今年是哪年」）都只能回答
 * 「我的训练数据截止……」，或者干脆编一个日期 —— 后者更糟。
 *
 * 所以每次请求都要把当前时间注入系统提示词。但注入必须干净：
 *
 *  1. 格式固定、位置固定，模型才认得出这是「环境信息」而不是用户要求；
 *  2. 要有开关，用户想完全控制提示词时可以关掉；
 *  3. 时区取设备本地时区，而不是硬编码北京时间 ——
 *     用户可能在别的时区，硬编码会让模型算错。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object PromptBuilder {

    /**
     * 搜索调用标记。
     *
     * 为什么用正文标记而不是标准 `tool_calls`：
     * 第三方渠道（MiniMax / Qoder / Gemini / Trae…）走本项目自己的
     * [chat.api.manyi.com.core.auth.ChannelClient]，那里目前完全没有
     * 解析 tool_calls 的代码，且很多渠道本身不支持 function calling。
     * 用正文标记一处改动就能覆盖「官方 API + 全部渠道」，
     * 不必为五种协议各写一遍，也不会出现「官方能用、渠道全废」。
     *
     * 用双中括号 + 大写关键字：正文里几乎不会自然出现，
     * 又比纯 JSON 好写、好剪切。
     */
    const val WEB_SEARCH_MARKER_PREFIX = "[[SEARCH: "
    const val WEB_SEARCH_MARKER_SUFFIX = "]]"

    /** 匹配完整标记的正则（非贪婪、含换行容错） */
    private val MARKER_REGEX = Regex(
        """\[\[\s*SEARCH\s*[:：]\s*(.{1,200}?)\s*\]\]""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    /** 正文里是否出现了（可能是完整的）搜索标记 */
    fun containsSearchMarker(text: String): Boolean =
        MARKER_REGEX.containsMatchIn(text) || looksLikePartialMarker(text)

    /**
     * 是否像一个「还没输出完」的标记前缀。
     *
     * 流式输出会把 `[[SEARCH: xx]]` 切成好几片，
     * 逐片匹配会漏掉 —— 所以调用方要先缓冲，再用这里判断
     * 「现在够不够判断」。这里只在末尾做判断：
     * 只要尾部是标记前缀的真前缀，就还有可能是标记。
     */
    fun looksLikePartialMarker(text: String): Boolean {
        val tail = text.takeLast(12)
        if (!tail.contains("[[")) return false
        val frag = tail.substring(tail.lastIndexOf("[["))
        val head = WEB_SEARCH_MARKER_PREFIX
        // [[SEARCH: 的前缀匹配，以及刚好只写了 [[SEARCH 的情况
        return head.startsWith(frag, ignoreCase = true) ||
                head.trimEnd().startsWith(frag.trimEnd(), ignoreCase = true) ||
                frag.equals("[[SEARCH", ignoreCase = true) ||
                frag.equals("[[SEARCH:", ignoreCase = true) ||
                frag.equals("[[ SEARCH", ignoreCase = true)
    }

    /**
     * 取出第一个搜索词；没有则 null。
     */
    fun extractSearchQuery(text: String): String? =
        MARKER_REGEX.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }

    /**
     * 把标记从正文里剥掉。
     *
     * 模型不一定乖乖只输出标记 —— 有时会「标记 + 正文」一起写。
     * 标记绝不能漏进最终气泡，否则用户会看到一串奇怪的方括号。
     * 未闭合的残片也一并清掉。
     */
    fun stripSearchMarker(text: String): String {
        var out = MARKER_REGEX.replace(text, "").trim()
        // 残留的未闭合标记（例如输出被截断在 [[SEARCH: xx 就停了）
        //
        // 【必须严格】原来这里写的是 frag.contains("SEARCH")，
        // 只要正文里出现一个 "[[「" 之类的方括号，后面整段都会被砍掉，
        // 表现为「回复莫名变成空气泡」。现在只认「确实像标记的开头」：
        // 必须是标记前缀的真前缀，即以 [[ 开头且后面只跟着
        // SEARCH / S / SEA … 这些逐步输入的片段。
        val open = out.indexOf("[[")
        if (open >= 0) {
            val frag = out.substring(open)
            val head = frag.take(9) // "[[SEARCH" 最多 8 个字符
            val likeMarker = WEB_SEARCH_MARKER_PREFIX.startsWith(head, ignoreCase = true) ||
                head.equals("[[SEARCH", ignoreCase = true) ||
                head.equals("[[SEARC", ignoreCase = true)
            if (likeMarker) out = out.substring(0, open).trim()
        }
        return out
    }

    /**
     * 组装最终发给模型的系统提示词。
     *
     * @param basePrompt 用户设置的人格提示词（可能为空）
     * @param injectTime 是否注入当前时间
     * @param now        注入用的时间点（便于测试注入）
     * @param webEnabled 本轮是否启用了联网搜索
     * @param toolsBlock 工具说明块（走正文标记通道时传；空串表示不声明任何工具）
     * @param chatMode   是否为「对话模式」。
     *
     *   【13.9】对话模式下**不注入工具说明**，只保留联网搜索那一段。
     *
     *   原因是这个档位的定位变了：它现在只有联网类工具（见 ToolRegistry.available），
     *   而联网那一段本来就有独立的【联网搜索】声明，不需要再塞一份工具清单。
     *   反过来，如果继续注入工具说明，模型会看到「你有 list_files / read_file…」
     *   这类描述，进而尝试调用 —— 然后被权限拦下，表现成「它在瞎试」。
     *
     *   所以这里做的不是「隐藏工具」，而是**不留任何会让模型误判的线索**：
     *   不列举、不描述、不提。模型不知道有这些工具，自然不会用。
     */
    fun build(
        basePrompt: String,
        injectTime: Boolean,
        now: Long = System.currentTimeMillis(),
        webEnabled: Boolean = false,
        /**
         * 工具说明块（12.0）。
         *
         * 只有「走正文标记通道」时才需要传 —— 原生 function calling
         * 靠 `tools[]` 数组，模型自己就知道格式，再讲一遍反而占用上下文。
         * 传空串表示本轮不讲工具。
         */
        toolsBlock: String = "",
        /**
         * 是否为「对话模式」（13.9）。
         *
         * 为 true 时**整块丢弃** [toolsBlock]，只保留联网搜索声明。
         * 调用方仍然可以照常传，由这里统一裁决 —— 这样「对话模式不谈工具」
         * 这条规则只有一处，不必要求每个调用点都记得别传。
         */
        chatMode: Boolean = false,
    ): String {
        val body = basePrompt.trim()
        val sections = ArrayList<String>()

        if (body.isNotBlank()) sections.add(body)

        // 【14.6】语言要求：思考过程与最终回答都必须使用中文（除非用户明确要求其他语言）。
        // 所有渠道 / 直连 API 共用这一份系统提示词，自动生效。
        sections.add(
            """
            【语言要求】
            无论思考过程（思维链）还是最终回答，都必须使用简体中文。
            只有用户明确要求使用其他语言时，才按用户要求的语言回复；
            引用代码、命令、专有名词、公式符号时保持原文即可。
            """.trimIndent()
        )

        if (injectTime) {
            sections.add(
                """
                【当前时间】
                ${timeStamp(now)}

                这条时间信息是环境提供的实时数据，可以直接采信。
                涉及「最新」「最近」「今年」「现在」这类问题时，以它为准；
                如果它与你的训练数据冲突，以这条时间为准。
                """.trimIndent()
            )
        }

        // 工具与工作区（12.0）。放在联网之前：
        // 先讲「你能碰磁盘」，再讲「你能查网」，模型对自身能力的认知顺序更自然。
        //
        // 【13.9】对话模式下整块跳过 —— 那个档位只剩联网工具，
        // 下面【联网搜索】那一段已经把它说清了，再列一遍只会让模型
        // 以为自己还能碰文件（详见 build 的 chatMode 参数说明）。
        if (toolsBlock.isNotBlank() && !chatMode) {
            sections.add(toolsBlock.trimIndent())
        }

        // 联网通道的声明。
        //
        // 11.0 起联网变成「被动」的：不再每轮强制搜一次，
        // 而是把「要不要搜」的决定权交给模型 —— 它想搜就输出一个约定标记，
        // 客户端解析到标记才真的去搜。
        //
        // 所以这里要说清三件事：
        //  ① 你有联网能力（不写这句，模型会习惯性说「我没有联网功能」）
        //  ② 怎么发起搜索（标记格式必须逐字给出，否则模型会自由发挥）
        //  ③ 什么时候该搜、什么时候别搜（不写，它会鸡毛蒜皮都搜一遍）
        if (webEnabled) {
            sections.add(
                """
                【联网搜索】
                你具备联网检索能力，但它不会自动生效：需要你自己判断要不要用。
                搜索的时机由你决定 —— 可以在开口之前就搜，也可以先答一半、
                发现某个事实记不清了再中途搜，没有次数限制（但要注意分寸）。

                需要检索时，在你想插入资料的位置单独输出下面这一行：

                ${WEB_SEARCH_MARKER_PREFIX}搜索词${WEB_SEARCH_MARKER_SUFFIX}

                发出这一行之后请立刻停下，不要在同一轮里继续往下写。
                客户端看到这一行就替你检索，把结果作为资料回传，
                然后你接着往下答 —— 之前已经写好的内容会保留，不用重复。

                该搜的情况：新闻时事、价格行情、天气、赛事比分、发布日期、
                某个你记得不确切或可能已变化的事实。
                不该搜的情况：闲聊问候、写作改稿、解释概念、写代码、
                基于上文的分析推演 —— 这些直接用你自己的知识回答。
                可以确定答案时不要搜索，那样只是白白让用户多等。

                如果本轮已经收到过【联网搜索结果】，就直接依据资料作答，
                不要再输出搜索标记。也不要说「我没有联网能力」这类话。
                """.trimIndent()
            )
        }

        return sections.joinToString("\n\n")
    }

    /**
     * 时间戳文本，形如：
     * `2026/12/05/21:09（星期五，时区 Asia/Shanghai，UTC+08:00）`
     *
     * 用设备默认时区，不硬编码。
     */
    fun timeStamp(now: Long = System.currentTimeMillis()): String {
        val tz = TimeZone.getDefault()
        val date = Date(now)

        val fmt = SimpleDateFormat("yyyy/MM/dd/HH:mm", Locale.US).apply {
            timeZone = tz
        }
        val weekday = SimpleDateFormat("EEEE", Locale.CHINA).apply {
            timeZone = tz
        }.format(date)

        val offsetMin = tz.getOffset(now) / 60_000
        val sign = if (offsetMin >= 0) "+" else "-"
        val abs = kotlin.math.abs(offsetMin)
        val offset = String.format(
            Locale.US, "UTC%s%02d:%02d", sign, abs / 60, abs % 60
        )

        return "${fmt.format(date)}（$weekday，时区 ${tz.id}，$offset）"
    }

    /**
     * 给「联网搜索」用的时间提示。
     *
     * 搜索助手需要知道今天是几号，才能判断「最新」指的是什么时候，
     * 也才不会把几个月前的旧闻当成今天的新闻。
     */
    fun searchHint(now: Long = System.currentTimeMillis()): String =
        "今天是 ${timeStamp(now)}。"
}
