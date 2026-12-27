package chat.api.manyi.com.core.auth

import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

/**
 * TRAE 的积分余额与每日签到
 *
 * ## 为什么单独一个文件
 *
 * TRAE 这两件事不是「发个 GET 就完事」—— 它要求一整套**设备指纹头**，
 * 其中三个值（X-Device-Id / X-Market-User-Id / Vscode-Sessionid）
 * 是从 userId **确定性派生**出来的，不是随机值。
 *
 * 早先的实现只发了 Authorization，结果：
 *   · 积分端点回 401（日志里就是「额度查询无结果」）
 *   · 签到端点压根没做，界面连按钮都没有
 *
 * ## 三个派生值怎么来的
 *
 * 这套算法对齐 dsh-free-model 3.4.0 的 `channel-pack/src/trae.ts`：
 *
 * ```
 *   seededStream(userId, salt, n) =
 *     反复 hash("salt:userId" + 4字节大端计数器) 拼够 n 字节
 *
 *   X-Device-Id          = 取 "devid" 流的 n=15 字节，每位 %10 → 15 位数字
 *   X-Market-User-Id     = 取 "market" 流 16 字节，改成 UUID v4 布局再格式化
 *   Vscode-Sessionid     = 取 "sess" 流 32 字节，转 64 位十六进制
 * ```
 *
 * 关键在于**同一个 userId 每次派生出同一套值** —— 上游靠这个认「还是同一台设备」。
 * 如果每次随机，会被判成新设备，签到奖励和积分都可能对不上。
 *
 * ## 接口清单（实测可用）
 *
 * ```
 * POST /trae/api/v2/ug/checkin_credits/status   查签到状态
 * POST /trae/api/v2/ug/checkin_credits/claim    执行签到
 * POST /trae/api/v2/pay/ide_user_ent_usage      查积分（body 要带 require_usage）
 * ```
 *
 * 注意 ent_usage 的请求体**不是空对象**，要 `{"require_usage":true,"req_source":2}`，
 * 否则返回里没有 usage 字段，算出来的「已用」永远是 0。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object TraeCredits {

    private const val TAG = "TraeCredits"

    private const val HOST = "https://api.trae.cn"
    private const val PATH_CHECKIN_STATUS = "/trae/api/v2/ug/checkin_credits/status"
    private const val PATH_CHECKIN_CLAIM = "/trae/api/v2/ug/checkin_credits/claim"
    private const val PATH_ENT_USAGE = "/trae/api/v2/pay/ide_user_ent_usage"

    private const val CONNECT_TIMEOUT = 15_000
    private const val READ_TIMEOUT = 25_000

    /** 一个积分包 */
    data class Pack(val name: String, val remaining: Double, val total: Double)

    /** 积分总览 */
    data class Balance(val total: Double, val packs: List<Pack>) {
        fun label(): String = buildString {
            append("剩余 ").append(fmt(total)).append(" 积分")
            if (packs.size == 1 && packs[0].name.isNotBlank()) {
                append("（").append(packs[0].name).append("）")
            }
        }
    }

    /** 签到状态 */
    data class CheckinState(
        val active: Boolean,
        val todayCheckedIn: Boolean,
        val streakDays: Int,
        val dailyCredit: Double,
        val totalCredits: Double,
    )

    // ---------------- 对外入口 ----------------

    /**
     * 查积分余额。
     *
     * @param credentialJson 渠道凭据原文（要能取到 access_token 与 uid）
     */
    fun fetchBalance(credentialJson: String): Balance? {
        val cred = ChannelCredentials.parse("trae", credentialJson) ?: run {
            Log.w(TAG, "凭据解析失败")
            return null
        }
        val uid = uidOf(credentialJson)
        if (uid.isBlank()) {
            Log.w(TAG, "凭据里没有 uid，无法构造设备身份 —— 请重新登录 TRAE")
            return null
        }

        val body = JSONObject().apply {
            put("require_usage", true)
            put("req_source", 2)
        }
        val resp = post(PATH_ENT_USAGE, cred.accessToken, uid, body) ?: return null

        val list = resp.optJSONArray("user_entitlement_pack_list") ?: run {
            Log.i(TAG, "响应里没有 user_entitlement_pack_list，key=${resp.keys().asSequence().toList()}")
            return null
        }
        if (list.length() == 0) return null

        val packs = mutableListOf<Pack>()
        var total = 0.0
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            val base = item.optJSONObject("entitlement_base_info") ?: continue
            val quota = base.optJSONObject("quota") ?: continue
            val limit = quota.optDouble("credits_limit", 0.0)
            if (limit <= 0) continue
            // usage 只有在请求体带 require_usage 时才有，缺了就当已用 0
            val used = item.optJSONObject("usage")?.optDouble("credits_amount", 0.0) ?: 0.0
            // 包名要用 display_desc —— base.name 实测是 undefined
            val name = base.optString("display_desc", "")
                .ifBlank { item.optString("display_desc", "") }
            val remaining = limit - used
            packs.add(Pack(name, remaining, limit))
            total += remaining
        }
        Log.i(TAG, "积分：总剩余 $total，包数 ${packs.size}")
        return Balance(total, packs)
    }

    /** 查签到状态 */
    fun fetchCheckinState(credentialJson: String): CheckinState? {
        val cred = ChannelCredentials.parse("trae", credentialJson) ?: return null
        val uid = uidOf(credentialJson)
        if (uid.isBlank()) {
            Log.w(TAG, "凭据里没有 uid，无法查签到")
            return null
        }
        val resp = post(PATH_CHECKIN_STATUS, cred.accessToken, uid, JSONObject()) ?: return null
        if (optCode(resp) != 0) {
            Log.i(TAG, "签到状态返回 code=${optCode(resp)}，视为不支持")
            return null
        }
        return CheckinState(
            active = resp.optBoolean("enable", false),
            todayCheckedIn = resp.optBoolean("checked_in", false),
            streakDays = resp.optInt("streak_days", 0),
            dailyCredit = resp.optDouble("credits", 0.0),
            totalCredits = resp.optDouble("total_credits", 0.0),
        )
    }

    /**
     * 执行签到。
     *
     * @param generation 当前设备指纹轮换代次
     * @param onRotate   命中 9074（设备被判异常）时回调新的代次，
     *                   由调用方持久化 —— 光签到成功不轮换，等于没解决风控
     * @return true = 签到成功或今天已签过
     */
    fun claimDaily(
        credentialJson: String,
        generation: Int = 0,
        onRotate: ((Int) -> Unit)? = null,
    ): Boolean {
        val cred = ChannelCredentials.parse("trae", credentialJson) ?: return false
        val uid = uidOf(credentialJson)
        if (uid.isBlank()) return false

        val resp = post(PATH_CHECKIN_CLAIM, cred.accessToken, uid, JSONObject()) ?: return false
        val code = optCode(resp)
        // 9074 = 今天已经签过，不算失败
        when (code) {
            0 -> {
                Log.i(TAG, "签到成功")
                return true
            }
            9074 -> {
                Log.i(TAG, "今天已经签过；命中设备风控，轮换指纹代次")
                onRotate?.invoke(generation + 1)
                return true
            }
            else -> {
                Log.w(TAG, "签到失败 code=$code msg=${resp.optString("message", "")}")
                return false
            }
        }
    }

    // ---------------- 设备指纹 ----------------

    /**
     * 把凭据里的 uid 取出来。
     *
     * 不同时期存的字段名不一样（uid / user_id / userId），都试一遍。
     */
    private fun uidOf(credentialJson: String): String {
        val obj = runCatching { JSONObject(credentialJson) }.getOrNull() ?: return ""
        return listOf("uid", "user_id", "userId", "sub", "account_id")
            .map { obj.optString(it, "") }
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
    }

    /**
     * 造出 TRAE 要求的整套请求头。
     *
     * 三个派生值必须由 userId 确定性地算出来，每次随机会被判成新设备。
     */
    private fun headers(token: String, uid: String): Map<String, String> = mapOf(
        "Content-Type" to "application/json",
        "Accept" to "*/*",
        "Accept-Language" to "zh-CN",
        "User-Agent" to "VSCode 1.107.1 (TRAE SOLO CN)",
        "Authorization" to "Cloud-IDE-JWT $token",
        "X-Market-Client-Id" to "VSCode 1.107.1",
        "X-Market-User-Id" to deriveMarketUserId(uid),
        "X-User-Region" to "CN",
        "X-Device-Id" to deriveDeviceId(uid),
        "X-Lgw-Req-Sdk-Type" to "3",
        "Package-Type" to "stable_cn",
        "X-Lscbd-Aid" to "787976",
        "X-Lscbd-Platform" to "windows",
        "App-Version" to "0.1.52",
        "X-Tt-Trace-Id" to "00-${randomHex(16)}-01",
        "Vscode-Sessionid" to deriveSessionId(uid),
        "X-Request-Id" to UUID.randomUUID().toString(),
        "Sec-Fetch-Dest" to "empty",
        "Sec-Fetch-Mode" to "no-cors",
        "Sec-Fetch-Site" to "none",
    )

    /** 15 位纯数字设备 id */
    fun deriveDeviceId(uid: String): String =
        seededStream(uid, "devid", 15).map { (it.toInt() and 0xFF) % 10 }.joinToString("")

    /** UUID v4 形状的 market user id */
    fun deriveMarketUserId(uid: String): String {
        val bs = seededStream(uid, "market", 16).map { it.toInt() and 0xFF }.toMutableList()
        bs[6] = (bs[6] and 0x0F) or 0x40
        bs[8] = (bs[8] and 0x3F) or 0x80
        val hex = bs.joinToString("") { "%02x".format(it) }
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
            "${hex.substring(16, 20)}-${hex.substring(20, 32)}"
    }

    /** 64 位十六进制会话 id */
    fun deriveSessionId(uid: String): String =
        seededStream(uid, "sess", 32).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /**
     * 确定性字节流。
     *
     * 对齐 JS 那边的实现：反复 `sha256("salt:seed" + 大端4字节计数器)`，
     * 把每次的摘要依次拼起来，取前 n 字节。
     */
    private fun seededStream(seed: String, salt: String, nBytes: Int): ByteArray {
        val prefix = "$salt:$seed"
        val md = MessageDigest.getInstance("SHA-256")
        val out = java.io.ByteArrayOutputStream()
        var counter = 0
        while (out.size() < nBytes) {
            md.reset()
            md.update(prefix.toByteArray(Charsets.UTF_8))
            md.update(
                byteArrayOf(
                    ((counter ushr 24) and 0xFF).toByte(),
                    ((counter ushr 16) and 0xFF).toByte(),
                    ((counter ushr 8) and 0xFF).toByte(),
                    (counter and 0xFF).toByte(),
                )
            )
            val digest = md.digest()
            val remain = nBytes - out.size()
            out.write(digest, 0, minOf(remain, digest.size))
            counter++
        }
        return out.toByteArray()
    }

    private fun randomHex(n: Int): String {
        val b = ByteArray((n + 1) / 2)
        java.security.SecureRandom().nextBytes(b)
        return b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }.take(n)
    }

    // ---------------- 请求 ----------------

    private fun post(
        path: String,
        token: String,
        uid: String,
        body: JSONObject,
    ): JSONObject? = runCatching {
        val conn = (URL(HOST + path).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT
            readTimeout = READ_TIMEOUT
            doOutput = true
            headers(token, uid).forEach { (k, v) -> setRequestProperty(k, v) }
        }
        java.io.OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
            it.write(body.toString())
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            val err = runCatching {
                conn.errorStream?.bufferedReader()?.use { r -> r.readText() }
            }.getOrNull().orEmpty()
            Log.w(TAG, "HTTP $code $path  ${err.take(200)}")
            return null
        }
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        if (text.isBlank()) null else JSONObject(text)
    }.getOrElse {
        Log.w(TAG, "请求异常 $path：${it.message}")
        null
    }

    /** 业务 code：可能是 number 也可能是 string */
    private fun optCode(o: JSONObject): Int {
        val raw = o.opt("code")
        return when (raw) {
            is Number -> raw.toInt()
            is String -> raw.trim().toIntOrNull() ?: -1
            null -> 0     // 没有 code 视为成功
            else -> -1
        }
    }

    private fun fmt(v: Double): String =
        if (v == v.toLong().toDouble()) v.toLong().toString() else "%.1f".format(v)
}
