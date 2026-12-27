package chat.api.manyi.com.core.memory

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 助手长期记忆（13.3 新增，对齐 DSH 的记忆工具）
 *
 * ## 和对话历史不是一回事
 *
 * 历史是「这一轮聊了什么」，记忆是「跨对话也该记住的事」——
 * 用户偏好深色主题、习惯用某个模型、纠正过你把路径写错的方式。
 * 这些东西塞进历史会很快被上下文裁剪掉，所以单独存一份小的。
 *
 * ## 为什么要限制条数和单条长度
 *
 * 记忆是会被**主动读出来塞进上下文**的东西。它一旦膨胀，
 * 就变成一个专门挤占窗口的黑洞 —— 800 条 × 600 字的上限
 * 是硬约束，超过就淘汰最旧的。宁可少记，也别把窗口吃掉。
 *
 * ## 存哪
 *
 * `filesDir/memory/agent_memory.json`。跟着应用数据走，
 * 卸载即清；导出 / 导入走「数据与迁移」。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object AgentMemory {

    /** 一条记忆 */
    data class Entry(
        val id: String,
        val text: String,
        val tags: List<String>,
        val at: Long,
    ) {
        /** 给模型看的一行 */
        fun line(): String {
            val day = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(at))
            val tagPart = if (tags.isEmpty()) "" else " [" + tags.joinToString("、") + "]"
            return "· $day$tagPart $text"
        }
    }

    private const val FILE_NAME = "agent_memory.json"

    /** 最多留多少条（超出淘汰最旧的） */
    private const val MAX_ENTRIES = 800

    /** 单条最多多少字 */
    private const val MAX_TEXT = 600

    private fun fileOf(ctx: Context): File =
        File(File(ctx.filesDir, "memory"), FILE_NAME)

    /**
     * 记下一件事。
     *
     * @return 记下的条目；文本为空时返回 null
     */
    @Synchronized
    fun add(ctx: Context, text: String, tagsRaw: String = ""): Entry? {
        val body = text.trim().take(MAX_TEXT)
        if (body.isEmpty()) return null
        val tags = tagsRaw.split(',', '，')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(8)

        val list = load(ctx)
        // 同一条文字不重复记（模型偶尔会重复调用）
        list.firstOrNull { it.text == body }?.let { return it }

        val entry = Entry(
            id = UUID.randomUUID().toString(),
            text = body,
            tags = tags,
            at = System.currentTimeMillis(),
        )
        list.add(entry)
        // 超出上限就丢最旧的
        while (list.size > MAX_ENTRIES) list.removeAt(0)
        save(ctx, list)
        return entry
    }

    /** 按关键词找（不区分大小写，命中正文或标签都算） */
    @Synchronized
    fun search(ctx: Context, query: String, limit: Int = 8): List<Entry> {
        val all = load(ctx)
        val q = query.trim()
        val hit = if (q.isEmpty()) {
            all
        } else {
            val lower = q.lowercase()
            all.filter { e ->
                e.text.lowercase().contains(lower) ||
                    e.tags.any { it.lowercase().contains(lower) }
            }
        }
        return hit.takeLast(limit.coerceIn(1, 40)).reversed()
    }

    /** 一共记了多少条（设置页显示用） */
    @Synchronized
    fun count(ctx: Context): Int = load(ctx).size

    /** 清空（设置页用） */
    @Synchronized
    fun clear(ctx: Context) {
        runCatching { fileOf(ctx).delete() }
    }

    // ---------------- 存储 ----------------

    private fun load(ctx: Context): MutableList<Entry> {
        val f = fileOf(ctx)
        if (!f.isFile) return mutableListOf()
        val raw = runCatching { f.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        if (raw.isBlank()) return mutableListOf()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return mutableListOf()
        val out = mutableListOf<Entry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val text = o.optString("text", "")
            if (text.isBlank()) continue
            val tags = mutableListOf<String>()
            o.optJSONArray("tags")?.let { t ->
                for (j in 0 until t.length()) {
                    t.optString(j).takeIf { it.isNotBlank() }?.let { tags.add(it) }
                }
            }
            out.add(
                Entry(
                    id = o.optString("id", UUID.randomUUID().toString()),
                    text = text,
                    tags = tags,
                    at = o.optLong("at", 0L),
                )
            )
        }
        return out
    }

    private fun save(ctx: Context, list: List<Entry>) {
        runCatching {
            val arr = JSONArray()
            list.forEach { e ->
                arr.put(JSONObject().apply {
                    put("id", e.id)
                    put("text", e.text)
                    put("tags", JSONArray(e.tags))
                    put("at", e.at)
                })
            }
            val f = fileOf(ctx)
            f.parentFile?.mkdirs()
            f.writeText(arr.toString(), Charsets.UTF_8)
        }
    }
}
