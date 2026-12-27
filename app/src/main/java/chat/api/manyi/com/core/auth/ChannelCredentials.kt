package chat.api.manyi.com.core.auth

import android.util.Base64
import org.json.JSONObject

/**
 * 渠道凭据 · 统一模型
 *
 * 参照 dsh-our-free-model（OFM）的写法：
 *
 *   · 凭据统一存成 **一段 JSON 串**（不是裸 token）——
 *     因为登录后往往要同时保存 access_token / refresh_token /
 *     expires_at / 昵称 / userId 等多个字段，只存 token 会把
 *     其余信息丢掉，导致「能不能续期」「什么时候过期」都算不出来。
 *
 *   · 每个渠道一组三件套：
 *       parseXxxCredential(raw)          解析并校验
 *       xxxCredentialExpiresAtMs(cred)   过期时间
 *       isXxxRefreshable(cred)           能否续期
 *     这样上层（账号卡片、自动切换）不需要知道各渠道的字段差异。
 *
 *   · 过期时间的取值口径统一为：
 *       ① credential.expires_at（可能是秒或毫秒，也可能 ISO 串）
 *       ② 回落到解析 access_token 里的 JWT exp
 *       ③ 都没有 → 0（未知，不判过期）
 *
 * ## 为什么用 JWT 兜底
 *
 * 很多渠道不下发 expires_at 字段，但 token 本身是 JWT，
 * exp 写在 payload 里。解析它比「假定永不过期」准确得多 ——
 * 后者会让自动切换一直挑一个已经失效的账号。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
data class ChannelCredential(
    /** 访问令牌，所有渠道都有 */
    val accessToken: String,
    /** 续期令牌，没有则为空 */
    val refreshToken: String = "",
    /** 过期时间戳（毫秒），0 = 未知 */
    val expiresAt: Long = 0L,
    /** 昵称 / 手机尾号等展示名 */
    val nickname: String = "",
    /** 上游用户标识，用于同账号去重 */
    val userId: String = "",
    /** 原始 JSON 串（续期时要带回去，不能丢字段） */
    val raw: String = "",
) {
    val refreshable: Boolean get() = refreshToken.isNotBlank()

    fun isExpired(now: Long = System.currentTimeMillis()): Boolean =
        expiresAt > 0L && now >= expiresAt
}

/**
 * 各渠道的凭据解析。
 *
 * 每个渠道的字段名不完全一样，但 access_token 是共同的；
 * 其余字段尽力而为，取不到不影响使用。
 */
object ChannelCredentials {

    /**
     * 通用解析。
     *
     * 大多数渠道的凭据是 `{access_token, refresh_token, expires_at, ...}`，
     * 所以先走通用路径；个别渠道有特殊结构时单独处理。
     */
    fun parse(channelId: String, raw: String): ChannelCredential? {
        if (raw.isBlank()) return null

        // 兼容「存的是裸 token」的历史/手工数据
        if (!raw.trimStart().startsWith("{")) {
            return ChannelCredential(
                accessToken = raw.trim(),
                expiresAt = jwtExpiresAtMs(raw.trim()),
                raw = raw,
            )
        }

        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val token = pickToken(obj, channelId)
        if (token.isBlank()) return null

        return ChannelCredential(
            accessToken = token,
            refreshToken = pickString(obj, "refresh_token", "refreshToken"),
            expiresAt = expiresAtMs(obj, token),
            nickname = pickString(obj, "nickname", "name", "account_name", "display_name"),
            userId = pickString(obj, "user_id", "userId", "sub", "account_id"),
            raw = raw,
        )
    }

    /**
     * 过期时间（毫秒）。
     *
     * 口径与 OFM 一致：
     *   ① expires_at / expiresAt / expire_time
     *      可能是秒（10 位）、毫秒（13 位），也可能是 ISO 日期串
     *   ② 回落到 access_token 的 JWT exp
     */
    fun expiresAtMs(obj: JSONObject, accessToken: String): Long {
        val raw = pickString(obj, "expires_at", "expiresAt", "expire_time", "expires_in_ms")

        // expires_in 是「多少秒后过期」，不是时间戳，需要换算
        val ttlSec = obj.optLong("expires_in", 0L)
        if (raw.isBlank() && ttlSec > 0) {
            return System.currentTimeMillis() + ttlSec * 1000
        }

        if (raw.isNotBlank()) {
            // 纯数字：判断是秒还是毫秒
            if (raw.all { it.isDigit() }) {
                val v = raw.toLongOrNull() ?: 0L
                if (v > 0) return if (v > 1_000_000_000_000L) v else v * 1000
            }
            // ISO 日期串
            runCatching {
                val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
                fmt.parse(raw.substringBefore('.').substringBefore('Z'))?.time
            }.getOrNull()?.let { if (it > 0) return it }
        }

        // 兜底：JWT 的 exp
        return jwtExpiresAtMs(accessToken)
    }

    /**
     * 解析 JWT 的 exp。
     *
     * JWT 是 `header.payload.signature`，payload 是 base64url 的 JSON。
     * 解析失败一律返回 0（未知），不要猜。
     */
    fun jwtExpiresAtMs(token: String): Long {
        val parts = token.split('.')
        if (parts.size < 2) return 0L
        return runCatching {
            val payload = String(
                Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP),
                Charsets.UTF_8
            )
            val exp = JSONObject(payload).optLong("exp", 0L)
            // JWT exp 一定是秒
            if (exp > 0) exp * 1000 else 0L
        }.getOrDefault(0L)
    }

    /**
     * 取访问令牌。
     *
     * 渠道间字段名有差异，按优先级依次尝试。
     * Raccoon 用 token 而不是 access_token；ZCode 用 zcode_jwt。
     */
    private fun pickToken(obj: JSONObject, channelId: String): String = when (channelId) {
        // ZCode 的 access_token 才是推理用的；zcode_jwt 只是身份标识。
        // 以前把 zcode_jwt 排在前面，于是「登录成功、一说话就 401」。
        "zcode" -> pickString(obj, "access_token", "zcode_jwt")
        "raccoon" -> pickString(obj, "token", "access_token")
        else -> pickString(obj, "access_token", "token", "accessToken")
    }

    private fun pickString(obj: JSONObject, vararg keys: String): String {
        keys.forEach { k ->
            if (obj.has(k) && !obj.isNull(k)) {
                val v = obj.optString(k, "")
                if (v.isNotBlank() && v != "null") return v
            }
        }
        return ""
    }

    /**
     * 判断是否可续期。
     *
     * 只有真的拿到 refresh_token 才算 —— 不能凭「这个渠道应该有续期端点」
     * 就返回 true，否则续期时会拿一个空串去请求，白白触发一次 401。
     */
    fun isRefreshable(channelId: String, cred: ChannelCredential): Boolean {
        // Loomy 没有续期端点，无论有没有 refresh_token
        if (channelId == "loomy") return false
        return cred.refreshToken.isNotBlank()
    }
}
