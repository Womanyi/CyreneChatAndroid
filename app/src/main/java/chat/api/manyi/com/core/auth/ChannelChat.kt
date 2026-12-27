package chat.api.manyi.com.core.auth

import android.content.Context
import chat.api.manyi.com.core.model.ChatMessage
import chat.api.manyi.com.core.model.ProviderConfig

/**
 * 渠道请求分派器
 *
 * ChatActivity 只管调 [Chat]，不需要知道下面发生了什么：
 *
 *   1. 从账号池挑一个可用账号（自动切换策略）
 *   2. 解密凭据
 *   3. 按渠道协议发请求、流式回调
 *   4. 失败时分类处理：
 *        · 凭据失效 → 标记 EXPIRED，换下一个账号重试
 *        · 限流     → 标记冷静期，换下一个账号重试
 *        · 其他     → 直接报错，不再重试
 *
 * ## 为什么重试放在这一层
 *
 * 自动切换的意义在于「用户感觉不到换了个账号」。
 * 如果把这层逻辑放到界面，每个调用点都要写一遍重试，
 * 而且很容易漏掉「标记失败」这一步，导致坏账号一直被选中。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object ChannelChat {

    private const val TAG = "ChannelChat"

    /** 单个渠道最多换几次账号 */
    private const val MAX_ATTEMPTS = 3

    /**
     * 发起一次渠道对话。
     *
     * @param cfg    ProviderConfig（presetId 必须是 channel_ 开头）
     * @param spec   渠道定义
     * @param messages 历史消息
     * @param systemPrompt 系统提示词
     */
    fun send(
        context: Context,
        cfg: ProviderConfig,
        spec: ChannelSpec,
        messages: List<ChatMessage>,
        systemPrompt: String,
        /**
         * 思考强度（wire 取值）；空串表示不指定。
         *
         * 由聊天页从 SettingsStore 读出后传进来 —— 这里不去碰存储，
         * 免得这一层又多一个「谁负责读设置」的隐性约定。
         */
        effort: String = "",
        cb: ChannelClient.StreamCallback,
    ) {
        Thread {
            val manager = ChannelManager(context)
            val tried = HashSet<String>()
            var lastError: String = ""

            for (attempt in 1..MAX_ATTEMPTS) {
                val account = manager.pickFor(spec.id, exclude = tried)
                if (account == null) {
                    val msg = when {
                        lastError.isNotBlank() -> lastError
                        manager.accountsOf(spec.id).isEmpty() ->
                            "${spec.displayName} 还没有接入账号，请先在设置里添加"
                        else -> "${spec.displayName} 的账号都不可用，请稍后再试"
                    }
                    cb.onError(msg)
                    return@Thread
                }
                tried.add(account.id)

                // 发消息前先确保凭据新鲜。
                //
                // 这里刷新有两个好处：
                //   · 快到期的账号在「真正要用」时才换票，不会白耗 refresh 配额
                //   · 续期失败也不会中断本次对话 —— refreshIfNeeded 内部已兜底，
                //     原 token 往往还有宽限，硬拦下来反而更糟
                val current = if (ChannelRefresh.shouldRefreshNow(account.expiresAt)) {
                    val r = ChannelRefresh.refreshIfNeeded(context, account)
                    // 续期成功后 expiresAt 变了，要把最新状态读回来
                    if (r.ok) manager.store.find(account.id) ?: account else account
                } else {
                    account
                }

                val stored = manager.secretOf(current)
                if (stored.isBlank()) {
                    // 凭据读不出来（Keystore 被清 / 数据迁移），标失效
                    manager.reportFailure(account.id, "本地凭据已丢失", expired = true)
                    lastError = "${account.displayName} 的凭据已丢失，请重新登录"
                    continue
                }

                // 【关键】Vault 里存的是**整段凭据 JSON**（含 access_token /
                // refresh_token / expires_at 等），不能直接当 Bearer 发出去。
                // 之前就是漏了这一步：把 {"access_token":"..."} 整个当 token，
                // 上游当然回 401 auth failed。
                val secret = ChannelCredentials.parse(spec.id, stored)?.accessToken.orEmpty()
                if (secret.isBlank()) {
                    manager.reportFailure(account.id, "凭据里没有 access_token", expired = true)
                    lastError = "${account.displayName} 的凭据格式不对，请重新登录"
                    continue
                }

                // 【13.4】baseUrl 三级回落：配置 → 凭据里的 domain → spec 兜底。
                //
                // CodeBuddy 就是典型：它的推理域名**登录时才下发**
                // （`auth/token` 响应里的 `domain` 字段），
                // 写死在 spec 里既不准也容易过期。以前 spec.baseUrl 是空串，
                // 于是 `cfg.baseUrl.ifBlank { "" }` 得到空串 ——
                // 登录能成功，一发消息就失败，而且错误信息指向不了根因。
                val baseUrl = cfg.baseUrl
                    .ifBlank { credDomain(spec, stored) }
                    .ifBlank { spec.baseUrl }
                // 【13.8】只有「通用协议」才需要 baseUrl。
                //
                // TRAE / Gemini 这类专属协议（PROPRIETARY）的端点是各自 Wire 里
                // **写死的常量**（TraeWire.AGENT_HOST / GeminiWire 的 host），
                // 传进来的 baseUrl 根本不会被读取。
                //
                // 以前这里无条件拦空 baseUrl，于是 TRAE 登录成功、积分和模型列表
                // 都拿得到，一发消息却永远回「推理地址未知，请重新登录」——
                // 而这个渠道压根没有「域名」这个概念可下发，用户照提示重登一百次
                // 也不会好。判据用 wire，而不是渠道 id 清单，以后再加专属渠道不会漏。
                val needsBaseUrl = spec.wire != WireFormat.PROPRIETARY
                if (needsBaseUrl && baseUrl.isBlank()) {
                    manager.reportFailure(account.id, "缺少推理地址（登录未下发 domain）")
                    lastError = "${account.displayName} 的推理地址未知，请重新登录以获取域名"
                    continue
                }

                // 用一个「一回合只报错一次」的包装：
                // 底层回调可能同时触发 onError 与异常，不拦会出现两条错误气泡
                val gate = ErrorGate(cb)
                try {
                    ChannelClient.streamChat(
                        spec = spec,
                        baseUrl = baseUrl,
                        secret = secret,
                        // TRAE 要读完整凭据里的 machine_id / uid / device_id
                        // 才能发设备指纹头；只传 access_token 会让
                        // X-Machine-Id / X-Device-Id 缺失，等于指纹没生效。
                        credentialJson = if (spec.id == "trae") stored else "",
                        deviceGeneration = if (spec.id == "trae") current.deviceGeneration else 0,
                        model = cfg.model,
                        // 直接传完整消息：附件（图片）在 ChatMessage.attachments 里，
                        // 各协议分支自己决定怎么塞进 content。
                        messages = messages,
                        systemPrompt = systemPrompt,
                        temperature = cfg.temperature,
                        maxTokens = cfg.maxTokens,
                        effort = effort,
                        cb = gate,
                    )
                    // 成功
                    manager.reportSuccess(account.id)
                    return@Thread
                } catch (e: ChannelException) {
                    if (e.expired) {
                        manager.reportFailure(account.id, e.message ?: "凭据失效", expired = true)
                    } else if (e.code == 429) {
                        manager.reportFailure(account.id, e.message ?: "限流", cooldownMs = 5 * 60_000L)
                    } else {
                        manager.reportFailure(account.id, e.message ?: "调用失败")
                    }
                    lastError = e.message ?: "请求失败"

                    // 【14.7.1】已经开始向界面输出内容后，不再换号重试 ——
                    // 否则第二遍输出会接在第一遍后面，变成重复文本。
                    // 中途出错直接收尾，把已收到的内容与错误原因交给上层。
                    if (gate.emitted) {
                        gate.fail(lastError)
                        return@Thread
                    }

                    // 只有「可重试」的错误才继续换账号；
                    // 参数错误（400）换哪个号都一样，别浪费用户时间
                    if (!shouldRetry(e)) {
                        gate.fail(lastError)
                        return@Thread
                    }
                } catch (e: Throwable) {
                    lastError = e.message ?: "请求失败"
                    gate.fail(lastError)
                    return@Thread
                }
            }

            cb.onError(lastError.ifBlank { "所有账号都尝试失败" })
        }.start()
    }

    /** 哪些错误值得换账号再试 */
    private fun shouldRetry(e: ChannelException): Boolean = when {
        e.expired -> true          // 换个号可能就好了
        e.code == 429 -> true      // 这个号限流，另一个可能没限
        e.code in 500..599 -> true // 服务端问题，换号碰运气
        e.code == 0 -> true        // 网络层失败
        else -> false              // 400 之类，换号无意义
    }

    /**
     * 错误闸门。
     *
     * 一层薄包装，保证 onError 只真正抛出一次，
     * 避免「回调报错 + 异常再报错」出现两条重复消息。
     */
    private class ErrorGate(
        private val inner: ChannelClient.StreamCallback,
    ) : ChannelClient.StreamCallback {

        @Volatile private var failed = false
        @Volatile private var done = false
        /** 是否已经向界面输出过正文/思考增量（14.7.1：用于禁止中途换号重试） */
        @Volatile var emitted = false

        override fun onContentDelta(delta: String) {
            if (!failed) {
                if (delta.isNotEmpty()) emitted = true
                inner.onContentDelta(delta)
            }
        }

        override fun onReasoningDelta(delta: String) {
            if (!failed) {
                if (delta.isNotEmpty()) emitted = true
                inner.onReasoningDelta(delta)
            }
        }

        override fun onUsage(prompt: Int, completion: Int, cached: Int) {
            if (!failed) inner.onUsage(prompt, completion, cached)
        }

        override fun onDone() {
            if (failed || done) return
            done = true
            inner.onDone()
        }

        override fun onError(message: String, cause: Throwable?) = fail(message)

        fun fail(message: String) {
            if (failed || done) return
            failed = true
            inner.onError(message, null)
        }
    }

    /**
     * 从凭据里取推理域名（13.4）。
     *
     * CodeBuddy 这类渠道的 API 域名是**登录时下发**的，
     * 存在凭据 JSON 的 `domain` 字段里，形态可能是
     * `https://xxx` 或裸域名 `xxx.com`。
     *
     * 空串表示取不到 —— 调用方会继续回落到 `spec.baseUrl`。
     */
    private fun credDomain(spec: ChannelSpec, stored: String): String {
        val raw = runCatching { org.json.JSONObject(stored) }.getOrNull()
            ?.optString("domain", "")
            ?.trim()
            .orEmpty()
        if (raw.isBlank()) return ""
        // 裸域名补 https；已经带 scheme 的原样用
        return if (raw.startsWith("http://") || raw.startsWith("https://")) raw
        else "https://$raw"
    }
}
