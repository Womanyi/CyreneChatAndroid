package chat.api.manyi.com.ui.settings

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import chat.api.manyi.com.R
import chat.api.manyi.com.core.store.SettingsStore
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.applyEdgeToEdge
import chat.api.manyi.com.ui.design.component.*
import chat.api.manyi.com.ui.design.dp

/**
 * 显示设置
 *
 * 只管「看多大、看多清楚」：字号、界面缩放、内容显示开关、深浅色。
 * 主题色、字体、背景等「个性化」内容在 AppearanceActivity。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class DisplayActivity : ScaledActivity() {

    private lateinit var colors: WeilianTokens.Colors
    private lateinit var settings: SettingsStore
    private lateinit var fontLabel: TextView
    private lateinit var scaleLabel: TextView
    private var pendingScale = 100

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        colors = WeilianTheme.colors(this)
        WeilianTheme.applyChrome(this)
        applyEdgeToEdge()
        settings = SettingsStore(this)
        pendingScale = settings.uiScale

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }
        root.addView(weilianTopBar(this, colors, "显示", onBack = { finish() }))

        val host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(14), dp(28))
        }

        // ---- 深浅色 ----
        host.addView(section("外观模式"))
        host.addView(card {
            it.addView(segmentRow(
                listOf("跟随系统", "浅色", "深色"),
                settings.themeMode
            ) { idx ->
                settings.themeMode = idx
                // 通知全局版本戳 +1，所有存活页面在 onResume 时按戳重建
                WeilianTheme.notifyChanged(this)
                recreate()
            })
        })

        // ---- 字号 ----
        host.addView(section("字号"))
        host.addView(card {
            fontLabel = TextView(this).apply {
                text = "正文字号 ${settings.fontSize}sp"
                textSize = WeilianTokens.Type.BODY
                setTextColor(colors.onSurface)
                setPadding(dp(16), dp(14), dp(16), dp(0))
            }
            it.addView(fontLabel)
            it.addView(sliderRaw(0, 16, settings.fontSize - 12) { v ->
                val sp = v + 12
                settings.fontSize = sp
                fontLabel.text = "正文字号 ${sp}sp"
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
            ).apply {
                leftMargin = dp(12); rightMargin = dp(12); bottomMargin = dp(8)
            })
        })

        // ---- 界面缩放 ----
        host.addView(section("界面缩放"))
        host.addView(card {
            scaleLabel = TextView(this).apply {
                text = "缩放 ${settings.uiScale}%"
                textSize = WeilianTokens.Type.BODY
                setTextColor(colors.onSurface)
                setPadding(dp(16), dp(14), dp(16), dp(0))
            }
            it.addView(scaleLabel)
            it.addView(TextView(this).apply {
                text = "范围 40% - 300%，拖动后松手生效"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant)
                setPadding(dp(16), dp(2), dp(16), dp(4))
            })

            // 40% ~ 300%，滑块 0..260
            val sb = sliderRaw(0, 260, settings.uiScale.coerceIn(40, 300) - 40) { v ->
                val pct = v + 40
                scaleLabel.text = "缩放 ${pct}%"
                pendingScale = pct
            }
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val pct = p + 40
                        scaleLabel.text = "缩放 ${pct}%"
                        pendingScale = pct
                    }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {
                    applyScaleLive(pendingScale)
                    scaleLabel.text = "缩放 ${pendingScale}%"
                }
            })
            it.addView(sb, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
            ).apply {
                leftMargin = dp(12); rightMargin = dp(12); bottomMargin = dp(10)
            })
        })

        // ---- 内容显示 ----
        host.addView(section("内容显示"))
        host.addView(card {
            it.addView(switchRow("显示用量", settings.showUsage) { v -> settings.showUsage = v })
            it.addView(weilianDivider(this, colors))
            it.addView(switchRow("显示费用估算", settings.showCost) { v -> settings.showCost = v })
            it.addView(weilianDivider(this, colors))
            it.addView(switchRow("实时显示思考过程", settings.liveReasoning) { v ->
                settings.liveReasoning = v
            })
            it.addView(weilianDivider(this, colors))
            // 13.7：流式输出「渐渐显示」。关掉后新内容直接出现，不做淡入。
            it.addView(switchRow("流式渐显动画", settings.streamAnimEnabled) { v ->
                settings.streamAnimEnabled = v
            })
        })

        root.addView(ScrollView(this).apply { addView(host) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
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

    /** 分段选择器 */
    private fun segmentRow(
        options: List<String>,
        current: Int,
        onPick: (Int) -> Unit,
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        options.forEachIndexed { idx, label ->
            val selected = idx == current
            row.addView(TextView(this).apply {
                text = label
                textSize = 13.5f
                gravity = Gravity.CENTER
                setTextColor(if (selected) colors.onPrimary else colors.onSurfaceVariant)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                background = if (selected) {
                    weilianBg(colors.primary, dp(18).toFloat())
                } else {
                    weilianBg(colors.surfaceContainerHigh, dp(18).toFloat())
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener { onPick(idx) }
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

    private fun sliderRaw(
        min: Int,
        max: Int,
        cur: Int,
        onChange: (Int) -> Unit,
    ): SeekBar = SeekBar(this).apply {
        this.min = if (android.os.Build.VERSION.SDK_INT >= 26) min else 0
        this.max = if (android.os.Build.VERSION.SDK_INT >= 26) max else max - min
        progress = if (android.os.Build.VERSION.SDK_INT >= 26) cur else cur - min
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) onChange(if (android.os.Build.VERSION.SDK_INT >= 26) p else p + min)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }
}
