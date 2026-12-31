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
 * TRAE（字节）· 推理适配
 *
 * 逐项对照 dsh-our-free-model（OFM）的 `trae.ts` / `trae-adapter.ts`。
 *
 * ## 它其实不是「签名对抗」
 *
 * 早先的判断是「协议含签名与反爬，需逆向复刻」—— 低估了难度也高估了难度：
 *
 *   · 没有自研签名算法，**认证就是一组 JWT 头**：
 *     `Authorization: Cloud-IDE-JWT <token>`，另外复制一份到
 *     `X-Cloudide-Token` / `X-Ide-Token`（上游三处都会读）；
 *   · 真正麻烦的是**一大串设备指纹头**（`X-App-Id` / `X-Ide-Version` /
 *     `X-Device-Type` / `X-Machine-Id` …），少一个就可能被判非官方客户端。
 *
 * 所以难点是「把不复刻错的那批头补齐」，不是算签名。
 *
 * ## 请求体不是纯 OpenAI 格式
 *
 * 虽然大部分字段是 OpenAI 形状，但有两处必须改：
 *   ① `messages[].content` 要包成 `[{type:"text",text:"..."}]`，
 *      直接发裸字符串上游不认；
 *   ② 必须补 `config_name` 与 `function`（通道名），
 *      后者决定上游路由（solo_agent / solo_work_lite / …）。
 *
 * ## SSE 是自定义事件名
 *
 * 不是 `data:{choices:...}`，而是：
 * ```
 * event:output      data:{"response":"增量","reasoning_content":"思考增量"}
 * event:token_usage data:{"prompt_tokens":..,"completion_tokens":..}
 * event:done        data:{"finish_reason":"stop"}
 * event:error       data:{"code":4008,"message":"..."}
 * ```
 * 只按 `data:` 前缀取会漏掉事件名，把 token_usage 当正文吐出来。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object TraeWire {

    private const val TAG = "TraeWire"

    private const val AGENT_HOST = "https://trae-api-cn.mchost.guru"
    private const val CHAT_PATH = "/api/agent/v3/llm_utils_chat"
    /** 【14.7.2 对齐 OFM 3.2.6】raw chat 端点：带 `__dev` 模型的真正推理入口 */
    private const val RAW_CHAT_PATH = "/api/ide/v2/llm_raw_chat"

    /** 默认通道：solo_work_lite 是这几个里最稳的通用通道 */
    private const val DEFAULT_CHANNEL = "solo_work_lite"

    /** 【14.8 对齐 OFM 3.2.13】客户端身份：TraeClient/TTNet + 3.4.38（20261124）+ Windows/Intel 档案 */
    private const val APP_ID = "6eefa01c-1036-4c7e-9ca5-d891f63bfcd8"
    private const val IDE_VERSION = "3.4.38"
    private const val IDE_VERSION_CODE = "20261124"
    private const val OS_VERSION = "Windows 11"
    private const val DEVICE_CPU = "Intel"
    private const val DEVICE_BRAND = "Default string"
    private const val DEVICE_TYPE = "windows"
    private const val USER_AGENT = "TraeClient/TTNet"
    /** raw chat 的客户端版本（OFM traeRawChatHeaders：TRAE_RAW_IDE_VERSION / CODE） */
    private const val RAW_IDE_VERSION = "3.4.38"
    private const val RAW_IDE_VERSION_CODE = "20261124"
    /** OFM trae-product：Package-Type / LSCBD 指纹 / Referer */
    private const val PACKAGE_TYPE = "stable_cn"
    private const val LSCBD_AID = "787976"
    private const val LSCBD_PLATFORM = "windows"
    private const val CHAT_REFERER = "https://www.trae.cn/"
    /** OFM traeUsesRawChat：除 solo_* 外允许走 raw chat 的通道 */
    private val RAW_IDE_EXTRA_FUNCTIONS = setOf(
        "chat_v3", "builder_v3", "git_ai", "code_reviewer", "multimodal", "system_diagnosis",
    )

    private const val CONNECT_TIMEOUT = 30_000
    private const val READ_TIMEOUT = 300_000

    /**
     * 15 个通道，**顺序即优先级**（与 OFM 的 `resolveChannelList` 一致）。
     *
     * 前端通用通道排在前面，专用通道只在通用通道都不含某模型时才命中。
     * 顺序不能随便调：上游按通道分组路由，排错顺序会让本来可用的模型 404。
     */
    private val CHANNEL_PRIORITY = listOf(
        // ── 通用通道 ──
        "solo_agent",
        "solo_work_lite",
        "solo_agent_remote",
        "solo_work_remote",
        "solo_agent_lite",
        // ── 专用通道 ──
        "chat_v3",
        "builder_v3",
        "solo_coder",
        "solo_design_lite",
        "solo_design_remote",
        "git_ai",
        "code_reviewer",
        "code_review_summary",
        "multimodal",
        "system_diagnosis",
    )

    /**
     * 【14.6 对齐 OFM 3.1.5】每个模型的上游通道。
     *
     * OFM 的 `channelFor(meta)` 取远端目录里该模型的 `function`，
     * 查不到才回落 `product.function`（solo_work_lite）。
     * 之前只特判 3 个模型、其余全发 solo_work_lite —— 而大多数模型
     * 实际在 solo_agent / solo_coder / chat_v3 / builder_v3，
     * 发错通道上游会回 `code=4001 param is invalid`（模型不被上游接受）。
     *
     * 映射表来自 2026-12-19 用 OFM 3.1.5 账号拉到的远端目录（Channels.TRAE.modelChannels）。
     */
    private fun channelFor(model: String): String {
        val mapped = runCatching {
            Channels.byId("trae")?.modelChannels?.get(model)
        }.getOrNull()
        if (!mapped.isNullOrBlank()) return mapped
        // 未在表里的模型：保留历史特判，最后回落默认通道
        return when {
            model.startsWith("kimi-k2.7") -> "solo_agent"
            model.startsWith("glm-5-turbo") -> "solo_work_lite"
            model.startsWith("custom_model") -> "solo_agent_remote"
            else -> DEFAULT_CHANNEL
        }
    }

    /** 该模型是否支持思考档位（来自 Channels.TRAE.modelEffortLists） */
    private fun supportedEfforts(model: String): List<String> =
        runCatching {
            Channels.byId("trae")?.modelEffortLists?.get(model)
        }.getOrNull().orEmpty()

    /**
     * 【14.8 对齐 OFM 3.2.13】该模型是否走 raw chat：
     * `useRawChat = rawModelName 有值 && traeUsesRawChat(channel)`，
     * 其中 traeUsesRawChat = channel.startsWith("solo_") || channel in {chat_v3, builder_v3, git_ai, code_reviewer, multimodal, system_diagnosis}。
     * 其它通道（如非 solo 的 builder/code_review_summary 等）仍走 SOLO 端点。
     */
    private fun rawModelFor(model: String, channel: String): String? {
        if (!channel.startsWith("solo_") && channel !in RAW_IDE_EXTRA_FUNCTIONS) return null
        return runCatching {
            Channels.byId("trae")?.modelRawNames?.get(model)
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    // ================= 设备指纹派生 =================
    //
    // 【13.4】这几个值 OFM 是**算出来的**，不是随便填。
    //
    // 早先实现只把 credential 里现成的 machine_id 原样塞进 X-Machine-Id，
    // 完全没发 X-Device-Id —— 那是硬缺口：上游用 `X-Device-Id` 判断
    // 「这是不是同一个客户端」，缺了它等于每次请求都是陌生设备，
    // 轻则限流，重则判为非官方客户端。
    //
    // 派生规则（OFM `seededStream` / `deriveDeviceId15` / `deriveMarketUserId`）：
    //   seededStream(seed, salt, n) = 反复 SHA256("salt:seed" + counter) 拼到够长
    //   deriveDeviceId15(uid)      = seededStream(uid, "devid", 15)，每字节 % 10
    //   deriveMarketUserId(uid)    = seededStream(uid, "market", 16) → 改写成 UUID v4 形状
    //   deriveSessionId(uid)       = seededStream(uid, "sess", 32) → 32 位 hex
    //
    // 注意：这些**必须由 uid 确定性派生**，同一个 uid 每次算出一样的值。
    // 用随机数会让上游看到「同一 token 天天换设备」。

    /** 确定性字节流：SHA256(salt:seed ‖ counter) 反复拼接到 n 字节 */
    private fun seededStream(seed: String, salt: String, n: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(n)
        val md = java.security.MessageDigest.getInstance("SHA-256")
        var counter = 0
        while (out.size() < n) {
            md.reset()
            md.update("$salt:$seed".toByteArray(Charsets.UTF_8))
            md.update(
                byteArrayOf(
                    ((counter ushr 24) and 0xFF).toByte(),
                    ((counter ushr 16) and 0xFF).toByte(),
                    ((counter ushr 8) and 0xFF).toByte(),
                    (counter and 0xFF).toByte(),
                )
            )
            out.write(md.digest())
            counter++
        }
        return out.toByteArray().copyOf(n)
    }

    /** 15 位纯数字设备 id（每字节 % 10） */
    private fun deriveDeviceId15(uid: String): String =
        seededStream(uid, "devid", 15).joinToString("") { ((it.toInt() and 0xFF) % 10).toString() }

    /** UUID v4 形状的 market user id */
    private fun deriveMarketUserId(uid: String): String {
        val b = seededStream(uid, "market", 16)
        b[6] = ((b[6].toInt() and 0x0F) or 0x40).toByte()
        b[8] = ((b[8].toInt() and 0x3F) or 0x80).toByte()
        val hex = b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
            "${hex.substring(16, 20)}-${hex.substring(20, 32)}"
    }

    /** 32 位 hex 会话 id */
    private fun deriveSessionId(uid: String): String =
        seededStream(uid, "sess", 32).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /**
     * 【14.6 对齐 OFM 3.1.5】聊天用的机器 id（OFM `traeChatMachineId`）。
     *
     * 凭据里的 `machine_id` 只有 64 位小写 hex 才原样用；
     * 否则（登录拿到的 32 位 hex 就属于这种）由 uid 派生：
     * `sha256("trae-chat-machine:" + uid)`。
     * 旧实现直接把 32 位 machine_id 原样发，和 OFM 发的值完全不同 ——
     * 上游按设备身份校验，对不上会被限流 / 判非官方客户端。
     */
    private fun chatMachineId(uid: String, raw: String): String {
        val t = raw.trim().lowercase()
        if (t.matches(Regex("^[0-9a-f]{64}$"))) return t
        val seed = uid.trim().ifEmpty { "[]" }
        val md = java.security.MessageDigest.getInstance("SHA-256")
        return md.digest("trae-chat-machine:$seed".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /**
     * 机器 id 轮换（OFM `deriveRotatingMachineId`）。
     *
     * 命中风控（9074）后上游会要求换一个机器 id；
     * generation = 0 表示不轮换，原样返回。
     * （与 OFM 一致：`sha256(base + "#machine" + generation)` 完整 64 位 hex）
     */
    private fun deriveRotatingMachineId(base: String, generation: Int): String {
        if (generation <= 0) return base
        val md = java.security.MessageDigest.getInstance("SHA-256")
        md.update("$base#machine$generation".toByteArray(Charsets.UTF_8))
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /**
     * 聊天用的设备 id：凭据里的 `device_id` 只有**恰好 15 位纯数字**才原样用
     * （OFM `TRAE_CHAT_DEVICE_ID_PATTERN = /^\d{15}$/`），否则由 uid 派生。
     */
    private fun chatDeviceId(uid: String, raw: String): String {
        val t = raw.trim()
        if (t.matches(Regex("^\\d{15}$"))) return t
        if (uid.isBlank()) return t
        return deriveDeviceId15(uid)
    }

    fun stream(
        spec: ChannelSpec,
        credentialJson: String,
        model: String,
        messages: List<ChatMessage>,
        systemPrompt: String,
        maxTokens: Int,
        /**
         * 设备指纹轮换代次。
         *
         * 0 = 不轮换（默认，与 OFM 一致）；命中风控 9074 后由签到流程
         * 递增并持久化，推理请求用它派生 `X-Machine-Id`。
         */
        generation: Int = 0,
        /**
         * 【14.6 对齐 OFM 3.1.5】思考档位（light / high / extra_high）。
         * 空串 = 不指定；只有模型 `reasoning_effort_config.options` 支持该档位才下发。
         */
        effort: String = "",
        cb: ChannelClient.StreamCallback,
    ) {
        val cred = parseCredential(credentialJson)
        val token = cred.optString("access_token")
        if (token.isBlank()) {
            throw ChannelException("TRAE 凭据里没有 access_token，请重新粘贴", expired = true)
        }
        val uid = cred.optString("uid", cred.optString("user_id", ""))
        val machineId = cred.optString("machine_id", "")
        // 凭据里可能存了 device_id；不合法（非纯数字）时由 uid 派生
        val deviceIdRaw = cred.optString("device_id", "")

        // NOTE: 注意这里是同步抛错，ChannelChat 会捕获；不要吞成回调
        sendOnce(token, uid, machineId, deviceIdRaw, model, messages, systemPrompt, maxTokens, generation, effort, cb)
    }

    private fun parseCredential(raw: String): JSONObject {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) {
            return runCatching { JSONObject(trimmed) }.getOrElse { JSONObject() }
        }
        // 兼容「只存了裸 token」
        return JSONObject().put("access_token", trimmed)
    }

    private fun sendOnce(
        token: String,
        uid: String,
        machineId: String,
        deviceIdRaw: String,
        model: String,
        messages: List<ChatMessage>,
        systemPrompt: String,
        maxTokens: Int,
        generation: Int,
        effort: String,
        cb: ChannelClient.StreamCallback,
    ) {
        // 【14.8 对齐 OFM 3.2.13】有 rawModelName 且通道在 raw 白名单才走 raw chat 端点；
        // 其余通道走 SOLO 端点（新请求头身份：3.4.38 / 20261124 / TraeClient/TTNet）。
        val channel = channelFor(model)
        val rawModel = rawModelFor(model, channel)
        val isRaw = rawModel != null
        val conn = (URL(AGENT_HOST + if (isRaw) RAW_CHAT_PATH else CHAT_PATH).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT
            readTimeout = READ_TIMEOUT
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "text/event-stream")
            // ---- 认证：OFM 3.2.13 traeSOLOHeaders 只发 Authorization + X-Ide-Token ----
            setRequestProperty("Authorization", "Cloud-IDE-JWT $token")
            setRequestProperty("X-Ide-Token", token)
            // ---- 客户端身份（OFM 3.2.13：TraeClient/TTNet + 3.4.38/20261124 + Windows/Intel 档案） ----
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("X-App-Id", APP_ID)
            setRequestProperty("X-App-Version", if (isRaw) RAW_IDE_VERSION else IDE_VERSION)
            setRequestProperty("App-Version", if (isRaw) RAW_IDE_VERSION else IDE_VERSION)
            setRequestProperty("X-App-Version-Code", if (isRaw) RAW_IDE_VERSION_CODE else IDE_VERSION_CODE)
            setRequestProperty("X-Ide-Version", if (isRaw) RAW_IDE_VERSION else IDE_VERSION)
            setRequestProperty("X-Ide-Version-Code", if (isRaw) RAW_IDE_VERSION_CODE else IDE_VERSION_CODE)
            setRequestProperty("X-Ide-Version-Type", "stable")
            // 3.2.13 新增：客户端打包/桥接/埋点身份头
            setRequestProperty("Package-Type", PACKAGE_TYPE)
            setRequestProperty("X-Bridge-Transport", "aha")
            setRequestProperty("X-Harness", "1")
            setRequestProperty("X-Agent-Host-Type", "0")
            setRequestProperty("X-Lgw-Req-Sdk-Type", "3")
            setRequestProperty("X-Lscbd-Aid", LSCBD_AID)
            setRequestProperty("X-Lscbd-Platform", LSCBD_PLATFORM)
            setRequestProperty("X-Device-Cpu", DEVICE_CPU)
            setRequestProperty("X-Device-Type", DEVICE_TYPE)
            setRequestProperty("X-OS-Version", OS_VERSION)
            setRequestProperty("X-Device-Brand", DEVICE_BRAND)
            setRequestProperty("Request-Traffic-Type", "prod")
            setRequestProperty("X-Plugin-Channel", if (isRaw) "desktop" else "icube-ai")
            setRequestProperty("X-User-Region", "CN")
            setRequestProperty("X-Request-ID", "req_" + java.util.UUID.randomUUID().toString())
            setRequestProperty("Referer", CHAT_REFERER)
            setRequestProperty("Sec-Fetch-Dest", "empty")
            setRequestProperty("Sec-Fetch-Mode", "cors")
            setRequestProperty("Sec-Fetch-Site", "cross-site")
            // 3.2.13 新增：链路追踪头（traeTraceHeaders）
            run {
                fun randHex(n: Int): String {
                    val b = ByteArray(n); java.security.SecureRandom().nextBytes(b)
                    return b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
                }
                val trace = randHex(16)
                val span = randHex(8)
                setRequestProperty("X-Tt-Trace-Id", "00-$trace-$span-01")
                setRequestProperty("Traceparent", "00-$trace-$span-01")
                setRequestProperty("X-Custom-Trace-Id", trace)
                setRequestProperty("X-Flow-Traceparent", "04-$trace-${randHex(8)}-01")
                setRequestProperty("X-Helios", randHex(16))
                setRequestProperty("X-Medusa", randHex(16))
                setRequestProperty("X-Neptune", randHex(16))
            }
            if (isRaw) {
                setRequestProperty("X-App-Function", channel)
                setRequestProperty("X-Ide-Function", channel)
            }
            // 【13.4 补齐】机器 id 与设备 id。
            //
            // 之前只把凭据里的 machine_id 原样发出，**完全没发 X-Device-Id** ——
            // 那是硬缺口：上游用它判断「是不是同一个客户端」，
            // 缺了等于每次请求都来自陌生设备。
            // 【14.6 对齐 OFM 3.1.5】先按 traeChatMachineId 派生，再按代次轮换。
            // 旧实现直接发凭据里的 32 位 machine_id，与 OFM 发的不一致。
            val baseMachine = chatMachineId(uid, machineId)
            if (baseMachine.isNotBlank()) {
                setRequestProperty("X-Machine-Id", deriveRotatingMachineId(baseMachine, generation))
            }
            val deviceId = chatDeviceId(uid, deviceIdRaw)
            if (deviceId.isNotBlank()) setRequestProperty("X-Device-Id", deviceId)
        }

        val body = buildBody(model, messages, systemPrompt, maxTokens, effort, rawModel)
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }

        val code = conn.responseCode
        if (code !in 200..299) {
            val detail = runCatching {
                (conn.errorStream ?: conn.inputStream)?.bufferedReader()?.use { it.readText() }
            }.getOrNull().orEmpty().take(240).replace("\n", " ")
            throw traeHttpException(code, detail)
        }

        var prompt = 0
        var completion = 0
        var currentEvent = ""
        var dataBuf = StringBuilder()
        var gotAny = false

        BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                val raw = line.trimEnd()
                when {
                    raw.isBlank() -> {
                        // 【14.6】按 SSE 规范：空行才派发事件（支持多行 data）
                        if (dataBuf.isNotEmpty()) {
                            val payload = dataBuf.toString().trim()
                            dataBuf = StringBuilder()
                            handleEvent(currentEvent, payload, code) { kind, text ->
                                when (kind) {
                                    "c" -> cb.onContentDelta(text)
                                    "r" -> cb.onReasoningDelta(text)
                                }
                            }.let { u ->
                                if (u != null) { prompt = u.first; completion = u.second }
                            }
                            if (payload.isNotEmpty() && payload != "[DONE]") gotAny = true
                        }
                        currentEvent = ""
                    }
                    raw.startsWith("event:") ->
                        currentEvent = raw.removePrefix("event:").trim()
                    raw.startsWith("data:") -> {
                        if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                        dataBuf.append(raw.removePrefix("data:").trim())
                    }
                }
            }
            // 流结束时若还有未派发的事件
            if (dataBuf.isNotEmpty()) {
                val payload = dataBuf.toString().trim()
                handleEvent(currentEvent, payload, code) { kind, text ->
                    when (kind) {
                        "c" -> cb.onContentDelta(text)
                        "r" -> cb.onReasoningDelta(text)
                    }
                }.let { u ->
                    if (u != null) { prompt = u.first; completion = u.second }
                }
            }
        }

        if (prompt > 0 || completion > 0) cb.onUsage(prompt, completion, 0)
        cb.onDone()
    }

    /**
     * 【14.6 对齐 OFM 3.1.5】处理一个 TRAE SSE 事件。
     *
     * 事件类型与 OFM `parseTraeSSELine` / `consumeSse` 一致：
     *  · output       → response（正文）、reasoning_content（思考）
     *  · token_usage  → prompt_tokens / completion_tokens（兼容驼峰字段）
     *  · metadata     → session_id（忽略）
     *  · done         → finish_reason（忽略）
     *  · error        → code/message：4001 模型不被上游接受、4008 额度用尽、4011 身份限流
     */
    private fun handleEvent(
        event: String,
        payload: String,
        httpCode: Int,
        emit: (kind: String, text: String) -> Unit,
    ): Pair<Int, Int>? {
        if (payload.isEmpty() || payload == "[DONE]") return null
        val obj = runCatching { JSONObject(payload) }.getOrNull() ?: return null
        when (event) {
            // OFM parseTraeSSELine：event 为 "message" 或 "output" 都可能是正文输出；
            // raw chat 与 SOLO 都使用 output，这里兼容 message。
            "output", "message" -> {
                // 思考增量先发，正文后发 —— 与显示顺序一致
                obj.optString("reasoning_content").takeIf {
                    it.isNotEmpty() && it != "null"
                }?.let { emit("r", it) }
                obj.optString("response").takeIf {
                    it.isNotEmpty() && it != "null"
                }?.let { emit("c", it) }
            }
            "error" -> {
                val msg = obj.optString("message", "上游返回错误")
                val errCode = obj.optInt("code", 0)
                // 与 HTTP 层同一套分类：4011 / 4008 是可换号重试的限流（code=429），
                // 1005 是套餐不含（不重试）；其余保留原样。
                throw when (errCode) {
                    4011 -> ChannelException(errorText(4011, msg), 429)
                    4008 -> ChannelException(errorText(4008, msg), 429)
                    1005 -> ChannelException(errorText(1005, msg), 403)
                    1001 -> ChannelException(errorText(1001, msg), 401, expired = true)
                    else -> ChannelException(errorText(errCode, msg), if (httpCode == 200) 0 else httpCode)
                }
            }
            "token_usage" -> {
                // 用量字段：蛇形 prompt_tokens / completion_tokens，
                // 兼容驼峰 promptTokenCount / completionTokenCount（OFM 也两种都认）
                val p = obj.optInt("prompt_tokens", obj.optInt("promptTokenCount", 0))
                val c = obj.optInt("completion_tokens", obj.optInt("completionTokenCount", 0))
                if (p > 0 || c > 0) return p to c
            }
            "done", "metadata", "" -> Unit
            else -> {
                // 没有 event 行的裸 data（少数情况）：按 output 处理
                obj.optString("response").takeIf { it.isNotEmpty() && it != "null" }?.let {
                    emit("c", it)
                }
            }
        }
        return null
    }

    /**
     * 【14.7.1】解析 TRAE 错误体里的业务码与消息。
     *
     * 实测形态（HTTP 403）：`{"code":4011,"message":"access_rejected [U002]"}`
     * 也兼容 `{"error":{"code":..,"message":..}}` 与 `{"ResponseMetadata":{"Error":{...}}}`。
     */
    private fun parseErrorBody(detail: String): Pair<Int, String> {
        val obj = runCatching { JSONObject(detail.trim()) }.getOrNull()
            ?: return 0 to detail.trim()
        fun pick(a: JSONObject): Pair<Int, String> {
            val code = when {
                a.has("code") -> a.optInt("code", 0)
                a.has("Code") -> a.optInt("Code", 0)
                else -> 0
            }
            val msg = listOf("message", "msg", "Message").firstNotNullOfOrNull { k ->
                a.optString(k, "").takeIf { it.isNotBlank() && it != "null" }
            }.orEmpty()
            return code to msg
        }
        val top = pick(obj)
        if (top.first != 0 || top.second.isNotBlank()) return top
        obj.optJSONObject("error")?.let { val p = pick(it); if (p.first != 0 || p.second.isNotBlank()) return p }
        obj.optJSONObject("ResponseMetadata")?.optJSONObject("Error")?.let {
            val p = pick(it); if (p.first != 0 || p.second.isNotBlank()) return p
        }
        obj.optJSONObject("data")?.let { val p = pick(it); if (p.first != 0 || p.second.isNotBlank()) return p }
        return 0 to detail.trim()
    }

    /**
     * 【14.7.1】HTTP 非 2xx → 与 OFM 3.2.6 `classifyTraeError` 同口径的分类。
     *
     *   · 4011 = identity（身份风控）：**不是**套餐问题，也**不是**凭据失效。
     *     账号只是被临时限制，绝不能标成 EXPIRED；用 code=429 让 ChannelChat
     *     走冷静期并换下一个账号重试。
     *   · 1005 = hard-plan（当前套餐不含该模型）：不换号重试，433 文案直说。
     *   · 4008 = quota（积分/额度不足）：同 429，换号或稍后再试。
     *   · 401 / 1001 = 登录失效：expired=true。
     *   · 其余 403：按可轮换的权限/风控处理（429），不永久判死账号。
     */
    private fun traeHttpException(httpCode: Int, detail: String): ChannelException {
        val (biz, msg) = parseErrorBody(detail)
        val raw = detail.trim()
        val lower = raw.lowercase()
        val note = if (biz > 0) "（code=$biz）" else ""
        return when {
            httpCode == 413 || biz == 413 || lower.contains("entrytoobig") || lower.contains("body too large") ->
                ChannelException("TRAE 请求体过大（HTTP $httpCode），请减少图片或缩短历史后再试", 413)
            biz == 4011 || lower.contains("access_rejected") ->
                ChannelException(
                    "TRAE 账号被上游身份风控临时拒绝$note：$msg。" +
                        "这不是「套餐不含该模型」，也不是凭据失效——请求已自动冷却并尝试换账号。" +
                        "若始终失败：请稍等几分钟再发，或换一个 TRAE 账号；" +
                        "也可在 TRAE 官方客户端确认该账号当前能否正常对话。",
                    429,
                )
            biz == 1005 ->
                ChannelException("TRAE 当前套餐不含该模型$note：$msg", 403)
            biz == 4008 || httpCode == 402 ->
                ChannelException("TRAE 积分/额度不足$note：$msg。换个账号或明天签到后再试", 429)
            httpCode == 401 || biz == 1001 ->
                ChannelException("TRAE 登录已失效$note：$msg。请到渠道页点「续期」或重新登录", 401, expired = true)
            httpCode == 403 ->
                ChannelException(
                    "TRAE 拒绝了本次请求（HTTP 403$note）：$msg。已自动换号重试；若持续失败，请稍后再试或更换账号",
                    429,
                )
            httpCode == 429 -> ChannelException("TRAE 请求过于频繁（HTTP 429）：$raw", 429)
            raw.isBlank() -> ChannelException("TRAE 请求失败（HTTP $httpCode）", httpCode)
            else -> ChannelException("TRAE 请求失败（HTTP $httpCode$note）：${if (msg.isNotBlank()) msg else raw}", httpCode)
        }
    }

    /** 上游的错误码翻成人话 */
    private fun errorText(code: Int, message: String): String = when (code) {
        4001 -> "TRAE 不接受这个模型（code=4001）：$message。" +
            "通常是「仅可见但不可调用」的模型，或发错了通道，请换列表里的其它模型"
        4008 -> "TRAE 额度已用尽（quota exceeded），换个账号或稍后再试"
        4011 -> "TRAE 请求被上游限流或身份校验拒绝（code=4011）：$message。" +
            "这不是「套餐不含该模型」，也不是凭据失效；请稍后重试或换个账号"
        1005 -> "TRAE 当前套餐不含该模型（code=1005）：$message"
        1001 -> "TRAE 登录已失效（code=1001），请到渠道页续期或重新登录"
        401, 403 -> "TRAE 凭据被拒绝，请重新登录"
        429 -> "TRAE 请求过于频繁"
        else -> "TRAE 返回错误" + if (code > 0) "（$code）：$message" else "：$message"
    }

    private fun buildBody(
        model: String,
        messages: List<ChatMessage>,
        systemPrompt: String,
        maxTokens: Int,
        effort: String,
        rawModel: String? = null,
    ): JSONObject {
        val arr = JSONArray()

        // system 放在最前面（与 OFM 的 openaiBody.messages 顺序一致）
        if (systemPrompt.isNotBlank()) {
            arr.put(
                JSONObject()
                    .put("role", "system")
                    .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", systemPrompt)))
            )
        }
        var imagesOmitted = 0
        messages.forEach { msg ->
            if (msg.role == "system") return@forEach
            if (msg.content.isBlank() && msg.attachments.none { it.isImage }) return@forEach
            val r = if (msg.isAssistant) "assistant" else "user"
            // 【关键】content 必须是 [{type:"text",text}]，裸字符串上游不认
            val parts = JSONArray()
            if (msg.content.isNotBlank()) {
                parts.put(JSONObject().put("type", "text").put("text", msg.content))
            }
            msg.attachments.filter { it.isImage && it.base64.isNotBlank() }.forEach { img ->
                parts.put(
                    JSONObject().put("type", "image_url").put(
                        "image_url",
                        JSONObject().put(
                            "url",
                            "data:${img.mime.ifBlank { "image/png" }};base64,${img.base64}"
                        )
                    )
                )
            }
            arr.put(JSONObject().put("role", r).put("content", parts))
        }

        val channel = channelFor(model)
        // 【14.7.2】上下文与输出上限按模型取（OFM routeFor / maxOutputTokensFor 口径）：
        //   ctxWindow = min(declared dev context, 200000)；outTokens 不超过该模型的 maxOutputTokens（缺省 32000）
        val spec = runCatching { Channels.byId("trae") }.getOrNull()
        val ctxWindow = (spec?.contextOf(model) ?: TRAE_DEV_CONTEXT_TOKENS)
            .coerceAtMost(TRAE_DEV_CONTEXT_TOKENS)
        val modelMaxOut = spec?.modelMaxOutputs?.get(model) ?: TRAE_MAX_OUTPUT_TOKENS
        val outTokens = (if (maxTokens > 0) maxTokens else modelMaxOut)
            .coerceAtMost(minOf(modelMaxOut, TRAE_MAX_OUTPUT_TOKENS))
        return JSONObject().apply {
            put("model", model)
            // config_name 与 model 同值；function 决定上游路由（逐模型真实通道）
            put("config_name", model)
            put("function", channel)
            put("stream", true)
            put("messages", arr)
            // 【14.7.2】raw chat：模型用的是 raw 名（*__dev），且必须带 config_source=1
            if (rawModel != null) {
                put("model_name", rawModel)
                put("config_source", 1)
            }
            put("max_tokens", outTokens)
            // 【14.6 对齐 OFM 3.1.5】dev 路由的上下文窗口字段
            put("context_window_size", ctxWindow)
            put("prompt_max_tokens", (ctxWindow - outTokens).coerceAtLeast(0))
            // 【14.6 对齐 OFM 3.1.5】思考档位：仅当模型支持该档位时才发
            val eff = effort.trim()
            if (eff.isNotEmpty() && supportedEfforts(model).contains(eff)) {
                put("reasoning_effort", eff)
            }
        }
    }

    private const val TRAE_DEV_CONTEXT_TOKENS = 200_000
    private const val TRAE_MAX_OUTPUT_TOKENS = 32_000
}
