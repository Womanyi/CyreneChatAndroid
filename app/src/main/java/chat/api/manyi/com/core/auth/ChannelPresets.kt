package chat.api.manyi.com.core.auth

import chat.api.manyi.com.core.model.ModelKind
import chat.api.manyi.com.core.model.ModelOption
import chat.api.manyi.com.core.model.Presets
import chat.api.manyi.com.core.model.ProviderPreset
import chat.api.manyi.com.core.model.ThinkingStyle

/**
 * 渠道 → ProviderPreset 映射
 *
 * 这一步是整个设计的关键：**不另建一套模型体系**。
 *
 * 渠道接入后，把它映射成一个普通的 [ProviderPreset]，
 * 于是模型选择栏、自定义参数、别名、隐藏、跨厂商搜索、
 * 用量估算……全部自动复用，一行都不用改。
 *
 * ## 为什么用 `channel_` 前缀
 *
 * `ProviderConfig.presetId` 要在运行时区分「这是内置供应商还是渠道」。
 * 用前缀而不是维护一张映射表，好处是：
 *   · 序列化进会话记录后仍然可判（用户换了版本也读得回来）
 *   · 不需要额外查询，解析零成本
 *
 * 反向解析见 [Channels.channelIdOf]。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object ChannelPresets {

    /**
     * 把渠道转成 ProviderPreset。
     *
     * @param spec      渠道定义
     * @param baseUrl   实际端点（可能来自账号配置，为空则用渠道默认）
     * @param models    实际可用模型（远端目录优先，回落到兜底列表）
     */
    fun toPreset(
        spec: ChannelSpec,
        baseUrl: String = "",
        models: List<String> = emptyList(),
        /** 是否套用用户的模型参数覆盖与隐藏（设置页需要看全部时传 false） */
        applyOverrides: Boolean = true,
    ): ProviderPreset {
        val effectiveBase = baseUrl.ifBlank { spec.baseUrl }
        val presetId = Channels.presetIdOf(spec.id)

        var effectiveModels = (models.ifEmpty { spec.models })
            .distinct()
            .map { toModelOption(spec, it) }

        if (applyOverrides) {
            // 渠道模型与内置预设走**同一套**覆盖机制：
            // Presets.applyOverrides 只处理 Presets.DEFS（内置预设），
            // 渠道是运行时构造的，不会进去。所以在这里补上。
            //
            // 三件事各取所需，缺一不可：
            //   · 隐藏：从列表里摘掉（模型选择器不再出现）
            //   · 参数：上下文窗口 / 视觉能力按用户值覆盖
            //   · 显示名：由 setAlias 存、选择器读，这里不需处理
            effectiveModels = effectiveModels
                .filterNot { Presets.isModelHidden(presetId, it.id) }
                .map { m ->
                    val o = Presets.paramsOf(presetId, m.id) ?: return@map m
                    m.copy(
                        contextWindow = o.contextWindow ?: m.contextWindow,
                        vision = o.vision ?: m.vision,
                    )
                }
        }

        return ProviderPreset(
            id = presetId,
            name = spec.displayName,
            baseUrl = effectiveBase,
            models = effectiveModels,
            // 渠道的鉴权走 ChannelVault，不是用户填的 API Key，
            // 所以这里不给 keyHint，避免界面误显示「请填 Key」
            keyHint = "",
            docsUrl = spec.sourceUrl,
            note = spec.note,
            streamUsage = true,
            // 渠道侧的联网由各家自己决定，应用内不强行注入 tools
            webTool = false,
            echoReasoning = true,
            fileBlocks = false,
            defaultModel = effectiveModels.firstOrNull()?.id ?: "",
            // ---- 思考强度 ----
            //
            // 这里原来写死 `NONE`，导致**所有渠道模型的强度滑块全是灰的**，
            // 界面上只显示「当前模型不支持思考强度设置」——
            // 而实际上 Loomy 有 5 档、TRAE 有 2~3 档、Raccoon 有 3~5 档。
            //
            // 现在按渠道声明折算：
            //   · 有档位但不是 on/off 二态 → EFFORT（滑块可选具体档位）
            //   · 二态（如 on/off）        → BOOLEAN（开关）
            //   · 没声明                   → NONE（如实标不支持）
            thinkingStyle = when {
                spec.efforts.isEmpty() -> ThinkingStyle.NONE
                spec.efforts.size == 2 && spec.efforts.all { it in BINARY_EFFORTS } ->
                    ThinkingStyle.BOOLEAN
                else -> ThinkingStyle.EFFORT
            },
            // 字段名与取值都交给 ChannelClient 按 [ChannelSpec.effortWire] 决定，
            // 这里留空避免误导（渠道不发 body.reasoning_effort 的也有）。
            effortField = "",
            effortValues = spec.efforts,
        )
    }

    /** 二态档位的取值（命中则按开关处理，而不是滑条） */
    private val BINARY_EFFORTS = setOf("on", "off", "true", "false")

    /**
     * 单个模型 → ModelOption。
     *
     * 上下文窗口取渠道的**真实值**（[ChannelSpec.contextOf]）。
     *
     * 显示名、倍率、档位也一并带上 —— 这些原本只有 OFM 有，
     * 在这边的界面上完全不显示，导致用户分不清
     * `sn-sensenova-6-8-flash` 和 `sn-sensenova-6-8-flash-lite` 有什么区别，
     * 也不知道哪个是免费的。
     */
    private fun toModelOption(spec: ChannelSpec, modelId: String): ModelOption {
        // 视觉能力：上游明确声明过就照抄，没声明才回落关键词推断。
        // 以前一律靠 id 猜，TRAE 的 `glm-5.3-flash` 就被误判成纯文本。
        val vision = spec.visionOf(modelId)

        // 显示名：渠道显式给的优先，否则按规则美化
        val display = spec.nameOf(modelId).ifBlank {
            ModelNaming.pretty(modelId, spec.vendor)
        }

        return ModelOption(
            id = modelId,
            note = spec.displayName,
            contextWindow = spec.contextOf(modelId),
            vision = vision,
            kind = ModelKind.CHAT,
            displayName = display,
            priceFactor = spec.priceOf(modelId),
            effortCount = spec.effortOf(modelId),
        )
    }

    /**
     * 当前所有「可用」渠道的预设。
     *
     * 只返回总开关打开且已确认风险的渠道 —— 关闭状态下
     * 渠道模型不该出现在模型选择栏里。
     *
     * @param isActive 总开关是否打开
     * @param connected 已接入的渠道 id（有账号的）
     */
    fun available(
        isActive: Boolean,
        connected: Set<String>,
    ): List<ProviderPreset> {
        if (!isActive) return emptyList()
        return Channels.ALL
            .filter { it.id in connected }
            .map { toPreset(it) }
    }

    /**
     * 判断一个 presetId 是否属于渠道，是则返回渠道定义。
     */
    fun specOf(presetId: String): ChannelSpec? =
        Channels.channelIdOf(presetId)?.let { Channels.byId(it) }

    /** 是否是渠道预设 */
    fun isChannel(presetId: String): Boolean = Channels.channelIdOf(presetId) != null
}
