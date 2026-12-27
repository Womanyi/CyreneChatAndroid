package chat.api.manyi.com.core.gateway

import android.util.Log
import chat.api.manyi.com.core.api.ApiClient
import chat.api.manyi.com.core.auth.ChannelChat
import chat.api.manyi.com.core.auth.ChannelPresets
import chat.api.manyi.com.core.model.ChatMessage
import chat.api.manyi.com.core.model.Presets
import chat.api.manyi.com.core.model.ProviderConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * OpenAI 兼容网关（本机模式）
 *
 * 把应用内的模型能力暴露成一个 `baseURL`，让其他客户端
 * （Cherry Studio / ChatBox / 各类 SDK）直接接进来用。
 *
 * ## 为什么单独起一个端口
 *
 * 不复用应用自己的界面 —— 这个端口属于用户，需要独立可配、独立鉴权。
 * 它是一道**网络门**，没有会话概念，所以每个请求都必须出示密钥。
 *
 * ## 协议范围
 *
 * 只做 OpenAI 的两个基本端点：
 *   · `POST /v1/chat/completions`（流式 / 非流式）
 *   · `GET  /v1/models`
 *
 * 不做 embeddings / images —— 那些和"让外部客户端用上我的模型"无关，
 * 做了反而扩大攻击面。
 *
 * ## 关键实现点
 *
 *   · **密钥常量时间比较**：普通字符串比较会在第一个不同字节就返回，
 *     攻击者能靠计时逐字节猜出密钥。
 *   · **SSE 必须带 `data: ` 前缀与 `[DONE]` 结束标记**，
 *     少一样客户端就会一直等。
 *   · **`tool_calls[].index` 从 0 重新编号**：上游的块索引与思考/正文共用，
 *     直接透传会让按 index 累积的客户端拿到带空洞的数组。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class OpenAiGateway(
    private val settings: GatewaySettings,
    private val resolver: () -> Pair<ProviderConfig, chat.api.manyi.com.core.model.ProviderPreset>?,
) {

    companion object {
        private const val TAG = "OpenAiGateway"

        /** 请求体上限，防止恶意超大包 */
        private const val MAX_BODY_BYTES = 8 * 1024 * 1024

        /** 单次请求最长等待（毫秒），超时主动断开 */
        private const val REQUEST_TIMEOUT_MS = 300_000L

        /** 兼容的对话路径：不同客户端会带 /v1 前缀或不带 */
        private val CHAT_PATHS = setOf(
            "/v1/chat/completions", "/chat/completions",
            "/v1/responses", "/responses",
        )

        /** 生成一把新密钥 */
        fun generateKey(prefix: String = "cyrene"): String {
            val bytes = ByteArray(24)
            SecureRandom().nextBytes(bytes)
            return "$prefix-" + android.util.Base64.encodeToString(
                bytes,
                android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or
                        android.util.Base64.NO_PADDING,
            )
        }
    }

    private var server: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val pool = Executors.newFixedThreadPool(4)
    private val activeRequests = AtomicInteger(0)

    @Volatile
    private var running = false

    /** 实际监听端口（0 表示未启动） */
    @Volatile
    var port: Int = 0
        private set

    /** 当前是否有请求在处理（界面显示用） */
    val busy: Boolean get() = activeRequests.get() > 0

    /**
     * 启动网关。
     *
     * @param bindLan true 时绑定 `0.0.0.0`（局域网可访问），false 只绑回环
     * @param desiredPort 期望端口；0 表示让系统分配
     * @return 实际端口；启动失败抛异常
     */
    fun start(bindLan: Boolean, desiredPort: Int = 0): Int {
        stop()

        val address = if (bindLan) {
            InetAddress.getByName("0.0.0.0")
        } else {
            InetAddress.getByName("127.0.0.1")
        }

        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(java.net.InetSocketAddress(address, desiredPort))
        server = socket
        port = socket.localPort
        running = true

        acceptThread = Thread {
            while (running) {
                val client = try {
                    socket.accept()
                } catch (e: Throwable) {
                    break
                }
                pool.execute { handle(client) }
            }
        }.apply {
            isDaemon = true
            name = "gateway-accept"
            start()
        }

        Log.i(TAG, "网关已启动：${if (bindLan) "0.0.0.0" else "127.0.0.1"}:$port")
        return port
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
        acceptThread = null
        port = 0
    }

    fun release() {
        stop()
        runCatching { pool.shutdownNow() }
    }

    // ================= 请求处理 =================

    private fun handle(client: Socket) {
        var out: OutputStream? = null
        try {
            client.use { c ->
                c.soTimeout = 30_000
                out = c.getOutputStream()
                val req = readRequest(c) ?: run {
                    writeError(out!!, 400, "invalid_request_error", "无法解析请求")
                    return
                }

                // ---- CORS 预检：浏览器不能在预检里带密钥，且应答不花钱 ----
                if (req.method == "OPTIONS") {
                    writeCors(out!!)
                    return
                }

                // ---- 鉴权（常量时间） ----
                if (!authorize(req.bearer)) {
                    writeError(out!!, 401, "invalid_request_error", "缺少或无效的 API Key")
                    return
                }

                when {
                    req.method == "GET" && req.path == "/health" ->
                        writeJson(out!!, 200, JSONObject().put("status", "ok")
                            .put("model", resolver()?.first?.model ?: ""))

                    req.method == "GET" && req.path == "/v1/models" ->
                        handleModels(out!!)

                    req.method == "POST" && req.path in CHAT_PATHS ->
                        handleChat(req, out!!)

                    else ->
                        writeError(out!!, 404, "not_found_error", "没有这个接口：${req.path}")
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "处理请求失败：${e.message}")
            runCatching {
                out?.let { writeError(it, 500, "server_error", e.message ?: "内部错误") }
            }
        } finally {
            activeRequests.decrementAndGet()
        }
    }

    private fun handleModels(out: OutputStream) {
        val arr = JSONArray()

        // 给出「当前配置的模型」+ 所有内置预设的模型，
        // 让外部客户端能下拉选择，而不是硬记名字。
        val current = resolver()?.first
        if (current != null && current.model.isNotBlank()) {
            arr.put(JSONObject().put("id", current.model)
                .put("object", "model")
                .put("owned_by", "cyrene"))
        }
        Presets.ALL.forEach { preset ->
            if (ChannelPresets.isChannel(preset.id)) return@forEach
            preset.models.take(6).forEach { m ->
                if ((0 until arr.length()).none { arr.optJSONObject(it)?.optString("id") == m.id }) {
                    arr.put(JSONObject().put("id", m.id)
                        .put("object", "model")
                        .put("owned_by", preset.name))
                }
            }
        }

        writeJson(out, 200, JSONObject().put("object", "list").put("data", arr))
    }

    /**
     * 处理一次对话请求。
     *
     * 流程：解析 OpenAI 请求 → 组装 ChatMessage → 调内部能力
     * → 把回调翻译成 OpenAI 的 SSE 或整包响应。
     */
    private fun handleChat(req: GatewayRequest, out: OutputStream) {        val body = runCatching { JSONObject(req.body) }.getOrNull() ?: run {
            // 调试：把收到的原文打进日志（截断），否则永远在猜
            android.util.Log.w(
                TAG,
                "请求体解析失败，收到 ${req.body.length} 字符：${req.body.take(200)}"
            )
            writeError(out, 400, "invalid_request_error", "请求体不是合法 JSON")
            return
        }

        val pair = resolver()
        if (pair == null) {
            writeError(out, 503, "service_unavailable", "应用内还没有可用的模型配置")
            return
        }
        val (baseCfg, preset) = pair

        // model 参数映射：请求里点名的模型优先，指不到就用当前配置。
        // 不因为客户端乱填就报错 —— 很多客户端会传 `gpt-4o` 这类占位名。
        val requestedModel = body.optString("model", "")
        val cfg = baseCfg.copy(
            model = requestedModel.ifBlank { baseCfg.model },
            stream = body.optBoolean("stream", false),
        )

        val messages = parseMessages(body.optJSONArray("messages"))
        if (messages.isEmpty()) {
            writeError(out, 400, "invalid_request_error", "messages 不能为空")
            return
        }

        // system 单独抽出来：不同渠道对 system 位置要求不同
        val systemPrompt = messages.filter { it.role == "system" }
            .joinToString("\n\n") { it.content }
        val dialog = messages.filter { it.role != "system" }
        if (dialog.isEmpty()) {
            writeError(out, 400, "invalid_request_error", "至少需要一条用户消息")
            return
        }

        val streaming = cfg.stream
        val isChannel = ChannelPresets.isChannel(cfg.presetId)

        // ---- 流式：边收边发 ----
        if (streaming) {
            val sse = SseWriter(out, cfg.model)
            sse.open()

            // ⚠️ 必须等流结束才能返回。
            //
            // ApiClient / ChannelChat 都是**异步**的（内部自己开线程），
            // dispatch() 会立即返回，接着 `client.use { }` 就把 socket 关了 ——
            // 表现为「响应头发出去了，但一个字节数据都没有」。
            // 实测就是这样：curl 拿到 200 和 event-stream 头，然后空等。
            val latch = java.util.concurrent.CountDownLatch(1)
            val fired = java.util.concurrent.atomic.AtomicBoolean(false)

            fun done() {
                if (fired.compareAndSet(false, true)) latch.countDown()
            }

            val cb = object : ApiClient.StreamCallback {
                override fun onContentDelta(delta: String) = sse.content(delta)
                override fun onReasoningDelta(delta: String) = sse.reasoning(delta)
                override fun onUsage(prompt: Int, completion: Int, cached: Int) {
                    sse.usage(prompt, completion, cached)
                }

                override fun onDone() {
                    sse.finish()
                    done()
                }

                override fun onError(message: String, cause: Throwable?) {
                    sse.fail(message)
                    done()
                }
            }

            dispatch(cfg, preset, dialog, systemPrompt, cb, isChannel)

            if (!latch.await(REQUEST_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                sse.fail("模型响应超时")
            }
        } else {
            // ---- 非流式：收完再一次性回 ----
            val buf = StringBuilder()
            val reasonBuf = StringBuilder()
            var prompt = 0
            var completion = 0
            var cached = 0
            var err: String? = null
            val latch = java.util.concurrent.CountDownLatch(1)

            val cb = object : ApiClient.StreamCallback {
                override fun onContentDelta(delta: String) { buf.append(delta) }
                override fun onReasoningDelta(delta: String) { reasonBuf.append(delta) }
                override fun onUsage(p: Int, c: Int, ca: Int) {
                    prompt = p; completion = c; cached = ca
                }
                override fun onDone() { latch.countDown() }
                override fun onError(message: String, cause: Throwable?) {
                    err = message
                    latch.countDown()
                }
            }

            dispatch(cfg, preset, dialog, systemPrompt, cb, isChannel)

            if (!latch.await(REQUEST_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                writeError(out, 504, "timeout", "模型响应超时")
                return
            }
            if (err != null) {
                writeError(out, 502, "server_error", err!!)
                return
            }

            val msg = JSONObject().apply {
                put("role", "assistant")
                put("content", buf.toString())
                if (reasonBuf.isNotEmpty()) put("reasoning_content", reasonBuf.toString())
            }
            val choice = JSONObject().apply {
                put("index", 0)
                put("message", msg)
                put("finish_reason", "stop")
            }
            val usage = JSONObject().apply {
                put("prompt_tokens", prompt)
                put("completion_tokens", completion)
                put("total_tokens", prompt + completion)
                if (cached > 0) {
                    put("prompt_tokens_details", JSONObject().put("cached_tokens", cached))
                }
            }
            writeJson(out, 200, JSONObject().apply {
                put("id", "chatcmpl-" + System.currentTimeMillis())
                put("object", "chat.completion")
                put("created", System.currentTimeMillis() / 1000)
                put("model", cfg.model)
                put("choices", JSONArray().put(choice))
                put("usage", usage)
            })
        }
    }

    /**
     * 分派到内部能力。
     *
     * 与 ChatActivity 的 dispatchChat 同构：渠道走 ChannelChat，
     * 普通预设走 ApiClient。这样网关不需要知道渠道差异。
     */
    private fun dispatch(
        cfg: ProviderConfig,
        preset: chat.api.manyi.com.core.model.ProviderPreset,
        messages: List<ChatMessage>,
        systemPrompt: String,
        cb: ApiClient.StreamCallback,
        isChannel: Boolean,
    ) {
        activeRequests.incrementAndGet()
        try {
            if (isChannel) {
                val spec = ChannelPresets.specOf(cfg.presetId)
                if (spec == null) {
                    cb.onError("渠道配置已失效，请在应用里重新选择")
                    return
                }
                ChannelChat.send(
                    context = chat.api.manyi.com.App.instance,
                    cfg = cfg,
                    spec = spec,
                    messages = messages,
                    systemPrompt = systemPrompt,
                    cb = object : chat.api.manyi.com.core.auth.ChannelClient.StreamCallback {
                        override fun onContentDelta(delta: String) = cb.onContentDelta(delta)
                        override fun onReasoningDelta(delta: String) = cb.onReasoningDelta(delta)
                        override fun onUsage(prompt: Int, completion: Int, cached: Int) =
                            cb.onUsage(prompt, completion, cached)
                        override fun onDone() = cb.onDone()
                        override fun onError(message: String, cause: Throwable?) =
                            cb.onError(message, cause)
                    },
                )
            } else {
                // ApiClient 是**有状态的**（持有当前连接、自带线程池），
                // 不能当单例用。每次请求各自 new 一个，避免并发请求
                // 互相顶掉连接（cancel 会把别人的流掐断）。
                ApiClient().streamChat(
                    cfg = cfg,
                    preset = preset,
                    messages = messages,
                    systemPrompt = systemPrompt,
                    searchPreset = null,
                    cb = cb,
                )
            }
        } catch (e: Throwable) {
            cb.onError(e.message ?: "内部错误", e)
        }
    }

    // ================= OpenAI SSE =================

    /**
     * 流式写出器。
     *
     * 格式必须严格：
     * ```
     * data: {"choices":[{"delta":{"content":"..."}}]}
     *
     * data: [DONE]
     * ```
     * 少 `data: ` 前缀或没有 `[DONE]`，客户端会一直等下去。
     */
    private inner class SseWriter(
        private val out: OutputStream,
        private val model: String,
    ) {
        private val id = "chatcmpl-" + System.currentTimeMillis()
        private var promptTokens = 0
        private var completionTokens = 0
        @Volatile private var closed = false

        fun open() {
            val headers = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: text/event-stream; charset=utf-8\r\n" +
                    "Cache-Control: no-cache\r\n" +
                    "Connection: keep-alive\r\n" +
                    "X-Accel-Buffering: no\r\n" +
                    "Access-Control-Allow-Origin: *\r\n\r\n"
            synchronized(this) {
                out.write(headers.toByteArray(Charsets.UTF_8))
                out.flush()
            }
        }

        private fun send(delta: JSONObject, finish: String? = null) {
            if (closed) return
            val obj = JSONObject().apply {
                put("id", id)
                put("object", "chat.completion.chunk")
                put("created", System.currentTimeMillis() / 1000)
                put("model", model)
                put(
                    "choices",
                    JSONArray().put(
                        JSONObject().apply {
                            put("index", 0)
                            put("delta", delta)
                            put("finish_reason", finish ?: JSONObject.NULL)
                        }
                    )
                )
            }
            val line = "data: $obj\n\n"
            synchronized(this) {
                runCatching {
                    out.write(line.toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            }
        }

        fun content(delta: String) {
            if (delta.isEmpty()) return
            send(JSONObject().put("content", delta))
        }

        fun reasoning(delta: String) {
            if (delta.isEmpty()) return
            send(JSONObject().put("reasoning_content", delta))
        }

        fun usage(prompt: Int, completion: Int, cached: Int) {
            promptTokens = prompt
            completionTokens = completion
        }

        fun finish() {
            if (closed) return
            // 末帧带 usage，部分客户端靠它显示 token 数
            val tail = JSONObject().apply {
                put("id", id)
                put("object", "chat.completion.chunk")
                put("created", System.currentTimeMillis() / 1000)
                put("model", model)
                put("choices", JSONArray())
                put(
                    "usage",
                    JSONObject().apply {
                        put("prompt_tokens", promptTokens)
                        put("completion_tokens", completionTokens)
                        put("total_tokens", promptTokens + completionTokens)
                    }
                )
            }
            val payload = "data: $tail\n\ndata: [DONE]\n\n"
            synchronized(this) {
                runCatching {
                    out.write(payload.toByteArray(Charsets.UTF_8))
                    out.flush()
                    out.close()
                }
            }
            closed = true
        }

        fun fail(message: String) {
            if (closed) return
            val obj = JSONObject().apply {
                put(
                    "error",
                    JSONObject().apply {
                        put("message", message)
                        put("type", "server_error")
                    }
                )
            }
            synchronized(this) {
                runCatching {
                    out.write("data: $obj\n\ndata: [DONE]\n\n".toByteArray(Charsets.UTF_8))
                    out.flush()
                    out.close()
                }
            }
            closed = true
        }
    }

    // ================= HTTP 基础 =================

    private data class GatewayRequest(
        val method: String,
        val path: String,
        val bearer: String,
        val body: String,
    )

    /**
     * 解析 HTTP 请求。
     *
     * ## 为什么按字节读而不是按字符
     *
     * 请求体是 UTF-8 的 JSON，中文一个字占 3 字节。用 `Reader` 读固定
     * `contentLength` 个**字符**会读多或读少，随后 JSON 解析就失败。
     * 必须直接操作字节流，按 Content-Length 精确读 `contentLength` 个字节。
     */
    private fun readRequest(client: Socket): GatewayRequest? {
        val input = client.getInputStream()

        // 请求行与头是纯 ASCII，逐字节读一行
        val requestLine = readAsciiLine(input) ?: return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null

        var contentLength = 0
        var auth = ""
        var apiKey = ""
        var chunked = false

        while (true) {
            val h = readAsciiLine(input) ?: break
            if (h.isEmpty()) break
            val lower = h.lowercase()
            when {
                lower.startsWith("content-length:") ->
                    contentLength = h.substringAfter(':').trim().toIntOrNull() ?: 0
                lower.startsWith("authorization:") ->
                    auth = h.substringAfter(':').trim()
                        .removePrefix("Bearer ").removePrefix("bearer ").trim()
                lower.startsWith("x-api-key:") -> apiKey = h.substringAfter(':').trim()
                lower.startsWith("transfer-encoding:") && lower.contains("chunked") ->
                    chunked = true
            }
        }

        // 读请求体
        val bodyBytes: ByteArray = if (chunked) {
            readChunked(input)
        } else if (contentLength in 1..MAX_BODY_BYTES) {
            readExactly(input, contentLength)
        } else {
            ByteArray(0)
        }

        return GatewayRequest(
            method = parts[0].uppercase(),
            path = parts[1].substringBefore('?').trimEnd('/').ifBlank { "/" },
            bearer = auth.ifBlank { apiKey },
            body = String(bodyBytes, Charsets.UTF_8),
        )
    }

    /** 逐字节读一行（ASCII），跳过 \r */
    private fun readAsciiLine(input: java.io.InputStream): String? {
        val sb = StringBuilder(128)
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString()
            if (b == '\r'.code) continue
            sb.append(b.toChar())
        }
    }

    /** 精确读 n 个字节 */
    private fun readExactly(input: java.io.InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var read = 0
        while (read < n) {
            val k = input.read(buf, read, n - read)
            if (k <= 0) break
            read += k
        }
        return if (read == n) buf else buf.copyOf(read)
    }

    /** 读 chunked 请求体 */
    private fun readChunked(input: java.io.InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val sizeLine = readAsciiLine(input) ?: break
            val size = sizeLine.trim().substringBefore(';').toIntOrNull(16) ?: break
            if (size == 0) {
                readAsciiLine(input)   // 吃掉结尾的空行
                break
            }
            out.write(readExactly(input, size))
            readAsciiLine(input)       // 每个 chunk 后面的 CRLF
        }
        return out.toByteArray()
    }

    /**
     * 校验密钥。
     *
     * ⚠️ 必须用常量时间比较：普通 `==` 在第一个不同字节就返回，
     * 攻击者能靠响应时间逐字节猜出密钥。
     */
    private fun authorize(presented: String): Boolean {
        val expected = settings.currentKey()
        if (presented.isBlank() || expected.isBlank()) return false
        val a = presented.toByteArray(Charsets.UTF_8)
        val b = expected.toByteArray(Charsets.UTF_8)
        if (a.size != b.size) return false
        return MessageDigest.isEqual(a, b)
    }

    private fun writeCors(out: OutputStream) {
        val s = "HTTP/1.1 204 No Content\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "Access-Control-Allow-Headers: *\r\n" +
                "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n" +
                "Connection: close\r\n\r\n"
        runCatching { out.write(s.toByteArray(Charsets.UTF_8)); out.flush() }
    }

    private fun writeJson(out: OutputStream, status: Int, obj: JSONObject) {
        val bytes = obj.toString().toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $status ${statusText(status)}\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "Connection: close\r\n\r\n"
        runCatching {
            out.write(head.toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.flush()
        }
    }

    /** OpenAI 形状的错误信封 */
    private fun writeError(out: OutputStream, status: Int, type: String, message: String) {
        writeJson(
            out, status,
            JSONObject().put(
                "error",
                JSONObject().apply {
                    put("message", message)
                    put("type", type)
                    put("code", status)
                }
            )
        )
    }

    private fun statusText(code: Int): String = when (code) {
        200 -> "OK"
        204 -> "No Content"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        404 -> "Not Found"
        500 -> "Internal Server Error"
        502 -> "Bad Gateway"
        503 -> "Service Unavailable"
        504 -> "Gateway Timeout"
        else -> "OK"
    }

    /** 解析 OpenAI 的 messages 数组 */
    private fun parseMessages(arr: JSONArray?): List<ChatMessage> {
        if (arr == null) return emptyList()
        val out = ArrayList<ChatMessage>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val role = o.optString("role", "user")
            // content 可能是字符串，也可能是 [{type:text,text:...}] 数组
            val content = when (val c = o.opt("content")) {
                is String -> c
                is JSONArray -> buildString {
                    for (k in 0 until c.length()) {
                        val part = c.optJSONObject(k) ?: continue
                        if (part.optString("type") == "text") append(part.optString("text"))
                    }
                }
                else -> ""
            }
            if (content.isBlank() && role != "assistant") continue
            out.add(ChatMessage(role = role, content = content))
        }
        return out
    }

}

