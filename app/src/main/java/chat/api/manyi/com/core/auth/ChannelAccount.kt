package chat.api.manyi.com.core.auth

/**
 * 第三方账号 · 数据模型
 *
 * 一个渠道可以有多个账号（同一平台的不同账号，额度独立）。
 * 凭据本身**不在这里**，这里只存一个引用名（credentialRef），
 * 真正的 token 走 ChannelVault 加密存放在 Keystore 保护的位置。
 *
 * 这个分层很重要：账号列表会被序列化进 SharedPreferences，
 * 若把 token 一起写进去，等于明文落盘。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */

/** 账号当前健康状态 */
enum class AccountState {
    /** 凭据有效，可用 */
    ACTIVE,

    /** 凭据已过期，需要重新登录 */
    EXPIRED,

    /** 最近一次调用失败（限流/服务异常），暂时跳过 */
    COOLING,

    /** 已停用（用户手动关闭） */
    DISABLED,
    ;

    val label: String
        get() = when (this) {
            ACTIVE -> "可用"
            EXPIRED -> "已过期"
            COOLING -> "冷静中"
            DISABLED -> "已停用"
        }
}

/**
 * 一个已接入的账号。
 *
 * @param id            本地账号 id（`渠道-随机串`），与上游无关
 * @param channelId     所属渠道
 * @param nickname      显示名（登录后从上游取，取不到则用 id）
 * @param credentialRef 凭据在 ChannelVault 里的键名
 * @param enabled       是否参与自动切换
 * @param state         健康状态
 * @param expiresAt     凭据过期时间（毫秒，0 = 未知/不过期）
 * @param refreshable   是否可续期
 * @param createdAt     添加时间
 * @param lastUsedAt    最近一次使用时间（自动切换按此做负载均衡）
 * @param lastCheckinAt 最近一次签到成功时间（0 = 从未）
 * @param cooldownUntil 冷静期结束时间（毫秒，0 = 不在冷静期）
 * @param note          最近一次错误或状态说明
 */
data class ChannelAccount(
    val id: String,
    val channelId: String,
    val nickname: String = "",
    val credentialRef: String = "",
    val enabled: Boolean = true,
    val state: AccountState = AccountState.ACTIVE,
    val expiresAt: Long = 0L,
    val refreshable: Boolean = false,
    val createdAt: Long = 0L,
    val lastUsedAt: Long = 0L,
    val lastCheckinAt: Long = 0L,
    val cooldownUntil: Long = 0L,
    val note: String = "",
    /**
     * TRAE 设备指纹轮换代次。
     *
     * 上游命中风控（9074）后会要求换一个机器 id，此时代次 +1 并持久化，
     * 推理请求用它派生 `X-Machine-Id`。默认 0 = 不轮换，与 OFM 的默认一致。
     */
    val deviceGeneration: Int = 0,
) {
    /** 凭据是否已过期（未知过期时间时视为未过期） */
    fun isExpired(now: Long = System.currentTimeMillis()): Boolean =
        expiresAt > 0L && expiresAt <= now

    /** 是否在冷静期 */
    fun isCooling(now: Long = System.currentTimeMillis()): Boolean =
        cooldownUntil > 0L && cooldownUntil > now

    /**
     * 当前是否真的可用。
     *
     * 注意：这里不判 `expiresAt`，因为很多渠道的 token 过期时间不准确，
     * 真实有效性只有调用时才知。过期判断交给 [isExpired] 单独使用，
     * 自动切换时优先选「未过期且未冷静」的账号，都不可用时才回落到过期的。
     */
    fun isUsable(now: Long = System.currentTimeMillis()): Boolean =
        enabled && state == AccountState.ACTIVE && !isCooling(now)

    /** 显示名：昵称为空时退回 id */
    val displayName: String get() = nickname.ifBlank { id }

    /** 凭据剩余有效期文案 */
    fun expiryText(now: Long = System.currentTimeMillis()): String {
        if (expiresAt <= 0L) return "有效期未知"
        val left = expiresAt - now
        if (left <= 0L) return "已过期"
        val days = left / 86_400_000L
        val hours = (left % 86_400_000L) / 3_600_000L
        return when {
            days > 0 -> "剩 ${days} 天"
            hours > 0 -> "剩 ${hours} 小时"
            else -> "即将过期"
        }
    }
}

/**
 * 自动切换策略。
 *
 * 用户可能一个渠道挂了好几个账号，额度各自独立。
 * 用完一个换下一个，具体怎么换由这里定义。
 */
enum class SwitchPolicy {
    /** 按添加顺序固定用第一个可用的（最可预测） */
    PRIORITY,

    /** 优先用最久没用的（摊平消耗，避免单个账号先耗尽） */
    ROUND_ROBIN,

    /** 只在当前账号确实失败时才切换（最少打扰） */
    ON_FAILURE,
    ;

    val label: String
        get() = when (this) {
            PRIORITY -> "固定优先"
            ROUND_ROBIN -> "轮流使用"
            ON_FAILURE -> "失败才换"
        }

    val description: String
        get() = when (this) {
            PRIORITY -> "始终用列表里第一个可用的账号"
            ROUND_ROBIN -> "优先用最久没用过的账号，消耗更均匀"
            ON_FAILURE -> "固定用一个，报错了才换下一个"
        }
}
