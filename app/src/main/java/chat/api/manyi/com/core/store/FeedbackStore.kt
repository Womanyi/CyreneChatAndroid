package chat.api.manyi.com.core.store

import android.content.Context

/**
 * 回答反馈存储（👍 / 👎）
 *
 * 只记录在本机，不上传。用于用户回看时标记哪些回答有帮助。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class FeedbackStore(context: Context) {

    companion object {
        /** 无评价 */
        const val NONE = 0
        /** 有帮助 */
        const val UP = 1
        /** 没帮助 */
        const val DOWN = -1
    }

    private val sp = context.getSharedPreferences("cyrene_feedback", Context.MODE_PRIVATE)

    /** 读取某条消息的评价 */
    fun get(messageId: String): Int = sp.getInt(messageId, NONE)

    /**
     * 切换评价：再次点击同一个按钮即取消。
     * @return 切换后的状态
     */
    fun toggle(messageId: String, target: Int): Int {
        val cur = get(messageId)
        val next = if (cur == target) NONE else target
        sp.edit().putInt(messageId, next).apply()
        return next
    }

    /** 清空全部评价（删除会话时调用） */
    fun clear(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val e = sp.edit()
        ids.forEach { e.remove(it) }
        e.apply()
    }
}
