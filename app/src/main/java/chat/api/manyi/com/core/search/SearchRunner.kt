package chat.api.manyi.com.core.search

import chat.api.manyi.com.core.api.ApiClient
import chat.api.manyi.com.core.model.ChatMessage
import chat.api.manyi.com.core.model.PromptBuilder
import chat.api.manyi.com.core.model.ProviderConfig
import chat.api.manyi.com.core.model.SearchSource
import chat.api.manyi.com.core.store.SettingsStore
import chat.api.manyi.com.core.security.ApiKeyVault
import chat.api.manyi.com.core.model.ProviderPreset

/**
 * 搜索执行器 —— 被动联网的「执行端」。
 *
 * 11.0 把联网拆成两半：
 *   ① 模型判断要不要搜，输出 `[[SEARCH: 词]]`（[PromptBuilder] 负责声明规则）
 *   ② 客户端拿到词后真的去搜（本类负责）
 *
 * 为什么要单独抽出来：
 * 以前搜索逻辑长在 `ChatActivity.runCrossVendorSearch` 里，是「点发送就先搜」。
 * 被动模式下搜索发生在「对话已经开始之后」，并且官方 API 与第三方渠道
 * 都要走同一条路 —— 留在 Activity 里会让凭据解析和 UI 纠缠。
 *
 * 本类只做一件事：给一个搜索词，返回「摘要文本 + 来源列表」。
 * 不碰 UI、不碰消息存储，失败一律返回 null（调用方负责降级）。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object SearchRunner {

    /** 一次搜索的结果 */
    data class Result(
        /** 拼好的资料摘要，供插入对话 */
        val digest: String,
        /** 结构化来源，供气泡展示 */
        val sources: List<SearchSource>,
        /** 实际执行搜索的那家供应商名，用于提示与署名 */
        val ownerName: String,
        /** 搜索词，用于界面反馈 */
        val query: String,
        /** 失败原因（成功时为空） */
        val error: String = "",
    ) {
        val ok: Boolean get() = digest.isNotBlank() || sources.isNotEmpty()
    }

    /**
     * 执行一次搜索。
     *
     * 同步阻塞，调用方必须放在后台线程。内部会自己 new / release ApiClient。
     *
     * @param owner    搜索供应商（组合里配的那家，或对话供应商自己）
     * @param query    搜索词
     * @param settings 用于读 profile（baseUrl / 模型 / keyRef）
     * @param vault    API Key 保险箱
     */
    fun search(
        owner: ProviderPreset,
        query: String,
        settings: SettingsStore,
        vault: ApiKeyVault,
    ): Result? {
        val q = query.trim()
        if (q.isBlank()) return null

        val profile = settings.loadProfiles().firstOrNull {
            it.presetId == owner.id || it.id == owner.id
        }
        val keyRef = profile?.apiKeyRef ?: "key_${owner.id}"
        val apiKey = vault.get(keyRef).ifBlank { vault.get("key_${owner.id}") }

        // 搜索供应商自己的默认模型：搜索场景不需要用户指定的那个模型，
        // 用小而快的默认模型即可，也避免「用户选了不支持搜索的模型」。
        val cfg = ProviderConfig(
            presetId = owner.id,
            baseUrl = profile?.baseUrl?.ifBlank { owner.baseUrl } ?: owner.baseUrl,
            apiKey = apiKey,
            model = owner.defaultModelId,
            thinkingEnabled = false,
            stream = true,
            // 这一层必须开：搜索供应商自己得真的联网
            webSearch = true,
        )

        val helper = ApiClient()
        val buf = StringBuilder()
        val found = LinkedHashMap<String, SearchSource>()
        var failure: String? = null
        // 【关键】ApiClient.streamChat 是「丢进线程池就返回」的异步接口，
        // 不是阻塞调用。原来这里在 streamChat 之后直接读 buf，
        // 那时后台线程还没跑完，buf 一定是空的 ——
        // 表现就是每次搜索都「上游没有返回任何内容」。
        // 所以必须用闩锁把异步结果等回来。
        val latch = java.util.concurrent.CountDownLatch(1)

        try {
            helper.streamChat(
                cfg, owner,
                listOf(ChatMessage(role = "user", content = q)),
                // 搜索助手提示词要明确三件事：
                //  ① 今天是几号（否则会把旧闻当新闻，或判断错「最新」）
                //  ② 必须真的联网（有些模型会偷懒，直接凭记忆答）
                //  ③ 不许说自己没有联网能力 —— 这句一旦流进最终答案，
                //     用户就会以为整个应用都不能联网
                "你是联网搜索助手。" +
                        PromptBuilder.searchHint() +
                        "请务必使用联网搜索工具检索「$q」，不要凭记忆回答。" +
                        "只输出检索到的事实要点，每行一条，不要客套话，" +
                        "也不要说「我没有联网功能」这类话——你正在联网。",
                null,
                object : ApiClient.StreamCallback {
                    override fun onContentDelta(delta: String) { buf.append(delta) }
                    override fun onReasoningDelta(delta: String) {}
                    override fun onUsage(prompt: Int, completion: Int, cached: Int) {}

                    override fun onSources(sources: List<SearchSource>) {
                        // 不收集来源的话，用户看不到「搜索到 N 个网页」，
                        // 看起来就像根本没联网
                        sources.forEach { s ->
                            val k = s.url.ifBlank { s.title }
                            if (k.isNotBlank()) found[k] = s
                        }
                    }

                    override fun onDone() { latch.countDown() }
                    override fun onError(message: String, cause: Throwable?) {
                        failure = message
                        latch.countDown()
                    }
                }
            )
            // 上限 45 秒：搜索不该比这更久，卡住也要能降级
            if (!latch.await(45, java.util.concurrent.TimeUnit.SECONDS)) {
                failure = "搜索超时"
                runCatching { helper.cancel() }
            }
        } catch (t: Throwable) {
            failure = t.message ?: "搜索请求失败"
        } finally {
            runCatching { helper.release() }
        }

        val text = buf.toString().trim()
        if (text.isBlank() && found.isEmpty()) {
            // 把失败原因带出去。不带上就只能提示「没有结果」，
            // 而真实原因可能是 401 / 端点不通 / 该模型不支持搜索，
            // 排障时完全看不出是哪一种。
            return Result(
                digest = "",
                sources = emptyList(),
                ownerName = owner.name,
                query = q,
                error = failure ?: "上游没有返回任何内容",
            )
        }

        val digest = buildString {
            append(text)
            if (found.isNotEmpty()) {
                if (text.isNotBlank()) append("\n\n")
                append("【参考来源】\n")
                found.values.take(8).forEachIndexed { i, s ->
                    append(i + 1).append(". ")
                    if (s.title.isNotBlank()) append(s.title)
                    if (s.url.isNotBlank()) append("  ").append(s.url)
                    append('\n')
                }
            }
        }.trim()

        return Result(
            digest = digest,
            sources = found.values.toList(),
            ownerName = owner.name,
            query = q,
        )
    }
}
