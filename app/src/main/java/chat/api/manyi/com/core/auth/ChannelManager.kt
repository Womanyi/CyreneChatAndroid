package chat.api.manyi.com.core.auth

import android.content.Context

/**
 * 第三方账号接入 · 统一门面
 *
 * 把 [ChannelStore]（账号与开关）和 [ChannelVault]（加密凭据）
 * 串成一个入口。这样界面层只需要 new 一次 ChannelManager，
 * 不必记住「删账号要同时删凭据」这类容易漏的约定。
 *
 * ## 为什么删账号必须在同一处完成
 *
 * Store 只存 credentialRef，Vault 存真凭据。如果只删 Store 里的记录，
 * Vault 里的 token 会变成孤儿 —— 明文不落地，但它一直占着加密存储，
 * 而且没有任何界面入口能再删掉它。所以删除必须由一个知道两者的人来做。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class ChannelManager(context: Context) {

    private val appContext = context.applicationContext

    val store = ChannelStore(appContext)
    val vault = ChannelVault(appContext)

    /**
     * 当前是否可用：总开关打开 + 风险已确认。
     *
     * 注意「风险已确认」是硬条件 —— 即便总开关被打开，
     * 没确认风险也不该发出任何请求。
     */
    val isActive: Boolean get() = store.isActive

    // ---------------- 账号 ----------------

    /** 全部账号 */
    fun allAccounts(): List<ChannelAccount> = store.loadAccounts()

    /** 某渠道的账号 */
    fun accountsOf(channelId: String): List<ChannelAccount> = store.accountsOf(channelId)

    /** 已接入的渠道数（有账号的渠道） */
    fun connectedChannelCount(): Int = store.connectedChannelIds().size

    /**
     * 登记一个刚登录成功的账号。
     *
     * 凭据解析交给 [ChannelCredentials]：它负责从 JSON 串里
     * 取出 access_token / refresh_token / expires_at，
     * 并在缺 expires_at 时回落到 JWT 的 exp。
     *
     * 这样调用方（登录面板）只需要给出原始响应，
     * 不必为每个渠道各写一遍字段提取。
     *
     * @param channelId 渠道 id
     * @param secret    凭据原文（通常是登录接口返回的 JSON 串）
     * @param nickname  显示名，为空则用渠道名
     * @return 新建的账号；渠道不支持或凭据无效时返回 null
     */
    fun registerAccount(
        channelId: String,
        secret: String,
        nickname: String = "",
        // 这三个参数保留，但会与解析结果取并集：
        // 调用方知道的比解析器更准时优先调用方
        expiresAt: Long = 0L,
        refreshable: Boolean = false,
    ): ChannelAccount? {
        val spec = Channels.byId(channelId) ?: return null
        if (secret.isBlank()) return null

        val cred = ChannelCredentials.parse(channelId, secret)

        // 同账号去重：同一个上游账号重复登录不该产生两条记录
        val existing = cred?.userId?.takeIf { it.isNotBlank() }?.let { uid ->
            store.accountsOf(channelId).firstOrNull { acct ->
                val old = vault.get(acct.credentialRef)
                ChannelCredentials.parse(channelId, old)?.userId == uid
            }
        }
        if (existing != null) {
            // 更新凭据即可，不新建
            vault.put(existing.credentialRef, secret)
            store.updateAccount(existing.id) {
                it.copy(
                    state = AccountState.ACTIVE,
                    cooldownUntil = 0L,
                    note = "",
                    expiresAt = expiresAt.takeIf { v -> v > 0 } ?: cred.expiresAt,
                    refreshable = refreshable || ChannelCredentials.isRefreshable(channelId, cred),
                    nickname = it.nickname.ifBlank {
                        nickname.ifBlank { cred.nickname.ifBlank { spec.displayName } }
                    },
                )
            }
            return store.find(existing.id)
        }

        val ref = vault.newRef(channelId)
        vault.put(ref, secret)

        val now = System.currentTimeMillis()
        val account = ChannelAccount(
            id = "${channelId}-${ref.substringAfterLast('_')}",
            channelId = channelId,
            nickname = nickname.ifBlank {
                cred?.nickname?.ifBlank { null } ?: "${spec.displayName} 账号"
            },
            credentialRef = ref,
            enabled = true,
            state = AccountState.ACTIVE,
            expiresAt = expiresAt.takeIf { v -> v > 0 } ?: (cred?.expiresAt ?: 0L),
            refreshable = refreshable || (cred != null &&
                    ChannelCredentials.isRefreshable(channelId, cred)),
            createdAt = now,
        )
        store.addAccount(account)
        return account
    }

    /** 取账号的凭据原文（解密后）；没有则空串 */
    fun secretOf(account: ChannelAccount): String = vault.get(account.credentialRef)

    /**
     * 删除账号 —— **同时清掉加密凭据**。
     *
     * 两个清理动作必须在同一个方法里，否则会留下孤儿 token。
     */
    fun removeAccount(accountId: String): Boolean {
        val removed = store.deleteAccount(accountId) ?: return false
        if (removed.credentialRef.isNotBlank()) {
            runCatching { vault.remove(removed.credentialRef) }
        }
        return true
    }

    /** 删除某渠道下的全部账号（含凭据） */
    fun removeChannel(channelId: String): Int {
        val list = store.accountsOf(channelId)
        list.forEach { removeAccount(it.id) }
        return list.size
    }

    /** 停用 / 启用账号 */
    fun setAccountEnabled(accountId: String, enabled: Boolean) =
        store.setEnabled(accountId, enabled)

    /** 改显示名 */
    fun renameAccount(accountId: String, nickname: String) {
        store.updateAccount(accountId) { it.copy(nickname = nickname.trim()) }
    }

    // ---------------- 自动切换 ----------------

    /**
     * 为某个渠道挑一个可用账号并标记已使用。
     */
    fun pickFor(channelId: String, exclude: Set<String> = emptySet()): ChannelAccount? {
        val picked = store.pickAccount(channelId, exclude) ?: return null
        store.touch(picked.id)
        return store.find(picked.id) ?: picked
    }

    /** 调用成功后清掉冷静期 */
    fun reportSuccess(accountId: String) = store.markSuccess(accountId)

    /**
     * 调用失败。
     *
     * 分三种处理，参照 OFM 的失败分类：
     *   · expired=true  → 凭据失效，标 EXPIRED，不再重试这个账号
     *   · 限流（429）    → 进冷静期，几分钟后自动恢复
     *   · 其它           → 短暂冷静，避免立刻又撞同一个
     *
     * @param cooldownMs 冷静时长，0 表示用默认值
     */
    fun reportFailure(
        accountId: String,
        note: String,
        expired: Boolean = false,
        cooldownMs: Long = 0L,
    ) = store.markFailure(
        id = accountId,
        note = note,
        expired = expired,
        cooldownMs = if (cooldownMs > 0) cooldownMs else store.defaultCooldownMs,
    )

    // ---------------- 重置 ----------------

    /**
     * 清空所有第三方账号数据（账号 + 凭据 + 签到记录）。
     * 总开关与风险确认状态**保留** —— 用户只是清账号，不是要重读风险。
     */
    fun resetAll() {
        allAccounts().forEach { acct ->
            if (acct.credentialRef.isNotBlank()) {
                runCatching { vault.remove(acct.credentialRef) }
            }
        }
        store.clearAll()
    }
}
