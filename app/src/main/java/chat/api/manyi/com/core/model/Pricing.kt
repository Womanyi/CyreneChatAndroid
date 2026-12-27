package chat.api.manyi.com.core.model

/**
 * 计费模型 + 用户可编辑的模型参数覆盖层
 * 价格核对：2026-11-27，单位 元/百万 tokens（CNY）或 $/百万 tokens（USD）
 *
 * 覆盖层说明（清单第 29 项）：
 *  · 内置价格表 [FALLBACK] 只是「出厂参考值」，用户可以在 API 设置里按模型改写价格；
 *  · [install] 把用户覆盖装进来，[rateFor] 优先返回用户的价，没覆盖才回落到内置表；
 *  · 上下文窗口 / 是否支持视觉也挂在这层里，由 [Presets] 在取模型时套用。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
object Pricing {

    /** 上下文窗口的默认值（用户没有单独设置时使用） */
    const val DEFAULT_CONTEXT_WINDOW = 128_000

    /** 「用户没有设置价格」的哨兵值，避免用 0 表示未设置（0 本身是合法价格） */
    const val UNSET_PRICE = -1.0

    /**
     * @param inputMiss 输入未命中缓存单价
     * @param inputHit  输入命中缓存单价
     * @param output    输出单价
     * @param currency  币种：CNY / USD
     * @param hasOffPeak 是否有空闲时段半价（DeepSeek 特有）
     */
    data class Rate(
        val inputMiss: Double,
        val inputHit: Double,
        val output: Double,
        val currency: String = "CNY",
        val hasOffPeak: Boolean = false,
    )

    data class Cost(
        val input: Double = 0.0,
        val output: Double = 0.0,
        val total: Double = 0.0,
        val currency: String = "CNY",
        val estimated: Boolean = false,
    ) {
        fun text(): String {
            val sym = if (currency == "USD") "$" else "¥"
            return "%s%.4f".format(sym, total)
        }
    }

    /**
     * 用户可编辑的单个模型参数。
     *
     * 每个字段都有「未设置」这一态，表示沿用内置预设：
     *  · [contextWindow] 为 null → 用预设的窗口
     *  · [inputPrice] / [outputPrice] 为 [UNSET_PRICE] → 用内置价格表
     *  · [vision] 为 null → 用预设的能力标记
     *
     * 这样用户只改一项时，其余项仍然跟随预设更新，而不是被冻结成旧值。
     *
     * @param contextWindow 上下文窗口（tokens）
     * @param inputPrice    输入价格（每百万 token）
     * @param outputPrice   输出价格（每百万 token）
     * @param vision        是否支持视觉
     */
    data class ModelParams(
        val contextWindow: Int? = null,
        val inputPrice: Double = UNSET_PRICE,
        val outputPrice: Double = UNSET_PRICE,
        val vision: Boolean? = null,
    ) {
        val hasPrice: Boolean get() = inputPrice >= 0.0 || outputPrice >= 0.0

        /** 什么都没覆盖：写回时可以直接删掉这条记录 */
        val isEmpty: Boolean
            get() = contextWindow == null && !hasPrice && vision == null
    }

    /** presetId:modelId -> Rate */
    private val FALLBACK: Map<String, Rate> = mapOf(
        // ---- DeepSeek：空闲时段半价 ----
        "deepseek:deepseek-flash" to Rate(2.0, 0.04, 8.0, "CNY", hasOffPeak = true),
        "deepseek:deepseek-v4-pro" to Rate(9.0, 0.30, 27.0, "CNY", hasOffPeak = true),

        // ---- 小米 MiMo ----
        "mimo:mimo-v2.6-flash" to Rate(1.5, 0.10, 4.0),
        "mimo:mimo-v2.6-pro" to Rate(3.0, 0.025, 6.0),

        // ---- OpenAI (USD) ----
        "openai:gpt-5.1" to Rate(1.25, 0.125, 10.0, "USD"),
        "openai:gpt-5.1-mini" to Rate(0.25, 0.025, 2.0, "USD"),
        "openai:gpt-4.1" to Rate(2.0, 0.50, 8.0, "USD"),
        "openai:o4-mini" to Rate(1.1, 0.275, 4.4, "USD"),

        // ---- Kimi ----
        "kimi:kimi-k3.1-pro" to Rate(4.0, 1.0, 4.0),
        "kimi:kimi-k3.1-pro-highspeed" to Rate(6.0, 1.5, 6.0),
        "kimi:kimi-k3" to Rate(4.0, 1.0, 4.0),

        // ---- 智谱 GLM ----
        "zhipu:glm-5.3" to Rate(8.0, 2.0, 28.0),
        "zhipu:glm-5.3-flash" to Rate(0.8, 0.23, 2.8),
        "zhipu:glm-5.3-flashx" to Rate(7.0, 0.57, 20.0),
        "zhipu:glm-ocr" to Rate(0.2, 0.05, 0.2),

        // ---- 通义千问 ----
        "qwen:qwen4-max" to Rate(2.4, 1.0, 9.6),
        "qwen:qwen3.7-plus" to Rate(0.8, 1.0, 2.0),
        "qwen:qwen3.8-flash" to Rate(0.15, 1.0, 0.6),
        "qwen:qwen3.8-max" to Rate(2.4, 1.0, 9.6),
        "qwen:qwen3.8-omni-flash" to Rate(0.5, 0.5, 2.0),

        // ---- 豆包 Seed 2.0 ----
        "doubao:doubao-seed-2-0-lite-260428" to Rate(0.6, 0.16, 3.6),
        "doubao:doubao-seed-2-0-mini-260428" to Rate(0.2, 0.05, 2.0),

        // ---- 百度 ERNIE ----
        "ernie:ernie-5.1" to Rate(4.0, 1.0, 16.0),
        "ernie:ernie-5.0" to Rate(4.0, 1.0, 16.0),
        "ernie:ernie-x1.1" to Rate(2.0, 0.5, 8.0),

        // ---- MiniMax (USD) ----
        "minimax:MiniMax-M2.1" to Rate(0.30, 0.03, 1.20, "USD"),
        "minimax:MiniMax-M2.1-lightning" to Rate(0.30, 0.03, 2.40, "USD"),

        // ---- 硅基流动 ----
        "siliconflow:deepseek-ai/DeepSeek-V3.2" to Rate(2.0, 0.2, 8.0),

        // ---- 阶跃星辰 ----
        "stepfun:step-3.7-flash" to Rate(1.35, 0.27, 8.1),
        "stepfun:step-1o-turbo-vision" to Rate(2.5, 0.5, 8.0),

        // ---- 腾讯混元 ----
        "tencent:hy3-preview" to Rate(4.0, 1.0, 16.0),
    )

    // ---------------- 用户覆盖层 ----------------

    private val overrides = java.util.concurrent.ConcurrentHashMap<String, ModelParams>()

    private fun keyOf(presetId: String, modelId: String): String = "$presetId:$modelId"

    /** 装配用户覆盖表（由 SettingsStore 在启动与保存后调用） */
    fun install(params: Map<String, ModelParams>) {
        overrides.clear()
        overrides.putAll(params)
    }

    /** 取某个模型的用户覆盖，没有则 null */
    fun paramsOf(presetId: String, modelId: String): ModelParams? =
        overrides[keyOf(presetId, modelId)]

    /** 该预设的默认币种（内置表里没有的模型也要能显示对符号） */
    fun defaultCurrency(presetId: String): String = when (presetId) {
        "openai", "minimax", "openrouter" -> "USD"
        else -> "CNY"
    }

    /**
     * 取价。
     * 优先读用户自定义价，没自定义才回落到内置价格表。
     */
    fun rateFor(presetId: String, modelId: String): Rate? {
        val base = FALLBACK[keyOf(presetId, modelId)]
        val p = overrides[keyOf(presetId, modelId)]

        if (p != null && p.hasPrice) {
            val miss = if (p.inputPrice >= 0.0) p.inputPrice else (base?.inputMiss ?: 0.0)
            val out = if (p.outputPrice >= 0.0) p.outputPrice else (base?.output ?: 0.0)
            // 用户只给了一个输入价时，命中缓存价也按它算，行为可预期
            val hit = if (p.inputPrice >= 0.0) p.inputPrice else (base?.inputHit ?: miss)
            return Rate(
                inputMiss = miss,
                inputHit = hit,
                output = out,
                currency = base?.currency ?: defaultCurrency(presetId),
                hasOffPeak = base?.hasOffPeak ?: false,
            )
        }
        return base
    }

    /** 价格摘要，例如 "¥2/¥8"，没有价格信息时返回空串 */
    fun priceText(presetId: String, modelId: String): String {
        val r = rateFor(presetId, modelId) ?: return ""
        val sym = if (r.currency == "USD") "$" else "¥"
        fun fmt(v: Double): String =
            if (v >= 10) String.format(java.util.Locale.US, "%.0f", v)
            else String.format(java.util.Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
        return "$sym${fmt(r.inputMiss)}/$sym${fmt(r.output)}"
    }

    /**
     * 是否处于高峰时段（仅 DeepSeek 适用）
     * 北京时间 周一至周五 9:00-12:00、14:00-18:00 为高峰，其余半价
     */
    fun isPeakNow(nowMillis: Long = System.currentTimeMillis()): Boolean {
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Shanghai"))
        cal.timeInMillis = nowMillis
        val dow = cal.get(java.util.Calendar.DAY_OF_WEEK)
        if (dow == java.util.Calendar.SATURDAY || dow == java.util.Calendar.SUNDAY) return false
        val h = cal.get(java.util.Calendar.HOUR_OF_DAY)
        return (h in 9..11) || (h in 14..17)
    }

    /**
     * 估算费用
     * @param inputMiss 未命中缓存的输入 token
     * @param inputHit  命中缓存的输入 token
     * @param output    输出 token
     */
    fun estimate(
        presetId: String,
        modelId: String,
        inputMiss: Int,
        inputHit: Int,
        output: Int,
        peak: Boolean = isPeakNow(),
    ): Cost {
        val r = rateFor(presetId, modelId)
            ?: return Cost(currency = defaultCurrency(presetId), estimated = true)

        var miss = r.inputMiss
        var hit = r.inputHit
        var out = r.output

        // DeepSeek 空闲时段半价
        if (r.hasOffPeak && !peak) {
            miss /= 2.0
            hit /= 2.0
            out /= 2.0
        }

        val cin = (inputMiss / 1_000_000.0) * miss + (inputHit / 1_000_000.0) * hit
        val cout = (output / 1_000_000.0) * out
        return Cost(cin, cout, cin + cout, r.currency, estimated = false)
    }
}
