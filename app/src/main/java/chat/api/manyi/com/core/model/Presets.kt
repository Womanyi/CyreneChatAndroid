package chat.api.manyi.com.core.model

/**
 * 内置服务商预设
 * 数据核对时间：2026-11-27（基于各厂商官方文档）
 */
object Presets {

    private fun m(
        id: String,
        note: String,
        ctx: Int = 128_000,
        vision: Boolean = false,
        kind: ModelKind = ModelKind.CHAT,
    ) = ModelOption(id, note, ctx, vision, kind)

    /** 语音合成模型的简写 */
    private fun tts(id: String, note: String) =
        ModelOption(id, note, 8_192, false, ModelKind.TTS)

    /** 语音识别模型的简写 */
    private fun asr(id: String, note: String) =
        ModelOption(id, note, 8_192, false, ModelKind.ASR)

    /**
     * 内置预设的原始定义。
     * 私有：对外请用 [ALL]（已过滤用户隐藏项）或 [rawAll]（完整列表）。
     */
    private val DEFS: List<ProviderPreset> = listOf(

        // ============ 1. DeepSeek 深度求索 ============
        ProviderPreset(
            id = "deepseek",
            name = "DeepSeek 深度求索",
            baseUrl = "https://api.deepseek.com",
            models = listOf(
                // 【14.6 对齐官方文档 2026-12-19】在役两个模型：
                //   deepseek-flash   = DeepSeek-V4.1-Flash-1214，1M 上下文 / 384K 输出 / 支持图片 / 思考默认开
                //   deepseek-v4-pro  = DeepSeek-V4-Pro-0813，1M 上下文 / 384K 输出 / 纯文本推理
                m("deepseek-flash", "V4.1 Flash 1214 · 1M · 支持图片", 1_048_576, true),
                m("deepseek-v4-pro", "V4 Pro 0813 · 1M · 纯文本推理", 1_048_576),
                // 旧模型名别名（官方仍接受，请求由 Flash 承接；deepseek-chat 非思考 / deepseek-reasoner 思考）
                m("deepseek-chat", "旧别名 → Flash · 非思考", 1_048_576, true),
                m("deepseek-reasoner", "旧别名 → Flash · 思考", 1_048_576, true),
                m("deepseek-v4-flash", "旧别名 → Flash", 1_048_576, true),
                m("deepseek-v4-flash-vision-exp", "旧别名 → Flash · 视觉", 1_048_576, true),
                // DeepSeek 语音合成（POST /v1/tools/tts），供「API 组合 → 语音」选择
                tts("deepseek-tts", "语音合成 · 海星 stella / 暗潮 tide"),
            ),
            thinkingStyle = ThinkingStyle.DEEPSEEK,
            keyHint = "sk-...",
            docsUrl = "https://platform.deepseek.com/api_keys",
            note = "思考默认开启；强度可选 低 / 高（low/high，上游只认这两个档位，发 max 会 422）。图片理解仅 deepseek-flash 支持。",
            defaultModel = "deepseek-flash",
            webTool = true,
            // 【14.6】携带 tools（如联网搜索）时，历史 assistant 必须回传 reasoning_content，否则 400
            echoReasoning = true,
            // 【14.6.1 修复】上游 reasoning_effort 只认 low / high；
            // 之前列了 max，用户没选或选了其它模型遗留的档位时会回落到 max → 422，DeepSeek 整段不可用。
            // 只保留 low / high，任何非识别值都回落到高。
            effortValues = listOf("low", "high"),
        ),

        // ============ 1b. DeepSeek Anthropic 兼容 API（14.6） ============
        // 官方文档：base_url = https://api.deepseek.com/anthropic，POST /v1/messages
        // 鉴权 x-api-key 或 Authorization: Bearer；思考：thinking.type enabled/disabled + output_config.effort
        ProviderPreset(
            id = "deepseek_anthropic",
            name = "DeepSeek · Anthropic 协议",
            baseUrl = "https://api.deepseek.com/anthropic",
            models = listOf(
                m("deepseek-flash", "V4.1 Flash 1214 · 1M · 支持图片", 1_048_576, true),
                m("deepseek-v4-pro", "V4 Pro 0813 · 1M · 纯文本推理", 1_048_576),
            ),
            thinkingStyle = ThinkingStyle.NONE,
            keyHint = "sk-...",
            docsUrl = "https://api-docs.deepseek.com/zh-cn/guides/anthropic_api/",
            note = "DeepSeek 的 Anthropic Messages 兼容端点，供接入 Claude 生态的场景使用；普通对话优先选「DeepSeek 深度求索」。",
            defaultModel = "deepseek-flash",
        ),

        // ============ 2. 小米 MiMo ============
        ProviderPreset(
            id = "mimo",
            name = "小米 MiMo",
            baseUrl = "https://api.xiaomimimo.com/v1",
            models = listOf(
                m("mimo-v2.6-pro", "V2.6 Pro · 1M · 多模态 · 输出 128K", 1_000_000, true),
                m("mimo-v2.6-flash", "V2.6 Flash · 更快 · 1M", 1_000_000, true),
                m("mimo-v2.6-pro-ultraspeed", "V2.6 极速 · 定制服务（需商务开通）", 1_000_000, true),
                asr("mimo-v2.5-asr", "语音识别 · 8K"),
                tts("mimo-v2.5-tts", "语音合成 · 标准音色"),
                tts("mimo-v2.5-tts-voiceclone", "语音合成 · 音色克隆"),
                tts("mimo-v2.5-tts-voicedesign", "语音合成 · 音色设计"),
            ),
            thinkingStyle = ThinkingStyle.BOOLEAN,
            keyHint = "sk-...",
            docsUrl = "https://mimo.xiaomi.com",
            note = "小米直供。思考开关用 enable_thinking；思考模式下多轮必须回传 reasoning_content，否则 400。",
            echoReasoning = true,
            defaultModel = "mimo-v2.6-flash",
            effortField = "thinking_budget",
            effortValues = listOf("1024", "8192", "32768"),
            webTool = true,
        ),

        // ============ 3. OpenAI ============
        ProviderPreset(
            id = "openai",
            name = "OpenAI",
            baseUrl = "https://api.openai.com/v1",
            models = listOf(
                m("gpt-5.1", "旗舰 · 272K 上下文", 272_000, true),
                m("gpt-5.1-mini", "轻量 · 更快", 272_000, true),
                m("gpt-5.1-codex", "代码专用", 400_000),
                m("gpt-5.1-codex-max", "代码 · 最强", 400_000),
                m("gpt-5.1-codex-mini", "代码 · 轻量", 400_000),
                m("gpt-4.1", "上一代旗舰", 1_000_000, true),
                m("o4-mini", "推理模型 · 轻量", 200_000),
                m("o4-mini-deep-research", "深度研究", 200_000),
            ),
            thinkingStyle = ThinkingStyle.EFFORT,
            keyHint = "sk-proj-...",
            docsUrl = "https://platform.openai.com/api-keys",
            note = "模型名会随官方更新变化，可点「获取模型列表」拉取账号可用模型。",
            defaultModel = "gpt-5.1",
            webTool = true,
        ),

        // ============ 4. Kimi 月之暗面 ============
        ProviderPreset(
            id = "kimi",
            name = "Kimi 月之暗面",
            baseUrl = "https://api.moonshot.cn/v1",
            models = listOf(
                m("kimi-k3.1-pro", "K3.1 Pro · 旗舰 · 3T级 · 1M · 原生视觉", 1_000_000, true),
                m("kimi-k3.1-pro-highspeed", "K3.1 Pro 高速版 · 2~3 倍速", 1_000_000, true),
                m("kimi-k3", "K3 · 上一代旗舰 · 2.8T · 1M", 1_000_000, true),
                m("kimi-k2.7-code", "K2.7 代码专用", 256_000),
                m("kimi-k2.7-code-highspeed", "K2.7 代码 · 高速", 256_000),
                m("kimi-k2.6", "K2.6", 256_000),
                m("kimi-k2.5", "K2.5", 256_000),
                m("kimi-latest", "自动指向最新版", 256_000, true),
                m("moonshot-v1-128k", "旧代长文本 128K", 128_000),
            ),
            thinkingStyle = ThinkingStyle.EFFORT,
            keyHint = "sk-...",
            docsUrl = "https://platform.moonshot.cn/console/api-keys",
            note = "长文本见长；视觉模型可在模型列表里按需选择。",
            defaultModel = "kimi-k3.1-pro",
            webTool = true,
        ),

        // ============ 5. 智谱 GLM ============
        ProviderPreset(
            id = "zhipu",
            name = "智谱 GLM",
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
            models = listOf(
                m("glm-5.3", "最新旗舰 · 1M · 编程与 Agent", 1_000_000, true),
                m("glm-5.3-flash", "原生多模态 · 图像/视频 · 1M", 1_000_000, true),
                m("glm-5.3-flashx", "FlashX · 独立档位", 1_000_000, true),
                m("glm-5.2", "上一代旗舰", 1_000_000, true),
                m("glm-4.7", "稳定版", 200_000, true),
                m("glm-ocr", "文档识别 · 32K · 纯 OCR", 32_768, true),
            ),
            thinkingStyle = ThinkingStyle.TYPE_ONLY,
            keyHint = "id.secret",
            docsUrl = "https://bigmodel.cn/usercenter/apikeys",
            note = "GLM-4.5 及以上支持 thinking 开关。GLM-5.3 上下文 1M。",
            defaultModel = "glm-5.3",
            webTool = true,
        ),

        // ============ 6. 通义千问 DashScope ============
        ProviderPreset(
            id = "qwen",
            name = "通义千问 DashScope",
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            models = listOf(
                m("qwen4-max", "最强推理 · 1M · 多模态", 1_000_000, true),
                m("qwen3.8-max", "旗舰 · 1M · 多模态", 1_000_000, true),
                m("qwen3.7-plus", "能力/成本均衡 · 1M", 1_000_000, true),
                m("qwen3.8-flash", "快速低成本 · 1M", 1_000_000, true),
                m("qwen3.8-omni-flash", "全模态 · 1M", 1_000_000, true),
                m("qwen3-235b-a22b", "开源旗舰", 128_000),
            ),
            thinkingStyle = ThinkingStyle.BOOLEAN,
            keyHint = "sk-...",
            docsUrl = "https://bailian.console.aliyun.com/?apiKey=1",
            note = "思考开关通过 enable_thinking 传递；强度用 thinking_budget。Plus/Max/Flash 已原生支持文本+图片+视频。",
            defaultModel = "qwen3.8-flash",
            effortField = "thinking_budget",
            effortValues = listOf("1024", "8192", "32768"),
            webTool = true,
        ),

        // ============ 7. 豆包 · 火山方舟 ============
        ProviderPreset(
            id = "doubao",
            name = "豆包 · 火山方舟",
            baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
            models = listOf(
                m("doubao-seed-2-0-lite-260428", "Seed 2.0 Lite · LTS · 全模态", 256_000, true),
                m("doubao-seed-2-0-mini-260428", "Seed 2.0 Mini · LTS · 低时延低成本", 128_000, true),
            ),
            thinkingStyle = ThinkingStyle.TYPE_ONLY,
            keyHint = "方舟 API Key",
            docsUrl = "https://console.volcengine.com/ark",
            note = "Seed 1.6 系列已于 2026-09-21 停服。方舟也可用推理接入点（ep-xxxx）作为模型名。",
            defaultModel = "doubao-seed-2-0-lite-260428",
            webTool = true,
        ),

        // ============ 8. 百度文心一言 ============
        ProviderPreset(
            id = "ernie",
            name = "百度文心一言",
            baseUrl = "https://qianfan.baidubce.com/v2",
            models = listOf(
                m("ernie-5.1", "最新旗舰 · 128K", 128_000, true),
                m("ernie-5.0", "旗舰 · 多模态", 128_000, true),
                m("ernie-5.0-thinking-latest", "深度思考", 128_000),
                m("ernie-x1.1", "推理专用 · 64K", 64_000),
            ),
            thinkingStyle = ThinkingStyle.NONE,
            keyHint = "bce-v3/ALTAK-...",
            docsUrl = "https://console.bce.baidu.com/iam/#/iam/apikey/list",
            note = "使用千帆 v2 的 OpenAI 兼容接口。",
            defaultModel = "ernie-5.1",
        ),

        // ============ 9. MiniMax ============
        ProviderPreset(
            id = "minimax",
            name = "MiniMax",
            baseUrl = "https://api.minimaxi.com/v1",
            models = listOf(
                m("MiniMax-M2.1", "旗舰 · 1M 上下文", 1_000_000),
                m("MiniMax-M2.1-lightning", "极速版 · 1M", 1_000_000),
                m("MiniMax-M1", "上一代推理模型 · 80K", 80_000),
                m("MiniMax-Text-01", "上一代 · 1M", 1_000_000),
            ),
            thinkingStyle = ThinkingStyle.NONE,
            keyHint = "JWT 或 API Key",
            docsUrl = "https://platform.minimaxi.com/user-center/basic-information/interface-key",
            note = "部分账号在 api.minimax.chat；若报域名错误请改 baseUrl。",
            defaultModel = "MiniMax-M2.1",
        ),

        // ============ 10. 硅基流动 SiliconFlow ============
        ProviderPreset(
            id = "siliconflow",
            name = "硅基流动 SiliconFlow",
            baseUrl = "https://api.siliconflow.cn/v1",
            models = listOf(
                m("deepseek-ai/DeepSeek-V3.2", "开源旗舰 · 最新", 128_000),
                m("deepseek-ai/DeepSeek-V3.1-Terminus", "稳定版", 128_000),
                m("deepseek-ai/DeepSeek-R1", "推理模型", 128_000),
                m("Qwen/Qwen3-235B-A22B", "Qwen3 大杯", 128_000),
                m("Qwen/Qwen3-VL-235B-A22B-Instruct", "Qwen3 视觉", 128_000, true),
            ),
            thinkingStyle = ThinkingStyle.NONE,
            keyHint = "sk-...",
            docsUrl = "https://cloud.siliconflow.cn/account/ak",
            note = "一个 Key 跑很多开源模型，模型名带斜杠。",
            defaultModel = "deepseek-ai/DeepSeek-V3.2",
            webTool = true,
        ),

        // ============ 11. OpenRouter 聚合 ============
        ProviderPreset(
            id = "openrouter",
            name = "OpenRouter（聚合）",
            baseUrl = "https://openrouter.ai/api/v1",
            models = listOf(
                m("openai/gpt-5.1", "OpenAI 旗舰", 272_000, true),
                m("anthropic/claude-sonnet-4.5", "Claude · 1M · $3/$15", 1_000_000, true),
                m("google/gemini-3-pro-preview", "Gemini · 1.05M", 1_048_576, true),
                m("deepseek/deepseek-chat-v3.1", "DeepSeek V3.1", 128_000),
                m("google/gemini-2.5-pro", "Gemini 上一代", 1_048_576, true),
            ),
            thinkingStyle = ThinkingStyle.EFFORT,
            keyHint = "sk-or-v1-...",
            docsUrl = "https://openrouter.ai/keys",
            note = "聚合多家模型，模型名形如 vendor/model。",
            defaultModel = "openai/gpt-5.1",
            webTool = true,
        ),

        // ============ 12. 腾讯混元 ============
        ProviderPreset(
            id = "tencent",
            name = "腾讯混元",
            baseUrl = "https://api.hunyuan.cloud.tencent.com/v1",
            models = listOf(
                m("hy3-preview", "Hy3 预览版 · 295B/21B MoE · 256K · 交错思考", 256_000, true),
            ),
            thinkingStyle = ThinkingStyle.NONE,
            keyHint = "API Key",
            docsUrl = "https://console.cloud.tencent.com/hunyuan/api-key",
            note = "旧版 hunyuan-t1 / hunyuan-turbos 已于 2026-06-26 停服；请改用 TokenHub。",
            defaultModel = "hy3-preview",
            webTool = true,
        ),

        // ============ 13. 阶跃星辰 StepFun ============
        ProviderPreset(
            id = "stepfun",
            name = "阶跃星辰 StepFun",
            baseUrl = "https://api.stepfun.com/v1",
            models = listOf(
                m("step-3.7-flash", "最新 · 多模态 · ¥1.35/¥8.1", 256_000, true),
                m("step-1o-turbo-vision", "视觉 · ¥2.5/¥8.0", 32_000, true),
                m("step-2x-large", "图像生成 · ¥0.1/张", 8_000),
            ),
            thinkingStyle = ThinkingStyle.NONE,
            keyHint = "API Key",
            docsUrl = "https://platform.stepfun.com/interface-key",
            note = "step-2-16k / step-1v-8k 已于 2026-07-08 下线。",
            defaultModel = "step-3.7-flash",
        ),

        // ============ 14. 百川智能 ============
        ProviderPreset(
            id = "baichuan",
            name = "百川智能",
            baseUrl = "https://api.baichuan-ai.com/v1",
            models = listOf(
                m("Baichuan4-Turbo", "旗舰升级版 · 高性价比", 32_000),
                m("Baichuan4-Air", "轻量高性价比", 32_000),
                m("Baichuan4", "上一代", 32_000),
            ),
            thinkingStyle = ThinkingStyle.NONE,
            keyHint = "sk-...",
            docsUrl = "https://platform.baichuan-ai.com/console/apikey",
            note = "",
            defaultModel = "Baichuan4-Turbo",
        ),

        // ============ 15. 讯飞星火 ============
        ProviderPreset(
            id = "spark",
            name = "讯飞星火",
            baseUrl = "https://spark-api-open.xf-yun.com/v1",
            models = listOf(
                m("4.0Ultra", "Spark Ultra · 最强", 32_000),
                m("generalv3.5", "Spark Max · 32K", 32_000),
            ),
            thinkingStyle = ThinkingStyle.NONE,
            keyHint = "APIPassword",
            docsUrl = "https://console.xfyun.cn/services/bmx1",
            note = "模型名就是 4.0Ultra / generalv3.5 这类控制台取值。注意：仅 4.0Ultra 与 Max 系列接受 system message。",
            defaultModel = "4.0Ultra",
        ),

        // ============ 16. Ollama 本地 ============
        ProviderPreset(
            id = "ollama",
            name = "Ollama 本地",
            baseUrl = "http://192.168.1.2:11434/v1",
            models = listOf(
                m("qwen3:8b", "通用 · 8B", 32_768),
                m("deepseek-r1:8b", "推理 · 8B", 32_768),
                m("llama3.2-vision:11b", "视觉 · 11B（必须带 tag）", 128_000, true),
                m("gemma3:4b", "轻量 · 4B", 128_000, true),
                m("qwen3-vl:32b", "视觉加强 · 32B", 128_000, true),
                m("qwen2.5-coder:7b", "代码 · 7B", 32_768),
            ),
            thinkingStyle = ThinkingStyle.NONE,
            keyHint = "可留空",
            docsUrl = "https://ollama.com",
            note = "把 192.168.1.2 换成跑 Ollama 的电脑 IP；手机与电脑需在同一局域网。",
            defaultModel = "qwen3:8b",
        ),

        // ============ 17. 自定义 ============
        ProviderPreset(
            id = "custom",
            name = "自定义（OpenAI 兼容）",
            baseUrl = "https://your-endpoint/v1",
            models = listOf(m("your-model", "自定义模型名", 128_000)),
            thinkingStyle = ThinkingStyle.DEEPSEEK,
            keyHint = "填入你的 Key",
            docsUrl = "",
            note = "任何兼容 /chat/completions 的服务都能接。思考参数按 DeepSeek 格式发送，服务端不支持时会忽略。",
            defaultModel = "your-model",
        ),
    )

    private val byIdRaw = DEFS.associateBy { it.id }

    /**
     * 取供应商（不过滤隐藏项，但已经套用用户的参数覆盖）。
     *
     * 为什么不在这里过滤：byId 的调用方常用于「当前正在用的那个模型」，
     * 如果刚被隐藏的模型在这里消失，聊天页就会失去上下文窗口等信息。
     */
    fun byId(id: String): ProviderPreset {
        ensureSnapshot()
        snapshot.byId[id]?.let { return it }

        // 【渠道回落】`channel_xxx` 这类 id 不在内置表里，
        // 但它此刻可能正被某个会话使用（用户接入渠道后切过去，
        // 再退出重进）。此时不能直接回落到第一个内置预设 ——
        // 那会让上下文窗口、计费口径全部错位。
        //
        // 这里现场把渠道映射成预设返回。远端模型目录属网络请求，
        // 不能在这条高频路径上做，所以用渠道自带的兜底模型表。
        chat.api.manyi.com.core.auth.ChannelPresets.specOf(id)?.let { spec ->
            return chat.api.manyi.com.core.auth.ChannelPresets.toPreset(spec)
        }

        return DEFS.first()
    }

    /** 全部内置预设的原始列表（不过滤隐藏、不套参数覆盖），设置页恢复默认时用 */
    fun rawAll(): List<ProviderPreset> = DEFS

    /**
     * 某个模型的上下文窗口大小（token）。
     *
     * 【12.3 第 6 项修正】以前只查内置预设的 `models`，
     * **完全不认识第三方渠道** —— 拿渠道模型（MiniMax / TRAE / Qoder…）去查，
     * 永远返回 0，于是上下文预算只能用兜底值。
     * 表现出来就是「明明模型支持 200K，界面却按 32K 算，动不动就提示快满了」。
     *
     * 现在两条路都查：先查内置预设，查不到再查渠道规格里的 modelContexts。
     */
    fun contextWindowOf(presetId: String, modelId: String): Int {
        // ① 内置预设
        byId(presetId).models.firstOrNull { it.id == modelId }?.contextWindow
            ?.takeIf { it > 0 }
            ?.let { return it }

        // ② 渠道规格
        val channel = runCatching {
            chat.api.manyi.com.core.auth.ChannelPresets.specOf(presetId)
        }.getOrNull()
        if (channel != null) {
            // 精确匹配优先
            channel.modelContexts[modelId]?.takeIf { it > 0 }?.let { return it }
            // 再按前缀模糊匹配：渠道常带后缀（如 xxx__dev / xxx-max）
            channel.modelContexts.entries
                .firstOrNull { modelId.startsWith(it.key) && it.value > 0 }
                ?.let { return it.value }
            if (channel.defaultContext > 0) return channel.defaultContext
        }
        return 0
    }

    // ================= 用户覆盖层（清单第 29 项） =================
    //
    // 这里集中处理三件事，取值逻辑只写一处：
    //  1. hiddenPresets —— 内置供应商被「隐藏」，列表里不再出现
    //  2. hiddenModels  —— 内置模型被「隐藏」，模型选择器里不再出现
    //  3. params        —— 上下文窗口 / 是否支持视觉的用户改写
    //
    // 这样 ModelSheet、ModelPickerSheet、ApiSettingsActivity 只要是遍历
    // [ALL] 取模型，就自动拿到过滤 + 覆盖后的结果，不需要各自去判断。

    private val hiddenPresets = java.util.concurrent.CopyOnWriteArraySet<String>()
    private val hiddenModels = java.util.concurrent.CopyOnWriteArraySet<String>()
    private val paramOverrides = java.util.concurrent.ConcurrentHashMap<String, Pricing.ModelParams>()

    private fun key(presetId: String, modelId: String): String = "$presetId:$modelId"

    private class Snapshot(
        val visible: List<ProviderPreset>,
        val byId: Map<String, ProviderPreset>,
    )

    @Volatile
    private var snapshot: Snapshot = Snapshot(emptyList(), emptyMap())

    @Volatile
    private var snapshotReady = false

    /**
     * 装配用户覆盖。
     *
     * 由 SettingsStore 在初始化与每次保存后调用；内容没变时直接返回，避免频繁重建。
     */
    @Synchronized
    fun applyOverrides(
        hiddenPresetIds: Set<String>,
        hiddenModelKeys: Set<String>,
        params: Map<String, Pricing.ModelParams>,
    ) {
        val same = hiddenPresets == hiddenPresetIds &&
                hiddenModels == hiddenModelKeys &&
                paramOverrides == params &&
                snapshotReady
        if (same) return

        hiddenPresets.clear()
        hiddenPresets.addAll(hiddenPresetIds)
        hiddenModels.clear()
        hiddenModels.addAll(hiddenModelKeys)
        paramOverrides.clear()
        paramOverrides.putAll(params)
        rebuildSnapshot()
    }

    @Synchronized
    private fun ensureSnapshot() {
        if (!snapshotReady) rebuildSnapshot()
    }

    @Synchronized
    private fun rebuildSnapshot() {
        val overridden = DEFS.map { p ->
            p.copy(models = p.models.map { m ->
                val o = paramOverrides[key(p.id, m.id)] ?: return@map m
                m.copy(
                    contextWindow = o.contextWindow ?: m.contextWindow,
                    vision = o.vision ?: m.vision,
                )
            })
        }
        val by = overridden.associateBy { it.id }

        // 可见列表：去掉被隐藏的供应商，再摘掉被隐藏的模型
        val visible = overridden
            .filterNot { it.id in hiddenPresets }
            .map { p ->
                p.copy(models = p.models.filterNot { m -> key(p.id, m.id) in hiddenModels })
            }

        snapshot = Snapshot(visible, by)
        snapshotReady = true

        // 价格覆盖与模型参数同源，一并装进计价层
        Pricing.install(paramOverrides)
    }

    /** 是否被用户隐藏的供应商 */
    fun isPresetHidden(presetId: String): Boolean = presetId in hiddenPresets

    /** 是否被用户隐藏的模型 */
    fun isModelHidden(presetId: String, modelId: String): Boolean =
        key(presetId, modelId) in hiddenModels

    /** 该模型的用户参数覆盖，没有则 null */
    fun paramsOf(presetId: String, modelId: String): Pricing.ModelParams? =
        paramOverrides[key(presetId, modelId)]

    // ---------------- 对外列表 ----------------

    /**
     * 可见的内置预设（已过滤隐藏项、已套用参数覆盖）。
     *
     * 从常量改成了 getter：语义是「用户看得见的那些」。
     * 需要完整列表的地方（API 设置页的「已隐藏」区块）请用 [rawAll]。
     */
    val ALL: List<ProviderPreset>
        get() {
            ensureSnapshot()
            return snapshot.visible
        }

    /** 被隐藏的供应商（用于恢复默认） */
    fun hiddenPresetList(): List<ProviderPreset> = DEFS.filter { it.id in hiddenPresets }

    /** 某个供应商下被隐藏的模型（用于恢复默认） */
    fun hiddenModelList(presetId: String): List<ModelOption> {
        val p = byIdRaw[presetId] ?: return emptyList()
        return p.models.filter { key(presetId, it.id) in hiddenModels }
    }
}
