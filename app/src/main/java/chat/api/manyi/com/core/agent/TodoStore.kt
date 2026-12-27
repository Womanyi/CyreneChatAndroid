package chat.api.manyi.com.core.agent

/**
 * 任务清单（13.3 新增，对齐 DSH 的 todo_write）
 *
 * ## 为什么要让模型写清单
 *
 * 三步以上的任务最容易出的事不是「做不到」，而是「做着做着忘了还剩什么」——
 * 最后交出来的东西少了一步，而它自己以为已经完成。
 *
 * 清单有两个作用：
 *  · 对模型：把计划外化成文字，每一步都清楚自己在第几步
 *  · 对用户：能看见进度，而不是对着转圈等一个黑箱
 *
 * ## 为什么存在内存里
 *
 * 它是**一次任务的临时状态**，不是资料。任务做完就没了意义，
 * 所以不做持久化 —— 重启应用后清单消失是可以接受的，
 * 反而避免了「上次任务的清单还在，模型以为那是这次要做的事」。
 *
 * 按工作区隔离（[board]），不同对话互不干扰。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object TodoStore {

    /** 一项待办 */
    data class Item(val content: String, val status: String) {
        val done: Boolean get() = status == "completed"
    }

    /** 合法的状态值 */
    private val STATES = setOf("pending", "in_progress", "completed")

    private val boards = HashMap<String, List<Item>>()

    /** 覆盖写入（模型每次都要传完整清单） */
    @Synchronized
    fun set(board: String, items: List<Item>) {
        boards[board] = items
    }

    @Synchronized
    fun get(board: String): List<Item> = boards[board].orEmpty()

    @Synchronized
    fun clear(board: String) {
        boards.remove(board)
    }

    /**
     * 把模型给的数组解析成条目。
     *
     * 容错：模型可能给字符串数组、可能省略 status、状态可能写中文。
     * 解析不了的就跳过，不让一个坏字段废掉整张清单。
     */
    fun parse(arr: org.json.JSONArray?): List<Item> {
        if (arr == null || arr.length() == 0) return emptyList()
        val out = mutableListOf<Item>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i)
            val content: String
            var status: String
            if (o != null) {
                content = o.optString("content", o.optString("title", "")).trim()
                status = o.optString("status", "pending").trim()
            } else {
                content = arr.optString(i, "").trim()
                status = "pending"
            }
            if (content.isBlank()) continue
            status = normalizeStatus(status)
            out.add(Item(content, status))
        }
        return out
    }

    private fun normalizeStatus(raw: String): String {
        val s = raw.lowercase()
        if (s in STATES) return s
        return when {
            s.contains("完成") || s.contains("done") -> "completed"
            s.contains("进行") || s.contains("做") || s.contains("progress") -> "in_progress"
            else -> "pending"
        }
    }

    /** 渲染成给模型/界面看的清单文本 */
    fun render(items: List<Item>): String {
        if (items.isEmpty()) return "（清单为空）"
        val done = items.count { it.done }
        val body = items.joinToString("\n") { i ->
            val mark = when (i.status) {
                "completed" -> "☑"
                "in_progress" -> "◐"
                else -> "☐"
            }
            "$mark ${i.content}"
        }
        return body + "\n\n进度：$done/${items.size} 已完成"
    }
}
