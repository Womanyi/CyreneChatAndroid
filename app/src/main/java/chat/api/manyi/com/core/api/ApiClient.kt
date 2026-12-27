package chat.api.manyi.com.core.api

import android.util.Log

import chat.api.manyi.com.core.model.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * OpenAI 兼容的流式 API 客户端
 * 直接实现，不引入 OkHttp（保持体积与 32 位兼容）
 */
class ApiClient {

    interface StreamCallback {
        fun onContentDelta(delta: String)
        fun onReasoningDelta(delta: String)
        fun onUsage(prompt: Int, completion: Int, cached: Int)
        /** 联网搜索抓到的来源，可能多次回调（每个搜索步骤一次） */
        fun onSources(sources: List<chat.api.manyi.com.core.model.SearchSource>) {}
        fun onDone()
        fun onError(message: String, cause: Throwable? = null)
    }

    private val pool = Executors.newCachedThreadPool()

    /**
     * 【14.3】每个请求各自的连接句柄。
     *
     * 以前是一个共享的 `current: HttpURLConnection?`。工具交接时
     * 第一轮被 cancel() 后，它的后台线程在异常收尾里仍会执行
     * `current?.disconnect(); current = null` —— 如果此时第二轮请求已经发出，
     * 被掐断的就是**第二轮**的连接，表现就是「调用工具 / 读文件后回答刚开始就停」。
     *
     * 现在每个请求持有自己的 [RequestHandle]：取消只断开当前这一份，
     * 收尾只清理自己这一份，绝不会误伤后面的请求。
     */
    private class RequestHandle {
        @Volatile var conn: HttpURLConnection? = null
    }

    private val current = java.util.concurrent.atomic.AtomicReference<RequestHandle?>(null)

    /**
     * 最近一次请求中「联网搜索无法使用」的供应商名。
     *
     * 用于在 UI 上明确告知用户：搜索开关是开的，但这家的接口
     * 没有可靠的托管搜索格式，本次请求没有附带 tools（避免 400）。
     * 空字符串表示没有这个问题。
     */
    @Volatile
    var unsupportedWebSearch: String = ""
        private set

    /** 取消当前请求 */
    fun cancel() {
        val h = current.getAndSet(null)
        runCatching { h?.conn?.disconnect() }
    }

    /**
     * 释放线程池。
     * Activity 销毁时必须调用，否则缓存线程会一直存活。
     * 注意：释放后本实例不可再复用。
     */
    fun release() {
        val h = current.getAndSet(null)
        runCatching { h?.conn?.disconnect() }
        runCatching { pool.shutdownNow() }
    }

    /**
     * 发起流式对话
     * @param cfg 供应商配置（含 baseUrl / apiKey / model）
     * @param preset 对应预设（用于决定思考参数格式）
     * @param messages 历史消息
     * @param searchPreset 联网搜索使用的供应商预设。
     *        为空或与 preset 相同时，用对话供应商自己的搜索；
     *        不同时则用它的 tools 格式（API 组合功能）。
     */
    fun streamChat(
        cfg: ProviderConfig,
        preset: ProviderPreset,
        messages: List<ChatMessage>,
        systemPrompt: String = "",
        searchPreset: ProviderPreset? = null,
        cb: StreamCallback,
    ) {
        pool.execute {
            val handle = RequestHandle()
            current.set(handle)
            try {
                doStream(cfg, preset, messages, systemPrompt, searchPreset, cb, handle)
            } catch (t: Throwable) {
                // 兜底：只清理并断开**自己这一份**连接，
                // 绝不碰后续请求已经建立的新连接（14.3）
                runCatching { handle.conn?.disconnect() }
                handle.conn = null
                current.compareAndSet(handle, null)
                // 被用户取消的情况不报错
                if (t is java.io.IOException && t.message?.contains("closed", true) == true) {
                    cb.onDone()
                } else {
                    cb.onError(t.message ?: "未知错误", t)
                }
            } finally {
                current.compareAndSet(handle, null)
            }
        }
    }

    private fun doStream(
        cfg: ProviderConfig,
        preset: ProviderPreset,
        messages: List<ChatMessage>,
        systemPrompt: String,
        searchPreset: ProviderPreset?,
        cb: StreamCallback,
        handle: RequestHandle,
    ) {
        // 【14.6】DeepSeek 的 Anthropic 兼容协议（base_url = https://api.deepseek.com/anthropic）
        // 走 /v1/messages 的 SSE 格式，与 OpenAI /chat/completions 不同，单独分流。
        if (preset.id == "deepseek_anthropic") {
            doStreamAnthropic(cfg, preset, messages, systemPrompt, cb, handle)
            return
        }
        val url = URL(trimSlash(cfg.baseUrl) + "/chat/completions")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 30_000
            readTimeout = 300_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "text/event-stream")
            if (cfg.apiKey.isNotBlank()) {
                // MiMo 用 api-key 头，其余用 Bearer
                if (preset.id == "mimo") {
                    setRequestProperty("api-key", cfg.apiKey)
                    setRequestProperty("Authorization", "Bearer ${cfg.apiKey}")
                } else {
                    setRequestProperty("Authorization", "Bearer ${cfg.apiKey}")
                }
            }
            if (preset.id == "openrouter") {
                setRequestProperty("HTTP-Referer", "https://chat.api.manyi.com")
                setRequestProperty("X-Title", "Chatsuper")
            }
        }
        handle.conn = conn

        val body = buildBody(cfg, preset, messages, systemPrompt, searchPreset)
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

        val code = conn.responseCode
        if (code !in 200..299) {
            val err = runCatching {
                (conn.errorStream ?: conn.inputStream)?.bufferedReader()?.use { it.readText() }
            }.getOrNull().orEmpty()

            // 【自动降级】服务端认出了联网搜索工具，但账号没开通这项服务时，
            // 直接报错会让「一次搜不了」变成「整轮对话都失败」——体验很差。
            // 这里自动去掉 tools 再请求一次，让对话本身正常走完，
            // 同时记下原因，由上层提示「联网没开通」。
            val msg = extractError(err).lowercase()
            val webNotEnabled = msg.contains("websearchenabled is false") ||
                    msg.contains("web search tool found in the request body")
            if (code == 400 && webNotEnabled && cfg.webSearch) {
                runCatching { conn.disconnect() }
                handle.conn = null
                runCatching { Log.w("ApiClient", "联网未开通，降级重试不带 tools") }
                unsupportedWebSearch = preset.name + " 未开通联网搜索"
                // 关掉搜索标记后重来一次
                doStream(cfg.copy(webSearch = false), preset, messages, systemPrompt, null, cb, handle)
                return
            }

            cb.onError(friendlyError(code, extractError(err), hostOf(cfg.baseUrl)))
            runCatching { conn.disconnect() }
            handle.conn = null
            return
        }

        var gotContent = false
        // 是否收到过思考内容。
        // 用途见收尾处：有思考但没正文不该判成「空响应」。
        var gotReasoning = false
        // 联网搜索抓到的来源，最后统一回调
        val collectedSources = ArrayList<chat.api.manyi.com.core.model.SearchSource>()
        BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
            var promptTok = 0
            var compTok = 0
            var cacheTok = 0

            while (true) {
                val line = reader.readLine() ?: break
                val raw = line.trim()
                if (raw.isEmpty()) continue
                if (!raw.startsWith("data:")) continue
                val payload = raw.removePrefix("data:").trim()
                if (payload == "[DONE]") break

                try {
                    val obj = JSONObject(payload)

                    // usage（部分厂商在最后一块返回）
                    obj.optJSONObject("usage")?.let { u ->
                        promptTok = u.optInt("prompt_tokens", promptTok)
                        compTok = u.optInt("completion_tokens", compTok)
                        u.optJSONObject("prompt_tokens_details")?.let {
                            cacheTok = it.optInt("cached_tokens", cacheTok)
                        }
                        u.optInt("prompt_cache_hit_tokens", -1).let {
                            if (it >= 0) cacheTok = it
                        }
                    }

                    val choices = obj.optJSONArray("choices") ?: continue
                    if (choices.length() == 0) continue
                    val delta = choices.getJSONObject(0).optJSONObject("delta") ?: continue

                    // 注意：org.json 的 optString 遇到字面量 null 会返回 "null" 字符串，
                    // 必须用 safeStr 判空，否则流式输出会拼出 nullnullnull…
                    safeStr(delta, "reasoning_content").let {
                        if (it.isNotEmpty()) {
                            gotReasoning = true
                            cb.onReasoningDelta(it)
                        }
                    }
                    safeStr(delta, "reasoning").let {
                        if (it.isNotEmpty()) {
                            gotReasoning = true
                            cb.onReasoningDelta(it)
                        }
                    }
                    safeStr(delta, "content").let {
                        if (it.isNotEmpty()) {
                            gotContent = true
                            cb.onContentDelta(it)
                        }
                    }
                    // 部分厂商用非流式字段返回
                    choices.getJSONObject(0).optJSONObject("message")?.let { msg ->
                        safeStr(msg, "content").let {
                            if (it.isNotEmpty() && !gotContent) {
                                gotContent = true
                                cb.onContentDelta(it)
                            }
                        }
                        // 非流式响应里也带来源
                        val mSrc = parseSources(msg)
                        if (mSrc.isNotEmpty()) {
                            collectedSources.addAll(mSrc)
                        }
                    }

                    // ---- 联网搜索来源 ----
                    // DeepSeek 把完整数据放在最后一块的 delta 里：
                    //   delta.server_tool_calls[].calls[].sources[]
                    //   delta.annotations[]（引用）
                    val dSrc = parseSources(delta)
                    if (dSrc.isNotEmpty()) {
                        collectedSources.addAll(dSrc)
                    }
                } catch (_: Exception) {
                    // 单个事件解析失败不中断整个流
                }
            }

            // 汇总去重后一次性回调，避免界面上反复闪
            if (collectedSources.isNotEmpty()) {
                val merged = LinkedHashMap<String, chat.api.manyi.com.core.model.SearchSource>()
                collectedSources.forEach { s ->
                    val key = s.url.ifBlank { s.title }
                    if (key.isNotBlank() && !merged.containsKey(key)) merged[key] = s
                }
                cb.onSources(merged.values.toList())
            }

            if (promptTok > 0 || compTok > 0) {
                cb.onUsage(promptTok, compTok, cacheTok)
            }
            // 空响应：只报错误，不再发 onDone（避免重复收尾）
            //
            // 【有思考无正文】
            // 有些模型（MiniMax + 高预算思考是典型）会把预算全花在思考上，
            // 正文一个字都不剩。此时 gotContent 为 false，
            // 但从用户视角看「它明明想了半天」，报一句
            // 「模型没有返回内容」既没解释力、又把思考块也一起清掉了。
            // 所以：只要已经有思考内容，就按正常收尾走，
            // 让思考块留在气泡里，而不是当成失败。
            if (!gotContent && !gotReasoning) {
                cb.onError("模型没有返回内容，请检查模型名与账号权限")
            } else {
                cb.onDone()
            }
        }
        runCatching { conn.disconnect() }
        handle.conn = null
    }

    /**
     * 【14.6】DeepSeek Anthropic 兼容协议：`POST {base}/v1/messages`。
     *
     * 官方文档（api-docs.deepseek.com/zh-cn/guides/anthropic_api/）：
     *  · base_url = https://api.deepseek.com/anthropic
     *  · 鉴权：`x-api-key: <KEY>` 或 `Authorization: Bearer <KEY>`（两者都支持）
     *  · 请求体：{ model, max_tokens, stream: true, system, messages, thinking?, output_config? }
     *    - thinking: { type: "enabled" | "disabled" }（budget_tokens 被忽略）
     *    - output_config: { effort: "low" | "high" | "max" }
     *  · 流式响应是 Anthropic SSE：
     *    message_start / content_block_start / content_block_delta(text_delta|thinking_delta)
     *    / message_delta(usage) / message_stop
     */
    private fun doStreamAnthropic(
        cfg: ProviderConfig,
        preset: ProviderPreset,
        messages: List<ChatMessage>,
        systemPrompt: String,
        cb: StreamCallback,
        handle: RequestHandle,
    ) {
        val base = trimSlash(cfg.baseUrl).ifBlank { "https://api.deepseek.com/anthropic" }
        val url = URL(base + "/v1/messages")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 30_000
            readTimeout = 300_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "text/event-stream")
            if (cfg.apiKey.isNotBlank()) {
                // 两种鉴权头都带上：官方两种都支持，兼容网关也总认一个
                setRequestProperty("x-api-key", cfg.apiKey)
                setRequestProperty("Authorization", "Bearer ${cfg.apiKey}")
            }
        }
        handle.conn = conn

        val model = cfg.model.ifBlank { preset.defaultModelId }
        val maxTokens = if (cfg.maxTokens > 0) cfg.maxTokens else 32_768
        val root = JSONObject().apply {
            put("model", model)
            put("max_tokens", maxTokens)
            put("stream", true)
            if (systemPrompt.isNotBlank()) put("system", systemPrompt)
            put("messages", buildAnthropicMessages(messages))
            // 思考：开启 → enabled + output_config.effort；关闭 → disabled
            if (cfg.thinkingEnabled) {
                put("thinking", JSONObject().put("type", "enabled"))
                val eff = when (cfg.effort.trim().lowercase()) {
                    "low", "minimal" -> "low"
                    "max", "ultra" -> "max"
                    else -> "high"
                }
                put("output_config", JSONObject().put("effort", eff))
            } else {
                put("thinking", JSONObject().put("type", "disabled"))
            }
        }
        conn.outputStream.use { it.write(root.toString().toByteArray(Charsets.UTF_8)) }

        val code = conn.responseCode
        if (code !in 200..299) {
            val err = runCatching {
                (conn.errorStream ?: conn.inputStream)?.bufferedReader()?.use { it.readText() }
            }.getOrNull().orEmpty()
            cb.onError(friendlyError(code, extractError(err), hostOf(base)))
            runCatching { conn.disconnect() }
            handle.conn = null
            return
        }

        var gotContent = false
        var gotReasoning = false
        var promptTok = 0
        var compTok = 0
        var cacheTok = 0

        BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                val raw = line.trim()
                if (raw.isEmpty() || !raw.startsWith("data:")) continue
                val payload = raw.removePrefix("data:").trim()
                if (payload.isEmpty() || payload == "[DONE]") continue
                val obj = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                when (obj.optString("type")) {
                    "content_block_start" -> {
                        val block = obj.optJSONObject("content_block") ?: continue
                        when (block.optString("type")) {
                            "text" -> {
                                val t = block.optString("text", "")
                                if (t.isNotEmpty()) { gotContent = true; cb.onContentDelta(t) }
                            }
                            "thinking" -> {
                                val t = block.optString("thinking", "")
                                if (t.isNotEmpty()) { gotReasoning = true; cb.onReasoningDelta(t) }
                            }
                        }
                    }
                    "content_block_delta" -> {
                        val d = obj.optJSONObject("delta") ?: continue
                        when (d.optString("type")) {
                            "text_delta" -> {
                                val t = d.optString("text", "")
                                if (t.isNotEmpty()) { gotContent = true; cb.onContentDelta(t) }
                            }
                            "thinking_delta" -> {
                                val t = d.optString("thinking", "")
                                if (t.isNotEmpty()) { gotReasoning = true; cb.onReasoningDelta(t) }
                            }
                        }
                    }
                    "message_start" -> {
                        // 初始 usage：input_tokens 不含缓存命中；cache_read_input_tokens 为命中量
                        val u = obj.optJSONObject("message")?.optJSONObject("usage") ?: continue
                        promptTok = u.optInt("input_tokens", promptTok)
                        cacheTok = u.optInt("cache_read_input_tokens", cacheTok)
                    }
                    "message_delta" -> {
                        // 以最后一个 message_delta.usage 为准（不要与 message_start 相加）
                        val u = obj.optJSONObject("usage") ?: continue
                        u.optInt("output_tokens", compTok).let { if (it > 0) compTok = it }
                        u.optInt("input_tokens", -1).let { if (it >= 0) promptTok = it }
                        u.optInt("cache_read_input_tokens", -1).let { if (it >= 0) cacheTok = it }
                    }
                    "error" -> {
                        val e = obj.optJSONObject("error")
                        val msg = e?.optString("message") ?: "上游返回错误"
                        cb.onError(msg)
                        runCatching { conn.disconnect() }
                        handle.conn = null
                        return
                    }
                }
            }
        }
        runCatching { conn.disconnect() }
        handle.conn = null
        if (promptTok > 0 || compTok > 0) cb.onUsage(promptTok, compTok, cacheTok)
        if (!gotContent && !gotReasoning) {
            cb.onError("模型没有返回内容，请检查模型名与账号权限")
        } else {
            cb.onDone()
        }
    }

    /**
     * 【14.6】把历史转成 Anthropic Messages 格式（user / assistant 严格交替）。
     *
     * · 相邻同角色消息合并（工具结果以 user 角色紧跟用户提问插入，直接发会 400）
     * · 图片：{type:"image", source:{type:"base64", media_type, data}}
     * · 纯文本消息保持字符串形态
     * · 思考模式回传：assistant 的 thinking 块放在 content 数组最前（官方建议原样回传）
     */
    private fun buildAnthropicMessages(messages: List<ChatMessage>): JSONArray {
        val arr = JSONArray()
        messages.forEach { msg ->
            if (msg.role == "system") return@forEach
            val role = if (msg.isUser) "user" else "assistant"
            val images = msg.attachments.filter { it.isImage && it.base64.isNotBlank() }
            if (msg.content.isBlank() && images.isEmpty()) return@forEach

            val parts = JSONArray()
            if (msg.content.isNotBlank()) {
                parts.put(JSONObject().put("type", "text").put("text", msg.content))
            }
            images.forEach { img ->
                parts.put(
                    JSONObject().put("type", "image").put(
                        "source",
                        JSONObject()
                            .put("type", "base64")
                            .put("media_type", img.mime.ifBlank { "image/png" })
                            .put("data", img.base64)
                    )
                )
            }
            val last = if (arr.length() > 0) arr.optJSONObject(arr.length() - 1) else null
            if (last != null && last.optString("role") == role) {
                val merged = JSONArray()
                when (val prev = last.opt("content")) {
                    is String -> if (prev.isNotBlank()) merged.put(
                        JSONObject().put("type", "text").put("text", prev)
                    )
                    is JSONArray -> for (i in 0 until prev.length()) merged.put(prev.get(i))
                }
                for (i in 0 until parts.length()) merged.put(parts.get(i))
                last.put("content", merged)
            } else {
                val content: Any = if (images.isEmpty()) msg.content else parts
                arr.put(JSONObject().put("role", role).put("content", content))
            }
        }
        return arr
    }

    /** 把常见 HTTP 错误翻译成可操作的中文提示 */
    private fun friendlyError(code: Int, raw: String, host: String = ""): String {
        val hint = when (code) {
            401 -> "API Key 无效或已过期"
            403 -> "没有权限访问该模型"
            404 -> "接口地址或模型名不存在"
            429 -> "请求过于频繁或额度用尽"
            in 500..599 -> "服务商暂时不可用"
            else -> ""
        }
        val detail = raw.take(240).ifBlank { "" }
        // 带上主机名：多供应商并存时，一条 402 光看错误码分不清是谁，
        // 用户没法判断该充值、该换 key，还是该改组合里的搜索供应商。
        val where = host.takeIf { it.isNotBlank() }?.let { "\n（${it}）" } ?: ""
        return if (hint.isNotBlank()) "HTTP $code · $hint$where\n$detail" else "HTTP $code$where\n$detail"
    }

    /** 从 baseUrl 里取出主机名，失败就原样返回 */
    private fun hostOf(url: String): String = runCatching {
        java.net.URI(url).host ?: url
    }.getOrDefault(url)

    /** 拉取模型列表（功能 4：设置内刷新） */
    fun listModels(cfg: ProviderConfig, preset: ProviderPreset): Result<List<ModelOption>> {
        return runCatching {
            val url = URL(trimSlash(cfg.baseUrl) + "/models")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("Accept", "application/json")
                if (cfg.apiKey.isNotBlank()) {
                    if (preset.id == "mimo") setRequestProperty("api-key", cfg.apiKey)
                    else setRequestProperty("Authorization", "Bearer ${cfg.apiKey}")
                }
            }
            val code = conn.responseCode
            val text = if (code in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            }
            conn.disconnect()
            if (code !in 200..299) error("HTTP $code: $text")

            val arr: JSONArray = JSONObject(text).optJSONArray("data")
                ?: error("响应缺少 data 字段")
            val out = ArrayList<ModelOption>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", "")
                if (id.isBlank()) continue
                out.add(ModelOption(id, "", 128_000, false))
            }
            out.sortedBy { it.id }
        }
    }

    /** 测试连接 */
    fun testConnection(cfg: ProviderConfig, preset: ProviderPreset): Result<String> {
        return runCatching {
            val r = listModels(cfg, preset)
            r.getOrThrow()
            "连接正常 · 可用模型 ${r.getOrThrow().size} 个"
        }
    }

    // ---------------- 内部 ----------------

    /** 该模型名是否属于 Claude 家族（含 OpenRouter 的 `anthropic/claude-...` 前缀） */
    private fun isClaudeFamily(modelId: String): Boolean {
        val low = modelId.lowercase()
        return low.contains("claude") || low.contains("sonnet") ||
                low.contains("opus") || low.contains("haiku")
    }

    /**
     * Claude 的 `thinking.type` 该传什么。
     *
     * ## 为什么不能统一传 enabled
     *
     * 新模型（claude-sonnet-5-5 这类）已移除 `enabled`，传它直接 400：
     * ```
     * claude-sonnet-5-5 requires adaptive thinking or
     * thinking.type=between_tools; omit thinking or use one of those modes
     * ```
     * 而老模型（sonnet-4.x / opus-4.x）反过来**不认 adaptive** ——
     * 两边都得能用，所以只能按模型名分流。
     *
     * ## 分流依据
     *
     * 看主版本号：`sonnet-5`、`opus-5` 及以上用 `adaptive`；
     * 4.x 及更早、以及认不出型号的，保守用 `enabled`（老模型数量多，
     * 且 enabled 是它们唯一支持的形式）。
     *
     * 不选 `between_tools`：那是「只在工具调用之间思考」的受限模式，
     * 普通对话里几乎不思考，与用户打开开关的预期相反。
     */
    private fun claudeThinkingType(modelId: String): String {
        val low = modelId.lowercase()

        // 只处理 claude 家族：用户可能把别的模型挂在这个预设下
        if (!isClaudeFamily(low)) return "enabled"

        // 取主版本号：sonnet-5-5 → 5；sonnet-4.5 → 4；opus-4-1 → 4
        //
        // ⚠️ 必须限制在 1~2 位数字：
        //   `claude-3-5-sonnet-20241022` 这类老命名里，sonnet 后面跟的是
        //   **日期**而不是版本号。不设限会把 20241022 当成主版本，
        //   于是 3.5 被判成「≥5」错用 adaptive —— 旧模型不认 adaptive，
        //   反而把本来能用的模型改坏了。
        val major = Regex("(?:sonnet|opus|haiku)[-_. ]?(\\d{1,2})(?!\\d)")
            .find(low)
            ?.groupValues?.getOrNull(1)
            ?.toIntOrNull()
            ?: return "enabled"

        return if (major >= 5) "adaptive" else "enabled"
    }

    private fun buildBody(
        cfg: ProviderConfig,
        preset: ProviderPreset,
        messages: List<ChatMessage>,
        systemPrompt: String,
        searchPreset: ProviderPreset? = null,
    ): String {
        val root = JSONObject()
        root.put("model", cfg.model.ifBlank { preset.defaultModelId })
        root.put("stream", true)

        // temperature 默认 1.0；只在用户显式设置（≠1.0）时下发
        if (cfg.temperature != 1.0) root.put("temperature", cfg.temperature)
        if (cfg.maxTokens > 0) root.put("max_tokens", cfg.maxTokens)

        // 思考参数：按预设风格
        when (preset.thinkingStyle) {
            ThinkingStyle.DEEPSEEK -> {
                if (cfg.thinkingEnabled) {
                    val thinkingType = if (isClaudeFamily(cfg.model)) {
                        claudeThinkingType(cfg.model)
                    } else {
                        "enabled"
                    }
                    root.put("thinking", JSONObject().put("type", thinkingType))
                    // 【14.6.1 修复 DeepSeek 不可用】DeepSeek 上游的 reasoning_effort **只认 low / high**，
                    // 发 "max" 会直接 422 —— 14.6 按文档把 max 映射成 max，导致整个 DeepSeek 预设不可用。
                    // 这里一律折算到 low / high：minimal→low，medium/xhigh/extra_high/max/ultra→high。
                    // 这样无论全局档位来自哪个模型，发出去的永远是上游认识的值。
                    val eff = cfg.effort.trim().lowercase()
                    val safe = when (eff) {
                        "low", "minimal" -> "low"
                        "medium", "high", "xhigh", "extra_high",
                        "max", "ultra" -> "high"
                        else -> ""
                    }
                    if (safe.isNotBlank()) root.put("reasoning_effort", safe)
                } else {
                    root.put("thinking", JSONObject().put("type", "disabled"))
                }
            }
            ThinkingStyle.BOOLEAN -> {
                root.put("enable_thinking", cfg.thinkingEnabled)
                if (cfg.thinkingEnabled && preset.effortField.isNotBlank() && cfg.effort.isNotBlank()) {
                    cfg.effort.toIntOrNull()?.let { root.put(preset.effortField, it) }
                }
            }
            ThinkingStyle.EFFORT -> {
                // 开的时候发档位，关的时候**必须显式发 none**。
                //
                // 以前只在 enabled 时下发 reasoning_effort，关掉就什么都不发 ——
                // 上游的默认值大多是「开」，于是用户明明关了思考，
                // 模型照样吐 reasoning_content。这就是「关不掉」的根因。
                if (cfg.thinkingEnabled) {
                    if (cfg.effort.isNotBlank()) root.put("reasoning_effort", cfg.effort)
                } else {
                    root.put("reasoning_effort", "none")
                }
            }
            ThinkingStyle.TYPE_ONLY -> {
                if (cfg.thinkingEnabled) {
                    // 兜底：有些用户把 Claude 挂在这类预设下（自建配置），
                    // 而 Claude 新模型不认 enabled。这里按模型名自动分流，
                    // 免得用户为「预设选错」被迫手工排查。
                    val thinkingType = if (isClaudeFamily(cfg.model)) {
                        claudeThinkingType(cfg.model)
                    } else {
                        "enabled"
                    }
                    root.put("thinking", JSONObject().put("type", thinkingType))
                } else {
                    root.put("thinking", JSONObject().put("type", "disabled"))
                }
            }
            ThinkingStyle.CLAUDE -> {
                // Claude 的 type 取值与别家不同，见 [ThinkingStyle.CLAUDE]。
                if (cfg.thinkingEnabled) {
                    val type = claudeThinkingType(cfg.model.ifBlank { preset.defaultModelId })
                    root.put("thinking", JSONObject().put("type", type))
                } else {
                    // Anthropic 官方关闭写法就是 {type:"disabled"}
                    root.put("thinking", JSONObject().put("type", "disabled"))
                }
            }
            ThinkingStyle.NONE -> { /* 不传 */ }
        }

        // 未配置组合时 searchPreset 为空，回落到对话供应商自己
        //
        // 注意 DeepSeek 的约束：
        //  · 必须用 deepseek_web_search 且只能声明一次
        //  · 不能和其他 server tool 混用
        //  · web_search_options 会直接 400，所以只能走 tools
        unsupportedWebSearch = ""
        if (cfg.webSearch) {
            // 【关键】tools 必须按「请求实际发往的那家」来写，不能按组合里的搜索供应商写。
            //
            // 这里曾经写成 buildWebTools(searchPreset ?: preset)，是 5.2 引入的设计缺陷：
            // 组合里把搜索配成 DeepSeek、对话配成 MiMo 时，请求发往 MiMo 的地址，
            // 却带了 DeepSeek 专有的 {type:"deepseek_web_search"}，
            // 对方不认识这个字段，直接 400 —— 也就是「联网组合报 400」。
            //
            // 为什么不能跨厂商代理：OpenAI 兼容接口的 tools 是「本次请求的上下文」，
            // 由处理这一次请求的服务端执行。没有哪家支持「我帮你把 tools 转给别家」。
            // 所以组合里的搜索供应商，只有在它同时就是对话供应商时才有意义。
            // 优先用「对话供应商自己」的搜索能力。
            // 它自己支持就直接走它（MiMo / DeepSeek / OpenAI 都自带托管搜索），
            // 这样即便组合里配了别家搜索，也不会因为跨厂商而 400。
            val ownTools = buildWebTools(preset)
            if (ownTools != null && ownTools.length() > 0) {
                root.put("tools", ownTools)
                // 组合里另配了搜索、但本家自己就能搜 —— 当作正常，不提示
            } else if (searchPreset != null && searchPreset.id != preset.id) {
                // 本家不支持搜索，组合里指定的那家又没法代跑本次请求
                unsupportedWebSearch =
                    "${preset.name} 本身不支持联网搜索，而组合里的 ${searchPreset.name} 无法代跑"
            } else {
                unsupportedWebSearch = preset.name
            }
        }

        val arr = JSONArray()
        if (systemPrompt.isNotBlank()) {
            arr.put(JSONObject().put("role", "system").put("content", systemPrompt))
        }
        for (m in messages) {
            if (m.role == "system") continue
            val o = JSONObject().put("role", m.role)
            // 多模态：图片附件
            val imgs = m.attachments.filter { it.kind == "image" && it.base64.isNotBlank() }
            if (imgs.isNotEmpty()) {
                val parts = JSONArray()
                parts.put(JSONObject().put("type", "text").put("text", m.content))
                for (img in imgs) {
                    parts.put(
                        JSONObject().put("type", "image_url")
                            .put("image_url", JSONObject().put("url", "data:${img.mime};base64,${img.base64}"))
                    )
                }
                o.put("content", parts)
            } else {
                o.put("content", m.content)
            }
            // 思考模式下多轮需回传 reasoning_content：
            //  · 小米 MiMo：思考模式下多轮必须回传，否则 400
            //  · DeepSeek（14.6）：携带 tools 的请求，历史 assistant 必须回传 reasoning_content
            //    （即使该轮没真正调工具）—— 没有思考内容时也写空串占位
            if (preset.echoReasoning && m.role == "assistant") {
                if (m.reasoning.isNotBlank()) {
                    o.put("reasoning_content", m.reasoning)
                } else if (preset.id == "deepseek" && cfg.thinkingEnabled) {
                    o.put("reasoning_content", "")
                }
            }
            arr.put(o)
        }
        root.put("messages", arr)
        return root.toString()
    }

    /**
     * 按供应商生成联网搜索的 tools 字段。
     *
     * 各家格式确实不同，这里集中一处维护；
     * 未列入的厂商按通用 web_search 处理。
     */
    /**
     * 按供应商生成联网搜索的 tools 字段。
     *
     * 各家格式差异很大，且大部分厂商对错误格式直接返回 400：
     *
     *  · DeepSeek 必须是 `{type: "deepseek_web_search", name: "deepseek_web_search"}`
     *    只写 `web_search` 会 400。且它不能与其他工具混用、不能重复声明。
     *  · OpenAI 用 `web_search_preview`
     *  · OpenRouter 带 `openrouter:` 前缀
     *  · 智谱要嵌套 `web_search.enable`
     *  · 其余按通用 `web_search`
     */
    private fun buildWebTools(owner: ProviderPreset): JSONArray? = when (owner.id) {
        // DeepSeek：官方 web tools，名字必须完全一致，且只能声明一次、不能混用
        "deepseek" -> JSONArray().put(
            JSONObject()
                .put("type", "deepseek_web_search")
                .put("name", "deepseek_web_search")
        )
        // OpenAI 系：web_search_preview（官方托管工具）
        "openai" -> JSONArray().put(
            JSONObject().put("type", "web_search_preview")
        )
        // OpenRouter 带 openrouter: 前缀
        "openrouter" -> JSONArray().put(
            JSONObject().put("type", "openrouter:web_search")
        )
        // 智谱要嵌套 web_search.enable
        "zhipu" -> JSONArray().put(
            JSONObject().put("type", "web_search")
                .put("web_search", JSONObject().put("enable", true))
        )
        // 小米 MiMo：官方托管搜索，字段名是 web_search + max_keyword / force_search / limit
        //
        // 依据 https://mimo.mi.com/docs/zh-CN/quick-start/usage-guide/text-generation/tool-calling/web-search
        //   tools=[{"type":"web_search","max_keyword":3,"force_search":true,"limit":1,
        //           "user_location":{"type":"approximate","country":"China"}}]
        //
        // 之前这里（跟着通义那组）发的是 {"type":"web_search","name":"web_search"}：
        //  miMo 不认识 name 字段，会报 400 "Param Incorrect, param: function is not set"。
        //  这就是「联网组合报 400」的真正根因。
        "mimo" -> JSONArray().put(
            JSONObject()
                .put("type", "web_search")
                // 一轮最多 3 个关键词并发，控制插件调用次数与成本
                .put("max_keyword", 3)
                // 【11.0】去掉了 force_search: true。
                //
                // 原来写它是为了「避免模型判断不需要搜索而不联网」，
                // 那是主动模式下的无奈之举 —— 代价是每轮都无条件搜一次，
                // 连「你好」都搜。现在改成被动：搜不搜由模型按提示词判断，
                // 再由客户端执行，所以这里绝不能再强制。
                .put("limit", 1)
                .put(
                    "user_location",
                    JSONObject()
                        .put("type", "approximate")
                        .put("country", "China")
                )
        )
        // 通义千问 / 豆包·方舟：官方支持 enable_search 风格的托管搜索
        "qwen", "dashscope", "doubao", "ark", "volcengine" -> JSONArray().put(
            JSONObject().put("type", "web_search")
                .put("name", "web_search")
        )
        // Kimi（月之暗面）：内置 $web_search 工具
        "kimi", "moonshot" -> JSONArray().put(
            JSONObject().put("type", "builtin_function")
                .put("function", JSONObject().put("name", "\$web_search"))
        )
        // 百度文心：走 appbuilder 的 web_search
        "baidu", "wenxin", "ernie" -> JSONArray().put(
            JSONObject().put("type", "web_search")
        )
        // 其余一律返回 null —— 宁可不发 tools，也不要发一个对方不认的格式换回 400
        else -> null
    }
    /**
     * 从响应片段里提取联网搜索来源。
     *
     * 两种来源都要抓：
     *  ① server_tool_calls[].calls[].sources[]
     *     DeepSeek 在这里给出搜索结果的标题、URL、摘要、站点名、发布时间
     *  ② annotations[]（url_citation）
     *     引用角标，字段少但有时只有它
     *
     * 解析失败一律返回空列表，绝不影响正文流式输出。
     */
    private fun parseSources(obj: JSONObject): List<chat.api.manyi.com.core.model.SearchSource> {
        val out = ArrayList<chat.api.manyi.com.core.model.SearchSource>()

        runCatching {
            // ① server_tool_calls
            obj.optJSONArray("server_tool_calls")?.let { steps ->
                for (i in 0 until steps.length()) {
                    val step = steps.optJSONObject(i) ?: continue
                    val calls = step.optJSONArray("calls") ?: continue
                    for (j in 0 until calls.length()) {
                        val call = calls.optJSONObject(j) ?: continue
                        val sources = call.optJSONArray("sources") ?: continue
                        for (k in 0 until sources.length()) {
                            val s = sources.optJSONObject(k) ?: continue
                            val url = safeStr(s, "url")
                            val title = safeStr(s, "title")
                            if (url.isBlank() && title.isBlank()) continue
                            out.add(chat.api.manyi.com.core.model.SearchSource(
                                title = title,
                                url = url,
                                snippet = safeStr(s, "snippet"),
                                siteName = safeStr(s, "site_name"),
                                publishedAt = safeStr(s, "published_at"),
                            ))
                        }
                    }
                }
            }
        }

        runCatching {
            // ② annotations
            obj.optJSONArray("annotations")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val a = arr.optJSONObject(i) ?: continue
                    val cite = a.optJSONObject("url_citation") ?: a
                    val url = safeStr(cite, "url")
                    val title = safeStr(cite, "title")
                    if (url.isBlank() && title.isBlank()) continue
                    out.add(chat.api.manyi.com.core.model.SearchSource(
                        title = title,
                        url = url,
                    ))
                }
            }
        }

        return out
    }

    private fun extractError(raw: String): String {
        return runCatching {
            val o = JSONObject(raw)
            o.optJSONObject("error")?.optString("message")
                ?: o.optString("message", raw)
        }.getOrDefault(raw.take(300))
    }

    private fun trimSlash(s: String) = s.trimEnd('/')

    /**
     * 安全读取字符串字段。
     *
     * org.json 的 optString(key, default) 在值为 JSON null 时会返回字符串 "null"，
     * 而 isNull() 判断不受默认值影响。这里统一处理，避免把 null 当成正文。
     */
    private fun safeStr(o: JSONObject, key: String): String {
        if (o.isNull(key)) return ""
        val v = o.optString(key, "")
        return if (v == "null" || v == "undefined") "" else v
    }

    companion object {
        private const val TAG = "ApiClient"
    }
}
