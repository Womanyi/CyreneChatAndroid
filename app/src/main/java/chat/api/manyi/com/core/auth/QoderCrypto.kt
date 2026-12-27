package chat.api.manyi.com.core.auth

import android.util.Log

/**
 * Qoder 加密组件（WASM）桥接
 *
 * 官方客户端把推理请求体交给 `qoder-auth-wasm.wasm` 加密，
 * 再用生成的 `Authorization: Bearer COSY.<载荷>.<签名>` 发出去。
 * 服务端会验这个签名，所以**没有这一步就必然 403**。
 *
 * ## 实现方式
 *
 * 跑在 App 内的隐藏 WebView 里（见 [QoderWasmHost]），
 * 而不是 native 解释器 —— 理由在那边写清楚了：
 * 这是 wasm-bindgen 产物，需要真正的 JS 运行时。
 *
 * ## 调用链
 *
 * ```
 * QoderWire.stream()
 *   → QoderCrypto.isAvailable()      探一次，不可用就明确报错
 *   → QoderCrypto.encrypt()          调 WASM 生成 url/headers/body
 *   → QoderWire.sendEncrypted()      原样透传播音（COSY 签名）
 * ```
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object QoderCrypto {

    private const val TAG = "QoderCrypto"

    /**
     * WASM 是否可用。
     *
     * 这里做的是**惰性探测**：首次调用才真正加载 WASM（约 200ms），
     * 之后走缓存。不用在 App 启动时就付出这个代价。
     */
    fun isAvailable(context: android.content.Context? = null): Boolean {
        if (QoderWasmHost.isAvailable()) return true
        if (context == null) return false
        return QoderWasmHost.ensureLoaded(context)
    }

    fun reasonIfUnavailable(): String = QoderWasmHost.unavailableReason()

    /**
     * 加密一次推理请求。
     *
     * @param payloadJson  明文请求体（[QoderWire] 里构造好）
     * @param modelKey     模型 key，加密时会参与计算
     * @param source       来源标识，官方客户端传 `system`
     * @param machineId    机器指纹，登录后固定不变
     * @param userInfoJson 用户信息 JSON（含 encrypt_user_info / key）
     * @param clientVersion 客户端版本号
     * @param host         目标主机，参与签名
     */
    fun encrypt(
        context: android.content.Context,
        payloadJson: String,
        modelKey: String,
        source: String,
        machineId: String,
        accessToken: String,
        userInfoJson: String,
        clientVersion: String,
        host: String,
    ): QoderWire.EncryptedRequest {
        if (!QoderWasmHost.ensureLoaded(context)) {
            throw ChannelException(
                "Qoder 加密组件不可用（${QoderWasmHost.unavailableReason()}）。\n" +
                        "登录与凭据已正常保存，组件恢复后即可直接使用。"
            )
        }

        // 第一步：WASM 生成运行时鉴权字段（encrypt_user_info / key）
        // 这些字段是 context 构造的输入。若凭据里已经带了就直接用，
        // 少了才现场算 —— 避免每次请求都重算一次。
        val enrichedUserInfo = enrichUserInfo(context, userInfoJson, accessToken)

        val prepared = QoderWasmHost.prepare(
            context = context,
            machineId = machineId,
            clientVersion = clientVersion,
            userInfoJson = enrichedUserInfo,
            host = host,
            bodyJson = payloadJson,
            modelKey = modelKey,
            source = source,
        ) ?: throw ChannelException(
            "Qoder 请求加密失败：${QoderWasmHost.unavailableReason()}"
        )

        if (prepared.url.isBlank()) {
            throw ChannelException("Qoder 加密后没有拿到请求地址")
        }

        Log.d(TAG, "加密完成：url=${prepared.url} headers=${prepared.headers.keys} body=${prepared.body.length}B")

        return QoderWire.EncryptedRequest(
            url = prepared.url,
            headers = prepared.headers,
            body = prepared.body,
        )
    }

    /**
     * 补全 WASM 需要的用户字段。
     *
     * `generate_runtime_auth_fields` 接受
     * `{uid, security_oauth_token, organization_id, organization_tags, data_policy_agreed}`，
     * 返回 `{encrypt_user_info, key}`。这两个值再喂给 `qodercontext_new`。
     *
     * 凭据里已经有就不用重算 —— 它是账号级常量，不是每请求都变的。
     */
    private fun enrichUserInfo(
        context: android.content.Context,
        userInfoJson: String,
        accessToken: String,
    ): String {
        val obj = runCatching { org.json.JSONObject(userInfoJson) }.getOrNull()
            ?: return userInfoJson

        val hasBoth = obj.optString("encrypt_user_info").isNotBlank() &&
                obj.optString("key").isNotBlank()
        if (hasBoth) return obj.toString()

        val payload = org.json.JSONObject().apply {
            put("uid", obj.optString("uid", ""))
            put("security_oauth_token", accessToken)
            put("organization_id", obj.optString("organization_id", ""))
            put(
                "organization_tags",
                obj.optJSONArray("organization_tags") ?: org.json.JSONArray()
            )
            put("data_policy_agreed", obj.optBoolean("data_policy_agreed", false))
        }

        val result = QoderWasmHost.authFields(context, payload.toString())
        if (result != null) {
            obj.put("encrypt_user_info", result.optString("encrypt_user_info", ""))
            obj.put("key", result.optString("key", ""))
        } else {
            Log.w(TAG, "生成 auth fields 失败，继续用现有字段尝试")
        }
        return obj.toString()
    }
}
