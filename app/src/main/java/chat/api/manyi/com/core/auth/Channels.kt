package chat.api.manyi.com.core.auth

/**
 * 第三方模型账号渠道 · 渠道定义
 *
 * 十一个渠道的静态元数据（不联网、不持有凭据）。
 * 设计上刻意把所有「会随上游变化」的东西集中在这一个文件里：
 * 端点、登录方式、模型兜底列表、是否支持签到。
 *
 * ## 为什么要有这一层
 *
 * 这些渠道和「内置服务商」本质不同：
 *   · 内置预设 = 用户自己填 API Key，标准 OpenAI 协议；
 *   · 账号渠道 = 用户用**自己的商业账号**登录，靠账号额度调用，
 *     协议各不相同，且需要登录态续期、多账号轮换、签到领额度。
 *
 * 所以不能硬塞进 ProviderPreset，需要独立的数据层。
 * 但最终**仍然映射成 ProviderPreset**，这样模型选择栏、自定义参数、
 * 别名、隐藏、跨厂商搜索全部自动复用，不另建一套体系。
 *
 * ## 风险提示（会原样展示给用户）
 *
 * 这些渠道的额度属于第三方商业产品。用非官方客户端登录**可能违反
 * 其服务条款**，账号存在被限制的风险。本模块只做用户本人凭据的
 * 保管与协议转发，不共享、不转售、不代为注册。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */

/** 登录方式：决定登录面板呈现什么交互 */
enum class LoginKind {
    /** 跳系统浏览器授权，应用侧轮询拿凭据 */
    BROWSER,

    /** 展示二维码（微信扫码），应用侧轮询扫码结果 */
    QRCODE,

    /** 手机号 + 短信验证码 */
    SMS,

    /** 设备码：展示一个短码，用户在任意设备输入 */
    DEVICE_CODE,

    /** 需要内嵌浏览器自动化（验证码），最脆弱的一类 */
    EMBEDDED_WEB,
}

/**
 * 模型**目录**端点的鉴权方式。
 *
 * 绝大多数渠道的目录和推理用同一套鉴权，但实测 Loomy 是反的：
 *
 * ```
 * GET  /api/v1/models            → 只认 `token: <jwt>`
 * POST /api/v1/chat/completions  → 只认 `Authorization: Bearer <jwt>`
 * ```
 *
 * 两边错用都不会返回 401，而是 **HTTP 200 + `{"code":"100002","desc":"缺少 token"}`**。
 * 这对目录拉取是致命的：解析拿不到 `data[]`，静默回落到兜底表，
 * 表现为「登录了但模型永远是旧的那几个」，且没有任何报错可查。
 *
 * 所以要显式声明，而不是假设两者一致。
 */
enum class ModelListAuth {
    /** 标准 `Authorization: Bearer <token>` */
    BEARER,

    /** 裸 `token: <token>`（Loomy） */
    RAW_TOKEN,
}

/** 渠道的推理协议形态 */
enum class WireFormat {
    /** 标准 OpenAI Chat Completions */
    OPENAI_CHAT,

    /** Anthropic Messages */
    ANTHROPIC,

    /** 上游自有协议，需要适配层转换 */
    PROPRIETARY,
}

/**
 * 思考强度的**发送形态**。
 *
 * 各家协议对「思考强度」的表达方式完全不同，只靠一个字符串存不住：
 *
 * ```
 * Loomy / TRAE / CodeBuddy   body.reasoning_effort = "high"
 * Raccoon                    body.thinking = {type: "enabled"|"disabled"}
 *                            （新接口另有 level_1..5）
 * Qoder                      body.parameters.reasoning_effort = "high"
 *                            body.parameters.enable_thinking = true
 * MiniMax / Anthropic        body.thinking = {type:"enabled", budget_tokens:N}
 * ```
 *
 * 所以档位值（[ChannelSpec.efforts]）和发送形态（本枚举）要分开存：
 * 前者是「用户能选什么」，后者是「怎么告诉上游」。
 */
enum class EffortWire {
    /** 该渠道不支持思考强度，不发任何字段 */
    NONE,

    /** `body.reasoning_effort` 顶层字段（Loomy / TRAE / CodeBuddy） */
    REASONING_EFFORT,

    /** `body.thinking = {type: enabled|disabled}`（Raccoon 旧口径） */
    THINKING_TYPE,

    /** `body.thinking = {type: enabled, level: level_N}`（Raccoon 新口径，5 档） */
    THINKING_LEVEL,

    /** `body.parameters.reasoning_effort` + `enable_thinking`（Qoder） */
    QODER_PARAM,

    /** Anthropic 的 `body.thinking = {type:"enabled", budget_tokens:N}`（MiniMax） */
    ANTHROPIC_BUDGET,

    /**
     * 【14.7 对齐 OFM 3.2.6】MiniMax Code 的新思考协议：
     *   · 关闭：`{"thinking":{"type":"disabled"}}`
     *   · 开启 + 档位：`{"thinking":{"type":"adaptive"},"output_config":{"effort":"<low|medium|high|xhigh|max>"}}`
     *   · 开启不选档：`{"thinking":{"type":"adaptive"}}`（wire 值 `default`）
     * 旧协议 `enabled + budget_tokens` 已被上游换掉。
     */
    MINIMAX_ADAPTIVE,
}

/**
 * 签到方式。
 *
 * 不是所有「有每日额度」的渠道都能自动签到 —— 关键差别在于
 * 领取端点要不要验证码：
 *
 *   · [NONE]        没有这个概念，不去猜一个不存在的接口（只会产生 404 日志）
 *   · [SILENT]      纯 HTTP 即可领取，打开应用时自动完成
 *   · [CAPTCHA]     领取端点**强制**要验证码，自动签到必然失败。
 *                   实测 ZCode 的 `/zcode-plan/billing/claim` 带不带 captcha
 *                   都回 `400/3007`，且校验前置于 plan 校验 ——
 *                   所以宁可标出来，也不假装能在后台悄悄领。
 *   · [MANUAL]      需要用户在网页上点一下，应用只负责跳转
 */
enum class CheckinKind {
    NONE,
    SILENT,
    CAPTCHA,
    MANUAL,
}

/**
 * 渠道实现难度。
 *
 * 这不是给用户看的，而是给**阶段排期**用的：
 * 阶段二只做 LOW，阶段四做 HIGH，阶段五才碰 EXTREME。
 */
enum class ChannelTier {
    /** 标准协议 + 浏览器/扫码/设备码登录，可靠 */
    LOW,

    /** 需要协议适配或 OAuth 回调处理 */
    MEDIUM,

    /** 需要 WASM 运行时或签名复刻 */
    HIGH,

    /** 需要内嵌浏览器自动化 + 验证码对抗，随时可能失效 */
    EXTREME,
}

/**
 * 一个渠道的静态定义。
 *
 * @param id            内部标识，同时是 ProviderPreset 的前缀来源
 * @param displayName   界面显示名
 * @param vendor        厂商，用于分组与版权声明
 * @param loginKind     登录方式
 * @param wire          推理协议
 * @param tier          实现难度（决定排期）
 * @param baseUrl       推理端点基址，可能为空（需登录后动态获取）
 * @param authUrl       登录入口，可能为空（需动态申请）
 * @param models        兜底模型列表，登录后可被远端目录覆盖
 * @param supportsCheckin 是否有每日签到领额度
 * @param supportsRefresh 凭据是否可续期
 * @param note          给用户看的一句话说明
 * @param sourceUrl     厂商官网 / 协议页，用于版权声明与风险说明
 * @param defaultContext 该渠道模型的典型上下文窗口（token）。
 *        以前所有渠道都硬编码 128_000，导致用量统计里的「上下文占比」
 *        对 TRAE / Qoder 这类 200K 渠道、Gemini 1M 渠道全线算错。
 *        这里填真实值，个别模型有差异的走 [modelContexts]。
 * @param modelContexts 覆盖个别模型的上下文（模型 id → token 数）
 * @param checkinKind   签到方式，见 [CheckinKind]
 */
data class ChannelSpec(
    val id: String,
    val displayName: String,
    val vendor: String,
    val loginKind: LoginKind,
    val wire: WireFormat,
    val tier: ChannelTier,
    val baseUrl: String = "",
    val authUrl: String = "",
    val models: List<String> = emptyList(),
    val supportsCheckin: Boolean = false,
    val supportsRefresh: Boolean = false,
    val note: String = "",
    val sourceUrl: String = "",
    val defaultContext: Int = 128_000,
    val modelContexts: Map<String, Int> = emptyMap(),
    val checkinKind: CheckinKind = CheckinKind.NONE,
    /**
     * 模型的**友好显示名**（id → 展示名）。
     *
     * 上游 id 是给机器看的：`sn-sensenova-6-8-flash`、`deepseek-v4-1-flash`。
     * 直接摆到界面上既难读也难记，所以这里映射成
     * `SenseNova 6.8 Flash`、`DeepSeek V4.1 Flash` 这种人读得懂的写法。
     *
     * 有覆盖时用覆盖值；没有时由 [ChannelPresets] 按规则自动美化。
     */
    val modelNames: Map<String, String> = emptyMap(),
    /**
     * 模型的**积分倍率**（id → 倍率）。
     *
     * 这是各渠道自己的计价单位，不是人民币：
     *   · 0 表示免费
     *   · 1 表示基准价
     *   · 0.78 表示打 78 折
     *
     * 界面上显示成 `· x0.78`。缺省则显示成 `· x?`（未知），
     * 而不是假装是 1 —— 猜一个倍率等于给用户假信息。
     */
    val modelPrices: Map<String, Double> = emptyMap(),
    /**
     * 支持思考档位的模型 → 档位数量（id → 档数）。
     *
     * 界面上显示成 `3 档` 小徽章。0 或缺省表示该模型没有档位可选。
     */
    val modelEfforts: Map<String, Int> = emptyMap(),
    /**
     * 该渠道的**档位取值**（wire 值，顺序即档位顺序）。
     *
     * 与 [modelEfforts]（只有数量）互补：滑块需要知道每一档具体发什么，
     * 否则位置对上了但发出去的字符串是错的。
     *
     * 各家取值不同，所以不能共用一个常量：
     * ```
     * Loomy    ["none","low","medium","high","xhigh"]
     * TRAE     ["none","low","medium","high"]（逐模型可能少几档）
     * Raccoon  ["Minimal","Low","Medium","High","Max"]
     * Qoder    ["none","low","medium","high","max"]
     * ```
     */
    val efforts: List<String> = emptyList(),
    /**
     * 个别模型的档位取值与渠道默认不同（模型 id → 档位列表）。
     *
     * Raccoon 就是这样：SenseNova-Flash 有 5 档，而 GLM-5.3 只有 3 档。
     * 只存数量存不住「这 3 档是哪 3 档」，所以必须存完整列表。
     */
    val modelEffortLists: Map<String, List<String>> = emptyMap(),
    /** 思考强度的发送形态，见 [EffortWire] */
    val effortWire: EffortWire = EffortWire.NONE,
    /** 模型目录端点的鉴权方式，默认与推理相同 */
    val modelListAuth: ModelListAuth = ModelListAuth.BEARER,
    /**
     * 模型列表的相对路径（13.4）。
     *
     * 默认 `/models` —— 大多数 OpenAI 兼容渠道都是这个。
     * 但有几个渠道的目录接口**不在 base 下面**：
     *
     * ```
     *   LobsterAI   base=/api/proxy/v1  目录=/api/models/available
     *   Cline       base=/api/v1        目录=/api/v1/models        ← 恰好对得上
     *   Raccoon     base=/api/web/llm/v2 目录=/api/web/llm/v2/model_catalog
     * ```
     *
     * LobsterAI 就是典型：推理走 `proxy`，目录不走 ——
     * 用同一个 base 拼 `/models` 会 404，然后静默回落到兜底表，
     * 表现是「登录了但模型不全」，而且没有任何报错可查。
     *
     * 留空表示用默认的 `/models`。
     */
    val modelsPath: String = "",
    /**
     * **明确支持图片输入**的模型 id 集合。
     *
     * 之前视觉能力靠 id 里有没有 `vl` / `vision` / `4o` 猜，这在渠道上错得很厉害：
     * TRAE 的 `glm-5.3-flash` 是上游标了 `multimodal: true` 的，
     * 但 id 里没有任何关键词，于是界面上不给图片按钮 —— 用户以为模型不行。
     *
     * 上游下发了 `multimodal` 就直接照抄，比猜准。猜不出来的渠道留空，
     * 仍走原来的关键词兜底。
     */
    val visionModels: Set<String> = emptySet(),
    /**
     * 【14.6】TRAE 每个模型对应的上游通道（`function` 字段）。
     *
     * OFM 3.1.5 的 `channelFor` 取远端目录里该模型的 `function`
     * （solo_agent / solo_coder / solo_work_lite / chat_v3 / builder_v3 …），
     * 查不到才回落 `solo_work_lite`。发错通道上游会回 `code=4001 param is invalid`。
     * 这张表取自 2026-12-19 用 OFM 3.1.5 账号拉到的远端目录。
     */
    val modelChannels: Map<String, String> = emptyMap(),
    /**
     * 【14.7.2 对齐 OFM 3.2.6】TRAE 走 raw chat 时每个模型的 `model_name`（远端 `model_detail_list` 里 `*__dev` 那一条）。
     *
     * OFM 3.2.6 的 `routeFor` 在 dev 路由下也会带 `rawModel = rawModelName`；
     * 只要它有值就走 `POST /api/ide/v2/llm_raw_chat`（raw chat 端点 + raw 请求头 + `config_source=1`），
     * 不再走旧的 `/api/agent/v3/llm_utils_chat` —— 旧端点现在会被上游以 `403 4011 access_rejected` 拒绝。
     * 不在表里的模型（`doubao-2.0-mini`、`multimodal_image_kimi-k2.5`）仍走旧 SOLO 端点。
     * 表取自 2026-12-24 远端目录，按 OFM `readTraeBatchCatalog` 的优先级规则解析。
     */
    val modelRawNames: Map<String, String> = emptyMap(),
    /** 【14.7.2】TRAE 各模型的输出上限（远端 `model_detail_list[].max_tokens`；缺省 32000） */
    val modelMaxOutputs: Map<String, Int> = emptyMap(),
) {
    /** 取某个模型的实际上下文窗口 */
    fun contextOf(modelId: String): Int =
        modelContexts[modelId] ?: defaultContext

    /** 取某个模型的友好显示名（没有则返回 id，由上层美化） */
    fun nameOf(modelId: String): String = modelNames[modelId] ?: ""

    /** 取某个模型的倍率；null 表示上游没给 */
    fun priceOf(modelId: String): Double? = modelPrices[modelId]

    /** 取某个模型的思考档位数；0 表示没有 */
    fun effortOf(modelId: String): Int = modelEfforts[modelId] ?: 0

    /**
     * 取某个模型**实际可选的档位值**。
     *
     * 优先级：该模型的专属档位 → 渠道默认档位 → 空（表示不支持思考）。
     * 滑块完全靠这个列表渲染刻度，所以「有 3 档」和「是哪 3 档」必须一起给出。
     */
    fun effortsOf(modelId: String): List<String> =
        modelEffortLists[modelId] ?: efforts

    /**
     * 该模型是否支持图片输入。
     *
     * 上游明确声明过就直接用声明值（[visionModels]），否则回落关键词推断，
     * 避免把「上游没说但确实支持」的模型一刀切成纯文本。
     */
    fun visionOf(modelId: String): Boolean {
        if (visionModels.isNotEmpty()) return modelId in visionModels
        val low = modelId.lowercase()
        return low.contains("glm-5v") || low.contains("vision") ||
                low.contains("vl") || low.contains("4o")
    }

    /** 是否属于「可靠、可完整复刻」的第一梯队 */
    val isReliable: Boolean get() = tier == ChannelTier.LOW
}

/**
 * 渠道清单。
 *
 * ⚠️ 这份表是**唯一事实来源**。新增渠道只改这里 + ChannelClient 的分派。
 *
 * 关于模型列表：这里是兜底值，取自各渠道公开目录的实测快照。
 * 登录成功后会用远端目录覆盖（远端失败才回落到这里）。
 * 所以不需要追求这份表永远最新 —— 它的作用是「离线也有东西可选」。
 */
object Channels {

    // ---------------- 第一梯队：标准协议，可靠 ----------------

    val LOBSTERAI = ChannelSpec(
        id = "lobsterai",
        displayName = "LobsterAI",
        vendor = "网易有道",
        loginKind = LoginKind.BROWSER,
        wire = WireFormat.OPENAI_CHAT,
        tier = ChannelTier.LOW,
        // 【13.4 修正】原来写 `.../api/v1`，拼出来是 `/api/v1/chat/completions`。
        //
        // OFM 的真实路径是 `LOBSTERAI_CHAT_PATH = "/api/proxy/v1/chat/completions"`
        // —— 中间那层 **`proxy`** 不能少，网关靠它区分「模型列表」与「推理代理」。
        // 少了它请求会打到别的路由上，表现为 404 或莫名其妙的鉴权失败。
        baseUrl = "https://lobsterai-server.youdao.com/api/proxy/v1",
        // 目录接口不在 base 下面：推理走 proxy，目录走 /api/models/available。
        modelsPath = "https://lobsterai-server.youdao.com/api/models/available",
        models = listOf(
            "deepseek-v4-flash", "deepseek-v4-pro",
            "MiniMax-M3", "MiniMax-M2.7",
            "qwen3.7-max", "qwen3.7-plus", "qwen3.6-plus", "qwen3.5-plus-2026-04-20",
            "kimi-k2.7-code", "kimi-k2.7-code-highspeed", "kimi-k2.6", "kimi-k2.5",
            "doubao-seed-2-1-pro-260628", "doubao-seed-2-1-turbo-260628",
            "doubao-seed-2-0-code-preview-260215",
            "glm-5.2", "glm-5.1", "glm-5v-turbo", "glm-5",
        ),
        supportsCheckin = false,
        supportsRefresh = true,
        note = "有道出品的编码助手，登录即用其账号额度",
        sourceUrl = "https://lobsterai.youdao.com",
        defaultContext = 128_000,
    )

    val LOOMY = ChannelSpec(
        id = "loomy",
        displayName = "Loomy",
        vendor = "科大讯飞",
        loginKind = LoginKind.QRCODE,
        wire = WireFormat.OPENAI_CHAT,
        tier = ChannelTier.LOW,
        baseUrl = "https://loomyad.xunfei.cn/api/v1",
        // 【14.4 对齐 OFM】2026-12-15 用本地 OFM 的账号、按 OFM 的
        // `GET /api/v1/models` 拉到的现役目录（type=chat，排除 seedance 视频 /
        // seedream 生图）：spark-x2.6 / deepseek-v4.1-flash-1017 / Hy4-Flash /
        // GLM-5.3-Flash / qwen3.8-flash / auto。
        // 旧的 DeepSeek-V4.1-Flash 已不在上游目录里。
        models = listOf(
            "spark-x2.6",
            "deepseek-v4.1-flash-1017",
            "Hy4-Flash",
            "GLM-5.3-Flash",
            "qwen3.8-flash",
            "auto",
        ),
        supportsCheckin = true,
        supportsRefresh = false,
        note = "讯飞 Loomy，微信扫码登录，有每日赠送额度",
        sourceUrl = "https://loomy.xunfei.cn",
        // 实测 1M（1048576 / 1000000 两种写法并存，统一按 1M 记）
        defaultContext = 1_000_000,
        checkinKind = CheckinKind.SILENT,
        // ⚠️ Loomy 的目录端点只认裸 `token:`，推理端点只认 Bearer。
        // 两者错用的返回都是 HTTP 200 + code 100002，极难排查。
        modelListAuth = ModelListAuth.RAW_TOKEN,
        // 显示名直接用上游 `name` 字段的说法，避免规则美化把
        // `deepseek-v4.1-flash-1017` 拆成「Deepseek V4.1 Flash 1017」丢了大小写
        modelNames = mapOf(
            "spark-x2.6" to "Spark X2.6",
            "deepseek-v4.1-flash-1017" to "DeepSeek V4.1 Flash 1017",
            "Hy4-Flash" to "Hy4 Flash",
            "GLM-5.3-Flash" to "GLM 5.3 Flash",
            "qwen3.8-flash" to "Qwen 3.8 Flash",
            "auto" to "自动",
        ),
        // 上游 `reasoning_efforts` 统一是 5 档：none/low/medium/high/xhigh
        // （走 `reasoning_effort` 顶层字段；auto 不下发档位，所以不在 modelEfforts 里）
        efforts = listOf("none", "low", "medium", "high", "xhigh"),
        effortWire = EffortWire.REASONING_EFFORT,
        modelEfforts = listOf(
            "spark-x2.6", "deepseek-v4.1-flash-1017", "Hy4-Flash",
            "GLM-5.3-Flash", "qwen3.8-flash",
        ).associateWith { 5 },
        // 上下文逐条对照上游 context_length（1048576 与 1000000 并存）
        modelContexts = mapOf(
            "spark-x2.6" to 1_048_576,
            "deepseek-v4.1-flash-1017" to 1_048_576,
            "Hy4-Flash" to 1_000_000,
            "GLM-5.3-Flash" to 1_048_576,
            "qwen3.8-flash" to 1_000_000,
            "auto" to 1_048_576,
        ),
        // 上游 `capabilities.vision = true` 的模型（spark-x2.6 为纯文本）
        visionModels = setOf(
            "deepseek-v4.1-flash-1017", "Hy4-Flash", "GLM-5.3-Flash",
            "qwen3.8-flash", "auto",
        ),
    )

    val CLINE = ChannelSpec(
        id = "cline",
        displayName = "Cline",
        vendor = "Cline",
        loginKind = LoginKind.BROWSER,
        wire = WireFormat.OPENAI_CHAT,
        tier = ChannelTier.LOW,
        // 【13.4 修正】原来写 `https://api.cline.bot/v1`，拼出来是
        // `/v1/chat/completions` —— **少了一层 `/api`**，必然 404。
        //
        // OFM 的 `CLINE_CHAT_PATH = "/api/v1/chat/completions"`，
        // 且下面注释里实测过的 `/api/v1/models` 也印证了这一点。
        baseUrl = "https://api.cline.bot/api/v1",
        // 2026-12-06 实测 `/api/v1/models` 有 447 个条目（anthropic / openai /
        // google 全家桶都在里面），全塞进来选择器会失控。
        //
        // 这里只收 Cline **自己的套餐模型**（`cline-pass/`，9 个）——
        // 那是用户真正在用、且别处拿不到的那批：
        //   /api/v1/ai/cline/recommended-models 的 clinePass 段
        //
        // 其余 400 多个走「从账号拉取」按需获取，不预置。
        models = listOf(
            "cline-pass/deepseek-v4-pro",
            "cline-pass/deepseek-v4.1-flash-1017",
            "cline-pass/glm-5.3",
            "cline-pass/glm-5.3-flash",
            "cline-pass/muse-spark-1.3-contributor",
            "cline-pass/kimi-k3.1-pro",
            "cline-pass/kimi-k3",
            "cline-pass/qwen3.8-max",
            "cline-pass/minimax-m3.1-flash",
        ),
        supportsCheckin = false,
        supportsRefresh = true,
        note = "开源编码助手，提供若干免费模型与 cline-pass 套餐",
        sourceUrl = "https://cline.bot",
        defaultContext = 200_000,
        // 显示名去掉 `cline-pass/` 前缀再美化，否则会显示成「Cline Pass Deepseek V4 Pro」
        modelNames = mapOf(
            "cline-pass/deepseek-v4-pro" to "DeepSeek-V4-Pro",
            "cline-pass/deepseek-v4.1-flash-1017" to "DeepSeek-V4.1-Flash-1017",
            "cline-pass/glm-5.3" to "GLM-5.3",
            "cline-pass/glm-5.3-flash" to "GLM-5.3-Flash",
            "cline-pass/muse-spark-1.3-contributor" to "Muse-Spark-1.3-Contributor",
            "cline-pass/kimi-k3.1-pro" to "Kimi-K3.1-Pro",
            "cline-pass/kimi-k3" to "Kimi-K3",
            "cline-pass/qwen3.8-max" to "Qwen3.8-Max",
            "cline-pass/minimax-m3.1-flash" to "MiniMax-M3.1-Flash",
        ),
    )

    val MINIMAX = ChannelSpec(
        id = "minimax",
        displayName = "MiniMax Code",
        vendor = "MiniMax",
        loginKind = LoginKind.DEVICE_CODE,
        wire = WireFormat.ANTHROPIC,
        tier = ChannelTier.LOW,
        // 推理域名是 agent（不是 account）；完整路径
        // /mavis/api/v1/llm/v1/messages，streamAnthropic 会补 /v1/messages，
        // 所以 baseUrl 填到 /llm 为止。
        baseUrl = "https://agent.minimax.cn/mavis/api/v1/llm",
        // 【14.7 对齐 OFM 3.2.6】2026-12-23 用本地 OFM 的账号、按 OFM 的
        // `GET /mavis/api/v1/models?region=cn&buildEnv=prod` 拉到的现役目录，
        // 顺序取上游 `model_order`：MiniMax-M4 / DeepSeek-Flash /
        // MiniMax-M3.1-Flash / MiniMax-M3。国际版（minimaxintl）返回同一份目录。
        models = listOf(
            "MiniMax-M4", "DeepSeek-Flash", "MiniMax-M3.1-Flash", "MiniMax-M3",
        ),
        // MiniMax 有每日签到（OFM 3.0 的 minimax 渠道定义里给了
        // /minimax-cloud/api/v1/signin/{status,claim} 两个端点）。
        supportsCheckin = true,
        supportsRefresh = true,
        note = "设备码登录，无需填 Key",
        sourceUrl = "https://www.minimaxi.com",
        defaultContext = 512_000,
        modelNames = mapOf(
            "MiniMax-M4" to "M4",
            "DeepSeek-Flash" to "DeepSeek-Flash-1214",
            "MiniMax-M3.1-Flash" to "M3.1-Flash",
            "MiniMax-M3" to "M3",
        ),
        modelContexts = mapOf(
            "MiniMax-M4" to 400_000,
            "DeepSeek-Flash" to 400_000,
            "MiniMax-M3.1-Flash" to 512_000,
            "MiniMax-M3" to 512_000,
        ),
        // 上游 modalities.input 都含 image
        visionModels = setOf(
            "MiniMax-M4", "DeepSeek-Flash", "MiniMax-M3.1-Flash", "MiniMax-M3",
        ),
        // 【14.7 对齐 OFM 3.2.6】思考协议从 `enabled + budget_tokens` 改为
        // `adaptive + output_config.effort`。远端目录逐模型下发：
        //   · MiniMax-M4 / DeepSeek-Flash / MiniMax-M3.1-Flash：forced_on，
        //     effort_options = low/medium/high/xhigh/max/default（default = 只用 adaptive 不指定 effort）
        //   · MiniMax-M3：switchable（可关可开，没有档位）
        efforts = listOf("low", "medium", "high", "xhigh", "max", "default"),
        effortWire = EffortWire.MINIMAX_ADAPTIVE,
        modelEfforts = mapOf(
            "MiniMax-M4" to 6,
            "DeepSeek-Flash" to 6,
            "MiniMax-M3.1-Flash" to 6,
            "MiniMax-M3" to 2,
        ),
        modelEffortLists = mapOf(
            "MiniMax-M4" to listOf("low", "medium", "high", "xhigh", "max", "default"),
            "DeepSeek-Flash" to listOf("low", "medium", "high", "xhigh", "max", "default"),
            "MiniMax-M3.1-Flash" to listOf("low", "medium", "high", "xhigh", "max", "default"),
            // switchable：只有开 / 关两态（wire 值 on / none）
            "MiniMax-M3" to listOf("none", "on"),
        ),
    )

    /**
     * 【14.7 新增】MiniMax Code 国际版（对齐 OFM 3.2.6 的 `MINIMAX_INTL`）。
     *
     * 与国内版共用同一套模型定义（MINIMAX_FALLBACK_MODELS）和接口路径，
     * 只是 OAuth 主机与推理主机换成 `.io`、目录 region 换成 `en`、签名语言 `en`。
     *   · OAuth：  https://account.minimax.io/oauth2/{device/code,token}
     *   · 推理：   https://agent.minimax.io/mavis/api/v1/llm/v1/messages
     *   · 目录：   https://agent.minimax.io/mavis/api/v1/models?region=en&buildEnv=prod
     * 凭据 ref：MINIMAXINTL_ACCESS_TOKEN（安卓端按 channelId 存，天然隔离）。
     */
    val MINIMAX_INTL = ChannelSpec(
        id = "minimaxintl",
        displayName = "MiniMax Code 国际版",
        vendor = "MiniMax",
        loginKind = LoginKind.DEVICE_CODE,
        wire = WireFormat.ANTHROPIC,
        tier = ChannelTier.LOW,
        baseUrl = "https://agent.minimax.io/mavis/api/v1/llm",
        authUrl = "https://account.minimax.io",
        models = listOf(
            "MiniMax-M4", "DeepSeek-Flash", "MiniMax-M3.1-Flash", "MiniMax-M3",
        ),
        supportsCheckin = true,
        supportsRefresh = true,
        note = "MiniMax Code 国际版（minimax.io 节点），设备码登录，无需填 Key",
        sourceUrl = "https://www.minimax.io",
        defaultContext = 512_000,
        modelNames = mapOf(
            "MiniMax-M4" to "M4",
            "DeepSeek-Flash" to "DeepSeek-Flash-1214",
            "MiniMax-M3.1-Flash" to "M3.1-Flash",
            "MiniMax-M3" to "M3",
        ),
        modelContexts = mapOf(
            "MiniMax-M4" to 400_000,
            "DeepSeek-Flash" to 400_000,
            "MiniMax-M3.1-Flash" to 512_000,
            "MiniMax-M3" to 512_000,
        ),
        visionModels = setOf(
            "MiniMax-M4", "DeepSeek-Flash", "MiniMax-M3.1-Flash", "MiniMax-M3",
        ),
        efforts = listOf("low", "medium", "high", "xhigh", "max", "default"),
        effortWire = EffortWire.MINIMAX_ADAPTIVE,
        modelEfforts = mapOf(
            "MiniMax-M4" to 6,
            "DeepSeek-Flash" to 6,
            "MiniMax-M3.1-Flash" to 6,
            "MiniMax-M3" to 2,
        ),
        modelEffortLists = mapOf(
            "MiniMax-M4" to listOf("low", "medium", "high", "xhigh", "max", "default"),
            "DeepSeek-Flash" to listOf("low", "medium", "high", "xhigh", "max", "default"),
            "MiniMax-M3.1-Flash" to listOf("low", "medium", "high", "xhigh", "max", "default"),
            "MiniMax-M3" to listOf("none", "on"),
        ),
    )

    val RACCOON = ChannelSpec(
        id = "raccoon",
        displayName = "Raccoon",
        vendor = "商汤",
        loginKind = LoginKind.QRCODE,
        // ⚠️ 这里原来是 ANTHROPIC，**是错的**。
        //
        // 上游推理是**标准 OpenAI 形状**：
        //   POST /api/web/llm/v2/chat/completions
        //   Authorization: Bearer <token>
        //   → choices[].delta（流式）
        //
        // 而 Anthropic 形状是 {base}/v1/messages，那个路由上游**不存在**，
        // 所以一发消息就是 404，错误体里回一整页 Next.js 的 HTML。
        wire = WireFormat.OPENAI_CHAT,
        tier = ChannelTier.LOW,
        // 推理前缀带上 /api/web/llm/v2（OFM 的 llmApiPrefix，与 raccoon2api 文档一致），
        // streamOpenAi 会再补 /chat/completions
        baseUrl = "https://xiaohuanxiong.com/api/web/llm/v2",
        // 目录接口是 /model_catalog，不是 /models（默认值拼出来会 404）
        modelsPath = "https://xiaohuanxiong.com/api/web/llm/v2/model_catalog",
        // 2026-12-06 用新登录的账号实测 `/model_catalog`，`visible=true` 的
        // chat 模型共 7 个。另有 3 个 `raccoon-xxxxxx`（visible=false）是
        // **客户端内部 auto 选模的别名**，不是给用户选的，OFM 也一律过滤掉。
        //
        // 与旧表的三处差异：
        //   · `sn-kimi-k3` 已改名为 `sn-kimi-k3-1-pro`
        //   · 新增 `sn-qwen4-max`、`sn-deepseek-v4-1-flash-1017`
        //   · GLM-5-3-Flash 从 0.1 涨到 0.2
        models = listOf(
            "sn-sensenova-6-8-flash", "sn-sensenova-6-8-flash-lite",
            "sn-qwen4-max", "sn-glm-5-3", "sn-kimi-k3-1-pro",
            "sn-glm-5-3-flash", "sn-deepseek-v4-1-flash-1017",
        ),
        supportsCheckin = true,
        supportsRefresh = true,
        note = "商汤小浣熊，微信扫码或短信登录",
        sourceUrl = "https://xiaohuanxiong.com",
        defaultContext = 1_000_000,
        checkinKind = CheckinKind.SILENT,
        // 上下文逐条对照上游 `params.context_window`。
        // ⚠️ 两个 SenseNova 只有 256K，不是 1M —— 以前统一填 1M，
        // 导致用量统计里的「上下文占比」对它们算错了 4 倍。
        modelContexts = mapOf(
            "sn-sensenova-6-8-flash" to 256_000,
            "sn-sensenova-6-8-flash-lite" to 256_000,
        ),
        // 倍率取上游 `billing_effective_multiplier`（**当前生效价**，
        // 已含折扣），不是 `billing_multiplier`（原价）。
        // 两个 SenseNova 是 limited_free，生效价 0。
        modelPrices = mapOf(
            "sn-sensenova-6-8-flash" to 0.0,            // limited_free
            "sn-sensenova-6-8-flash-lite" to 0.0,       // limited_free
            "sn-qwen4-max" to 0.75,
            "sn-glm-5-3" to 0.75,
            "sn-kimi-k3-1-pro" to 1.0,
            "sn-glm-5-3-flash" to 0.2,                  // 旧表 0.1 已过期
            "sn-deepseek-v4-1-flash-1017" to 0.25,
        ),
        // 显示名用上游 `description`（就是人读的品牌名），
        // 避免规则美化把 `sn-glm-5-3` 拆成「GLM 5.3」而丢了厂商语感
        modelNames = mapOf(
            "sn-sensenova-6-8-flash" to "SenseNova-6.8-Flash",
            "sn-sensenova-6-8-flash-lite" to "SenseNova-6.8-Flash-Lite",
            "sn-qwen4-max" to "Qwen4-Max",
            "sn-glm-5-3" to "GLM-5.3",
            "sn-kimi-k3-1-pro" to "Kimi-K3.1-Pro",
            "sn-glm-5-3-flash" to "GLM-5.3-Flash",
            "sn-deepseek-v4-1-flash-1017" to "DeepSeek-V4.1-Flash-1017",
        ),
        // 档位数来自上游 `params.raccoon_thinking.display_levels`
        // ⚠️ 上游的真实档位是 5 个 label（Minimal..Max），比 OFM 简化后的
        // on/off 二档更细。这里按上游口径走 THINKING_LEVEL，把 level_N 发上去。
        efforts = listOf("Minimal", "Low", "Medium", "High", "Max"),
        effortWire = EffortWire.THINKING_LEVEL,
        modelEfforts = mapOf(
            "sn-sensenova-6-8-flash" to 5,
            "sn-sensenova-6-8-flash-lite" to 4,
            "sn-qwen4-max" to 3,
            "sn-glm-5-3" to 3,
            "sn-kimi-k3-1-pro" to 3,
            "sn-glm-5-3-flash" to 3,
            "sn-deepseek-v4-1-flash-1017" to 3,
        ),
        // 上游各模型档位不是 5 档的子集，而是各自的独立列表：
        //   SenseNova-Flash       Minimal/Low/Medium/High/Max
        //   SenseNova-Flash-Lite  Minimal/Low/High/Max   （没有 Medium）
        //   其余三家               Minimal/Medium/Max     （没有 Low/High）
        // 只存数量会把滑块位置和实际 wire 值对错，所以逐条存全。
        modelEffortLists = mapOf(
            "sn-sensenova-6-8-flash" to listOf("Minimal", "Low", "Medium", "High", "Max"),
            "sn-sensenova-6-8-flash-lite" to listOf("Minimal", "Low", "High", "Max"),
            "sn-qwen4-max" to listOf("Minimal", "Medium", "Max"),
            "sn-glm-5-3" to listOf("Minimal", "Medium", "Max"),
            "sn-kimi-k3-1-pro" to listOf("Minimal", "Medium", "Max"),
            "sn-glm-5-3-flash" to listOf("Minimal", "Medium", "Max"),
            "sn-deepseek-v4-1-flash-1017" to listOf("Minimal", "Medium", "Max"),
        ),
        // 视觉能力以上游 tags 含 `vision` 为准。
        // ⚠️ 但 `sn-glm-5-3-flash` 上游 tags **不含** vision，
        // 实测却能看图（OFM 的 RACCOON_IMAGE_CAPABILITY_OVERRIDES 记过），
        // 所以这里补上它，别让界面把图片按钮藏了。
        visionModels = setOf(
            "sn-sensenova-6-8-flash",
            "sn-sensenova-6-8-flash-lite",
            "sn-qwen4-max",
            "sn-kimi-k3-1-pro",
            "sn-glm-5-3-flash",
            "sn-deepseek-v4-1-flash-1017",
        ),
    )

    // ---------------- 第二梯队：需要额外组件 ----------------

    val QODER = ChannelSpec(
        id = "qoder",
        displayName = "Qoder",
        vendor = "Qoder",
        loginKind = LoginKind.DEVICE_CODE,
        wire = WireFormat.PROPRIETARY,
        tier = ChannelTier.HIGH,
        baseUrl = "https://api2.qoder.sh",
        authUrl = "https://qoder.com",
        models = listOf(
            "auto", "ultimate", "performance", "efficient",
            // 【13.4 修正】smodel / cmodel 之前只在 modelPrices 里出现、
            // 没进 models 列表 —— 于是价格表里有它们、选择器里没有。
            // 按 OFM 的 qoder-product，它们是 Sonus（8x）/ Cantus（4x），
            // 支持思考、1M 上下文，属于该给用户选的档位。
            "smodel", "cmodel",
            "qmodel_38max", "qfmodel", "qmodel_latest", "qmodel",
            "kmodel_latest", "kmodel", "gmodel", "gfmodel",
            "dmodel", "dfmodel", "mmodel",
        ),
        supportsCheckin = false,
        supportsRefresh = true,
        note = "推理端点加密，需要 WASM 解密模块",
        sourceUrl = "https://qoder.com",
        defaultContext = 1_000_000,
        // 倍率与档位逐条对照 OFM 的 qoder-product（国际版实测快照）。
        // 注意 qmodel_38max 错过峰价 0.5→0.2、qmodel 0.1→0.04 ——
        // 这里填的是**当前生效价**，与截图上看到的数值一致。
        modelPrices = mapOf(
            "auto" to 0.5,
            "ultimate" to 2.0,
            "performance" to 1.1,
            "efficient" to 0.3,
            "smodel" to 8.0,
            "cmodel" to 4.0,
            "qmodel_38max" to 0.2,
            "qfmodel" to 0.0,          // 免费
            "qmodel_latest" to 0.1,
            "qmodel" to 0.04,
            "kmodel_latest" to 1.4,
            "kmodel" to 0.8,
            "gmodel" to 0.8,
            "gfmodel" to 0.1,
            "dmodel" to 0.5,
            "dfmodel" to 0.1,
            "mmodel" to 0.2,
        ),
        // Qoder 的 id 是内部代号，规则美化救不了（qmodel → Qmodel），
        // 所以这里逐条给出上游的**真实展示名**（OFM qoder-product 的 name 字段）
        modelNames = mapOf(
            "auto" to "Auto",
            "ultimate" to "Ultimate",
            "performance" to "Performance",
            "efficient" to "Efficient",
            "smodel" to "Sonus",
            "cmodel" to "Cantus",
            "qmodel_38max" to "Qwen3.8-Max",
            "qfmodel" to "Qwen3.8-Flash",
            "qmodel_latest" to "Qwen3.7-Max",
            "qmodel" to "Qwen3.7-Plus",
            "kmodel_latest" to "Kimi-K3",
            "kmodel" to "Kimi-K2.8-Preview",
            "gmodel" to "GLM-5.3",
            "gfmodel" to "GLM-5.3-Flash",
            "dmodel" to "DeepSeek-V4-Pro",
            "dfmodel" to "DeepSeek-Flash",
            "mmodel" to "MiniMax-M3",
        ),
        // 档位数：来自各模型 efforts 数组长度
        modelEfforts = mapOf(
            "ultimate" to 5, "performance" to 5, "smodel" to 5, "cmodel" to 5,
            "qmodel_38max" to 3, "qfmodel" to 3,
            "kmodel_latest" to 3, "kmodel" to 3,
            "gmodel" to 3, "gfmodel" to 2,
            "dmodel" to 2, "dfmodel" to 3,
        ),
        // Qoder 走 `parameters.reasoning_effort` + `enable_thinking`，
        // 取值是通用五档（none 表示关思考）
        efforts = listOf("none", "low", "medium", "high", "max"),
        effortWire = EffortWire.QODER_PARAM,
        modelEffortLists = mapOf(
            "ultimate" to listOf("none", "low", "medium", "high", "max"),
            "performance" to listOf("none", "low", "medium", "high", "max"),
            "smodel" to listOf("none", "low", "medium", "high", "max"),
            "cmodel" to listOf("none", "low", "medium", "high", "max"),
            "qmodel_38max" to listOf("none", "medium", "high"),
            "qfmodel" to listOf("none", "medium", "high"),
            "kmodel_latest" to listOf("none", "medium", "high"),
            "kmodel" to listOf("none", "medium", "high"),
            "gmodel" to listOf("none", "medium", "high"),
            "gfmodel" to listOf("none", "high"),
            "dmodel" to listOf("none", "high"),
            "dfmodel" to listOf("none", "medium", "high"),
        ),
    )

    val QODER_CN = ChannelSpec(
        id = "qodercn",
        displayName = "Qoder 中国版",
        vendor = "Qoder",
        loginKind = LoginKind.DEVICE_CODE,
        wire = WireFormat.PROPRIETARY,
        tier = ChannelTier.HIGH,
        // CN 版走自己的算法网关域名。
        //
        // 以前这里写的是国际版的 api2-v2.qoder.sh，登录和推理都用国际版地址 ——
        // 结果 CN 账号拿到的是国际版 token，之后每次推理都 400/401。
        // OFM 3.0 实测：CN 的 openApi 在 openapi.qoder.com.cn，
        // 算法网关在 qoder.com.cn（路径与协议与国际版同形）。
        baseUrl = "https://api2-v2.qoder.com.cn",
        // 登录端点必须用 qoder.cn，不是 qoder.com。
        //
        // 这是「Qoder 中国版用了国际版登录接口」的直接修复点。
        authUrl = "https://qoder.cn",
        models = listOf(
            "auto", "qmodel_38max", "qfmodel", "qmodel_latest", "qmodel",
            "q37fmodel", "dmodel", "dfmodel", "gmodel", "gfmodel",
            "gm51model", "kmodel_latest", "kmodel", "mmodel",
        ),
        supportsCheckin = false,
        supportsRefresh = true,
        note = "国内节点，模型档位与国际版略有差异",
        sourceUrl = "https://qoder.cn",
        defaultContext = 200_000,
    )

    val GEMINI = ChannelSpec(
        id = "gemini",
        displayName = "Gemini Code Assist",
        vendor = "Google",
        loginKind = LoginKind.BROWSER,
        wire = WireFormat.PROPRIETARY,
        tier = ChannelTier.MEDIUM,
        baseUrl = "",
        authUrl = "https://accounts.google.com/o/oauth2/v2/auth",
        models = listOf(
            // 上游只认这一个基座，靠后缀区分思考档位（见 GeminiWire）。
            // 早先写 gemini-2.5-pro / 2.5-flash 是错的 —— Code Assist
            // 的 antigravity 通道不提供这两个 id，发出去直接 404。
            "gemini-3.8-flash-medium",
            "gemini-3.8-flash-low",
            "gemini-3.8-flash-high",
            "gemini-3.8-flash-tiered",
        ),
        supportsCheckin = false,
        supportsRefresh = true,
        note = "Google OAuth，走 Code Assist 通道",
        sourceUrl = "https://codeassist.google.com",
        // Gemini 走 antigravity 通道，1M 上下文
        defaultContext = 1_000_000,
    )

    // ---------------- 第三梯队：对抗性接入 ----------------

    val TRAE = ChannelSpec(
        id = "trae",
        displayName = "TRAE",
        vendor = "字节跳动",
        loginKind = LoginKind.BROWSER,
        wire = WireFormat.PROPRIETARY,
        tier = ChannelTier.HIGH,
        baseUrl = "",
        authUrl = "https://www.trae.ai",
        // 【14.7 对齐 OFM 3.2.6】2026-12-23 用本地 OFM 的账号、按 OFM 的
        // `POST /api/ide/v1/batch_get_detail_param` 拉到的现役目录，
        // 按 OFM 口径过滤（usage=chat_completion、config_switch≠false、
        // is_invisible_to_user≠true、通道优先级去重），得 41 个可用模型。
        // 相比 14.6：新增 kimi-k3.2-flash（solo_agent 通道，视觉，3 档思考）；
        // 移除 deepseek-V3（远端目录已不再返回）。
        models = listOf(
            // ---- DeepSeek ----
            "deepseek-v4.1-flash", "deepseek-v4.1-flash-1214",
            "DeepSeek-V4-Pro-Official", "DeepSeek-V4-Pro", "DeepSeek-V4-Flash",
            "deepseek-V3.1",
            // ---- 字节 Doubao ----
            "Doubao-Seed-2.1-Pro", "Doubao-Seed-2.1-Turbo", "doubao-seed-2.2-turbo",
            "Doubao-Seed-Code", "Doubao-Seed-2.0-Code", "doubao-2.0-mini",
            // ---- GLM ----
            "glm-5.4", "glm-5.3", "glm-5.3-flash", "glm-5.3-flashx",
            "glm-5.1", "glm-5", "glm-5v-turbo", "glm-4.7",
            // ---- Kimi ----
            "kimi-k3.2-flash", "kimi-k3.1-pro-highspeed", "kimi-k3.1-pro", "kimi-k3",
            "kimi-k2.6", "kimi-k2.5",
            // ---- MiniMax ----
            "minimax-m4-highspeed", "minimax-m4", "minimax-m3.1-flash",
            "minimax-m3", "minimax-m2.7",
            // ---- 小米 / Qwen / 阶跃 ----
            "mimo-v2.6-pro", "mimo-v2.6-flash",
            "qwen4-max", "qwen3.8-max", "qwen3.8-flash",
            "qwen-3.6-plus", "qwen-3.5", "step-5-preview",
            // ---- 多模态专用 / 代码评审 ----
            "multimodal_image_kimi-k2.5", "code-review-judge",
        ),
        supportsCheckin = true,
        supportsRefresh = true,
        note = "协议含签名与反爬，需逆向复刻",
        sourceUrl = "https://www.trae.ai",
        // 【14.4 对齐 OFM】上下文取上游 `context_window_tokens.dev`，
        // 并像 OFM 的 dev 路由一样封顶 200K（Max 路由 1M 本应用未接）。
        // 逐模型值来自上游目录；没列的按 200K。
        defaultContext = 200_000,
        modelContexts = mapOf(
            "Doubao-Seed-2.0-Code" to 184_000,
            "deepseek-v4.1-flash-1214" to 116_000,
            "Doubao-Seed-2.1-Pro" to 116_000,
            "doubao-2.0-mini" to 34_096,
            "deepseek-V3.1" to 136_192,
            "code-review-judge" to 112_000,
            "glm-4.7" to 116_000,
        ),
        // 倍率来自上游 `display_contact_config.consumption_rate.data.rate`
        modelPrices = mapOf(
            "Doubao-Seed-Code" to 0.06,
            "Doubao-Seed-2.0-Code" to 0.39,
            "glm-5.1" to 0.83,
            "glm-5v-turbo" to 0.51,
            "glm-5" to 0.7,
            "DeepSeek-V4-Flash" to 0.1,
            "DeepSeek-V4-Pro" to 0.36,
            "kimi-k2.6" to 0.75,
            "kimi-k2.5" to 0.48,
            "minimax-m2.7" to 0.27,
            "qwen-3.6-plus" to 0.26,
            "qwen-3.5" to 0.26,
            "Doubao-Seed-2.1-Turbo" to 0.2,
            "Doubao-Seed-2.1-Pro" to 0.8,
            // doubao-seed-2.2-turbo 上游未下发倍率（rate=null），不臆造
            "deepseek-v4.1-flash-1214" to 0.06,
            "glm-5.4" to 0.78,
            "glm-5.3-flash" to 0.08,
            "glm-5.3-flashx" to 0.31,
            "glm-5.3" to 0.78,
            "minimax-m4-highspeed" to 0.75,
            "minimax-m4" to 0.37,
            "deepseek-v4.1-flash" to 0.06,
            "DeepSeek-V4-Pro-Official" to 0.36,
            "kimi-k3.1-pro-highspeed" to 1.91,
            "kimi-k3.1-pro" to 1.2,
            "kimi-k3" to 1.83,
            "mimo-v2.6-flash" to 0.06,
            "mimo-v2.6-pro" to 0.15,
            "minimax-m3.1-flash" to 0.09,
            "minimax-m3" to 0.26,
            "step-5-preview" to 0.61,
            "qwen4-max" to 0.69,
            "qwen3.8-flash" to 0.08,
            "qwen3.8-max" to 1.5,
            "deepseek-V3.1" to 0.5,
            "glm-4.7" to 0.38,
            "multimodal_image_kimi-k2.5" to 0.75,
        ),
        // 显示名用上游 `display_config.display_name`
        modelNames = mapOf(
            "Doubao-Seed-Code" to "Seed-Code",
            "Doubao-Seed-2.0-Code" to "Doubao-Seed-2.0-Code",
            "glm-5.1" to "GLM-5.1",
            "glm-5v-turbo" to "GLM-5V-Turbo",
            "glm-5" to "GLM-5",
            "DeepSeek-V4-Flash" to "DeepSeek-V4-Flash",
            "DeepSeek-V4-Pro" to "DeepSeek-V4-Pro",
            "kimi-k2.6" to "Kimi-K2.6",
            "kimi-k2.5" to "Kimi-K2.5",
            "minimax-m2.7" to "MiniMax-M2.7",
            "qwen-3.6-plus" to "Qwen3.6-Plus",
            "qwen-3.5" to "Qwen3.5-Plus",
            "Doubao-Seed-2.1-Turbo" to "Seed-2.1-Turbo",
            "Doubao-Seed-2.1-Pro" to "Seed-2.1-Pro-0915",
            "doubao-seed-2.2-turbo" to "Doubao-Seed-2.2-Turbo",
            "deepseek-v4.1-flash-1214" to "DeepSeek-V4.1-Flash-1214",
            "glm-5.4" to "GLM-5.4",
            "glm-5.3-flash" to "GLM-5.3-Flash",
            "glm-5.3-flashx" to "GLM-5.3-FlashX",
            "glm-5.3" to "GLM-5.3",
            "minimax-m4-highspeed" to "MiniMax-M4-Highspeed",
            "minimax-m4" to "MiniMax-M4",
            "deepseek-v4.1-flash" to "DeepSeek-V4.1-Flash",
            "DeepSeek-V4-Pro-Official" to "DeepSeek-V4-Pro",
            "kimi-k3.1-pro-highspeed" to "Kimi-K3.1-Pro-Highspeed",
            "kimi-k3.1-pro" to "Kimi-K3.1-Pro",
            "kimi-k3.2-flash" to "Kimi-K3.2-Flash",
            "kimi-k3" to "Kimi-K3",
            "mimo-v2.6-flash" to "MiMo-V2.6-Flash",
            "mimo-v2.6-pro" to "MiMo-V2.6-Pro",
            "minimax-m3.1-flash" to "MiniMax-M3.1-Flash",
            "minimax-m3" to "MiniMax-M3",
            "step-5-preview" to "Step-5",
            "qwen4-max" to "Qwen4-Max",
            "qwen3.8-flash" to "Qwen3.8-Flash",
            "qwen3.8-max" to "Qwen3.8-Max",
            "doubao-2.0-mini" to "doubao-2.0-mini",
            "deepseek-V3.1" to "DeepSeek-V3.1-Terminus",
            "code-review-judge" to "DeepSeek-V3.1-Terminus",
            "glm-4.7" to "GLM-4.7",
            "multimodal_image_kimi-k2.5" to "Kimi-K2.5",
        ),
        // 上游 `display_config.multimodal = true` 的模型（逐条实测抄录）
        visionModels = setOf(
            "Doubao-Seed-Code", "Doubao-Seed-2.0-Code", "glm-5v-turbo", "kimi-k2.6",
            "kimi-k2.5", "qwen-3.6-plus", "qwen-3.5", "Doubao-Seed-2.1-Turbo", "doubao-seed-2.2-turbo",
            "Doubao-Seed-2.1-Pro", "deepseek-v4.1-flash-1214", "glm-5.4", "glm-5.3-flash",
            "glm-5.3-flashx", "minimax-m4-highspeed", "minimax-m4", "deepseek-v4.1-flash",
            "kimi-k3.2-flash", "kimi-k3.1-pro-highspeed", "kimi-k3.1-pro", "kimi-k3",
            "mimo-v2.6-flash",
            "mimo-v2.6-pro", "minimax-m3.1-flash", "minimax-m3", "step-5-preview",
            "qwen4-max", "qwen3.8-flash", "qwen3.8-max", "multimodal_image_kimi-k2.5",
        ),
        // ⚠️ TRAE 的档位取值**不是** low/medium/high，而是
        // light / high / extra_high —— 上游 `reasoning_effort_config.options`。
        // 直接照抄通用三档会得到一个上游不认的值，请求被静默降级。
        efforts = listOf("light", "high", "extra_high"),
        effortWire = EffortWire.REASONING_EFFORT,
        // 逐模型来自上游 `reasoning_effort_config`（support_thinking ≠ false 且 options 非空）；
        // 没列进来的就是没有可选档位，界面上不该给滑块。
        modelEffortLists = mapOf(
            "Doubao-Seed-Code" to listOf("light", "high"),
            "doubao-seed-2.2-turbo" to listOf("light", "high"),
            "Doubao-Seed-2.1-Turbo" to listOf("light", "high"),
            "deepseek-v4.1-flash-1214" to listOf("light", "high", "extra_high"),
            "glm-5.4" to listOf("light", "high", "extra_high"),
            "glm-5.3-flash" to listOf("light", "high", "extra_high"),
            "glm-5.3-flashx" to listOf("light", "high", "extra_high"),
            "glm-5.3" to listOf("light", "high", "extra_high"),
            "minimax-m4-highspeed" to listOf("light", "high", "extra_high"),
            "minimax-m4" to listOf("light", "high", "extra_high"),
            "deepseek-v4.1-flash" to listOf("light", "high", "extra_high"),
            "DeepSeek-V4-Pro-Official" to listOf("light", "high", "extra_high"),
            "kimi-k3.1-pro-highspeed" to listOf("light", "high", "extra_high"),
            "kimi-k3.1-pro" to listOf("light", "high", "extra_high"),
            "kimi-k3" to listOf("light", "high", "extra_high"),
            "kimi-k3.2-flash" to listOf("light", "high", "extra_high"),
            "minimax-m3.1-flash" to listOf("light", "high", "extra_high"),
            "step-5-preview" to listOf("light", "high"),
            "qwen4-max" to listOf("light", "high", "extra_high"),
            "qwen3.8-flash" to listOf("light", "high", "extra_high"),
            "qwen3.8-max" to listOf("light", "high", "extra_high"),
        ),
        // 有档位的模型补上数量徽章（沿用 modelEfforts 给列表用）
        modelEfforts = mapOf(
            "Doubao-Seed-Code" to 2, "Doubao-Seed-2.1-Turbo" to 2,
            "doubao-seed-2.2-turbo" to 2,
            "deepseek-v4.1-flash-1214" to 3, "glm-5.4" to 3, "glm-5.3-flash" to 3,
            "glm-5.3-flashx" to 3, "glm-5.3" to 3, "minimax-m4-highspeed" to 3,
            "minimax-m4" to 3, "deepseek-v4.1-flash" to 3, "DeepSeek-V4-Pro-Official" to 3,
            "kimi-k3.1-pro-highspeed" to 3, "kimi-k3.1-pro" to 3, "kimi-k3" to 3,
            "kimi-k3.2-flash" to 3,
            "minimax-m3.1-flash" to 3, "step-5-preview" to 2, "qwen4-max" to 3,
            "qwen3.8-flash" to 3, "qwen3.8-max" to 3,
        ),
        // 【14.6 对齐 OFM 3.1.5】逐模型的真实上游通道（远端目录 `function` 字段）。
        // OFM 的 `channelFor` 取该模型的 `function`，发错通道上游回 `code=4001 param is invalid`。
        // 之前只特判了 3 个、其余全发 solo_work_lite —— 而大多数模型实际在 solo_agent。
        modelChannels = mapOf(
            "Doubao-Seed-Code" to "solo_agent",
            "Doubao-Seed-2.0-Code" to "solo_coder",
            "glm-5.1" to "solo_coder",
            "glm-5v-turbo" to "solo_coder",
            "glm-5" to "solo_coder",
            "DeepSeek-V4-Flash" to "solo_coder",
            "DeepSeek-V4-Pro" to "solo_coder",
            "kimi-k2.6" to "solo_coder",
            "kimi-k2.5" to "solo_coder",
            "minimax-m2.7" to "solo_coder",
            "qwen-3.6-plus" to "solo_coder",
            "qwen-3.5" to "solo_coder",
            "doubao-seed-2.2-turbo" to "chat_v3",
            "Doubao-Seed-2.1-Turbo" to "solo_agent",
            "deepseek-v4.1-flash-1214" to "chat_v3",
            "glm-5.4" to "solo_agent",
            "glm-5.3-flash" to "solo_agent",
            "glm-5.3-flashx" to "solo_agent",
            "glm-5.3" to "solo_agent",
            "minimax-m4-highspeed" to "solo_agent",
            "minimax-m4" to "solo_agent",
            "deepseek-v4.1-flash" to "solo_agent",
            "DeepSeek-V4-Pro-Official" to "solo_agent",
            "kimi-k3.1-pro-highspeed" to "solo_agent",
            "kimi-k3.1-pro" to "solo_agent",
            "kimi-k3" to "solo_agent",
            "kimi-k3.2-flash" to "solo_agent",
            "mimo-v2.6-flash" to "solo_work_lite",
            "mimo-v2.6-pro" to "solo_work_lite",
            "minimax-m3.1-flash" to "solo_agent",
            "minimax-m3" to "solo_work_lite",
            "step-5-preview" to "solo_agent",
            "qwen4-max" to "solo_agent",
            "qwen3.8-flash" to "solo_agent",
            "qwen3.8-max" to "solo_agent",
            "Doubao-Seed-2.1-Pro" to "builder_v3",
            "doubao-2.0-mini" to "git_ai",
            "deepseek-V3.1" to "code_reviewer",
            "code-review-judge" to "code_reviewer",
            "glm-4.7" to "code_review_summary",
            "multimodal_image_kimi-k2.5" to "multimodal",
        ),
        // 【14.7.2 对齐 OFM 3.2.6】raw chat 路由表：模型 id → model_name（`*__dev`）。
        // 远端 `model_detail_list` 里 `__dev` 那条的 `model_name`；不在表里的两个模型
        // （doubao-2.0-mini、multimodal_image_kimi-k2.5）继续走旧 SOLO 端点。
        modelRawNames = mapOf(
            "Doubao-Seed-Code" to "Doubao-Seed-Code__dev",
            "Doubao-Seed-2.0-Code" to "Doubao-Seed-2.0-Code__dev",
            "glm-5.1" to "glm-5.1__dev",
            "glm-5v-turbo" to "glm-5v-turbo__dev",
            "glm-5" to "glm-5__dev",
            "DeepSeek-V4-Flash" to "DeepSeek-V4-Flash__dev",
            "DeepSeek-V4-Pro" to "DeepSeek-V4-Pro__dev",
            "kimi-k2.6" to "kimi-k2.6__dev",
            "kimi-k2.5" to "kimi-k2.5__dev",
            "minimax-m2.7" to "minimax-m2.7__dev",
            "qwen-3.6-plus" to "qwen-3.6-plus__dev",
            "qwen-3.5" to "qwen-3.5__dev",
            "doubao-seed-2.2-turbo" to "doubao-seed-2.2-turbo__dev",
            "Doubao-Seed-2.1-Turbo" to "Doubao-Seed-2.1-Turbo__dev",
            "deepseek-v4.1-flash-1214" to "deepseek-v4.1-flash-1214__dev",
            "kimi-k3.2-flash" to "kimi-k3.2-flash__dev",
            "glm-5.4" to "glm-5.4__dev",
            "glm-5.3-flash" to "glm-5.3-flash__dev",
            "glm-5.3-flashx" to "glm-5.3-flashx__dev",
            "glm-5.3" to "glm-5.3__dev",
            "minimax-m4-highspeed" to "minimax-m4-highspeed__dev",
            "minimax-m4" to "minimax-m4__dev",
            "deepseek-v4.1-flash" to "deepseek-v4.1-flash__dev",
            "DeepSeek-V4-Pro-Official" to "DeepSeek-V4-Pro-Official__dev",
            "kimi-k3.1-pro-highspeed" to "kimi-k3.1-pro-highspeed__dev",
            "kimi-k3.1-pro" to "kimi-k3.1-pro__dev",
            "kimi-k3" to "kimi-k3__dev",
            "mimo-v2.6-flash" to "mimo-v2.6-flash__dev",
            "mimo-v2.6-pro" to "mimo-v2.6-pro__dev",
            "minimax-m3.1-flash" to "minimax-m3.1-flash__dev",
            "minimax-m3" to "minimax-m3__dev",
            "step-5-preview" to "step-5-preview__dev",
            "qwen4-max" to "qwen4-max__dev",
            "qwen3.8-flash" to "qwen3.8-flash__dev",
            "qwen3.8-max" to "qwen3.8-max__dev",
            "Doubao-Seed-2.1-Pro" to "Doubao-Seed-2.1-Pro__dev",
            "deepseek-V3.1" to "deepseek-V3.1__dev",
            "code-review-judge" to "deepseek-V3.1__dev",
            "glm-4.7" to "glm-4.7__dev",
        ),
        // 【14.7.2】逐模型输出上限（远端 `model_detail_list[].max_tokens`；缺省 32000）
        modelMaxOutputs = mapOf(
            "Doubao-Seed-2.0-Code" to 16000,
            "deepseek-v4.1-flash-1214" to 16000,
            "Doubao-Seed-2.1-Pro" to 16000,
            "doubao-2.0-mini" to 4096,
            "deepseek-V3.1" to 8192,
            "code-review-judge" to 16000,
            "glm-4.7" to 16000,
        ),
    )

    val ZCODE = ChannelSpec(
        id = "zcode",
        displayName = "ZCode",
        vendor = "智谱 AI",
        // 早先判成 EMBEDDED_WEB 是错的：OFM 里 ZCode 走纯 HTTP 的 CLI OAuth，
        // 初始化拿授权页 → 浏览器登录 → 轮询取 JWT，全程不碰验证码。
        loginKind = LoginKind.BROWSER,
        wire = WireFormat.ANTHROPIC,
        tier = ChannelTier.MEDIUM,
        // 推理走 zcode-plan 专用路径，不是标准的 /v1/messages。
        // 以前这里留空，拼出来的就是 "/v1/messages" 这种无效地址。
        baseUrl = "https://zcode.z.ai/api/v1/zcode-plan",
        authUrl = "https://z.ai",
        // 【13.4 对齐 OFM】补上 GLM-5.4。
        //
        // OFM 的 CHANNEL_MODELS.start-plan 是
        // ["glm-5.4", "glm-5.3-flash", "glm-5.2", "glm-5-turbo"]，
        // 但 coding-plan 只认官方白名单里的 ["glm-5.3", "glm-5.3-flash"]。
        //
        // 这里两组合并去重 —— start-plan 与 coding-plan 是**两条独立通道**，
        // 各自用不同的 Authorization（见 buildChannelRequest），
        // 所以并集才是用户实际能选到的全部。
        models = listOf("GLM-5.4", "GLM-5.3-Flash", "GLM-5.3", "GLM-5.2", "GLM-5-Turbo"),
        supportsCheckin = false,
        supportsRefresh = false,
        note = "CLI OAuth 登录，GLM-5.3 系列",
        sourceUrl = "https://z.ai",
        // 上游 client/configs 的 builtinModels：1M 上下文
        defaultContext = 1_000_000,
        // 领取端点强制要验证码，自动签到必然失败，如实标注
        checkinKind = CheckinKind.CAPTCHA,
    )

    val CODEBUDDY = ChannelSpec(
        id = "codebuddy",
        displayName = "CodeBuddy",
        vendor = "腾讯云",
        loginKind = LoginKind.BROWSER,
        wire = WireFormat.OPENAI_CHAT,
        // 【13.4】风险等级从 MEDIUM 提到 EXTREME —— 这是**如实标注**。
        //
        // our-free-model 明确移除了这个渠道（连同 WorkBuddy 国内/国际版），
        // 理由写在它的 `magpie-policy.js` 里：
        //
        //   「服务它们的社区插件会把请求**伪装成 WorkBuddy 自己的桌面客户端**，
        //     这是本项目不承担的风险。」
        //
        // 我们这里保留渠道（用户可能已经在用），但有两个前提：
        //  ① 风险要摆在明面上 —— EXTREME 档在 UI 上会带警示色
        //  ② 推理地址不写死 —— 登录时由 `auth/token` 下发 `domain`，
        //     见 ChannelChat 的三级回落。以前 baseUrl 是空串，
        //     登录能成、一发消息就失败，且错误指向不了根因。
        tier = ChannelTier.EXTREME,
        baseUrl = "",
        authUrl = "https://www.codebuddy.cn/home/",
        models = listOf(
            "auto", "default",
            "glm-5.3", "glm-5.3-flash", "glm-5.3-flashx",
            "glm-5.2", "glm-5.1", "glm-5v-turbo",
            "hy3", "hy4", "hy4free",
            "minimax-m3", "kimi-k3", "kimi-k3.1-pro-highspeed",
            "kimi-k2.8-preview", "kimi-k2.7", "kimi-k2.6",
            "deepseek-v4.1-flash", "deepseek-v4-flash", "deepseek-v4-pro",
            "space-bunny",
        ),
        supportsCheckin = false,
        supportsRefresh = true,
        note = "腾讯云代码助手。⚠ 高风险：其社区实现会伪装成官方桌面客户端签名，" +
            "our-free-model 因此已移除该渠道。此处保留但请自行评估。",
        sourceUrl = "https://www.codebuddy.cn",
        defaultContext = 128_000,
        checkinKind = CheckinKind.SILENT,
    )

    // ---------------- 13.1 新增：对齐 dsh-free-model 的渠道 ----------------

    /**
     * OfficeAce（华为云 AgentArts）
     *
     * 对齐 dsh-free-model 3.4.0 的 `officeace-product.ts`。
     *
     * 它是这批新渠道里**最容易接的**：走标准 OpenAI 协议
     * （`/v2/chat/completions` + `/v2/models`），不像 Accio / WorkBuddy
     * 那样要自己一套 OAuth 和设备指纹。
     *
     * 模型窗口都很充裕（GLM-5.3 到了 1M），适合长文档处理 ——
     * 正好和这一版的文档读写能力互补。
     */
    val OFFICEACE = ChannelSpec(
        id = "officeace",
        displayName = "OfficeAce",
        vendor = "华为云 AgentArts",
        loginKind = LoginKind.BROWSER,
        wire = WireFormat.OPENAI_CHAT,
        tier = ChannelTier.HIGH,
        baseUrl = "https://officeace.cn-southwest-2.huaweicloud-agentarts.com",
        authUrl = "https://officeace.cn-southwest-2.huaweicloud-agentarts.com",
        models = listOf(
            "glm-5.3", "glm-5.2", "glm-5.1",
            "deepseek-v4.1-flash", "deepseek-v4-flash",
            "kimi-k2.6",
            "qwen3-32b", "qwen3-30b-a3b",
        ),
        supportsCheckin = false,
        supportsRefresh = true,
        note = "华为云 AgentArts，标准 OpenAI 协议，需 API Key",
        sourceUrl = "https://officeace.cn-southwest-2.huaweicloud-agentarts.com",
        defaultContext = 1_048_576,
        // 上下文逐条对照上游 modelContexts
        modelContexts = mapOf(
            "glm-5.3" to 1_048_576,
            "glm-5.2" to 1_044_480,
            "glm-5.1" to 196_608,
            "deepseek-v4.1-flash" to 1_048_576,
            "deepseek-v4-flash" to 1_044_480,
            "kimi-k2.6" to 262_144,
            "qwen3-32b" to 131_072,
            "qwen3-30b-a3b" to 131_072,
        ),
        // 思考档位：GLM 系支持 low/high/max
        effortWire = EffortWire.REASONING_EFFORT,
        efforts = listOf("low", "high", "max"),
    )

    /**
     * 全部渠道，顺序即界面展示顺序。
     *
     * 排序依据：先可靠、再需组件、最后对抗性。
     * 用户从上往下看，先看到的是「能用」的那批。
     */
    val ALL: List<ChannelSpec> = listOf(
        LOBSTERAI, LOOMY, CLINE, MINIMAX, MINIMAX_INTL, RACCOON,
        QODER, QODER_CN, GEMINI, OFFICEACE,
        TRAE, ZCODE, CODEBUDDY,
    )

    private val BY_ID: Map<String, ChannelSpec> = ALL.associateBy { it.id }

    /** 按 id 查，找不到返回 null（不抛异常，便于容错） */
    fun byId(id: String): ChannelSpec? = BY_ID[id]

    /** 是否是我们支持的渠道 id */
    fun isSupported(id: String): Boolean = BY_ID.containsKey(id)

    /** 按难度分批，供设置页分组展示 */
    fun byTier(tier: ChannelTier): List<ChannelSpec> = ALL.filter { it.tier == tier }

    /** 该渠道映射成 ProviderPreset 时使用的 id 前缀 */
    fun presetIdOf(channelId: String): String = "channel_$channelId"

    /** 从 ProviderPreset 的 id 反解渠道 id，不是渠道则返回 null */
    fun channelIdOf(presetId: String): String? =
        if (presetId.startsWith("channel_")) presetId.removePrefix("channel_") else null

    /** 渠道总数 */
    val count: Int get() = ALL.size

    /** 有签到能力的渠道 */
    val checkinCapable: List<ChannelSpec> get() = ALL.filter { it.supportsCheckin }
}
