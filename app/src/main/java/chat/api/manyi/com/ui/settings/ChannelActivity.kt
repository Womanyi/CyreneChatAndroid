package chat.api.manyi.com.ui.settings

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import chat.api.manyi.com.R
import chat.api.manyi.com.core.auth.ChannelCheckin
import chat.api.manyi.com.core.auth.ChannelManager
import chat.api.manyi.com.core.auth.ChannelRefresh
import chat.api.manyi.com.core.auth.ChannelSpec
import chat.api.manyi.com.core.auth.ChannelTier
import chat.api.manyi.com.core.auth.Channels
import chat.api.manyi.com.core.auth.LoginKind
import chat.api.manyi.com.core.auth.SwitchPolicy
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.ui.design.WeilianMotion
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.applyEdgeToEdge
import chat.api.manyi.com.ui.design.component.WeilianSheetDialog
import chat.api.manyi.com.ui.design.component.WeilianToast
import chat.api.manyi.com.ui.design.component.rippleBg
import chat.api.manyi.com.ui.design.component.weilianBg
import chat.api.manyi.com.ui.design.component.weilianDivider
import chat.api.manyi.com.ui.design.component.weilianTopBar
import chat.api.manyi.com.ui.design.dp

/**
 * 第三方模型账号接入（一级页）
 *
 * ## 页面结构
 *
 *   总开关          —— 关掉后整页降透明度、不可操作、不发请求
 *   已接入          —— 有账号的渠道（没有则整块不显示）
 *   可接入 · 可靠    —— LOW 档，标准协议，登录即用
 *   可接入 · 需组件  —— MEDIUM / HIGH，需额外模块
 *   可接入 · 实验    —— EXTREME，对抗性接入，随时可能失效
 *   自动签到 / 切换策略
 *   风险与协议      —— 重新阅读风险、查看完整条款
 *
 * ## 总开关为什么放在最上面
 *
 * 它不只是「启用功能」，而是**全局断网开关**：
 * 关掉后渠道模型从模型选择栏消失、不发起任何上游请求，
 * 但账号与凭据保留，重新打开即恢复。
 * 用户需要随时能一键停掉，位置必须在第一屏。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class ChannelActivity : ScaledActivity() {

    private lateinit var colors: WeilianTokens.Colors
    private lateinit var manager: ChannelManager

    /** 内容宿主，重建时整体清空重填 */
    private lateinit var host: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyEdgeToEdge()
        colors = WeilianTheme.colors(this)
        WeilianTheme.applyChrome(this)
        manager = ChannelManager(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }

        root.addView(weilianTopBar(this, colors, "第三方账号", onBack = { finish() }))

        host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                dp(WeilianTokens.Space.PAGE_H),
                0,
                dp(WeilianTokens.Space.PAGE_H),
                dp(WeilianTokens.Space.XXXL)
            )
        }

        val scroll = ScrollView(this).apply { addView(host) }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        setContentView(root)

        // 首次进入：强制风险提示。没确认过就不放行任何操作。
        if (!manager.store.riskAccepted) {
            ChannelRiskSheet.show(this) {
                manager.store.acceptRisk()
                rebuild()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 从登录页返回时账号可能已变，统一重建
        rebuild()
    }

    // ---------------- 重建 ----------------

    private fun rebuild() {
        if (!::host.isInitialized) return
        host.removeAllViews()

        val active = manager.store.masterEnabled
        val riskOk = manager.store.riskAccepted

        // ---- 总开关 ----
        host.addView(section("总开关"))
        host.addView(card {
            it.addView(masterSwitchRow(active, riskOk))
        })

        // 未确认风险：整页只留提示，不给任何可操作入口
        if (!riskOk) {
            host.addView(lockedNotice())
            return
        }

        // ---- 已接入 ----
        val connected = Channels.ALL.filter { manager.store.countOf(it.id) > 0 }
        if (connected.isNotEmpty()) {
            host.addView(section("已接入"))
            host.addView(card {
                connected.forEachIndexed { i, spec ->
                    if (i > 0) it.addView(weilianDivider(this, colors))
                    it.addView(channelRow(spec, dimmed = false))
                }
            })
        }

        // ---- 可接入（按难度分组）----
        addGroup("可接入 · 登录即用", ChannelTier.LOW, active)
        addGroup("可接入 · 需额外组件", ChannelTier.MEDIUM, active)
        addGroup("可接入 · 需额外组件", ChannelTier.HIGH, active)
        addGroup("可接入 · 实验性", ChannelTier.EXTREME, active)

        // ---- 行为设置 ----
        host.addView(section("行为"))
        host.addView(card {
            it.addView(autoCheckinRow(active))
            it.addView(weilianDivider(this, colors))
            // 手动签到：自动签到万一没成功（断网、上游抖动），
            // 用户需要一个「现在补一次」的入口，而不是等明天。
            it.addView(manualCheckinRow(active, connected))
            it.addView(weilianDivider(this, colors))
            // 手动续期：把所有可续期账号刷一遍。
            // 单个账号的续期在各自的账号面板里。
            it.addView(refreshAllRow(active, connected))
            it.addView(weilianDivider(this, colors))
            it.addView(switchPolicyRow(active))
        })

        // ---- 风险与协议 ----
        host.addView(section("风险与协议"))
        host.addView(card {
            it.addView(navRow("风险告知与接入条款", "重新阅读，或查看完整条款", active) {
                showAgreementMenu()
            })
            it.addView(weilianDivider(this, colors))
            it.addView(navRow("版权与来源", "各厂商商标与开源致谢", true) {
                showSheetText("版权与来源", chat.api.manyi.com.core.auth.ChannelRisk.CREDITS)
            })
        })

        // ---- 清空 ----
        if (manager.store.totalCount > 0) {
            host.addView(TextView(this).apply {
                text = "清空全部账号"
                textSize = WeilianTokens.Type.BODY_SMALL
                setTextColor(colors.error)
                gravity = Gravity.CENTER
                setPadding(0, dp(WeilianTokens.Space.L), 0, 0)
                background = rippleBg(this@ChannelActivity, weilianBg(0, 0f), colors.ripple)
                setOnClickListener { confirmClearAll() }
            })
        }
    }

    /** 按难度分组渲染；该组没有渠道就整块跳过 */
    private fun addGroup(title: String, tier: ChannelTier, active: Boolean) {
        val list = Channels.byTier(tier).filter { manager.store.countOf(it.id) == 0 }
        if (list.isEmpty()) return
        host.addView(section(title))
        host.addView(card {
            list.forEachIndexed { i, spec ->
                if (i > 0) it.addView(weilianDivider(this, colors))
                it.addView(channelRow(spec, dimmed = !active))
            }
        })
    }

    // ---------------- 总开关 ----------------

    /**
     * 总开关行。
     *
     * 关闭态下文案要讲清楚「关掉会发生什么」，而不只是「已关闭」——
     * 用户需要知道关掉不等于删除。
     */
    private fun masterSwitchRow(enabled: Boolean, riskOk: Boolean): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.CARD_PAD_V),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.CARD_PAD_V)
            )
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(this).apply {
            text = "允许第三方账号接入"
            textSize = 17f
            setTextColor(colors.onSurface)
        })
        col.addView(TextView(this).apply {
            text = when {
                !riskOk -> "需先阅读并同意风险告知"
                enabled -> "已开启 · ${manager.connectedChannelCount()} 个渠道已接入"
                else -> "已关闭 · 账号与凭据保留，不发起任何请求"
            }
            textSize = 13f
            setTextColor(colors.onSurfaceVariant)
            setPadding(0, dp(3), 0, 0)
            maxLines = 2
        })
        row.addView(col)

        // 自绘开关：与项目其它页面一致，不用 Material Switch
        val track = android.widget.FrameLayout(this)
        val knob = View(this)
        val trackW = dp(46)
        val trackH = dp(26)
        val knobSize = dp(20)
        track.layoutParams = LinearLayout.LayoutParams(trackW, trackH)
            .apply { marginStart = dp(12) }
        track.background = weilianBg(
            if (enabled) colors.primary else colors.surfaceVariant,
            dp(13).toFloat()
        )
        knob.background = weilianBg(
            if (enabled) colors.onPrimary else colors.onSurfaceVariant,
            dp(10).toFloat()
        )
        knob.layoutParams = android.widget.FrameLayout.LayoutParams(knobSize, knobSize)
            .apply {
                gravity = Gravity.CENTER_VERTICAL
                marginStart = if (enabled) trackW - knobSize - dp(3) else dp(3)
            }
        track.addView(knob)
        row.addView(track)

        row.setOnClickListener { v ->
            WeilianMotion.pressBounce(v)
            if (!manager.store.riskAccepted) {
                ChannelRiskSheet.show(this) {
                    manager.store.acceptRisk()
                    manager.store.masterEnabled = true
                    rebuild()
                }
                return@setOnClickListener
            }
            val next = !manager.store.masterEnabled
            manager.store.masterEnabled = next
            if (next) {
                WeilianToast.ok(this, "已开启第三方账号接入")
            } else {
                WeilianToast.show(this, "已关闭 · 账号保留，不再发起请求")
            }
            rebuild()
        }
        return row
    }

    /** 未确认风险时的整页提示 */
    private fun lockedNotice(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(60), dp(16), dp(60))
        addView(TextView(this@ChannelActivity).apply {
            text = "🔒"
            textSize = 40f
            gravity = Gravity.CENTER
            alpha = 0.4f
        })
        addView(TextView(this@ChannelActivity).apply {
            text = "需要先阅读风险告知"
            textSize = WeilianTokens.Type.BODY_LARGE
            setTextColor(colors.onSurface)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        })
        addView(TextView(this@ChannelActivity).apply {
            text = "这些渠道会用到你自己的第三方账号，\n账号风险由使用者承担。请先确认你了解。"
            textSize = WeilianTokens.Type.BODY_SMALL
            setTextColor(colors.onSurfaceVariant)
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.5f)
            setPadding(0, dp(8), 0, dp(20))
        })
        addView(TextView(this@ChannelActivity).apply {
            text = "阅读风险告知"
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onPrimary)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(12), dp(24), dp(12))
            background = weilianBg(colors.primary, dp(WeilianTokens.Shape.FULL.toInt()).toFloat())
            setOnClickListener {
                ChannelRiskSheet.show(this@ChannelActivity) {
                    manager.store.acceptRisk()
                    rebuild()
                }
            }
        })
    }

    // ---------------- 渠道行 ----------------

    /**
     * 一个渠道的入口行。
     *
     * @param dimmed 总开关关闭时降透明度，表示「暂不可用」但仍可点
     *               （点进去会提示先开总开关）。
     */
    private fun channelRow(spec: ChannelSpec, dimmed: Boolean): View {
        val accountCount = manager.store.countOf(spec.id)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2)
            )
            background = rippleBg(this@ChannelActivity, weilianBg(0, 0f), colors.ripple)
            alpha = if (dimmed) 0.5f else 1f
            setOnClickListener { v ->
                WeilianMotion.pressBounce(v)
                if (!manager.store.masterEnabled) {
                    WeilianToast.warn(this@ChannelActivity, "请先打开上方的总开关")
                    return@setOnClickListener
                }
                ChannelAccountSheet.show(this@ChannelActivity, spec)
            }
        }

        // 品牌色首字母徽标（不用外部图片，避免版权与体积问题）
        row.addView(TextView(this).apply {
            text = spec.displayName.take(1).uppercase()
            textSize = 16f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(colors.onPrimary)
            gravity = Gravity.CENTER
            background = weilianBg(
                brandColor(spec),
                dp(WeilianTokens.Shape.SM.toInt()).toFloat()
            )
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
        })

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(dp(12), 0, dp(8), 0)
        }
        col.addView(TextView(this).apply {
            text = spec.displayName
            textSize = WeilianTokens.Type.BODY_LARGE
            setTextColor(colors.onSurface)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        col.addView(TextView(this).apply {
            text = buildString {
                append(spec.vendor)
                append(" · ")
                append(loginKindText(spec.loginKind))
                if (accountCount > 0) {
                    append(" · ")
                    append("$accountCount 个账号")
                }
            }
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            setPadding(0, dp(3), 0, 0)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        row.addView(col)

        // 右侧：已接入打勾 / 否则显示箭头
        if (accountCount > 0) {
            row.addView(TextView(this).apply {
                text = "✓"
                textSize = 15f
                setTextColor(colors.primary)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
            })
        } else {
            row.addView(android.widget.ImageView(this).apply {
                setImageResource(R.drawable.ic_chevron_right)
                setColorFilter(colors.onSurfaceVariant)
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
            })
        }
        return row
    }

    /** 品牌色：按厂商给一个稳定的色相，纯装饰 */
    private fun brandColor(spec: ChannelSpec): Int = when (spec.id) {
        "lobsterai" -> 0xFFC0392B.toInt()
        "loomy" -> 0xFF2E86C1.toInt()
        "cline" -> 0xFF6C3483.toInt()
        "minimax" -> 0xFFB7950B.toInt()
        "minimaxintl" -> 0xFF9A7D0A.toInt()
        "raccoon" -> 0xFF1E8449.toInt()
        "qoder", "qodercn" -> 0xFF5D6D7E.toInt()
        "gemini" -> 0xFF2874A6.toInt()
        "trae" -> 0xFF1F618D.toInt()
        "zcode" -> 0xFF7D3C98.toInt()
        "codebuddy" -> 0xFF117A65.toInt()
        else -> colors.primary
    }

    private fun loginKindText(kind: LoginKind): String = when (kind) {
        LoginKind.BROWSER -> "浏览器登录"
        LoginKind.QRCODE -> "扫码登录"
        LoginKind.SMS -> "短信登录"
        LoginKind.DEVICE_CODE -> "设备码登录"
        LoginKind.EMBEDDED_WEB -> "内置页登录"
    }

    // ---------------- 行为设置 ----------------

    private fun autoCheckinRow(enabled: Boolean): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2)
            )
            alpha = if (enabled) 1f else 0.5f
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val on = manager.store.autoCheckin
        col.addView(TextView(this).apply {
            text = "打开应用时自动签到"
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
        })
        col.addView(TextView(this).apply {
            text = if (on) {
                val d = manager.store.lastCheckinDate
                if (d.isBlank()) "每天首次打开时检查一次" else "上次执行 $d"
            } else {
                "已关闭 · 不会自动领取签到额度"
            }
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            setPadding(0, dp(3), 0, 0)
            maxLines = 2
        })
        row.addView(col)

        row.addView(TextView(this).apply {
            text = if (on) "开" else "关"
            textSize = WeilianTokens.Type.BODY_SMALL
            setTextColor(if (on) colors.onPrimary else colors.onSurfaceVariant)
            gravity = Gravity.CENTER
            background = weilianBg(
                if (on) colors.primary else colors.surfaceVariant,
                dp(WeilianTokens.Shape.FULL.toInt()).toFloat()
            )
            setPadding(dp(14), dp(6), dp(14), dp(6))
        })

        row.setOnClickListener { v ->
            if (!enabled) {
                WeilianToast.warn(this, "请先打开总开关")
                return@setOnClickListener
            }
            WeilianMotion.pressBounce(v)
            manager.store.autoCheckin = !manager.store.autoCheckin
            rebuild()
        }
        return row
    }

    /**
     * 手动签到。
     *
     * 与自动签到共用 [ChannelCheckin] 的渠道实现，区别只是不去重 ——
     * 用户主动点就该跑，本地记的「今天跑过了」不该拦住它。
     */
    private fun manualCheckinRow(enabled: Boolean, connected: List<ChannelSpec>): View {
        val capable = connected.filter { ChannelCheckin.canCheckin(it.id) }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2)
            )
            alpha = if (enabled && capable.isNotEmpty()) 1f else 0.5f
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(this).apply {
            text = "立即签到"
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
        })
        col.addView(TextView(this).apply {
            text = when {
                connected.isEmpty() -> "还没有接入任何渠道"
                capable.isEmpty() -> "已接入的渠道都没有每日签到"
                else -> capable.joinToString("、") { it.displayName } + " · 点一下立即领取"
            }
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            setPadding(0, dp(3), 0, 0)
            maxLines = 2
        })
        row.addView(col)

        val btn = TextView(this).apply {
            text = "签到"
            textSize = WeilianTokens.Type.BODY_SMALL
            setTextColor(colors.onPrimary)
            gravity = Gravity.CENTER
            background = weilianBg(
                colors.primary,
                dp(WeilianTokens.Shape.FULL.toInt()).toFloat()
            )
            setPadding(dp(14), dp(6), dp(14), dp(6))
        }
        row.addView(btn)

        row.setOnClickListener { v ->
            if (!enabled) {
                WeilianToast.warn(this, "请先打开总开关")
                return@setOnClickListener
            }
            if (capable.isEmpty()) {
                WeilianToast.warn(this, "已接入的渠道都没有每日签到")
                return@setOnClickListener
            }
            WeilianMotion.pressBounce(v)
            btn.text = "签到中…"
            Thread {
                val summary = runCatching { ChannelCheckin.runManually(this) }
                    .getOrElse {
                        ChannelCheckin.Summary(
                            true,
                            listOf(ChannelCheckin.Outcome("", false, it.message ?: "签到失败")),
                        )
                    }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (summary.successCount > 0) {
                        WeilianToast.ok(this, summary.describe())
                    } else {
                        val detail = summary.outcomes.firstOrNull { !it.ok }?.message.orEmpty()
                        WeilianToast.error(
                            this,
                            summary.describe().ifBlank { "签到失败" } +
                                if (detail.isNotBlank()) "：$detail" else "",
                        )
                    }
                    rebuild()
                }
            }.start()
        }
        return row
    }

    /**
     * 全部续期：把所有「支持续期且有续期令牌」的账号刷一遍。
     *
     * 单个账号的续期入口在各自的账号面板里，这里是批量兜底 ——
     * 用户怀疑「一整套账号都放旧了」时不用一个个点。
     */
    private fun refreshAllRow(enabled: Boolean, connected: List<ChannelSpec>): View {
        val capable = connected.filter { it.supportsRefresh }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2)
            )
            alpha = if (enabled && capable.isNotEmpty()) 1f else 0.5f
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(this).apply {
            text = "立即续期"
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
        })
        col.addView(TextView(this).apply {
            text = when {
                connected.isEmpty() -> "还没有接入任何渠道"
                capable.isEmpty() -> "已接入的渠道都不支持续期"
                else -> "刷新 ${capable.size} 个渠道的账号令牌"
            }
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            setPadding(0, dp(3), 0, 0)
            maxLines = 2
        })
        row.addView(col)

        val btn = TextView(this).apply {
            text = "续期"
            textSize = WeilianTokens.Type.BODY_SMALL
            setTextColor(colors.onPrimary)
            gravity = Gravity.CENTER
            background = weilianBg(
                colors.primary,
                dp(WeilianTokens.Shape.FULL.toInt()).toFloat()
            )
            setPadding(dp(14), dp(6), dp(14), dp(6))
        }
        row.addView(btn)

        row.setOnClickListener { v ->
            if (!enabled) {
                WeilianToast.warn(this, "请先打开总开关")
                return@setOnClickListener
            }
            if (capable.isEmpty()) {
                WeilianToast.warn(this, "已接入的渠道都不支持续期")
                return@setOnClickListener
            }
            WeilianMotion.pressBounce(v)
            btn.text = "续期中…"
            Thread {
                val results = capable.flatMap { spec ->
                    manager.accountsOf(spec.id)
                        .filter { it.enabled && it.refreshable }
                        .map { acct -> ChannelRefresh.refreshNow(this, acct) }
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val ok = results.count { it.ok }
                    val failed = results.filter { it.failed }
                    when {
                        results.isEmpty() ->
                            WeilianToast.warn(this, "没有带续期令牌的账号，需要重新登录")
                        failed.isEmpty() ->
                            WeilianToast.ok(this, "$ok 个账号已续期")
                        ok == 0 -> WeilianToast.error(
                            this,
                            "续期失败：${failed.first().message}",
                        )
                        else -> WeilianToast.show(
                            this,
                            "$ok 个成功，${failed.size} 个失败：${failed.first().message}",
                        )
                    }
                    rebuild()
                }
            }.start()
        }
        return row
    }

    private fun switchPolicyRow(enabled: Boolean): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2)
            )
            background = rippleBg(this@ChannelActivity, weilianBg(0, 0f), colors.ripple)
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val policy = manager.store.switchPolicy
        col.addView(TextView(this).apply {
            text = "多账号切换策略"
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
        })
        col.addView(TextView(this).apply {
            text = "${policy.label} · ${policy.description}"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            setPadding(0, dp(3), 0, 0)
            maxLines = 2
        })
        row.addView(col)
        row.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_right)
            setColorFilter(colors.onSurfaceVariant)
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
        })

        row.setOnClickListener { v ->
            if (!enabled) {
                WeilianToast.warn(this, "请先打开总开关")
                return@setOnClickListener
            }
            WeilianSheetDialog.showSheet(
                this,
                title = "多账号切换策略",
                items = SwitchPolicy.entries.map { p ->
                    WeilianSheetDialog.Item(
                        title = if (p == policy) "✓ ${p.label}" else p.label,
                        subtitle = p.description,
                    ) {
                        manager.store.switchPolicy = p
                        rebuild()
                    }
                },
            )
        }
        return row
    }

    // ---------------- 风险与协议 ----------------

    private fun showAgreementMenu() {
        WeilianSheetDialog.showSheet(
            this,
            title = "风险与协议",
            items = listOf(
                WeilianSheetDialog.Item(
                    title = "重新阅读风险告知",
                    subtitle = "四条风险，逐条说明",
                ) {
                    ChannelRiskSheet.show(this) {
                        WeilianToast.ok(this, "已确认")
                        rebuild()
                    }
                },
                WeilianSheetDialog.Item(
                    title = "完整接入条款",
                    subtitle = "账号与凭据、风险与责任、合规使用",
                ) {
                    showSheetText("第三方模型账号接入条款",
                        chat.api.manyi.com.core.auth.ChannelRisk.AGREEMENT)
                },
            ),
        )
    }

    /** 用抽屉展示长文本（条款、致谢） */
    private fun showSheetText(title: String, body: String) {
        val tv = TextView(this).apply {
            text = body
            textSize = WeilianTokens.Type.BODY_SMALL
            setTextColor(colors.onSurfaceVariant)
            setLineSpacing(0f, 1.65f)
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }
        val scroll = ScrollView(this).apply { addView(tv) }
        WeilianSheetDialog.showDialog(
            this,
            title = title,
            contentCustom = scroll,
            confirmText = "关闭",
            cancelText = "",
            contentWidthPx = run {
                val w = resources.displayMetrics.widthPixels
                (w - dp(32) * 2 - dp(22) * 2).coerceAtLeast(dp(240))
            },
        )
    }

    private fun confirmClearAll() {
        WeilianSheetDialog.showDialog(
            this,
            title = "清空全部账号？",
            message = "会删除 ${manager.store.totalCount} 个账号及其本地凭据。\n" +
                    "总开关与风险确认状态会保留。此操作不可撤销。",
            confirmText = "清空",
            cancelText = "取消",
            danger = true,
        ) {
            manager.resetAll()
            WeilianToast.ok(this, "已清空全部账号")
            rebuild()
        }
    }

    // ---------------- 组件 ----------------

    private fun section(text: String): View = TextView(this).apply {
        this.text = text
        textSize = WeilianTokens.Type.CAPTION
        setTextColor(colors.primary)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        letterSpacing = 0.06f
        setPadding(
            0,
            dp(WeilianTokens.Space.PAGE_SECTION),
            0,
            dp(WeilianTokens.Space.SECTION_GAP)
        )
    }

    private fun card(build: (LinearLayout) -> Unit): View {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = weilianBg(
                colors.surface,
                dp(WeilianTokens.Shape.LG.toInt()).toFloat(),
                dp(1).toFloat(),
                colors.outlineVariant
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(WeilianTokens.Space.CARD_GAP) }
        }
        build(c)
        return c
    }

    private fun navRow(
        title: String,
        subtitle: String,
        enabled: Boolean,
        onClick: (() -> Unit)?,
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2)
            )
            alpha = if (enabled) 1f else 0.5f
            if (onClick != null && enabled) {
                background = rippleBg(this@ChannelActivity, weilianBg(0, 0f), colors.ripple)
            }
        }
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        info.addView(TextView(this).apply {
            text = title
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
        })
        if (subtitle.isNotBlank()) {
            info.addView(TextView(this).apply {
                text = subtitle
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant.alpha(0.85f))
                setPadding(0, dp(2), 0, 0)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }
        row.addView(info)
        row.addView(TextView(this).apply {
            text = "›"
            textSize = 18f
            setTextColor(colors.onSurfaceVariant)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
        })
        if (onClick != null && enabled) row.setOnClickListener { onClick() }
        return row
    }
}
