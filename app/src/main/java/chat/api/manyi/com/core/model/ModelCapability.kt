package chat.api.manyi.com.core.model

/**
 * 模型能力标签与自动推断
 *
 * 为什么需要这一层：
 *
 * 之前每个模型的能力是「手写死的两个字段」——`kind`（CHAT/TTS/ASR）和
 * `vision` 布尔值。这带来三个问题：
 *
 *  1. 用户自定义的模型永远 `vision = false`（构造时默认值），
 *     填个 `gpt-4o` 也显示成纯文本；
 *  2. 上游 `/models` 返回的能力信息完全没用上；
 *  3. 选择页只能在一行副标题里拼一句「支持图片」，
 *     生图模型、语音模型、多模态模型混在一起，看不出区别。
 *
 * 现在改成：以「模型 id + 备注」为依据做模式推断，
 * 再与手写值 / 上游返回值合并。自定义模型也能自动认出能力。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */

/** 模型能力标签（用于选择页的徽章与分组） */
enum class ModelCap(
    /** 完整名称，用于详情 */
    val label: String,
    /** 短名称，用于徽章 */
    val badge: String,
) {
    /** 大语言模型（纯文本对话/推理） */
    LLM("大语言", "对话"),
    /** 支持图片输入 */
    VISION("支持图片", "视觉"),
    /** 多模态（图片 + 语音 + 文本输入，通常也能产出图片） */
    MULTIMODAL("多模态", "多模态"),
    /** 语音合成 */
    TTS("语音合成", "语音"),
    /** 语音识别 */
    ASR("语音识别", "识别"),
    /** 图像生成 */
    IMAGE_GEN("图像生成", "生图"),
    /** 向量化 */
    EMBEDDING("向量", "向量"),
}

object ModelCapability {

    // ---------------- 关键词表 ----------------

    /** 显然不是对话模型的后缀/片段 */
    private val TTS_KEYS = listOf(
        "tts", "-voice", "voiceclone", "voicedesign", "speech-synth",
        "audio-speech", "cosyvoice", "sambert", "text-to-speech",
    )
    private val ASR_KEYS = listOf(
        "asr", "whisper", "transcribe", "speech-recognition",
        "sensevoice", "paraformer", "audio-transcribe",
    )
    private val IMAGE_GEN_KEYS = listOf(
        "dall-e", "dall·e", "dalle", "gpt-image", "flux", "stable-diffusion",
        "sd3", "sd-xl", "sdxl", "imagen", "midjourney", "seedream",
        "wanx", "qwen-image", "cogview", "kolors", "playground-v2",
        "-image-", "imagegen", "text-to-image",
    )
    private val EMBED_KEYS = listOf(
        "embed", "embedding", "bge-", "text-embedding", "gte-", "m3e",
    )
    private val VISION_KEYS = listOf(
        "-vl", "vl-", "vision", "multimodal", "omni", "llava", "pixtral",
        "internvl", "mllama", "gpt-4o", "gpt-4.1", "gpt-5", "o3", "o4",
        "gemini", "claude-3", "claude-4", "claude-5", "claude-sonnet",
        "claude-opus", "claude-haiku", "glm-4v", "glm-4.5v", "glm-5v",
        "qwen-vl", "qwen2-vl", "qwen2.5-vl", "qwen3-vl", "-v-", "step-1o",
        "hunyuan-vision", "ernie-vl", "doubao-vision", "seed-vision",
    )
    private val MULTIMODAL_KEYS = listOf(
        "multimodal", "omni", "全模态", "多模态", "any-to-any",
    )

    /**
     * 从模型 id / 备注推断能力集合。
     *
     * @param id   模型 id（小写比较）
     * @param note 备注文字，可选
     * @param visionHint 已有明确信息时传入：true/false 表示确定，null 表示未知
     * @param kindHint  已明确的主类别（内置预设手写的）
     */
    fun infer(
        id: String,
        note: String = "",
        visionHint: Boolean? = null,
        kindHint: ModelKind? = null,
    ): Set<ModelCap> {
        val s = (id + " " + note).lowercase()
        val out = LinkedHashSet<ModelCap>()

        fun has(keys: List<String>) = keys.any { s.contains(it) }

        // 1) 非对话类：先认语音、生图、向量
        when {
            has(TTS_KEYS) -> out.add(ModelCap.TTS)
            has(ASR_KEYS) -> out.add(ModelCap.ASR)
            has(IMAGE_GEN_KEYS) -> out.add(ModelCap.IMAGE_GEN)
            has(EMBED_KEYS) -> out.add(ModelCap.EMBEDDING)
        }

        // 主类别手写值优先于关键词
        when (kindHint) {
            ModelKind.TTS -> { out.clear(); out.add(ModelCap.TTS) }
            ModelKind.ASR -> { out.clear(); out.add(ModelCap.ASR) }
            ModelKind.IMAGE_GEN -> { out.clear(); out.add(ModelCap.IMAGE_GEN) }
            ModelKind.EMBEDDING -> { out.clear(); out.add(ModelCap.EMBEDDING) }
            else -> {}
        }

        // 2) 对话类：判断视觉与多模态
        val isNonChat = out.contains(ModelCap.TTS) || out.contains(ModelCap.ASR) ||
                out.contains(ModelCap.IMAGE_GEN) || out.contains(ModelCap.EMBEDDING)
        if (!isNonChat) {
            val vision = visionHint ?: has(VISION_KEYS) ||
                    has(listOf("支持图片", "图片", "视觉"))
            if (vision) {
                out.add(ModelCap.VISION)
                // 多模态：视觉 + 明确的多模态标记
                if (has(MULTIMODAL_KEYS)) out.add(ModelCap.MULTIMODAL)
            } else {
                out.add(ModelCap.LLM)
            }
            if (out.isEmpty()) out.add(ModelCap.LLM)
        }

        return out
    }

    /**
     * 合并多条来源的能力信息。
     *
     * 优先级：显式设置 > 上游返回 > 推断。
     * 这里收到的 [declared] 已经是「显式或推断」的结果，
     * [upstream] 是上游 /models 可能给出的线索（通常为空）。
     */
    fun merge(declared: Set<ModelCap>, upstream: Set<ModelCap>): Set<ModelCap> {
        if (declared.isNotEmpty()) return declared
        return upstream
    }

    /** 主类别推导：决定模型出现在哪个选择场景里 */
    fun kindOf(caps: Set<ModelCap>, fallback: ModelKind = ModelKind.CHAT): ModelKind = when {
        ModelCap.TTS in caps -> ModelKind.TTS
        ModelCap.ASR in caps -> ModelKind.ASR
        ModelCap.IMAGE_GEN in caps -> ModelKind.IMAGE_GEN
        ModelCap.EMBEDDING in caps -> ModelKind.EMBEDDING
        else -> fallback
    }

    /** 徽章排序：让同一行徽章的相对位置稳定 */
    private val ORDER = listOf(
        ModelCap.MULTIMODAL, ModelCap.VISION, ModelCap.LLM,
        ModelCap.TTS, ModelCap.ASR, ModelCap.IMAGE_GEN, ModelCap.EMBEDDING,
    )

    /** 取用于展示的徽章，按固定顺序 */
    fun badges(caps: Set<ModelCap>): List<ModelCap> =
        ORDER.filter { it in caps }
}
