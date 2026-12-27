package chat.api.manyi.com.ui.settings

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import chat.api.manyi.com.core.gateway.GatewayManager
import chat.api.manyi.com.core.gateway.GatewaySettings
import chat.api.manyi.com.core.gateway.LanRelay
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.applyEdgeToEdge
import chat.api.manyi.com.ui.design.component.WeilianToast
import chat.api.manyi.com.ui.design.component.weilianBg
import chat.api.manyi.com.ui.design.component.weilianButton
import chat.api.manyi.com.ui.design.component.weilianDivider
import chat.api.manyi.com.ui.design.component.weilianOutlinedButton
import chat.api.manyi.com.ui.design.dp

/**
 * 本地网关设置
 *
 * 把应用内的模型能力暴露成一个 **OpenAI 兼容**的 baseURL，
 * 让其他客户端（Cherry Studio / ChatBox / 各类 SDK）直接接进来用。
 *
 * ## 两种模式
 *
 *   · **仅本机**：绑 `127.0.0.1`，只有这台设备能连。默认就是这个。
 *   · **局域网**：额外开一道门绑 `0.0.0.0`，同一 WiFi 下的设备可连。
 *     它用**自己的密钥**，与本机密钥分开 —— 泄露只影响一把。
 *
 * ## 为什么默认只开本机
 *
 * 局域网那道门一旦开在 `0.0.0.0`，同网段任何人都能尝试连接。
 * 所以必须由用户显式打开，并且要看到风险提示。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class GatewayActivity : ScaledActivity() {

    private lateinit var colors: WeilianTokens.Colors
    private lateinit var settings: GatewaySettings
    private lateinit var host: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        colors = WeilianTheme.colors(this)
        settings = GatewayManager.settings(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }
        root.addView(topBar())

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(32))
        }
        scroll.addView(host)
        root.addView(scroll)

        setContentView(root)
        applyEdgeToEdge()
        rebuild()
    }

    override fun onResume() {
        super.onResume()
        // 只刷新显示，**不重启网关**。
        //
        // 之前这里调 rebuild() 而 rebuild 内部会 ensureStarted()，
        // 于是每进一次页面网关就换个端口 —— 界面上的地址随即失效。
        // 现在：状态由 GatewayManager 保证幂等，界面只读。
        runCatching { GatewayManager.apply(this) }
        rebuild()
    }

    // ================= 页面 =================

    private fun rebuild() {
        host.removeAllViews()

        host.addView(hint(
            "把应用里的模型变成一个 OpenAI 兼容的接口地址，" +
                    "让其它客户端（Cherry Studio、ChatBox、各类 SDK）直接接进来用。"
        ))

        // ---- 总开关 ----
        host.addView(sectionLabel("总开关"))
        host.addView(card {
            switchRow(
                title = "启用本地网关",
                subtitle = if (settings.enabled) {
                    "已开启 · " + describeRunning()
                } else {
                    "关闭时外部客户端无法连接"
                },
                checked = settings.enabled,
            ) { on ->
                settings.enabled = on
                applyAndRefresh()
            }
        })

        if (!settings.enabled) {
            host.addView(hint("打开上面的开关后，这里会显示连接地址与密钥。"))
            return
        }

        // ---- 本机模式 ----
        host.addView(sectionLabel("仅本机"))
        host.addView(card {
            infoLine("接口地址", GatewayManager.localBaseUrl().ifBlank { "未启动" })
            divider()
            infoLine("API Key", maskKey(settings.localKey))
            divider()
            rowButtons(
                left = "复制地址" to { copyText("baseURL", GatewayManager.localBaseUrl()) },
                right = "复制 Key" to { copyText("API Key", settings.localKey) },
            )
            divider()
            rowButtons(
                left = "重置密钥" to {
                    settings.resetLocalKey()
                    applyAndRefresh()
                    WeilianToast.ok(this@GatewayActivity, "已重置本机密钥")
                },
                right = "复制配置" to { copyFullConfig(lan = false) },
            )
        })

        // ---- 局域网模式 ----
        host.addView(sectionLabel("局域网（其它设备可连）"))
        host.addView(card {
            switchRow(
                title = "允许局域网访问",
                subtitle = if (settings.lanEnabled) {
                    "已开启 · 同 WiFi 下的设备可连接"
                } else {
                    "默认关闭。开启后同网络的其他设备都能尝试连接"
                },
                checked = settings.lanEnabled,
            ) { on ->
                if (on) {
                    WeilianToast.warn(
                        this@GatewayActivity,
                        "局域网模式会向同网络暴露这个接口，请只在自己信任的网络里开启"
                    )
                }
                settings.lanEnabled = on
                applyAndRefresh()
            }

            if (settings.lanEnabled) {
                divider()
                val lanUrl = GatewayManager.lanBaseUrl()
                infoLine("接口地址", lanUrl.ifBlank { "未获取到局域网地址" })
                divider()
                infoLine("API Key", maskKey(settings.lanKey) + "（与本机密钥不同）")
                divider()
                rowButtons(
                    left = "复制地址" to { copyText("局域网地址", lanUrl) },
                    right = "复制 Key" to { copyText("局域网 Key", settings.lanKey) },
                )
                divider()
                rowButtons(
                    left = "重置密钥" to {
                        settings.resetLanKey()
                        applyAndRefresh()
                        WeilianToast.ok(this@GatewayActivity, "已重置局域网密钥")
                    },
                    right = "复制配置" to { copyFullConfig(lan = true) },
                )

                // 网卡地址提示：用户要知道自己在哪个网段
                val addrs = LanRelay.lanAddresses()
                if (addrs.size > 1) {
                    divider()
                    plainLine("本机可用地址：" + addrs.joinToString("、"))
                }
            }
        })

        // ---- 使用说明 ----
        host.addView(sectionLabel("怎么用"))
        host.addView(card {
            plainLine(
                "在支持 OpenAI 的客户端里这样填：\n\n" +
                        "  Base URL：上面的「接口地址」\n" +
                        "  API Key：上面的 Key\n\n" +
                        "模型名可以填接口里返回的任意一个；" +
                        "填了不认识的名字时会用应用内当前选的模型。"
            )
            divider()
            plainLine(
                "支持的接口：\n" +
                        "  POST /v1/chat/completions（流式 / 非流式）\n" +
                        "  GET  /v1/models\n" +
                        "  GET  /health"
            )
        })

        // ---- 状态与错误 ----
        val err = GatewayManager.lastError
        if (err.isNotBlank()) {
            host.addView(TextView(this).apply {
                text = err
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.error)
                setLineSpacing(0f, 1.45f)
                setPadding(dp(4), dp(12), dp(4), 0)
            })
        }
    }

    private fun describeRunning(): String = when {
        GatewayManager.localPort > 0 && GatewayManager.lanPort > 0 ->
            "本机 :${GatewayManager.localPort} · 局域网 :${GatewayManager.lanPort}"
        GatewayManager.localPort > 0 -> "本机 :${GatewayManager.localPort}"
        else -> "正在启动…"
    }

    /** 应用设置并重建界面（配置变了，需要重启网关） */
    private fun applyAndRefresh() {
        val err = GatewayManager.apply(this, force = true)
        if (err != null) WeilianToast.error(this, err)
        rebuild()
    }

    // ================= 操作 =================

    private fun copyText(label: String, text: String) {
        if (text.isBlank()) {
            WeilianToast.warn(this, "暂无可复制的内容")
            return
        }
        runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(label, text))
            WeilianToast.ok(this, "已复制$label")
        }.onFailure {
            WeilianToast.error(this, "复制失败：${it.message}")
        }
    }

    /** 复制一份可直接粘贴进客户端的配置片段 */
    private fun copyFullConfig(lan: Boolean) {
        val url = if (lan) GatewayManager.lanBaseUrl() else GatewayManager.localBaseUrl()
        val key = if (lan) settings.lanKey else settings.localKey
        if (url.isBlank()) {
            WeilianToast.warn(this, "网关还没启动")
            return
        }
        val text = """
            Base URL: $url
            API Key: $key
            Model: (留空或填任意已知模型)
        """.trimIndent()
        copyText("完整配置", text)
    }

    private fun maskKey(key: String): String =
        if (key.length <= 12) key else key.take(8) + "…" + key.takeLast(4)

    // ================= 视图件 =================

    private fun topBar(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(12))

        addView(TextView(this@GatewayActivity).apply {
            text = "‹"
            textSize = 30f
            setTextColor(colors.onSurface)
            setPadding(dp(8), 0, dp(16), dp(2))
            setOnClickListener { finish() }
        })
        addView(TextView(this@GatewayActivity).apply {
            text = "本地网关"
            textSize = WeilianTokens.Type.TITLE
            setTextColor(colors.onSurface)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
    }

    private fun sectionLabel(text: String): View = TextView(this).apply {
        this.text = text
        textSize = WeilianTokens.Type.CAPTION
        setTextColor(colors.primary)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        letterSpacing = 0.06f
        setPadding(dp(4), dp(22), dp(4), dp(8))
    }

    private fun hint(text: String): View = TextView(this).apply {
        this.text = text
        textSize = WeilianTokens.Type.CAPTION
        setTextColor(colors.onSurfaceVariant)
        setLineSpacing(0f, 1.5f)
        setPadding(dp(4), dp(6), dp(4), dp(2))
    }

    private fun card(build: LinearLayout.() -> Unit): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = weilianBg(
                colors.surfaceContainer.alpha(0.55f),
                dp(WeilianTokens.Shape.MD.toInt()).toFloat()
            )
            setPadding(0, dp(4), 0, dp(4))
            build()
        }

    private fun LinearLayout.divider() {
        addView(weilianDivider(this@GatewayActivity, colors))
    }

    private fun LinearLayout.infoLine(label: String, value: String) {
        addView(LinearLayout(this@GatewayActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(12),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(12)
            )
            addView(TextView(this@GatewayActivity).apply {
                text = label
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant)
                layoutParams = LinearLayout.LayoutParams(dp(76), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            addView(TextView(this@GatewayActivity).apply {
                text = value
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurface)
                maxLines = 2
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
        })
    }

    private fun LinearLayout.plainLine(text: String) {
        addView(TextView(this@GatewayActivity).apply {
            this.text = text
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            setLineSpacing(0f, 1.55f)
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(12),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(12)
            )
        })
    }

    private fun LinearLayout.switchRow(
        title: String,
        subtitle: String,
        checked: Boolean,
        onToggle: (Boolean) -> Unit,
    ) {
        val row = LinearLayout(this@GatewayActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(14),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(14)
            )
        }
        val info = LinearLayout(this@GatewayActivity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        info.addView(TextView(this@GatewayActivity).apply {
            text = title
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
        })
        info.addView(TextView(this@GatewayActivity).apply {
            text = subtitle
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant.alpha(0.85f))
            setLineSpacing(0f, 1.4f)
            setPadding(0, dp(4), 0, 0)
        })
        row.addView(info)

        val sw = android.widget.Switch(this@GatewayActivity).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, v -> onToggle(v) }
        }
        row.addView(sw)
        addView(row)
    }

    private fun LinearLayout.rowButtons(
        left: Pair<String, () -> Unit>,
        right: Pair<String, () -> Unit>,
    ) {
        addView(LinearLayout(this@GatewayActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(10),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(10)
            )
            addView(weilianOutlinedButton(this@GatewayActivity, colors, left.first).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
                    .apply { marginEnd = dp(8) }
                setOnClickListener { left.second() }
            })
            addView(weilianOutlinedButton(this@GatewayActivity, colors, right.first).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
                setOnClickListener { right.second() }
            })
        })
    }
}
