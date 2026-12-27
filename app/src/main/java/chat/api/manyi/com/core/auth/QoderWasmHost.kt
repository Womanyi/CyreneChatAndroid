package chat.api.manyi.com.core.auth

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Qoder WASM 宿主
 *
 * 用 App 内的隐藏 WebView 承载 `qoder-auth-wasm.wasm`。
 *
 * ## 为什么是 WebView 而不是 native 解释器
 *
 * 这个 wasm 是 Rust 经 wasm-bindgen 编译的，导入表需要**真正的 JS 运行时**：
 * 对象表（按索引引用 JS 值）、Map、Uint8Array、`crypto.getRandomValues`、
 * 以及「wasm 回调 JS 函数」的能力。
 *
 * 用 wasm3 这类纯 C 解释器，等于把这套 ABI 在 C 里重造一遍，
 * 任何一处偏差都会变成 Rust 侧的 `unreachable` panic —— 排查成本极高。
 * WebView 本身就是 JS 引擎，跑官方胶水层零改动、语义完全一致。
 *
 * ## 通信：JavascriptInterface 回调 + 闭锁
 *
 * ⚠️ **不要**用 `evaluateJavascript` 的返回值取结果。
 * 加载与加密都是异步的，`evaluateJavascript` 只做 JSON 序列化，
 * 遇到 Promise 会静默返回 `{}` —— 表现为「初始化失败」且无任何错误信息。
 * 这个坑实际踩过：第一次自测就卡在这里。
 *
 * 现在改成：JS 侧完成后调 `QoderBridge.onResult(requestId, json)`，
 * Kotlin 侧按 requestId 唤醒等待中的闭锁。
 *
 * ## 生命周期
 *
 * WebView 创建约 100~200ms，只在**真正调用 Qoder 时**才懒加载，
 * 加载一次后常驻。不用 Qoder 的用户完全不会触发它。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object QoderWasmHost {

    private const val TAG = "QoderWasmHost"

    private const val ASSET_WASM = "qoder/wasm.b64"
    private const val ASSET_BRIDGE = "qoder/bridge.js"

    /** 单次调用最长等待（首次加载含 WebView 冷启动，给宽一些） */
    private const val CALL_TIMEOUT_SEC = 40L

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var webView: WebView? = null

    @Volatile
    private var loaded = false

    @Volatile
    private var loadError: String = ""

    /** requestId -> 等待中的结果槽 */
    private val pending = ConcurrentHashMap<String, ResultSlot>()

    private val requestSeq = AtomicInteger(0)

    private class ResultSlot {
        val latch = CountDownLatch(1)
        @Volatile var json: String? = null
    }

    /**
     * JS 侧回调入口。
     *
     * 名称与 bridge.js 里的 `window.QoderBridge.onResult` 对应，
     * 改一边必须改另一边。
     *
     * 直接访问外层 object 的成员即可（object 是单例，不需要 inner）。
     */
    class BridgeInterface {
        @JavascriptInterface
        fun onResult(requestId: String, json: String) {
            val slot = pending.remove(requestId) ?: run {
                Log.w(TAG, "收到未知 requestId 的结果：$requestId")
                return
            }
            slot.json = json
            slot.latch.countDown()
        }

        @JavascriptInterface
        fun log(message: String) {
            Log.d(TAG, "[js] $message")
        }
    }

    fun isAvailable(): Boolean = loaded

    fun unavailableReason(): String = loadError.ifBlank { "未初始化" }

    /**
     * 确保 WASM 已加载。幂等，可重复调用。
     */
    fun ensureLoaded(context: Context): Boolean {
        if (loaded) return true
        if (loadError.isNotBlank()) return false

        synchronized(this) {
            if (loaded) return true
            if (loadError.isNotBlank()) return false

            return runCatching {
                val appContext = context.applicationContext

                // WebAssembly 需 API 28+
                if (android.os.Build.VERSION.SDK_INT < 28) {
                    loadError = "系统版本过低（需 Android 9 及以上才支持 WebAssembly）"
                    return false
                }

                val b64 = readAsset(appContext, ASSET_WASM) ?: run {
                    loadError = "安装包内缺少加密组件文件"
                    return false
                }
                val script = readAsset(appContext, ASSET_BRIDGE) ?: run {
                    loadError = "安装包内缺少胶水层脚本"
                    return false
                }

                val ready = CountDownLatch(1)

                runOnMain {
                    try {
                        val wv = WebView(appContext)
                        webView = wv
                        configure(wv, appContext)

                        wv.webViewClient = object : android.webkit.WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                ready.countDown()
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: android.webkit.WebResourceRequest?,
                                error: android.webkit.WebResourceError?,
                            ) {
                                loadError = "承载页加载失败：${error?.description}"
                                ready.countDown()
                            }
                        }

                        wv.loadDataWithBaseURL(
                            "https://localhost/",
                            bridgeHtml(script),
                            "text/html",
                            "utf-8",
                            null,
                        )
                    } catch (e: Throwable) {
                        loadError = "无法创建 WebView：${e.message}"
                        ready.countDown()
                    }
                }

                if (!ready.await(CALL_TIMEOUT_SEC, TimeUnit.SECONDS)) {
                    loadError = "承载页加载超时"
                    return false
                }

                // 页面就绪后再调 qoderLoad，等它的回调
                val resp = callJs(
                    buildString {
                        append("window.qoderLoad('")
                        append(nextId())
                        append("','")
                        append(b64)
                        append("')")
                    }
                ) ?: run {
                    if (loadError.isBlank()) loadError = "加密组件初始化超时"
                    return false
                }

                val ok = resp.optBoolean("ok", false)
                if (!ok) {
                    loadError = "加密组件初始化失败：${resp.optString("error", "未知")}"
                } else {
                    Log.i(TAG, "WASM 加载成功，导出 ${resp.optJSONArray("exports")?.length() ?: 0} 个符号")
                }
                loaded = ok
                ok
            }.getOrElse { e ->
                loadError = "加载异常：${e.message}"
                Log.w(TAG, loadError, e)
                false
            }
        }
    }

    /** JS 侧 qoderPrepare 的返回 */
    data class Prepared(
        val url: String,
        val headers: Map<String, String>,
        val body: String,
    )

    /**
     * 调用 `generate_runtime_auth_fields` 生成 `{encrypt_user_info, key}`。
     */
    fun authFields(context: Context, payloadJson: String): JSONObject? {
        if (!ensureLoaded(context)) return null

        val payloadB64 = Base64.encodeToString(
            payloadJson.toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP,
        )
        val resp = callJs(
            "window.qoderAuthFields('${nextId()}','$payloadB64')"
        ) ?: return null

        if (!resp.optBoolean("ok", false)) {
            loadError = "生成鉴权字段失败：${resp.optString("error", "未知")}"
            return null
        }
        return runCatching { JSONObject(resp.optString("data", "{}")) }.getOrNull()
    }

    /**
     * 构造加密推理请求。
     */
    fun prepare(
        context: Context,
        machineId: String,
        clientVersion: String,
        userInfoJson: String,
        host: String,
        bodyJson: String,
        modelKey: String,
        source: String = "system",
    ): Prepared? {
        if (!ensureLoaded(context)) return null

        val opts = JSONObject().apply {
            put("machineId", machineId)
            put("clientVersion", clientVersion)
            put("userInfoJson", userInfoJson)
            put(
                "metadataJson",
                """{"client_type":"5","business_product":"cli",""" +
                        """"business_type":"agent","scene":"assistant"}"""
            )
            put("host", host)
            put("bodyJson", bodyJson)
            put("modelKey", modelKey)
            put("source", source)
        }

        val argB64 = Base64.encodeToString(
            opts.toString().toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP,
        )

        val resp = callJs(
            "window.qoderPrepare('${nextId()}',JSON.parse(atob('$argB64')))"
        ) ?: return null

        if (!resp.optBoolean("ok", false)) {
            loadError = "加密失败：${resp.optString("error", "未知")}"
            return null
        }

        val headersObj = resp.optJSONObject("headers") ?: JSONObject()
        val map = mutableMapOf<String, String>()
        headersObj.keys().forEach { k -> map[k] = headersObj.optString(k) }

        return Prepared(
            url = resp.optString("url"),
            headers = map,
            body = resp.optString("body"),
        )
    }

    /** 自检：加载并调一次 generate_runtime_auth_fields */
    fun selfTest(context: Context): String {
        if (!ensureLoaded(context)) {
            return "加载失败：${unavailableReason()}"
        }
        val fields = authFields(
            context,
            """{"uid":"selftest","security_oauth_token":"selftest","organization_id":"",""" +
                    """"organization_tags":[],"data_policy_agreed":false}"""
        ) ?: return "已加载，但生成鉴权字段失败：${unavailableReason()}"

        val hasKey = fields.optString("key").isNotBlank()
        val hasEnc = fields.optString("encrypt_user_info").isNotBlank()
        return if (hasKey || hasEnc) {
            "组件可用（key=${if (hasKey) "有" else "无"}, " +
                    "encrypt_user_info=${if (hasEnc) "有" else "无"}）"
        } else {
            "已加载，但返回字段为空：$fields"
        }
    }

    fun release() {
        runOnMain {
            runCatching { webView?.destroy() }
            webView = null
            loaded = false
        }
    }

    // ================= 内部 =================

    private fun nextId(): String = "r${requestSeq.incrementAndGet()}"

    /**
     * 执行一段 JS 并等它的 `onResult` 回调。
     *
     * 注意脚本里**必须**调用 `window.qoderXxx(requestId, ...)` 形式 ——
     * requestId 是外层拼进去的，JS 只负责回传。
     */
    private fun callJs(script: String): JSONObject? {
        val wv = webView ?: run {
            loadError = "WebView 已释放"
            return null
        }

        // 从脚本里抽出 requestId（本对象的约定：第一个参数就是它）
        val id = Regex("qoder(?:Load|AuthFields|Prepare)\\('(r\\d+)'").find(script)?.groupValues?.get(1)
            ?: run {
                loadError = "内部错误：脚本缺少 requestId"
                return null
            }

        val slot = ResultSlot()
        pending[id] = slot

        runOnMain {
            try {
                wv.evaluateJavascript(script, null)
            } catch (e: Throwable) {
                pending.remove(id)
                loadError = "调用 WebView 失败：${e.message}"
                slot.latch.countDown()
            }
        }

        val done = slot.latch.await(CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
        pending.remove(id)
        if (!done) {
            loadError = "调用超时（${CALL_TIMEOUT_SEC}s）"
            return null
        }
        return runCatching { JSONObject(slot.json ?: "{}") }.getOrNull()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configure(wv: WebView, context: Context) {
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = false
        wv.settings.allowFileAccess = false
        wv.settings.allowContentAccess = false
        // 纯本地执行，不加载任何外部资源
        wv.settings.blockNetworkLoads = true
        wv.addJavascriptInterface(BridgeInterface(), "QoderBridge")
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    /**
     * 承载页。
     *
     * 胶水层脚本**内联**进 HTML 而不是 `<script src>`：
     * `loadDataWithBaseURL` 下相对路径 src 解析不可靠，内联最稳，
     * 也顺带杜绝任何外部请求。
     */
    private fun bridgeHtml(script: String): String =
        "<!DOCTYPE html><html><head><meta charset=\"utf-8\"></head><body><script>\n" +
                script +
                "\n</script></body></html>"

    private fun readAsset(context: Context, path: String): String? = runCatching {
        context.assets.open(path).bufferedReader().use { it.readText() }.trim()
    }.onFailure { Log.w(TAG, "读取 assets/$path 失败：${it.message}") }.getOrNull()
}
