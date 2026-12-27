package chat.api.manyi.com.core.auth

import android.util.Log
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

/**
 * 五个可靠渠道的登录实现
 *
 * 端点与参数**逐项对照 dsh-our-free-model（OFM）的真实实现**取值，
 * 不做猜测 —— 之前凭直觉写的地址实测返回 404，白跑一遍。
 *
 * ## 三种登录形态
 *
 *   ① 回环监听（LobsterAI）
 *      起一个 127.0.0.1 的监听端口，把端口号写进 redirect_uri，
 *      浏览器授权后直接跳到本机，应用当场收到 code 换 token。
 *      **用户全程只需在浏览器点同意，不用复制粘贴。**
 *
 *   ② 设备码（Cline / MiniMax）
 *      拿一个短码 + 验证地址，用户在浏览器输入即可。
 *
 *   ③ 扫码轮询（Loomy / Raccoon）
 *      展示二维码，后台轮询扫码状态。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object ChannelLogin {

    /**
     * 创建登录会话。
     *
     * 全部 11 个渠道的统一入口：第一批（回环/设备码/扫码）在这里，
     * 第二批（Gemini/ZCode/Qoder/TRAE）转给 [ChannelLogin2]。
     *
     * 分两个文件是因为后者涉及 PKCE、CLI OAuth 等更长的流程，
     * 塞在一个文件里会很难读；但对调用方只暴露这一个方法。
     */
    fun session(spec: ChannelSpec, appVersion: String): LoginSession = when (spec.id) {
        "lobsterai" -> LobsterAiAuth(appVersion)
        "cline" -> ClineAuth(appVersion)
        "minimax" -> MiniMaxAuth(appVersion, intl = false)
        // 【14.7 新增】MiniMax Code 国际版（OFM 3.2.6 的 minimaxintl）：
        // 账号中心与推理主机都在 .io 节点，协议与国内版完全一致。
        "minimaxintl" -> MiniMaxAuth(appVersion, intl = true)
        "loomy" -> LoomyAuth(appVersion)
        "raccoon" -> RaccoonAuth(appVersion)
        "codebuddy" -> CodeBuddyAuth(appVersion)
        else -> ChannelLogin2.session(spec, appVersion)
    }

    /**
     * 该渠道是否需要用户手动粘贴凭据。
     *
     * 现在**没有任何渠道**需要粘贴了：CodeBuddy 和 TRAE 都已改成
     * 回环回调自动接收。保留这个接口是为了将来真有渠道做不了自动登录时
     * 能有地方表达，而不是每个调用点各判一次。
     */
    fun needsManualSubmit(spec: ChannelSpec): Boolean = false
}

/** 一次登录会话 */
interface LoginSession {
    /** 给用户打开的授权页 */
    val loginUrl: String
    /** 操作提示 */
    val instruction: String
    /** 查询一次结果；仍在等待返回 null */
    fun poll(): LoginResult?
    /** 释放资源（关闭回环端口等） */
    fun close() {}
}

// ================= LobsterAI：回环监听自动接收 =================

/**
 * LobsterAI 登录（完全自动，无需粘贴）。
 *
 * 流程对照 OFM 的 lobsterai-oauth：
 *   1. 起 127.0.0.1 随机端口监听
 *   2. 打开
 *      https://lobsterai.youdao.com/portal#/login
 *        ?source=electron&redirect_uri=http://127.0.0.1:PORT/auth/callback&state=xxx
 *   3. 用户授权后浏览器跳到本机回调，收到 authCode
 *   4. POST https://lobsterai-server.youdao.com/api/auth/exchange
 *      带 authCode + uuid + firstKeyfrom 换 token
 */
class LobsterAiAuth(@Suppress("unused") private val appVersion: String) : LoginSession {

    private val server = LoopbackServer()
    private val uuid: String = UUID.randomUUID().toString()
    private val firstKeyfrom: String = System.currentTimeMillis().toString()
    private val state: String = UUID.randomUUID().toString().replace("-", "")

    /** 收到回调后暂存的授权码 */
    @Volatile private var authCode: String = ""
    @Volatile private var errorMsg: String = ""

    private var started = false

    override val loginUrl: String
        get() {
            if (!started) {
                // 先起监听拿到端口，才能拼出 redirect_uri
                server.start { params ->
                    authCode = params["code"] ?: params["authCode"] ?: ""
                    errorMsg = params["error"] ?: ""
                }
                started = true
            }
            val redirect = "http://127.0.0.1:${server.port}/auth/callback"
            return "https://lobsterai.youdao.com/portal#/login" +
                    "?source=electron" +
                    "&redirect_uri=${ChannelClient.enc(redirect)}" +
                    "&state=$state"
        }

    override val instruction: String
        get() = "浏览器会自动打开有道登录页，登录并同意授权后会自动返回"

    override fun poll(): LoginResult? {
        // 触发监听启动（loginUrl 首次读取时就会起）
        if (!started) loginUrl.let { }

        if (errorMsg.isNotBlank()) {
            throw ChannelException("授权被拒绝或失败：$errorMsg")
        }
        if (authCode.isBlank()) return null

        // 拿 code 换 token
        val body = JSONObject().apply {
            put("authCode", authCode)
            put("firstKeyfrom", firstKeyfrom)
            put("latestKeyfrom", System.currentTimeMillis().toString())
            put("uuid", uuid)
            put("version", appVersion)
        }

        val resp = ChannelHttp.postJson(
            "https://lobsterai-server.youdao.com/api/auth/exchange",
            body,
            mapOf("User-Agent" to "LobsterAI/$appVersion"),
        )

        // 响应是 {code, message, data:{accessToken, refreshToken, ...}} 的信封
        val data = resp.optJSONObject("data")
            ?: throw ChannelException(resp.optString("message", "换取令牌失败"))

        // 字段名是驼峰，转成我们统一的下划线结构再交给凭据解析
        val normalized = JSONObject().apply {
            put("access_token", data.optString("accessToken", ""))
            put("refresh_token", data.optString("refreshToken", ""))
            data.optString("expiresAt").takeIf { it.isNotBlank() }?.let { put("expires_at", it) }
            data.optString("nickname").takeIf { it.isNotBlank() }?.let { put("nickname", it) }
            data.optString("userId").takeIf { it.isNotBlank() }?.let { put("user_id", it) }
            // 续期需要这几个字段，一并存进凭据
            put("uuid", uuid)
            put("first_keyfrom", firstKeyfrom)
        }

        if (normalized.optString("access_token").isBlank()) {
            throw ChannelException("换取令牌失败：响应里没有 accessToken")
        }

        close()
        return LoginResult(
            secret = normalized.toString(),
            nickname = normalized.optString("nickname", ""),
            expiresAt = ChannelCredentials.parse("lobsterai", normalized.toString())?.expiresAt ?: 0L,
            refreshable = normalized.optString("refresh_token").isNotBlank(),
        )
    }

    override fun close() {
        server.stop()
    }
}

// ================= Cline：设备码 =================

/**
 * Cline 登录（设备码，WorkOS 提供）。
 *
 * 注意：Cline 用的**不是**浏览器 OAuth，而是 WorkOS 的设备码流程。
 * 这点和我最初的判断不同 —— 设备码反而更适合移动端。
 */
class ClineAuth(@Suppress("unused") private val appVersion: String) : LoginSession {

    private var deviceCode: String = ""
    private var userCode: String = ""
    private var verifyUrl: String = ""

    override val loginUrl: String get() = verifyUrl.ifBlank { "https://app.cline.bot" }

    override val instruction: String
        get() = if (userCode.isBlank()) {
            "正在申请设备码…"
        } else {
            "请打开链接，输入设备码 $userCode 完成授权"
        }

    override fun poll(): LoginResult? {
        if (deviceCode.isBlank()) {
            val resp = ChannelHttp.postForm(
                "https://api.workos.com/user_management/authorize/device",
                mapOf("client_id" to CLIENT_ID),
            )
            deviceCode = resp.optString("device_code", "")
            userCode = resp.optString("user_code", "")
            verifyUrl = resp.optString("verification_uri_complete",
                resp.optString("verification_uri", ""))
            if (deviceCode.isBlank()) {
                throw ChannelException("申请设备码失败：${resp.optString("error_description", "未知原因")}")
            }
            return null
        }

        val resp = ChannelHttp.postForm(
            "https://api.workos.com/user_management/authenticate",
            mapOf(
                "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                "device_code" to deviceCode,
                "client_id" to CLIENT_ID,
            ),
        )

        when (resp.optString("error")) {
            "authorization_pending", "slow_down" -> return null
            "expired_token" -> throw ChannelException("设备码已过期，请重新申请")
            "access_denied" -> throw ChannelException("授权被拒绝")
            "" -> Unit
            else -> throw ChannelException("登录失败：${resp.optString("error_description")}")
        }

        val token = resp.optString("access_token", "")
        if (token.isBlank()) throw ChannelException("登录成功但没有拿到凭据")

        // Cline 的凭据要加 workos: 前缀（OFM 的 tokenPrefix 约定）
        val normalized = JSONObject().apply {
            put("access_token", "workos:$token")
            resp.optString("refresh_token").takeIf { it.isNotBlank() }
                ?.let { put("refresh_token", it) }
            resp.optLong("expires_in", 0L).takeIf { it > 0 }?.let { put("expires_in", it) }
        }

        return LoginResult(
            secret = normalized.toString(),
            nickname = "",
            expiresAt = System.currentTimeMillis() +
                    (resp.optLong("expires_in", 0L) * 1000).coerceAtLeast(0L),
            refreshable = normalized.optString("refresh_token").isNotBlank(),
        )
    }

    private companion object {
        const val CLIENT_ID = "client_01K3A541FN8TA3EPPHTD2325AR"
    }
}

// ================= MiniMax：设备码 =================

/**
 * MiniMax 设备码登录。
 *
 * ⚠️ 端点必须用 **account.minimax.cn**，不是 international 的
 * api.minimaxi.com —— 之前用错域名，浏览器打开的是一个无关页面，
 * 用户根本找不到输码的地方。
 *
 * 参数也逐项对齐 OFM 的 MINIMAX 配置：
 *   client_id = mcode-public
 *   scope     = agent.default
 *
 * ⚠️ 设备码协议的坑：「等待中」是 HTTP 400 +
 * error=authorization_pending，不是 200。
 */
class MiniMaxAuth(
    @Suppress("unused") private val appVersion: String,
    /** true = 国际版（account.minimax.io）；false = 国内版（account.minimax.cn） */
    private val intl: Boolean = false,
) : LoginSession {

    /** 账号中心主机：国内版 account.minimax.cn / 国际版 account.minimax.io */
    private val accountHost: String
        get() = if (intl) "https://account.minimax.io" else "https://account.minimax.cn"

    /** 渠道 id：决定凭据解析与账号归属 */
    private val channelId: String
        get() = if (intl) "minimaxintl" else "minimax"

    private var deviceCode: String = ""
    private var userCode: String = ""
    private var verifyUrl: String = ""

    /**
     * PKCE 的 verifier / challenge。
     *
     * MiniMax 的设备码**强制要求 PKCE S256** —— 不带会直接报
     * `valid S256 PKCE is required`（实测）。
     * verifier 是 32 字节随机数的 base64url，challenge 是它的 SHA-256。
     */
    private val codeVerifier: String = randomBase64Url(32)
    private val codeChallenge: String =
        base64Url(MessageDigest.getInstance("SHA-256")
            .digest(codeVerifier.toByteArray(Charsets.US_ASCII)))

    override val loginUrl: String
        get() = verifyUrl.ifBlank { accountHost }

    override val instruction: String
        get() = if (userCode.isBlank()) {
            "正在申请设备码…"
        } else {
            "请打开链接，输入设备码 $userCode 完成授权"
        }

    override fun poll(): LoginResult? {
        if (deviceCode.isBlank()) {
            val resp = ChannelHttp.postForm(
                "$accountHost$DEVICE_CODE_PATH",
                mapOf(
                    "client_id" to CLIENT_ID,
                    "scope" to SCOPE,
                    // audience 与 PKCE 三项都是必需参数
                    "audience" to AUDIENCE,
                    "code_challenge" to codeChallenge,
                    "code_challenge_method" to "S256",
                ),
            )
            deviceCode = resp.optString("device_code", "")
            userCode = resp.optString("user_code", "")
            val complete = resp.optString("verification_uri_complete", "")
            val plain = resp.optString(
                "verification_uri",
                resp.optString("verification_url", "")
            )
            verifyUrl = when {
                complete.isNotBlank() -> complete
                plain.isNotBlank() && userCode.isNotBlank() ->
                    if (plain.contains("?")) "$plain&user_code=${ChannelClient.enc(userCode)}"
                    else "$plain?user_code=${ChannelClient.enc(userCode)}"
                else -> plain
            }
            if (deviceCode.isBlank()) {
                throw ChannelException(
                    "申请设备码失败：${resp.optString("error_description", resp.optString("error", "未知原因"))}"
                )
            }
            return null
        }

        val resp = ChannelHttp.postForm(
            "$accountHost$TOKEN_PATH",
            mapOf(
                "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                "client_id" to CLIENT_ID,
                "device_code" to deviceCode,
                // 轮询时必须回传 verifier，否则 PKCE 校验不过
                "code_verifier" to codeVerifier,
            ),
        )

        when (resp.optString("error")) {
            "authorization_pending", "slow_down" -> return null
            "expired_token" -> throw ChannelException("设备码已过期，请重新申请")
            "access_denied" -> throw ChannelException("授权被拒绝")
            "" -> Unit
            else -> throw ChannelException(
                "登录失败：${resp.optString("error_description", resp.optString("error"))}"
            )
        }

        val token = resp.optString("access_token", "")
        if (token.isBlank()) throw ChannelException("登录成功但没有拿到凭据")

        val cred = ChannelCredentials.parse(channelId, resp.toString())
        return LoginResult(
            secret = resp.toString(),
            nickname = "",
            expiresAt = cred?.expiresAt ?: 0L,
            refreshable = cred?.refreshable ?: false,
        )
    }

    private companion object {
        const val DEVICE_CODE_PATH = "/oauth2/device/code"
        const val TOKEN_PATH = "/oauth2/token"
        const val CLIENT_ID = "mcode-public"
        const val SCOPE = "agent.default"
        const val AUDIENCE = "agent-backend"

        fun randomBase64Url(bytes: Int): String {
            val buf = ByteArray(bytes)
            SecureRandom().nextBytes(buf)
            return android.util.Base64.encodeToString(
                buf,
                android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or
                        android.util.Base64.NO_PADDING
            )
        }

        fun base64Url(data: ByteArray): String =
            android.util.Base64.encodeToString(
                data,
                android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or
                        android.util.Base64.NO_PADDING
            )
    }
}

// ================= Loomy：微信扫码 =================

// ================= Raccoon：扫码 / 短信 =================

/**
 * Raccoon 登录（微信扫码 + 短信两选一）。
 */
/**
 * Raccoon（商汤小浣熊）登录
 *
 * 整条登录流程放在**应用自托管的网页**里完成，而不是拆到原生界面。
 *
 * ## 为什么必须用网页
 *
 * 短信登录要过**阿里云滑块验证**（`AliyunCaptcha.js`）。它是纯前端组件：
 * 在真浏览器的 DOM + Canvas 里跑，回调给出 `captchaParam` 才能发验证码。
 * 在原生界面里复刻它 = 重写一个滑块 + 对抗风控，不现实。
 *
 * 而 WebView 本身就是浏览器 —— 把官方 SDK 引进来就能用，语义一致。
 *
 * ## 与「直接打开网页」的区别
 *
 * 我们不跳转到小浣熊官网，而是**自己托管一个页面**：
 *   · 二维码由本地 JS 画（不依赖第三方图片服务，也不会 404）
 *   · 短信发送走本地路由，令牌**留在应用里**，不经过浏览器存储
 *   · 验证码成功/失败的状态由应用决定，页面只是外壳
 *
 * 路由：
 *   GET  /qr          登录页（两个 Tab）
 *   GET  /qr.png      二维码图像位置（实际由页面内 JS 画）
 *   POST /sms/send    下发验证码（带 captchaParam）
 *   POST /sms/login   提交验证码换凭据
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class RaccoonAuth(private val appVersion: String) : LoginSession {

    private companion object {
        const val API_BASE = "https://xiaohuanxiong.com"
        const val AUTH = "/api/web/auth/v1"

        const val QR_SUCCESS = "success"
        const val QR_LOGGING = "logging"
        const val QR_CANCELED = "canceled"

        /** 阿里云验证码（OFM raccoon-product.aliyunCaptcha） */
        const val CAPTCHA_SCENE_ID = "1pkmy0x3"
        const val CAPTCHA_PREFIX = "hk1r5l"
        const val CAPTCHA_SDK = "https://o.alicdn.com/captcha-frontend/aliyunCaptcha/AliyunCaptcha.js"
    }

    private var qrCode: String = UUIDCompat.randomHex(16)
    private val pageServer = LoopbackPageServer()

    @Volatile private var pagePort: Int = 0

    /** 登录成功后由路由线程回填，poll() 只负责取走 */
    @Volatile private var finished: LoginResult? = null

    @Volatile private var lastError: String = ""

    override val loginUrl: String
        get() {
            if (pagePort == 0) {
                pagePort = pageServer.start { req -> route(req) }
            }
            return "http://127.0.0.1:$pagePort/qr"
        }

    override val instruction: String
        get() = "扫码或用手机号登录，都在打开的页面里完成，无需复制任何东西"

    override fun close() {
        pageServer.stop()
    }

    /** 本地路由 */
    private fun route(req: LoopbackPageServer.Request): LoopbackPageServer.Response =
        when {
            req.path == "/qr" -> LoopbackPageServer.Response.html(loginPage())

            // 页面自己轮询扫码状态（浏览器不能调跨域接口，必须走本地）
            req.path == "/poll" -> {
                val status = runCatching { pollQrStatus() }
                    .getOrElse { "pending" }
                LoopbackPageServer.Response.json(
                    org.json.JSONObject().put("status", status).toString()
                )
            }

            req.path == "/sms/send" -> {
                val body = org.json.JSONObject(req.body.ifBlank { "{}" })
                val phone = body.optString("phone")
                val captcha = body.optString("captchaParam")
                val r = runCatching { sendSmsWithCaptcha(phone, captcha) }
                r.fold(
                    onSuccess = { json(ok = true, msg = "验证码已发送") },
                    onFailure = { json(ok = false, msg = it.message ?: "发送失败") },
                )
            }

            req.path == "/sms/login" -> {
                val body = org.json.JSONObject(req.body.ifBlank { "{}" })
                val r = runCatching {
                    submitSms(
                        body.optString("phone"),
                        body.optString("smsCode"),
                        // 登录这一步上游也可能校验滑块，把发送时拿到的值带上
                        body.optString("captchaParam", ""),
                    )
                }
                r.fold(
                    onSuccess = { login ->
                        finished = login
                        json(ok = true, msg = "登录成功")
                    },
                    onFailure = { json(ok = false, msg = it.message ?: "登录失败") },
                )
            }

            else -> LoopbackPageServer.Response.html("<html><body>404</body></html>", 404)
        }

    /** 查一次扫码状态，只返回字符串给页面 */
    private fun pollQrStatus(): String {
        val resp = ChannelHttp.postJson(
            "$API_BASE$AUTH/login_with_qrcode_code",
            org.json.JSONObject().put("qrcode_code", qrCode),
            headers(),
        )
        val code = resp.optInt("code", -1)
        val data = resp.optJSONObject("data")
        if (code != 0 || data == null) return "pending"

        val status = data.optString("status", "")
        if (status == QR_SUCCESS) {
            val token = data.optString("access_token", "")
            if (token.isNotBlank()) {
                finished = buildResult(
                    token,
                    data.optString("refresh_token", ""),
                    data.optString("office_identity", ""),
                )
            }
        }
        return status
    }

    private fun json(ok: Boolean, msg: String): LoopbackPageServer.Response =
        LoopbackPageServer.Response.json(
            org.json.JSONObject().put("ok", ok).put("message", msg).toString()
        )

    /**
     * 轮询扫码状态。
     *
     * 短信路径不走这里 —— 它由路由直接回填 [finished]。
     */
    override fun poll(): LoginResult? {
        finished?.let {
            finished = null
            return it
        }

        if (lastError.isNotBlank()) {
            val e = lastError
            lastError = ""
            throw ChannelException(e)
        }

        val resp = runCatching {
            ChannelHttp.postJson(
                "$API_BASE$AUTH/login_with_qrcode_code",
                org.json.JSONObject().put("qrcode_code", qrCode),
                headers(),
            )
        }.getOrNull() ?: return null

        val code = resp.optInt("code", -1)
        val data = resp.optJSONObject("data")
        if (code != 0 || data == null) return null

        return when (data.optString("status", "")) {
            QR_SUCCESS -> {
                val token = data.optString("access_token", "")
                if (token.isBlank()) return null
                buildResult(token, data.optString("refresh_token", ""),
                    data.optString("office_identity", ""))
            }
            QR_CANCELED -> throw ChannelException("已在手机上取消登录")
            QR_LOGGING -> null
            else -> null
        }
    }

    private fun buildResult(token: String, refresh: String, office: String): LoginResult {
        val normalized = org.json.JSONObject().apply {
            put("access_token", token)
            put("token", token)
            if (refresh.isNotBlank()) put("refresh_token", refresh)
            if (office.isNotBlank()) put("office_identity", office)
        }
        return LoginResult(
            secret = normalized.toString(),
            nickname = "",
            expiresAt = ChannelCredentials.jwtExpiresAtMs(token),
            refreshable = refresh.isNotBlank(),
        )
    }

    // ================= 账号接口 =================

    private fun headers(): Map<String, String> = mapOf(
        "User-Agent" to "Raccoon Work/1.0.35 (Windows)",
        "X-Client-Platform" to "desktop-windows",
        "X-Client-Version" to "v1.0.35",
    )

    /** 短信下发（带滑块验证参数） */
    private fun sendSmsWithCaptcha(phone: String, captchaParam: String) {
        if (!Regex("^1[3-9]\\d{9}$").matches(phone)) {
            throw ChannelException("请输入有效的 11 位手机号")
        }
        val resp = ChannelHttp.postJson(
            "$API_BASE$AUTH/send_sms",
            org.json.JSONObject().apply {
                put("captcha_param", captchaParam)
                put("nation_code", "86")
                put("phone", encryptPhone(phone))
            },
            headers(),
        )
        val code = resp.optInt("code", -1)
        if (code == 0) return
        if (code == 100006) throw ChannelException("滑块验证未通过，请重新拖动")
        val msg = resp.optString("message", resp.optString("msg", "")).ifBlank { "下发失败" }
        throw ChannelException(msg)
    }

    /**
     * 短信登录。
     *
     * @param captchaParam 滑块验证参数。上游在登录这一步也可能校验，
     *                     所以把发送验证码时拿到的值一并带上 ——
     *                     不带会被判 `limiter_sms_code_verify_error`。
     */
    fun submitSms(phone: String, smsCode: String, captchaParam: String = ""): LoginResult {
        val resp = ChannelHttp.postJson(
            "$API_BASE$AUTH/login_with_sms",
            org.json.JSONObject().apply {
                put("nation_code", "86")
                put("phone", encryptPhone(phone))
                put("sms_code", smsCode.trim())
                put("captcha_param", captchaParam)
            },
            headers(),
        )
        val code = resp.optInt("code", -1)
        if (code != 0) {
            val msg = resp.optString("message", resp.optString("msg", "")).ifBlank { "验证码错误" }

            // 这几个错误码含义不同，分开说，别都笼统报「验证码错误」
            val friendly = when {
                msg.contains("limiter", ignoreCase = true) ->
                    "验证码校验被限流：同一验证码不能反复提交，" +
                            "请重新获取一次验证码再登录（等 1 分钟更稳）"
                msg.contains("expire", ignoreCase = true) ->
                    "验证码已过期，请重新获取"
                msg.contains("captcha", ignoreCase = true) ->
                    "滑块验证未通过，请重新拖动"
                else -> msg
            }
            throw ChannelException("短信登录失败：$friendly")
        }
        val data = resp.optJSONObject("data")
            ?: throw ChannelException("短信登录成功但响应里没有数据")
        val token = data.optString("access_token", "")
        if (token.isBlank()) throw ChannelException("短信登录成功但没有拿到 access_token")

        val r = buildResult(
            token,
            data.optString("refresh_token", ""),
            data.optString("office_identity", ""),
        )
        return r.copy(nickname = phone.takeLast(4).let {
            if (it.length == 4) "小浣熊 $it" else ""
        })
    }

    /**
     * 手机号加密：AES-128-CFB，key `/senseraccoon2023`，
     * 前 16 字节随机 IV，整体 base64。
     *
     * CFB 是流模式、不填充，所以密文长度与明文相同。
     * 发明文会被上游判格式错误 —— 这条实测过。
     */
    private fun encryptPhone(phone: String): String {
        val iv = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        val cipher = javax.crypto.Cipher.getInstance("AES/CFB/NoPadding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(
                "senseraccoon2023".toByteArray(Charsets.UTF_8), "AES"
            ),
            javax.crypto.spec.IvParameterSpec(iv),
        )
        val encrypted = cipher.doFinal(phone.toByteArray(Charsets.UTF_8))
        return android.util.Base64.encodeToString(iv + encrypted, android.util.Base64.NO_WRAP)
    }

    // ================= 页面 =================

    private fun loginPage(): String {
        val qrScript = QrJavascript.build(scanUrl(qrCode))
        return """
            <!doctype html><html><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>登录 Raccoon Work</title>
            <style>
              *{box-sizing:border-box}
              body{margin:0;min-height:100vh;display:flex;align-items:center;
                   justify-content:center;background:#F6F6F7;
                   font-family:-apple-system,system-ui,"PingFang SC",sans-serif;color:#1F1F1F}
              .card{width:100%;max-width:520px;background:#fff;border-radius:16px;
                    padding:28px 32px 32px;box-shadow:0 2px 16px rgba(0,0,0,.06)}
              h1{font-size:20px;font-weight:600;text-align:center;margin:0 0 22px}
              .tabs{display:flex;background:#F2F2F4;border-radius:10px;padding:4px;margin-bottom:22px}
              .tabs div{flex:1;text-align:center;padding:10px;border-radius:8px;
                        font-size:15px;cursor:pointer;color:#666;transition:.15s}
              .tabs div.on{background:#fff;color:#1F1F1F;font-weight:600;
                           box-shadow:0 1px 3px rgba(0,0,0,.08)}
              .pane{display:none}.pane.on{display:block}
              #qrBox{width:260px;height:260px;margin:0 auto;background:#fff;
                     border-radius:12px;display:flex;align-items:center;justify-content:center}
              #qrBox canvas{width:100%;height:100%;image-rendering:pixelated;border-radius:8px}
              .hint{text-align:center;font-size:13px;color:#8A8A8E;margin-top:14px;line-height:1.6}
              label{display:block;font-size:13px;color:#8A8A8E;margin:16px 0 6px}
              .row{display:flex;gap:10px}
              input{flex:1;width:100%;padding:12px 14px;border:1px solid #E2E2E5;
                    border-radius:8px;font-size:15px;outline:none;background:#fff}
              input:focus{border-color:#7C5CFF}
              button{border:none;border-radius:8px;font-size:15px;cursor:pointer;
                     padding:12px 18px;background:#7C5CFF;color:#fff;font-weight:500}
              button:disabled{opacity:.55;cursor:default}
              button.ghost{background:#F2F2F4;color:#1F1F1F}
              .submit{width:100%;margin-top:22px;padding:14px;font-size:16px}
              #captchaElement{margin-top:14px}
              .status{margin-top:14px;font-size:13px;line-height:1.6;min-height:18px}
              .status.err{color:#D93025}.status.ok{color:#12A150}
            </style></head><body>
            <div class="card">
              <h1>登录 Raccoon Work</h1>
              <div class="tabs">
                <div id="tabQr" class="on" data-sms="0">微信扫码</div>
                <div id="tabSms" data-sms="1">短信登录</div>
              </div>

              <div id="paneQr" class="pane on">
                <div id="qrBox"></div>
                <div class="hint">用微信「扫一扫」扫描上方二维码<br>并在手机上点「确认登录」</div>
                <div class="status" id="qrStatus"></div>
              </div>

              <div id="paneSms" class="pane">
                <label>手机号</label>
                <div class="row">
                  <input id="phone" type="tel" inputmode="numeric" maxlength="11"
                         placeholder="请输入 11 位手机号">
                  <button id="sendBtn" type="button">获取验证码</button>
                </div>
                <label>验证码</label>
                <input id="smsCode" type="text" inputmode="numeric" maxlength="6"
                       placeholder="请输入 6 位验证码">
                <div id="captchaElement"></div>
                <button id="loginBtn" class="submit" type="button">登录</button>
                <div class="status" id="smsStatus"></div>
              </div>
            </div>

            <script>
            (function(){
              // ---- Tab 切换 ----
              var tabQr=document.getElementById('tabQr'),tabSms=document.getElementById('tabSms'),
                  paneQr=document.getElementById('paneQr'),paneSms=document.getElementById('paneSms');
              function sel(sms){
                tabQr.className=sms?'':'on'; tabSms.className=sms?'on':'';
                paneQr.className=sms?'pane':'pane on'; paneSms.className=sms?'pane on':'pane';
              }
              tabQr.onclick=function(){sel(false)}; tabSms.onclick=function(){sel(true)};

              // ---- 二维码 ----
              $qrScript

              // ---- 扫码轮询 ----
              var qrStatus=document.getElementById('qrStatus');
              function pollOnce(){
                fetch('/poll',{cache:'no-store'}).then(function(r){return r.json()})
                .then(function(d){
                  if(d.status==='success'){
                    qrStatus.className='status ok';
                    qrStatus.textContent='登录成功，可以关闭此页面了';
                    clearInterval(timer);
                  } else if(d.status==='logging'){
                    qrStatus.className='status';
                    qrStatus.textContent='已扫码，请在微信中确认…';
                  } else if(d.status==='canceled'){
                    qrStatus.className='status err';
                    qrStatus.textContent='二维码已失效，请返回应用重新打开';
                  } else {
                    qrStatus.className='status';
                    qrStatus.textContent='等待扫码…';
                  }
                }).catch(function(){});
              }
              var timer=setInterval(pollOnce,2500); pollOnce();

              // ---- 短信 ----
              var phone=document.getElementById('phone'),
                  smsCode=document.getElementById('smsCode'),
                  sendBtn=document.getElementById('sendBtn'),
                  loginBtn=document.getElementById('loginBtn'),
                  smsStatus=document.getElementById('smsStatus'),
                  captchaInstance=null;

              // 滑块参数要留到登录那一步一起提交：
              // 上游在 login_with_sms 也会校验它，
              // 不带会被判 limiter_sms_code_verify_error。
              var lastCaptcha='';

              function setStatus(t,tone){
                smsStatus.textContent=t||'';
                smsStatus.className='status'+(tone?(' '+tone):'');
              }

              function post(path,body){
                return fetch(path,{method:'POST',headers:{'Content-Type':'application/json'},
                                    body:JSON.stringify(body)}).then(function(r){return r.json()});
              }

              function doSend(captchaParam){
                var p=(phone.value||'').trim();
                if(!/^1[3-9]\d{9}$/.test(p)){ setStatus('请输入有效的 11 位手机号','err'); return; }
                lastCaptcha=captchaParam||'';
                sendBtn.disabled=true; setStatus('发送中…');
                post('/sms/send',{phone:p,captchaParam:lastCaptcha}).then(function(d){
                  setStatus(d.ok?'验证码已发送，请查看短信':(d.message||'发送失败'), d.ok?'ok':'err');
                }).catch(function(){ setStatus('发送失败，请检查网络','err'); })
                  .finally(function(){ sendBtn.disabled=false; });
              }

              // 阿里云滑块：SDK 存在才启用，否则退化为直接发送
              function initCaptcha(){
                if(typeof window.initAliyunCaptcha!=='function') return false;
                window.initAliyunCaptcha({
                  SceneId:'$CAPTCHA_SCENE_ID',
                  prefix:'$CAPTCHA_PREFIX',
                  mode:'popup',
                  element:'#captchaElement',
                  button:'#sendBtn',
                  captchaVerifyCallback:function(captchaParam){
                    doSend(captchaParam);
                    return {captchaResult:true,bizResult:true};
                  },
                  onBizResultCallback:function(){ return null; },
                  getInstance:function(i){ captchaInstance=i; return null; },
                  slideStyle:{width:320,height:40},
                  language:'cn'
                });
                return true;
              }

              var captchaReady=false;
              // SDK 异步加载，等 3 秒；失败则允许直接发送
              var waitTimer=setInterval(function(){
                if(initCaptcha()){ captchaReady=true; clearInterval(waitTimer); }
              },200);
              setTimeout(function(){ clearInterval(waitTimer); },3000);

              sendBtn.onclick=function(){
                // 有滑块时交给 SDK 接管（它会自己调 captchaVerifyCallback）
                if(captchaReady) return;
                doSend('');
              };

              loginBtn.onclick=function(){
                var p=(phone.value||'').trim(), c=(smsCode.value||'').trim();
                if(!/^1[3-9]\d{9}$/.test(p)){ setStatus('请输入有效的 11 位手机号','err'); return; }
                if(c.length<4){ setStatus('请输入收到的短信验证码','err'); return; }
                loginBtn.disabled=true; setStatus('登录中…');
                post('/sms/login',{phone:p,smsCode:c,captchaParam:lastCaptcha}).then(function(d){
                  if(d.ok){ setStatus('登录成功，可以关闭此页面了','ok'); }
                  else { setStatus(d.message||'登录失败','err'); }
                }).catch(function(){ setStatus('登录失败，请检查网络','err'); })
                  .finally(function(){ loginBtn.disabled=false; });
              };
            })();
            </script>
            <script src="$CAPTCHA_SDK"></script>
            </body></html>
        """.trimIndent()
    }

    /** 二维码里要编码的目标地址 */
    private fun scanUrl(code: String): String =
        "$API_BASE/login/mp?code=${ChannelClient.enc(code)}" +
                "&appname=${ChannelClient.enc("商汤小浣熊官网")}"
}

// ================= CodeBuddy（腾讯）：state 轮询，免粘贴 =================

/**
 * CodeBuddy 登录。
 *
 * 早先做成了「让用户从页面复制令牌粘贴」—— 那只是没找到正确接口。
 * 它的插件协议有一套完整的三步式 OAuth，**全程不需要粘贴**：
 *
 *   1. `POST /v2/plugin/auth/state?platform=ide` → `{data:{state, authUrl}}`
 *   2. 打开 authUrl（或回落到 `/login?state=xxx`），用户在浏览器里登录
 *   3. `GET /v2/plugin/auth/token?state=xxx` 轮询，
 *      `code` 为 0/200 且带 `accessToken` 时即为授权完成
 *
 * 拿到 token 后再 `GET /v2/plugin/login/account?state=` 取昵称与 uid。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class CodeBuddyAuth(@Suppress("unused") private val appVersion: String) : LoginSession {

    private companion object {
        const val ENDPOINT = "https://www.codebuddy.cn"
        const val PREFIX = "/v2/plugin"
        const val PLATFORM = "ide"
    }

    private var state: String = ""
    private var authUrl: String = ""

    override val loginUrl: String
        get() {
            if (state.isBlank()) startFlow()
            return authUrl.ifBlank { "$ENDPOINT/login?state=$state" }
        }

    override val instruction: String
        get() = if (state.isBlank()) {
            "正在申请授权…"
        } else {
            "浏览器会打开腾讯云 CodeBuddy 登录页，登录后会自动返回"
        }

    /** 申请 state 与授权页地址 */
    private fun startFlow() {
        val resp = ChannelHttp.postJson(
            "$ENDPOINT$PREFIX/auth/state?platform=$PLATFORM",
            JSONObject(),
            mapOf("Content-Type" to "application/json"),
        )
        val data = resp.optJSONObject("data")
            ?: throw ChannelException("CodeBuddy 授权初始化失败：响应缺少 data")

        state = data.optString("state", "")
        authUrl = data.optString(
            "authUrl",
            data.optString("auth_url", data.optString("url", "")),
        )

        if (state.isBlank()) {
            throw ChannelException("CodeBuddy 授权初始化失败：响应缺少 state")
        }
    }

    override fun poll(): LoginResult? {
        if (state.isBlank()) {
            startFlow()
            return null
        }

        val resp = ChannelHttp.get("$ENDPOINT$PREFIX/auth/token?state=${ChannelClient.enc(state)}")

        val code = resp.optInt("code", -1)
        // 未授权时上游给非 0 码，继续等即可
        if (code != 0 && code != 200) return null

        val data = resp.optJSONObject("data") ?: return null
        val accessToken = data.optString("accessToken", data.optString("access_token", ""))
        if (accessToken.isBlank()) return null

        val refreshToken = data.optString("refreshToken", data.optString("refresh_token", ""))
        val domain = data.optString("domain", "")
        val expiresAt = data.optLong("expiresAt", data.optLong("expires_at", 0L))

        // 取账号信息（失败不影响可用性）
        val account = runCatching { fetchAccount(accessToken, domain) }.getOrNull()

        val normalized = JSONObject().apply {
            put("access_token", accessToken)
            if (refreshToken.isNotBlank()) put("refresh_token", refreshToken)
            if (expiresAt > 0) put("expires_at", expiresAt)
            if (domain.isNotBlank()) put("domain", domain)
            account?.optString("uid")?.takeIf { it.isNotBlank() }?.let { put("uid", it) }
            account?.optString("nickname")?.takeIf { it.isNotBlank() }
                ?.let { put("nickname", it) }
            account?.optString("email")?.takeIf { it.isNotBlank() }
                ?.let { put("email", it) }
            account?.optString("enterpriseId")?.takeIf { it.isNotBlank() }
                ?.let { put("enterprise_id", it) }
            account?.optString("enterpriseName")?.takeIf { it.isNotBlank() }
                ?.let { put("enterprise_name", it) }
        }

        return LoginResult(
            secret = normalized.toString(),
            nickname = normalized.optString("nickname", ""),
            expiresAt = if (expiresAt > 0) expiresAt else ChannelCredentials.jwtExpiresAtMs(accessToken),
            refreshable = refreshToken.isNotBlank(),
        )
    }

    /** `GET /v2/plugin/login/account?state=` 取账号资料 */
    private fun fetchAccount(token: String, domain: String): JSONObject? {
        val headers = mutableMapOf("Authorization" to "Bearer $token")
        if (domain.isNotBlank()) headers["X-Domain"] = domain
        val resp = ChannelHttp.get(
            "$ENDPOINT$PREFIX/login/account?state=${ChannelClient.enc(state)}",
            headers,
        )
        return resp.optJSONObject("data")
    }

    /** 兜底：仍允许手动提交（例如回调一直被拦截的情况） */
    fun submit(input: String): LoginResult {
        val raw = input.trim()
        if (raw.isBlank()) throw ChannelException("请先粘贴凭据")

        val token = when {
            raw.startsWith("{") -> raw
            raw.contains("token=") -> raw.substringAfter("token=").substringBefore("&")
            else -> raw
        }
        if (token.length < 8) throw ChannelException("看起来不像是有效的凭据")

        val cred = ChannelCredentials.parse("codebuddy", token)
        return LoginResult(
            secret = token,
            nickname = cred?.nickname.orEmpty(),
            expiresAt = cred?.expiresAt ?: ChannelCredentials.jwtExpiresAtMs(token),
            refreshable = cred?.refreshable ?: false,
        )
    }
}

/** 渠道是否需要用户手动提交（现已全部改为自动，保留接口以备将来） */
fun ChannelSpec.needsManualSubmit(): Boolean = false

/**
 * 极简 HTTP 工具。
 *
 * 只做登录需要的四种调用。刻意不引 OkHttp —— 项目一直用
 * HttpURLConnection，少一个依赖、少一份体积。
 */
internal object ChannelHttp {

    private const val CONNECT = 15_000
    private const val READ = 20_000

    /** GET 并解析 JSON */
    fun get(url: String, headers: Map<String, String> = emptyMap()): JSONObject =
        request(url, "GET", null, null, headers)

    /**
     * GET 并返回**原始文本**。
     *
     * 微信扫码长轮询返回的是
     * `window.wx_errcode=405;window.wx_code='...';` 这种 JS 片段，
     * 不是 JSON，所以不能走 [get]。
     */
    fun getRaw(
        url: String,
        headers: Map<String, String> = emptyMap(),
        readTimeoutMs: Int = 35_000,
    ): String =
        runCatching {
            val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT
                // 微信长轮询会挂 25 秒左右，读超时要给够
                readTimeout = readTimeoutMs
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        }.getOrDefault("")

    /** POST 表单 */
    fun postForm(url: String, params: Map<String, String>): JSONObject {
        val body = params.entries.joinToString("&") {
            "${java.net.URLEncoder.encode(it.key, "UTF-8")}=" +
                    java.net.URLEncoder.encode(it.value, "UTF-8")
        }
        return request(url, "POST", body, "application/x-www-form-urlencoded", emptyMap())
    }

    /** POST JSON */
    fun postJson(
        url: String,
        body: JSONObject,
        headers: Map<String, String> = emptyMap(),
    ): JSONObject = request(url, "POST", body.toString(), "application/json; charset=utf-8", headers)

    private fun request(
        url: String,
        method: String,
        body: String?,
        contentType: String?,
        headers: Map<String, String>,
    ): JSONObject = runCatching {
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT
            readTimeout = READ
            setRequestProperty("Accept", "application/json")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", contentType ?: "application/json")
            }
        }
        if (body != null) {
            java.io.OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
        }

        val code = conn.responseCode
        // 注意：OAuth 设备码用 400 表示「等待中」，所以错误流也要解析，
        // 不能一看到非 2xx 就抛异常。
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()

        if (text.isBlank()) {
            if (code in 200..299) return@runCatching JSONObject()
            throw ChannelException("请求失败（HTTP $code）", code, expired = code == 401)
        }

        // 【关键】非 JSON 响应体不能硬解。
        //
        // 以前这里直接 `JSONObject(text)`，遇到 404 的 HTML 错误页
        // 或纯文本响应就抛 org.json 的解析异常，再被外层 getOrElse
        // 包成「网络异常：Value 404 of type java.lang.Integer cannot be
        // converted to JSONObject」—— 用户看到的是完全读不懂的报错，
        // 真正的「端点 404」被埋掉了。
        //
        // 现在：解析失败就当它是「服务端回了非 JSON」，按 HTTP 码报错，
        // 并把响应体前 200 字带上，方便判断是路径错了还是被拦截了。
        runCatching { JSONObject(text) }.getOrElse {
            val snippet = text.trim().take(200).replace(Regex("\\s+"), " ")
            val hint = when {
                code == 404 -> "（端点不存在，通常是接口路径变了）"
                code == 403 -> "（被拒绝，可能需要特定请求头或已触发风控）"
                code in 500..599 -> "（服务端异常）"
                else -> ""
            }
            throw ChannelException(
                "服务端返回了非 JSON 响应（HTTP $code）$hint：$snippet",
                code,
                expired = code == 401,
            )
        }
    }.getOrElse { e ->
        if (e is ChannelException) throw e
        throw ChannelException("网络异常：${e.message}", cause = e)
    }
}
