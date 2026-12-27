package chat.api.manyi.com.core.model

/**
 * 上下文预算与裁剪（清单第 31 项：针对超长上下文做优化）
 *
 * 目标：在「不超出模型窗口」的前提下，尽可能保住对话的连贯性。
 *
 * 裁剪策略（从保守到激进，逐级放宽）：
 *  1. 先只按条数限（用户设的 contextLimit）
 *  2. 估算 token，若超预算则从最早的中间消息开始丢
 *  3. 永远保留：最后一条用户消息 + 最近若干轮往返
 *  4. 丢掉的中间部分插一条「前文已省略 N 条」的说明，
 *     让模型知道中间有断层，而不是以为对话突然跳转
 *
 * token 估算用「中日韩字符按 1 token、其它按 0.25 token」的粗算法。
 * 比真实 tokenizer 粗略，但足够做预算保护，且不引入任何依赖。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object ContextBudget {

    /** 裁剪结果 */
    data class Plan(
        /** 实际要发送的消息 */
        val messages: List<ChatMessage>,
        /** 被省略的条数（0 表示没省略） */
        val omitted: Int,
        /** 估算的 token 数 */
        val estimatedTokens: Int,
        /** 是否触发了裁剪 */
        val trimmed: Boolean,
    )

    /**
     * 粗估 token。
     *
     * 经验值：
     *  · 中日韩文字约 1 字 1 token
     *  · 拉丁字母约 4 字符 1 token
     *  · 标点、空白约 4 个 1 token
     */
    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0
        var cjk = 0
        var other = 0
        for (ch in text) {
            if (isCjk(ch)) cjk++ else other++
        }
        return cjk + (other + 3) / 4
    }

    private fun isCjk(c: Char): Boolean =
        (c.code in 0x4E00..0x9FFF) ||      // 常用汉字
                (c.code in 0x3400..0x4DBF) ||      // 扩展 A
                (c.code in 0x3040..0x30FF) ||      // 日文假名
                (c.code in 0xAC00..0xD7AF) ||      // 韩文
                (c.code in 0xFF00..0xFFEF)         // 全角标点

    /** 单条消息的 token（正文 + 思考过程） */
    private fun msgTokens(m: ChatMessage): Int =
        estimateTokens(m.content) + estimateTokens(m.reasoning) + 8

    /**
     * 生成发送计划。
     *
     * @param messages 完整历史（已去掉 system 与空占位）
     * @param systemPrompt 系统提示词（要计入预算）
     * @param contextWindow 模型窗口上限；0 表示未知，此时按 128000 兜底
     * @param contextLimit 用户设的条数上限；0 表示不限
     * @param reserveForOutput 给回复预留的 token，默认窗口的 20%
     */
    fun plan(
        messages: List<ChatMessage>,
        systemPrompt: String,
        contextWindow: Int,
        contextLimit: Int = 0,
        reserveForOutput: Int = -1,
    ): Plan {
        if (messages.isEmpty()) {
            return Plan(emptyList(), 0, estimateTokens(systemPrompt), false)
        }

        // 1) 先按条数限（用户显式设置，优先尊重）
        var list = messages
        var byCountOmitted = 0
        if (contextLimit > 0 && list.size > contextLimit) {
            byCountOmitted = list.size - contextLimit
            list = list.takeLast(contextLimit)
        }

        // 2) 算预算
        val window = if (contextWindow > 0) contextWindow else 128_000
        val reserve = if (reserveForOutput > 0) reserveForOutput
        else (window * 0.2f).toInt().coerceAtLeast(1024)
        val budget = (window - reserve - estimateTokens(systemPrompt)).coerceAtLeast(2048)

        var total = list.sumOf { msgTokens(it) }
        if (total <= budget) {
            return Plan(
                messages = list,
                omitted = byCountOmitted,
                estimatedTokens = total + estimateTokens(systemPrompt),
                trimmed = byCountOmitted > 0,
            )
        }

        // 3) 超预算：保住尾部，从前往后丢
        //    至少保留最后 6 条（约 3 轮往返），保证上下文连贯
        val minKeep = minOf(6, list.size)
        var cut = 0
        while (cut < list.size - minKeep && total > budget) {
            total -= msgTokens(list[cut])
            cut++
        }
        val kept = list.subList(cut, list.size)

        val omittedTotal = byCountOmitted + cut
        val result = if (omittedTotal > 0) {
            // 插一条说明，让模型知道中间有断层
            val note = ChatMessage(
                role = "user",
                content = "（此前还有 $omittedTotal 条对话已因上下文长度限制省略，请从下面的内容继续）",
            )
            listOf(note) + kept
        } else kept

        return Plan(
            messages = result,
            omitted = omittedTotal,
            estimatedTokens = total + estimateTokens(systemPrompt),
            trimmed = true,
        )
    }

    /** 人类可读的进度：已用 / 上限 */
    fun progressText(used: Int, limit: Int): String {
        if (limit <= 0) return "$used"
        val pct = ((used.toFloat() / limit) * 100).toInt().coerceIn(0, 100)
        return "$used / $limit（$pct%）"
    }
}
