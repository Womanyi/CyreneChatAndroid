package chat.api.manyi.com.core.auth

import android.content.Context
import android.util.Log
import org.json.JSONObject

/**
 * 渠道账号续期
 *
 * 对应两条需求：
 *   · 自动续期 —— 快过期时自己换新 token，用户不必感知
 *   · 手动续期 —— 账号行上的「续期」按钮
 *
 * ## 判定口径（照搬 OFM 3.0 的 `shouldRefreshNow`）
 *
 * `expiresAt - now <= REFRESH_LEAD_MS` 就该刷新。提前量取 10 分钟：
 *   · 太短（比如 30 秒）会在慢请求里「刚检查完就过期」；
 *   · 太长（比如 1 天）会让每次启动都刷一遍，白白消耗 refresh 配额，
 *     而多数厂商的 refresh_token 是**一次性的**（刷新后旧值失效，
 *     新值必须写回）。频繁刷新反而更容易把账号刷坏。
 *
 * ## 什么时候触发
 *
 * 只有两个点，不引入后台定时任务：
 *   1. **发消息前** —— [refreshIfNeeded]，真正要用的时刻
 *   2. **打开应用时** —— [refreshAllIfDue]，批量兜底
 *
 * 为什么不做 WorkManager 定时：Android 12+ 的后台限制会把定时任务
 * 掐得七零八落，而续期真正有意义的时刻就是「用户要用」的那一刻。
 * 这一点与 [ChannelCheckin] 的设计一致。
 *
 * ## 写回
 *
 * refresh 成功后必须把新凭据**整份写回** vault，并同步更新
 * `ChannelAccount.expiresAt` / `refreshable`。漏掉任何一步都会造成
 * 「本地还记着旧 token」或「卡片上显示已过期但实际能用」。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object ChannelRefresh {

    private const val TAG = "ChannelRefresh"

    /** 提前多久刷新（10 分钟） */
    private const val LEAD_MS = 10 * 60 * 1000L

    /**
     * 续期结果。
     *
     * [skipped] 表示「不需要刷新」，与失败要区分开 ——
     * 界面上前者是静默的，后者要报出来。
     */
    data class Outcome(
        val channelId: String,
        val accountId: String = "",
        val ok: Boolean,
        val skipped: Boolean = false,
        val message: String = "",
    ) {
        val failed: Boolean get() = !ok && !skipped
    }

    /** 判断某个账号是否该刷新了 */
    fun shouldRefreshNow(expiresAtMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
        // 0 = 过期时间未知。此时不主动刷新：
        // 没有到期依据就刷新，等于把还在用的 token 换掉，
        // 一旦刷新失败就把本来能用的账号弄失效了。
        if (expiresAtMs <= 0L) return false
        return expiresAtMs - nowMs <= LEAD_MS
    }

    /**
     * 发消息前调用：过期就续，没过期立刻返回。
     *
     * 失败**不抛异常** —— 续期失败不该阻断这次对话，
     * 让原 token 再试一次往往还能用（很多渠道的过期判定有宽限）。
     */
    fun refreshIfNeeded(context: Context, account: ChannelAccount): Outcome {
        val manager = ChannelManager(context)
        return runCatching { refreshAccount(manager, account, force = false) }
            .getOrElse { e ->
                Outcome(account.channelId, account.id, false, false, e.message ?: "续期失败")
            }
    }

    /**
     * 手动续期：不看是否快过期，直接刷一次。
     *
     * 用户点「续期」通常是因为怀疑账号不新鲜了，这时候
     * 用「还没到期」把人挡回去没有意义。
     */
    fun refreshNow(context: Context, account: ChannelAccount): Outcome {
        val manager = ChannelManager(context)
        val outcome = runCatching { refreshAccount(manager, account, force = true) }
            .getOrElse { e ->
                Outcome(account.channelId, account.id, false, false, e.message ?: "续期失败")
            }
        Log.i(
            TAG,
            "${account.channelId} 手动续期：ok=${outcome.ok} skipped=${outcome.skipped} ${outcome.message}"
        )
        return outcome
    }

    /**
     * 打开应用时调用：把所有「可续期且快到期」的账号刷一遍。
     *
     * 只返回真正跑过的条目；没到期的账号不产生噪声。
     */
    fun refreshAllIfDue(context: Context): List<Outcome> {
        val manager = ChannelManager(context)
        if (!manager.isActive) return emptyList()

        val results = ArrayList<Outcome>()
        Channels.ALL.forEach { spec ->
            if (!spec.supportsRefresh) return@forEach
            manager.accountsOf(spec.id)
                .filter { it.enabled && it.refreshable }
                .forEach { acct ->
                    if (!shouldRefreshNow(acct.expiresAt)) return@forEach
                    results.add(
                        runCatching { refreshAccount(manager, acct, force = false) }
                            .getOrElse { e ->
                                Outcome(spec.id, acct.id, false, false, e.message ?: "续期失败")
                            }
                    )
                }
        }
        return results
    }

    /**
     * 真正执行续期。
     *
     * 流程与 OFM 的 `refreshAccountWithReconcile` 一致：
     *   1. 取凭据原文 → 解析
     *   2. 没有 refresh_token 就跳过（不猜端点）
     *   3. 打对应渠道的 refresh 端点
     *   4. 合并新旧字段，整份写回 vault
     *   5. 同步账号的 expiresAt / refreshable
     */
    private fun refreshAccount(
        manager: ChannelManager,
        account: ChannelAccount,
        force: Boolean,
    ): Outcome {
        val spec = Channels.byId(account.channelId)
            ?: return Outcome(account.channelId, account.id, false, true, "未知渠道")

        if (!spec.supportsRefresh) {
            return Outcome(spec.id, account.id, false, true, "${spec.displayName} 不支持续期")
        }
        if (!force && !shouldRefreshNow(account.expiresAt)) {
            return Outcome(spec.id, account.id, true, true, "尚未接近过期，跳过")
        }

        val raw = manager.secretOf(account)
        if (raw.isBlank()) {
            return Outcome(spec.id, account.id, false, false, "凭据已丢失，请重新登录")
        }

        val cred = ChannelCredentials.parse(spec.id, raw)
            ?: return Outcome(spec.id, account.id, false, false, "凭据无法解析，请重新登录")

        if (cred.refreshToken.isBlank()) {
            // 没有 refresh_token 时**不能**假装成功：
            // 该渠道的登录信息里没给续期令牌，只能重新登录。
            manager.store.updateAccount(account.id) { it.copy(refreshable = false) }
            return Outcome(spec.id, account.id, false, true, "该账号没有续期令牌，需要重新登录")
        }

        val renewed = try {
            doRefresh(spec, cred)
        } catch (e: ChannelException) {
            if (e.expired) {
                manager.reportFailure(account.id, "续期失败：${e.message}", expired = true)
            }
            return Outcome(spec.id, account.id, false, false, e.message ?: "续期失败")
        } catch (e: Throwable) {
            return Outcome(spec.id, account.id, false, false, e.message ?: "续期失败")
        }

        // 整份写回：保留原有字段（nickname / userId / 机器码…），
        // 只覆盖 token 相关三项。丢掉任何一项都可能让后续请求失败
        // （比如 TRAE 的 machine_id、Qoder 的 user_id 都参与签名）。
        val merged = mergeCredential(cred.raw, renewed)
        manager.vault.put(account.credentialRef, merged)

        val parsedNew = ChannelCredentials.parse(spec.id, merged)
        manager.store.updateAccount(account.id) { a ->
            a.copy(
                expiresAt = parsedNew?.expiresAt ?: 0L,
                refreshable = parsedNew?.refreshToken?.isNotBlank() == true,
                state = AccountState.ACTIVE,
            )
        }
        manager.reportSuccess(account.id)

        return Outcome(spec.id, account.id, true, false, "已续期")
    }

    /** 续期后拿到的新字段 */
    private data class Renewed(
        val accessToken: String,
        val refreshToken: String = "",
        val expiresAt: Long = 0L,
    )

    /**
     * 各渠道的续期请求。
     *
     * 端点与参数取自 OFM 3.0 的渠道定义：
     *   · qoder / qodercn  → POST {openApi}/api/v1/deviceToken/refresh
     *   · cline            → POST {apiBase}/api/v1/auth/refresh
     *   · minimax          → POST {accountHost}/oauth2/token
     *   · trae             → 走 oauthHost 的换票端点
     *   · gemini           → Google OAuth2 token（grant_type=refresh_token）
     *   · lobsterai        → POST {portalBase}/api/auth/refresh
     *
     * 未登记端点的渠道抛异常 —— 不去猜 URL，猜出来的多半是 404。
     */
    private fun doRefresh(spec: ChannelSpec, cred: ChannelCredential): Renewed = when (spec.id) {

        "qoder", "qodercn" -> {
            val openApi = if (spec.id == "qodercn") {
                "https://openapi.qoder.com.cn"
            } else {
                "https://openapi.qoder.sh"
            }
            // 请求体照抄 OFM 3.0 的 qoderRefreshBody：**只有** refresh_token 与
            // machine_id，没有 client_id。少传 machine_id 会被判成
            // 「User not authenticated」——设备维度校验通不过。
            //
            // 响应字段叫 **device_token**（不是 access_token），
            // 由 extractRenewed 一并识别；以前只认 access_token，
            // 于是每次续期都抛「上游未返回新令牌」，
            // Qoder 中国版就永远停在旧令牌上（卡片有有效期、查积分却 401）。
            val machineId = runCatching {
                JSONObject(cred.raw).optString("machine_id", "")
            }.getOrDefault("")
            val body = JSONObject()
            body.put("refresh_token", cred.refreshToken)
            if (machineId.isNotBlank()) body.put("machine_id", machineId)
            val resp = ChannelHttp.postJson(
                "$openApi/api/v1/deviceToken/refresh",
                body,
                mapOf(
                    "Accept" to "application/json",
                    "User-Agent" to "Qoder/1.0.0",
                ),
            )
            Log.i(TAG, "${spec.id} 续期响应：${resp.toString().take(200)}")
            extractRenewed(resp)
        }

        "cline" -> {
            val resp = ChannelHttp.postJson(
                "https://api.cline.bot/api/v1/auth/refresh",
                JSONObject().put("refresh_token", cred.refreshToken),
                mapOf("Accept" to "application/json"),
            )
            extractRenewed(resp)
        }

        "minimax", "minimaxintl" -> {
            // MiniMax 是标准 OAuth2 refresh_token 授权。
            // 【14.7 对齐 OFM 3.2.6】国内版 account.minimax.cn / 国际版 account.minimax.io；
            // 请求体补齐 scope 与 audience（OFM buildMinimaxRefreshBody）。
            val accountHost = if (spec.id == "minimaxintl") "https://account.minimax.io" else "https://account.minimax.cn"
            val resp = ChannelHttp.postForm(
                "$accountHost/oauth2/token",
                mapOf(
                    "grant_type" to "refresh_token",
                    "refresh_token" to cred.refreshToken,
                    "client_id" to "mcode-public",
                    "scope" to "agent.default",
                    "audience" to "agent-backend",
                ),
            )
            extractRenewed(resp)
        }

        "gemini" -> {
            val resp = ChannelHttp.postForm(
                "https://oauth2.googleapis.com/token",
                mapOf(
                    "grant_type" to "refresh_token",
                    "refresh_token" to cred.refreshToken,
                    "client_id" to GEMINI_CLIENT_ID,
                ),
            )
            extractRenewed(resp)
        }

        "trae" -> {
            // TRAE 的续期走的是**换票端点 ExchangeToken**，不是独立的 refresh 接口。
            // 早期这里写成 api.trae.ai 的 /api/v2/oauth/refresh_token ——
            // 主机与路径都不对，点「续期」必然失败。对齐 OFM：
            //   POST https://api.trae.com.cn/cloudide/api/v3/trae/oauth/ExchangeToken
            //   body {ClientID, RefreshToken, ClientSecret:"-", UserID:""}
            val resp = ChannelHttp.postJson(
                "$TRAE_OAUTH$TRAE_EXCHANGE_PATH",
                JSONObject().apply {
                    put("ClientID", TRAE_CLIENT_ID)
                    put("RefreshToken", cred.refreshToken)
                    put("ClientSecret", "-")
                    put("UserID", "")
                },
                mapOf(
                    "Accept" to "application/json",
                    "User-Agent" to "Trae/0.1.52",
                ),
            )
            // 响应外壳是 {Result:{Token,RefreshToken,TokenExpireAt,TokenExpireDuration}}
            val data = resp.optJSONObject("Result")
                ?: resp.optJSONObject("result")
                ?: resp.optJSONObject("data")
                ?: resp
            val access = listOf("Token", "token", "accessToken", "access_token")
                .firstNotNullOfOrNull { k -> data.optString(k, "").takeIf { it.isNotBlank() } }
                ?: throw ChannelException("续期失败：上游未返回新令牌", expired = true)
            val refresh = listOf("RefreshToken", "refreshToken", "refresh_token")
                .firstNotNullOfOrNull { k -> data.optString(k, "").takeIf { it.isNotBlank() } }
                ?: ""
            // 过期时间优先用上游下发的 TokenExpireAt，其次 TokenExpireDuration，
            // 都没有再回落到 JWT 的 exp（与 OFM 的 applyTraeRefresh 一致）
            val expireAt = data.optLong("TokenExpireAt", 0L)
            val expireDur = data.optLong("TokenExpireDuration", 0L)
            val expiresAt = when {
                expireAt > 1_000_000_000_000L -> expireAt
                expireAt > 0L -> expireAt * 1000
                expireDur > 0L -> System.currentTimeMillis() + expireDur * 1000
                else -> ChannelCredentials.jwtExpiresAtMs(access)
            }
            Renewed(
                accessToken = access,
                refreshToken = refresh.ifBlank { cred.refreshToken },
                expiresAt = expiresAt,
            )
        }

        else -> throw ChannelException("${spec.displayName} 暂不支持自动续期")
    }

    /**
     * 从续期响应里抠出新令牌。
     *
     * 各家的外壳不一样：有的直接给，有的包在 data / result 里。
     * 字段名也有蛇形和驼峰两种，都要认。
     */
    private fun extractRenewed(resp: JSONObject): Renewed {
        val data = resp.optJSONObject("data")
            ?: resp.optJSONObject("result")
            ?: resp.optJSONObject("Result")
            ?: resp

        // Qoder 的续期响应把访问令牌放在 `device_token` 里（不是 access_token）。
        // 少认这一个字段，Qoder 的续期就永远「失败」。
        val access = listOf("access_token", "accessToken", "device_token", "deviceToken", "token")
            .firstNotNullOfOrNull { k -> data.optString(k, "").takeIf { it.isNotBlank() } }
            ?: throw ChannelException("续期失败：上游未返回新令牌")

        val refresh = listOf("refresh_token", "refreshToken")
            .firstNotNullOfOrNull { k -> data.optString(k, "").takeIf { it.isNotBlank() } }
            ?: ""

        return Renewed(
            accessToken = access,
            refreshToken = refresh,
            expiresAt = ChannelCredentials.expiresAtMs(data, access),
        )
    }

    /**
     * 把新令牌合并进原凭据 JSON。
     *
     * 保留所有既有字段是关键：Qoder 的 `user_id`、TRAE 的 `machine_id`、
     * 各家的昵称都还要用；整份覆盖会把这些抹掉。
     */
    private fun mergeCredential(oldRaw: String, renewed: Renewed): String {
        val obj = runCatching { JSONObject(oldRaw) }.getOrNull() ?: JSONObject()
        obj.put("access_token", renewed.accessToken)
        if (renewed.refreshToken.isNotBlank()) {
            obj.put("refresh_token", renewed.refreshToken)
        }
        if (renewed.expiresAt > 0L) {
            obj.put("expires_at", renewed.expiresAt.toString())
        }
        return obj.toString()
    }

    /** Gemini 的 OAuth client id（与登录时同一个） */
    private const val GEMINI_CLIENT_ID =
        "681255809395-oo8ft2oprdrnp9e3aqf6av3hmdib135j.apps.googleusercontent.com"

    /** TRAE 的 OAuth 主机（换票端点所在，与登录一致） */
    private const val TRAE_OAUTH = "https://api.trae.com.cn"

    /** TRAE 的换票路径（登录与续期共用同一端点） */
    private const val TRAE_EXCHANGE_PATH = "/cloudide/api/v3/trae/oauth/ExchangeToken"

    /** TRAE 的 OAuth client id（与登录时的常量一致） */
    private const val TRAE_CLIENT_ID = "en1oxy7wnw8j9n"
}
