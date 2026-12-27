package chat.api.manyi.com.ui.settings

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.R
import chat.api.manyi.com.core.model.ModelOption
import chat.api.manyi.com.core.model.Presets
import chat.api.manyi.com.core.model.Pricing
import chat.api.manyi.com.core.model.ProviderPreset
import chat.api.manyi.com.core.security.ApiKeyVault
import chat.api.manyi.com.core.store.SettingsStore
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.component.*
import chat.api.manyi.com.ui.design.dp
import java.util.Locale
import java.util.UUID
import chat.api.manyi.com.ui.design.applyEdgeToEdge

/**
 * API 配置页
 *
 * 功能 1 + 2 + 清单第 29 项：
 *  · 列出全部内置预设与用户自定义配置，展开即可编辑（不跳转新页面）
 *  · 每个模型右侧「⋯」→ 编辑参数 / 删除模型
 *      - 编辑参数：上下文窗口、输入价格、输出价格、是否支持视觉
 *      - 删除模型：自定义模型直接删；内置模型做「隐藏」
 *  · 供应商右侧「⋯」→ 自定义配置直接删；内置预设做「隐藏」
 *  · 「已隐藏」区块可以一键恢复，隐藏动作永远可逆
 *
 * 价格覆盖最终落在 Pricing 的用户覆盖层里，费用计算优先读用户值。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class ApiSettingsActivity : ScaledActivity() {

    private lateinit var colors: WeilianTokens.Colors
    private lateinit var settings: SettingsStore
    private lateinit var vault: ApiKeyVault
    private lateinit var host: LinearLayout

    @Volatile private var expandedPreset: String? = null

    /**
     * 当前正在构建的那一行的副标题 TextView。
     *
     * [rowItem] 与 [loadChannelQuota] 之间传引用用的临时槽 ——
     * 比给 rowItem 增加一个返回值再层层转手要干净，因为调用方
     * 是在 addView 之后才需要它。
     */
    private var subtitleSlot: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyEdgeToEdge()
        colors = WeilianTheme.colors(this)
        WeilianTheme.applyChrome(this)
        settings = SettingsStore(this)
        vault = ApiKeyVault(this)
        // 保证 Presets / Pricing 的内存态与存储一致（启动早期可能还没装配）
        runCatching { settings.syncOverrides() }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }

        root.addView(weilianTopBar(
            this, colors, "API 与模型",
            onBack = { finish() },
            onAction = { showResetDialog() },
            actionText = "恢复预设"
        ))

        root.addView(TextView(this).apply {
            text = "点击服务商展开编辑。模型右侧「⋯」可改上下文窗口与价格，也可以隐藏不需要的模型。" +
                    "API Key 使用 Android Keystore 加密存储，不会上传。"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
            setPadding(
                dp(WeilianTokens.Space.PAGE_H),
                dp(4),
                dp(WeilianTokens.Space.PAGE_H),
                dp(WeilianTokens.Space.M)
            )
            setLineSpacing(0f, 1.5f)
        })

        host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                dp(WeilianTokens.Space.M),
                0,
                dp(WeilianTokens.Space.M),
                dp(WeilianTokens.Space.XL)
            )
        }
        val scroll = ScrollView(this).apply { addView(host) }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        setContentView(root)
        rebuild()
    }

    // ---------------- 列表 ----------------

    private fun rebuild() {
        host.removeAllViews()

        // 用户自定义配置
        val profiles = settings.loadProfiles()
        if (profiles.isNotEmpty()) {
            host.addView(sectionLabel("我的配置"))
            profiles.forEach { p ->
                host.addView(rowItem(
                    title = p.displayName,
                    subtitle = "${p.baseUrl} · ${p.models.size} 个模型",
                    key = "profile:${p.id}",
                    onExpand = { buildProfileEditor(p) },
                    kind = RowKind.PROFILE,
                    onDelete = {
                        // 自定义配置：真删除
                        settings.deleteProfile(p.id)
                        WeilianToast.ok(this, "已删除配置")
                        rebuild()
                    },
                    onHide = null,
                    menuTitle = p.displayName,
                    menuModelCount = p.models.size,
                ))
            }
        }

        // ---- 第三方账号渠道 ----
        //
        // 放在「我的配置」之后、「内置服务商」之前：
        // 它和内置预设是同级的模型来源，但鉴权方式不同（账号额度而非 Key），
        // 所以单独成段，让用户一眼看出哪些是「接账号来的」。
        //
        // ⚠️ 只有「已接入且有账号」的渠道才列在这里。
        //    没接账号的渠道在「设置 → 第三方账号」里添加，
        //    不在这里堆一堆点了就报错的空行。
        val channelRows = runCatching {
            val mgr = chat.api.manyi.com.core.auth.ChannelManager(this)
            if (!mgr.isActive) emptyList() else {
                chat.api.manyi.com.core.auth.ChannelPresets.available(
                    isActive = true,
                    connected = mgr.store.connectedChannelIds(),
                )
            }
        }.getOrDefault(emptyList())

        if (channelRows.isNotEmpty()) {
            host.addView(sectionLabel("第三方账号"))
            channelRows.forEach { preset ->
                val sub = describeChannel(preset)
                subtitleSlot = null
                host.addView(rowItem(
                    title = preset.name,
                    subtitle = sub,
                    key = "channel:${preset.id}",
                    // 渠道的端点与模型由登录时的渠道信息决定，
                    // 这里给一个只读说明，不提供改 Key 的编辑器
                    onExpand = { buildChannelInfo(preset) },
                    kind = RowKind.PRESET,
                    onDelete = null,
                    onHide = null,
                    menuTitle = preset.name,
                    menuModelCount = preset.models.size,
                ))
                // 行已建好，把积分异步补到副标题上
                subtitleSlot?.let { loadChannelQuota(preset, it, sub) }
            }
        }

        // 内置预设（Presets.ALL 已过滤用户隐藏项）
        host.addView(sectionLabel("内置服务商"))
        Presets.ALL.forEach { preset ->
            host.addView(rowItem(
                title = preset.name,
                subtitle = describePreset(preset),
                key = "preset:${preset.id}",
                onExpand = { buildPresetEditor(preset) },
                kind = RowKind.PRESET,
                onDelete = null,
                onHide = {
                    settings.hidePreset(preset.id)
                    WeilianToast.ok(this, "已隐藏「${preset.name}」")
                    rebuild()
                },
                menuTitle = preset.name,
                menuModelCount = preset.models.size,
            ))
        }

        // 已隐藏：随时可以恢复
        val hiddenPresets = runCatching { Presets.hiddenPresetList() }.getOrDefault(emptyList())
        val hiddenModelRows = ArrayList<Triple<String, String, String>>()  // presetId, modelId, presetName
        Presets.rawAll().forEach { p ->
            Presets.hiddenModelList(p.id).forEach { m ->
                hiddenModelRows.add(Triple(p.id, m.id, p.name))
            }
        }
        if (hiddenPresets.isNotEmpty() || hiddenModelRows.isNotEmpty()) {
            host.addView(sectionLabel("已隐藏"))
            hiddenPresets.forEach { p ->
                host.addView(hiddenRow(
                    title = p.name,
                    subtitle = "供应商 · 已被隐藏",
                ) {
                    settings.showPreset(p.id)
                    WeilianToast.ok(this, "已恢复「${p.name}」")
                    rebuild()
                })
            }
            hiddenModelRows.forEach { (pid, mid, pname) ->
                host.addView(hiddenRow(
                    title = mid,
                    subtitle = "$pname · 模型已隐藏",
                ) {
                    settings.showModel(pid, mid)
                    WeilianToast.ok(this, "已恢复「$mid」")
                    rebuild()
                })
            }
            host.addView(weilianOutlinedButton(this, colors, "全部恢复显示").apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(44)
                ).apply { topMargin = dp(WeilianTokens.Space.S) }
                setOnClickListener {
                    settings.restoreAllHidden()
                    WeilianToast.ok(this@ApiSettingsActivity, "已全部恢复")
                    rebuild()
                }
            })
        }

        // 新建
        host.addView(weilianOutlinedButton(this, colors, "＋ 新建自定义配置").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
            ).apply { topMargin = dp(WeilianTokens.Space.ROW_GAP) }
            setOnClickListener { createNewProfile() }
        })
    }

    private enum class RowKind { PROFILE, PRESET }

    /**
     * 渠道信息卡（只读）。
     *
     * 渠道的鉴权走账号额度，不是用户填的 API Key，所以这里
     * 不提供 Key 输入框 —— 给一个「去哪管理」的说明更有用。
     */
    private fun buildChannelInfo(preset: ProviderPreset): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }

        fun line(label: String, value: String) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(4), 0, dp(4))
            }
            row.addView(TextView(this).apply {
                text = label
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant)
                layoutParams = LinearLayout.LayoutParams(
                    dp(76), ViewGroup.LayoutParams.WRAP_CONTENT
                )
            })
            row.addView(TextView(this).apply {
                text = value
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurface)
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            })
            box.addView(row)
        }

        line("类型", "第三方账号（账号额度）")
        line("接口地址", preset.baseUrl.ifBlank { "由渠道登录时决定" })
        line("模型数", "${preset.models.size} 个")
        if (preset.note.isNotBlank()) line("说明", preset.note)

        // ---- 模型列表：与内置预设同一套编辑能力 ----
        //
        // 渠道模型以前在这里只显示「N 个模型」一行字，什么都改不了。
        // 但用户对渠道模型的需求和对内置模型完全一样：
        // 想改显示名、想改上下文窗口、想藏掉不用的。
        //
        // 覆盖机制本来就是通用的（key 是 presetId:modelId），
        // 所以这里直接复用 modelRow，不需要另建一套。
        val channelId = chat.api.manyi.com.core.auth.Channels
            .channelIdOf(preset.id).orEmpty()
        val spec = chat.api.manyi.com.core.auth.Channels.byId(channelId)

        if (spec != null) {
            box.addView(fieldLabel("模型列表（⋯ 可改参数、改显示名或隐藏）"))

            // 这里必须用未过滤的完整列表：隐藏过的模型也要能看见、能恢复，
            // 否则用户藏掉之后就再也找不回来了。
            val full = chat.api.manyi.com.core.auth.ChannelPresets
                .toPreset(spec, applyOverrides = false)

            val aliases = settings.loadAliases()
            full.models.forEach { m ->
                box.addView(modelRow(
                    pricingKey = preset.id,
                    presetName = preset.name,
                    m = m,
                    alias = aliases[m.id] ?: "",
                    // 渠道模型是上游定的，没有「用户自定义模型」的概念，
                    // 所以不做删除，只给隐藏
                    isCustomModel = false,
                    onRemoveModel = null,
                    onChanged = { rebuild() },
                ))
            }

            // 隐藏了哪些、怎么恢复
            val hidden = full.models.filter {
                Presets.isModelHidden(preset.id, it.id)
            }
            if (hidden.isNotEmpty()) {
                box.addView(TextView(this).apply {
                    text = "已隐藏 ${hidden.size} 个：「" +
                            hidden.joinToString("、") { it.id } + "」"
                    textSize = WeilianTokens.Type.CAPTION
                    setTextColor(colors.onSurfaceVariant)
                    setLineSpacing(0f, 1.4f)
                    setPadding(dp(4), dp(8), 0, dp(4))
                })
                box.addView(weilianOutlinedButton(this, colors, "恢复全部隐藏").apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)
                    ).apply { topMargin = dp(6) }
                    setOnClickListener {
                        hidden.forEach { settings.showModel(preset.id, it.id) }
                        rebuild()
                    }
                })
            }

            box.addView(TextView(this).apply {
                text = "从账号拉取最新模型列表（会联网）"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.primary)
                setPadding(dp(4), dp(WeilianTokens.Space.M), 0, 0)
                setOnClickListener { refreshChannelModels(spec) }
            })
        }

        box.addView(TextView(this).apply {
            text = "渠道的登录、多账号与停用，都在「设置 → 第三方账号」里管理。"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant.alpha(0.8f))
            setLineSpacing(0f, 1.45f)
            setPadding(0, dp(10), 0, 0)
        })

        return box
    }

    /**
     * 从渠道账号拉取远端模型目录。
     *
     * 拉到后写入 SettingsStore 的自定义模型列表 —— 与内置预设的刷新
     * 走同一个存储，这样「远端有、兜底表没有」的新模型也能出现，
     * 并且同样支持改显示名/隐藏。
     */
    private fun refreshChannelModels(spec: chat.api.manyi.com.core.auth.ChannelSpec) {
        val presetId = chat.api.manyi.com.core.auth.Channels.presetIdOf(spec.id)
        WeilianToast.ok(this, "正在拉取 ${spec.displayName} 的模型列表…")

        Thread {
            val result = runCatching {
                val mgr = chat.api.manyi.com.core.auth.ChannelManager(this)
                val account = mgr.pickFor(spec.id)
                    ?: return@runCatching null to "该渠道还没有接入账号"
                val secret = mgr.secretOf(account)
                if (secret.isBlank()) return@runCatching null to "凭据读取失败，请重新登录"

                val list = chat.api.manyi.com.core.auth.ChannelClient.fetchModels(
                    baseUrl = spec.baseUrl,
                    storedCredential = secret,
                    spec = spec,
                )
                if (list.isEmpty()) null to "上游没有返回模型列表" else list to ""
            }.getOrElse { null to "拉取失败：${it.message}" }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val (models, err) = result
                if (models == null) {
                    WeilianToast.error(this, err.ifBlank { "拉取失败" })
                    return@runOnUiThread
                }
                // 合并进自定义模型（保留用户已有的参数覆盖）
                val merged = models.map { id ->
                    ModelOption(
                        id = id,
                        note = spec.displayName,
                        contextWindow = spec.contextOf(id),
                        vision = false,
                        kind = chat.api.manyi.com.core.model.ModelKind.CHAT,
                    )
                }
                settings.saveCustomModels(presetId, merged)
                WeilianToast.ok(this, "已更新：${models.size} 个模型")
                rebuild()
            }
        }.start()
    }

    /**
     * 渠道副标题。
     *
     * 不能复用 describePreset —— 那个会报「未配置 Key」，
     * 而渠道根本不走 API Key，显示这句话是误导。
     */
    private fun describeChannel(preset: ProviderPreset): String {
        val mgr = runCatching {
            chat.api.manyi.com.core.auth.ChannelManager(this)
        }.getOrNull()
        val counts = mgr?.store?.countOf(
            chat.api.manyi.com.core.auth.Channels.channelIdOf(preset.id).orEmpty()
        ) ?: 0
        val sb = StringBuilder("${preset.models.size} 个模型 · 账号额度")
        if (counts > 0) sb.append(" · $counts 个账号")
        return sb.toString()
    }

    /**
     * 后台查该渠道的积分，查到后把副标题补全。
     *
     * ## 为什么异步、且不阻塞渲染
     *
     * 积分要联网，每个渠道一次请求；如果同步查，11 个渠道会让
     * 「API 与模型」页卡住好几秒。所以先渲染「N 个模型 · 账号额度」，
     * 查到再**原地改写**那个 TextView。
     *
     * 查询失败一律静默 —— 积分是辅助信息，不该因为上游抽风就报错。
     *
     * @param row 要改写的副标题 TextView
     * @param base 原始副标题（查不到时保持原样）
     */
    private fun loadChannelQuota(
        preset: ProviderPreset,
        row: TextView,
        base: String,
    ) {
        val channelId = chat.api.manyi.com.core.auth.Channels.channelIdOf(preset.id)
            ?: return
        val spec = chat.api.manyi.com.core.auth.Channels.byId(channelId) ?: return

        Thread {
            val quota = runCatching {
                val mgr = chat.api.manyi.com.core.auth.ChannelManager(this)
                val acct = mgr.pickFor(channelId) ?: return@runCatching null
                val stored = mgr.secretOf(acct)
                if (stored.isBlank()) return@runCatching null
                chat.api.manyi.com.core.auth.ChannelQuota.query(spec, stored)
            }.getOrNull() ?: return@Thread

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                row.text = buildString {
                    append(base)
                    append(" · ")
                    append(quota.label)
                }
                // 额度见底时用警示色，一眼能看到
                val danger = if (quota.unit == "%") quota.amount <= 20 else quota.amount <= 0
                row.setTextColor(if (danger) colors.error else colors.primary)
            }
        }.start()
    }

    private fun describePreset(p: ProviderPreset): String {
        val key = vault.get("key_${p.id}")
        val keyState = if (key.isBlank()) "未配置 Key" else "Key 已保存"
        val custom = settings.loadCustomModels(p.id).size
        val aliasCount = settings.loadAliases().keys.count { k ->
            p.models.any { it.id == k }
        }
        val priced = p.models.count { Pricing.paramsOf(p.id, it.id)?.hasPrice == true }
        val sb = StringBuilder("${p.models.size} 个模型 · $keyState")
        if (custom > 0) sb.append(" · 自定义 $custom")
        if (aliasCount > 0) sb.append(" · 改名 $aliasCount")
        if (priced > 0) sb.append(" · 自定义价格 $priced")
        return sb.toString()
    }

    private fun sectionLabel(text: String): View = TextView(this).apply {
        this.text = text
        textSize = WeilianTokens.Type.CAPTION
        setTextColor(colors.primary)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        letterSpacing = 0.06f
        setPadding(
            dp(WeilianTokens.Space.XS),
            dp(WeilianTokens.Space.PAGE_SECTION),
            dp(WeilianTokens.Space.XS),
            dp(WeilianTokens.Space.SECTION_GAP)
        )
    }

    /**
     * 可展开行。
     *
     * @param onDelete 自定义配置：真删除
     * @param onHide   内置预设：隐藏
     */
    private fun rowItem(
        title: String,
        subtitle: String,
        key: String,
        onExpand: () -> View,
        kind: RowKind,
        onDelete: (() -> Unit)?,
        onHide: (() -> Unit)?,
        menuTitle: String,
        menuModelCount: Int,
    ): View {
        val wrap = LinearLayout(this).apply {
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

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.ROW_GAP / 2),
                dp(8),
                dp(WeilianTokens.Space.ROW_GAP / 2)
            )
            background = rippleBg(this@ApiSettingsActivity, weilianBg(0, 0f), colors.ripple)
        }

        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        info.addView(TextView(this).apply {
            text = title
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        })
        val subtitleView = TextView(this).apply {
            text = subtitle
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant.alpha(0.9f))
            setPadding(0, dp(2), 0, 0)
        }
        info.addView(subtitleView)
        // 渠道行：副标题稍后会被积分查询原地改写，这里把 handler 挂出去
        subtitleSlot = subtitleView
        header.addView(info)

        // 「⋯」菜单：编辑参数 / 删除（或隐藏）
        header.addView(TextView(this).apply {
            text = "⋯"
            textSize = 20f
            setTextColor(colors.onSurfaceVariant)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setOnClickListener {
                showProviderMenu(menuTitle, kind, menuModelCount, onDelete, onHide)
            }
        })

        header.addView(TextView(this).apply {
            text = "›"
            textSize = 18f
            setTextColor(colors.onSurfaceVariant)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(40))
        })

        wrap.addView(header)

        // 展开区（懒加载 + 高度动画）
        val body = FrameLayout(this)
        wrap.addView(body)

        /**
         * 展开/收起。
         *
         * 以前是直接切 `visibility`，内容瞬间出现 —— 在长列表里
         * 下面的行会整块跳走，用户很容易看丢自己点的是哪一行。
         *
         * 现在做 200ms 的高度补间：起点是当前高度，终点是
         * measure 出来的自然高度。不写死像素，所以字体放大、
         * 显示名变长都不会算错。
         *
         * 「收起时 removeAllViews」保留：那是有意的内存回收，
         * 长列表里每个渠道都挂着完整编辑器会吃掉不少内存。
         */
        var opening = false
        fun setOpen(open: Boolean, animate: Boolean) {
            if (open == opening && body.childCount > 0) return
            opening = open

            if (open && body.childCount == 0) body.addView(onExpand())

            if (!animate) {
                if (!open) body.removeAllViews()
                body.visibility = if (open) View.VISIBLE else View.GONE
                return
            }

            val start = if (body.visibility == View.VISIBLE) body.height.coerceAtLeast(0) else 0
            body.layoutParams = body.layoutParams?.also {
                it.height = ViewGroup.LayoutParams.WRAP_CONTENT
            }
            body.visibility = View.VISIBLE
            body.measure(
                View.MeasureSpec.makeMeasureSpec(wrap.width, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            val end = body.measuredHeight

            android.animation.ValueAnimator.ofInt(start, if (open) end else 0).apply {
                duration = 200L
                interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener { va ->
                    body.layoutParams = body.layoutParams?.also {
                        it.height = va.animatedValue as Int
                    }
                    body.requestLayout()
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        body.layoutParams = body.layoutParams?.also {
                            it.height = ViewGroup.LayoutParams.WRAP_CONTENT
                        }
                        body.visibility = if (open) View.VISIBLE else View.GONE
                        // 收起后才回收，动画过程中还要用这些子视图
                        if (!open) body.removeAllViews()
                        body.requestLayout()
                    }
                })
            }.start()
        }

        header.setOnClickListener { setOpen(!opening, animate = true) }

        return wrap
    }

    /**
     * 供应商级菜单。
     *
     * 自定义配置 → 删除（不可撤销）
     * 内置预设   → 隐藏（可恢复，不丢 Key 与参数）
     */
    private fun showProviderMenu(
        title: String,
        kind: RowKind,
        modelCount: Int,
        onDelete: (() -> Unit)?,
        onHide: (() -> Unit)?,
    ) {
        val items = ArrayList<WeilianSheetDialog.Item>()

        if (kind == RowKind.PROFILE && onDelete != null) {
            items.add(WeilianSheetDialog.Item(
                title = "删除此配置",
                subtitle = "此操作不可撤销",
                danger = true,
            ) { onDelete() })
        }
        if (kind == RowKind.PRESET && onHide != null) {
            items.add(WeilianSheetDialog.Item(
                title = "隐藏此供应商",
                subtitle = "不删除 Key 与模型参数，随时可在「已隐藏」里恢复",
                danger = true,
            ) { onHide() })
        }

        if (items.isEmpty()) {
            WeilianToast.show(this, "「$title」暂无可执行操作")
            return
        }
        WeilianSheetDialog.showSheet(
            this,
            title = "$title · $modelCount 个模型",
            items = items,
        )
    }

    /** 「已隐藏」列表里的一行，点恢复 */
    private fun hiddenRow(title: String, subtitle: String, onRestore: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = weilianBg(
                colors.surfaceContainer,
                dp(WeilianTokens.Shape.MD.toInt()).toFloat()
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(WeilianTokens.Space.S) }
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.M),
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.M)
            )
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(this).apply {
            text = title
            textSize = WeilianTokens.Type.BODY_SMALL
            setTextColor(colors.onSurfaceVariant)
        })
        col.addView(TextView(this).apply {
            text = subtitle
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant.alpha(0.7f))
            setPadding(0, dp(2), 0, 0)
        })
        row.addView(col)
        row.addView(TextView(this).apply {
            text = "恢复"
            textSize = WeilianTokens.Type.LABEL
            setTextColor(colors.primary)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = weilianBg(
                colors.primaryContainer.alpha(0.55f),
                dp(WeilianTokens.Shape.FULL.toInt()).toFloat()
            )
            setOnClickListener { onRestore() }
        })
        return row
    }

    // ---------------- 编辑器：内置预设 ----------------

    private fun buildPresetEditor(preset: ProviderPreset): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                0,
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.CARD_PAD_V)
            )
        }

        // baseUrl
        box.addView(fieldLabel("接口地址"))
        val urlInput = weilianEditText(this, colors, preset.baseUrl).apply {
            setText(settings.loadProfiles().firstOrNull { it.presetId == preset.id }?.baseUrl
                ?: preset.baseUrl)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        box.addView(urlInput)

        // API Key
        box.addView(fieldLabel("API Key"))
        val keyInput = weilianEditText(this, colors, preset.keyHint.ifBlank { "填入你的 Key" }).apply {
            setText(vault.get("key_${preset.id}"))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(keyInput)

        // 操作按钮
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(WeilianTokens.Space.M), 0, dp(WeilianTokens.Space.XS))
        }
        btnRow.addView(weilianOutlinedButton(this, colors, "测试连接").apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(8) }
            setOnClickListener {
                testConnection(preset.id, urlInput.text.toString(), keyInput.text.toString())
            }
        })
        btnRow.addView(weilianButton(this, colors, "保存").apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
            setOnClickListener {
                savePresetConfig(preset.id, urlInput.text.toString().trim(), keyInput.text.toString())
                WeilianToast.ok(this@ApiSettingsActivity, "已保存")
                rebuild()
            }
        })
        box.addView(btnRow)

        // 模型列表
        box.addView(fieldLabel("模型列表（⋯ 可改参数或隐藏）"))

        val custom = settings.loadCustomModels(preset.id)
        val customIds = custom.map { it.id }.toSet()
        val merged = LinkedHashMap<String, ModelOption>()
        preset.models.forEach { merged[it.id] = it }
        custom.forEach { merged[it.id] = it }

        val aliases = settings.loadAliases()
        merged.values.forEach { m ->
            box.addView(modelRow(
                pricingKey = preset.id,
                presetName = preset.name,
                m = m,
                alias = aliases[m.id] ?: "",
                isCustomModel = m.id in customIds,
                // 自定义模型可删；内置模型只能隐藏，所以这里对内置项传 null
                onRemoveModel = if (m.id in customIds) {
                    {
                        confirmRemoveModel(preset.name, m.id) {
                            val list = settings.loadCustomModels(preset.id)
                                .filterNot { it.id == m.id }
                            settings.saveCustomModels(preset.id, list)
                            settings.saveModelParams(preset.id, m.id, null)
                            rebuild()
                        }
                    }
                } else null,
                onChanged = { rebuild() },
            ))
        }

        // 添加自定义模型
        box.addView(weilianOutlinedButton(this, colors, "＋ 添加模型").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)
            ).apply { topMargin = dp(WeilianTokens.Space.S) }
            setOnClickListener { showAddModel(preset.id) }
        })

        // 刷新模型列表（显式联网）
        box.addView(TextView(this).apply {
            text = "从服务商拉取最新模型列表（会联网）"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.primary)
            setPadding(dp(4), dp(WeilianTokens.Space.M), 0, 0)
            setOnClickListener { refreshModels(preset) }
        })

        return box
    }

    /**
     * 模型行。
     *
     * 副标题把「实时生效的三件事」都写出来：显示名、上下文窗口、视觉、价格。
     * 用户只改其中一项也能立刻在列表里看到变化。
     *
     * @param pricingKey 计价与参数覆盖用的 key：内置预设用 preset.id，自定义配置用 profile.id
     * @param isCustomModel true 表示这是用户自己加的模型（删除时直接移除）
     */
    /**
     * 模型行。
     *
     * 副标题把「实时生效的几件事」都写出来：显示名、上下文窗口、视觉、价格，
     * 用户只改其中一项也能立刻在列表里看到变化。
     *
     * @param pricingKey 计价与参数覆盖用的 key：内置预设用 preset.id，自定义配置用 profile.id
     * @param onRemoveModel 非 null 表示这个模型可以真删（自定义模型 / 自定义配置里的模型）；
     *                      为 null 时菜单里给的是「隐藏模型」
     * @param onChanged 参数或显示名改动后如何刷新（默认整页重建）
     */
    private fun modelRow(
        pricingKey: String,
        presetName: String,
        m: ModelOption,
        alias: String,
        isCustomModel: Boolean,
        onRemoveModel: (() -> Unit)? = null,
        onChanged: (() -> Unit)? = null,
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(WeilianTokens.Space.M), 0, dp(WeilianTokens.Space.M))
        }

        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        info.addView(TextView(this).apply {
            text = alias.ifBlank { m.id }
            textSize = WeilianTokens.Type.LABEL
            setTextColor(colors.onSurface)
        })

        val sub = buildString {
            if (alias.isNotBlank()) append(m.id).append(" · ")
            append(ctxText(m.contextWindow))
            val price = Pricing.priceText(pricingKey, m.id)
            if (price.isNotBlank()) append(" · ").append(price)
            if (isCustomModel) append(" · 自定义")
        }
        info.addView(TextView(this).apply {
            text = sub
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant.alpha(0.85f))
            setPadding(0, dp(2), 0, 0)
        })

        // 能力徽章：让用户在这里就能看出这是对话 / 视觉 / 语音 / 生图模型
        val caps = m.effectiveCaps
        if (caps.isNotEmpty()) {
            info.addView(ModelBadges.build(this, colors, caps).apply {
                setPadding(0, dp(4), 0, 0)
            })
        }
        row.addView(info)

        // ⋯：编辑参数 / 改显示名 / 删除（或隐藏）
        row.addView(TextView(this).apply {
            text = "⋯"
            textSize = 18f
            setTextColor(colors.onSurfaceVariant)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
            setOnClickListener {
                showModelMenu(pricingKey, presetName, m, alias, onRemoveModel, onChanged)
            }
        })

        return row
    }

    /** 上下文窗口的短写法：1M / 128K */
    private fun ctxText(win: Int): String = when {
        win <= 0 -> "窗口未设置"
        win >= 1_000_000 -> String.format(Locale.US, "%.1fM", win / 1_000_000.0)
        else -> "${win / 1000}K"
    }

    private fun fieldLabel(t: String): View = TextView(this).apply {
        text = t
        textSize = WeilianTokens.Type.CAPTION
        setTextColor(colors.onSurfaceVariant)
        setPadding(dp(4), dp(WeilianTokens.Space.M), 0, dp(6))
    }

    // ---------------- 模型级菜单与参数编辑 ----------------

    private fun showModelMenu(
        pricingKey: String,
        presetName: String,
        m: ModelOption,
        alias: String,
        onRemoveModel: (() -> Unit)?,
        onChanged: (() -> Unit)?,
    ) {
        val items = ArrayList<WeilianSheetDialog.Item>()

        items.add(WeilianSheetDialog.Item(
            title = "编辑参数",
            subtitle = "上下文窗口 / 输入价格 / 输出价格 / 视觉",
        ) { showEditParams(pricingKey, m, onChanged) })

        items.add(WeilianSheetDialog.Item(
            title = "修改显示名",
            subtitle = if (alias.isBlank()) "当前：${m.id}" else "当前：$alias",
        ) { showRenameModel(m.id, alias, onChanged) })
        if (onRemoveModel != null) {
            // 自定义模型：真删
            items.add(WeilianSheetDialog.Item(
                title = "删除模型",
                subtitle = "从模型列表里移除，不可撤销",
                danger = true,
            ) { confirmRemoveModel(presetName, m.id, onRemoveModel) })
        } else {
            // 内置模型：隐藏（可恢复）
            items.add(WeilianSheetDialog.Item(
                title = "隐藏模型",
                subtitle = "不删除配置，随时可在「已隐藏」里恢复",
                danger = true,
            ) { confirmHideModel(pricingKey, presetName, m.id, onChanged) })
        }

        WeilianSheetDialog.showSheet(this, title = m.id, items = items)
    }

    /**
     * 编辑参数弹窗。
     *
     * 预填的是「当前生效值」：内置价格表里有价的模型会直接把价格填进去，
     * 用户想恢复内置价，把价格清空即可。
     */
    private fun showEditParams(
        pricingKey: String,
        m: ModelOption,
        onChanged: (() -> Unit)?,
    ) {
        val effective = Pricing.paramsOf(pricingKey, m.id)
        val rate = runCatching { Pricing.rateFor(pricingKey, m.id) }.getOrNull()

        fun numInput(hint: String, value: String): android.widget.EditText =
            weilianEditText(this, colors, hint).apply {
                setText(value)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                        android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                maxLines = 1
            }

        // 口径：currentWindow 是「当前生效值」（用户改过就用用户的，否则预设值）
        val currentWindow = effective?.contextWindow ?: m.contextWindow
        val currentVision = effective?.vision ?: m.vision

        val ctxInput = numInput(
            "默认 ${Pricing.DEFAULT_CONTEXT_WINDOW}",
            currentWindow.toString()
        )
        val inInput = numInput(
            "每百万 tokens，留空沿用内置价",
            rate?.let { fmtPrice(it.inputMiss) } ?: ""
        )
        val outInput = numInput(
            "每百万 tokens，留空沿用内置价",
            rate?.let { fmtPrice(it.output) } ?: ""
        )
        val visionSwitch = android.widget.Switch(this).apply {
            isChecked = currentVision
            setTextColor(colors.onSurface)
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(WeilianTokens.Space.S), dp(2), 0)

            addView(fieldLabel("上下文窗口（tokens）"))
            addView(ctxInput)

            addView(fieldLabel("输入价格（每百万 token）"))
            addView(inInput)

            addView(fieldLabel("输出价格（每百万 token）"))
            addView(outInput)

            addView(fieldLabel("是否支持视觉"))
            addView(LinearLayout(this@ApiSettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@ApiSettingsActivity).apply {
                    text = if (visionSwitch.isChecked) "支持图片输入" else "纯文本模型"
                    textSize = WeilianTokens.Type.BODY_SMALL
                    setTextColor(colors.onSurfaceVariant)
                    layoutParams = LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                    )
                })
                addView(visionSwitch)
            })

            addView(TextView(this@ApiSettingsActivity).apply {
                text = "价格单位跟随该供应商的币种（${Pricing.defaultCurrency(pricingKey)}）。" +
                        "清空价格 = 使用内置参考价。"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant.alpha(0.8f))
                setLineSpacing(0f, 1.4f)
                setPadding(0, dp(WeilianTokens.Space.M), 0, 0)
            })
        }

        // 开关文案跟着变
        visionSwitch.setOnCheckedChangeListener { _, checked ->
            val label = (visionSwitch.parent as? LinearLayout)?.getChildAt(0) as? TextView
            label?.text = if (checked) "支持图片输入" else "纯文本模型"
        }

        WeilianSheetDialog.showDialog(
            this,
            title = "模型参数",
            message = m.id,
            contentCustom = box,
            confirmText = "保存",
            cancelText = "取消",
        ) {
            val ctx = ctxInput.text.toString().trim().toIntOrNull()
                ?.coerceAtLeast(0) ?: currentWindow
            val inPrice = parsePrice(inInput.text.toString())
            val outPrice = parsePrice(outInput.text.toString())

            val params = Pricing.ModelParams(
                // 与预设值相同就存 null，表示「跟随预设」，以后预设变了也跟着变
                contextWindow = if (ctx > 0 && ctx != m.contextWindow) ctx else null,
                inputPrice = inPrice,
                outputPrice = outPrice,
                vision = if (visionSwitch.isChecked != m.vision) visionSwitch.isChecked else null,
            )
            settings.saveModelParams(pricingKey, m.id, params)
            WeilianToast.ok(this, "参数已保存，费用计算立即生效")
            (onChanged ?: { rebuild() }).invoke()
        }
    }

    /** 价格输入解析：非法或空 → UNSET_PRICE（沿用内置价） */
    private fun parsePrice(raw: String): Double {
        val t = raw.trim()
        if (t.isEmpty()) return Pricing.UNSET_PRICE
        val v = t.toDoubleOrNull() ?: return Pricing.UNSET_PRICE
        return if (v < 0) Pricing.UNSET_PRICE else v
    }

    /** 价格回填用：不带多余小数位 */
    private fun fmtPrice(v: Double): String =
        if (v == v.toLong().toDouble()) v.toLong().toString()
        else String.format(Locale.US, "%.4f", v).trimEnd('0').trimEnd('.')

    /** 隐藏内置模型（可恢复，不丢参数） */
    private fun confirmHideModel(
        pricingKey: String,
        presetName: String,
        modelId: String,
        onChanged: (() -> Unit)?,
    ) {
        WeilianSheetDialog.showDialog(
            this,
            title = "隐藏模型",
            message = "「$modelId」将从「$presetName」的模型选择器里消失。\n" +
                    "配置文件与已设参数不会删除，随时可以在「已隐藏」里恢复。",
            confirmText = "隐藏",
            cancelText = "取消",
            danger = true,
        ) {
            settings.hideModel(pricingKey, modelId)
            WeilianToast.ok(this, "已隐藏「$modelId」")
            (onChanged ?: { rebuild() }).invoke()
        }
    }

    /** 删除模型（自定义模型 / 自定义配置里的模型，真删） */
    private fun confirmRemoveModel(
        ownerName: String,
        modelId: String,
        onRemove: () -> Unit,
    ) {
        WeilianSheetDialog.showDialog(
            this,
            title = "删除模型",
            message = "「$modelId」将从「$ownerName」的模型列表里移除，此操作不可撤销。",
            confirmText = "删除",
            cancelText = "取消",
            danger = true,
        ) {
            onRemove()
            // 顺手清掉这个模型的价格覆盖，避免残留数据
            WeilianToast.ok(this, "已删除「$modelId」")
        }
    }

    // ---------------- 编辑器：自定义配置 ----------------

    private fun buildProfileEditor(p: chat.api.manyi.com.core.model.ApiProfile): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                dp(WeilianTokens.Space.CARD_PAD_H),
                0,
                dp(WeilianTokens.Space.CARD_PAD_H),
                dp(WeilianTokens.Space.CARD_PAD_V)
            )
        }

        box.addView(fieldLabel("显示名称"))
        val nameInput = weilianEditText(this, colors, "给这套配置起个名字").apply {
            setText(p.displayName)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        box.addView(nameInput)

        box.addView(fieldLabel("接口地址"))
        val urlInput = weilianEditText(this, colors, "https://api.example.com/v1").apply {
            setText(p.baseUrl)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        box.addView(urlInput)

        box.addView(fieldLabel("API Key"))
        val keyInput = weilianEditText(this, colors, "sk-...").apply {
            setText(vault.get(p.apiKeyRef))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        box.addView(keyInput)

        // 先建好输入框，再建「从上游获取」按钮 ——
        // 顺序不能反：按钮的点击回调里引用了 modelInput。
        val modelInput = weilianEditText(this, colors, "model-id-1\nmodel-id-2", multiline = true).apply {
            setText(p.models.joinToString("\n") { it.id })
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        // 模型行：左侧标题 + 右侧「从上游获取」
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(fieldLabel("模型（一行一个 model id）"), LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ))
            addView(TextView(this@ApiSettingsActivity).apply {
                text = "从上游获取"
                textSize = WeilianTokens.Type.LABEL
                setTextColor(colors.primary)
                setPadding(dp(10), dp(6), dp(4), dp(6))
                setOnClickListener {
                    fetchModelsFromUpstream(
                        urlInput.text.toString().trim(),
                        keyInput.text.toString().trim(),
                    ) { ids ->
                        if (ids.isNotEmpty()) {
                            modelInput.setText(ids.joinToString("\n"))
                            WeilianToast.ok(
                                this@ApiSettingsActivity,
                                "已获取 ${ids.size} 个模型，记得点保存"
                            )
                        }
                    }
                }
            })
        })

        box.addView(modelInput)

        // 已添加模型的参数入口（这个配置自己的模型，可改参数 / 直接删除）
        if (p.models.isNotEmpty()) {
            box.addView(fieldLabel("模型参数"))
            p.models.forEach { m ->
                box.addView(modelRow(
                    pricingKey = p.id,
                    presetName = p.displayName,
                    m = m,
                    alias = "",
                    isCustomModel = true,
                    onRemoveModel = {
                        confirmRemoveModel(p.displayName, m.id) {
                            val updated = p.copy(models = p.models.filterNot { it.id == m.id })
                            settings.upsertProfile(updated)
                            settings.saveModelParams(p.id, m.id, null)
                            rebuild()
                        }
                    },
                    onChanged = { rebuild() },
                ))
            }
        }

        box.addView(weilianButton(this, colors, "保存配置").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
            ).apply { topMargin = dp(WeilianTokens.Space.M) }
            setOnClickListener {
                val models = modelInput.text.toString().lines()
                    .map { it.trim() }.filter { it.isNotBlank() }
                    .map { id -> p.models.firstOrNull { it.id == id } ?: ModelOption(id, "", 128_000, false) }
                val updated = p.copy(
                    displayName = nameInput.text.toString().trim().ifBlank { p.displayName },
                    baseUrl = urlInput.text.toString().trim(),
                    models = models,
                )
                settings.upsertProfile(updated)
                vault.put(p.apiKeyRef, keyInput.text.toString().trim())
                WeilianToast.ok(this@ApiSettingsActivity, "已保存")
                rebuild()
            }
        })

        return box
    }

    private fun createNewProfile() {
        val id = UUID.randomUUID().toString()
        val p = chat.api.manyi.com.core.model.ApiProfile(
            id = id,
            presetId = "custom",
            displayName = "新配置",
            baseUrl = "https://api.example.com/v1",
            apiKeyRef = "profile_$id",
            models = listOf(ModelOption("your-model", "", 128_000, false)),
            createdAt = System.currentTimeMillis(),
            sortOrder = settings.loadProfiles().size,
            builtin = false,
        )
        settings.upsertProfile(p)
        rebuild()
        WeilianToast.show(this, "已创建，点开编辑")
    }

    // ---------------- 操作 ----------------

    /**
     * 从上游 OpenAI 兼容接口拉取模型列表（GET {baseUrl}/models）。
     *
     * 用于「自定义供应商」：用户填好地址和 Key 后，一键把上游真实可用的
     * 模型名同步过来，省得手打一堆 id（打错一个字就会 404）。
     *
     * 请求在后台线程跑，结果回主线程；失败会给出可读原因，不静默。
     */
    private fun fetchModelsFromUpstream(
        rawBaseUrl: String,
        apiKey: String,
        onDone: (List<String>) -> Unit,
    ) {
        val baseUrl = rawBaseUrl.trim().trimEnd('/')
        if (baseUrl.isBlank()) {
            WeilianToast.warn(this, "先填接口地址")
            return
        }
        if (apiKey.isBlank()) {
            WeilianToast.warn(this, "先填 API Key")
            return
        }
        WeilianToast.show(this, "正在获取模型列表…")

        Thread {
            runCatching {
                val url = java.net.URL("$baseUrl/models")
                val conn = url.openConnection() as java.net.HttpURLConnection
                conn.requestMethod = "GET"
                conn.connectTimeout = 15000
                conn.readTimeout = 20000
                conn.setRequestProperty("Authorization", "Bearer $apiKey")
                conn.setRequestProperty("Accept", "application/json")
                conn.connect()

                val code = conn.responseCode
                val text = runCatching {
                    (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.use { it.readText() }
                }.getOrNull().orEmpty()
                conn.disconnect()

                if (code !in 200..299) {
                    runOnUiThread {
                        WeilianToast.error(
                            this,
                            "获取失败（HTTP $code）：" + text.take(120)
                        )
                    }
                    return@Thread
                }

                val ids = ArrayList<String>()
                runCatching {
                    val o = org.json.JSONObject(text)
                    val arr = o.optJSONArray("data") ?: o.optJSONArray("models")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val item = arr.optJSONObject(i) ?: continue
                            val id = item.optString("id", "").ifBlank {
                                item.optString("name", "")
                            }
                            if (id.isNotBlank()) ids.add(id)
                        }
                    }
                }

                runOnUiThread {
                    if (ids.isEmpty()) {
                        WeilianToast.warn(this, "上游没有返回模型列表")
                    } else {
                        onDone(ids)
                    }
                }
            }.onFailure {
                runOnUiThread {
                    WeilianToast.error(this, "获取失败：" + (it.message ?: "网络异常"))
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun savePresetConfig(presetId: String, baseUrl: String, key: String) {
        // baseUrl 覆盖：存进一个特殊 profile
        val existing = settings.loadProfiles().firstOrNull { it.presetId == presetId }
        if (existing != null) {
            settings.upsertProfile(existing.copy(baseUrl = baseUrl))
        } else if (baseUrl != Presets.byId(presetId).baseUrl) {
            settings.upsertProfile(
                chat.api.manyi.com.core.model.ApiProfile(
                    id = "override_$presetId",
                    presetId = presetId,
                    displayName = Presets.byId(presetId).name,
                    baseUrl = baseUrl,
                    apiKeyRef = "key_$presetId",
                    models = Presets.byId(presetId).models,
                    builtin = true,
                )
            )
        }
        vault.put("key_$presetId", key)
    }

    private fun testConnection(presetId: String, baseUrl: String, key: String) {
        WeilianToast.show(this, "正在测试…")
        Thread {
            val preset = Presets.byId(presetId)
            val cfg = chat.api.manyi.com.core.model.ProviderConfig(
                presetId = presetId,
                baseUrl = baseUrl.ifBlank { preset.baseUrl },
                apiKey = key,
                model = preset.defaultModelId,
            )
            val client = chat.api.manyi.com.core.api.ApiClient()
            val r = client.testConnection(cfg, preset)
            runOnUiThread {
                val msg = r.fold(
                    onSuccess = { it },
                    onFailure = { "失败：${it.message?.take(80)}" }
                )
                if (r.isSuccess) WeilianToast.ok(this, msg) else WeilianToast.error(this, msg)
            }
        }.start()
    }

    private fun refreshModels(preset: ProviderPreset) {
        WeilianToast.show(this, "正在拉取模型列表…")
        Thread {
            val url = settings.loadProfiles().firstOrNull { it.presetId == preset.id }?.baseUrl
                ?: preset.baseUrl
            val key = vault.get("key_${preset.id}")
            val cfg = chat.api.manyi.com.core.model.ProviderConfig(
                presetId = preset.id, baseUrl = url, apiKey = key, model = ""
            )
            val client = chat.api.manyi.com.core.api.ApiClient()
            val r = client.listModels(cfg, preset)
            runOnUiThread {
                r.fold(
                    onSuccess = { list ->
                        val existing = settings.loadCustomModels(preset.id).associateBy { it.id }
                        val merged = list.map { existing[it.id] ?: it }
                        settings.saveCustomModels(preset.id, merged)
                        WeilianToast.ok(this, "已更新 ${list.size} 个模型")
                        rebuild()
                    },
                    onFailure = { WeilianToast.error(this, "失败：${it.message?.take(80)}") }
                )
            }
        }.start()
    }

    private fun showAddModel(presetId: String) {
        val input = weilianEditText(this, colors, "model-id").apply {
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        // 实时能力预览：用户一边打字，一边能看到这个 id 会被认成什么模型。
        // 这样「gpt-4o 是视觉模型」「flux-dev 是生图模型」不需要他手选。
        val preview = TextView(this).apply {
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.primary)
            setPadding(dp(4), dp(8), dp(4), 0)
            text = "输入模型名后自动识别能力"
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val id = s?.toString().orEmpty().trim()
                if (id.isBlank()) {
                    preview.text = "输入模型名后自动识别能力"
                    return
                }
                val caps = chat.api.manyi.com.core.model.ModelCapability.infer(id)
                val names = chat.api.manyi.com.core.model.ModelCapability.badges(caps)
                    .joinToString(" / ") { it.label }
                preview.text = "识别为：$names"
            }
        })

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(input)
            addView(preview)
        }

        WeilianSheetDialog.showDialog(
            this,
            title = "添加模型",
            message = "填服务商文档里的模型名。能力会按名称自动识别，添加后可在「⋯」里改参数。",
            contentCustom = box,
            confirmText = "添加",
            cancelText = "取消",
            // 卡片默认 WRAP_CONTENT，输入框在这种父容器里会缩成提示文字那么窄。
            // 给内容一个确定宽度，输入框才铺得开。
            contentWidthPx = run {
                val screen = resources.displayMetrics.widthPixels
                (screen - dp(32) * 2 - dp(22) * 2).coerceAtLeast(dp(240))
            },
        ) {
            val id = input.text.toString().trim()
            if (id.isNotBlank()) {
                val list = settings.loadCustomModels(presetId).toMutableList()
                if (list.none { it.id == id }) {
                    // 记住推断出的能力，之后模型行直接显示徽章
                    val caps = chat.api.manyi.com.core.model.ModelCapability.infer(id)
                    list.add(ModelOption(
                        id = id,
                        note = "",
                        contextWindow = Pricing.DEFAULT_CONTEXT_WINDOW,
                        vision = chat.api.manyi.com.core.model.ModelCap.VISION in caps ||
                                chat.api.manyi.com.core.model.ModelCap.MULTIMODAL in caps,
                        kind = chat.api.manyi.com.core.model.ModelCapability.kindOf(caps),
                        caps = caps,
                    ))
                    settings.saveCustomModels(presetId, list)
                    // 之前若被隐藏过，这里顺手恢复
                    if (Presets.isModelHidden(presetId, id)) settings.showModel(presetId, id)
                    WeilianToast.ok(this, "已添加 $id")
                    rebuild()
                } else {
                    WeilianToast.warn(this, "该模型已存在")
                }
            }
        }
    }

    private fun showRenameModel(
        modelId: String,
        currentAlias: String,
        onChanged: (() -> Unit)? = null,
    ) {
        val input = weilianEditText(this, colors, "显示名称").apply {
            setText(currentAlias)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        WeilianSheetDialog.showDialog(
            this,
            title = "修改显示名",
            message = "模型 ID：$modelId\n留空则恢复原名。",
            contentCustom = input,
            confirmText = "保存",
            cancelText = "取消",
        ) {
            settings.saveAlias(modelId, input.text.toString().trim())
            (onChanged ?: { rebuild() }).invoke()
        }
    }

    // ---------------- 恢复预设 ----------------

    private fun showResetDialog() {
        val check = android.widget.CheckBox(this).apply {
            text = "同时清除已保存的 API Key"
            textSize = WeilianTokens.Type.LABEL
            setTextColor(colors.onSurface)
            setPadding(dp(4), dp(WeilianTokens.Space.S), dp(4), 0)
        }

        WeilianSheetDialog.showDialog(
            this,
            title = "恢复预设默认值",
            message = "将清除你自定义的 API 配置、模型显示名、自定义模型、" +
                    "隐藏的供应商 / 模型，以及所有自定义价格。\n此操作不可撤销。",
            contentCustom = check,
            confirmText = "恢复",
            cancelText = "取消",
            danger = true,
        ) {
            val n = settings.resetToDefaults(alsoKeys = check.isChecked)
            WeilianToast.ok(
                this,
                if (n > 0) "已恢复，清除 $n 项自定义配置" else "已恢复到预设默认值"
            )
            rebuild()
        }
    }
}
