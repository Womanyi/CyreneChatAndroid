package chat.api.manyi.com.core.auth

/**
 * 渠道模型的显示名美化
 *
 * 上游 id 是给机器看的，直接摆到界面上既难读也难记：
 *
 * ```
 * sn-sensenova-6-8-flash      → SenseNova 6.8 Flash
 * deepseek-v4-1-flash         → DeepSeek V4.1 Flash
 * MiniMax-M3.1-Flash-Preview  → MiniMax M3.1 Flash Preview
 * glm-5.3                     → GLM 5.3
 * ```
 *
 * ## 规则（按顺序）
 *
 * 1. `sn-` 前缀是商汤的命名空间，去掉；但 `sensenova` 要还原成 `SenseNova`
 * 2. 已知厂商缩写保持大写：GLM / Kimi / Qwen / MiniMax / DeepSeek / Doubao
 * 3. 版本号里的 `-` 换成 `.`：`6-8` → `6.8`，`v4-1` → `v4.1`
 * 4. 其余 `-` 换成空格，每个词首字母大写
 *
 * ## 为什么不用一张全覆盖的表
 *
 * 远端目录随时会新增模型，写死表就意味着「新模型显示名是乱的」。
 * 规则能覆盖绝大多数，个别特殊的再由 [ChannelSpec.modelNames] 覆盖。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object ModelNaming {

    /** 需要保持原样大小写的厂商/品牌词（小写 → 正确写法） */
    private val BRANDS = mapOf(
        "deepseek" to "DeepSeek",
        "sensenova" to "SenseNova",
        "minimax" to "MiniMax",
        "glm" to "GLM",
        "kimi" to "Kimi",
        "qwen" to "Qwen",
        "doubao" to "Doubao",
        "hunyuan" to "Hunyuan",
        "ernie" to "ERNIE",
        "spark" to "Spark",
        "mimo" to "MiMo",
        "claude" to "Claude",
        "gemini" to "Gemini",
        "gpt" to "GPT",
        "o1" to "o1",
        "o3" to "o3",
        "trae" to "TRAE",
        "qoder" to "Qoder",
        "zcode" to "ZCode",
        "loomy" to "Loomy",
        "raccoon" to "Raccoon",
        "code" to "Code",
        "flash" to "Flash",
        "pro" to "Pro",
        "plus" to "Plus",
        "max" to "Max",
        "mini" to "Mini",
        "lite" to "Lite",
        "turbo" to "Turbo",
        "preview" to "Preview",
        "highspeed" to "Highspeed",
        "official" to "Official",
        "seed" to "Seed",
        "auto" to "Auto",
        "default" to "Default",
        "vision" to "Vision",
        "air" to "Air",
        "chat" to "Chat",
        "reasoner" to "Reasoner",
        "coder" to "Coder",
        "vl" to "VL",
        "omni" to "Omni",
        "asr" to "ASR",
        "tts" to "TTS",
    )

    /**
     * 把模型 id 变成人读得懂的名字。
     *
     * @param id       上游模型 id
     * @param vendor   厂商名（用于去掉重复前缀，如 `sn-`）
     */
    fun pretty(id: String, vendor: String = ""): String {
        if (id.isBlank()) return id

        var s = id.trim()

        // 1. 去掉 OpenRouter 风格的厂商前缀 `anthropic/claude-...`
        if (s.contains('/')) {
            s = s.substringAfterLast('/')
        }

        // 2. 去掉商汤的 `sn-` 命名空间前缀
        if (s.startsWith("sn-", ignoreCase = true)) {
            s = s.substring(3)
        }

        // 3. 去掉末尾的 `:free` 之类标记（倍率另有字段表达）
        s = s.substringBefore(':')

        // 4. 版本号里的连字符换成点：6-8 → 6.8、v4-1 → v4.1
        //    只处理「数字-数字」且前后不是字母的情况，避免毁掉 kimi-k2.7-code
        s = Regex("(?<=\\d)-(?=\\d)").replace(s, ".")

        // 5. 按 `-` `_` 拆词
        val tokens = s.split('-', '_').filter { it.isNotBlank() }
        if (tokens.isEmpty()) return id

        val sb = StringBuilder()
        tokens.forEachIndexed { idx, raw ->
            val lower = raw.lowercase()
            val token = BRANDS[lower] ?: when {
                // 纯数字：原样
                raw.all { it.isDigit() } -> raw
                // 形如 v4.1 / gpt-5：保留已有的大小写倾向
                raw.first().isDigit() -> raw
                // 其余：首字母大写
                else -> raw.replaceFirstChar { it.uppercase() }
            }
            if (idx > 0) sb.append(' ')
            sb.append(token)
        }
        return sb.toString()
    }

    /**
     * 倍率的展示文本。
     *
     * @return `· x0.78` / `· 免费` / `· x1`；传 null 表示未知 → `· x?`
     */
    fun priceLabel(price: Double?): String {
        if (price == null) return "· x?"
        if (price <= 0.0) return "· 免费"
        // 去掉多余的小数位：1.0 → 1、0.7800 → 0.78
        val text = if (price == price.toLong().toDouble()) {
            price.toLong().toString()
        } else {
            String.format(java.util.Locale.US, "%.2f", price).trimEnd('0').trimEnd('.')
        }
        return "· x$text"
    }

    /**
     * 任意模型的显示名（聊天页 / 选择器 / 底部工具条共用）。
     *
     * 优先级：用户别名 → 渠道给的友好名 → 内置预设定名 → 按规则美化。
     *
     * 内置预设的 id 本身就够干净（`gpt-4.1`、`glm-5.3`），但也有
     * `deepseek-flash` 这种，统一过一遍美化更整齐。
     *
     * @param modelId  模型 id
     * @param presetId 所属预设 id（用于查渠道数据）
     * @param alias    用户改过的名字，空表示没改
     */
    fun resolve(modelId: String, presetId: String = "", alias: String = ""): String {
        if (alias.isNotBlank()) return alias
        if (modelId.isBlank()) return modelId

        // 渠道模型：用渠道给的展示名
        val channelId = Channels.channelIdOf(presetId)
        if (channelId != null) {
            val spec = Channels.byId(channelId)
            if (spec != null) {
                val named = spec.nameOf(modelId)
                if (named.isNotBlank()) return named
                return pretty(modelId, spec.vendor)
            }
        }

        return pretty(modelId)
    }
}
