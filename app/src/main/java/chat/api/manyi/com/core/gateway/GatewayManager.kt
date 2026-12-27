package chat.api.manyi.com.core.gateway

import android.content.Context
import android.util.Log
import chat.api.manyi.com.core.model.Presets
import chat.api.manyi.com.core.model.ProviderConfig
import chat.api.manyi.com.core.model.ProviderPreset
import chat.api.manyi.com.core.store.SettingsStore

/**
 * 网关管理器
 *
 * 把 [OpenAiGateway] 与 [LanRelay] 的生命周期、以及「当前用哪个模型」
 * 的解析收在一处。界面只跟这个类打交道。
 *
 * ## 模型从哪来
 *
 * 网关用的是**应用内当前选中的模型配置**。这样用户不必为网关单独配一套，
 * 在应用里换了模型，外部客户端立刻跟着变。
 *
 * 但如果用户在配置里一个 Key 都没填，网关就无处可转 ——
 * 这时 [resolvePair] 返回 null，网关会回 503 并说清原因。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object GatewayManager {

    private const val TAG = "GatewayManager"

    @Volatile
    private var gateway: OpenAiGateway? = null

    @Volatile
    private var relay: LanRelay? = null

    @Volatile
    var localPort: Int = 0
        private set

    @Volatile
    var lanPort: Int = 0
        private set

    @Volatile
    var lastError: String = ""
        private set

    /** 是否在运行 */
    val isRunning: Boolean get() = gateway != null

    fun settings(context: Context): GatewaySettings = GatewaySettings(context)

    /**
     * 解析当前该用的模型配置。
     *
     * 取「应用里当前选中的预设」（SettingsStore.activePresetId），
     * 这样用户在应用内换模型，外部客户端立刻跟着变 ——
     * 不必为网关单独维护一套配置。
     *
     * @return 配置 + 预设；没有可用配置时返回 null
     */
    private fun resolvePair(context: Context): Pair<ProviderConfig, ProviderPreset>? {
        val store = runCatching { SettingsStore(context.applicationContext) }.getOrNull()
            ?: return null

        val presetId = runCatching { store.activePresetId }.getOrNull().orEmpty()
        val preset = when {
            presetId.isBlank() -> Presets.ALL.firstOrNull()
            else -> Presets.byId(presetId) ?: Presets.ALL.firstOrNull()
        } ?: return null

        // 渠道不需要 API Key（走账号凭据）；内置预设要从 Vault 取
        val isChannel = chat.api.manyi.com.core.auth.ChannelPresets.isChannel(preset.id)
        val apiKey = if (isChannel) "" else runCatching {
            chat.api.manyi.com.core.security.ApiKeyVault(context.applicationContext)
                .get("key_${preset.id}")
        }.getOrNull().orEmpty()

        if (!isChannel && apiKey.isBlank()) {
            Log.w(TAG, "当前预设 ${preset.name} 没有 API Key，网关无法转发")
            return null
        }

        val cfg = ProviderConfig(
            presetId = preset.id,
            baseUrl = preset.baseUrl,
            apiKey = apiKey,
            model = preset.defaultModelId,
        )
        return cfg to preset
    }

    /**
     * 按设置启动网关。
     *
     * ⚠️ **幂等**：配置没变且已在运行时不重启。
     *
     * 这一点很关键 —— 界面每次 `rebuild()` 都会调它，
     * 而 `rebuild()` 又会被 `onResume` 触发。若不判重，
     * 就会出现「每进一次页面网关换一个端口」的连锁重启：
     * 界面上显示的端口立刻失效，外部客户端也连不上。
     *
     * @param force 配置变了（端口/开关）时传 true，强制重启
     * @return 成功返回 null，失败返回错误说明
     */
    fun apply(context: Context, force: Boolean = false): String? {
        val s = GatewaySettings(context)
        if (!s.enabled) {
            stop()
            lastError = ""
            return null
        }

        // 已在运行且配置没动：直接返回，不动 socket
        if (!force && gateway != null && localPort > 0) {
            val lanOk = !s.lanEnabled || lanPort > 0
            if (lanOk) return null
        }

        stop()

        return runCatching {
            val gw = OpenAiGateway(s) { resolvePair(context.applicationContext) }
            localPort = gw.start(bindLan = false, desiredPort = s.localPort)
            gateway = gw

            // 局域网中继：只有用户显式开启时才起，
            // 且端口不能与本机端口相同（否则自己打自己）
            if (s.lanEnabled) {
                val desired = s.lanPort
                if (desired == localPort) {
                    lastError = "局域网端口不能与本机端口相同（都是 $desired），请换一个"
                    Log.w(TAG, lastError)
                } else {
                    val r = LanRelay(s) { localPort }
                    lanPort = r.start(desired)
                    relay = r
                }
            }
            lastError = ""
            null
        }.getOrElse { e ->
            lastError = "启动失败：${e.message}"
            Log.w(TAG, lastError, e)
            stop()
            lastError
        }
    }

    fun stop() {
        runCatching { relay?.stop() }
        runCatching { gateway?.release() }
        relay = null
        gateway = null
        lanPort = 0
        localPort = 0
    }

    /** 本机 client 用的 baseURL */
    fun localBaseUrl(): String =
        if (localPort > 0) "http://127.0.0.1:$localPort/v1" else ""

    /** 局域网 client 用的 baseURL（取第一个可用网卡地址） */
    fun lanBaseUrl(): String {
        if (lanPort <= 0) return ""
        val ip = LanRelay.lanAddresses().firstOrNull() ?: return ""
        return "http://$ip:$lanPort/v1"
    }
}
