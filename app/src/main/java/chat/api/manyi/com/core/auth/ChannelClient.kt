package chat.api.manyi.com.core.auth

import android.util.Log
import chat.api.manyi.com.core.model.ChatMessage
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * 第三方渠道 · 推理客户端
 *
 * 只做一件事：拿凭据调模型并流式吐字。
 * 登录在 [ChannelLogin]，凭据解析在 [ChannelCredentials]，
 * 分别独立成文件 —— 三者变更频率和原因都不同。
 *
 * 不引入 OkHttp：与 ApiClient 保持一致，少一个依赖、少一份体积。
 *
 * ## 协议差异收在这一层
 *
 * OpenAI 兼容（LobsterAI / Loomy / Cline / MiniMax / CodeBuddy）走
 * `{base}/chat/completions`；Raccoon 是 Anthropic 风格 `/messages`。
 * 上层只拿 ProviderPreset，不需要知道这些差别。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */

/** 渠道调用失败。code 是 HTTP 状态码，0 表示网络层失败 */
class ChannelException(
    message: String,
    val code: Int = 0,
    /** 是否属于「凭据彻底失效」，是则不再用这个账号重试 */
    val expired: Boolean = false,
    cause: Throwable? = null,
) : Exception(message, cause)

/** 登录结果。secret 会交给 ChannelVault 加密保存 */
data class LoginResult(
    val secret: String,
    val nickname: String = "",
    val expiresAt: Long = 0L,
    val refreshable: Boolean = false,
)

object ChannelClient {

    private const val TAG = "ChannelClient"
    private const val CONNECT_TIMEOUT = 30_000
    private const val READ_TIMEOUT = 300_000

    /** 渠道专用 UA，部分上游会校验 */
    private fun userAgent(spec: ChannelSpec): String = when (spec.id) {
        "lobsterai" -> "LobsterAI/1.0"
        "loomy" -> "Loomy/1.0"
        "cline" -> "Cline/1.0"
        "minimax", "minimaxintl" -> "MiniMax/1.0"
        // 上游只认桌面客户端；写 (Android) 有可能被判非官方客户端
        "raccoon" -> "Raccoon Work/1.0.35 (Windows)"
        "codebuddy" -> "CodeBuddy/1.0"
        else -> "Cyrene/1.0"
    }

    // ================= 推理 =================

    /** 流式回调，语义与 ApiClient.StreamCallback 对齐 */
    interface StreamCallback {
        fun onContentDelta(delta: String)
        fun onReasoningDelta(delta: String) {}
        fun onUsage(prompt: Int, completion: Int, cached: Int) {}
        fun onDone()
        fun onError(message: String, cause: Throwable? = null)
    }

    /**
     * 发起一次流式对话（同步，调用方自行放到后台线程）。
     *
     * @param spec     渠道定义（决定协议与端点形态）
     * @param baseUrl  实际端点基址
     * @param secret   凭据原文
     * @param model    模型 id
     * @param messages 历史消息
     */
    fun streamChat(
        spec: ChannelSpec,
        baseUrl: String,
        secret: String,
        model: String,
        messages: List<ChatMessage>,
        systemPrompt: String,
        temperature: Double = 1.0,
        maxTokens: Int = 0,
        /**
         * 思考强度（wire 取值）。
         *
         * 传空串表示「用户没指定」，此时不发思考相关字段，
         * 由上游走自己的默认值 —— 这比猜一个默认值更安全。
         */
        effort: String = "",
        /**
         * 完整凭据 JSON。
         *
         * 通用协议只需要 access_token，但 TRAE 这类自有协议要读
         * `machine_id` / `uid` / `device_id` 来发设备指纹头，
         * 只传 token 会让 `X-Machine-Id` / `X-Device-Id` 缺失。
         */
        credentialJson: String = "",
        /** 设备指纹轮换代次（TRAE 用，0 = 不轮换） */
        deviceGeneration: Int = 0,
        cb: StreamCallback,
    ) {
        try {
            when (spec.wire) {
                WireFormat.OPENAI_CHAT -> streamOpenAi(
                    spec, baseUrl, secret, model, messages, systemPrompt,
                    temperature, maxTokens, effort, cb
                )
                WireFormat.ANTHROPIC -> streamAnthropic(
                    spec, baseUrl, secret, model, messages, systemPrompt, maxTokens, effort, cb
                )
                WireFormat.PROPRIETARY -> streamProprietary(
                    spec, baseUrl, secret, model, messages, systemPrompt,
                    temperature, maxTokens, effort, cb,
                    // Qoder 的 WASM 需要 Context；用全局的单例取，
                    // 避免为它把 Context 一路穿过所有调用点
                    chat.api.manyi.com.App.instance,
                    credentialJson, deviceGeneration,
                )
            }
        } catch (e: ChannelException) {
            // 【14.7.1】必须向上抛给 ChannelChat：只有它拿着账号池与
            // refresh / 冷静期逻辑（401 标失效、429 冷静期并换号、普通错误记失败）。
            // 以前这里把异常吞成 cb.onError，ChannelChat 的 catch 分支永远收不到，
            // 于是「换账号重试 / 限流冷却 / 失效标记」全部形同虚设。
            throw e
        } catch (e: Throwable) {
            // 非 ChannelException 的意外异常统一归为网络/运行时失败（code=0），
            // 交给 ChannelChat 决定是否换号重试。
            throw ChannelException(
                "请求失败：${e.message ?: e.javaClass.simpleName}",
                code = 0,
                cause = e,
            )
        }
    }

    /** OpenAI 兼容：POST {base}/chat/completions */
    private fun streamOpenAi(
        spec: ChannelSpec,
        baseUrl: String,
        secret: String,
        model: String,
        messages: List<ChatMessage>,
        systemPrompt: String,
        temperature: Double,
        maxTokens: Int,
        effort: String,
        cb: StreamCallback,
    ) {
        val url = URL(trimSlash(baseUrl) + "/chat/completions")
        val conn = openPost(url, spec, secret, anthropic = false)

        val body = JSONObject().apply {
            put("model", model)
            put("stream", true)
            if (temperature > 0) put("temperature", temperature)
            if (maxTokens > 0) put("max_tokens", maxTokens)
            put("messages", openAiMessages(messages, systemPrompt, spec))
            // 部分渠道要求显式声明流式用量，否则 usage 为空
            put("stream_options", JSONObject().put("include_usage", true))
            applyEffortOpenAi(this, spec, effort)
        }

        writeBody(conn, body.toString())
        val code = conn.responseCode
        if (code !in 200..299) throw httpError(conn, code)

        readSse(conn) { data ->
            val obj = runCatching { JSONObject(data) }.getOrNull() ?: return@readSse
            obj.optJSONObject("usage")?.let { u ->
                cb.onUsage(
                    u.optInt("prompt_tokens", 0),
                    u.optInt("completion_tokens", 0),
                    u.optJSONObject("prompt_tokens_details")?.optInt("cached_tokens", 0) ?: 0,
                )
            }
            val choices = obj.optJSONArray("choices") ?: return@readSse
            if (choices.length() == 0) return@readSse
            val delta = choices.getJSONObject(0).optJSONObject("delta") ?: return@readSse
            str(delta, "reasoning_content").let { if (it.isNotEmpty()) cb.onReasoningDelta(it) }
            str(delta, "reasoning").let { if (it.isNotEmpty()) cb.onReasoningDelta(it) }
            str(delta, "content").let { if (it.isNotEmpty()) cb.onContentDelta(it) }
        }
        cb.onDone()
    }

    /**
     * 把思考强度写进 OpenAI 形状的请求体。
     *
     * 只有 [EffortWire.REASONING_EFFORT] 的渠道才发 —— 其余渠道这里什么都不做，
     * 由各自的适配层（Anthropic / Qoder）处理。**不能统一发 `reasoning_effort`**：
     * Raccoon 收到该字段会忽略，MiniMax 是 Anthropic 协议根本不认。
     */
    private fun applyEffortOpenAi(
        body: JSONObject,
        spec: ChannelSpec,
        effort: String,
    ) {
        // ⚠️ 这里**不能**在 effort 为空时直接 return。
        //
        // 「关闭思考」在 UI 上表现为 effort 为空或 none，而很多上游的默认值是
        // 「开」—— 不显式发关闭信号，模型就照样思考。这就是第三方渠道
        // 「关了还在想」的根因。所以空值也要走一遍，由各 wire 决定发什么。
        val off = effort.isBlank() || effort in setOf("off", "none", "false", "disabled")
        when (spec.effortWire) {
            EffortWire.NONE -> {
                // 该渠道没有思考档位概念，关闭时也不发（发了反而 400）
                if (!off) body.put("reasoning_effort", effort)
            }
            EffortWire.REASONING_EFFORT -> {
                // "none" 是 OpenAI 兼容阵营里最通用的关闭写法。
                // 少数厂商不认，会在 onError 里回 400，届时按渠道特判。
                body.put("reasoning_effort", if (off) "none" else effort)
            }
            EffortWire.THINKING_TYPE -> {
                // Raccoon 旧口径：只有开/关
                body.put("thinking", JSONObject().put("type", if (off) "disabled" else "enabled"))
            }
            EffortWire.THINKING_LEVEL -> {
                // Raccoon 新口径：档位映射成 level_1..level_5，与上游
                // `raccoon_thinking.display_levels` 的 value 对齐。
                val idx = spec.efforts.indexOf(effort)
                val level = if (!off && idx >= 0) "level_${idx + 1}" else ""
                body.put("thinking", JSONObject().apply {
                    put("type", if (off) "disabled" else "enabled")
                    if (level.isNotEmpty()) put("level", level)
                })
            }
            else -> Unit
        }
    }

    /**
     * Anthropic 风格：POST {base}/v1/messages（Raccoon 用）。
     *
     * 与 OpenAI 的三处差别：
     *   · system 是顶层字段，不在 messages 里
     *   · 认证头按渠道不同（Raccoon 用 Bearer，Claude 风格用 x-api-key）
     *   · 流事件是 content_block_delta，正文在 delta.text
     */
    private fun streamAnthropic(
        spec: ChannelSpec,
        baseUrl: String,
        secret: String,
        model: String,
        messages: List<ChatMessage>,
        systemPrompt: String,
        maxTokens: Int,
        effort: String,
        cb: StreamCallback,
    ) {
        val base = trimSlash(baseUrl)
        // baseUrl 为空时会拼出 "/v1/messages" 这种无 host 的地址，
        // 报错还只是 "Malformed URL" —— 说清楚是端点没拿到
        if (base.isBlank()) {
            throw ChannelException(
                "${spec.displayName} 的推理端点尚未获取，请到设置里重新登录该渠道"
            )
        }
        val path = anthropicPath(spec, base)
        val conn = openPost(URL(path), spec, secret, anthropic = true)

        val body = JSONObject().apply {
            put("model", model)
            put("stream", true)
            // 【11.0】未指定 max_tokens 时的兜底从 4096 提到 32768。
            //
            // Anthropic 的思考预算必须 < max_tokens，而且预算和正文共享这一个上限。
            // 4096 时 32768 档位被压到 3072，「档位调高了思考还是很短」；
            // 12288 时也只够 11264 的预算，正文剩不到 1024 ——
            // 模型想久一点就一个字都答不出来（实测就是这样：有思考、正文空白）。
            //
            // 现在给到 32768：MiniMax 的四档（1K/4K/16K/32K）都能完整放下，
            // 正文仍有至少一半空间。上限放宽只是「允许用到」，不会真的多花钱 ——
            // 模型写完就停，token 按实际用量计。
            put("max_tokens", if (maxTokens > 0) maxTokens else 32768)
            if (systemPrompt.isNotBlank()) put("system", systemPrompt)
            // 【14.5】Anthropic 要求 user / assistant 严格交替，
            // 相邻同角色消息合并（工具结果以 user 角色紧跟用户提问插入）
            put("messages", buildAnthropicMessages(messages))
            // Anthropic 的思考是「预算 token」而不是档位名。
            // 预算必须 < max_tokens，否则上游直接 400，所以要夹一下。
            if (spec.effortWire == EffortWire.ANTHROPIC_BUDGET) {
                val off = effort.isBlank() || effort in setOf("off", "none", "false", "disabled")
                if (off) {
                    // 显式关闭：不发这个字段的话，MiniMax 默认是开着的
                    put("thinking", JSONObject().put("type", "disabled"))
                } else {
                    // 【11.0 修复「MiniMax 思考打不开」】
                    //
                    // 原来写的是 `effort.toIntOrNull() ?: 0`，然后 `if (budget > 0)`。
                    // 问题在于 effort 是【全局】设置，用户从别的模型切过来时
                    // 手里可能还攥着 "high" / "medium" 这类档位名 ——
                    // toIntOrNull() 得到 null，budget 变 0，整个 thinking 字段
                    // 就被静默跳过了。上游按默认（关闭）处理，
                    // 用户看到的现象就是「打开了思考，但它不思考」。
                    //
                    // 现在：解析不出来就用最大档兜底。宁可多花点预算，
                    // 也不能让「开启」变成静默失效。
                    val budget = effort.toIntOrNull()
                        ?: spec.efforts.mapNotNull { it.toIntOrNull() }.maxOrNull()
                        ?: 4096
                    val cap = (maxTokens.takeIf { it > 0 } ?: 12288)
                    // 【11.0 修复「只有思考、正文空白」】
                    //
                    // 思考预算是从 max_tokens 里扣的：budget + 正文 <= max_tokens。
                    // 原来只保证 budget < cap（留了 1024 的余量），
                    // 于是 32768 档被夹到 11264，正文只剩 1024 token ——
                    // 模型想得稍微久一点就把额度烧光，正文一个字都吐不出来。
                    // 用户看到的就是「思考过程有，气泡却是空的」。
                    //
                    // 现在预算最多占一半，正文永远有一半空间。
                    // 想得更久但答不出来，对用户毫无价值。
                    val half = (cap / 2).coerceAtLeast(1024)
                    put("thinking", JSONObject().apply {
                        put("type", "enabled")
                        put("budget_tokens", budget.coerceAtMost(half))
                    })
                }
            }
            // 【14.7 对齐 OFM 3.2.6】MiniMax Code 新协议：
            //   · 关闭：{"thinking":{"type":"disabled"}}（仅 switchable 的模型可关）
            //   · 开启 + 档位：{"thinking":{"type":"adaptive"},"output_config":{"effort":"..."}}
            //   · 开启不选档（wire 值 default / on）：{"thinking":{"type":"adaptive"}}
            // 旧的 enabled + budget_tokens 已被上游换掉。
            if (spec.effortWire == EffortWire.MINIMAX_ADAPTIVE) {
                val off = effort.isBlank() || effort in setOf("off", "none", "false", "disabled")
                // 该模型是否可关闭思考：只有远端声明 switchable 的（MiniMax-M3）能关；
                // M4 / DeepSeek-Flash / M3.1-Flash 是 forced_on，传 disabled 会被拒或忽略。
                val switchable = spec.modelEffortLists[model]?.contains("none") == true
                if (off) {
                    if (switchable) {
                        put("thinking", JSONObject().put("type", "disabled"))
                    } else {
                        put("thinking", JSONObject().put("type", "adaptive"))
                    }
                } else {
                    put("thinking", JSONObject().put("type", "adaptive"))
                    if (effort != "default" && effort != "on" && effort != "off") {
                        put("output_config", JSONObject().put("effort", effort))
                    }
                }
            }
        }

        writeBody(conn, body.toString())
        val code = conn.responseCode
        if (code !in 200..299) throw httpError(conn, code)

        readSse(conn) { data ->
            val obj = runCatching { JSONObject(data) }.getOrNull() ?: return@readSse
            when (obj.optString("type")) {
                // 【11.0 补】content_block_start 里可能直接带首段文本。
                //
                // 标准 Anthropic 的 start 事件 content_block.text 是空串，
                // 但 MiniMax 等兼容实现偶尔会把头几个字符塞在这里。
                // 只监听 delta 会丢掉这一段，短回答尤其容易整段消失。
                "content_block_start" -> {
                    val block = obj.optJSONObject("content_block") ?: return@readSse
                    when (block.optString("type")) {
                        "text" ->
                            str(block, "text").let { if (it.isNotEmpty()) cb.onContentDelta(it) }
                        "thinking" ->
                            str(block, "thinking").let { if (it.isNotEmpty()) cb.onReasoningDelta(it) }
                    }
                }
                "content_block_delta" -> {
                    val d = obj.optJSONObject("delta") ?: return@readSse
                    when (d.optString("type")) {
                        "text_delta" ->
                            str(d, "text").let { if (it.isNotEmpty()) cb.onContentDelta(it) }
                        "thinking_delta" ->
                            str(d, "thinking").let { if (it.isNotEmpty()) cb.onReasoningDelta(it) }
                    }
                }
                "message_delta" -> obj.optJSONObject("usage")?.let { u ->
                    cb.onUsage(u.optInt("input_tokens", 0), u.optInt("output_tokens", 0), 0)
                }
            }
        }
        cb.onDone()
    }

    /**
     * 自有协议渠道的分派。
     *
     * 这类渠道不能按 OpenAI / Anthropic 的笼统格式发，每家一套：
     *   · Gemini → antigravity 通道（[GeminiWire]）
     *   · Qoder  → WASM 加密（[QoderWire]）
     *   · TRAE   → 签名 + 通道探测（[TraeWire]）
     *
     * 这里只做分派，细节各自成文件 —— 三种协议的变更频率完全不同，
     * 混在一个文件里改一处要看三遍别处。
     */
    private fun streamProprietary(
        spec: ChannelSpec,
        baseUrl: String,
        secret: String,
        model: String,
        messages: List<ChatMessage>,
        systemPrompt: String,
        temperature: Double,
        maxTokens: Int,
        effort: String,
        cb: StreamCallback,
        appContext: android.content.Context? = null,
        credentialJson: String = "",
        deviceGeneration: Int = 0,
    ) {
        when (spec.id) {
            "gemini" -> {
                val cred = ChannelCredentials.parse("gemini", secret)
                val token = cred?.accessToken.orEmpty()
                if (token.isBlank()) {
                    throw ChannelException("Gemini 凭据里没有 access_token，请重新登录", expired = true)
                }
                // 项目号优先用凭据里缓存的（登录时探测过一次），没有再现场问
                val cached = runCatching {
                    JSONObject(cred?.raw.orEmpty()).optString("cloudaicompanionProject")
                }.getOrDefault("")
                val project = cached.ifBlank { GeminiWire.resolveProject(token) }
                GeminiWire.stream(
                    accessToken = token,
                    project = project,
                    modelId = model,
                    messages = messages,
                    systemPrompt = systemPrompt,
                    temperature = temperature,
                    maxTokens = maxTokens,
                    // Gemini 靠 model id 后缀表达档位（-high / -low / -tiered），
                    // 不是请求体字段，所以这里仍从 id 读
                    effort = effortOf(spec, model),
                    cb = cb,
                )
            }
            "qoder", "qodercn" -> QoderWire.stream(
                appContext, spec, secret, model, messages, systemPrompt, maxTokens, effort, cb
            )
            "trae" -> TraeWire.stream(
                spec, credentialJson.ifBlank { secret }, model, messages, systemPrompt,
                maxTokens, deviceGeneration, effort, cb
            )
            else ->
                throw ChannelException("${spec.displayName} 的协议适配尚未完成")
        }
    }

    /** 从模型 id 里读推理档位（`xxx-high` → high），读不到给默认 */
    private fun effortOf(spec: ChannelSpec, model: String): String {
        val suffix = model.substringAfterLast('-', "")
        return if (suffix in setOf("low", "medium", "high", "tiered")) suffix else "medium"
    }

    // ================= 登录转接 =================

    /**
     * 创建登录会话。具体实现按渠道分派到 [ChannelLogin]。
     */
    fun startLogin(spec: ChannelSpec, appVersion: String): LoginSession =
        ChannelLogin.session(spec, appVersion)

    // ================= 模型目录 =================

    /**
     * Anthropic 协议的实际路径。
     *
     * 三种情况，不能一概按 `{base}/v1/messages` 拼：
     *
     *   · ZCode：`https://zcode.z.ai/api/v1/zcode-plan/anthropic/v1/messages`
     *     base 已经到 `/zcode-plan`，后面还要 `anthropic`;
     *   · MiniMax：base 到 `/mavis/api/v1/llm`，后面就是 `/v1/messages`;
     *   · 其余（Raccoon）：base 是站点根，补 `/v1/messages`。
     */
    private fun anthropicPath(spec: ChannelSpec, base: String): String = when {
        spec.id == "zcode" -> "$base/anthropic/v1/messages"
        base.endsWith("/v1") -> "$base/messages"
        else -> "$base/v1/messages"
    }

    /** 查询该渠道的远端模型目录。
     *
     * @param storedCredential Vault 里的**整段凭据 JSON**（不是裸 token）。
     *        这里自己解析出 access_token —— 与 streamChat 保持一致，
     *        避免调用方各自记得「要先 parse 一下」这种容易漏的约定。
     *
     * 失败时返回空表 —— 调用方应回落到 [ChannelSpec.models] 的兜底列表，
     * 而不是把它当成「这个渠道没有模型」。
     */
    fun fetchModels(baseUrl: String, storedCredential: String, spec: ChannelSpec): List<String> {
        // 允许传裸 token（测试或旧数据），有 JSON 就先解析
        val secret = if (storedCredential.trimStart().startsWith("{")) {
            ChannelCredentials.parse(spec.id, storedCredential)?.accessToken.orEmpty()
        } else {
            storedCredential
        }
        if (secret.isBlank()) return emptyList()

        // 【13.4】baseUrl 为空时从凭据的 domain 兜底（CodeBuddy 那类）。
        // 空串拼出来是 "/models" —— 一个非法 URL，异常被 runCatching 吞掉，
        // 表现为「目录永远拉不到、静默回落兜底表」。
        val effectiveBase = baseUrl.ifBlank {
            runCatching { org.json.JSONObject(storedCredential) }.getOrNull()
                ?.optString("domain", "")
                ?.trim()
                ?.let { d ->
                    when {
                        d.isBlank() -> ""
                        d.startsWith("http://") || d.startsWith("https://") -> d
                        else -> "https://$d"
                    }
                }
                .orEmpty()
        }.ifBlank { spec.baseUrl }

        return runCatching {
            // 【14.7 对齐 OFM 3.2.6】MiniMax Code（国内版 / 国际版）的目录不在 base 下面：
            //   GET {apiHost}/mavis/api/v1/models?region={cn|en}&buildEnv=prod
            // 返回 {providers:[{providerId:"minimax", config:{models:{...}, model_order:[...]}}]}
            if (spec.id == "minimax" || spec.id == "minimaxintl") {
                val intl = spec.id == "minimaxintl"
                val apiHost = if (intl) "https://agent.minimax.io" else "https://agent.minimax.cn"
                val region = if (intl) "en" else "cn"
                val url = URL("$apiHost/mavis/api/v1/models?region=$region&buildEnv=prod")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15_000
                    readTimeout = 15_000
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", userAgent(spec))
                    setRequestProperty("Authorization", "Bearer $secret")
                }
                if (conn.responseCode !in 200..299) return emptyList()
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                return parseMinimaxModelList(text)
            }
            // 【13.4】目录接口不一定挂在 base 下面，按 spec 声明走。
            // LobsterAI 的推理在 /api/proxy/v1，目录却在 /api/models/available。
            val url = if (spec.modelsPath.isNotBlank()) {
                URL(spec.modelsPath)
            } else {
                if (effectiveBase.isBlank()) return emptyList()
                URL(trimSlash(effectiveBase) + "/models")
            }
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 15_000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", userAgent(spec))
                // ⚠️ 目录鉴权**不能**复用推理那套头。
                //
                // Loomy 实测：`/models` 只认裸 `token:`，`/chat/completions` 只认
                // `Authorization: Bearer`。用错两边都回 HTTP 200 + code 100002，
                // 目录拉取只会静默回落到兜底表 —— 用户永远看不到上游新模型，
                // 而且没有任何错误可查。所以按 spec 显式声明走哪套。
                when (spec.modelListAuth) {
                    ModelListAuth.BEARER ->
                        authHeaders(spec, secret, anthropic = spec.wire == WireFormat.ANTHROPIC)
                            .forEach { (k, v) -> setRequestProperty(k, v) }
                    ModelListAuth.RAW_TOKEN ->
                        setRequestProperty("token", secret)
                }
            }
            if (conn.responseCode !in 200..299) return emptyList()
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            parseModelList(spec, text)
        }.getOrDefault(emptyList())
    }

    /**
     * 【14.7】解析 MiniMax Code 的远端目录。
     *
     * 返回结构（2026-12-23 实测）：
     * ```json
     * {"providers":[{"providerId":"minimax","config":{
     *   "model_order":["MiniMax-M4","DeepSeek-Flash","MiniMax-M3.1-Flash","MiniMax-M3"],
     *   "models":{"MiniMax-M4":{...},"DeepSeek-Flash":{...}}}}]}
     * ```
     * 按 `model_order` 排序（界面顺序与官方一致）；没有 `model_order` 时用 `models` 的键序。
     */
    private fun parseMinimaxModelList(text: String): List<String> {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
        val providers = root.optJSONArray("providers") ?: return emptyList()
        var cfg: JSONObject? = null
        for (i in 0 until providers.length()) {
            val p = providers.optJSONObject(i) ?: continue
            if (p.optString("providerId") == "minimax") {
                cfg = p.optJSONObject("config")
                break
            }
        }
        val config = cfg ?: return emptyList()
        val models = config.optJSONObject("models") ?: return emptyList()
        val out = ArrayList<String>()
        val order = config.optJSONArray("model_order")
        if (order != null) {
            for (i in 0 until order.length()) {
                val id = order.optString(i, "").trim()
                if (id.isNotEmpty() && models.has(id) && id !in out) out.add(id)
            }
        }
        if (out.isEmpty()) {
            val keys = models.keys()
            while (keys.hasNext()) {
                val id = keys.next().trim()
                if (id.isNotEmpty() && id !in out) out.add(id)
            }
        }
        return out
    }

    /**
     * 解析模型列表。
     *
     * 各渠道的外层结构不一样，只认 `data[]` 会让一半渠道永远拿到空表，
     * 然后静默回落到兜底列表 —— 表现为「登录了但模型不全」：
     *
     *   · 大多数 OpenAI 兼容渠道 → `{"data":[{"id":"..."}]}`
     *   · Gemini → `{"models":[{"name":"models/gemini-..."}]}`
     *   · 部分渠道直接返回顶层数组
     *   · 还有把列表放在 `{"result":{...}}` / `{"data":{"list":[...]}}` 里的
     */
    private fun parseModelList(spec: ChannelSpec, text: String): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()

        // 顶层就是数组
        if (trimmed.startsWith("[")) {
            val arr = runCatching { org.json.JSONArray(trimmed) }.getOrNull()
                ?: return emptyList()
            return collectIds(arr)
        }

        val root = runCatching { JSONObject(trimmed) }.getOrNull() ?: return emptyList()

        // 依次尝试已知的各个位置
        val candidates = listOfNotNull(
            root.optJSONArray("data"),
            root.optJSONArray("models"),
            root.optJSONObject("data")?.optJSONArray("list"),
            root.optJSONObject("result")?.optJSONArray("models"),
            root.optJSONObject("data")?.optJSONArray("models"),
        )
        for (arr in candidates) {
            val ids = collectIds(arr)
            if (ids.isNotEmpty()) return ids
        }
        return emptyList()
    }

    /** 从数组里取模型 id，兼容 `id` / `name`（Gemini 是 `models/xxx`） */
    private fun collectIds(arr: org.json.JSONArray): List<String> {
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").ifBlank { o.optString("name") }
                .removePrefix("models/")
                .trim()
            if (id.isNotBlank() && !isNonChatModel(o)) out.add(id)
        }
        return out.distinct()
    }

    /**
     * 该条目是不是「不能用来对话」的模型。
     *
     * Loomy 的 `/models` 把生图（`type=image`）和视频（`seedance`）混在同一个
     * `data[]` 里。如果原样收进来，模型选择器里会出现一堆选了就报错的条目 ——
     * 用户点一下、发一句、失败，然后以为整个渠道坏了。
     *
     * 判据优先用上游的 `type` 字段（最准确），其次看输出模态，
     * 最后用 id 里的关键词兜底（部分渠道不返回 type）。
     */
    private fun isNonChatModel(o: JSONObject): Boolean {
        // 1. 上游显式标注的类别
        val type = o.optString("type").lowercase()
        if (type.isNotEmpty() && type != "chat" && type != "text") return true

        // 2. 输出模态里没有 text 的（纯生图 / 纯视频）
        val caps = o.optJSONObject("capabilities")
        val outs = caps?.optJSONArray("output_modalities")
        if (outs != null && outs.length() > 0) {
            var hasText = false
            for (i in 0 until outs.length()) {
                if (outs.optString(i).equals("text", true)) { hasText = true; break }
            }
            if (!hasText) return true
        }

        // 3. 关键词兜底
        val low = o.optString("id").ifBlank { o.optString("name") }.lowercase()
        return low.contains("seedream") || low.contains("seedance") ||
                low.contains("dall-e") || low.contains("flux-") ||
                low.contains("image-gen") || low.contains("text-to-image")
    }

    // ================= 内部工具 =================

    private fun trimSlash(s: String): String = s.trimEnd('/')

    /** 按渠道生成鉴权头 */
    private fun authHeaders(
        spec: ChannelSpec,
        secret: String,
        anthropic: Boolean,
    ): List<Pair<String, String>> {
        if (secret.isBlank()) return emptyList()
        return when {
            // MiniMax / ZCode 用 Anthropic 协议，但认证是 Bearer
            anthropic && (spec.id == "minimax" || spec.id == "minimaxintl" || spec.id == "zcode") ->
                listOf("Authorization" to "Bearer $secret")
            anthropic ->
                listOf("x-api-key" to secret, "anthropic-version" to "2023-06-01")
            // 商汤走 OpenAI 协议，Bearer 是唯一认的头。
            // 另外带上客户端标识（与登录时一致，缺了可能被判非官方客户端）
            spec.id == "raccoon" -> listOf(
                "Authorization" to "Bearer $secret",
                "X-Client-Platform" to "desktop-windows",
                "X-Client-Version" to "v1.0.35",
                "X-Raccoon-Language" to "zh",
            )
            else -> listOf("Authorization" to "Bearer $secret")
        }
    }

    /**
     * 某些渠道的推理路径不走标准 `{base}/v1/messages`。
     *
     * MiniMax 是 `/mavis/api/v1/llm/v1/messages`，
     * 所以 baseUrl 已经包含了 `/mavis/api/v1/llm`，
     * 这里只需要补 `/v1/messages`（已由 streamAnthropic 处理）。
     */

    private fun openPost(
        url: URL,
        spec: ChannelSpec,
        secret: String,
        anthropic: Boolean,
    ): HttpURLConnection = runCatching {
        (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT
            readTimeout = READ_TIMEOUT
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "text/event-stream")
            setRequestProperty("User-Agent", userAgent(spec))
            authHeaders(spec, secret, anthropic).forEach { (k, v) -> setRequestProperty(k, v) }
        }
    }.getOrElse { e ->
        throw ChannelException("无法建立连接：${e.message}", cause = e)
    }

    private fun writeBody(conn: HttpURLConnection, body: String) {
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
    }

    /** 解析 SSE，每收到一条 data 回调一次 */
    private inline fun readSse(
        conn: HttpURLConnection,
        crossinline onData: (String) -> Unit,
    ) {
        BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                val raw = line.trim()
                if (raw.isEmpty() || !raw.startsWith("data:")) continue
                val payload = raw.removePrefix("data:").trim()
                if (payload == "[DONE]") break
                if (payload.isEmpty()) continue
                runCatching { onData(payload) }
                    .onFailure { Log.w(TAG, "解析流数据失败: ${it.message}") }
            }
        }
    }

    /** 把 HTTP 错误码翻译成带语义的异常 */
    private fun httpError(conn: HttpURLConnection, code: Int): ChannelException {
        val raw = runCatching {
            (conn.errorStream ?: conn.inputStream)?.bufferedReader()?.use { it.readText() }
        }.getOrNull().orEmpty()

        // 【重要】上游出错时常回一整页 HTML（Next.js 的 404 页、网关错误页）。
        // 以前直接把原文前 240 字塞进异常，结果聊天气泡里铺满
        // `<!DOCTYPE html>...<link rel="preload"...` 这种，既读不懂也难看。
        //
        // 现在：识别出 HTML 就只给一句"服务端返回了网页而不是接口数据"，
        // 并尽量从 <title> 里捞一点线索。
        val isHtml = raw.trimStart().startsWith("<")
        val detail = if (isHtml) "" else raw

        val msg = if (isHtml) {
            val title = Regex("<title[^>]*>(.*?)</title>", RegexOption.DOT_MATCHES_ALL)
                .find(raw)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (title.isNotBlank()) "服务端返回网页（$title）" else "服务端返回网页而非接口数据"
        } else {
            runCatching {
                val o = JSONObject(detail)
                o.optJSONObject("error")?.optString("message")
                    ?: o.optString("message").ifBlank { o.optString("msg") }
            }.getOrNull().orEmpty().ifBlank { detail.take(300) }
        }

        val brief = if (isHtml) "" else detail.take(240).replace("\n", " ").trim()
        fun withDetail(base: String) =
            if (brief.isBlank() || brief == msg) base else "$base｜$brief"

        // 带上主机名，便于一眼分清是哪家渠道出的错。
        // 同时挂上渠道 id：MiniMax / Qoder / Gemini 的端点各不相同，
        // 同一个 402 可能来自对话，也可能来自组合里的搜索端。
        val where = runCatching {
            val u = conn.url
            (u.host ?: "").ifBlank { "" }
        }.getOrDefault("")
        val whereNote = where.takeIf { it.isNotBlank() }?.let { "（$it）" } ?: ""

        return when (code) {
            401, 403 -> ChannelException(
                withDetail("凭据被上游拒绝（HTTP $code）$whereNote"),
                code,
                expired = true,
            )
            404 -> ChannelException(
                // 404 基本都是「路径不对」，说清楚比堆原文有用
                "接口路径不存在（HTTP 404）$whereNote：该渠道的推理端点可能已变更",
                code,
            )
            429 -> ChannelException(withDetail("请求过于频繁（HTTP 429）$whereNote"), code)
            in 500..599 -> ChannelException("服务端异常（HTTP $code）$whereNote：$msg", code)
            else -> ChannelException("请求失败（HTTP $code）$whereNote：$msg", code)
        }
    }

    /**
     * 安全取字符串。
     *
     * org.json 的 optString 遇到字面 null 会返回 "null" 字符串，
     * 直接用会拼出 nullnullnull… 这种流式输出。
     */
    private fun str(o: JSONObject, key: String): String {
        if (!o.has(key) || o.isNull(key)) return ""
        val v = o.optString(key, "")
        return if (v == "null") "" else v
    }

    /**
     * 组装 OpenAI 的 messages：system 放最前。
     *
     * ## 图片怎么发
     *
     * 纯文本消息的 `content` 是**字符串**；带图时必须换成**数组**：
     *
     * ```json
     * {"role":"user","content":[
     *    {"type":"text","text":"这是什么"},
     *    {"type":"image_url","image_url":{"url":"data:image/png;base64,..."}}
     * ]}
     * ```
     *
     * 这里用 data URL（`data:<mime>;base64,<数据>`）而不是先上传换 URL：
     *   · 第三方渠道多数**没有**通用文件上传接口，各家路径五花八门；
     *   · data URL 是 OpenAI 兼容协议的标配，一遍就够，不用为每个渠道
     *     单独写一套上传逻辑；
     *   · 代价是请求体变大，所以聊天页默认不压缩、出错才压缩重试 ——
     *     这是用户的明确选择。
     *
     * 没有图的渠道会走 [supportsVision] 判断，不支持时**只发文字**并
     * 保留一个提示占位，避免把整张图悄悄吃掉、用户还以为发了。
     */
    private fun openAiMessages(
        messages: List<ChatMessage>,
        systemPrompt: String,
        spec: ChannelSpec,
    ): org.json.JSONArray = org.json.JSONArray().apply {
        if (systemPrompt.isNotBlank()) {
            put(JSONObject().put("role", "system").put("content", systemPrompt))
        }
        messages.forEach { msg ->
            if (msg.role == "system") return@forEach
            val role = if (msg.isUser) "user" else "assistant"
            val images = msg.attachments.filter { it.isImage && it.base64.isNotBlank() }

            if (images.isEmpty() || !supportsVision(spec)) {
                // 不支持视觉的渠道：把图片转成一句文字说明，
                // 比静默丢弃诚实 —— 用户至少能从回复里看出模型没看到图。
                val text = if (images.isNotEmpty()) {
                    buildString {
                        append(msg.content)
                        if (isNotEmpty()) append("\n\n")
                        append("（本轮附带了 ${images.size} 张图片，但当前模型不支持图片输入）")
                    }
                } else {
                    msg.content
                }
                put(JSONObject().put("role", role).put("content", text))
                return@forEach
            }

            // 多模态：text + image_url 数组
            val parts = org.json.JSONArray()
            if (msg.content.isNotBlank()) {
                parts.put(
                    JSONObject().put("type", "text").put("text", msg.content)
                )
            }
            images.forEach { img ->
                val mime = img.mime.ifBlank { "image/png" }
                parts.put(
                    JSONObject().put("type", "image_url").put(
                        "image_url",
                        JSONObject().put("url", "data:$mime;base64,${img.base64}")
                    )
                )
            }
            put(JSONObject().put("role", role).put("content", parts))
        }
    }

    /**
     * 该渠道是否支持图片输入。
     *
     * 没有统一的探测接口，所以按「协议 + 已知能力」判断：
     *   · OpenAI 兼容且上游是多模态的渠道（Gemini 代理、MiniMax、Qoder…）
     *   · 其余一律先当不支持，只发文字
     *
     * 这样即使某个渠道其实能吃图，最坏也只是「图没发出去」，
     * 不会因为塞了不认识的结构把整个请求变成 400。
     */
    private fun supportsVision(spec: ChannelSpec): Boolean = when (spec.id) {
        // Gemini 的 OpenAI 兼容层原生支持 image_url
        "gemini" -> true
        // MiniMax 走 Anthropic 协议，有独立的 image source 结构，见 streamAnthropic
        "minimax", "minimaxintl" -> true
        // Qoder 的加密通道支持附件，但需要额外的 sash 字段，暂不开放
        "qoder", "qodercn" -> false
        // 其余 OpenAI 兼容渠道：上游是否吃图不确定，保守只发文字
        else -> spec.wire == WireFormat.OPENAI_CHAT &&
                spec.id in setOf("lobsterai", "loomy", "raccoon", "zcode", "codebuddy", "trae", "cline")
    }

    /**
     * 【14.5】把历史消息转成 Anthropic 协议的 messages。
     *
     * Anthropic 要求 user / assistant **严格交替**。
     * 工具结果是以 `role = "user"` 的消息紧跟在用户提问之后插入的，
     * 直接发就是「连续两条 user」→ 上游 400（messages: roles must alternate…）→
     * 工具调用的第二轮直接失败，表现就是「一调工具就停止」。
     * 所以这里把相邻的同角色消息合并成一条（文本块 + 图片块拼进同一个 content）。
     */
    private fun buildAnthropicMessages(messages: List<ChatMessage>): org.json.JSONArray {
        val arr = org.json.JSONArray()
        messages.forEach { msg ->
            if (msg.role == "system") return@forEach
            val role = if (msg.isUser) "user" else "assistant"
            val images = msg.attachments.filter { it.isImage && it.base64.isNotBlank() }
            if (msg.content.isBlank() && images.isEmpty()) return@forEach

            // Anthropic 的图片是独立 content block：source 里要 media_type + data 分开写
            val parts = org.json.JSONArray()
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
                // 相邻同角色 → 合并到上一条
                val merged = org.json.JSONArray()
                when (val prev = last.opt("content")) {
                    is String -> if (prev.isNotBlank()) merged.put(
                        JSONObject().put("type", "text").put("text", prev)
                    )
                    is org.json.JSONArray -> for (i in 0 until prev.length()) merged.put(prev.get(i))
                }
                for (i in 0 until parts.length()) merged.put(parts.get(i))
                last.put("content", merged)
            } else {
                // 纯文本保持字符串形态（与原实现一致，兼容性最好）
                val content: Any = if (images.isEmpty()) msg.content else parts
                arr.put(JSONObject().put("role", role).put("content", content))
            }
        }
        return arr
    }

    /** URL 编码（拼 redirect_uri 用） */
    fun enc(s: String): String =
        java.net.URLEncoder.encode(s, "UTF-8")
}
