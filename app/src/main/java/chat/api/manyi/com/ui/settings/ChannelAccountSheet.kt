package chat.api.manyi.com.ui.settings

import android.app.Activity
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import chat.api.manyi.com.core.auth.AccountState
import chat.api.manyi.com.core.auth.ChannelAccount
import chat.api.manyi.com.core.auth.ChannelManager
import chat.api.manyi.com.core.auth.ChannelQuota
import chat.api.manyi.com.core.auth.ChannelRefresh
import chat.api.manyi.com.core.auth.ChannelSpec
import chat.api.manyi.com.core.auth.Channels
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.component.WeilianSheetDialog
import chat.api.manyi.com.ui.design.component.WeilianToast
import chat.api.manyi.com.ui.design.component.rippleBg
import chat.api.manyi.com.ui.design.component.weilianBg
import chat.api.manyi.com.ui.design.component.weilianDivider
import chat.api.manyi.com.ui.design.dp

/**
 * 某个渠道下的账号管理面板
 *
 * 呈现：
 *   · 该渠道支持的模型（预览，让用户知道接进来能用到什么）
 *   · 已有账号列表：昵称、状态、有效期、最近签到
 *   · 「添加账号」按钮（阶段二接通真实登录流程）
 *   · 每个账号可停用 / 改名 / 删除
 *
 * ## 阶段说明
 *
 * 阶段一只做「能看到、能管、能删」。真正的登录流程在阶段二，
 * 届时 [startLogin] 会替换成按 [ChannelSpec.loginKind] 分派的实现。
 * 现在点「添加账号」会明确告知尚未接入，而不是假装成功。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object ChannelAccountSheet {

    fun show(activity: Activity, spec: ChannelSpec) {
        if (activity.isFinishing || activity.isDestroyed) return
        val colors = WeilianTheme.colors(activity)
        val manager = ChannelManager(activity)

        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(4), 0, activity.dp(4), 0)
            layoutParams = LinearLayout.LayoutParams(
                contentWidth(activity),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // ---- 渠道信息 ----
        box.addView(TextView(activity).apply {
            text = spec.note.ifBlank { "${spec.vendor} · ${spec.displayName}" }
            textSize = WeilianTokens.Type.BODY_SMALL
            setTextColor(colors.onSurfaceVariant)
            setLineSpacing(0f, 1.45f)
            setPadding(0, 0, 0, activity.dp(12))
        })

        // ---- Qoder 加密组件自检 ----
        //
        // Qoder 的推理要靠 WASM 加密，组件跑在隐藏 WebView 里。
        // 这一段让用户能自己确认「组件到底能不能用」，
        // 而不是遇到一句「加密组件不可用」就无从下手。
        if (spec.id == "qoder" || spec.id == "qodercn") {
            box.addView(wasmDiagnosticRow(activity, colors))
        }

        // ---- 账号列表 ----
        val accounts = manager.accountsOf(spec.id)
        if (accounts.isEmpty()) {
            box.addView(emptyAccountsHint(activity, colors, spec))
        } else {
            accounts.forEachIndexed { i, acct ->
                box.addView(accountCard(activity, colors, manager, spec, acct))
                if (i < accounts.size - 1) {
                    box.addView(View(activity).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(8)
                        )
                    })
                }
            }
        }

        // ---- 支持模型 ----
        if (spec.models.isNotEmpty()) {
            box.addView(TextView(activity).apply {
                text = "可用的模型（${spec.models.size} 个）"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.primary)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                letterSpacing = 0.05f
                setPadding(0, activity.dp(16), 0, activity.dp(6))
            })
            box.addView(TextView(activity).apply {
                text = spec.models.joinToString("、")
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant.alpha(0.9f))
                setLineSpacing(0f, 1.55f)
            })
        }

        val scroll = ScrollView(activity).apply { addView(box) }

        WeilianSheetDialog.showDialog(
            activity,
            title = spec.displayName,
            contentCustom = scroll,
            confirmText = "添加账号",
            cancelText = "关闭",
            contentWidthPx = contentWidth(activity),
        ) {
            startLogin(activity, spec, manager)
        }
    }

    /**
     * 添加账号：按渠道的登录方式打开登录面板。
     *
     * 阶段二已接通的渠道会真的走登录流程；
     * 尚未接入的（Qoder / TRAE / ZCode / Gemini）明确告知，
     * 不伪装成功 —— 假装登录成功但没有真凭据，
     * 用户会在实际调用时遇到难懂的错误，比直说「还没做」糟糕得多。
     */
    private fun startLogin(activity: Activity, spec: ChannelSpec, manager: ChannelManager) {
        // 先探测这个渠道是否已经支持登录
        val supported = try {
            chat.api.manyi.com.core.auth.ChannelLogin.session(spec, "1.0")
            true
        } catch (e: chat.api.manyi.com.core.auth.ChannelException) {
            false
        }

        if (!supported) {
            WeilianToast.show(
                activity,
                "${spec.displayName} 的登录流程将在后续版本接通"
            )
            return
        }

        ChannelLoginSheet.show(activity, spec) {
            // 登录成功后刷新账号列表
            ChannelAccountSheet.show(activity, spec)
        }
    }

    /**
     * Qoder 加密组件的自检行。
     *
     * 点一下就跑一次真实的 WASM 调用（不是只看「文件在不在」）：
     * 加载 wasm → 实例化 → 调 generate_runtime_auth_fields →
     * 看返回里有没有 key / encrypt_user_info。
     *
     * 为什么要做成按钮而不是进门自动跑：首次加载要 200~500ms，
     * 且会常驻一个 WebView。只在用户关心的时候才付出这个代价。
     */
    private fun wasmDiagnosticRow(
        activity: Activity,
        colors: WeilianTokens.Colors,
    ): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = weilianBg(
                colors.surfaceContainerHigh.alpha(0.5f),
                activity.dp(WeilianTokens.Shape.SM.toInt()).toFloat()
            )
            setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = activity.dp(10) }
        }

        val title = TextView(activity).apply {
            text = "加密组件 · 点击自检"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.primary)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val result = TextView(activity).apply {
            text = "Qoder 的推理需要本地加密组件，点上面这行测一下能不能用"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            setLineSpacing(0f, 1.4f)
            setPadding(0, activity.dp(6), 0, 0)
        }

        row.addView(title)
        row.addView(result)
        row.setOnClickListener {
            title.text = "自检中…"
            result.setTextColor(colors.onSurfaceVariant)
            result.text = "正在加载 WASM（首次约需 1 秒）…"

            Thread {
                val msg = runCatching {
                    chat.api.manyi.com.core.auth.QoderWasmHost.selfTest(activity.applicationContext)
                }.getOrElse { "异常：${it.message}" }

                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    title.text = "加密组件 · 点击重测"
                    if (msg.startsWith("组件可用")) {
                        result.setTextColor(colors.primary)
                    } else {
                        result.setTextColor(colors.error)
                    }
                    result.text = msg
                }
            }.start()
        }

        return row
    }

    /**
     * 后台查额度，查到才显示。
     *
     * 查询失败一律静默 —— 额度只是辅助信息，不该因为上游临时抽风
     * 就弹错误、更不该把账号标成失效（那会让自动切换跳过好账号）。
     */
    private fun queryQuota(
        activity: Activity,
        spec: ChannelSpec,
        acct: ChannelAccount,
        row: android.widget.TextView,
        colors: WeilianTokens.Colors,
    ) {
        Thread {
            val stored = runCatching {
                ChannelManager(activity).secretOf(acct)
            }.getOrNull().orEmpty()
            if (stored.isBlank()) return@Thread

            val quota = ChannelQuota.query(spec, stored) ?: return@Thread
            activity.runOnUiThread {
                row.text = if (quota.detail.isBlank()) {
                    quota.label
                } else {
                    "${quota.label} · ${quota.detail}"
                }
                // 额度接近耗尽时用警示色，让用户一眼看到
                row.setTextColor(
                    if (quota.unit == "%") {
                        if (quota.amount <= 20) colors.error else colors.primary
                    } else {
                        if (quota.isZero) colors.error else colors.primary
                    }
                )
                row.visibility = View.VISIBLE
            }
        }.start()
    }

    // ---------------- 账号卡片 ----------------

    private fun accountCard(
        activity: Activity,
        colors: WeilianTokens.Colors,
        manager: ChannelManager,
        spec: ChannelSpec,
        acct: ChannelAccount,
    ): View {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = weilianBg(
                colors.surfaceContainer.alpha(0.6f),
                activity.dp(WeilianTokens.Shape.MD.toInt()).toFloat()
            )
            setPadding(activity.dp(14), activity.dp(12), activity.dp(14), activity.dp(12))
        }

        // 首行：昵称 + 状态徽章
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(TextView(activity).apply {
            text = acct.displayName
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        head.addView(stateBadge(activity, colors, acct))
        card.addView(head)

        // 次行：有效期 + 最近签到
        val meta = ArrayList<String>()
        meta.add(acct.expiryText())
        if (spec.supportsCheckin) {
            meta.add(
                if (acct.lastCheckinAt > 0L) {
                    "上次签到 ${fmtDate(acct.lastCheckinAt)}"
                } else {
                    "尚未签到"
                }
            )
        }
        if (acct.note.isNotBlank()) meta.add(acct.note)

        card.addView(TextView(activity).apply {
            text = meta.joinToString(" · ")
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            setPadding(0, activity.dp(4), 0, 0)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        })

        // 额度行：先占位，查到再填。
        //
        // 为什么不放进上面那行 meta：额度是**会变的**，而且查询要走网络，
        // 混进静态描述里会让整行在回填时闪烁。单独一行、查不到就隐藏，
        // 界面更稳。
        val quotaRow = TextView(activity).apply {
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.primary)
            setPadding(0, activity.dp(4), 0, 0)
            visibility = View.GONE
        }
        card.addView(quotaRow)
        queryQuota(activity, spec, acct, quotaRow, colors)

        // 操作行
        val actions = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, activity.dp(8), 0, 0)
        }
        actions.addView(actionBtn(activity, colors, if (acct.enabled) "停用" else "启用") {
            manager.setAccountEnabled(acct.id, !acct.enabled)
            WeilianToast.ok(activity, if (acct.enabled) "已停用" else "已启用")
            ChannelAccountSheet.show(activity, spec)
        })
        // 续期：只在渠道支持、且账号确实有续期令牌时显示。
        //
        // 无条件显示会让用户对着一个必然失败的按钮反复点；
        // 渠道没这个能力就直接不给入口。
        if (spec.supportsRefresh && acct.refreshable) {
            actions.addView(actionBtn(activity, colors, "续期") {
                doManualRefresh(activity, manager, spec, acct)
            })
        }
        actions.addView(actionBtn(activity, colors, "改名") {
            promptRename(activity, colors, manager, spec, acct)
        })
        actions.addView(actionBtn(activity, colors, "删除", danger = true) {
            confirmDelete(activity, colors, manager, spec, acct)
        })
        card.addView(actions)

        return card
    }

    /**
     * 手动续期。
     *
     * 走 [ChannelRefresh.refreshNow]，不看是否快过期 —— 用户点它就是因为
     * 怀疑账号不新鲜，用「还没到期」挡回去没有意义。
     *
     * 注意不能像查询额度那样静默失败：这是用户主动发起的操作，
     * 不给结果等于按了没反应。
     */
    private fun doManualRefresh(
        activity: Activity,
        manager: ChannelManager,
        spec: ChannelSpec,
        acct: ChannelAccount,
    ) {
        WeilianToast.show(activity, "正在续期…")
        Thread {
            val outcome = ChannelRefresh.refreshNow(activity.applicationContext, acct)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (outcome.ok) {
                    WeilianToast.ok(activity, "${spec.displayName} 已续期")
                } else if (outcome.skipped) {
                    // 「没有续期令牌」也走这条：需要重新登录，不是失败
                    WeilianToast.show(activity, outcome.message)
                } else {
                    WeilianToast.error(activity, outcome.message.ifBlank { "续期失败" })
                }
                // 重建面板，让有效期与状态徽章刷新成新值
                ChannelAccountSheet.show(activity, spec)
            }
        }.start()
    }

    private fun stateBadge(
        activity: Activity,
        colors: WeilianTokens.Colors,
        acct: ChannelAccount,
    ): View {
        val (bg, fg) = when {
            !acct.enabled -> colors.surfaceVariant to colors.onSurfaceVariant
            acct.isCooling() -> colors.errorContainer to colors.error
            acct.state == AccountState.EXPIRED -> colors.errorContainer to colors.error
            else -> colors.primaryContainer to colors.onPrimaryContainer
        }
        return TextView(activity).apply {
            text = if (!acct.enabled) "已停用" else {
                if (acct.isCooling()) "冷静中" else acct.state.label
            }
            textSize = 10f
            includeFontPadding = false
            setTextColor(fg)
            background = weilianBg(bg, activity.dp(WeilianTokens.Shape.XS.toInt()).toFloat())
            setPadding(activity.dp(7), activity.dp(2), activity.dp(7), activity.dp(3))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = activity.dp(6) }
        }
    }

    private fun actionBtn(
        activity: Activity,
        colors: WeilianTokens.Colors,
        text: String,
        danger: Boolean = false,
        onClick: () -> Unit,
    ): View = TextView(activity).apply {
        this.text = text
        textSize = WeilianTokens.Type.CAPTION
        setTextColor(if (danger) colors.error else colors.primary)
        gravity = Gravity.CENTER
        setPadding(activity.dp(12), activity.dp(6), activity.dp(12), activity.dp(6))
        background = rippleBg(
            activity,
            weilianBg(
                colors.surfaceContainerHigh,
                activity.dp(WeilianTokens.Shape.FULL.toInt()).toFloat()
            ),
            colors.ripple
        )
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = activity.dp(8) }
        setOnClickListener { onClick() }
    }

    private fun promptRename(
        activity: Activity,
        colors: WeilianTokens.Colors,
        manager: ChannelManager,
        spec: ChannelSpec,
        acct: ChannelAccount,
    ) {
        val input = chat.api.manyi.com.ui.design.component.weilianEditText(
            activity, colors, "给这个账号起个名字"
        ).apply {
            setText(acct.nickname)
            setSelection(text.length)
            setPadding(activity.dp(12), activity.dp(10), activity.dp(12), activity.dp(10))
        }
        WeilianSheetDialog.showDialog(
            activity,
            title = "修改显示名",
            message = "同一个渠道有多个账号时，用名字区分更清楚。",
            contentCustom = input,
            confirmText = "保存",
            cancelText = "取消",
            contentWidthPx = contentWidth(activity),
        ) {
            val name = input.text.toString().trim()
            if (name.isBlank()) {
                WeilianToast.warn(activity, "名字不能为空")
                return@showDialog
            }
            manager.renameAccount(acct.id, name)
            WeilianToast.ok(activity, "已改名")
            ChannelAccountSheet.show(activity, spec)
        }
    }

    private fun confirmDelete(
        activity: Activity,
        colors: WeilianTokens.Colors,
        manager: ChannelManager,
        spec: ChannelSpec,
        acct: ChannelAccount,
    ) {
        WeilianSheetDialog.showDialog(
            activity,
            title = "删除账号？",
            message = "会删除「${acct.displayName}」及其本地凭据。\n" +
                    "上游的账号本身不受影响。此操作不可撤销。",
            confirmText = "删除",
            cancelText = "取消",
            danger = true,
        ) {
            manager.removeAccount(acct.id)
            WeilianToast.ok(activity, "已删除")
            ChannelAccountSheet.show(activity, spec)
        }
    }

    // ---------------- 空状态 ----------------

    private fun emptyAccountsHint(
        activity: Activity,
        colors: WeilianTokens.Colors,
        spec: ChannelSpec,
    ): View = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(activity.dp(16), activity.dp(28), activity.dp(16), activity.dp(20))
        background = weilianBg(
            colors.surfaceContainer.alpha(0.5f),
            activity.dp(WeilianTokens.Shape.MD.toInt()).toFloat()
        )
        addView(TextView(activity).apply {
            text = "还没有接入账号"
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
        })
        addView(TextView(activity).apply {
            text = "点下方「添加账号」开始。\n登录用的是你自己在 ${spec.vendor} 的账号。"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.5f)
            setPadding(0, activity.dp(6), 0, 0)
        })
    }

    // ---------------- 工具 ----------------

    private fun contentWidth(activity: Activity): Int {
        val screen = activity.resources.displayMetrics.widthPixels
        return (screen - activity.dp(32) * 2 - activity.dp(22) * 2)
            .coerceAtLeast(activity.dp(240))
    }

    private fun fmtDate(ts: Long): String = runCatching {
        android.text.format.DateFormat.format("MM-dd HH:mm", ts).toString()
    }.getOrDefault("—")
}
