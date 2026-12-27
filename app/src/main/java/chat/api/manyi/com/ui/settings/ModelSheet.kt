package chat.api.manyi.com.ui.settings

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetDialog
import chat.api.manyi.com.core.model.ApiProfile
import chat.api.manyi.com.core.model.ModelCap
import chat.api.manyi.com.core.model.ModelOption
import chat.api.manyi.com.core.model.Presets
import chat.api.manyi.com.core.model.ProviderPreset
import chat.api.manyi.com.core.model.ThinkingStyle
import chat.api.manyi.com.core.security.ApiKeyVault
import chat.api.manyi.com.core.store.SettingsStore
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.dp
import chat.api.manyi.com.ui.design.component.*

/**
 * 模型 + 思考强度 合并抽屉
 *
 * 版式（自上而下）：
 *   ┌─ 思考强度 ──────────────────┐
 *   │ 关 ──●──────────── 极高      │  滑块 + 档位名
 *   └────────────────────────────┘
 *   我的配置 / DeepSeek / 小米 MiMo …
 *   ○ deepseek-flash   支持图片 · 1M
 *   ● deepseek-v4-pro  纯文本推理
 *
 * 强度档位来源：
 *   1. 内置预设的 effortValues（本地，立即可用）
 *   2. 抽屉打开时后台请求 /models 补充（多数厂商不返回档位，失败就静默）
 *   3. 都没有则用 low/medium/high 三档兜底
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class ModelSheet(
    private val context: Context,
    private val colors: WeilianTokens.Colors,
    private val settings: SettingsStore,
    private val currentPresetId: String,
    private val currentModel: String,
    private val onPick: (presetId: String, modelId: String) -> Unit,
) {

    private val dialog = BottomSheetDialog(
        context, chat.api.manyi.com.R.style.Theme_Weilian_BottomSheet
    )
    private val vault = ApiKeyVault(context)

    private lateinit var listHost: LinearLayout
    private lateinit var effortHost: LinearLayout
    private var query = ""

    /**
     * 各服务商的展开状态（presetId → 是否展开）。
     *
     * 默认**全部收起**：渠道多了之后（TRAE 43 个、Cline 447 个），
     * 全展开会把屏幕塞满，用户想找一个别的服务商要滑很久。
     * 收起状态下一屏能看十几家，先选服务商、再选模型，两步都短。
     *
     * 示意图：
     * ```
     * DeepSeek 深度求索   2 个模型   ›
     * 小米 MiMo          7 个模型   ›
     * Loomy              7 个模型   ›
     * ```
     *
     * 这张表用来**记住**用户手动展开的动作 —— 否则他一搜索、
     * 一点别的模型，刚展开的组又被收回去，等于操作白做。
     */
    private val expanded = HashMap<String, Boolean>()

    /** 某组是否展开：用户手动展开过就听用户的，没动过就保持收起 */
    private fun isOpen(key: String): Boolean = expanded[key] ?: false

    /** 折叠分组构建器，与设置页的选择器共用同一套交互 */
    private val group = CollapsibleGroup(context, colors)

    /** 当前选择的档位序号（滑块位置） */
    private var effortIndex = 0

    /** 当前供应商实际可用的档位值 */
    private var effortValues: List<String> = emptyList()

    /** 该供应商是否已配置 */
    private fun isConfigured(presetId: String): Boolean {
        if (presetId == "ollama") return true
        val profile = settings.loadProfiles().firstOrNull {
            it.presetId == presetId || it.id == presetId
        }
        val ref = profile?.apiKeyRef ?: "key_$presetId"
        return vault.get(ref).isNotBlank() ||
                vault.get("key_$presetId").isNotBlank()
    }

    fun show() {
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // 关键：面板必须显式刷上主题色。
            // BottomSheetDialog 的底色来自 Theme.Weilian.BottomSheet 这个 XML 主题，
            // 里面写死的是亮色的 weilian_surface_container，
            // 深色模式下整个面板仍然是亮底（用户实拍反馈过）。
            // 文字色虽然都从 colors 取，但底色不在代码里设就永远跟不上主题。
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
        }

        // ---- 标题行：标题 + 关闭键 ----
        //
        // 关闭键放在右上角固定位置，原因：这个面板已经改成「接近满屏」，
        // 只靠下滑手势关闭时，手指在长列表里滑动会先滚动列表而不是拖面板，
        // 用户会觉得「关不掉」。给一个明确的按钮最省事。
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(20), context.dp(6), context.dp(8), context.dp(10))
        }
        titleRow.addView(TextView(context).apply {
            text = "模型与思考强度"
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

        // ---- 搜索框 ----
        val search = weilianEditText(context, colors, "搜索模型或服务商").apply {
            setPadding(context.dp(14), context.dp(9), context.dp(14), context.dp(9))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    query = s?.toString().orEmpty().trim()
                    rebuildList()
                }
            })
        }
        panel.addView(search, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = context.dp(16)
            marginEnd = context.dp(16)
            topMargin = context.dp(2)
            bottomMargin = context.dp(8)
        })

        // ---- 模型列表（占满剩余空间）----
        listHost = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(8), 0, context.dp(8), context.dp(12))
        }
        panel.addView(ScrollView(context).apply {
            addView(listHost)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // ---- 推理等级区（固定在底部）----
        //
        // 从顶部移到底部：它只影响「接下来发的请求」，
        // 而且是调一次就很少再动的东西。放顶部会挤掉模型列表的
        // 可视高度，而用户打开这个面板 95% 是为了切模型。
        //
        // 底部固定 + 上方一条分隔线，视觉上从「列表的一部分」
        // 变成「面板的工具栏」，跟手不跟内容滚。
        effortHost = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(20), context.dp(12), context.dp(20), context.dp(14))
            background = weilianBg(colors.surfaceContainerHigh, 0f)
        }
        panel.addView(effortHost)

        dialog.setContentView(panel)
        // 窗口层也刷一次：圆角以外、状态栏下方的区域由 Window 自己绘制，
        // 不设的话深色下会露出亮色边。
        runCatching {
            dialog.window?.setBackgroundDrawable(
                android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
            )
        }

        /**
         * peekHeight 决定「收起状态下露出多高」，也决定了**能不能往上拖**。
         *
         * 以前写死 600dp，问题有两个：
         *   · 屏幕矮的机器上 600dp 已经接近满屏，再往上拖没有余量；
         *   · 内容比 600dp 高时，用户只能滚列表内部，整体拖不上去，
         *     手感就是「这个面板卡住了」。
         *
         * 现在按实际可用高度的 92% 给，并强制初始为展开态 ——
         * 模型列表本来就该占满可用的地方。
         */
        val metrics = context.resources.displayMetrics
        val maxSheet = (metrics.heightPixels * 0.92f).toInt()
        dialog.behavior.peekHeight = maxSheet

        rebuildEffort()
        rebuildList()
        dialog.show()
        // ⚠️ state 必须在 **show() 之后**设。
        // show() 内部会重建 behavior 并把它拉回 COLLAPSED，
        // 在之前设会被覆盖掉，表现就是「打开只有半截，还得自己往上拖」。
        runCatching {
            dialog.behavior.state =
                com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        }
        // 关键：把 Material 的外壳容器也刷成主题色。
        // 只在 panel 上设底色是不够的 —— BottomSheetDialog 会把 panel
        // 塞进 design_bottom_sheet 这一层，它的 backgroundTint 来自 XML
        // 主题里的亮色，深色模式下会在圆角处漏出一圈白边。
        // 必须在布局完成后执行，否则拿到的子 View 还不完整。
        dialog.window?.decorView?.post {
            applyBottomSheetTheme(dialog, colors, WeilianTokens.Shape.XL.toFloat())
        }
    }

    // ================= 思考强度 =================

    /**
     * 构建强度滑块。
     *
     * 版式照 DSH 的「推理等级」那一行（见 [ReasoningSliderView]）：
     *
     * ```
     * 推理等级                                    High ⌄
     * ●━━━━━━━━━━━━⬤━━━━━━━━━━━━━━━━━━━━━━━━━━━
     * 低                                        极高
     * ```
     *
     * 档位来源按这个顺序取，不能只看渠道默认：
     *   1. 当前模型自己的档位（[ChannelSpec.effortsOf]）
     *      —— Raccoon 每个模型档位不同（5 档 / 4 档 / 3 档都出现过）
     *   2. 渠道默认档位
     *   3. 内置预设的 effortValues
     */
    private fun rebuildEffort() {
        effortHost.removeAllViews()

        // 顶部分隔线：把它从「列表的一部分」明确切成「面板底栏」
        effortHost.addView(View(context).apply {
            setBackgroundColor(colors.outlineVariant.alpha(0.6f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1
            ).apply { bottomMargin = context.dp(10) }
        })

        val preset = Presets.byId(currentPresetId)

        // 渠道模型用该模型自己的档位列表，而不是渠道默认的
        val spec = chat.api.manyi.com.core.auth.ChannelPresets.specOf(currentPresetId)
        val values: List<String> = if (spec != null) spec.effortsOf(currentModel)
        else resolveEffortValues(preset)

        // 该模型不支持思考：如实说明。
        // 不给灰滑块 —— 灰滑块会让人以为是渲染坏了，而不是「这模型就不支持」。
        if (values.isEmpty() || preset.thinkingStyle == ThinkingStyle.NONE) {
            effortHost.addView(TextView(context).apply {
                text = "当前模型不支持思考强度设置"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant.alpha(0.8f))
                setPadding(0, context.dp(6), 0, context.dp(6))
            })
            return
        }

        effortValues = values
        val cur = settings.thinkingEffort
        effortIndex = values.indexOf(cur).let {
            // 没设置过、或换了渠道导致当前值不在新档位里 → 落到**最高档**。
            // 模型默认就该好好思考，而不是悄悄退化成最省的那一档。
            if (it < 0) (values.size - 1).coerceAtLeast(0) else it
        }
        // 【11.0 修复】把校正后的档位写回设置。
        //
        // 原来只改了局部变量 effortIndex，滑块显示「极高」，
        // 但 settings.thinkingEffort 还是上一个模型留下的旧值
        // （比如从 DeepSeek 切到 MiniMax，设置里仍写着 "high"）。
        // 发送时读到的是设置里那个值 —— 于是「滑块明明拉到最高，
        // 实际却没按最高档思考」，MiniMax 更因为解析不出数字而完全不思考。
        val corrected = values.getOrElse(effortIndex) { "" }
        if (corrected != cur) settings.thinkingEffort = corrected

        // ---- 标题行：推理等级 + 当前档位名 ----
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, context.dp(6))
        }
        headerRow.addView(TextView(context).apply {
            text = "推理等级"
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val valueLabel = TextView(context).apply {
            text = effortLabel(values.getOrElse(effortIndex) { "" })
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.primary)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        headerRow.addView(valueLabel)
        // 小箭头暗示「这里可调」
        headerRow.addView(TextView(context).apply {
            text = " ⌄"
            textSize = WeilianTokens.Type.CAPTION
            setTextColor(colors.onSurfaceVariant)
        })
        effortHost.addView(headerRow)

        // ---- 滑条（复刻 DSH 的 Codex 风格：渐变轨道 + 白色旋钮 + 高能态星尘）----
        val slider = ReasoningSliderView(context).apply {
            levels = values
            index = effortIndex
            onLevelChange = { idx ->
                effortIndex = idx
                valueLabel.text = effortLabel(values.getOrElse(idx) { "" })
                settings.thinkingEffort = values.getOrElse(idx) { "" }
                // 【14.7】只有最左档本身是「关」语义（none/off/…）时才把开关关掉；
                // 像 TRAE 的 light、MiniMax 的 low 这种第一档是真实档位，不能当关闭。
                val first = values.firstOrNull() ?: ""
                val firstIsOff = first in setOf("none", "off", "false", "disabled", "关闭")
                settings.thinkingEnabled = if (firstIsOff) idx > 0 else true
                onEffortChanged?.invoke()
            }
            // 高度必须显式给：WRAP_CONTENT 在 LinearLayout 里可能被压到
            // 比旋钮还矮（实测被压成 24px），那样轨道会画不出来。
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                context.dp(40)
            )
        }
        effortHost.addView(slider)

        // ---- 两端标注 ----
        val ends = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, context.dp(2), 0, 0)
        }
        ends.addView(TextView(context).apply {
            text = effortLabel(values.firstOrNull() ?: "")
            textSize = WeilianTokens.Type.CAPTION - 1
            setTextColor(colors.onSurfaceVariant.alpha(0.7f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        ends.addView(TextView(context).apply {
            text = effortLabel(values.lastOrNull() ?: "")
            textSize = WeilianTokens.Type.CAPTION - 1
            setTextColor(colors.onSurfaceVariant.alpha(0.7f))
            gravity = Gravity.END
        })
        effortHost.addView(ends)
    }

    /** 强度变化回调，供外部刷新工具行 */
    var onEffortChanged: (() -> Unit)? = null

    /**
     * 解析该供应商可用的档位。
     *
     * 预设里给了 effortValues 就用它；
     * 否则按 thinkingStyle 给一组语义化档位。
     */
    private fun resolveEffortValues(preset: ProviderPreset): List<String> {
        if (preset.effortValues.isNotEmpty()) return preset.effortValues
        return when (preset.thinkingStyle) {
            // DeepSeek：低 / 中 / 高
            //
            // 官方 `reasoning_effort` 只接受 low / medium / high。
            // 以前这里写的是 low / high / max，「max」是非法值，
            // 一发就 422 —— 所以去掉非法档，换成合法的三档。
            ThinkingStyle.DEEPSEEK -> listOf("low", "medium", "high")
            // 布尔开关型：只有 关 / 开
            ThinkingStyle.BOOLEAN, ThinkingStyle.TYPE_ONLY, ThinkingStyle.CLAUDE ->
                listOf("off", "on")
            // effort 型：低 / 中 / 高
            ThinkingStyle.EFFORT -> listOf("low", "medium", "high")
            ThinkingStyle.NONE -> emptyList()
        }
    }

    /**
     * 档位值的展示名。
     *
     * 各家的 wire 值不统一（`light` / `extra_high` / `Minimal` / `1024`…），
     * 这里统一折算成人话。未登记的取值原样显示 —— 上游新增档位时
     * 至少不会空白，也不会猜错含义。
     */
    private fun effortLabel(v: String): String = when (v) {
        "off" -> "关"
        "on", "" -> "开"
        "none" -> "关闭"
        // 通用三档
        "low", "1024" -> "低"
        "medium", "4096" -> "中"
        "high", "8192", "16384" -> "高"
        "max", "32768" -> "极高"
        "xhigh" -> "很高"
        "default" -> "默认"
        // TRAE 的取值体系
        "light" -> "轻"
        "extra_high" -> "极高"
        // Raccoon 的取值体系（首字母大写的 label）
        "Minimal" -> "最小"
        "Low" -> "低"
        "Medium" -> "中"
        "High" -> "高"
        "Max" -> "最大"
        else -> v
    }

    // ================= 模型列表 =================

    private fun rebuildList() {
        listHost.removeAllViews()
        var shown = 0
        val searching = query.isNotBlank()

        // 自定义配置优先
        val profiles = settings.loadProfiles()
        if (profiles.isNotEmpty()) {
            val visible = profiles.filter { p ->
                isConfigured(p.id) && matchesProfile(p)
            }
            visible.forEach { p ->
                val models = p.models.filter { matchesModel(it, p.id, p.displayName) }
                if (models.isEmpty()) return@forEach
                val isCurrent = p.id == currentPresetId
                val curName = models.firstOrNull { it.id == currentModel }?.let { aliasOf(it, p.id) }
                listHost.addView(group.build(
                    title = p.displayName,
                    subtitle = if (isCurrent && curName != null) curName else "${models.size} 个模型",
                    highlight = isCurrent,
                    initiallyOpen = isOpen(p.id),
                    forceOpen = searching,
                    onToggle = { expanded[p.id] = it },
                ) {
                    models.map { m -> item(p.id, m) }
                })
                shown += models.size
            }
        }

        // 内置预设（仅已配置）
        var hidden = 0
        Presets.ALL.forEach { preset ->
            val configured = isConfigured(preset.id) || preset.id == currentPresetId
            if (!configured) { hidden++; return@forEach }
            val models = visibleModels(preset)
            if (models.isEmpty()) return@forEach

            val (chatModels, otherModels) = models.partition { m ->
                val c = m.effectiveCaps
                ModelCap.TTS !in c && ModelCap.ASR !in c &&
                        ModelCap.IMAGE_GEN !in c && ModelCap.EMBEDDING !in c
            }
            addGroup(preset.id, preset.name, chatModels, otherModels, searching)
            shown += models.size
        }

        // ---- 第三方渠道 ----
        //
        // 渠道模型不走 isConfigured（那是查 API Key 的）。判据是
        // 「总开关打开 + 该渠道至少有一个账号」。
        //
        // ⚠️ 这一段必须和 ModelPickerSheet 里的同段一起维护：
        //    聊天页底部 chip 用的是本文件（ModelSheet），
        //    设置页「选择模型」用的是 ModelPickerSheet。
        //    之前只加在后者，导致接入了账号却在聊天页看不到渠道模型。
        val channelPresets = runCatching {
            val mgr = chat.api.manyi.com.core.auth.ChannelManager(context)
            if (!mgr.isActive) emptyList() else {
                chat.api.manyi.com.core.auth.ChannelPresets.available(
                    isActive = true,
                    connected = mgr.store.connectedChannelIds(),
                )
            }
        }.getOrDefault(emptyList())

        channelPresets.forEach { preset ->
            val models = visibleModels(preset)
            if (models.isEmpty()) return@forEach
            val (chatModels, otherModels) = models.partition { m ->
                val c = m.effectiveCaps
                ModelCap.TTS !in c && ModelCap.ASR !in c &&
                        ModelCap.IMAGE_GEN !in c && ModelCap.EMBEDDING !in c
            }
            addGroup(preset.id, preset.name, chatModels, otherModels, searching)
            shown += models.size
        }

        if (hidden > 0) {
            listHost.addView(TextView(context).apply {
                text = "另有 $hidden 家服务商未配置 API Key\n去「设置 → API 与模型」填入后即可显示"
                textSize = WeilianTokens.Type.CAPTION
                setTextColor(colors.onSurfaceVariant.alpha(0.7f))
                gravity = Gravity.CENTER
                setPadding(0, context.dp(14), 0, context.dp(8))
            })
        }

        if (shown == 0) {
            listHost.addView(weilianEmpty(
                context, colors, "○", "没有匹配的模型", "换个关键词试试"
            ))
        }
    }

    /**
     * 加一个服务商分组（对话 / 语音生成分两段）。
     *
     * 右侧摘要显示「当前模型名」或「N 个模型」，让收起状态也能一眼看出
     * 这个服务商里选的是什么 —— 否则折叠之后就只剩一个名字，信息全丢了。
     */
    private fun addGroup(
        presetId: String,
        presetName: String,
        chatModels: List<ModelOption>,
        otherModels: List<ModelOption>,
        searching: Boolean,
    ) {
        val isCurrent = presetId == currentPresetId
        val all = chatModels + otherModels
        val curName = all.firstOrNull { it.id == currentModel }?.let { aliasOf(it, presetId) }
        val summary = if (isCurrent && curName != null) curName else "${all.size} 个模型"

        if (chatModels.isNotEmpty()) {
            listHost.addView(group.build(
                title = presetName,
                subtitle = summary,
                highlight = isCurrent,
                initiallyOpen = isOpen(presetId),
                forceOpen = searching,
                onToggle = { expanded[presetId] = it },
            ) {
                chatModels.map { m -> item(presetId, m) }
            })
        }
        if (otherModels.isNotEmpty()) {
            val otherTitle = if (chatModels.isEmpty()) presetName
            else "$presetName · 语音与生成"
            val key = if (chatModels.isEmpty()) presetId else "$presetId#other"
            listHost.addView(group.build(
                title = otherTitle,
                subtitle = "${otherModels.size} 个",
                highlight = isCurrent,
                initiallyOpen = isOpen(key),
                forceOpen = searching,
                onToggle = { expanded[key] = it },
            ) {
                otherModels.map { m -> item(presetId, m) }
            })
        }
    }

    private fun matchesProfile(p: ApiProfile): Boolean =
        query.isBlank() || p.displayName.contains(query, true) ||
                p.models.any { it.id.contains(query, true) }

    private fun matchesModel(m: ModelOption, presetId: String, presetName: String): Boolean =
        query.isBlank() || m.id.contains(query, true) ||
                aliasOf(m, presetId).contains(query, true) ||
                presetName.contains(query, true)

    /**
     * 可见模型。
     *
     * 清单第 29 项：被用户隐藏的内置模型不再出现在这里；
     * 自定义模型里同名补回的也一并过滤，避免隐藏失效。
     */
    private fun visibleModels(preset: ProviderPreset): List<ModelOption> {
        val merged = LinkedHashMap<String, ModelOption>()
        preset.models.forEach { merged[it.id] = it }
        settings.loadCustomModels(preset.id).forEach { merged[it.id] = it }
        return merged.values.filter {
            !Presets.isModelHidden(preset.id, it.id) && matchesModel(it, preset.id, preset.name)
        }
    }

    /**
     * 该显示的名字。
     *
     * 优先级：用户别名 → 渠道给的友好名 → 按规则美化。
     * 渠道模型（如 `sn-sensenova-6-8-flash`）会变成
     * `SenseNova-6.8-Flash`，内置预设基本保持原样。
     */
    private fun aliasOf(model: ModelOption, presetId: String): String =
        chat.api.manyi.com.core.auth.ModelNaming.resolve(
            modelId = model.id,
            presetId = presetId,
            alias = settings.loadAliases()[model.id].orEmpty(),
        )

    private fun groupHeader(text: String): View = TextView(context).apply {
        this.text = text
        textSize = WeilianTokens.Type.CAPTION
        setTextColor(colors.primary)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(context.dp(12), context.dp(12), context.dp(12), context.dp(6))
    }

    private fun item(presetId: String, model: ModelOption): View {
        val selected = presetId == currentPresetId && model.id == currentModel
        // 用 ModelNaming 统一解析：渠道 id 如 sn-sensenova-6-8-flash
        // 直接摆出来既难读也难记
        val display = aliasOf(model, presetId)

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(12), context.dp(11), context.dp(12), context.dp(11))
            background = if (selected) {
                weilianBg(colors.primaryContainer, context.dp(12).toFloat())
            } else {
                rippleBg(context, weilianBg(0, context.dp(12).toFloat()), colors.ripple)
            }
            setOnClickListener {
                onPick(presetId, model.id)
                settings.activePresetId = presetId
                dialog.dismiss()
            }
        }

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

        val sub = buildString {
            if (display != model.id) append(model.id)
            // 能力改用徽章展示，副标题只留上下文窗口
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

        // 能力徽章（自动推断，自定义模型同样生效）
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
