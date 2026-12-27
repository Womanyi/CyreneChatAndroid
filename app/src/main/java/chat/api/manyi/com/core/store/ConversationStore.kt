package chat.api.manyi.com.core.store

import android.content.Context
import chat.api.manyi.com.core.model.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 会话存储
 * 每个会话一个 JSON 文件，存放在应用私有目录，卸载即清除
 */
class ConversationStore(context: Context) {

    private val dir: File = File(context.filesDir, "conversations").apply { mkdirs() }
    private val indexFile = File(dir, "_index.json")

    /** 会话摘要（列表用，不加载全部消息） */
    data class Summary(
        val id: String,
        val title: String,
        val updatedAt: Long,
        val createdAt: Long,
        val messageCount: Int,
        val pinned: Boolean,
        val folderId: String,
        val presetId: String,
        val model: String,
        val preview: String,
        /** 最后一条消息是否为失败状态（列表显示 ⚠） */
        val lastError: Boolean = false,
    )

    // ---------------- 列表 ----------------

    /** 读取全部会话摘要，按置顶 + 更新时间排序 */
    fun list(): List<Summary> = synchronized(ioLock) {
        val out = ArrayList<Summary>()
        dir.listFiles { f -> f.isFile && f.name.endsWith(".json") && f.name != "_index.json" }
            ?.forEach { f ->
                runCatching { readSummary(f) }.getOrNull()?.let { out.add(it) }
            }
        out.sortedWith(
            compareByDescending<Summary> { it.pinned }.thenByDescending { it.updatedAt }
        )
    }

    /**
     * 安全读取字符串。
     *
     * org.json 的 optString(key, default) 在值实际为 JSON null 时返回 "null" 字符串，
     * 这是历史脏数据（列表里出现 nullnullnull）的根源，必须统一兜底。
     */
    private fun str(o: JSONObject, key: String, def: String = ""): String {
        if (o.isNull(key)) return def
        val v = o.optString(key, def)
        return if (v == "null" || v == "undefined") def else v
    }

    /**
     * 清洗历史 null 污染。
     *
     * 早期版本把 JSON null 当正文拼进内容，产生了
     * "ull"、"lullnull"、"nullnullnull…" 这类混合垃圾。
     * 这里按 "null" 出现密度判断：占比较高才判定为污染并剥离，
     * 避免误伤正文里正常出现的 null 字样（如代码示例）。
     */
    private fun cleanNullPollution(text: String): String {
        if (text.isBlank()) return text
        val count = Regex("null").findAll(text).count()
        if (count == 0) return text

        // 污染判定：null 反复出现，或占文本比重较高
        val polluted = count >= 3 || (text.length > 0 && count * 4L >= text.length)
        if (!polluted) return text

        var s = text.replace("null", "")
        // 剥离污染后常见的孤立碎片
        s = s.replace(Regex("(?:^|[\\s,.])(?:lull|lul|ull|lu)(?=[\\s,.]|$)"), "")
        s = s.trim()
        return if (s.isBlank()) "" else s
    }

    private fun readSummary(f: File): Summary? {
        val o = JSONObject(f.readText(Charsets.UTF_8))
        val msgs = o.optJSONArray("messages")
        val last = if (msgs != null && msgs.length() > 0) msgs.getJSONObject(msgs.length() - 1) else null
        val preview = if (last != null) {
            str(last, "content")
                .replace("null", "")   // 兼容已被污染的旧数据
                .take(60)
        } else ""
        return Summary(
            id = str(o, "id", f.nameWithoutExtension),
            title = str(o, "title", "未命名对话").ifBlank { "未命名对话" },
            updatedAt = o.optLong("updatedAt", f.lastModified()),
            createdAt = o.optLong("createdAt", f.lastModified()),
            messageCount = o.optInt("messageCount", msgs?.length() ?: 0),
            pinned = o.optBoolean("pinned", false),
            folderId = str(o, "folderId"),
            presetId = str(o, "presetId", "deepseek"),
            model = str(o, "model"),
            preview = preview,
            lastError = last?.optBoolean("error", false) ?: false,
        )
    }

    // ---------------- 读写 ----------------

    /** 文件读写锁：流式回调在子线程，界面在主线程，必须串行化 */
    private val ioLock = Any()

    fun load(id: String): Conversation? = synchronized(ioLock) {
        val f = File(dir, "$id.json")
        if (!f.exists()) null
        else runCatching { parse(f.readText(Charsets.UTF_8)) }.getOrNull()
    }

    fun save(c: Conversation) = synchronized(ioLock) {
        val o = toJson(c)
        File(dir, "${c.id}.json").writeText(o.toString(), Charsets.UTF_8)
        updateIndex()
    }

    fun delete(id: String) = synchronized(ioLock) {
        File(dir, "$id.json").delete()
        updateIndex()
    }

    fun deleteAll() = synchronized(ioLock) {
        dir.listFiles()?.forEach { it.delete() }
        updateIndex()
    }

    /**
     * 从原始 JSON 导入一段对话。
     * 解析后重新落盘，保证格式统一。
     */
    fun importRaw(json: String): Boolean = synchronized(ioLock) {
        runCatching {
            val conv = parse(json)
            if (conv.id.isBlank()) return@runCatching false
            save(conv)
            true
        }.getOrDefault(false)
    }

    fun rename(id: String, title: String) {
        load(id)?.let { save(it.copy(title = title, updatedAt = System.currentTimeMillis())) }
    }

    fun setPinned(id: String, pinned: Boolean) {
        load(id)?.let { save(it.copy(pinned = pinned, updatedAt = System.currentTimeMillis())) }
    }

    fun moveToFolder(id: String, folderId: String) {
        load(id)?.let { save(it.copy(folderId = folderId)) }
    }

    /**
     * 把一个新交付物挂到最后一条 AI 消息上（12.1）。
     *
     * 为什么挂在消息而不是会话上：交付是「这一轮做了什么」的一部分。
     * 挂在会话上会丢掉时间线，用户回看时不知道哪个文件是哪一轮产出的。
     *
     * 同一条路径重复交付时替换而不是堆叠 —— 模型改了同一个文件两次，
     * 用户要看到的是最终那份，不是两条一模一样的卡片。
     */
    fun addDeliverable(conversationId: String, d: chat.api.manyi.com.core.model.Deliverable) {
        val c = load(conversationId) ?: return
        val msgs = c.messages.toMutableList()
        val idx = msgs.indexOfLast { it.isAssistant }
        if (idx < 0) return
        val target = msgs[idx]
        val merged = target.deliverables.filterNot { it.path == d.path } + d
        msgs[idx] = target.copy(deliverables = merged)
        save(c.copy(messages = msgs))
    }

    /**
     * 把工具步骤挂到最后一条 AI 消息上（12.1）。
     *
     * 整体替换而不是追加：调用方传的就是「本轮完整的步骤列表」，
     * 每轮结束时同步一次，避免多次调用把同一步记两遍。
     */
    fun setToolSteps(
        conversationId: String,
        steps: List<chat.api.manyi.com.core.model.ToolStepRecord>,
    ) {
        val c = load(conversationId) ?: return
        val msgs = c.messages.toMutableList()
        val idx = msgs.indexOfLast { it.isAssistant }
        if (idx < 0) return
        msgs[idx] = msgs[idx].copy(toolSteps = steps)
        save(c.copy(messages = msgs))
    }

    /** 追加消息 */
    fun appendMessage(conversationId: String, msg: ChatMessage): Conversation? {
        val c = load(conversationId) ?: return null
        val msgs = c.messages.toMutableList()
        msgs.add(msg)
        val now = System.currentTimeMillis()
        val title = if (c.title.isBlank() || c.title == "新对话") {
            // 用首条用户消息生成标题
            if (msg.isUser) msg.content.take(20) else c.title
        } else c.title
        val updated = c.copy(
            messages = msgs,
            updatedAt = now,
            title = title.ifBlank { "新对话" },
        )
        save(updated)
        return updated
    }

    /** 更新最后一条助手消息（流式过程中） */
    fun updateLastAssistant(conversationId: String, block: (ChatMessage) -> ChatMessage) {
        val c = load(conversationId) ?: return
        val msgs = c.messages.toMutableList()
        val idx = msgs.indexOfLast { it.isAssistant }
        if (idx < 0) return
        msgs[idx] = block(msgs[idx])
        save(c.copy(messages = msgs, updatedAt = System.currentTimeMillis()))
    }

    fun create(presetId: String, model: String, title: String = "新对话"): Conversation {
        val now = System.currentTimeMillis()
        val c = Conversation(
            id = java.util.UUID.randomUUID().toString(),
            title = title,
            createdAt = now,
            updatedAt = now,
            messages = emptyList(),
            presetId = presetId,
            model = model,
        )
        save(c)
        return c
    }

    // ---------------- 索引 ----------------

    private fun updateIndex() {
        runCatching {
            val arr = JSONArray()
            list().forEach { s ->
                arr.put(JSONObject().apply {
                    put("id", s.id)
                    put("title", s.title)
                    put("updatedAt", s.updatedAt)
                    put("pinned", s.pinned)
                })
            }
            indexFile.writeText(arr.toString(), Charsets.UTF_8)
        }
    }

    // ---------------- JSON ----------------

    private fun toJson(c: Conversation): JSONObject = JSONObject().apply {
        put("id", c.id)
        put("title", c.title)
        put("createdAt", c.createdAt)
        put("updatedAt", c.updatedAt)
        put("pinned", c.pinned)
        put("folderId", c.folderId)
        put("presetId", c.presetId)
        put("model", c.model)
        put("messageCount", c.messages.size)

        val arr = JSONArray()
        c.messages.forEach { m ->
            arr.put(JSONObject().apply {
                put("id", m.id)
                put("role", m.role)
                put("content", m.content)
                put("reasoning", m.reasoning)
                put("createdAt", m.createdAt)
                put("model", m.model)
                put("presetId", m.presetId)
                put("promptTokens", m.promptTokens)
                put("completionTokens", m.completionTokens)
                put("cachedTokens", m.cachedTokens)
                put("elapsedMs", m.elapsedMs)
                put("thinkingMs", m.thinkingMs)
                put("error", m.error)
                if (m.attachments.isNotEmpty()) {
                    val as_ = JSONArray()
                    m.attachments.forEach { a ->
                        as_.put(JSONObject().apply {
                            put("kind", a.kind); put("name", a.name)
                            put("mime", a.mime); put("bytes", a.bytes)
                            // 图片本体单独落盘，这里只记文件名（见 AttachmentStore）
                            if (a.fileId.isNotBlank()) put("fileId", a.fileId)
                        })
                    }
                    put("attachments", as_)
                }
                // 联网搜索来源
                if (m.sources.isNotEmpty()) {
                    val ss = JSONArray()
                    m.sources.forEach { s ->
                        ss.put(JSONObject().apply {
                            put("title", s.title)
                            put("url", s.url)
                            if (s.snippet.isNotBlank()) put("snippet", s.snippet)
                            if (s.siteName.isNotBlank()) put("siteName", s.siteName)
                            if (s.publishedAt.isNotBlank()) put("publishedAt", s.publishedAt)
                        })
                    }
                    put("sources", ss)
                }
                // 交付物（12.1）：模型这一轮写进工作区的文件
                if (m.deliverables.isNotEmpty()) {
                    val ds = JSONArray()
                    m.deliverables.forEach { d ->
                        ds.put(JSONObject().apply {
                            put("path", d.path)
                            put("name", d.name)
                            put("bytes", d.bytes)
                            put("createdAt", d.createdAt)
                        })
                    }
                    put("deliverables", ds)
                }
                // 工具步骤（12.1）：这一轮做了什么
                if (m.toolSteps.isNotEmpty()) {
                    val ts = JSONArray()
                    m.toolSteps.forEach { s ->
                        ts.put(JSONObject().apply {
                            put("tool", s.tool)
                            put("ok", s.ok)
                            put("summary", s.summary)
                            if (s.arg.isNotBlank()) put("arg", s.arg)
                            if (s.output.isNotBlank()) put("output", s.output)
                        })
                    }
                    put("toolSteps", ts)
                }
            })
        }
        put("messages", arr)
    }

    private fun parse(raw: String): Conversation {
        val o = JSONObject(raw)
        val msgs = ArrayList<ChatMessage>()
        o.optJSONArray("messages")?.let { arr ->
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                val atts = ArrayList<Attachment>()
                m.optJSONArray("attachments")?.let { aa ->
                    for (j in 0 until aa.length()) {
                        val a = aa.optJSONObject(j) ?: continue
                        atts.add(Attachment(
                            kind = a.optString("kind", ""),
                            name = a.optString("name", ""),
                            mime = a.optString("mime", ""),
                            bytes = a.optLong("bytes", 0),
                            fileId = str(a, "fileId"),
                        ))
                    }
                }
                // 联网搜索来源
                val srcs = ArrayList<SearchSource>()
                m.optJSONArray("sources")?.let { ss ->
                    for (j in 0 until ss.length()) {
                        val s = ss.optJSONObject(j) ?: continue
                        srcs.add(SearchSource(
                            title = str(s, "title"),
                            url = str(s, "url"),
                            snippet = str(s, "snippet"),
                            siteName = str(s, "siteName"),
                            publishedAt = str(s, "publishedAt"),
                        ))
                    }
                }
                // 交付物（12.1）
                val dels = ArrayList<Deliverable>()
                m.optJSONArray("deliverables")?.let { ds ->
                    for (j in 0 until ds.length()) {
                        val d = ds.optJSONObject(j) ?: continue
                        dels.add(Deliverable(
                            path = str(d, "path"),
                            name = str(d, "name"),
                            bytes = d.optLong("bytes", 0),
                            createdAt = d.optLong("createdAt", 0),
                        ))
                    }
                }
                // 工具步骤（12.1）
                val tsteps = ArrayList<ToolStepRecord>()
                m.optJSONArray("toolSteps")?.let { ts ->
                    for (j in 0 until ts.length()) {
                        val s = ts.optJSONObject(j) ?: continue
                        tsteps.add(ToolStepRecord(
                            tool = str(s, "tool"),
                            ok = s.optBoolean("ok", true),
                            summary = str(s, "summary"),
                            arg = str(s, "arg"),
                            output = str(s, "output"),
                        ))
                    }
                }
                msgs.add(ChatMessage(
                    id = str(m, "id", java.util.UUID.randomUUID().toString()),
                    role = str(m, "role", "user").ifBlank { "user" },
                    // 兼容已污染数据：清洗历史 null 污染
                    content = cleanNullPollution(str(m, "content")),
                    reasoning = cleanNullPollution(str(m, "reasoning")),
                    attachments = atts,
                    sources = srcs,
                    deliverables = dels,
                    toolSteps = tsteps,
                    createdAt = m.optLong("createdAt", 0),
                    model = str(m, "model"),
                    presetId = str(m, "presetId"),
                    promptTokens = m.optInt("promptTokens", 0),
                    completionTokens = m.optInt("completionTokens", 0),
                    cachedTokens = m.optInt("cachedTokens", 0),
                    elapsedMs = m.optLong("elapsedMs", 0),
                    thinkingMs = m.optLong("thinkingMs", 0),
                    error = m.optBoolean("error", false),
                ))
            }
        }
        return Conversation(
            id = str(o, "id"),
            title = str(o, "title", "未命名对话").ifBlank { "未命名对话" },
            createdAt = o.optLong("createdAt", 0),
            updatedAt = o.optLong("updatedAt", 0),
            messages = msgs,
            folderId = str(o, "folderId"),
            pinned = o.optBoolean("pinned", false),
            presetId = str(o, "presetId", "deepseek"),
            model = str(o, "model"),
        )
    }
}
