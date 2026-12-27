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

/**
 * Gemini Code Assist · 推理适配
 *
 * 逐项对照 dsh-our-free-model（OFM）的 `gemini.ts` / `gemini-messages.ts`。
 *
 * ## 这不是标准的 Gemini API
 *
 * 走的是 Google 内部的 **antigravity** 通道（Code Assist 桌面端那条），
 * 所以路径不是 `generateContent` 而是 `v1internal:streamGenerateContent`，
 * 而且要带一串身份头。少了任何一项都会被判成「非官方客户端」。
 *
 * ## 三个容易踩的点
 *
 *   ① 模型名是**带档位后缀**的：`gemini-3.8-flash-medium`。
 *      我们目录里写的是 `gemini-3.8-flash`，发送时按 effort 补后缀。
 *
 *   ② `sessionId` 不是随机数 —— 是对 `project\0lane\0首条用户文本`
 *      做 **FNV-1a 64 位哈希**得到的。上游用它做会话粘性，
 *      随机数会导致多轮对话上下文接不上。
 *
 *   ③ 响应帧外面包了一层 `{"response": {...}}`，正文在
 *      `response.candidates[0].content.parts[]`，思考块带 `thought: true`。
 *      直接按 OpenAI 的 `choices[0].delta` 取会什么都拿不到。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object GeminiWire {

    private const val TAG = "GeminiWire"

    /** 日常端点；失败再试 sandbox（OFM 的顺序相反，但日常端点更稳） */
    private val ENDPOINTS = listOf(
        "https://daily-cloudcode-pa.googleapis.com",
        "https://daily-cloudcode-pa.sandbox.googleapis.com",
    )

    private const val STREAM_PATH = "/v1internal:streamGenerateContent?alt=sse"
    private const val LOAD_CODE_ASSIST_PATH = "/v1internal:loadCodeAssist"
    private const val LOAD_CODE_ASSIST_BODY = """{"metadata":{"ideType":"ANTIGRAVITY"}}"""

    /** 缺省项目号，loadCodeAssist 探测不到时用它 */
    const val DEFAULT_PROJECT = "aicode-consumers"

    private const val CONNECT_TIMEOUT = 30_000
    private const val READ_TIMEOUT = 300_000

    /**
     * 身份头 —— 上游靠这几个字段判定「这是 antigravity 客户端」。
     * 缺 `x-client-name` / `x-machine-id` 会被直接拒。
     */
    private fun identityHeaders(): Map<String, String> = mapOf(
        "User-Agent" to "antigravity/4.3.0 (cmdc-pak)",
        "x-client-name" to "antigravity",
        "x-client-version" to "4.3.0",
        "x-machine-id" to "cmdc-pak",
        "x-vscode-sessionid" to "proxy",
    )

    // ================= 项目号探测 =================

    /**
     * 调 `loadCodeAssist` 拿 `cloudaicompanionProject`。
     *
     * 拿不到就回落到 [DEFAULT_PROJECT] —— 不影响推理，
     * 只是可能走默认配额池。
     */
    fun resolveProject(accessToken: String): String {
        for (endpoint in ENDPOINTS) {
            val got = runCatching {
                val conn = (URL(endpoint + LOAD_CODE_ASSIST_PATH).openConnection() as HttpURLConnection)
                    .apply {
                        requestMethod = "POST"
                        connectTimeout = 15_000
                        readTimeout = 20_000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json")
                        setRequestProperty("Authorization", "Bearer $accessToken")
                        identityHeaders().forEach { (k, v) -> setRequestProperty(k, v) }
                    }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8)
                    .use { it.write(LOAD_CODE_ASSIST_BODY) }
                if (conn.responseCode !in 200..299) {
                    Log.w(TAG, "loadCodeAssist $endpoint -> HTTP ${conn.responseCode}")
                    return@runCatching ""
                }
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                if (text.isBlank()) return@runCatching ""
                parseProject(JSONObject(text))
            }.getOrDefault("")
            if (got.isNotBlank()) return got
        }
        return DEFAULT_PROJECT
    }

    /** 从 loadCodeAssist 响应里取项目号，两种位置都要看 */
    private fun parseProject(o: JSONObject): String {
        o.optString("cloudaicompanionProject").takeIf { it.isNotBlank() }?.let { return it }
        o.optJSONObject("currentTier")?.optString("cloudaicompanionProject")
            ?.takeIf { it.isNotBlank() }?.let { return it }
        return ""
    }

    // ================= 推理 =================

    /**
     * 发起一次流式对话。
     *
     * @param modelId   目录里的模型 id（如 `gemini-3.8-flash`）
     * @param effort    档位：low / medium / high / tiered，决定上游模型后缀与思考预算
     * @param project   [resolveProject] 的返回值
     */
    fun stream(
        accessToken: String,
        project: String,
        modelId: String,
        messages: List<ChatMessage>,
        systemPrompt: String,
        temperature: Double,
        maxTokens: Int,
        effort: String,
        cb: ChannelClient.StreamCallback,
    ) {
        val tier = normalizeEffort(effort)
        val upstream = upstreamModel(modelId, tier)
        val body = buildBody(project, upstream, tier, messages, systemPrompt, temperature, maxTokens)

        var lastError: Throwable? = null
        for (endpoint in ENDPOINTS) {
            try {
                sendOnce(endpoint, accessToken, body, cb)
                return
            } catch (e: ChannelException) {
                lastError = e
                // 4xx 多是凭据/参数问题，换端点也没用
                if (e.code in 400..499) break
                Log.w(TAG, "端点 $endpoint 失败，尝试下一个：${e.message}")
            } catch (e: Throwable) {
                lastError = e
                Log.w(TAG, "端点 $endpoint 异常：${e.message}")
            }
        }
        cb.onError(
            lastError?.message ?: "Gemini 请求失败",
            lastError,
        )
    }

    private fun sendOnce(
        endpoint: String,
        accessToken: String,
        body: JSONObject,
        cb: ChannelClient.StreamCallback,
    ) {
        val conn = (URL(endpoint + STREAM_PATH).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT
            readTimeout = READ_TIMEOUT
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "text/event-stream")
            setRequestProperty("Authorization", "Bearer $accessToken")
            identityHeaders().forEach { (k, v) -> setRequestProperty(k, v) }
        }
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }

        val code = conn.responseCode
        if (code !in 200..299) {
            val detail = runCatching {
                (conn.errorStream ?: conn.inputStream)?.bufferedReader()?.use { it.readText() }
            }.getOrNull().orEmpty().take(240).replace("\n", " ")
            throw ChannelException(
                if (detail.isBlank()) "Gemini 请求失败（HTTP $code）"
                else "Gemini 请求失败（HTTP $code）：$detail",
                code,
                expired = code == 401 || code == 403,
            )
        }

        // 上游用整体 usage，多帧里取 total 最大的那次，避免被前面的小值覆盖
        var bestUsageTotal = -1
        var lastPrompt = 0
        var lastCompletion = 0
        var lastCached = 0

        BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                val raw = line.trim()
                if (raw.isEmpty() || !raw.startsWith("data:")) continue
                val payload = raw.removePrefix("data:").trim()
                if (payload.isEmpty() || payload == "[DONE]") continue

                val frame = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                // 外层可能包一层 response
                val inner = frame.optJSONObject("response") ?: frame

                inner.optJSONObject("usageMetadata")?.let { u ->
                    val total = u.optInt("totalTokenCount", -1)
                    if (total >= bestUsageTotal) {
                        bestUsageTotal = total
                        val prompt = u.optInt("promptTokenCount", 0)
                        val cached = u.optInt("cachedContentTokenCount", 0)
                        lastPrompt = (prompt - cached).coerceAtLeast(0)
                        lastCached = cached
                        lastCompletion = u.optInt("candidatesTokenCount", 0)
                    }
                }

                val candidates = inner.optJSONArray("candidates") ?: continue
                if (candidates.length() == 0) continue
                val parts = candidates.getJSONObject(0)
                    .optJSONObject("content")?.optJSONArray("parts") ?: continue

                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    val text = part.optString("text", "")
                    if (text.isEmpty() || text == "null") continue
                    if (part.optBoolean("thought", false)) {
                        cb.onReasoningDelta(text)
                    } else {
                        cb.onContentDelta(text)
                    }
                }
            }
        }

        if (lastPrompt > 0 || lastCompletion > 0) {
            cb.onUsage(lastPrompt, lastCompletion, lastCached)
        }
        cb.onDone()
    }

    // ================= 请求体 =================

    private fun buildBody(
        project: String,
        upstreamModel: String,
        tier: String,
        messages: List<ChatMessage>,
        systemPrompt: String,
        temperature: Double,
        maxTokens: Int,
    ): JSONObject {
        val contents = JSONArray()
        messages.forEach { msg ->
            if (msg.role == "system") return@forEach
            if (msg.content.isBlank() && msg.attachments.none { it.isImage }) return@forEach
            // Gemini 只有 user / model 两种角色
            val geminiRole = if (msg.isAssistant) "model" else "user"

            val parts = JSONArray()
            if (msg.content.isNotBlank()) {
                parts.put(JSONObject().put("text", msg.content))
            }
            // Gemini 的图片是 inlineData（驼峰），不是 OpenAI 的 image_url
            msg.attachments.filter { it.isImage && it.base64.isNotBlank() }.forEach { img ->
                parts.put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject()
                            .put("mimeType", img.mime.ifBlank { "image/png" })
                            .put("data", img.base64)
                    )
                )
            }
            contents.put(
                JSONObject()
                    .put("role", geminiRole)
                    .put("parts", parts)
            )
        }

        val request = JSONObject().apply {
            put("contents", contents)
            put(
                "generationConfig",
                JSONObject().apply {
                    put("maxOutputTokens", if (maxTokens > 0) maxTokens else 64_000)
                    if (temperature > 0) put("temperature", temperature)
                    put(
                        "thinkingConfig",
                        JSONObject().apply {
                            put("includeThoughts", true)
                            val budget = thinkingBudget(tier)
                            // -1 表示交给上游自适应
                            if (budget >= 0) put("thinkingBudget", budget)
                        }
                    )
                }
            )
            if (systemPrompt.isNotBlank()) {
                put(
                    "systemInstruction",
                    JSONObject()
                        .put("role", "system")
                        .put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                )
            }
        }

        return JSONObject().apply {
            put("model", upstreamModel)
            put("project", project.ifBlank { DEFAULT_PROJECT })
            put("request", request)
            put("requestId", "agent/${System.currentTimeMillis()}/${randomHex(4)}")
        }
    }

    /**
     * 上游只认 `gemini-3.8-flash` 这一个基座，靠后缀区分思考档位。
     * 目录里若已经是别的模型（比如用户手改过），原样发出去，
     * 让上游自己报错 —— 这比悄悄替换成别的模型诚实。
     */
    private fun upstreamModel(modelId: String, tier: String): String {
        val base = modelId.substringBeforeLast('-').takeIf {
            modelId.endsWith("-low") || modelId.endsWith("-medium") ||
                    modelId.endsWith("-high") || modelId.endsWith("-tiered")
        } ?: modelId
        return "$base-$tier"
    }

    private fun normalizeEffort(raw: String): String {
        val v = raw.lowercase()
        return if (v in setOf("low", "medium", "high", "tiered")) v else "medium"
    }

    /** 思考预算：低 1K / 中 4K / 高 10K / 自适应交给上游 */
    private fun thinkingBudget(tier: String): Int = when (tier) {
        "low" -> 1_000
        "high" -> 10_000
        "tiered" -> -1
        else -> 4_000
    }

    private fun randomHex(n: Int): String {
        val bytes = ByteArray(n)
        java.security.SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
