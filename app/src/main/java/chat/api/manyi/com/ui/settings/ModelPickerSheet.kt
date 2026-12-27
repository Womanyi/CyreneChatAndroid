package chat.api.manyi.com.ui.settings

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetDialog
import chat.api.manyi.com.core.auth.ModelNaming
import chat.api.manyi.com.core.model.ModelCap
import chat.api.manyi.com.core.model.ModelOption
import chat.api.manyi.com.core.model.Presets
import chat.api.manyi.com.core.model.ProviderPreset
import chat.api.manyi.com.core.store.SettingsStore
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.dp
import chat.api.manyi.com.ui.design.component.*

/**
 * 模型选择抽屉（功能 4 + 5）
 *
 * - 展示本地缓存的模型，不联网
 * - 分组显示：内置预设 / 自定义配置
 * - 支持搜索过滤
 * - 选中立即回调，用于聊天内切换
 */
class ModelPickerSheet(
    private val context: Context,
    private val colors: WeilianTokens.Colors,
    private val settings: SettingsStore,
    private val currentPresetId: String,
    private val currentModel: String,
    private val onPick: (presetId: String, modelId: String) -> Unit,
) {

    private val dialog = BottomSheetDialog(context, chat.api.manyi.com.R.style.Theme_Weilian_BottomSheet)
    private lateinit var listHost: LinearLayout
    private var query = ""

    /**
     * 各服务商的展开状态（presetId → 是否展开）。
     *
     * 存在内存里而不是持久化：用户下次打开时希望看到的是
     * 「当前在用的那个展开着、其余收着」这个可预测的状态，
     * 而不是上次乱点留下的布局。
     */
    /**
     * 各服务商的展开状态（presetId → 是否展开）。
     *
     * 默认**全部收起** —— 与聊天页的 ModelSheet 保持一致。
     * 渠道多了之后全展开会把屏幕塞满，先选服务商、再选模型更顺。
     */
    private val expanded = HashMap<String, Boolean>()

    /** 某组是否展开：用户手动展开过就听用户的，没动过就保持收起 */
    private fun isOpen(key: String): Boolean = expanded[key] ?: false

    /** 折叠分组的构建器：箭头动画、搜索强制展开都在里面 */
    private val group = CollapsibleGroup(context, colors)

    /** 密钥仓库，用于判断某供应商是否已配置 */
    private val vault = chat.api.manyi.com.core.security.ApiKeyVault(context)

    /** 该供应商是否已配置（有 Key 或为本地 Ollama） */
    private fun isConfigured(presetId: String): Boolean {
        if (presetId == "ollama") return true
        // 自定义 profile 的 Key
        val profile = settings.loadProfiles().firstOrNull {
            it.presetId == presetId || it.id == presetId
        }
        val ref = profile?.apiKeyRef ?: "key_$presetId"
        val k1 = vault.get(ref)
        val k2 = vault.get("key_$presetId")
        return k1.isNotBlank() || k2.isNotBlank()
    }

    fun show() {
        val panel = LinearLayout(context).apply {
            // 与 ModelSheet 同因：BottomSheetDialog 的底色来自 XML 主题，
            // 写死亮色，深色模式下会整块发白，必须代码里显式刷主题色。
            // 注意：不能直接写在 GradientDrawable().apply 里调用 colors.*
            // —— apply 的 receiver 是 drawable，属性查找会遮蔽外层的 colors。
            // 先取成局部变量再进 apply。
            val panelBgColor = colors.surfaceContainer
            val panelRadius = context.dp(WeilianTokens.Shape.XL.toInt()).toFloat()
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadii = floatArrayOf(
                    panelRadius, panelRadius, panelRadius, panelRadius,
                    0f, 0f, 0f, 0f
                )
                setColor(panelBgColor)
            }
            orientation = LinearLayout.VERTICAL
        }

        // ---- 标题行：标题 + 关闭键 ----
        //
        // 面板已经接近满屏，只靠下滑手势关闭时，手指在长列表里
        // 会先滚动列表而不是拖面板，用户会觉得「关不掉」。
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(20), context.dp(6), context.dp(8), context.dp(10))
        }
        titleRow.addView(TextView(context).apply {
            text = "选择模型"
            textSize = WeilianTokens.Type.BODY_LARGE
            setTextColor(colors.onSurface)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        titleRow.addView(TextView(context).apply {
            text = "✕"
            textSize = 17f
            setTextColor(colors.onSurfaceVariant)
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(context.dp(40), context.dp(40))
            background = rippleBg(
                context,
                weilianBg(0, context.dp(20).toFloat()),
                colors.ripple
            )
            contentDescription = "关闭"
            setOnClickListener { dialog.dismiss() }
        })
        panel.addView(titleRow)

        // 搜索框
        val search = weilianEditText(context, colors, "搜索模型或服务商").apply {
            setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    query = s?.toString().orEmpty().trim()
                    rebuild()
                }
            })
        }
        panel.addView(search, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = context.dp(16)
            marginEnd = context.dp(16)
            bottomMargin = context.dp(12)
        })

        // 列表
        listHost = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(8), 0, context.dp(8), context.dp(8))
        }
        val scroll = ScrollView(context).apply {
            addView(listHost)
        }
        panel.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        rebuild()

        dialog.setContentView(panel)
        runCatching {
            dialog.window?.setBackgroundDrawable(
                android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
            )
        }
        // 设置最大高度：按可用屏高的 92%，并允许拖到展开态。
        // 写死的 520dp 会让内容一多就「拖不上去」。
        val metrics = context.resources.displayMetrics
        dialog.behavior.peekHeight = (metrics.heightPixels * 0.92f).toInt()
        dialog.show()
        // show() 之后设 state 才生效（show 内部会重建 behavior）
        runCatching {
            dialog.behavior.state =
                com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        }
        // 与 ModelSheet 同因：Material 的外壳容器自带 XML 亮色 backgroundTint，
        // 必须在外壳上再刷一次主题色，否则深色模式圆角处漏白。
        applyBottomSheetTheme(dialog, colors, WeilianTokens.Shape.XL.toFloat())
    }

    private fun rebuild() {
        listHost.removeAllViews()

        var shown = 0
        // 搜索态下强制展开所有命中分组 —— 否则搜完还得一个个点开，
        // 等于把折叠省下的操作又还回去了
        val searching = query.isNotBlank()

        // ---- 用户自定义配置优先 ----
        val profiles = settings.loadProfiles()
        if (profiles.isNotEmpty()) {
            val visible = profiles.filter { p ->
                // 未配置密钥的自定义服务商不显示
                isConfigured(p.id) &&
                        (query.isBlank() || p.displayName.contains(query, true) ||
                                p.models.any { it.id.contains(query, true) })
            }
            visible.forEach { p ->
                val models = p.models.filter {
                    query.isBlank() || it.id.contains(query, true) ||
                            p.displayName.contains(query, true)
                }
                if (models.isEmpty()) return@forEach

                val isCurrent = p.id == currentPresetId
                val currentName = models.firstOrNull { it.id == currentModel }
                    ?.let { aliasOf(it) }
                listHost.addView(group.build(
                    title = p.displayName,
                    subtitle = when {
                        isCurrent && currentName != null -> currentName
                        else -> "${models.size} 个模型"
                    },
                    highlight = isCurrent,
                    initiallyOpen = isOpen(p.id),
                    forceOpen = searching,
                    onToggle = { expanded[p.id] = it },
                ) {
                    models.map { m ->
                        item(p.id, p.displayName, m, isCustom = true)
                    }
                })
                shown += models.size
            }
        }

        // ---- 内置预设（仅显示已配置的）----
        var hiddenCount = 0
        Presets.ALL.forEach { preset ->
            // 未配置密钥的供应商跳过；当前正在使用的始终显示
            val configured = isConfigured(preset.id) || preset.id == currentPresetId
            if (!configured) {
                hiddenCount++
                return@forEach
            }
            val models = visibleModels(preset, query)
            if (models.isEmpty()) return@forEach

            // 按能力分组：对话/多模态 与 语音/生图 分开列。
            // 之前 TTS 模型和对话模型混在一列，用户很难看出哪个能聊天。
            val (chatModels, otherModels) = models.partition { m ->
                val c = m.effectiveCaps
                ModelCap.TTS !in c && ModelCap.ASR !in c &&
                        ModelCap.IMAGE_GEN !in c && ModelCap.EMBEDDING !in c
            }

            addPresetGroup(
                presetId = preset.id,
                presetName = preset.name,
                chatModels = chatModels,
                otherModels = otherModels,
                searching = searching,
            )
            shown += models.size
        }

        // ---- 第三方渠道（仅显示已接入且有账号的）----
        //
        // 渠道模型不走 isConfigured（那是查 API Key 的），
        // 判据是「总开关打开 + 该渠道至少有一个账号」。
        // 总开关关闭时整段不出现 —— 关掉就是关掉，不能在模型栏里
        // 留一堆选了就报错的选项。
        val channelPresets = runCatching {
            val mgr = chat.api.manyi.com.core.auth.ChannelManager(context)
            val active = mgr.isActive
            val connected = mgr.store.connectedChannelIds()
            if (!active) emptyList() else {
                chat.api.manyi.com.core.auth.ChannelPresets.available(
                    isActive = true,
                    connected = connected,
                )
            }
        }.getOrDefault(emptyList())

        channelPresets.forEach { preset ->
            val models = visibleModels(preset, query)
            if (models.isEmpty()) return@forEach

            val (chatModels, otherModels) = models.partition { m ->
                val c = m.effectiveCaps
                ModelCap.TTS !in c && ModelCap.ASR !in c &&
                        ModelCap.IMAGE_GEN !in c && ModelCap.EMBEDDING !in c
            }
            addPresetGroup(
                presetId = preset.id,
                presetName = preset.name,
                chatModels = chatModels,
                otherModels = otherModels,
                searching = searching,
            )
            shown += models.size
        }

        // 提示还有多少供应商未配置
        if (hiddenCount > 0) {
            listHost.addView(TextView(context).apply {
                text = "另有 $hiddenCount 家服务商未配置 API Key\n去「设置 → API 与模型」填入后即可显示"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant.alpha(0.7f))
                gravity = Gravity.CENTER
                setPadding(0, context.dp(16), 0, context.dp(8))
            })
        }

        if (shown == 0) {
            listHost.addView(weilianEmpty(
                context, colors, "○", "没有匹配的模型", "换个关键词试试"
            ))
        }
    }

    /**
     * 加一个服务商分组。
     *
     * 对话模型与语音/生图模型分成两组 —— 这两类混在一起时用户很难看出
     * 哪个能聊天，选错直接请求失败。
     */
    private fun addPresetGroup(
        presetId: String,
        presetName: String,
        chatModels: List<ModelOption>,
        otherModels: List<ModelOption>,
        searching: Boolean,
    ) {
        val isCurrent = presetId == currentPresetId
        val all = chatModels + otherModels

        // 右侧摘要：当前在用的显示模型名，否则显示「N 个模型」
        val currentName = all.firstOrNull { it.id == currentModel }?.let { aliasOf(it) }
        val summary = if (isCurrent && currentName != null) currentName
        else "${all.size} 个模型"

        if (chatModels.isNotEmpty()) {
            listHost.addView(group.build(
                title = presetName,
                subtitle = summary,
                highlight = isCurrent,
                initiallyOpen = isOpen(presetId),
                forceOpen = searching,
                onToggle = { expanded[presetId] = it },
            ) {
                chatModels.map { m -> item(presetId, presetName, m, isCustom = false) }
            })
        }
        if (otherModels.isNotEmpty()) {
            // 语音/生图单独成组：标题要能自解释，不能靠用户猜
            val otherTitle = if (chatModels.isEmpty()) presetName
            else "$presetName · 语音与生成"
            // 同一预设的两段共用展开状态，但 key 要区分开
            val key = if (chatModels.isEmpty()) presetId else "$presetId#other"
            listHost.addView(group.build(
                title = otherTitle,
                subtitle = "${otherModels.size} 个",
                highlight = isCurrent,
                initiallyOpen = isOpen(key),
                forceOpen = searching,
                onToggle = { expanded[key] = it },
            ) {
                otherModels.map { m -> item(presetId, otherTitle, m, isCustom = false) }
            })
        }
    }

    /**
     * 合并内置模型 + 自定义模型 + 显示名别名（功能 2）
     *
     * 清单第 29 项：被用户隐藏的内置模型要过滤掉，
     * 即便是从「自定义模型」里补回来的同名条目也不能显示。
     */
    private fun visibleModels(preset: ProviderPreset, q: String): List<ModelOption> {
        val custom = settings.loadCustomModels(preset.id)
        val merged = LinkedHashMap<String, ModelOption>()
        preset.models.forEach { merged[it.id] = it }
        custom.forEach { merged[it.id] = it }

        return merged.values.filter { m ->
            !Presets.isModelHidden(preset.id, m.id) &&
                    (q.isBlank() || m.id.contains(q, true) ||
                            aliasOf(m).contains(q, true) ||
                            preset.name.contains(q, true))
        }
    }

    /**
     * 该显示的名字。
     *
     * 优先级：用户改过的别名 → 模型自带的友好名 → 原始 id。
     *
     * 中间这一层是新加的：上游 id 如 `sn-sensenova-6-8-flash`
     * 直接摆出来既难读也难记，所以 [ModelOption.displayName]
     * 预先存好了 `SenseNova 6.8 Flash` 这种写法。
     */
    private fun aliasOf(model: ModelOption): String {
        settings.loadAliases()[model.id]?.takeIf { it.isNotBlank() }?.let { return it }
        if (model.displayName.isNotBlank()) return model.displayName
        return model.id
    }

    private fun groupHeader(text: String): View = TextView(context).apply {
        this.text = text
        textSize = WeilianTokens.Type.CAPTION
        setTextColor(colors.primary)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(context.dp(12), context.dp(14), context.dp(12), context.dp(6))
    }

    private fun item(
        presetId: String,
        presetName: String,
        model: ModelOption,
        isCustom: Boolean,
    ): View {
        val selected = presetId == currentPresetId && model.id == currentModel
        val display = aliasOf(model)

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(12), context.dp(12), context.dp(12), context.dp(12))
            background = if (selected) {
                weilianBg(colors.primaryContainer, context.dp(12).toFloat())
            } else {
                rippleBg(
                    context,
                    weilianBg(0x00000000, context.dp(12).toFloat()),
                    colors.ripple
                )
            }
            setOnClickListener {
                onPick(presetId, model.id)
                settings.activePresetId = presetId
                dialog.dismiss()
            }
        }

        // 选中标记
        row.addView(TextView(context).apply {
            text = if (selected) "●" else "○"
            textSize = WeilianTokens.Type.BODY
            setTextColor(if (selected) colors.primary else colors.outline)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(context.dp(20), context.dp(20))
        })

        val info = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(context.dp(10), 0, 0, 0)
        }

        info.addView(TextView(context).apply {
            text = display
            textSize = WeilianTokens.Type.BODY
            setTextColor(if (selected) colors.onPrimaryContainer else colors.onSurface)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })

        // ---- 第二行：原始 id（若与显示名不同）----
        val sub = buildString {
            if (display != model.id) append(model.id)
            if (model.contextWindow > 0) {
                if (isNotEmpty()) append(" · ")
                append("${model.contextWindow / 1000}K")
            }
        }
        if (sub.isNotBlank()) {
            info.addView(TextView(context).apply {
                text = sub
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant.alpha(0.9f))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }

        // ---- 第三行：倍率 + 档位徽章 ----
        //
        // 这两项以前完全不显示，用户没法判断
        // 「flash 和 flash-lite 差在哪」「哪个是免费的」。
        if (model.priceFactor != null || model.effortCount > 0) {
            val badgeRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, context.dp(5), 0, 0)
            }

            model.priceFactor?.let { price ->
                val (bg, fg) = if (price <= 0.0) {
                    // 免费：用主题色强调，这是最该被看见的信息
                    colors.primaryContainer to colors.onPrimaryContainer
                } else {
                    colors.surfaceContainerHigh to colors.onSurfaceVariant
                }
                badgeRow.addView(TextView(context).apply {
                    text = ModelNaming.priceLabel(price).removePrefix("· ").trim()
                    textSize = WeilianTokens.Type.CAPTION - 1
                    setTextColor(fg)
                    setPadding(context.dp(7), context.dp(2), context.dp(7), context.dp(2))
                    background = weilianBg(bg, context.dp(6).toFloat())
                })
            }

            if (model.effortCount > 0) {
                badgeRow.addView(TextView(context).apply {
                    text = "${model.effortCount} 档"
                    textSize = WeilianTokens.Type.CAPTION - 1
                    setTextColor(colors.onSurfaceVariant)
                    setPadding(context.dp(7), context.dp(2), context.dp(7), context.dp(2))
                    background = weilianBg(
                        colors.surfaceContainerHigh,
                        context.dp(6).toFloat()
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = context.dp(6) }
                })
            }

            info.addView(badgeRow)
        }

        // 能力徽章：视觉 / 语音 / 识别 / 生图 / 多模态
        // 用 effectiveCaps —— 自定义模型即使没手选能力，
        // 也会按 id 自动推断出正确徽章（如 gpt-4o → 视觉）。
        val caps = model.effectiveCaps
        if (caps.isNotEmpty()) {
            info.addView(ModelBadges.build(context, colors, caps).apply {
                setPadding(0, context.dp(4), 0, 0)
            })
        }

        row.addView(info)
        return row
    }
}
