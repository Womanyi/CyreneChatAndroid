package chat.api.manyi.com.core.auth

import android.util.Log
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

/**
 * 第二批渠道的登录：Gemini / ZCode / Qoder
 *
 * 全部端点逐项对照 dsh-our-free-model（OFM）的真实实现取值。
 *
 * ## 一个重要更正
 *
 * 我之前把 ZCode 判为「必须内嵌浏览器 + 验证码对抗，最易失效」，
 * 这是**错的**。OFM 里 ZCode 走的是**纯 HTTP 的 CLI OAuth**：
 * 初始化拿授权页 → 用户在浏览器登录 → 轮询取回 JWT。
 * 根本不需要内嵌浏览器，也不需要碰验证码。
 *
 * 同理 Gemini 也能用回环监听（它的 redirect 就是 localhost）。
 *
 * 所以这一批的难度比我先前估的低得多。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object ChannelLogin2 {

    fun session(spec: ChannelSpec, appVersion: String): LoginSession = when (spec.id) {
        "gemini" -> GeminiAuth()
        "zcode" -> ZCodeAuth(appVersion)
        "qoder", "qodercn" -> QoderAuth(spec, appVersion)
        "trae" -> TraeAuth(appVersion)
        else -> throw ChannelException("${spec.displayName} 的登录流程尚未接入")
    }

    /**
     * 该渠道是否需要用户手动粘贴。
     *
     * TRAE 已改为回环回调，不再需要粘贴 —— 这里返回 false，
     * 界面就不会显示那个输入框。（保留 [TraeAuth.submit] 作为兜底路径，
     * 但正常流程走不到。）
     */
    fun needsManualSubmit(spec: ChannelSpec): Boolean = false
}

// ================= Gemini：回环 + PKCE =================

/**
 * Gemini Code Assist 登录。
 *
 * 流程（对照 OFM 的 gemini-oauth）：
 *   1. 起 127.0.0.1 监听
 *   2. 拼 Google OAuth 授权页（带 PKCE 的 code_challenge）
 *   3. 用户授权后回跳到本机，收到 code
 *   4. POST oauth2.googleapis.com/token 换 access_token
 *   5. GET userinfo 取邮箱作为显示名
 *
 * 全自动，用户只需在浏览器点同意。
 */
class GeminiAuth : LoginSession {

    private val server = LoopbackServer()
    private val verifier: String = randomString(64)
    private var started = false

    @Volatile private var code: String = ""
    @Volatile private var error: String = ""

    override val loginUrl: String
        get() {
            ensureServer()
            val redirect = "http://localhost:${server.port}/oauth-callback"
            val challenge = base64Url(sha256(verifier))
            return "https://accounts.google.com/o/oauth2/v2/auth" +
                    "?client_id=${ChannelClient.enc(CLIENT_ID)}" +
                    "&redirect_uri=${ChannelClient.enc(redirect)}" +
                    "&response_type=code" +
                    "&scope=${ChannelClient.enc(SCOPES)}" +
                    "&code_challenge=$challenge" +
                    "&code_challenge_method=S256" +
                    "&access_type=offline" +
                    "&prompt=consent" +
                    "&include_granted_scopes=true"
        }

    override val instruction: String
        get() = "浏览器会打开 Google 授权页，同意后自动返回"

    /** 启动监听（loginUrl 与 poll 都会调，用 started 保证只启动一次） */
    private fun ensureServer() {
        if (started) return
        server.start { params ->
            code = params["code"] ?: ""
            error = params["error"] ?: ""
        }
        started = true
    }

    override fun poll(): LoginResult? {
        ensureServer()
        if (error.isNotBlank()) throw ChannelException("授权被拒绝：$error")
        if (code.isBlank()) return null

        val redirect = "http://localhost:${server.port}/oauth-callback"
        val resp = ChannelHttp.postForm(
            "https://oauth2.googleapis.com/token",
            mapOf(
                "client_id" to CLIENT_ID,
                "code" to code,
                "code_verifier" to verifier,
                "grant_type" to "authorization_code",
                "redirect_uri" to redirect,
            ),
        )

        val access = resp.optString("access_token", "")
        if (access.isBlank()) {
            throw ChannelException("换取令牌失败：${resp.optString("error_description", "未知原因")}")
        }

        // 取邮箱作为显示名（取不到不影响使用）
        val nickname = runCatching {
            val info = ChannelHttp.get(
                "https://www.googleapis.com/oauth2/v2/userinfo",
                mapOf("Authorization" to "Bearer $access"),
            )
            info.optString("email", "")
        }.getOrDefault("")

        val normalized = JSONObject().apply {
            put("access_token", access)
            resp.optString("refresh_token").takeIf { it.isNotBlank() }
                ?.let { put("refresh_token", it) }
            resp.optLong("expires_in", 0L).takeIf { it > 0 }?.let { put("expires_in", it) }
            if (nickname.isNotBlank()) put("nickname", nickname)
        }

        close()
        return LoginResult(
            secret = normalized.toString(),
            nickname = nickname,
            expiresAt = System.currentTimeMillis() +
                    (resp.optLong("expires_in", 0L) * 1000).coerceAtLeast(0L),
            refreshable = normalized.optString("refresh_token").isNotBlank(),
        )
    }

    override fun close() = server.stop()

    private companion object {
        /** Google Cloud Code Assist 的公开 client id */
        const val CLIENT_ID =
            "1071006060591-tmhssin2h21lcre235vtolojh4g403ep.apps.googleusercontent.com"

        const val SCOPES = "openid " +
                "https://www.googleapis.com/auth/cloud-platform " +
                "https://www.googleapis.com/auth/userinfo.email " +
                "https://www.googleapis.com/auth/userinfo.profile " +
                "https://www.googleapis.com/auth/cclog " +
                "https://www.googleapis.com/auth/experimentsandconfigs"

        fun randomString(n: Int): String {
            val bytes = ByteArray(n)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") {
                "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"[
                    (it.toInt() and 0xFF) % 66
                ].toString()
            }
        }

        fun sha256(s: String): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))

        fun base64Url(bytes: ByteArray): String =
            android.util.Base64.encodeToString(
                bytes,
                android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or
                        android.util.Base64.NO_PADDING
            )
    }
}

// ================= ZCode：CLI OAuth（纯 HTTP）=================

/**
 * ZCode 登录。
 *
 * 流程（对照 OFM 的 zcode-login）：
 *   1. POST /api/v1/oauth/cli/init
 *      带一个**自己生成的会话密钥**作 Bearer（官方就这么做，
 *      不是用户凭据），body 只要 {"provider":"bigmodel"}
 *   2. 响应给出 flow_id 与 authorize_url
 *   3. 打开 authorize_url，用户在浏览器登录授权
 *   4. 轮询 /api/v1/oauth/cli/poll/{flowId}
 *      status=pending 继续等，status=ready 拿到 token
 *
 * 无需内嵌浏览器、无需碰验证码。
 */
class ZCodeAuth(private val appVersion: String) : LoginSession {

    private var flowId: String = ""
    private var authorizeUrl: String = ""
    private var pollToken: String = ""
    private var intervalSec: Int = 2
    private val flowSecret: String = randomHex(32)

    override val loginUrl: String
        get() {
            if (flowId.isBlank()) initFlow()
            return authorizeUrl
        }

    override val instruction: String
        get() = if (authorizeUrl.isBlank()) {
            "正在申请授权…"
        } else {
            "浏览器会打开智谱授权页，登录同意后自动返回"
        }

    /** 初始化授权流程 */
    private fun initFlow() {
        val resp = ChannelHttp.postJson(
            "https://zcode.z.ai/api/v1/oauth/cli/init",
            JSONObject().put("provider", "bigmodel"),
            mapOf(
                "Authorization" to "Bearer $flowSecret",
                "User-Agent" to "ZCode/$appVersion",
                "HTTP-Referer" to "https://zcode.z.ai",
                "X-ZCode-App-Version" to appVersion,
                "X-Platform" to "win32",
            ),
        )

        val data = resp.optJSONObject("data") ?: resp
        flowId = data.optString("flow_id", "")
        authorizeUrl = data.optString("authorize_url", "")
        pollToken = data.optString("poll_token", "")
        intervalSec = data.optInt("poll_interval_sec", 2).coerceAtLeast(1)

        if (flowId.isBlank()) {
            throw ChannelException("授权初始化失败：${resp.optString("message", "响应缺少 flow_id")}")
        }
        if (!authorizeUrl.startsWith("https://")) {
            throw ChannelException("授权初始化响应缺少合法的 authorize_url")
        }
    }

    override fun poll(): LoginResult? {
        if (flowId.isBlank()) {
            initFlow()
            return null
        }

        // 【关键】轮询必须用 **flowSecret** 作 Bearer，不是 poll_token。
        //
        // 之前写成 `Bearer pollToken`，而上游校验的是初始化时那个
        // 自生成的会话密钥。用错凭据的结果是：状态永远停在 pending，
        // 或者干脆被判非法 —— 即使授权页那边已经点了同意。
        val headers = mutableMapOf(
            "Authorization" to "Bearer $flowSecret",
            "User-Agent" to "ZCode/$appVersion",
            "HTTP-Referer" to "https://zcode.z.ai",
            "X-ZCode-App-Version" to appVersion,
        )

        val resp = runCatching {
            ChannelHttp.get(
                "https://zcode.z.ai/api/v1/oauth/cli/poll/${ChannelClient.enc(flowId)}",
                headers,
            )
        }.getOrNull() ?: return null

        // 上游把状态包在 data 里，顶层只有 code
        val bizCode = resp.optInt("code", 0)
        val data = resp.optJSONObject("data")
        if (bizCode != 0 || data == null) return null

        return when (data.optString("status")) {
            "pending" -> null
            "failed" -> throw ChannelException("用户拒绝了授权或授权失败")
            "ready" -> handleReady(data)
            else -> null
        }
    }

    /**
     * 解析 ready 状态的响应。
     *
     * 真实结构（对照 OFM 的 `pollZcodeLogin`）：
     * ```json
     * { "code": 0, "data": {
     *     "status": "ready",
     *     "token": "<zcode_jwt>",
     *     "user": { "user_id": "...", "name": "..." },
     *     "zai":      { "access_token": "..." },
     *     "bigmodel": { "access_token": "...", "refresh_token": "..." }
     * }}
     * ```
     *
     * ⚠️ 三个坑：
     *   ① token 在 `data.token`，不是 `zcode_jwt`
     *   ② `user_id` 在 **`data.user.user_id`**，顶层没有
     *   ③ 推理用的是 `zai` / `bigmodel` 里的第三方 access_token，
     *      **不是** zcode_jwt —— 之前把它当 access_token 存，
     *      所以就算登录成功，一说话也是 401
     */
    private fun handleReady(data: JSONObject): LoginResult {
        val jwt = data.optString("token", "")
        if (jwt.isBlank()) {
            throw ChannelException(
                "授权完成但响应里没有 token 字段（可能上游结构变了）"
            )
        }

        val user = data.optJSONObject("user")
        val userId = user?.optString("user_id", "")
            ?.takeIf { it.isNotBlank() }
            ?: user?.optString("id", "")?.takeIf { it.isNotBlank() }
        if (userId.isNullOrBlank()) {
            throw ChannelException("授权完成但响应里没有 user_id（可能上游结构变了）")
        }

        fun pickToken(block: JSONObject?): String? =
            block?.optString("access_token", "")?.takeIf { it.isNotBlank() }
                ?: block?.optString("accessToken", "")?.takeIf { it.isNotBlank() }

        val bigmodelToken = pickToken(data.optJSONObject("bigmodel"))
        val zaiToken = pickToken(data.optJSONObject("zai"))
        // 国内用户通常落在 bigmodel，海外落在 zai；两个都留，推理时按需取
        val inferToken = bigmodelToken ?: zaiToken
        if (inferToken.isNullOrBlank()) {
            throw ChannelException(
                "授权完成但没有拿到第三方 access_token（data.zai 与 data.bigmodel 都为空）"
            )
        }

        val refresh = data.optJSONObject("bigmodel")?.optString("refresh_token", "")
            ?.takeIf { it.isNotBlank() }
            ?: data.optJSONObject("bigmodel")?.optString("refreshToken", "")
                ?.takeIf { it.isNotBlank() }
            ?: data.optJSONObject("zai")?.optString("refresh_token", "")
                ?.takeIf { it.isNotBlank() }
            ?: data.optJSONObject("zai")?.optString("refreshToken", "")
                ?.takeIf { it.isNotBlank() }

        val displayName = user.optString("name", "")
            .takeIf { it.isNotBlank() }
            ?: user.optString("email", "").takeIf { it.isNotBlank() }
            ?: userId

        val normalized = JSONObject().apply {
            // 推理走的是这个（ChannelClient 的 authHeaders 读 access_token）
            put("access_token", inferToken)
            put("zcode_jwt", jwt)
            put("user_id", userId)
            put("nickname", displayName)
            if (!refresh.isNullOrBlank()) put("refresh_token", refresh)
            if (!bigmodelToken.isNullOrBlank()) put("bigmodel_access_token", bigmodelToken)
            if (!zaiToken.isNullOrBlank()) put("zai_access_token", zaiToken)
            // 推理需要稳定的 device_mid
            put("device_mid", UUID.randomUUID().toString())
            put("app_version", appVersion)
        }

        return LoginResult(
            secret = normalized.toString(),
            nickname = displayName,
            expiresAt = ChannelCredentials.jwtExpiresAtMs(jwt),
            refreshable = !refresh.isNullOrBlank(),
        )
    }

    private fun randomHex(n: Int): String {
        val bytes = ByteArray(n)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

// ================= Qoder：PKCE 设备码 =================

/**
 * Qoder 登录（PKCE 设备码）。
 *
 * 逐项对照 dsh-our-free-model（OFM）的 `qoder-oauth.ts`。
 *
 * ## 之前的实现为什么必失败
 *
 * 旧代码调的是 `https://qoder.com/api/v1/device/authorize`，
 * 用 `client_id` + `scope` 换设备码 —— **这个端点不存在**，
 * 所以永远只得到「申请设备码失败：未知原因」。
 *
 * ## 真实流程
 *
 * 它其实是 **OAuth PKCE**，只是把「设备码」换成了「直接开授权页」：
 *
 *   1. 本地生成 code_verifier，算 S256 challenge；
 *      再生成 nonce 与 machine_id
 *   2. 授权页：
 *      `https://qoder.com/device/selectAccounts
 *        ?challenge=..&challenge_method=S256&nonce=..&machine_id=..&client_id=..`
 *   3. 用户在浏览器登录并选择账号
 *   4. 轮询：
 *      `https://openapi.qoder.sh/api/v1/deviceToken/poll
 *        ?nonce=..&verifier=..&challenge_method=S256`
 *      404 表示「还没授权」（**正常态，继续轮询**），
 *      200 且带 token 才算成功
 *
 * 全程不需要回调端口，也不需要粘贴。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class QoderAuth(
    private val spec: ChannelSpec,
    @Suppress("unused") private val appVersion: String,
) : LoginSession {

    private companion object {
        /** 国际版默认值（CN 版会按 spec 覆盖，见下方 [authBase] 等） */
        const val INTL_AUTH_BASE = "https://qoder.com"
        const val INTL_OPENAPI_BASE = "https://openapi.qoder.sh"
        const val INTL_CLIENT_ID = "e883ade2-e6e3-4d6d-adf7-f92ceff5fdcb"

        const val DEVICE_SELECT_PATH = "/device/selectAccounts"
        const val POLL_PATH = "/api/v1/deviceToken/poll"

        /**
         * CN 版的三个身份取值（OFM 3.0 从 CN asar 的 `environments.prod` 提取）。
         *
         * ⚠️ `clientId` 与国际版**完全不同** —— 用错的症状是
         * 「授权页能打开、点授权后报参数无效」，光看入口是查不出来的。
         */
        const val CN_AUTH_BASE = "https://qoder.cn"
        const val CN_OPENAPI_BASE = "https://openapi.qoder.com.cn"
        const val CN_CLIENT_ID = "732aef47-9cf2-46a2-95fe-4cebb5d0d1fa"
    }

    /**
     * 按渠道分流：中国版必须用 qoder.cn 自己的登录入口与 clientId。
     *
     * 以前这里全部写死国际版常量，CN 账号会拿着国际版 clientId 去
     * qoder.com 授权 —— 授权看似成功，换回来的 token 却是国际版的，
     * 之后每次推理都 400。这就是「Qoder 中国版用了国际版登录接口」。
     */
    private val isCn: Boolean get() = spec.id == "qodercn"

    private val authBase: String get() = if (isCn) CN_AUTH_BASE else INTL_AUTH_BASE
    private val openApiBase: String get() = if (isCn) CN_OPENAPI_BASE else INTL_OPENAPI_BASE
    private val clientId: String get() = if (isCn) CN_CLIENT_ID else INTL_CLIENT_ID

    /** PKCE 的 code_verifier（43~128 字符的 URL 安全串） */
    private val verifier: String = buildVerifier()

    /** S256 challenge = base64url(sha256(verifier)) */
    private val challenge: String = buildChallenge(verifier)

    private val nonce: String = UUID.randomUUID().toString()
    private val machineId: String = UUID.randomUUID().toString()

    override val loginUrl: String
        get() = buildString {
            append(authBase).append(DEVICE_SELECT_PATH)
            append("?challenge=").append(ClientEnc.enc(challenge))
            append("&challenge_method=S256")
            append("&nonce=").append(ClientEnc.enc(nonce))
            append("&machine_id=").append(ClientEnc.enc(machineId))
            append("&client_id=").append(ClientEnc.enc(clientId))
        }

    override val instruction: String
        get() = "浏览器会打开 Qoder 授权页，登录并选择账号后会自动完成"

    override fun poll(): LoginResult? {
        val url = buildString {
            append(openApiBase).append(POLL_PATH)
            append("?nonce=").append(ClientEnc.enc(nonce))
            append("&verifier=").append(ClientEnc.enc(verifier))
            append("&challenge_method=S256")
        }

        val resp = runCatching {
            ChannelHttp.get(url, mapOf("Accept" to "application/json"))
        }.getOrNull() ?: return null

        val token = pickToken(resp) ?: return null

        val refresh = resp.optString("refresh_token", resp.optString("refreshToken", ""))
        val expiresAt = pickExpiry(resp)
        val uid = resp.optString("user_id", resp.optString("userId", ""))
        val userName = resp.optString("user_name", resp.optString("userName", ""))

        val normalized = JSONObject().apply {
            // Qoder 推理时用的是 security_oauth_token 这个字段名
            put("security_oauth_token", token)
            put("access_token", token)
            if (refresh.isNotBlank()) put("refresh_token", refresh)
            if (expiresAt > 0) put("expire_time", expiresAt)
            put("machine_id", machineId)
            if (uid.isNotBlank()) put("uid", uid)
            if (userName.isNotBlank()) put("nickname", userName)
        }

        return LoginResult(
            secret = normalized.toString(),
            nickname = userName,
            expiresAt = expiresAt,
            refreshable = refresh.isNotBlank(),
        )
    }

    /** 上游可能把 token 放在 data 里，也可能直接放顶层 */
    private fun pickToken(resp: JSONObject): String? {
        val candidates = listOf(
            resp.optString("token"),
            resp.optString("device_token"),
            resp.optString("access_token"),
            resp.optJSONObject("data")?.optString("token").orEmpty(),
            resp.optJSONObject("data")?.optString("access_token").orEmpty(),
        )
        return candidates.firstOrNull { it.isNotBlank() }
    }

    /** 过期时间：可能是秒、毫秒，或 ISO 串 */
    private fun pickExpiry(resp: JSONObject): Long {
        val data = resp.optJSONObject("data") ?: resp
        val raw = data.opt("expires_at") ?: return 0L
        return when (raw) {
            is Number -> {
                val v = raw.toLong()
                if (v > 1_000_000_000_000L) v else v * 1000
            }
            is String -> {
                val n = raw.toLongOrNull()
                if (n != null) {
                    if (n > 1_000_000_000_000L) n else n * 1000
                } else {
                    runCatching {
                        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
                            .parse(raw)?.time ?: 0L
                    }.getOrDefault(0L)
                }
            }
            else -> 0L
        }
    }

    private fun buildVerifier(): String {
        val bytes = ByteArray(32)
        java.security.SecureRandom().nextBytes(bytes)
        return android.util.Base64.encodeToString(
            bytes,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or
                    android.util.Base64.NO_PADDING,
        )
    }

    private fun buildChallenge(verifier: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        return android.util.Base64.encodeToString(
            digest,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or
                    android.util.Base64.NO_PADDING,
        )
    }
}

/** 简单的 URL 编码转发（HTTP 工具在另一个文件里） */
private object ClientEnc {
    fun enc(s: String): String = ChannelClient.enc(s)
}

// ================= TRAE：回环回调自动接收（不再手动粘贴）=================

/**
 * TRAE 登录。
 *
 * 早先判断是「没有公开的授权页，只能粘贴」—— 这是错的。
 * OFM 的 `trae-oauth.ts` 用的是**回环回调**，和 LobsterAI 同一套思路：
 *
 *   1. 起 127.0.0.1 随机端口
 *   2. 打开 `https://www.trae.cn/authorization?...&auth_callback_url=http://127.0.0.1:PORT/callback`
 *   3. 用户登录后，浏览器跳回本机，query 里直接带
 *      `userInfo`（JSON：UserID / ScreenName / TenantID）
 *      与 `userJwt`（JSON：Token / RefreshToken）
 *   4. 有 refreshToken 还要 POST 一次 `oauth/ExchangeToken` 换成 accessToken
 *
 * 所以**用户全程只需在浏览器点同意**，不用复制粘贴任何东西。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class TraeAuth(@Suppress("unused") private val appVersion: String) : LoginSession {

    private val server = LoopbackServer()

    @Volatile private var callbackParams: Map<String, String>? = null
    @Volatile private var errorMsg: String = ""

    private var started = false
    private var machineId: String = ""

    /** 与 OFM 的 trae-product 常量一致 */
    private companion object {
        const val CLIENT_ID = "en1oxy7wnw8j9n"
        const val PLUGIN_VERSION = "2.3.62834"
        const val IDE_VERSION = "0.1.52"
        const val CONSOLE_HOST = "https://www.trae.cn"
        const val OAUTH_HOST = "https://api.trae.com.cn"
        const val EXCHANGE_PATH = "/cloudide/api/v3/trae/oauth/ExchangeToken"
        const val USER_INFO_PATH = "/cloudide/api/v3/trae/GetUserInfo"
    }

    override val loginUrl: String
        get() {
            if (!started) {
                server.start { params ->
                    val err = params["error"] ?: params["error_description"]
                    if (!err.isNullOrBlank()) {
                        errorMsg = err
                    } else {
                        callbackParams = params
                    }
                }
                started = true
            }
            machineId = android.provider.Settings.Secure.getString(
                chat.api.manyi.com.App.instance.contentResolver,
                android.provider.Settings.Secure.ANDROID_ID,
            ).orEmpty().ifBlank { UUID.randomUUID().toString() }

            val deviceId = machineId.take(32)
            val trace = (machineId + deviceId).let {
                if (it.length >= 16) it.takeLast(16) else it.padStart(16, '0')
            }
            // 回调路径必须是 /authorize，不是 /callback。
            //
            // 上游的登录页会按 `auth_callback_url` 的路径做校验/拼接，
            // 用错路径会让页面里的登录流程直接走到「登录失败 / 网络错误」，
            // 而那只是**页面内的 JS 报错**，页框本身仍是 200 ——
            // 表现出来就是「授权页能打开，但里面说登录失败」。
            val callback = "http://127.0.0.1:${server.port}/authorize"

            val query = listOf(
                "login_version" to "1",
                "auth_from" to "solo",
                "login_channel" to "native_ide",
                "plugin_version" to PLUGIN_VERSION,
                "auth_type" to "local",
                "client_id" to CLIENT_ID,
                "redirect" to "0",
                "login_trace_id" to trace,
                "auth_callback_url" to callback,
                "machine_id" to machineId,
                "device_id" to deviceId,
                "x_device_id" to deviceId,
                "x_machine_id" to machineId,
                "x_device_brand" to "PC",
                "x_device_type" to "PC",
                "x_os_version" to "1.0",
                "x_app_version" to IDE_VERSION,
                "x_app_type" to "stable",
            ).joinToString("&") { (k, v) -> "$k=${ChannelClient.enc(v)}" }

            return "$CONSOLE_HOST/authorization?$query"
        }

    override val instruction: String
        get() = "浏览器会打开 TRAE 授权页，登录并同意后会自动返回，无需粘贴"

    override fun poll(): LoginResult? {
        if (!started) loginUrl.let { }

        if (errorMsg.isNotBlank()) throw ChannelException("TRAE 授权失败：$errorMsg")

        val params = callbackParams ?: return null
        callbackParams = null

        // userInfo / userJwt 可能是 JSON，也可能是 URL 编码过的 JSON
        val userInfo = parseJsonParam(params["userInfo"])
        val userJwt = parseJsonParam(params["userJwt"])

        var refreshToken = params["refreshToken"].orEmpty()
        if (refreshToken.isBlank()) refreshToken = userJwt?.optString("RefreshToken").orEmpty()

        val uid = userInfo?.optString("UserID").orEmpty()
        val nickname = userInfo?.optString("ScreenName").orEmpty()
        val jwtToken = userJwt?.optString("Token").orEmpty()

        // 有 refreshToken 走一次换取，否则直接用回调里的 Token
        val exchanged = if (refreshToken.isNotBlank()) exchangeToken(refreshToken) else null
        val accessToken = exchanged?.accessToken?.ifBlank { jwtToken } ?: jwtToken
        if (accessToken.isBlank()) {
            throw ChannelException("TRAE 回调里没有可用的令牌，请重试")
        }
        // ExchangeToken 会顺带轮换 refresh_token，新值不为空时以新的为准
        val finalRefresh = exchanged?.refreshToken?.ifBlank { refreshToken } ?: refreshToken

        // GetUserInfo 拿脱敏手机号/邮箱：ScreenName 是服务端默认名，
        // 多账号时区分不出来，靠手机号才能认准（对齐 OFM）
        val contact = TraeUserInfo.fetch(accessToken)

        val normalized = JSONObject().apply {
            put("access_token", accessToken)
            if (finalRefresh.isNotBlank()) put("refresh_token", finalRefresh)
            if (uid.isNotBlank()) put("uid", uid)
            if (nickname.isNotBlank()) put("nickname", nickname)
            userInfo?.optString("TenantID")?.takeIf { it.isNotBlank() }
                ?.let { put("enterprise_id", it) }
            put("machine_id", machineId)
            if (contact != null) {
                if (contact.phone.isNotBlank()) put("phone", contact.phone)
                if (contact.email.isNotBlank()) put("email", contact.email)
            }
        }

        val displayName = TraeUserInfo.displayNickname(normalized.toString(), fallbackId = uid)

        return LoginResult(
            secret = normalized.toString(),
            nickname = displayName,
            // 优先用换票响应下发的过期信息，其次 JWT exp
            // （与 OFM 的 buildTraeCredential 口径一致）
            expiresAt = computeExpiresAt(exchanged, accessToken),
            refreshable = finalRefresh.isNotBlank(),
        )
    }

    /** ExchangeToken 换票结果（含上游下发的过期信息） */
    private data class ExchangeResult(
        val accessToken: String,
        val refreshToken: String,
        val tokenExpireAt: Long,
        val tokenExpireDuration: Long,
    )

    /** 用 refreshToken 换 accessToken（同时会轮换 refreshToken） */
    private fun exchangeToken(refreshToken: String): ExchangeResult? = runCatching {
        val resp = ChannelHttp.postJson(
            OAUTH_HOST + EXCHANGE_PATH,
            JSONObject().apply {
                put("ClientID", CLIENT_ID)
                put("RefreshToken", refreshToken)
                put("ClientSecret", "-")
                put("UserID", "")
            },
            mapOf(
                "Content-Type" to "application/json",
                "User-Agent" to "Trae/0.1.52",
            ),
        )
        val data = resp.optJSONObject("Result")
            ?: resp.optJSONObject("result")
            ?: resp.optJSONObject("data")
            ?: resp
        val token = listOf("Token", "token", "accessToken", "access_token")
            .firstNotNullOfOrNull { k -> data.optString(k, "").takeIf { it.isNotBlank() } }
            ?: return@runCatching null
        val refresh = listOf("RefreshToken", "refreshToken", "refresh_token")
            .firstNotNullOfOrNull { k -> data.optString(k, "").takeIf { it.isNotBlank() } }
            ?: ""
        ExchangeResult(
            accessToken = token,
            refreshToken = refresh,
            tokenExpireAt = data.optLong("TokenExpireAt", 0L),
            tokenExpireDuration = data.optLong("TokenExpireDuration", 0L),
        )
    }.getOrNull()

    /**
     * 计算凭据过期时间。
     *
     * 口径与 OFM 的 `applyTraeRefresh` 一致：
     *   ① TokenExpireAt（>1e12 视为毫秒，否则秒）
     *   ② TokenExpireDuration（相对时长，换算成 now + 时长）
     *   ③ 都没有则回落到 JWT 的 exp
     */
    private fun computeExpiresAt(ex: ExchangeResult?, accessToken: String): Long {
        val expireAt = ex?.tokenExpireAt ?: 0L
        val expireDur = ex?.tokenExpireDuration ?: 0L
        return when {
            expireAt > 1_000_000_000_000L -> expireAt
            expireAt > 0L -> expireAt * 1000
            expireDur > 0L -> System.currentTimeMillis() + expireDur * 1000
            else -> ChannelCredentials.jwtExpiresAtMs(accessToken)
        }
    }

    /** 解析「可能是 JSON、也可能是 URL 编码 JSON」的参数 */
    private fun parseJsonParam(raw: String?): JSONObject? {
        if (raw.isNullOrBlank()) return null
        val candidates = mutableListOf(raw)
        runCatching {
            val unescaped = java.net.URLDecoder.decode(raw, "UTF-8")
            if (unescaped != raw) candidates.add(unescaped)
        }
        for (c in candidates) {
            runCatching { return JSONObject(c) }
        }
        return null
    }

    /** 兜底：仍允许手动粘贴（极少数情况下回调拿不到） */
    fun submit(input: String): LoginResult {
        val raw = input.trim()
        if (raw.isBlank()) throw ChannelException("请先粘贴凭据")

        val normalized = if (raw.startsWith("{")) {
            val parsed = ChannelCredentials.parse("trae", raw)
                ?: throw ChannelException("这段 JSON 里没有可用的令牌")
            JSONObject(raw).apply {
                if (!has("access_token")) put("access_token", parsed.accessToken)
            }
        } else {
            JSONObject().put("access_token", raw)
        }

        val token = normalized.optString("access_token", "")
        if (token.length < 8) throw ChannelException("看起来不像是有效的令牌")

        return LoginResult(
            secret = normalized.toString(),
            nickname = normalized.optString("nickname", ""),
            expiresAt = ChannelCredentials.jwtExpiresAtMs(token),
            refreshable = normalized.optString("refresh_token").isNotBlank(),
        )
    }
}
