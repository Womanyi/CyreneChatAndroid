package chat.api.manyi.com.core.gateway

import android.content.Context

/**
 * 网关设置
 *
 * ## 两把密钥，不是一个
 *
 * 本机密钥（localKey）与局域网密钥（lanKey）**必须分开**：
 *
 *   · 本机密钥只在 `127.0.0.1` 上用，泄露面极小；
 *   · 局域网密钥会给同一 WiFi 下其它设备填，泄露风险高得多。
 *
 * 用一把钥会导致"局域网密钥泄露 = 本机也被接管"。
 * 分开之后，泄露只需重置那一把。
 *
 * ## 默认仅本机
 *
 * `lanEnabled` 默认 false。这道门一旦开在 `0.0.0.0`，
 * 同一网络里任何人都能尝试连接 —— 必须由用户显式开启。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class GatewaySettings(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences("chatsuper_gateway", Context.MODE_PRIVATE)

    companion object {
        /** 本机网关默认端口；0 表示让系统分配 */
        const val DEFAULT_LOCAL_PORT = 0

        /** 局域网中继默认端口（固定，便于用户记住） */
        const val DEFAULT_LAN_PORT = 8765
    }

    /** 是否启用本机网关 */
    var enabled: Boolean
        get() = sp.getBoolean("enabled", false)
        set(v) = sp.edit().putBoolean("enabled", v).apply()

    /** 是否开放局域网 */
    var lanEnabled: Boolean
        get() = sp.getBoolean("lan_enabled", false)
        set(v) = sp.edit().putBoolean("lan_enabled", v).apply()

    /** 本机端口（0 = 系统分配） */
    var localPort: Int
        get() = sp.getInt("local_port", DEFAULT_LOCAL_PORT)
        set(v) = sp.edit().putInt("local_port", v).apply()

    /** 局域网中继端口 */
    var lanPort: Int
        get() = sp.getInt("lan_port", DEFAULT_LAN_PORT)
        set(v) = sp.edit().putInt("lan_port", v).apply()

    /** 本机密钥 */
    var localKey: String
        get() {
            val v = sp.getString("local_key", "") ?: ""
            if (v.isNotBlank()) return v
            // 首次访问时自动生成，避免出现"空密钥 = 谁都能进"
            val k = OpenAiGateway.generateKey("cyrene")
            sp.edit().putString("local_key", k).apply()
            return k
        }
        set(v) = sp.edit().putString("local_key", v).apply()

    /** 局域网密钥（独立的，不与本机共用） */
    var lanKey: String
        get() {
            val v = sp.getString("lan_key", "") ?: ""
            if (v.isNotBlank()) return v
            val k = OpenAiGateway.generateKey("cyrene-lan")
            sp.edit().putString("lan_key", k).apply()
            return k
        }
        set(v) = sp.edit().putString("lan_key", v).apply()

    /** 网关当前该用哪把钥：本机模式用 localKey，局域网模式用 lanKey */
    fun currentKey(): String = if (lanEnabled) lanKey else localKey

    /** 重置本机密钥 */
    fun resetLocalKey(): String {
        localKey = OpenAiGateway.generateKey("cyrene")
        return localKey
    }

    /** 重置局域网密钥 */
    fun resetLanKey(): String {
        lanKey = OpenAiGateway.generateKey("cyrene-lan")
        return lanKey
    }
}
