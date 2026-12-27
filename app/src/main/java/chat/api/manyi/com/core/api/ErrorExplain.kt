package chat.api.manyi.com.core.api

/**
 * 报错简单分析（清单第 20 项）
 *
 * 把服务商返回的原始错误翻译成「人话」：
 * 结论 + 原因 + 建议动作。
 *
 * 设计原则：
 *  · 只在本地判断，不联网、不上报
 *  · 保留原始错误文本供展开查看（用户要排查时仍能看到原文）
 *  · 面向普通用户：先说「怎么办」，再说「为什么」
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object ErrorExplain {

    /** 分析结果 */
    data class Result(
        /** 一句话结论 */
        val title: String,
        /** 详细原因（可空） */
        val reason: String = "",
        /** 建议动作（可空） */
        val action: String = "",
        /** 严重程度，用于图标与配色 */
        val level: Level = Level.ERROR,
        /** 是否属于「配置缺失」这类可以一键跳去修的 */
        val fixHint: FixHint = FixHint.NONE,
    ) {
        /** 拼成展示用的完整文本 */
        fun toMessage(): String = buildString {
            append(title)
            if (reason.isNotBlank()) append("\n\n").append(reason)
            if (action.isNotBlank()) append("\n\n").append(action)
        }
    }

    enum class Level { INFO, WARNING, ERROR }

    /** 建议跳转的位置 */
    enum class FixHint {
        NONE,
        /** 去填 API Key */
        API_KEY,
        /** 去改模型名 */
        MODEL,
        /** 去改接口地址 */
        BASE_URL,
        /** 检查网络 */
        NETWORK,
        /** 该供应商不支持联网搜索 */
        WEB_SEARCH,
        /** 余额 / 额度 */
        BILLING,
    }

    /**
     * 主入口。
     *
     * @param raw 原始错误文本（服务商返回的 message 或异常信息）
     * @param httpCode HTTP 状态码，0 表示未知（如网络异常）
     * @param hasApiKey 当前是否已配置密钥
     */
    fun analyze(raw: String, httpCode: Int = 0, hasApiKey: Boolean = true): Result {
        val text = raw.lowercase()

        // ---- 0. 前置：压根没填 Key ----
        if (!hasApiKey) {
            return Result(
                title = "还没有填写 API Key",
                reason = "本应用不提供模型服务，需要你用自己的密钥。",
                action = "到「设置 → API 与模型」，展开要用的服务商，填入 Key 后保存。",
                level = Level.WARNING,
                fixHint = FixHint.API_KEY,
            )
        }

        // ---- 1. 认证类 ----
        if (httpCode == 401 || httpCode == 403 ||
            text.contains("invalid api key") || text.contains("invalid_api_key") ||
            text.contains("unauthorized") || text.contains("authentication") ||
            text.contains("incorrect api key") || text.contains("invalid token")
        ) {
            return Result(
                title = "API 密钥无效或已失效",
                reason = "服务商拒绝了这次请求。常见原因：Key 复制时多了空格、Key 已被删除、或者填错了服务商。",
                action = "到「设置 → API 与模型」重新粘贴一次 Key，注意首尾不要有空格；确认这串 Key 属于当前选中的服务商。",
                level = Level.ERROR,
                fixHint = FixHint.API_KEY,
            )
        }

        // ---- 2. 权限 / 模型不存在 ----
        if (httpCode == 404 ||
            text.contains("model not found") || text.contains("no such model") ||
            text.contains("does not exist") || text.contains("unknown model") ||
            text.contains("model_not_found")
        ) {
            return Result(
                title = "找不到这个模型",
                reason = "接口能连上，但服务商没有你当前选的这个模型名。可能是名字拼错，或该账号未开通。",
                action = "在聊天页顶部点模型名换一个；或到「设置 → API 与模型」里检查模型 id 是否正确。",
                level = Level.ERROR,
                fixHint = FixHint.MODEL,
            )
        }

        // ---- 2.5 Claude 的思考模式不被接受 ----
        //
        // 独立的判别放在 404 之前：这类错误的原文里往往也带
        // "not supported"，容易被后面的分支抢走，给出「模型不存在」
        // 这种完全跑偏的建议。
        if (text.contains("adaptive thinking") ||
            text.contains("between_tools") ||
            (text.contains("thinking") && text.contains("requires"))
        ) {
            val modern = text.contains("adaptive thinking") || text.contains("between_tools")
            return Result(
                title = if (modern) "该 Claude 模型不支持旧式思考开关" else "思考参数格式不被接受",
                reason = if (modern) {
                    "你选的 Claude 新模型只认 thinking.type = adaptive 或 between_tools，" +
                            "而旧式「开关」写法（enabled）已被它移除，因此直接拒绝。"
                } else {
                    "服务商不接受当前的思考参数组合。"
                },
                action = "关掉「模型参数」里的深度思考再发一次；" +
                        "或者把模型换回 4.x 及更早的版本（它们仍支持旧式开关）。",
                level = Level.ERROR,
                fixHint = FixHint.MODEL,
            )
        }

        // ---- 3. 额度 / 限流 ----
        if (httpCode == 429 || text.contains("rate limit") ||
            text.contains("too many requests") || text.contains("quota")
        ) {
            val isQuota = text.contains("quota") || text.contains("insufficient") ||
                    text.contains("balance") || text.contains("exceeded your current")
            return if (isQuota) {
                Result(
                    title = "额度已用尽",
                    reason = "账户余额不足，或本周期免费额度已用完。",
                    action = "到服务商控制台充值或查看用量。也可以在聊天页顶部换一家服务商继续用。",
                    level = Level.ERROR,
                    fixHint = FixHint.BILLING,
                )
            } else {
                Result(
                    title = "请求太频繁，被限流了",
                    reason = "短时间内发送太快，服务商要求稍后再试。",
                    action = "等十几秒再发；如果经常出现，把「设置 → 模型参数」里的思考强度调低，能减少请求量。",
                    level = Level.WARNING,
                )
            }
        }

        // ---- 4. 上下文超长 ----
        if (text.contains("context length") || text.contains("context_length") ||
            text.contains("too long") || text.contains("maximum context") ||
            text.contains("token limit") || text.contains("reduce the length")
        ) {
            return Result(
                title = "这轮对话超出模型上下文上限",
                reason = "把整段历史都发过去已经超过了模型能一次处理的最大长度。",
                action = "新建一个对话继续聊；或在「设置 → 模型参数」把上下文条数限制到 20～30 条；也可以换一个上下文窗口更大的模型。",
                level = Level.WARNING,
                fixHint = FixHint.MODEL,
            )
        }

        // ---- 4.5 联网搜索：服务端认出了 tool，但开关没开 ----
        // MiMo 的原文：web search tool found in the request body, but webSearchEnabled is false
        if (text.contains("websearchenabled is false") ||
            text.contains("web search tool found in the request body")
        ) {
            return Result(
                title = "这家服务商还没开通联网搜索",
                reason = "请求里带了联网搜索工具，对方也认出来了，但你的账号还没开通这项服务。",
                action = "到服务商控制台开通「联网服务插件」（小米 MiMo 在「控制台 → 插件管理」），开通后再试一次。开通前可以先把聊天页的「联网搜索」关掉。",
                level = Level.WARNING,
                fixHint = FixHint.WEB_SEARCH,
            )
        }

        // ---- 5. 联网搜索格式问题（清单第 19 项相关）----
        if (httpCode == 400 && (
                    text.contains("tool") || text.contains("web_search") ||
                            text.contains("function") || text.contains("unsupported parameter")
                    )
        ) {
            return Result(
                title = "这家服务商不接受当前的联网搜索格式",
                reason = "各家对「联网搜索」的 tools 字段写法不同，用错格式会直接返回 400。",
                action = "先把聊天页底部的「联网搜索」关掉发一次试试。如果关了正常，说明是这家服务商的搜索支持还没对齐，可以反馈给我们。",
                level = Level.ERROR,
                fixHint = FixHint.WEB_SEARCH,
            )
        }

        // ---- 6. 参数 / 请求体格式 ----
        if (httpCode == 400 || text.contains("invalid request") ||
            text.contains("bad request") || text.contains("invalid parameter")
        ) {
            return Result(
                title = "请求格式被服务商拒绝了",
                reason = "多半是某个参数这家服务商不支持（比如思考强度、温度、最大 token、视觉附件）。",
                action = "到「设置 → 模型参数」把温度、最大 token、思考强度都改成「默认」，再试一次。如果发的是图片，换成纯文字再试。",
                level = Level.ERROR,
            )
        }

        // ---- 7. 服务端错误 ----
        if (httpCode >= 500) {
            return Result(
                title = "服务商那边出问题了",
                reason = "HTTP $httpCode，是对方服务器内部错误，不是你的配置问题。",
                action = "等几分钟再试。如果长时间不恢复，可以在聊天页顶部换一家服务商。",
                level = Level.ERROR,
            )
        }

        // ---- 8. 网络类 ----
        if (text.contains("timeout") || text.contains("timed out") ||
            text.contains("connect") || text.contains("unreachable") ||
            text.contains("network") || text.contains("failed to connect") ||
            text.contains("ssl") || text.contains("host")
        ) {
            return Result(
                title = "连不上服务商",
                reason = "网络请求没能建立连接。可能是断网、地址写错，或需要代理。",
                action = "先确认手机能上网；到「设置 → API 与模型」检查接口地址（Base URL）是否完整，DeepSeek 是 https://api.deepseek.com，注意不要漏掉 http(s)://。",
                level = Level.ERROR,
                fixHint = FixHint.NETWORK,
            )
        }

        // ---- 9. 兜底 ----
        return Result(
            title = "请求没有成功",
            reason = raw.take(400).ifBlank { "服务商没有返回具体原因。" },
            action = "可以先把这条错误展开看看原文；如果看不懂，到「关于 → 导出错误报告」发给开发者。",
            level = Level.ERROR,
        )
    }

    /**
     * 从异常直接分析。
     * 网络异常没有 HTTP 码，靠类型判断。
     */
    fun analyzeThrowable(t: Throwable, hasApiKey: Boolean = true): Result {
        val name = t::class.java.simpleName
        val msg = t.message ?: ""
        return when {
            name.contains("SocketTimeout") || name.contains("Timeout") ->
                analyze("timeout", 0, hasApiKey)
            name.contains("UnknownHost") || name.contains("ConnectException") ||
                    name.contains("SSLException") || name.contains("IOException") ->
                analyze("connect failed: $msg", 0, hasApiKey)
            else -> analyze(msg.ifBlank { name }, 0, hasApiKey)
        }
    }
}
