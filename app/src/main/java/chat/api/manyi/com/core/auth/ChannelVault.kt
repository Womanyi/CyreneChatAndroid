package chat.api.manyi.com.core.auth

import android.content.Context
import chat.api.manyi.com.core.security.ApiKeyVault

/**
 * 第三方账号凭据保管
 *
 * 直接复用 [ApiKeyVault]：它用 Android Keystore 的 AES-GCM 加密，
 * Key 本身由系统密钥库保护，不落地明文。
 *
 * 为什么要单独包一层而不是各处直接调 ApiKeyVault：
 *   1. 统一 key 前缀，避免和普通 API Key 的引用名撞车；
 *   2. 提供「按账号批量清理」，删除账号时不会漏掉凭据；
 *   3. 集中处理异常 —— 设备换了、Keystore 被清空时
 *      `get` 会返回空串，调用方需要区分「没有」和「读失败」。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class ChannelVault(context: Context) {

    private val vault = ApiKeyVault(context)

    companion object {
        /** 凭据引用名前缀，与普通 API Key 的 `key_` 区分开 */
        private const val PREFIX = "chan_"
    }

    /**
     * 生成一个凭据引用名。
     *
     * 形如 `chan_loomy_A1B2C3`：渠道前缀便于人眼排查，
     * 随机后缀保证同一渠道多账号不冲突。
     */
    fun newRef(channelId: String): String {
        val suffix = (1..6)
            .map { "0123456789ABCDEF"[kotlin.random.Random.nextInt(16)] }
            .joinToString("")
        return "$PREFIX${channelId}_$suffix"
    }

    /** 保存凭据（token / 凭据 JSON 串），空串等同删除 */
    fun put(ref: String, secret: String) {
        if (secret.isBlank()) {
            vault.remove(normalize(ref))
            return
        }
        vault.put(normalize(ref), secret)
    }

    /**
     * 读取凭据。
     *
     * @return 凭据原文；不存在或解密失败时返回空串。
     */
    fun get(ref: String): String = runCatching {
        vault.get(normalize(ref))
    }.getOrDefault("")

    /** 是否有可用凭据 */
    fun has(ref: String): Boolean = get(ref).isNotBlank()

    /** 删除单个凭据 */
    fun remove(ref: String) = vault.remove(normalize(ref))

    /** 清掉所有第三方渠道凭据（重置用） */
    fun clearAll() = vault.clearAll()

    /**
     * 引用名归一化。
     *
     * 我们自己生成的引用名已经带前缀；但历史数据或人工调试时
     * 可能传入裸名，这里统一补上，避免同一个凭据存在两个键。
     */
    private fun normalize(ref: String): String =
        if (ref.startsWith(PREFIX)) ref else "$PREFIX$ref"
}
