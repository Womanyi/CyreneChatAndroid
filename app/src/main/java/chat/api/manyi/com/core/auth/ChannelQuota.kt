package chat.api.manyi.com.core.auth

import android.util.Log
import org.json.JSONObject

/**
 * 渠道额度 / 积分查询
 *
 * 各家的端点、字段名、计价单位完全不同，所以这里做的事只有一件：
 * **把「这个账号还剩多少」翻译成一句人话**。界面不需要知道
 * Gemini 叫 `remainingCredits` 而 ZCode 叫 `balance`。
 *
 * ## 为什么每个渠道单独写
 *
 * 没有统一协议。OFM 里也是十个渠道十套实现：
 *   · Loomy / Raccoon 是「积分」，按次扣
 *   · ZCode 是「自然日桶」，`billing/balance` 回的是当日剩余
 *   · Gemini 是 `retrieveUserQuotaSummary`，回的是百分比
 *   · CodeBuddy 是 `get-user-resource`，回的是资源包
 *   · LobsterAI 是 `profile-summary`
 *
 * 强行抽象成一套字段只会丢信息。这里保留各家原始语义，
 * 只用 [Quota] 做最小归一：主数值 + 单位 + 一句说明。
 *
 * ## 失败不打扰用户
 *
 * 额度查询是**辅助信息**，查不到不该弹错误、不该标账号失效 ——
 * 它和「凭据过期」是两回事。所以统一返回 null，由界面决定显不显示。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object ChannelQuota {

    private const val TAG = "ChannelQuota"

    private const val CONNECT = 10_000
    private const val READ = 15_000

    /**
     * 归一后的额度。
     *
     * @param amount   主数值（剩余量）；无法解析时为 0
     * @param unit     单位：积分 / 次 / % / token
     * @param label    给用户看的一行摘要，如「剩余 1280 积分（今日）」
     * @param detail   可选的补充说明，如「会员到期 2027-01-01」
     */
    data class Quota(
        val amount: Double,
        val unit: String,
        val label: String,
        val detail: String = "",
    ) {
        val isZero: Boolean get() = amount <= 0.0
    }

    /**
     * 查询某账号的额度。
     *
     * @param credential Vault 里的整段凭据 JSON
     * @return 查不到返回 null（不抛异常，不标账号失效）
     */
    fun query(spec: ChannelSpec, credential: String): Quota? {
        val token = ChannelCredentials.parse(spec.id, credential)?.accessToken.orEmpty()
        if (token.isBlank()) {
            Log.w(TAG, "${spec.id} 额度查询跳过：凭据里取不到 accessToken（len=${credential.length}）")
            return null
        }

        val result = runCatching {
            when (spec.id) {
                "lobsterai" -> lobsterai(token)
                "loomy" -> loomy(token)
                "raccoon" -> raccoon(token)
                "zcode" -> zcode(token)
                "gemini" -> gemini(token)
                "codebuddy" -> codebuddy(token, credential)
                "minimax" -> minimax(token, "https://agent.minimax.cn")
                "minimaxintl" -> minimax(token, "https://agent.minimax.io")
                "cline" -> null   // Cline 无公开余额接口，只有用量统计
                "trae" -> trae(token, credential)
                "qoder", "qodercn" -> qoder(token, credential, spec.id == "qodercn")
                else -> null
            }
        }.onFailure {
            Log.w(TAG, "${spec.id} 额度查询失败：${it.message}")
        }.getOrNull()
        // 只在查不到时留一行，正常查到不必刷日志（否则每次开面板都打一条）
        if (result == null) Log.i(TAG, "${spec.id} 额度查询无结果")
        return result
    }

    // ================= 各渠道实现 =================

    /** LobsterAI：profile-summary 里带积分 */
    private fun lobsterai(token: String): Quota? {
        val resp = getJson(
            "https://lobsterai-server.youdao.com/api/user/profile-summary",
            token,
            mapOf("Accept" to "application/json"),
        ) ?: return null
        val data = resp.optJSONObject("data") ?: resp

        val credits = pickNum(
            data, "credits", "credit", "points", "balance", "remainingCredits",
        )
        if (credits == null) return null

        val paid = data.optBoolean("isPaid", false)
        return Quota(
            amount = credits,
            unit = "积分",
            label = "剩余 ${fmt(credits)} 积分",
            detail = if (paid) "会员账号" else "免费账号",
        )
    }

    /**
     * Loomy：积分（永久 + 每日赠送）。
     *
     * ⚠️ 端点**不是** `/user/credits`（那个 404）。
     * 真实端点是 `/points/records`，而且它本质上是「积分流水列表」接口 ——
     * 取 `pageSize=1` 顺便把汇总字段带回来（实测返回）：
     *
     * ```json
     * {"code":"000000","data":{
     *    "balance":5000,          // 永久积分
     *    "dailyBalance":4996,     // 今日剩余赠送
     *    "availableBalance":9996, // 可用合计
     *    "list":[...]             // 最近一条流水
     * }}
     * ```
     *
     * 鉴权是裸 `token:` 头，不是 Bearer —— 和目录端点一样（Loomy 全站如此）。
     */
    private fun loomy(token: String): Quota? {
        val resp = getJson(
            "https://loomyad.xunfei.cn/api/v1/points/records?pageNo=1&pageSize=1&recordType=all",
            token,
            mapOf("Accept" to "application/json", "token" to token),
            useBearer = false,
        ) ?: return null
        val data = resp.optJSONObject("data") ?: resp

        val permanent = pickNum(data, "balance")
        val daily = pickNum(data, "dailyBalance")
        val available = pickNum(data, "availableBalance")
            ?: permanent?.let { p -> p + (daily ?: 0.0) }
            ?: return null

        // 主数值用「可用合计」—— 那才是用户真正能花掉的
        return Quota(
            amount = available,
            unit = "积分",
            label = "剩余 ${fmt(available)} 积分",
            detail = buildString {
                if (permanent != null) append("永久 ${fmt(permanent)}")
                if (daily != null && daily > 0) {
                    if (isNotEmpty()) append(" · ")
                    append("今日 ${fmt(daily)}")
                }
            },
        )
    }

    /**
     * Raccoon：积分。
     *
     * ⚠️ 字段名是 `available_points`（实测返回）：
     * ```json
     * {"code":0,"data":{"available_points":5513,"reward_points":5513,
     *   "topup_points":0,"daily_points":0,"total_chargeable_points":5513}}
     * ```
     * 以前只找 `points` / `balance`，一个都命中不了，于是永远「查不到」。
     *
     * 用 `available_points` 而不是 `total_chargeable_points`：
     * 前者是**当前可用**，后者含已冻结/预留的部分。
     */
    private fun raccoon(token: String): Quota? {
        val resp = getJson(
            "https://xiaohuanxiong.com/api/web/points/v1/balance",
            token,
            mapOf(
                "X-Client-Platform" to "desktop-windows",
                "X-Raccoon-Language" to "zh",
                "X-Client-Version" to "v1.0.35",
            ),
        ) ?: return null
        val data = resp.optJSONObject("data") ?: resp

        val available = pickNum(
            data, "available_points", "availablePoints",
            "points", "balance", "credits",
        ) ?: return null

        val reward = pickNum(data, "reward_points", "rewardPoints")
        val topup = pickNum(data, "topup_points", "topupPoints")
        val daily = pickNum(data, "daily_points", "dailyPoints")

        return Quota(
            amount = available,
            unit = "积分",
            label = "剩余 ${fmt(available)} 积分",
            detail = buildString {
                // 只列非零的来源，避免「充值 0 · 赠送 0」这种噪音
                if (reward != null && reward > 0) append("赠送 ${fmt(reward)}")
                if (topup != null && topup > 0) {
                    if (isNotEmpty()) append(" · ")
                    append("充值 ${fmt(topup)}")
                }
                if (daily != null && daily > 0) {
                    if (isNotEmpty()) append(" · ")
                    append("今日 ${fmt(daily)}")
                }
            },
        )
    }

    /** ZCode：按自然日结算，billing/balance 回当日桶 */
    private fun zcode(token: String): Quota? {
        val resp = getJson(
            "https://zcode.z.ai/api/v1/zcode-plan/billing/balance",
            token,
            mapOf(
                "Accept" to "application/json",
                "X-App-Version" to "3.14.3",
            ),
        ) ?: return null
        val data = resp.optJSONObject("data") ?: resp

        val balance = pickNum(data, "balance", "remaining", "credits", "amount")
            ?: return null
        val limit = pickNum(data, "total", "limit", "quota")
        return Quota(
            amount = balance,
            unit = "额度",
            label = if (limit != null && limit > 0) {
                "今日剩余 ${fmt(balance)} / ${fmt(limit)}"
            } else {
                "今日剩余 ${fmt(balance)}"
            },
            detail = "按自然日重置",
        )
    }

    /** Gemini：quota summary 回的是各模型的剩余百分比 */
    private fun gemini(token: String): Quota? {
        // 端点用 daily；sandbox 作兜底
        for (host in listOf(
            "https://daily-cloudcode-pa.googleapis.com",
            "https://daily-cloudcode-pa.sandbox.googleapis.com",
        )) {
            val resp = postJson(
                "$host/v1internal:retrieveUserQuotaSummary",
                token,
                JSONObject(),
                mapOf(
                    "User-Agent" to "antigravity/4.3.0 (cmdc-pak)",
                    "x-client-name" to "antigravity",
                    "x-client-version" to "4.3.0",
                    "x-machine-id" to "cmdc-pak",
                    "x-vscode-sessionid" to "proxy",
                ),
            ) ?: continue

            val buckets = resp.optJSONArray("buckets")
                ?: resp.optJSONArray("quotaBuckets")
                ?: continue
            if (buckets.length() == 0) continue

            // 取剩余比例最小的那一桶 —— 那才是真正的瓶颈
            var worstPct = 101.0
            var worstName = ""
            for (i in 0 until buckets.length()) {
                val b = buckets.optJSONObject(i) ?: continue
                val pct = pickNum(b, "remainingFraction", "remainingPercent", "percent")
                    ?: continue
                val name = b.optString("model", b.optString("name", "默认"))
                // 上游可能给 0..1 的小数，也可能给 0..100
                val asPercent = if (pct <= 1.0) pct * 100 else pct
                if (asPercent < worstPct) {
                    worstPct = asPercent
                    worstName = name.substringAfterLast('/')
                }
            }
            if (worstPct > 100) continue

            return Quota(
                amount = worstPct,
                unit = "%",
                label = "剩余额度 ${worstPct.toInt()}%",
                detail = if (worstName.isNotBlank()) "最紧：$worstName" else "",
            )
        }
        return null
    }

    /** CodeBuddy：资源包 + 账单通知 */
    private fun codebuddy(token: String, credential: String): Quota? {
        val raw = runCatching { JSONObject(credential) }.getOrNull()
        val uid = raw?.optString("uid", "")?.takeIf { it.isNotBlank() }
        val enterpriseId = raw?.optString("enterprise_id", "")?.takeIf { it.isNotBlank() }
        val domain = raw?.optString("domain", "")?.takeIf { it.isNotBlank() }

        val headers = mutableMapOf<String, String>()
        uid?.let { headers["X-User-Id"] = it }
        enterpriseId?.let {
            headers["X-Enterprise-Id"] = it
            headers["X-Tenant-Id"] = it
        }
        domain?.let { headers["X-Domain"] = it }

        val resp = postJson(
            "https://www.codebuddy.cn/v2/billing/meter/get-user-resource",
            token,
            JSONObject().apply {
                put("PageNumber", 1)
                put("PageSize", 50)
                put("ProductCode", "p_tcaca")
                put(
                    "Status",
                    org.json.JSONArray().put(0).put(3)
                )
            },
            headers,
        ) ?: return null

        val data = resp.optJSONObject("data") ?: resp
        val list = data.optJSONArray("records")
            ?: data.optJSONArray("list")
            ?: data.optJSONArray("items")

        if (list != null && list.length() > 0) {
            // 汇总所有资源包的剩余量
            var total = 0.0
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                total += pickNum(
                    item, "remaining", "balance", "leftAmount", "remainAmount",
                ) ?: 0.0
            }
            return Quota(
                amount = total,
                unit = "额度",
                label = "剩余 ${fmt(total)} 额度",
                detail = "${list.length()} 个资源包",
            )
        }

        val total = pickNum(data, "remaining", "balance", "total") ?: return null
        return Quota(amount = total, unit = "额度", label = "剩余 ${fmt(total)} 额度")
    }

    /**
     * MiniMax：积分明细。
     *
     * ⚠️ 端点以前写的是 `agent.minimax.cn/mavis/api/v1/user/balance`，
     * 那是**推理**主机上的路径，余额根本不在那儿（必 404，于是卡片上
     * 永远看不到 MiniMax 的额度）。
     *
     * 正确位置（OFM 3.0 的 `MINIMAX_CREDIT_DETAILS_PATH`）：
     *   `${product.apiHost}/minimax-cloud/api/v1/credit/details`
     * 而 `apiHost` = **agent.minimax.cn** —— 注意 it 与 OAuth 主机不同，
     * `account.minimax.cn` 只签发令牌，额度接口在 apiHost 上。
     * （我一开始也把这里写成了 account，实测同 404。）
     *
     * ⚠️ 响应结构也与早期假设不同。实测（2026-12-06）返回的是一个
     * **明细数组**，不是汇总对象：
     *   {"details":[{"credit_type":2,"granted_amount":"1000.00",
     *                "remaining_amount":"1000.00","consumed_amount":"0.00",
     *                "expire_at_ms":1799078400000}, ...]}
     * 数值还是**字符串**，且分多笔（每笔一笔发放、各自有到期时间）。
     * 早期按单个对象找 `credits` / `balance` 永远拿不到值 ——
     * 这才是「MiniMax 查不到积分」的真正原因，不是主机写错。
     * 现在改为累加 details 里每笔的 remaining_amount。
     */
    private fun minimax(token: String, apiHost: String = "https://agent.minimax.cn"): Quota? {
        val resp = getJson(
            "$apiHost/minimax-cloud/api/v1/credit/details",
            token,
            mapOf("Accept" to "application/json"),
        ) ?: return null

        // 明细数组可能在根上，也可能裹在 data 里
        val details = resp.optJSONArray("details")
            ?: resp.optJSONObject("data")?.optJSONArray("details")

        if (details != null && details.length() > 0) {
            var remaining = 0.0
            var granted = 0.0
            var consumed = 0.0
            var active = 0
            val now = System.currentTimeMillis()
            for (i in 0 until details.length()) {
                val d = details.optJSONObject(i) ?: continue
                val remain = pickNum(d, "remaining_amount", "remainingAmount") ?: 0.0
                val grant = pickNum(d, "granted_amount", "grantedAmount") ?: 0.0
                val used = pickNum(d, "consumed_amount", "consumedAmount") ?: 0.0
                // 已过期的包不再计入可用额度
                val expire = d.optLong("expire_at_ms", 0L)
                if (expire > 0 && expire < now) continue
                if (remain > 0) active++
                remaining += remain
                granted += grant
                consumed += used
            }
            if (granted <= 0.0 && remaining <= 0.0) return null
            return Quota(
                amount = remaining,
                unit = "积分",
                label = "剩余 ${fmt(remaining)} 积分",
                detail = buildString {
                    if (consumed > 0) append("已用 ${fmt(consumed)}")
                    if (granted > 0) {
                        if (isNotEmpty()) append(" · ")
                        append("总量 ${fmt(granted)}")
                    }
                    if (active > 1) {
                        if (isNotEmpty()) append(" · ")
                        append("$active 笔")
                    }
                },
            )
        }

        // 兜底：万一上游换成汇总对象，仍按老字段找一遍
        val data = resp.optJSONObject("data") ?: resp
        val remaining = pickNum(
            data, "remaining", "remain", "balance", "credits",
            "available_credits", "availableCredits", "total_credits", "totalCredits",
            "credit",
        ) ?: return null

        val used = pickNum(data, "used", "used_credits", "usedCredits", "consumed")
        val total = pickNum(data, "total", "quota", "limit")

        return Quota(
            amount = remaining,
            unit = "积分",
            label = "剩余 ${fmt(remaining)} 积分",
            detail = buildString {
                if (used != null && used > 0) append("已用 ${fmt(used)}")
                if (total != null && total > 0) {
                    if (isNotEmpty()) append(" · ")
                    append("总量 ${fmt(total)}")
                }
            },
        )
    }

    /**
     * TRAE：额度 = 积分余额。
     *
     * 【12.2 重写】原来这里只发 Authorization 就去请求 ent_usage，
     * 结果一直被 401，界面上表现成「查不到积分」。
     * 真正的原因是 TRAE 要一整套设备指纹头，其中三个值由 userId 派生 ——
     * 那些逻辑已经抽到 [TraeCredits]，这里只负责翻译成 [Quota]。
     */
    private fun trae(token: String, credential: String): Quota? {
        val balance = TraeCredits.fetchBalance(credential) ?: return null
        if (balance.total <= 0 && balance.packs.isEmpty()) return null
        return Quota(
            amount = balance.total,
            unit = "积分",
            label = balance.label(),
        )
    }

    /**
     * Qoder（国际版 / 中国版）：Credits 余额。
     *
     * 端点取自 OFM 3.0 的 `qoder-credits`：
     *   GET {openApiBase}/sash/api/v2/me/usage
     *
     * 两个必带头：
     *   · `Authorization: Bearer <token>`
     *   · `Cosy-ClientType: 10` —— 桌面端身份。服务端据此走「活动下发」
     *     分支，不带的话拿到的是空 usage（不是 401，是**静默空**，
     *     所以这个头很容易漏掉而不自知）。
     *
     * 响应结构：
     * ```json
     * {"displayMode":"personal","qoderUsage":{
     *    "userQuota":{"total":500,"used":120,"remaining":380,"unit":"credits"},
     *    "addOnQuota":{...},
     *    "dedicatedResourcePackages":[{"name":"...","total":..,"remaining":..}]
     * }}
     * ```
     * 企业账号（`displayMode == "enterprise"`）返回 null：那套额度不是
     * 按 credits 计的，硬拗成一句话只会误导。
     */
    private fun qoder(token: String, credential: String, isCnChannel: Boolean): Quota? {
        // ⚠️ 以前靠凭据里的 `region` 字段判断国内/国际，但实测凭据里
        // 根本没有 region（只有 security_oauth_token / machine_id / uid 等），
        // 于是中国版账号一直被打到国际主机 openapi.qoder.sh 上 ——
        // 这就是「Qoder 中国版看不到积分」的原因（那边直接 401）。
        // 现在以渠道 id 为准；region 只在显式写了值时作为补充。
        val regionCn = runCatching {
            JSONObject(credential).optString("region", "")
        }.getOrDefault("") == "cn"
        val isCn = isCnChannel || regionCn

        val openApi = if (isCn) "https://openapi.qoder.com.cn" else "https://openapi.qoder.sh"

        // 令牌只打前 12 位：排查「用的是哪份凭据」够用，又不至于把整串令牌写进日志
        Log.i(TAG, "qoder 查询 token=${token.take(12)}… len=${token.length} host=$openApi")
        val resp = getJson(
            "$openApi/sash/api/v2/me/usage",
            token,
            mapOf(
                "Cosy-ClientType" to "10",
                "User-Agent" to "Qoder",
                "Accept" to "application/json",
            ),
        ) ?: return null

        if (resp.optString("displayMode") == "enterprise") return null

        val usage = resp.optJSONObject("qoderUsage") ?: run {
            Log.w(TAG, "qoder 响应里没有 qoderUsage：${resp.toString().take(200)}")
            return null
        }

        var remaining = 0.0
        var total = 0.0
        var packages = 0
        val parts = ArrayList<String>()

        // 主套餐额度
        usage.optJSONObject("userQuota")?.let { q ->
            val r = pickNum(q, "remaining") ?: run {
                val t = pickNum(q, "total") ?: 0.0
                val u = pickNum(q, "used") ?: 0.0
                (t - u).coerceAtLeast(0.0)
            }
            val t = pickNum(q, "total") ?: 0.0
            if (t > 0 || r > 0) {
                remaining += r
                total += t
                packages++
                parts.add("套餐 ${fmt(r)}")
            }
        }

        // 加量包
        usage.optJSONObject("addOnQuota")?.let { q ->
            val r = pickNum(q, "remaining") ?: run {
                val t = pickNum(q, "total") ?: 0.0
                val u = pickNum(q, "used") ?: 0.0
                (t - u).coerceAtLeast(0.0)
            }
            if (r > 0) {
                remaining += r
                total += pickNum(q, "total") ?: 0.0
                packages++
                parts.add("加量 ${fmt(r)}")
            }
        }

        // 专用资源包
        usage.optJSONArray("dedicatedResourcePackages")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val r = pickNum(item, "remaining") ?: run {
                    val t = pickNum(item, "total") ?: 0.0
                    val u = pickNum(item, "used") ?: 0.0
                    (t - u).coerceAtLeast(0.0)
                }
                if (r > 0) {
                    remaining += r
                    total += pickNum(item, "total") ?: 0.0
                    packages++
                }
            }
        }

        if (packages == 0) {
            Log.w(TAG, "qoder 额度全为 0（userQuota/addOn 都空）：${usage.toString().take(300)}")
            return null
        }

        return Quota(
            amount = remaining,
            unit = "Credits",
            label = "剩余 ${fmt(remaining)} Credits",
            detail = buildString {
                if (total > 0) append("总量 ${fmt(total)}")
                if (parts.isNotEmpty()) {
                    if (isNotEmpty()) append(" · ")
                    append(parts.joinToString(" · "))
                }
                if (packages > 1) {
                    if (isNotEmpty()) append(" · ")
                    append("$packages 个额度包")
                }
            },
        )
    }

    // ================= 工具 =================

    /** 数值可以是 number 也可以是数字字符串，两种都接受 */
    private fun pickNum(o: JSONObject, vararg keys: String): Double? {
        for (k in keys) {
            if (!o.has(k) || o.isNull(k)) continue
            val v = o.opt(k)
            val d = when (v) {
                is Number -> v.toDouble()
                is String -> v.trim().toDoubleOrNull()
                else -> null
            }
            if (d != null && d.isFinite()) return d
        }
        return null
    }

    /** 整数不带小数点，小数保留一位 */
    private fun fmt(v: Double): String =
        if (v == v.toLong().toDouble()) v.toLong().toString()
        else String.format(java.util.Locale.US, "%.1f", v)

    private fun getJson(
        url: String,
        token: String,
        extra: Map<String, String> = emptyMap(),
        /**
         * 鉴权用 `Authorization: Bearer` 还是裸 `token:` 头。
         *
         * Loomy 全站只认裸 `token:`（目录端点、积分端点都是），
         * 发 Bearer 会回 HTTP 200 + `code 100002 缺少 token` —— 静默失败。
         */
        useBearer: Boolean = true,
    ): JSONObject? = requestJson(url, "GET", token, null, extra, useBearer)

    private fun postJson(
        url: String,
        token: String,
        body: JSONObject,
        extra: Map<String, String> = emptyMap(),
        useBearer: Boolean = true,
    ): JSONObject? = requestJson(url, "POST", token, body.toString(), extra, useBearer)

    private fun requestJson(
        url: String,
        method: String,
        token: String,
        body: String?,
        extra: Map<String, String>,
        useBearer: Boolean = true,
    ): JSONObject? = runCatching {
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT
            readTimeout = READ
            setRequestProperty("Accept", "application/json")
            if (useBearer) setRequestProperty("Authorization", "Bearer $token")
            else setRequestProperty("token", token)
            extra.forEach { (k, v) -> setRequestProperty(k, v) }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        if (body != null) {
            java.io.OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
        }
        if (conn.responseCode !in 200..299) {
            // 401/403 多半是令牌失效（需要重新登录或续期），
            // 404 通常是端点变了。日志留 HTTP 码 + URL，排查时够用。
            Log.w(TAG, "HTTP ${conn.responseCode} $url")
            return null
        }
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        if (text.isBlank()) null else JSONObject(text)
    }.getOrNull()
}
