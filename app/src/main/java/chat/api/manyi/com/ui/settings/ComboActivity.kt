package chat.api.manyi.com.ui.settings

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import chat.api.manyi.com.R
import chat.api.manyi.com.core.model.ApiCombo
import chat.api.manyi.com.core.model.ModelCap
import chat.api.manyi.com.core.model.ModelCapability
import chat.api.manyi.com.core.model.ModelKind
import chat.api.manyi.com.core.model.Presets
import chat.api.manyi.com.core.model.ProviderPreset
import chat.api.manyi.com.core.security.ApiKeyVault
import chat.api.manyi.com.core.store.ComboStore
import chat.api.manyi.com.core.store.SettingsStore
import chat.api.manyi.com.ui.design.ScaledActivity
import chat.api.manyi.com.ui.design.WeilianMotion
import chat.api.manyi.com.ui.design.WeilianTheme
import chat.api.manyi.com.ui.design.WeilianTokens
import chat.api.manyi.com.ui.design.alpha
import chat.api.manyi.com.ui.design.applyEdgeToEdge
import chat.api.manyi.com.ui.design.component.*
import chat.api.manyi.com.ui.design.dp

/**
 * API 组合设置
 *
 * 把三个角色拆到不同供应商：
 *   对话 / 联网搜索 / 语音合成
 *
 * 搜索与 TTS 留空表示沿用对话供应商或系统 TTS。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class ComboActivity : ScaledActivity() {

    private lateinit var colors: WeilianTokens.Colors
    private lateinit var store: ComboStore
    private lateinit var settings: SettingsStore
    private lateinit var vault: ApiKeyVault
    private lateinit var combo: ApiCombo

    private lateinit var host: LinearLayout
    private lateinit var speedLabel: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        colors = WeilianTheme.colors(this)
        WeilianTheme.applyChrome(this)
        applyEdgeToEdge()

        store = ComboStore(this)
        settings = SettingsStore(this)
        vault = ApiKeyVault(this)
        combo = store.load()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }
        root.addView(weilianTopBar(this, colors, "API 组合", onBack = { finish() }))

        host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(28))
        }
        root.addView(ScrollView(this).apply { addView(host) }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        setContentView(root)
        render()
    }

    private fun render() {
        host.removeAllViews()

        // ---- 说明 ----
        host.addView(TextView(this).apply {
            text = "把不同角色交给不同服务商。搜索与语音留空时，" +
                    "分别沿用对话供应商的搜索能力和系统语音。"
            textSize = 12.5f
            setTextColor(colors.onSurfaceVariant)
            setLineSpacing(0f, 1.5f)
            setPadding(dp(4), dp(6), dp(4), dp(12))
        })

        // ---- 对话 ----
        host.addView(section("对话模型"))
        host.addView(card {
            it.addView(roleRow(
                title = "对话",
                value = describeChat(),
                hint = "用于生成回答的主体模型",
            ) { pickChat() })
            it.addView(TextView(this).apply {
                text = "只影响之后新建的对话；已有对话保留它自己的模型，" +
                        "可在聊天页底部的模型胶囊里单独切换。"
                textSize = 10.5f
                setTextColor(colors.onSurfaceVariant.alpha(0.65f))
                setLineSpacing(0f, 1.4f)
                setPadding(dp(16), dp(2), dp(16), dp(10))
            })
        })

        // ---- 联网搜索 ----
        host.addView(section("联网搜索"))
        host.addView(card {
            it.addView(roleRow(
                title = "搜索",
                value = describeSearch(),
                hint = "留空则用对话供应商自己的搜索",
            ) { pickSearch() })
            if (combo.hasSearchOverride) {
                it.addView(clearRow("清除搜索组合") {
                    combo = combo.copy(searchPresetId = "", searchModel = "")
                    save()
                })
            }
        })

        // ---- 语音合成 ----
        host.addView(section("语音合成"))
        host.addView(card {
            it.addView(roleRow(
                title = "语音合成",
                value = describeTts(),
                hint = "留空则用系统 TTS",
            ) { pickTts() })
            if (combo.hasTtsOverride) {
                // 音色
                it.addView(roleRow(
                    title = "音色",
                    value = combo.ttsVoice.ifBlank { "默认" },
                    hint = "各厂商音色名不同，可留空",
                ) { editVoice() })

                // 语速
                it.addView(speedRow())

                it.addView(clearRow("清除语音组合") {
                    combo = combo.copy(ttsPresetId = "", ttsModel = "", ttsVoice = "")
                    save()
                })
            }

            // 试听键：配置完总得能立刻听一句，否则只能退回聊天页试探。
            //
            // 两条路径都会测：配了 API 合成就用它，失败自动回落系统 TTS，
            // 任一环节的失败原因都会原样报出来 —— 不做静默。
            it.addView(weilianButton(this, colors, "试听一下", primary = false).apply {
                setOnClickListener { testSpeak() }
            })
        })

        // ---- 重置 ----
        host.addView(weilianButton(this, colors, "全部恢复默认", primary = false).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
            ).apply { topMargin = dp(16) }
            setTextColor(colors.error)
            setOnClickListener { v ->
                WeilianMotion.pressBounce(v)
                confirmReset()
            }
        })
    }

    // ---------------- 状态描述 ----------------

    private fun describeChat(): String {
        if (combo.chatPresetId.isBlank()) {
            val p = Presets.byId(settings.activePresetId)
            return "${p.name}（跟随设置）"
        }
        val p = Presets.byId(combo.chatPresetId)
        val m = combo.chatModel.ifBlank { p.defaultModelId }
        return "${p.name} · $m"
    }

    private fun describeSearch(): String {
        if (!combo.hasSearchOverride) return "未配置（用对话供应商）"
        val p = Presets.byId(combo.searchPresetId)
        if (!p.webTool) return "${p.name}（该厂商无搜索工具）"
        val m = combo.searchModel.ifBlank { p.defaultModelId }
        return "${p.name} · $m"
    }

    private fun describeTts(): String {
        if (!combo.hasTtsOverride) return "未配置（用系统 TTS）"
        val p = Presets.byId(combo.ttsPresetId)
        val m = combo.ttsModel.ifBlank { "默认模型" }
        return "${p.name} · $m"
    }

    // ---------------- 选择器 ----------------

    private fun pickChat() {
        val candidates = Presets.ALL.filter { isConfigured(it.id) }
        if (candidates.isEmpty()) { toast("请先配置至少一家 API Key"); return }

        val names = ArrayList<String>()
        names.add("跟随设置（当前：${Presets.byId(settings.activePresetId).name}）")
        candidates.forEach { names.add(it.name) }

        WeilianSheetDialog.showSheet(
            this,
            title = "对话供应商",
            items = names.mapIndexed { which, name ->
                WeilianSheetDialog.Item(title = name) {
                    if (which == 0) {
                        combo = combo.copy(chatPresetId = "", chatModel = "")
                        save()
                    } else {
                        pickModel(candidates[which - 1], ModelKind.CHAT) { pid, mid ->
                            combo = combo.copy(chatPresetId = pid, chatModel = mid)
                            save()
                        }
                    }
                }
            },
        )
    }

    private fun pickSearch() {
        // 只有带搜索工具的厂商才有意义
        val candidates = Presets.ALL.filter { isConfigured(it.id) && it.webTool }
        if (candidates.isEmpty()) { toast("没有已配置且支持搜索的服务商"); return }

        val names = ArrayList<String>()
        candidates.forEach { names.add(it.name) }

        WeilianSheetDialog.showSheet(
            this,
            title = "搜索供应商",
            items = names.mapIndexed { which, name ->
                WeilianSheetDialog.Item(title = name) {
                    val p = candidates[which]
                    pickModel(p, ModelKind.CHAT) { pid, mid ->
                        combo = combo.copy(searchPresetId = pid, searchModel = mid)
                        save()
                    }
                }
            },
        )
    }

    private fun pickTts() {
        val candidates = Presets.ALL.filter { isConfigured(it.id) }
        if (candidates.isEmpty()) { toast("请先配置至少一家 API Key"); return }
        val names = ArrayList<String>()
        candidates.forEach { names.add(it.name) }

        WeilianSheetDialog.showSheet(
            this,
            title = "语音合成供应商",
            items = names.mapIndexed { which, name ->
                WeilianSheetDialog.Item(title = name) {
                    val p = candidates[which]
                    // 优先让用户选 TTS 模型；没有标记的也允许选（有些厂商不标）
                    pickModel(p, ModelKind.TTS) { pid, mid ->
                        combo = combo.copy(ttsPresetId = pid, ttsModel = mid)
                        save()
                    }
                }
            },
        )
    }

    /**
     * 选模型。按 kind 过滤，但若过滤后为空则退回全部，避免没法选。
     *
     * 过滤依据是 effectiveCaps（自动推断），所以自定义模型只要 id 有
     * 辨识度（如 `xxx-tts`），也能被正确归到语音合成里。
     */
    private fun pickModel(
        preset: ProviderPreset,
        kind: ModelKind,
        onPick: (presetId: String, modelId: String) -> Unit,
    ) {
        val all = preset.models + settings.loadCustomModels(preset.id)
        val filtered = all.filter { m ->
            val c = m.effectiveCaps
            when (kind) {
                ModelKind.TTS -> ModelCap.TTS in c
                ModelKind.ASR -> ModelCap.ASR in c
                ModelKind.IMAGE_GEN -> ModelCap.IMAGE_GEN in c
                ModelKind.EMBEDDING -> ModelCap.EMBEDDING in c
                // 对话：排除语音/生图/向量
                else -> ModelCap.TTS !in c && ModelCap.ASR !in c &&
                        ModelCap.IMAGE_GEN !in c && ModelCap.EMBEDDING !in c
            }
        }
        val list = if (filtered.isEmpty()) all else filtered
        if (list.isEmpty()) { toast("该服务商没有可用模型"); return }

        val names = list.map { m ->
            val alias = settings.loadAliases()[m.id] ?: m.id
            val badge = ModelCapability.badges(m.effectiveCaps)
                .firstOrNull()?.badge
            val head = if (badge != null) "$alias · $badge" else alias
            if (m.note.isBlank()) head else "$head · ${m.note.take(20)}"
        }.toTypedArray()

        WeilianSheetDialog.showSheet(
            this,
            title = preset.name,
            items = names.mapIndexed { which, name ->
                WeilianSheetDialog.Item(title = name) {
                    onPick(preset.id, list[which].id)
                }
            },
        )
    }

    private fun editVoice() {
        val input = weilianEditText(this, colors, "音色名：alloy / female-1 / DeepSeek 的 stella、tide").apply {
            setText(combo.ttsVoice)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        WeilianSheetDialog.showDialog(
            this,
            title = "音色",
            message = "各厂商音色名不同。不确定就留空，用服务商的默认音色。\n\n" +
                "DeepSeek TTS：stella（海星，女声，默认）或 tide（暗潮，男声）。\n" +
                "MiMo：mimo_default 等；OpenAI 兼容：alloy、nova 等。",
            contentCustom = input,
            confirmText = "保存",
            cancelText = "取消",
        ) {
            combo = combo.copy(ttsVoice = input.text.toString().trim())
            save()
        }
    }

    private fun speedRow(): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(10))
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(TextView(this).apply {
            text = "语速"
            textSize = WeilianTokens.Type.LABEL
            setTextColor(colors.onSurfaceVariant)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        speedLabel = TextView(this).apply {
            text = "%.1fx".format(combo.ttsSpeed)
            textSize = 12f
            setTextColor(colors.primary)
        }
        head.addView(speedLabel)
        wrap.addView(head)

        wrap.addView(SeekBar(this).apply {
            max = 15   // 0.5 ~ 2.0，步进 0.1
            progress = ((combo.ttsSpeed - 0.5f) * 10).toInt().coerceIn(0, 15)
            setPadding(dp(2), dp(4), dp(2), 0)
            progressTintList = android.content.res.ColorStateList.valueOf(colors.primary)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val v = 0.5f + p / 10f
                    speedLabel.text = "%.1fx".format(v)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    val v = 0.5f + (sb?.progress ?: 10) / 10f
                    combo = combo.copy(ttsSpeed = v)
                    store.save(combo)
                }
            })
        })
        return wrap
    }

    // ---------------- 组件 ----------------

    private fun roleRow(
        title: String,
        value: String,
        hint: String,
        onClick: () -> Unit,
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = rippleBg(
                this@ComboActivity,
                weilianBg(0, dp(10).toFloat()),
                colors.ripple
            )
            setOnClickListener { onClick() }
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(this).apply {
            text = title
            textSize = WeilianTokens.Type.BODY
            setTextColor(colors.onSurface)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        })
        col.addView(TextView(this).apply {
            text = value
            textSize = 12.5f
            setTextColor(colors.primary)
            setPadding(0, dp(3), 0, 0)
        })
        col.addView(TextView(this).apply {
            text = hint
            textSize = 11f
            setTextColor(colors.onSurfaceVariant.alpha(0.7f))
            setPadding(0, dp(2), 0, 0)
        })
        row.addView(col)
        row.addView(TextView(this).apply {
            text = "›"
            textSize = 20f
            setTextColor(colors.onSurfaceVariant)
            setPadding(dp(8), 0, 0, 0)
        })
        return row
    }

    private fun clearRow(text: String, onClick: () -> Unit): View =
        TextView(this).apply {
            this.text = text
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTextColor(colors.error)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = rippleBg(
                this@ComboActivity,
                weilianBg(0, dp(10).toFloat()),
                colors.ripple
            )
            setOnClickListener { v ->
                WeilianMotion.pressBounce(v)
                onClick()
            }
        }

    private fun section(t: String): View = TextView(this).apply {
        text = t
        textSize = WeilianTokens.Type.CAPTION
        setTextColor(colors.primary)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(dp(6), dp(16), dp(6), dp(6))
    }

    private fun card(build: (LinearLayout) -> Unit): View {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = weilianBg(
                colors.surface, dp(16).toFloat(),
                dp(1).toFloat(), colors.outlineVariant
            )
            clipToOutline = true
        }
        build(c)
        return c
    }

    // ---------------- 数据 ----------------

    private fun save() {
        store.save(combo)
        render()
    }

    private fun confirmReset() {
        WeilianSheetDialog.showDialog(
            this,
            title = "恢复默认",
            message = "所有角色都跟随设置里的当前预设，搜索用对话供应商，语音用系统 TTS。",
            confirmText = "恢复",
            cancelText = "取消",
        ) {
            store.reset()
            combo = ApiCombo.EMPTY
            render()
            toast("已恢复默认")
        }
    }

    /**
     * 试听。
     *
     * 按用户当前配置选路径：
     *   ① 配了语音合成供应商 → 走 API 合成（音质好）
     *   ② 没配 / 没密钥 → 走系统 TTS
     *
     * 两条路都会把失败原因原样报出来。以前聊天页的朗读失败是静默的，
     * 用户根本分不清是「没配好」还是「系统缺引擎」—— 试听键就是
     * 把这个判断从聊天页挪到配置现场的地方。
     */
    private fun testSpeak() {
        val sample = "微涟已经就位，听得到我说话吗？"

        if (!combo.hasTtsOverride) {
            testSystemTts(sample)
            return
        }

        val preset = Presets.byId(combo.ttsPresetId)
        if (!isConfigured(preset.id)) {
            toast("「${preset.name}」还没有填密钥，先用系统语音试听")
            testSystemTts(sample)
            return
        }

        val profile = settings.loadProfiles().firstOrNull {
            it.presetId == combo.ttsPresetId || it.id == combo.ttsPresetId
        }
        val keyRef = profile?.apiKeyRef ?: "key_${combo.ttsPresetId}"
        val apiKey = vault.get(keyRef).ifBlank { vault.get("key_${combo.ttsPresetId}") }
        val cfg = chat.api.manyi.com.core.model.ProviderConfig(
            presetId = combo.ttsPresetId,
            baseUrl = profile?.baseUrl?.ifBlank { preset.baseUrl } ?: preset.baseUrl,
            apiKey = apiKey,
            model = combo.ttsModel.ifBlank { preset.defaultModelId },
        )

        val client = chat.api.manyi.com.core.api.ApiTtsClient()
        toast("正在合成…")
        client.speak(
            cfg = cfg,
            preset = preset,
            text = sample,
            voice = combo.ttsVoice,
            speed = combo.ttsSpeed,
            cacheDir = java.io.File(cacheDir, "tts"),
            onError = { reason ->
                runOnUiThread {
                    toast("合成失败：$reason，改用系统语音")
                    testSystemTts(sample)
                }
            },
        )
    }

    /** 系统 TTS 试听：失败原因会被逐条说清楚 */
    private fun testSystemTts(text: String) {
        val vo = chat.api.manyi.com.core.voice.VoiceOutput(this)
        vo.onError = { reason -> runOnUiThread { toast(reason) } }
        vo.init()
        // 初始化是异步的，给它一拍再把文本交出去；
        // 期间文本会排队，就绪后自动读，不需要重试逻辑。
        vo.speak(text)
    }

    /**
     * 某家供应商是否「可用」。
     *
     * 【12.3 第 7 项修正】以前只看 vault 里有没有 API Key，
     * 结果**第三方渠道全被滤掉** —— 渠道账号的凭据存在 ChannelVault 里，
     * 根本不经过这里。表现就是「想选 MiniMax / TRAE 当对话模型，列表里没有」。
     *
     * 现在两条路都认：
     *  · 官方 API：看 vault 里的 key
     *  · 渠道预设：看有没有已接入且启用的账号
     */
    private fun isConfigured(presetId: String): Boolean {
        if (presetId == "ollama") return true

        // 渠道：有启用中的账号就算已配置
        if (chat.api.manyi.com.core.auth.ChannelPresets.isChannel(presetId)) {
            val has = runCatching {
                chat.api.manyi.com.core.auth.ChannelStore(this)
                    .accountsOf(presetId)
                    .any { it.enabled }
            }.getOrDefault(false)
            if (has) return true
            // 渠道也可能没连上，但仍有本地密钥 —— 继续往下查
        }

        val profile = settings.loadProfiles().firstOrNull {
            it.presetId == presetId || it.id == presetId
        }
        val ref = profile?.apiKeyRef ?: "key_$presetId"
        return vault.get(ref).isNotBlank() || vault.get("key_$presetId").isNotBlank()
    }

    private fun toast(msg: String) {
        WeilianToast.show(this, msg)
    }
}
