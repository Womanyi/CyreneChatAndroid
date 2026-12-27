package chat.api.manyi.com.core.auth

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * 第三方账号池
 *
 * 三件事：
 *   1. 账号的增删改查（持久化到 SharedPreferences，**不含凭据**）；
 *   2. 总开关与风险确认标记（首次使用必须显式同意）；
 *   3. 自动切换：按 [SwitchPolicy] 从可用账号里挑一个。
 *
 * 为什么不用 Room / 单独文件：
 *   账号数量是个位数到十几条的量级，JSON 数组足够，
 *   而且和本项目其它 Store 的写法一致，不必为它引入数据库。
 *
 * ⚠️ 这里**只存 credentialRef，不存 token**。token 在 ChannelVault，
 * 由 Android Keystore 加密。这一层泄露了也拿不到凭据。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class ChannelStore(context: Context) {

    private val sp: SharedPreferences =
        context.getSharedPreferences("channelsuper_channels", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_ACCOUNTS = "accounts"
        private const val KEY_MASTER_ENABLED = "master_enabled"
        private const val KEY_RISK_ACCEPTED = "risk_accepted"
        private const val KEY_RISK_ACCEPTED_AT = "risk_accepted_at"
        private const val KEY_POLICY = "switch_policy"
        private const val KEY_AUTO_CHECKIN = "auto_checkin"
        private const val KEY_LAST_CHECKIN = "last_checkin_date"
    }

    // ---------------- 总开关与风险确认 ----------------

    /**
     * 总开关。
     *
     * 关闭时：渠道模型不出现在模型选择栏，不做任何网络请求，
     * 但账号与凭据**保留**，重新打开即可恢复。
     */
    var masterEnabled: Boolean
        get() = sp.getBoolean(KEY_MASTER_ENABLED, false)
        set(v) = sp.edit().putBoolean(KEY_MASTER_ENABLED, v).apply()

    /**
     * 用户是否已确认风险提示。
     *
     * 这是**强制门禁**：未确认为 true 时，不允许添加任何账号。
     * 不要为了「少点一步」把它默认设成 true —— 这些渠道涉及
     * 第三方商业账号，用户必须知道自己承担什么。
     */
    var riskAccepted: Boolean
        get() = sp.getBoolean(KEY_RISK_ACCEPTED, false)
        set(v) = sp.edit().putBoolean(KEY_RISK_ACCEPTED, v).apply()

    /** 确认时间，用于在风险页回显「你已于 X 确认」 */
    var riskAcceptedAt: Long
        get() = sp.getLong(KEY_RISK_ACCEPTED_AT, 0L)
        set(v) = sp.edit().putLong(KEY_RISK_ACCEPTED_AT, v).apply()

    /** 记录一次风险确认 */
    fun acceptRisk() {
        sp.edit()
            .putBoolean(KEY_RISK_ACCEPTED, true)
            .putLong(KEY_RISK_ACCEPTED_AT, System.currentTimeMillis())
            .apply()
    }

    /** 撤销风险确认（重置用） */
    fun revokeRisk() {
        sp.edit()
            .putBoolean(KEY_RISK_ACCEPTED, false)
            .putLong(KEY_RISK_ACCEPTED_AT, 0L)
            .apply()
    }

    /** 当前是否真正可用：总开关打开 + 已确认风险 */
    val isActive: Boolean get() = masterEnabled && riskAccepted

    // ---------------- 切换策略 ----------------

    var switchPolicy: SwitchPolicy
        get() {
            val raw = sp.getString(KEY_POLICY, SwitchPolicy.ROUND_ROBIN.name) ?: return SwitchPolicy.ROUND_ROBIN
            return runCatching { SwitchPolicy.valueOf(raw) }.getOrDefault(SwitchPolicy.ROUND_ROBIN)
        }
        set(v) = sp.edit().putString(KEY_POLICY, v.name).apply()

    // ---------------- 签到 ----------------

    /** 是否在打开应用时自动检查并签到 */
    var autoCheckin: Boolean
        get() = sp.getBoolean(KEY_AUTO_CHECKIN, true)
        set(v) = sp.edit().putBoolean(KEY_AUTO_CHECKIN, v).apply()

    /** 最近一次执行签到的日期（yyyy-MM-dd），用于每天只跑一次 */
    var lastCheckinDate: String
        get() = sp.getString(KEY_LAST_CHECKIN, "") ?: ""
        set(v) = sp.edit().putString(KEY_LAST_CHECKIN, v).apply()

    // ---------------- 账号读写 ----------------

    /** 读取全部账号（解析失败时返回空表，不抛异常） */
    fun loadAccounts(): List<ChannelAccount> {
        val raw = sp.getString(KEY_ACCOUNTS, "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { parse(it) }
            }
        }.getOrDefault(emptyList())
    }

    /** 覆盖写入（内部用） */
    private fun saveAccounts(list: List<ChannelAccount>) {
        val arr = JSONArray()
        list.forEach { arr.put(toJson(it)) }
        sp.edit().putString(KEY_ACCOUNTS, arr.toString()).apply()
    }

    /** 某个渠道下的账号，按创建时间升序 */
    fun accountsOf(channelId: String): List<ChannelAccount> =
        loadAccounts()
            .filter { it.channelId == channelId }
            .sortedBy { it.createdAt }

    /** 按 id 查账号 */
    fun find(id: String): ChannelAccount? = loadAccounts().firstOrNull { it.id == id }

    /** 新增账号（同 id 视为更新） */
    fun addAccount(account: ChannelAccount) {
        val list = loadAccounts().toMutableList()
        val idx = list.indexOfFirst { it.id == account.id }
        if (idx >= 0) list[idx] = account else list.add(account)
        saveAccounts(list)
    }

    /** 局部更新：只改传入的字段 */
    fun updateAccount(id: String, transform: (ChannelAccount) -> ChannelAccount): ChannelAccount? {
        val list = loadAccounts().toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val next = transform(list[idx])
        list[idx] = next
        saveAccounts(list)
        return next
    }

    /**
     * 删除账号。
     *
     * 注意：**不在这里删凭据**。凭据清理由调用方用
     * `ChannelVault.remove(account.credentialRef)` 完成，
     * 因为 Store 拿不到 Vault，也不该依赖它。
     * 调用方请用 ChannelManager.removeAccount() 一步到位。
     */
    fun deleteAccount(id: String): ChannelAccount? {
        val list = loadAccounts().toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val removed = list.removeAt(idx)
        saveAccounts(list)
        return removed
    }

    /** 该渠道的账号数 */
    fun countOf(channelId: String): Int = loadAccounts().count { it.channelId == channelId }

    /** 全部账号数 */
    val totalCount: Int get() = loadAccounts().size

    /** 有账号的渠道 id 集合 */
    fun connectedChannelIds(): Set<String> =
        loadAccounts().map { it.channelId }.toSet()

    // ---------------- 自动切换 ----------------

    /**
     * 挑一个可用账号。
     *
     * 选择顺序：
     *   1. 过滤掉「已停用 / 冷静中 / 非 ACTIVE」的；
     *   2. 若一个都没有，回落到「存在但冷静中」的（总比不试好）；
     *   3. 按策略排序后取第一个。
     *
     * @param channelId  指定渠道；null 表示任意渠道
     * @param exclude    要排除的账号 id（重试用，避免一直撞同一个）
     */
    fun pickAccount(
        channelId: String? = null,
        exclude: Set<String> = emptySet(),
        now: Long = System.currentTimeMillis(),
    ): ChannelAccount? {
        val all = loadAccounts().filter { acct ->
            (channelId == null || acct.channelId == channelId) && acct.id !in exclude
        }
        if (all.isEmpty()) return null

        val usable = all.filter { it.isUsable(now) }
        val pool = usable.ifEmpty {
            // 全都不可用时，退回「至少没被停用」的那批
            all.filter { it.enabled }
        }
        if (pool.isEmpty()) return null

        return when (switchPolicy) {
            SwitchPolicy.PRIORITY -> pool.minByOrNull { it.createdAt }
            SwitchPolicy.ROUND_ROBIN -> pool.minByOrNull { it.lastUsedAt }
            SwitchPolicy.ON_FAILURE -> pool.minByOrNull { it.createdAt }
        }
    }

    /**
     * 标记账号被用过，参与轮换排序。
     */
    fun touch(id: String) {
        updateAccount(id) { it.copy(lastUsedAt = System.currentTimeMillis()) }
    }

    /**
     * 默认冷静时长。
     *
     * 失败一次就把账号晾 5 分钟：太短会立刻又撞上同一个（尤其限流），
     * 太长则在只有一两个账号时显得「明明能用却说没账号」。
     * 参照 OFM 的做法，限流另给更长的值。
     */
    val defaultCooldownMs: Long get() = 5 * 60_000L

    /**
     * 标记一次失败。
     *
     * @param cooldownMs 冷静时长。限流通常给几分钟，凭据失效则直接标 EXPIRED。
     */
    fun markFailure(
        id: String,
        note: String,
        cooldownMs: Long = defaultCooldownMs,
        expired: Boolean = false,
    ) {
        updateAccount(id) { a ->
            if (expired) {
                a.copy(state = AccountState.EXPIRED, note = note, cooldownUntil = 0L)
            } else {
                a.copy(
                    state = AccountState.COOLING,
                    note = note,
                    cooldownUntil = System.currentTimeMillis() + cooldownMs,
                )
            }
        }
    }

    /** 标记一次成功（清掉冷静期与错误说明） */
    fun markSuccess(id: String) {
        updateAccount(id) {
            it.copy(
                state = AccountState.ACTIVE,
                cooldownUntil = 0L,
                note = "",
                lastUsedAt = System.currentTimeMillis(),
            )
        }
    }

    /** 标记签到成功 */
    fun markCheckin(id: String) {
        updateAccount(id) {
            it.copy(lastCheckinAt = System.currentTimeMillis())
        }
    }

    /** 停用 / 启用 */
    fun setEnabled(id: String, enabled: Boolean) {
        updateAccount(id) {
            it.copy(
                enabled = enabled,
                state = if (enabled) AccountState.ACTIVE else AccountState.DISABLED,
                cooldownUntil = 0L,
            )
        }
    }

    /** 清空全部（重置用；调用方需自行清 Vault） */
    fun clearAll() {
        sp.edit()
            .remove(KEY_ACCOUNTS)
            .remove(KEY_LAST_CHECKIN)
            .apply()
    }

    // ---------------- JSON 序列化 ----------------

    private fun parse(o: JSONObject): ChannelAccount? {
        val id = o.optString("id", "")
        val channelId = o.optString("channelId", "")
        if (id.isBlank() || channelId.isBlank()) return null
        if (!Channels.isSupported(channelId)) return null

        return ChannelAccount(
            id = id,
            channelId = channelId,
            nickname = o.optString("nickname", ""),
            credentialRef = o.optString("credentialRef", ""),
            enabled = o.optBoolean("enabled", true),
            state = runCatching {
                AccountState.valueOf(o.optString("state", AccountState.ACTIVE.name))
            }.getOrDefault(AccountState.ACTIVE),
            expiresAt = o.optLong("expiresAt", 0L),
            refreshable = o.optBoolean("refreshable", false),
            createdAt = o.optLong("createdAt", 0L),
            lastUsedAt = o.optLong("lastUsedAt", 0L),
            lastCheckinAt = o.optLong("lastCheckinAt", 0L),
            cooldownUntil = o.optLong("cooldownUntil", 0L),
            note = o.optString("note", ""),
            deviceGeneration = o.optInt("deviceGeneration", 0),
        )
    }

    private fun toJson(a: ChannelAccount): JSONObject = JSONObject().apply {
        put("id", a.id)
        put("channelId", a.channelId)
        put("nickname", a.nickname)
        put("credentialRef", a.credentialRef)
        put("enabled", a.enabled)
        put("state", a.state.name)
        put("expiresAt", a.expiresAt)
        put("refreshable", a.refreshable)
        put("createdAt", a.createdAt)
        put("lastUsedAt", a.lastUsedAt)
        put("lastCheckinAt", a.lastCheckinAt)
        put("cooldownUntil", a.cooldownUntil)
        put("note", a.note)
        put("deviceGeneration", a.deviceGeneration)
    }
}
