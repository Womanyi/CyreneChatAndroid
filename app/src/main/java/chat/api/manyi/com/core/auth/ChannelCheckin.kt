package chat.api.manyi.com.core.auth

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 每日签到
 *
 * 按约定采用「打开应用时检查一次」的方式，不用后台定时任务：
 *   · 省电、不占 WorkManager 配额
 *   · 系统对后台任务限制越来越严，定时拉起并不可靠
 *   · 用户真正用得上额度的时候，本来就是他打开应用的时候
 *
 * 记录「上次执行日期」到 ChannelStore，同一天只跑一次。
 *
 * ## 哪些渠道能签到
 *
 * 由 [ChannelSpec.supportsCheckin] 决定。目前 Loomy、Raccoon、CodeBuddy
 * 有每日领取。其余渠道没有签到这个概念，直接跳过 ——
 * 不去猜一个不存在的接口，那只会产生一堆 404 日志。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object ChannelCheckin {

    private const val TAG = "ChannelCheckin"

    /** 一条签到结果 */
    data class Outcome(
        val channelId: String,
        val ok: Boolean,
        val message: String,
    )

    /** 汇总，供界面决定要不要提示用户 */
    data class Summary(
        val ranToday: Boolean,
        val outcomes: List<Outcome>,
    ) {
        val successCount: Int get() = outcomes.count { it.ok }
        val total: Int get() = outcomes.size
        val hasAny: Boolean get() = outcomes.isNotEmpty()

        /** 给用户看的一句话 */
        fun describe(): String = when {
            !hasAny -> ""
            successCount == 0 -> "签到未成功（$total 个渠道）"
            successCount == total -> "$successCount 个渠道签到成功"
            else -> "$successCount/$total 个渠道签到成功"
        }
    }

    /**
     * 打开应用时调用。
     *
     * 三重前置条件，任一不满足就直接返回空：
     *   1. 总开关打开且已确认风险
     *   2. 用户没关掉自动签到
     *   3. 今天还没跑过
     */
    fun runIfDue(context: Context): Summary {
        val manager = ChannelManager(context)

        if (!manager.isActive) return Summary(false, emptyList())
        if (!manager.store.autoCheckin) return Summary(false, emptyList())

        val today = todayString()
        if (manager.store.lastCheckinDate == today) return Summary(false, emptyList())

        // 只跑「有签到能力 + 有账号」的渠道
        val targets = Channels.checkinCapable.filter {
            manager.store.countOf(it.id) > 0
        }
        if (targets.isEmpty()) {
            // 没有任何可签到的渠，也记一次日期，避免每次启动都重算
            manager.store.lastCheckinDate = today
            return Summary(false, emptyList())
        }

        val outcomes = ArrayList<Outcome>()
        targets.forEach { spec ->
            outcomes.add(runOne(manager, spec))
        }

        manager.store.lastCheckinDate = today
        return Summary(true, outcomes)
    }

    /**
     * 手动签到（不检查「今天跑过没有」）。
     *
     * 和 [runIfDue] 的区别只在**去重**：那个是启动时自动跑的，
     * 必须保证一天一次；这个是用户主动点的，点几次就该跑几次 ——
     * 用户点它通常是因为「刚才自动签到好像没成功」，这时候拿
     * 本地的 lastCheckinDate 把人挡回去，只会让人更困惑。
     *
     * 仍然尊重总开关：没确认风险时不发任何网络请求。
     */
    fun runManually(context: Context): Summary {
        val manager = ChannelManager(context)
        if (!manager.isActive) {
            return Summary(false, listOf(Outcome("", false, "尚未开启渠道账号（先去设置里确认风险并开启）")))
        }

        val specs = Channels.checkinCapable.filter { manager.store.countOf(it.id) > 0 }
        if (specs.isEmpty()) {
            return Summary(false, listOf(Outcome("", false, "没有可签到的渠道账号")))
        }

        val outcomes = specs.map { runOne(manager, it) }
        manager.store.lastCheckinDate = todayString()
        return Summary(true, outcomes)
    }

    /** 某个渠道能否签到（界面根据它决定显不显示按钮） */
    fun canCheckin(channelId: String): Boolean =
        Channels.checkinCapable.any { it.id == channelId }

    /**
     * 对一个渠道签到。
     *
     * 逐账号尝试（可能有多个账号，各自的额度独立）。
     */
    private fun runOne(manager: ChannelManager, spec: ChannelSpec): Outcome {
        val accounts = manager.accountsOf(spec.id).filter { it.enabled }
        if (accounts.isEmpty()) {
            return Outcome(spec.id, false, "没有可用账号")
        }

        var success = 0
        var lastError = ""

        accounts.forEach { acct ->
            val secret = manager.secretOf(acct)
            if (secret.isBlank()) {
                lastError = "凭据已丢失"
                return@forEach
            }

            try {
                val claimed = doCheckin(spec, secret, acct) { next ->
                    // 命中 9074 后设备指纹要换代，写回账号才能在后续推理里生效
                    manager.store.updateAccount(acct.id) { it.copy(deviceGeneration = next) }
                }
                if (claimed) {
                    manager.store.markCheckin(acct.id)
                    success++
                } else {
                    // 请求成功但今天已领过，不算失败
                    manager.store.markCheckin(acct.id)
                    success++
                }
            } catch (e: ChannelException) {
                lastError = e.message ?: "签到失败"
                if (e.expired) {
                    manager.reportFailure(acct.id, "签到失败：凭据失效", expired = true)
                }
            } catch (e: Throwable) {
                lastError = e.message ?: "签到失败"
            }
        }

        return if (success > 0) {
            Outcome(spec.id, true, "$success 个账号已签到")
        } else {
            Outcome(spec.id, false, lastError.ifBlank { "签到失败" })
        }
    }

    /**
     * 真正发签到请求。
     *
     * 各渠道的签到端点不同，这里按 id 分派。
     * 尚未确认端点的渠道直接抛异常 —— 不去猜一个 URL，
     * 那只会让日志里出现一堆无意义的 404。
     */
    private fun doCheckin(
        spec: ChannelSpec,
        secretJson: String,
        account: ChannelAccount,
        rotate: ((Int) -> Unit)? = null,
    ): Boolean {
        val cred = ChannelCredentials.parse(spec.id, secretJson)
            ?: throw ChannelException("凭据无法解析")
        val token = cred.accessToken

        return when (spec.id) {
            // TRAE：每日签到领积分（12.2 新增）。
            //
            // 端点与设备指纹算法对齐 dsh-free-model 3.4.0：
            //   POST /trae/api/v2/ug/checkin_credits/claim
            // 全部细节（含三个由 userId 派生的头）都在 [TraeCredits] 里。
            "trae" -> TraeCredits.claimDaily(secretJson, account.deviceGeneration, rotate)
            // Loomy：每日额度领取。
            //
            // 端点取自 OFM 3.0（pack.js 的 claimLoomyDailyQuota）：
            //   POST {LOOMY_API_BASE}/points/first-login
            //   LOOMY_API_BASE = "https://loomyad.xunfei.cn/api/v1"
            //
            // 鉴权头是裸 token（`token: <access_token>`），不是 Bearer ——
            // 这是讯飞侧的约定，带 Bearer 会 401。
            //
            // ⚠️ 两个实测坑（2026-12-06 用真实令牌打过）：
            //   1. `code` 是**字符串** "000000"，不是数字 0。
            //      用 optInt 读会拿不到值而回退默认 0，恰好也「成功」，
            //      但一旦真出错同样回退成 0，错误就被吞掉了。
            //      所以这里用 optString 比对 "000000"。
            //   2. 提示语字段叫 `desc`，不叫 `message`。
            // 响应样例：
            //   {"code":"000000","desc":"成功","data":{
            //     "alreadyProcessed":true,"dailyQuota":5000,"dailyConsumed":0,...}}
            "loomy" -> {
                val resp = ChannelHttp.postJson(
                    "https://loomyad.xunfei.cn/api/v1/points/first-login",
                    org.json.JSONObject(),
                    mapOf(
                        "Accept" to "application/json",
                        "token" to token,
                    ),
                )
                val code = resp.optString("code", "")
                val ok = code == "000000" || code == "0"
                if (!ok) return false
                // alreadyProcessed = 今天已经初始化过，额度已在账上 —— 算成功，
                // 不是失败（用户要的结果「今天有额度」已经成立）。
                true
            }

            // Raccoon（小浣熊）：领取「桌面端登录奖励」。
            //
            // 端点取自 OFM 3.0（claimRaccoonLoginReward）：
            //   POST {RACCOON_API_BASE}/api/web/desktop/v1/login/points/grant
            //
            // 注意语义：这是**每号一次**的登录奖励，不是每日签到。
            // 实测响应：
            //   {"biz_code":"OK","code":0,"message":"success",
            //    "data":{"granted":false,"popup":null}}
            // granted=false 表示此前已领过 —— 对用户而言「奖励已在账上」，
            // 应当算成功，而不是红色报错（OFM 也是按 already-claimed 处理的）。
            "raccoon" -> {
                val resp = ChannelHttp.postJson(
                    "https://xiaohuanxiong.com/api/web/desktop/v1/login/points/grant",
                    org.json.JSONObject(),
                    mapOf(
                        "Authorization" to "Bearer $token",
                        "Accept" to "application/json",
                    ),
                )
                if (resp.optInt("code", -1) != 0) return false
                // code==0 就代表请求被正确受理；granted 只区分「这次发的」
                // 还是「之前发过」，两种都不该报错。
                true
            }

            // CodeBuddy 没有签到：OFM 3.0 的渠道定义里不存在任何 claim/signin
            // 端点，我们早期凭猜测写了一个 `/api/user/daily-claim`，
            // 必然是 404。与其每次点了都报错，不如让 canCheckin 直接返回 false。
            // 分支保留只为防御：万一旧配置里还留着 supportsCheckin = true。

            // MiniMax：先查状态，未领取再 claim。
            //
            // 端点与主机都取自 OFM 3.0（fetchMinimaxSigninStatus /
            // claimMinimaxDailyCheckin）：
            //   GET  {apiHost}/minimax-cloud/api/v1/signin/status
            //   POST {apiHost}/minimax-cloud/api/v1/signin/claim
            // apiHost 是 **agent.minimax.cn**（推理与签到同主机），
            // account.minimax.cn 只负责 OAuth —— 这里我之前写反了，
            // 签到请求发到 account 主机必然 404。
            //
            // 两个端点都必须带 timezone_id：签到按用户本地日期算，
            // 不带会拿到按服务器时区算的面板，跨天边界会判错。
            //
            // 实测面板结构（2026-12-06）：
            //   {"data":{"scene":3,"days":[
            //      {"day_no":1,"points":400,"status":2,"is_today":true}, ...]}}
            // 字段是 `is_today`（下划线）与数字 `status`，
            // 枚举见 OFM：1=Upcoming 2=Claimable 3=Claimed 4=Disabled。
            // 我之前按 `today` / 字符串 "claimed" 判断，两种都取不到，
            // 于是「今天已签」永远识别不出来，每次都会重复请求 claim。
            "minimax", "minimaxintl" -> {
                // 【14.7】国际版走 agent.minimax.io，国内版走 agent.minimax.cn（与 OFM 3.2.6 的
                // product.apiHost 一致）；签到端点路径不变。
                val host = if (spec.id == "minimaxintl") "https://agent.minimax.io" else "https://agent.minimax.cn"
                val tz = java.util.TimeZone.getDefault().id
                val headers = mapOf(
                    "Authorization" to "Bearer $token",
                    "Accept" to "application/json",
                )

                val status = runCatching {
                    ChannelHttp.get(
                        "$host/minimax-cloud/api/v1/signin/status?timezone_id=$tz",
                        headers
                    )
                }.getOrNull()

                // 今天已领 → 直接算成功，不再发 claim
                val todayStatus = status?.let { s -> minimaxTodayStatus(s) }
                if (todayStatus == MINIMAX_STATUS_CLAIMED) return true

                val resp = ChannelHttp.postJson(
                    "$host/minimax-cloud/api/v1/signin/claim?timezone_id=$tz",
                    org.json.JSONObject(),
                    headers,
                )
                // claim_result: 1 = 领取成功，2 = 今天已领（都算达成目标）
                val data = resp.optJSONObject("data") ?: resp
                when (data.optInt("claim_result", -1)) {
                    MINIMAX_CLAIMED, MINIMAX_ALREADY -> true
                    // 没有 claim_result 字段时退回状态码判断
                    else -> resp.optJSONObject("base_resp")?.optInt("status_code", -1) == 0
                }
            }

            else -> throw ChannelException("${spec.displayName} 暂不支持每日签到")
        }
    }

    /**
     * 从 MiniMax 签到面板里取出「今天」的状态值。
     *
     * 面板可能裹在 `data.panel` 里，也可能直接是 `data`。
     * 找不到 is_today 项就返回 -1（视为未知，调用方会照常尝试 claim）。
     */
    private fun minimaxTodayStatus(resp: org.json.JSONObject): Int {
        val data = resp.optJSONObject("data") ?: resp
        val panel = data.optJSONObject("panel") ?: data
        val days = panel.optJSONArray("days") ?: return -1
        for (i in 0 until days.length()) {
            val d = days.optJSONObject(i) ?: continue
            if (d.optBoolean("is_today") || d.optBoolean("today")) {
                return d.optInt("status", -1)
            }
        }
        return -1
    }

    // OFM 的 MINIMAX_SIGNIN_STATUS：1=Upcoming 2=Claimable 3=Claimed 4=Disabled
    private const val MINIMAX_STATUS_CLAIMED = 3

    /** OFM 的 MINIMAX_CLAIM_RESULT 枚举：1 = 领取成功，2 = 今天已领 */
    private const val MINIMAX_CLAIMED = 1
    private const val MINIMAX_ALREADY = 2

    /** 本地日期串 yyyy-MM-dd，用于判断「今天跑过没有」 */
    private fun todayString(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
}
