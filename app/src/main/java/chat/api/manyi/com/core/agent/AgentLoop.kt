package chat.api.manyi.com.core.agent

import org.json.JSONObject

/**
 * Agent 循环
 *
 * ## 它解决什么问题
 *
 * 普通聊天是「一问一答」。但「帮我在这份数据里找出异常、写成报告、打包给我」
 * 这种任务不是一次回答能完成的 —— 它需要：读文件 → 分析 → 写报告 → 打包，
 * 中间每一步都依赖上一步的结果。
 *
 * [AgentLoop] 就是把这个「想一步、做一步、看结果、再想」的过程串起来：
 *
 * ```
 *   ┌──────────────────────────────────────┐
 *   │ ① 带着对话历史 + 工具定义 发请求      │
 *   │ ② 模型回复：要么直接作答，要么要求调工具 │
 *   │ ③ 有工具调用 → 执行 → 结果作为一条消息   │
 *   │    追加进历史 → 回到 ①                 │
 *   │ ④ 没有工具调用 → 这一轮结束，收工       │
 *   └──────────────────────────────────────┘
 * ```
 *
 * ## 为什么要设次数上限
 *
 * 模型可能陷入循环：读 A 发现线索，去读 B，又觉得该回头读 A……
 * 没有上限的话，一次请求能烧掉几十万 token，用户只能干等。
 * 到上限就停下，并明确告诉用户「还有工具调用没做完」，
 * 让他知道是被截断而不是模型抽风。
 *
 * ## 本类不碰网络也不碰 UI
 *
 * 它只负责「决策」：下一步该发请求还是该执行工具。
 * 真正的发请求由调用方（ChatActivity）注入的 [Send] 回调完成，
 * 执行工具由 [executor] 完成。这样它能在没有安卓环境的场景下被测试，
 * 也不会把网络和 UI 的复杂性混进来。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class AgentLoop(
    private val executor: ToolExecutor,
    private val permission: ToolPermission,
    /** 单轮最多几次工具调用 */
    private val maxRounds: Int = 12,
    /** 联网总开关：关着时不把搜索类工具列给模型 */
    private val webEnabled: Boolean = true,
) {

    /** 完成一次「发请求」的能力，由宿主注入 */
    fun interface Send {
        /**
         * 发起一次对话请求。
         *
         * @param messages 累计到当前的消息列表（含之前所有工具结果）
         * @param tools 本轮可提供给模型的工具定义
         * @param onFinished 请求结束时回调：正文文本 + 原生 tool_calls
         */
        fun send(
            messages: List<TurnMessage>,
            tools: List<ToolSpec>,
            onFinished: (text: String, nativeCalls: org.json.JSONArray?) -> Unit,
        )
    }

    /**
     * 历史里的一条消息。
     *
     * 刻意不复用项目里的 ChatMessage：那个模型带着 UI 用的字段
     * （时间、版本、附件…），而这里只需要「谁说的 + 说了什么」。
     * 保持最小面，循环逻辑才不会被 UI 需求牵着走。
     */
    data class TurnMessage(
        val role: String,      // user / assistant / tool
        val content: String,
        /** 仅 role=tool 时有意义：这是哪个工具的结果 */
        val toolName: String = "",
        /** 原生通道用：tool_call_id */
        val toolCallId: String = "",
    )

    /** 循环产生的一步（给界面画卡片用） */
    data class Step(
        val index: Int,
        val tool: String,
        val args: JSONObject,
        val ok: Boolean,
        val summary: String,
        val output: String,
    )

    /**
     * 跑一次完整循环。
     *
     * @param messages 起始历史（已含用户这一轮的输入）
     * @param onStep 每完成一次工具调用回调，界面据此画步骤卡片
     * @param onFinal 最终正文（模型不再要求工具时的答复）
     * @param onError 出错回调
     */
    fun run(
        messages: List<TurnMessage>,
        send: Send,
        onStep: (Step) -> Unit,
        onFinal: (text: String, steps: List<Step>) -> Unit,
        onError: (String) -> Unit,
    ) {
        val history = messages.toMutableList()
        val steps = mutableListOf<Step>()
        val tools = ToolRegistry.available(permission, webEnabled)

        fun iterate(round: Int) {
            if (round >= maxRounds) {
                // 到上限：不再发请求，把「被截断」这件事明确说出来
                val note = buildString {
                    append("（已连续执行 $maxRounds 次工具调用，达到上限，先停在这里。")
                    append("如果事情还没做完，可以让我继续。）")
                }
                onFinal(note, steps)
                return
            }

            send.send(history, tools) { text, nativeCalls ->
                // 两条通道合并找出这一轮的工具调用
                val calls = buildList {
                    addAll(ToolProtocol.parseNative(nativeCalls))
                    if (isEmpty()) addAll(ToolProtocol.parseAll(text))
                }

                if (calls.isEmpty()) {
                    // 没要求调用工具 → 这就是最终答复
                    onFinal(ToolProtocol.strip(text), steps)
                    return@send
                }

                // 有调用：把它记成 assistant 的一步，然后依次执行
                val visible = ToolProtocol.strip(text)
                if (visible.isNotBlank()) {
                    history.add(TurnMessage("assistant", visible))
                }

                calls.forEachIndexed { i, call ->
                    val result = executor.execute(call.name, call.args)
                    val step = Step(
                        index = steps.size + 1,
                        tool = call.name,
                        args = call.args,
                        ok = result.ok,
                        summary = result.summary,
                        output = result.output,
                    )
                    steps.add(step)
                    onStep(step)

                    // 结果回灌：role=tool，内容里带上工具名与成败
                    history.add(
                        TurnMessage(
                            role = "tool",
                            content = buildString {
                                append("【").append(call.name).append("】")
                                append(if (result.ok) "成功" else "失败")
                                append("：\n")
                                append(result.output)
                            },
                            toolName = call.name,
                            toolCallId = "call_${round}_$i",
                        )
                    )
                }

                // 继续下一轮，让模型看着工具结果往下写
                iterate(round + 1)
            }
        }

        runCatching { iterate(0) }.getOrElse { t ->
            onError("${t.javaClass.simpleName}: ${t.message ?: "循环异常"}")
        }
    }
}
