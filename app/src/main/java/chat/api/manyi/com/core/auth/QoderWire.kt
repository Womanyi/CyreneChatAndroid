package chat.api.manyi.com.core.auth

import chat.api.manyi.com.core.model.ChatMessage
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

/**
 * Qoder · 推理适配
 *
 * 逐项对照 dsh-our-free-model（OFM）的 `qoder.ts` / `qoder-envelope.ts`。
 *
 * ## 这个渠道有两层壳
 *
 * ① **加密层**：官方把请求体用 `qoder-auth-wasm.wasm` 加密，
 *    再把 `Authorization` 换成 `Bearer COSY.<载荷>.<签名>`。
 *    这一层没有 WASM 就做不出来 —— 它是服务端验签的依据。
 *
 * ② **信封层**：就算拿到了明文响应，上游还会再包一层
 *    `{"body": "<真正的 JSON 或 SSE 行>"}`，并且夹杂心跳帧。
 *    这一层是**纯 JSON 处理**，不需要 WASM。
 *
 * ## 所以这里分两段
 *
 *   · 信封拆解（[unwrapEnvelope]）本文件自给自足，随时可用；
 *   · 加密（[QoderCrypto]）依赖 WASM，**未就绪时明确报错**，
 *     而不是发一个必然 403 的明文请求出去 —— 那样用户只会看到
 *     「签名无效」，比「该渠道暂不可用」更难排查。
 *
 * ## 为什么要如实报错
 *
 * 早期设计里 Qoder 的登录能走通、凭据也存得下，但一发消息就失败，
 * 用户会以为是「账号没登录好」，反复重登。把「缺组件」和「登录失效」
 * 分开说清楚，才不至于让人白折腾。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object QoderWire {

    private const val TAG = "QoderWire"

    /**
     * 推理端点。
     *
     * 国际版与国内版走的是**两条不同的加密网关**，路径与协议同形：
     *   · 国际版 `https://api2.qoder.sh`
     *   · 国内版 `https://gateway.qoder.com.cn`
     *
     * 以前 CN 写的是 `api2-v2.qoder.sh` —— 那是国际版的旧域名。
     * CN 账号拿到国际版 token、再打国际版域名，两个错叠在一起，
     * 表现就是稳定的 HTTP 400。
     *
     * ⚠️ CN 的 `gateway.qoder.com.cn/model/v1/chat/completions` 这类
     * **公开** OpenAI 兼容路径实测 503（alb 无上游路由），只能走加密端点。
     */
    private const val INTL_BASE = "https://api2.qoder.sh"
    private const val CN_BASE = "https://gateway.qoder.com.cn"

    private const val CONNECT_TIMEOUT = 30_000
    private const val READ_TIMEOUT = 300_000

    /** 客户端版本，加密层要用它参与计算 */
    private const val COSY_VERSION = "1.1.49"

    fun stream(
        spec: ChannelSpec,
        credentialJson: String,
        model: String,
        messages: List<ChatMessage>,
        systemPrompt: String,
        maxTokens: Int,
        cb: ChannelClient.StreamCallback,
    ) {
        stream(null, spec, credentialJson, model, messages, systemPrompt, maxTokens, "", cb)
    }

    /**
     * @param context 用于加载 WASM 加密组件；为 null 时会明确报「组件不可用」
     */
    fun stream(
        context: android.content.Context?,
        spec: ChannelSpec,
        credentialJson: String,
        model: String,
        messages: List<ChatMessage>,
        systemPrompt: String,
        maxTokens: Int,
        effort: String = "",
        cb: ChannelClient.StreamCallback,
    ) {
        val cred = parseCredential(credentialJson)
        val token = cred.optString("access_token")
        if (token.isBlank()) {
            throw ChannelException("Qoder 凭据里没有 access_token，请重新登录", expired = true)
        }

        // 【关键】没有加密组件就不要发请求。发出去必然是 403，
        // 而上游只会回「Signature invalid」—— 那个信息对用户毫无帮助。
        if (context == null || !QoderCrypto.isAvailable(context)) {
            throw ChannelException(
                "Qoder 的推理端点需要本地加密组件（WASM），当前环境未就绪：\n" +
                        QoderCrypto.reasonIfUnavailable() + "\n" +
                        "登录与凭据已正常保存，组件可用后即可直接使用。"
            )
        }

        val payload = buildInferPayload(model, messages, systemPrompt, maxTokens, cred, effort)
        val encrypted = QoderCrypto.encrypt(
            context = context,
            payloadJson = payload.toString(),
            modelKey = model,
            source = "system",
            machineId = cred.optString("machine_id", UUID.randomUUID().toString()),
            accessToken = token,
            userInfoJson = buildUserInfo(cred, token),
            clientVersion = COSY_VERSION,
            host = if (spec.id == "qodercn") CN_BASE else INTL_BASE,
        )

        sendEncrypted(encrypted, cb)
    }

    private fun parseCredential(raw: String): JSONObject {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) {
            return runCatching { JSONObject(trimmed) }.getOrElse { JSONObject() }
        }
        return JSONObject().put("access_token", trimmed)
    }

    /**
     * WASM 需要的用户信息。
     *
     * `encrypt_user_info` 与 `key` 由 WASM 的
     * `generate_runtime_auth_fields` 生成，这里只把原始字段摆好。
     */
    private fun buildUserInfo(cred: JSONObject, token: String): String = JSONObject().apply {
        put("uid", cred.optString("user_id", cred.optString("uid", "")))
        put("encrypt_user_info", cred.optString("encrypt_user_info", ""))
        put("key", cred.optString("key", ""))
        put("organization_id", cred.optString("organization_id", ""))
        put("organization_tags", cred.optJSONArray("organization_tags") ?: JSONArray())
        put("data_policy_agreed", cred.optBoolean("data_policy_agreed", false))
        // 便于排查时区分「凭据缺字段」和「加密失败」
        if (!has("uid")) put("uid", "")
    }.toString()

    /**
     * 构造加密前的明文请求体。
     *
     * 字段逐项对齐 OFM 的 `buildQoderInferPayload`，
     * 其中 `model_config` 的 **10 个字段**一个都不能少（早期版本只传 6 个，
     * 上游按缺字段处理，表现为「模型列表能列出来但一调用就失败」）。
     */
    private fun buildInferPayload(
        modelKey: String,
        messages: List<ChatMessage>,
        systemPrompt: String,
        maxTokens: Int,
        cred: JSONObject,
        effort: String = "",
    ): JSONObject {
        val requestId = UUID.randomUUID().toString()
        val sessionId = UUID.randomUUID().toString()

        val history = JSONArray()
        var lastUserText = ""
        messages.forEach { msg ->
            if (msg.content.isBlank()) return@forEach
            val r = if (msg.isAssistant) "assistant" else "user"
            if (r == "user") lastUserText = msg.content
            history.put(JSONObject().put("role", r).put("content", msg.content))
        }
        // 没有历史时（首轮）用最后一条用户消息兜底
        val text = lastUserText

        val contextWindow = cred.optInt("context_window", 200_000)
        val parameters = JSONObject().apply {
            if (maxTokens > 0) put("max_tokens", maxTokens)
            put("context_length", contextWindow)
            // Qoder 的强度走 parameters 里的两个字段，缺一个都不生效：
            //   reasoning_effort = none|low|medium|high|max
            //   enable_thinking  = (effort != none)
            if (effort.isNotBlank()) {
                put("reasoning_effort", effort)
                put("enable_thinking", effort != "none")
            }
        }

        val systemArray = if (systemPrompt.isNotBlank()) {
            JSONArray().put(JSONObject().put("type", "text").put("text", systemPrompt))
        } else {
            JSONArray()
        }

        return JSONObject().apply {
            put("request_id", requestId)
            put("request_set_id", requestId)
            put("chat_record_id", requestId)
            put("session_id", sessionId)
            put("stream", true)
            put("chat_task", "FREE_INPUT")
            put(
                "chat_context",
                JSONObject().apply {
                    put("text", text)
                    put("features", JSONArray())
                    put(
                        "extra",
                        JSONObject().apply {
                            put("context", JSONArray())
                            put(
                                "modelConfig",
                                JSONObject().put("key", modelKey).put("is_reasoning", false)
                            )
                            put("originalContent", text)
                        }
                    )
                    put("chatPrompt", "")
                    put("imageUrls", JSONObject.NULL)
                }
            )
            put("is_reply", true)
            put("is_retry", false)
            put("source", 1)
            put("version", "3")
            put("agent_id", "agent_common")
            put("task_id", "common")
            put("session_type", "qodercli")
            put("aliyun_user_type", "")
            // ▶ 10 个字段，逐项对齐
            put(
                "model_config",
                JSONObject().apply {
                    put("key", modelKey)
                    put("display_name", modelKey)
                    put("model", "")
                    put("format", "openai")
                    put("is_vl", true)
                    put("is_reasoning", false)
                    put("api_key", "")
                    put("url", "")
                    put("source", "system")
                    put("max_input_tokens", contextWindow)
                }
            )
            put("custom_model", JSONObject.NULL)
            put("system", systemArray)
            put("messages", history)
            // 无工具时是空数组而非缺字段（与客户端一致）
            put("tools", JSONArray())
            put("parameters", parameters)
        }
    }

    // ================= 加密结果发送 =================

    /** [QoderCrypto] 产出的请求要素 */
    data class EncryptedRequest(
        val url: String,
        val headers: Map<String, String>,
        val body: String,
    )

    /**
     * 发加密请求并解信封。
     *
     * ⚠️ [EncryptedRequest.headers] **必须原样透传** ——
     * 其中的 `Authorization` 是 WASM 生成的 `Bearer COSY.<载荷>.<签名>`，
     * 用普通 `Bearer <token>` 覆盖会得到 `403 Signature invalid`。
     */
    private fun sendEncrypted(
        req: EncryptedRequest,
        cb: ChannelClient.StreamCallback,
    ) {
        val conn = (URL(req.url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT
            readTimeout = READ_TIMEOUT
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "text/event-stream")
            setRequestProperty("User-Agent", "Qoder-CLI/$COSY_VERSION")
            req.headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(req.body) }

        val code = conn.responseCode
        if (code !in 200..299) {
            val detail = runCatching {
                (conn.errorStream ?: conn.inputStream)?.bufferedReader()?.use { it.readText() }
            }.getOrNull().orEmpty().take(240).replace("\n", " ")
            throw ChannelException(
                if (detail.isBlank()) "Qoder 请求失败（HTTP $code）"
                else "Qoder 请求失败（HTTP $code）：$detail",
                code,
                expired = code == 401 || code == 403,
            )
        }

        var prompt = 0
        var completion = 0

        BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                val raw = line.trim()
                if (raw.isEmpty() || !raw.startsWith("data:")) continue
                val payload = raw.removePrefix("data:").trim()
                if (payload.isEmpty()) continue

                // 拆信封：得到真正的载荷；心跳返回 null
                val inner = unwrapEnvelope(payload) ?: continue
                if (inner.contains("[DONE]")) break

                val obj = runCatching { JSONObject(inner) }.getOrNull() ?: continue

                // 错误帧
                if (obj.has("code") || obj.optString("type") == "model_error") {
                    val m = obj.optString("message", inner.take(200))
                    throw ChannelException("Qoder 上游错误：$m")
                }

                obj.optJSONObject("usage")?.let { u ->
                    prompt = u.optInt("prompt_tokens", prompt)
                    completion = u.optInt("completion_tokens", completion)
                }

                val choices = obj.optJSONArray("choices") ?: continue
                if (choices.length() == 0) continue
                val delta = choices.getJSONObject(0).optJSONObject("delta") ?: continue

                delta.optString("reasoning_content").takeIf { it.isNotEmpty() && it != "null" }
                    ?.let { cb.onReasoningDelta(it) }
                delta.optString("content").takeIf { it.isNotEmpty() && it != "null" }
                    ?.let { cb.onContentDelta(it) }
            }
        }

        if (prompt > 0 || completion > 0) cb.onUsage(prompt, completion, 0)
        cb.onDone()
    }

    /**
     * 拆信封。
     *
     * 上游把真正的内容再包一层：`{"body": "<内层>"}`。
     * 内层可能是 JSON，也可能是 `[DONE]`，还可能是心跳（空串、纯对象无实义）。
     *
     * @return 内层载荷；心跳帧返回 null（调用方应跳过）
     */
    fun unwrapEnvelope(payload: String): String? {
        val envelope = runCatching { JSONObject(payload) }.getOrNull() ?: return payload
        if (!envelope.has("body")) return payload

        val body = envelope.opt("body")
        val inner = when (body) {
            null -> return null
            is String -> body
            else -> body.toString()
        }
        val trimmed = inner.trim()
        if (trimmed.isEmpty()) return null           // 心跳
        if (trimmed.contains("[DONE]")) return inner
        // 能解析成对象且带 choices/usage 才算正文，否则视为心跳
        val parsed = runCatching { JSONObject(trimmed) }.getOrNull() ?: return inner
        return if (parsed.has("choices") || parsed.has("usage") || parsed.has("code")) {
            trimmed
        } else {
            null
        }
    }

    /** 供调试：打印一次请求要素（脱敏） */
    fun describe(req: EncryptedRequest): String =
        "url=${req.url} headers=${req.headers.keys.joinToString(",")} body=${req.body.length}B"
}
