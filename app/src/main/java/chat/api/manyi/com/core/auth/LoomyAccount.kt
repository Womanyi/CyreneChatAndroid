package chat.api.manyi.com.core.auth

import android.util.Log
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 讯飞 Loomy · 账号接口客户端
 *
 * 逐项对照 dsh-our-free-model（OFM）的 `loomy-oauth.ts` / `loomy-sign.ts`。
 *
 * ## 为什么要单独一套
 *
 * Loomy 的账号接口（`account.xfinfr.com`）不走 Bearer，而是**自研签名**：
 * 把 method / path / query / body-MD5 / contentType / Date / Nonce
 * 用换行拼成一串，再用 accessKeySecret 做 HMAC-SHA1，
 * 最后塞进 `Authorization: account <keyId>:<signature>`。
 *
 * 少了任何一段拼接都验不过，而报错只有一句 401 —— 所以这里严格照抄
 * OFM 的拼接顺序，一个字都不改。
 *
 * ## 与登录强相关的两个接口
 *
 *   · `/login/thirdAccount/bind/auth`  拿微信 code 换 rcode
 *   · `/login/thirdAccount/bind/skip`  用 rcode 直接换 session（不绑手机）
 *
 * 若用户是首次登录（`bind == 0`），上游会要求先绑手机号 ——
 * 那条路在 [LoomyAuth] 里单独处理。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object LoomyAccount {

    private const val TAG = "LoomyAccount"

    const val ACCOUNT_BASE = "https://account.xfinfr.com"

    /** 与 OFM 的 loomy-product 逐项一致（这几个值是客户端内嵌的固定凭据） */
    private const val APP_ID = "GM3LOOMY"
    private const val ACCESS_KEY_ID = "2thryby66wxi53sk"
    private const val ACCESS_KEY_SECRET = "zsak6eadrbawz683wf5r3m2snrwj868r"

    private const val CONNECT = 15_000
    private const val READ = 20_000

    /** 短信验证码有效期（秒） */
    const val SMS_CODE_TTL = 300

    /** 会话有效期（秒），14 天 */
    const val SESSION_TTL = 1_209_600

    // ================= 签名 =================

    /** 请求体 MD5（base64），空体返回空串 */
    private fun contentMd5(body: String): String {
        if (body.isEmpty()) return ""
        val md = MessageDigest.getInstance("MD5")
        val digest = md.digest(body.toByteArray(Charsets.UTF_8))
        return android.util.Base64.encodeToString(digest, android.util.Base64.NO_WRAP)
    }

    /**
     * 待签名串。
     *
     * 顺序与 OFM 的 `buildLoomySigningString` 逐项一致：
     * ```
     * method \n path \n query \n md5 \n contentType \n date \n nonce
     * \n signedHeaders \n canonicalizedHeaders
     * ```
     * 后两项恒为空，但**必须保留那两个换行**，否则签名对不上。
     */
    private fun signingString(
        method: String,
        path: String,
        query: String,
        md5: String,
        contentType: String,
        date: String,
        nonce: String,
    ): String = listOf(
        method,
        path,
        query,
        md5,
        contentType,
        date,
        nonce,
        "",   // signedHeaders
        "",   // canonicalizedHeaders
    ).joinToString("\n")

    /** 生成 Authorization 头 */
    private fun authHeaders(
        method: String,
        path: String,
        body: String,
        contentType: String = "application/json",
    ): Map<String, String> {
        // RFC 1123 格式，且必须是 GMT
        val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }
        val date = fmt.format(Date())
        val nonce = UUID.randomUUID().toString()
        val md5 = contentMd5(body)

        val toSign = signingString(method, path, "", md5, contentType, date, nonce)
        val mac = Mac.getInstance("HmacSHA1").apply {
            init(SecretKeySpec(ACCESS_KEY_SECRET.toByteArray(Charsets.UTF_8), "HmacSHA1"))
        }
        val signature = android.util.Base64.encodeToString(
            mac.doFinal(toSign.toByteArray(Charsets.UTF_8)),
            android.util.Base64.NO_WRAP,
        )

        val headers = mutableMapOf(
            "Authorization" to "account $ACCESS_KEY_ID:$signature",
            "Date" to date,
            "Nonce" to nonce,
            "Content-Type" to contentType,
        )
        if (md5.isNotEmpty()) headers["Content-MD5"] = md5
        return headers
    }

    // ================= 请求封装 =================

    /** 构造带 base 的请求体 */
    private fun accountBody(param: JSONObject): JSONObject = JSONObject().apply {
        put(
            "base",
            JSONObject().apply {
                put("appid", APP_ID)
                put("modelid", "Web")
                put("version", "1.0.0")
                put("devid", "web")
                // ⚠️ 硬编码 macOS：客户端在 Windows 上发的也是这个值，照抄
                put("ua", "Loomy|Desktop|Electron|macOS")
                put("traceid", UUID.randomUUID().toString().replace("-", ""))
            }
        )
        put("param", param)
    }

    /**
     * POST 一个账号接口，返回 `data` 字段。
     *
     * 上游把结果包在 `{code, message, data}` 里，这里统一解出 data；
     * code 非 0 时抛带原文的异常 —— 只说「登录失败」没法排查。
     */
    private fun post(path: String, param: JSONObject): JSONObject {
        val body = accountBody(param).toString()
        val headers = authHeaders("POST", path, body)

        val conn = (java.net.URL(ACCOUNT_BASE + path).openConnection() as java.net.HttpURLConnection)
            .apply {
                requestMethod = "POST"
                connectTimeout = CONNECT
                readTimeout = READ
                doOutput = true
                setRequestProperty("Accept", "application/json")
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
        java.io.OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }

        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()

        if (code !in 200..299) {
            throw ChannelException(
                "Loomy 账号接口失败（HTTP $code）：${text.take(200).replace(Regex("\\s+"), " ")}",
                code,
            )
        }

        val root = runCatching { JSONObject(text) }
            .getOrElse { throw ChannelException("Loomy 返回了非 JSON 响应：${text.take(160)}") }

        val bizCode = root.optInt("code", 0)
        if (bizCode != 0) {
            val msg = root.optString("message", root.optString("msg", ""))
            throw ChannelException("Loomy 接口报错（$bizCode）：$msg")
        }
        return root.optJSONObject("data") ?: root
    }

    // ================= 登录三步 =================

    /** 微信 code → rcode */
    fun bindAuth(wechatCode: String): BindResult {
        val data = post(
            "/login/thirdAccount/bind/auth",
            JSONObject().put("tcode", JSONObject().put("code", wechatCode)).put("type", "wx"),
        )
        val rcode = data.optString("rcode", "")
        if (rcode.isBlank()) {
            throw ChannelException("微信授权响应缺少 rcode，可能该微信未注册")
        }
        return BindResult(
            rcode = rcode,
            needBind = data.optInt("bind", 0) != 1,
            nickname = data.optString("nickname", ""),
        )
    }

    /** rcode → 直接登录（不需要绑手机） */
    fun bindSkip(rcode: String): LoginResult {
        val data = post(
            "/login/thirdAccount/bind/skip",
            JSONObject().put("rcode", rcode).put("expire", SESSION_TTL),
        )
        val session = data.optString("session", "")
        val userid = data.optString("userid", "")
        if (session.isBlank()) throw ChannelException("Loomy 登录响应缺少 session")
        if (userid.isBlank()) throw ChannelException("Loomy 登录响应缺少 userid")

        val cred = JSONObject().apply {
            put("access_token", session)
            put("userid", userid)
            data.optString("phone").takeIf { it.isNotBlank() }?.let { put("phone", it) }
        }
        return LoginResult(
            secret = cred.toString(),
            nickname = "",
            expiresAt = 0L,
            refreshable = false,
        )
    }

    /** 首次登录：发绑定短信 */
    fun bindSendMsg(rcode: String, phone: String): String {
        val data = post(
            "/login/thirdAccount/bind/sendMsg",
            JSONObject().put("rcode", rcode)
                .put("phone", phone)
                .put("ccode", "86")
                .put("expire", SMS_CODE_TTL),
        )
        val msgid = data.optString("msgid", "")
        if (msgid.isBlank()) throw ChannelException("发送验证码失败：响应缺少 msgid")
        return msgid
    }

    /** 首次登录：校验短信并完成绑定 */
    fun bindCheckCode(rcode: String, smsCode: String, msgid: String): LoginResult {
        val data = post(
            "/login/thirdAccount/bind/checkCode",
            JSONObject().put("rcode", rcode)
                .put("mcode", smsCode)
                .put("msgid", msgid)
                .put("expire", SESSION_TTL),
        )
        val session = data.optString("session", "")
        val userid = data.optString("userid", "")
        if (session.isBlank()) throw ChannelException("绑定登录响应缺少 session")
        if (userid.isBlank()) throw ChannelException("绑定登录响应缺少 userid")

        val cred = JSONObject().apply {
            put("access_token", session)
            put("userid", userid)
            data.optString("phone").takeIf { it.isNotBlank() }?.let { put("phone", it) }
        }
        return LoginResult(
            secret = cred.toString(),
            nickname = data.optString("phone").let {
                if (it.length >= 4) "Loomy ${it.takeLast(4)}" else ""
            },
            expiresAt = 0L,
            refreshable = false,
        )
    }

    /** bind/auth 的结果 */
    data class BindResult(
        val rcode: String,
        /** true 表示该微信尚未绑手机，必须先走短信 */
        val needBind: Boolean,
        val nickname: String,
    )
}
