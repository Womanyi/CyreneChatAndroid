package chat.api.manyi.com.core.auth

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * TRAE 用户信息（GetUserInfo）
 *
 * ## 为什么需要它
 *
 * 登录回调里的 `userInfo` 只给 `UserID` / `ScreenName` / `TenantID`，
 * 而 `ScreenName` 是服务端按 uid 自动生成的默认名（`用户26815487395` 这种），
 * 同一个渠道挂几个账号时，界面上完全分不清谁是谁。
 *
 * `GetUserInfo` 会额外下发**脱敏手机号**（`NonPlainTextMobile`）与
 * **脱敏邮箱**（`NonPlainTextEmail`），用它们才能把账号区分开。
 * 字段名是这两个「NonPlainText」前缀，不是常规的 Mobile / Email。
 *
 * ## 容错原则
 *
 * 拿不到手机号/邮箱**不算失败**：它们只是展示信息。登录流程里
 * 拿不到就退回 `ScreenName`，启动修复里拿不到就不动用户的昵称 ——
 * 绝不因为一个展示字段让登录或启动失败。
 *
 * 逐项对齐 dsh-our-free-model（OFM）的 `fetchUserContact` /
 * `parseTraeUserInfoResponse` / `traeDisplayNickname`。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object TraeUserInfo {

    private const val TAG = "TraeUserInfo"

    private const val OAUTH_HOST = "https://api.trae.com.cn"
    private const val USER_INFO_PATH = "/cloudide/api/v3/trae/GetUserInfo"
    private const val IDE_VERSION = "0.1.52"
    private const val CONNECT_TIMEOUT = 30_000
    private const val READ_TIMEOUT = 30_000

    /** 取到的联系信息（脱敏形态） */
    data class Contact(
        val phone: String,
        val email: String,
    ) {
        val hasAny: Boolean get() = phone.isNotBlank() || email.isNotBlank()
    }

    /**
     * 拉取脱敏手机号 / 邮箱。
     *
     * @return 拿到任意一项返回 [Contact]；都没有或请求失败返回 null
     *         （null 表示「确实没有」，调用方据此决定是否覆盖昵称）
     */
    fun fetch(accessToken: String): Contact? {
        if (accessToken.isBlank()) return null
        return runCatching {
            val conn = (URL(OAUTH_HOST + USER_INFO_PATH).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT
                readTimeout = READ_TIMEOUT
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "Trae/0.1.52")
                // 与推理一致：X-Cloudide-Token 必带，少一个就可能被拒
                setRequestProperty("X-Cloudide-Token", accessToken)
            }
            java.io.OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                it.write(JSONObject().apply {
                    put("ReqSource", "IDE")
                    put("IDEVersion", IDE_VERSION)
                }.toString())
            }
            val code = conn.responseCode
            if (code !in 200..299) return@runCatching null
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val resp = JSONObject(text)
            val data = resp.optJSONObject("Result")
                ?: resp.optJSONObject("result")
                ?: resp.optJSONObject("data")
                ?: return@runCatching null

            val phone = pick(data, "NonPlainTextMobile", "nonPlainTextMobile")
            val email = pick(data, "NonPlainTextEmail", "nonPlainTextEmail")
            if (phone.isBlank() && email.isBlank()) null else Contact(phone, email)
        }.getOrNull()
    }

    /**
     * 显示名：**脱敏手机号 > 脱敏邮箱 > 昵称 > uid > fallback**。
     *
     * 与 OFM 的 `traeDisplayNickname` 一致 —— 手机号区分度最高，
     * ScreenName 是服务端默认名、区分度最低，放在最后兜底。
     *
     * @param credentialJson 凭据原文（含 phone / email / nickname / uid）
     * @param fallbackId     账号 id，全都没有时用它
     */
    fun displayNickname(credentialJson: String, fallbackId: String = ""): String {
        val obj = runCatching { JSONObject(credentialJson) }.getOrNull() ?: return fallbackId

        listOf("phone", "NonPlainTextMobile").forEach { k ->
            obj.optString(k, "").trim().takeIf { it.isNotBlank() }?.let { return it }
        }
        listOf("email", "NonPlainTextEmail").forEach { k ->
            obj.optString(k, "").trim().takeIf { it.isNotBlank() }?.let { return it }
        }
        listOf("nickname", "ScreenName").forEach { k ->
            obj.optString(k, "").trim().takeIf { it.isNotBlank() }?.let { return it }
        }
        listOf("uid", "user_id", "userId").forEach { k ->
            obj.optString(k, "").trim().takeIf { it.isNotBlank() }?.let { return it }
        }
        return fallbackId
    }

    private fun pick(o: JSONObject, vararg keys: String): String {
        keys.forEach { k ->
            if (o.has(k) && !o.isNull(k)) {
                val v = o.optString(k, "")
                if (v.isNotBlank() && v != "null") return v
            }
        }
        return ""
    }

    /**
     * 修复已有 TRAE 账号的展示名（启动时调用一次）。
     *
     * 老账号的昵称是服务端默认的 ScreenName（`用户26815487395` 这类），
     * 同一个渠道挂几个账号时一屏分不清。这里补一次 GetUserInfo：
     * 拿到脱敏手机号/邮箱就写回凭据，并用它重算昵称。
     *
     * 契约（对齐 OFM 的 `repairAccountNicknames`）：
     *   · **幂等**：昵称已是手机号时算出的值相同，不触发写入
     *   · **失败不阻塞**：逐账号 catch，任何异常只记日志，不影响使用
     *   · **只读补字段**：不发续期、不动 token，只补 phone/email 与昵称
     *
     * @return 被修复的账号 id 列表（供日志）
     */
    fun repairNicknames(manager: ChannelManager): List<String> {
        val repaired = mutableListOf<String>()
        manager.accountsOf("trae").forEach { account ->
            try {
                val raw = manager.secretOf(account)
                if (raw.isBlank()) return@forEach

                var credentialJson = raw
                val obj = runCatching { JSONObject(raw) }.getOrNull()
                val hasPhone = obj?.optString("phone", "").orEmpty().isNotBlank()
                val hasEmail = obj?.optString("email", "").orEmpty().isNotBlank()

                // 凭据里还没有手机号/邮箱时，才去拉一次（避免每次启动都打网络）
                if (!hasPhone && !hasEmail) {
                    val token = ChannelCredentials.parse("trae", raw)?.accessToken.orEmpty()
                    val contact = fetch(token)
                    if (contact != null && contact.hasAny) {
                        val merged = JSONObject(raw)
                        if (contact.phone.isNotBlank()) merged.put("phone", contact.phone)
                        if (contact.email.isNotBlank()) merged.put("email", contact.email)
                        credentialJson = merged.toString()
                        manager.vault.put(account.credentialRef, credentialJson)
                    }
                }

                val target = displayNickname(credentialJson, fallbackId = account.id)
                if (target != account.nickname) {
                    manager.store.updateAccount(account.id) { it.copy(nickname = target) }
                    repaired.add(account.id)
                }
            } catch (t: Throwable) {
                android.util.Log.w(TAG, "修复账号 ${account.id} 的显示名失败（不影响使用）：${t.message}")
            }
        }
        return repaired
    }
}
