package chat.api.manyi.com.ui.settings

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import chat.api.manyi.com.R
import chat.api.manyi.com.core.model.Presets
import chat.api.manyi.com.core.store.SettingsStore
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.applyEdgeToEdge
import chat.api.manyi.com.ui.design.component.*
import chat.api.manyi.com.ui.design.dp

/**
 * 模型参数设置页
 *
 * 独立页面（不再用弹窗），与 API 配置页保持一致的交互层级。
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class ModelParamsActivity : ScaledActivity() {

    private lateinit var colors: WeilianTokens.Colors
    private lateinit var settings: SettingsStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        colors = WeilianTheme.colors(this)
        WeilianTheme.applyChrome(this)
        applyEdgeToEdge()
        settings = SettingsStore(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }
        root.addView(weilianTopBar(this, colors, "模型参数", onBack = { finish() }))

        val host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(14), dp(32))
        }

        // ---- 思考 ----
        host.addView(section("思考"))
        host.addView(card {
            it.addView(switchRow("深度思考", settings.thinkingEnabled) { v ->
                settings.thinkingEnabled = v
            })
            it.addView(weilianDivider(this, colors))
            it.addView(navRow(
                "思考强度",
                if (settings.thinkingEffort.isBlank()) "默认"
                else effortLabel(settings.thinkingEffort)
            ) { showEffortPicker() })
        })

        // ---- 联网 ----
        host.addView(section("联网"))
        host.addView(card {
            it.addView(switchRow("联网搜索", settings.webSearchEnabled) { v ->
                settings.webSearchEnabled = v
            })
            it.addView(TextView(this).apply {
                // 11.0 起这个开关的含义变了：以前是「每轮都搜」，
                // 现在是「允许模型按需搜」。文案必须跟着改，
                // 否则用户会以为开了就一定会搜、没搜就是坏了。
                text = "开启后，模型会自己判断要不要联网：需要实时信息才搜，" +
                        "闲聊和写代码不会白白搜索，省时间也省额度。"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant)
                setLineSpacing(0f, 1.5f)
                setPadding(dp(16), 0, dp(16), dp(14))
            })
        })

        // ---- 上下文 ----
        host.addView(section("上下文"))
        host.addView(card {
            it.addView(navRow(
                "上下文条数",
                if (settings.contextLimit <= 0) "不限"
                else "最近 ${settings.contextLimit} 条"
            ) { showContextLimitPicker() })
            it.addView(TextView(this).apply {
                text = "限制每次请求携带的历史消息数，可节省 token。"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant)
                setLineSpacing(0f, 1.5f)
                setPadding(dp(16), dp(8), dp(16), dp(14))
            })
        })

        // ---- 采样 ----
        host.addView(section("采样"))
        host.addView(card {
            it.addView(navRow(
                "温度",
                if (settings.temperature == 0f) "服务商默认"
                else String.format("%.1f", settings.temperature)
            ) { showTemperaturePicker() })
            it.addView(TextView(this).apply {
                text = "越低越严谨稳定，越高越发散有创意。"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant)
                setLineSpacing(0f, 1.5f)
                setPadding(dp(16), dp(8), dp(16), dp(14))
            })
        })

        root.addView(ScrollView(this).apply { addView(host) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun effortLabel(v: String): String {
        // 【11.0】Anthropic 协议渠道（MiniMax 等）的档位值是思考预算 token 数，
        // 原样显示会变成一行裸数字 "32768"，用户看不懂那是「极高」。
        // 这里统一显示成「预算 32K」。
        val n = v.toIntOrNull()
        if (n != null) return "预算 ${n / 1024}K"
        return when (v) {
            "low" -> "低"; "medium" -> "中"; "high" -> "高"; "max" -> "极高"
            "xhigh" -> "极高"; "light" -> "轻"; "extra_high" -> "极高"
            "" -> "默认"
            else -> v
        }
    }

    private fun section(t: String): View = TextView(this).apply {
        text = t
        textSize = WeilianTokens.Type.CAPTION
        setTextColor(colors.primary)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(dp(14), dp(20), dp(14), dp(8))
    }

    private fun card(build: (LinearLayout) -> Unit): View {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = weilianBg(
                colors.surface, dp(16).toFloat(),
                dp(1).toFloat(), colors.outlineVariant
            )
        }
        build(c)
        return c
    }

    private fun navRow(title: String, subtitle: String, onClick: (() -> Unit)?): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(15), dp(12), dp(15))
            if (onClick != null) {
                background = rippleBg(this@ModelParamsActivity, weilianBg(0, 0f), colors.ripple)
                setOnClickListener { onClick() }
            }
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(this).apply {
            text = title
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
        })
        if (subtitle.isNotBlank()) {
            col.addView(TextView(this).apply {
                text = subtitle
                textSize = 13f
                setTextColor(colors.onSurfaceVariant)
                setPadding(0, dp(3), 0, 0)
            })
        }
        row.addView(col)
        if (onClick != null) {
            row.addView(android.widget.ImageView(this).apply {
                setImageResource(R.drawable.ic_chevron_right)
                setColorFilter(colors.onSurfaceVariant)
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
            })
        }
        return row
    }

    private fun switchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        row.addView(TextView(this).apply {
            text = title
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(android.widget.Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, v -> onChange(v) }
        })
        return row
    }

    private fun showEffortPicker() {
        // 【11.0 修复】原来这里写死了 "low/medium/high/max" 四档，
        // 完全不看当前模型实际支持什么。MiniMax 的档位是
        // 1024/4096/16384/32768（Anthropic 的思考预算），
        // 在这个列表里一个都选不到，用户只能选到「默认」，
        // 于是怎么点都「打不开思考」。
        //
        // 现在按预设真实档位生成：预设有档位就用它自己的，
        // 没有档位概念（ThinkingStyle.NONE）才回落到通用四档。
        val preset = Presets.byId(settings.activePresetId)
        val values = preset.effortValues.ifEmpty {
            listOf("", "low", "medium", "high", "max")
        }
        // 数字档位（Anthropic 预算）显示成 K，档位名走中文名
        val labels = values.map { v ->
            val n = v.toIntOrNull()
            when {
                n != null -> "预算 ${n / 1024}K"
                v.isBlank() -> "默认"
                v == "low" -> "低"
                v == "medium" -> "中"
                v == "high" -> "高"
                v == "max" || v == "xhigh" -> "极高"
                else -> v
            }
        }
        // 当前值可能属于别的模型（全局字段不随模型重置），
        // 不在列表里就按「未选中」处理，而不是误标第一项
        val cur = values.indexOf(settings.thinkingEffort)
        // 用自研的主题化抽屉：MaterialAlertDialog 取的是 XML 静态色，
        // 深色模式下会显示成亮底，与整体不统一（用户实拍反馈过）。
        WeilianSheetDialog.showSheet(
            this,
            title = "思考强度",
            items = labels.mapIndexed { idx, label ->
                WeilianSheetDialog.Item(
                    title = label,
                    checked = idx == cur,
                ) {
                    settings.thinkingEffort = values[idx]
                    recreate()
                }
            },
        )
    }

    private fun showContextLimitPicker() {
        val values = intArrayOf(0, 10, 20, 30, 50)
        val labels = arrayOf("不限", "最近 10 条", "最近 20 条", "最近 30 条", "最近 50 条")
        val cur = values.indexOf(settings.contextLimit).let { if (it < 0) 0 else it }
        WeilianSheetDialog.showSheet(
            this,
            title = "上下文条数",
            items = labels.mapIndexed { idx, label ->
                WeilianSheetDialog.Item(
                    title = label,
                    checked = idx == cur,
                ) {
                    settings.contextLimit = values[idx]
                    recreate()
                }
            },
        )
    }

    private fun showTemperaturePicker() {
        val values = listOf(0f, 0.3f, 0.7f, 1.0f, 1.3f)
        val labels = arrayOf("服务商默认", "0.3 严谨", "0.7 平衡", "1.0 标准", "1.3 发散")
        val cur = values.indexOf(settings.temperature).let { if (it < 0) 0 else it }
        WeilianSheetDialog.showSheet(
            this,
            title = "温度",
            items = labels.mapIndexed { idx, label ->
                WeilianSheetDialog.Item(
                    title = label,
                    checked = idx == cur,
                ) {
                    settings.temperature = values[idx]
                    recreate()
                }
            },
        )
    }
}
