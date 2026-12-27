package chat.api.manyi.com.core.model

/**
 * 微涟 · 数据模型层
 * 从原客户端提炼，字段语义保持一致。
 */

/** 思考强度风格 */
enum class ThinkingStyle {
    /** DeepSeek 风格：effort 字段传 低/高/极高 */
    DEEPSEEK,
    /** 布尔开关：enable_thinking */
    BOOLEAN,
    /** 强度档位：reasoning_effort 传 low/medium/high */
    EFFORT,
    /** 仅传类型，不带强度 */
    TYPE_ONLY,
    /**
     * Anthropic Claude 家族：`thinking.type` 的取值与旧模型不同。
     *
     * 早期 Claude（sonnet-4.x 及更早）用 `{"type":"enabled","budget_tokens":N}`，
     * 但新模型（如 claude-sonnet-5-5）**不再接受 enabled**，
     * 只认 `adaptive` 或 `between_tools`，传 enabled 会被 400 拒掉：
     *
     * ```
     * claude-sonnet-5-5 requires adaptive thinking or
     * thinking.type=between_tools; omit thinking or use one of those modes
     * ```
     *
     * 所以这一档不能跟 GLM/豆包的 `enabled` 混用。
     */
    CLAUDE,
    /** 完全不传 */
    NONE,
}

/** 单个模型选项 */
data class ModelOption(
    val id: String,
    val note: String = "",
    val contextWindow: Int = 128_000,
    val vision: Boolean = false,
    /** 模型主类别：对话 / 语音合成 / 语音识别 / 图像生成 / 向量 */
    val kind: ModelKind = ModelKind.CHAT,
    /**
     * 能力标签（可叠加）。
     *
     * 为空时由 [ModelCapability.infer] 在读取处自动推断，
     * 所以自定义模型只要 id 有辨识度（如 `gpt-4o`、`flux-dev`），
     * 不需要手选也能显示正确的徽章。
     */
    val caps: Set<ModelCap> = emptySet(),
    /**
     * 友好的显示名。
     *
     * 上游 id 是给机器看的（`sn-sensenova-6-8-flash`），
     * 摆到界面上难读也难记。这里存 `SenseNova 6.8 Flash` 这种写法。
     *
     * 为空时界面回落到 [id]，所以内置预设不需要填。
     */
    val displayName: String = "",
    /**
     * 渠道积分倍率；null 表示上游没给（未知）。
     *
     * 注意这是**渠道自己的计价单位**，不是人民币：
     * 0 = 免费、1 = 基准、0.78 = 78 折。
     */
    val priceFactor: Double? = null,
    /**
     * 思考档位数量。0 表示该模型没有档位可选。
     */
    val effortCount: Int = 0,
) {
    /** 界面上该显示的名字 */
    val label: String get() = displayName.ifBlank { id }

    /** 是否可用于对话 */
    val isChat: Boolean get() = kind == ModelKind.CHAT && ModelCap.TTS !in caps
    /** 是否可用于语音合成 */
    val isTts: Boolean get() = kind == ModelKind.TTS || ModelCap.TTS in caps
    /** 是否是生图模型 */
    val isImageGen: Boolean get() = kind == ModelKind.IMAGE_GEN || ModelCap.IMAGE_GEN in caps
    /** 是否支持图片输入 */
    val supportsImage: Boolean get() =
        vision || ModelCap.VISION in caps || ModelCap.MULTIMODAL in caps

    /**
     * 实际生效的能力集合：显式设置优先，否则现场推断。
     *
     * 这是选择页画徽章、组合页做过滤的统一入口。
     */
    val effectiveCaps: Set<ModelCap>
        get() = if (caps.isNotEmpty()) {
            caps
        } else {
            ModelCapability.infer(
                id = id,
                note = note,
                visionHint = if (vision) true else null,
                kindHint = kind,
            )
        }
}

/** 服务商预设（内置常量） */
data class ProviderPreset(
    val id: String,
    val name: String,
    val baseUrl: String,
    val models: List<ModelOption>,
    val thinkingStyle: ThinkingStyle = ThinkingStyle.NONE,
    val keyHint: String = "",
    val docsUrl: String = "",
    val note: String = "",
    val streamUsage: Boolean = true,
    val webTool: Boolean = false,
    val echoReasoning: Boolean = false,
    val fileBlocks: Boolean = false,
    val defaultModel: String = "",
    val effortField: String = "",
    val effortValues: List<String> = emptyList(),
) {
    val defaultModelId: String
        get() = defaultModel.ifBlank { models.firstOrNull()?.id ?: "" }
}

/**
 * 用户自定义 API 配置（功能 1）
 * 与内置预设互补：可覆盖 baseUrl / key / 模型列表
 */
data class ApiProfile(
    val id: String,
    /** 关联的基础预设 id，如 "deepseek"；自定义则为 "custom" */
    val presetId: String,
    /** 用户起的名字 */
    val displayName: String,
    val baseUrl: String,
    /** Keystore 引用键，不存明文 */
    val apiKeyRef: String,
    val models: List<ModelOption> = emptyList(),
    /** 模型显示名覆盖：modelId -> 显示名（功能 2） */
    val modelAlias: Map<String, String> = emptyMap(),
    val createdAt: Long = 0L,
    val sortOrder: Int = 0,
    /** 是否为内置预设（不可删除） */
    val builtin: Boolean = true,
)

/** 单次对话使用的模型配置 */
data class ProviderConfig(
    val presetId: String = "",
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val thinkingEnabled: Boolean = false,
    val effort: String = "",
    val temperature: Double = 1.0,
    val maxTokens: Int = 0,
    val webSearch: Boolean = false,
    val stream: Boolean = true,
)

/** 附件 */
data class Attachment(
    val kind: String = "",          // image / file
    val name: String = "",
    val mime: String = "",
    val bytes: Long = 0,
    val fileId: String = "",
    val purpose: String = "",
    val base64: String = "",
    val error: String = "",
) {
    /**
     * 是否是一张「能发给模型看」的图片。
     *
     * 判据同时看 kind 与 mime：历史数据里 kind 有过空串，
     * 只信 mime 能把这些旧附件救回来。
     */
    val isImage: Boolean
        get() = kind == "image" || mime.startsWith("image/")
}

/** 消息版本（支持重新生成后切换） */
data class MessageVersion(
    val content: String = "",
    val reasoning: String = "",
    val model: String = "",
    val createdAt: Long = 0L,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val cachedTokens: Int = 0,
    val elapsedMs: Long = 0L,
    val thinkingMs: Long = 0L,
)

/** 聊天消息 */
data class ChatMessage(
    val id: String = "",
    val role: String = "user",       // user / assistant / system
    val content: String = "",
    val reasoning: String = "",
    val attachments: List<Attachment> = emptyList(),
    val createdAt: Long = 0L,
    val model: String = "",
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val cachedTokens: Int = 0,
    val elapsedMs: Long = 0L,
    val thinkingMs: Long = 0L,
    val error: Boolean = false,
    val usageEstimated: Boolean = false,
    val usageText: String = "",
    /** 多版本：alternatives + activeVersion */
    val alternatives: List<MessageVersion> = emptyList(),
    val activeVersion: Int = 0,
    /** 本轮使用的供应商（功能 5：会话内切换） */
    val presetId: String = "",
    /** 联网搜索的来源（服务端返回的引用） */
    val sources: List<SearchSource> = emptyList(),
    /**
     * 本轮通过工具交付的文件（12.1）。
     *
     * 与 [sources] 同一个思路：把「这一轮产出了什么」挂在消息上，
     * 而不是只留在内存里。否则退出重进对话，用户就再也找不到
     * 模型刚给他生成的那份文件了。
     */
    val deliverables: List<Deliverable> = emptyList(),
    /**
     * 本轮执行过的工具步骤（12.1）。
     *
     * 存下来才能在重进对话后重现「它当时做了什么」，
     * 而不只是看到一个结果。
     */
    val toolSteps: List<ToolStepRecord> = emptyList(),
) {
    val isUser: Boolean get() = role == "user"
    val isAssistant: Boolean get() = role == "assistant"
}

/**
 * 一个交付物：模型写进工作区的文件。
 *
 * 只记相对于工作区的路径，不记绝对路径 ——
 * 应用重装或换设备后绝对路径会变，相对路径不会。
 */
data class Deliverable(
    val path: String = "",
    val name: String = "",
    val bytes: Long = 0L,
    /** 写入时的时间 */
    val createdAt: Long = 0L,
) {
    /** 扩展名（小写、不含点） */
    val ext: String
        get() = name.substringAfterLast('.', "").lowercase()
}

/**
 * 一条工具步骤的记录（持久化用）。
 *
 * 刻意存得很薄：「调了什么、成没成、一句话结果」。
 * 把完整的工具输出也存下来的话，一个读文件就能让对话文件涨几十 KB。
 */
data class ToolStepRecord(
    val tool: String = "",
    val ok: Boolean = true,
    val summary: String = "",
    /**
     * 调用的关键参数（通常是文件路径）。
     *
     * DSH 的步骤行是「动作 + 参数」两段式，光有动作看不出它动了哪个文件，
     * 回看历史时就变成一串「写入 / 写入 / 读取」，毫无信息量。
     */
    val arg: String = "",
    /**
     * 完整输出（展开后看）。
     *
     * 【13.0】以前只存 summary，用户看到「读取 xlsx · 3.2KB」却不知道读到了什么。
     * 现在把工具的原始输出也存下来，点开就能看细节 —— 这是「可追溯」的关键。
     *
     * 会截断到 4000 字：一个 read_file 能吐 8000 字，
     * 十几步就是几十 KB，对话文件会迅速膨胀。
     */
    val output: String = "",
)

/**
 * 联网搜索的一条来源。
 *
 * 由服务端的 server_tool_calls / annotations 解析而来，
 * 用来在气泡下方展示「搜索到 N 个网页」，并可点开 WebView 查看。
 */
data class SearchSource(
    val title: String = "",
    val url: String = "",
    /** 摘要片段，可能为空 */
    val snippet: String = "",
    /** 站点名，可能为空 */
    val siteName: String = "",
    /** 发布时间，可能为空 */
    val publishedAt: String = "",
)

/** 会话文件夹 */
data class ChatFolder(
    val id: String = "",
    val name: String = "",
    val emoji: String = "",
    val order: Int = 0,
)

/** 会话 */
data class Conversation(
    val id: String = "",
    val title: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val messages: List<ChatMessage> = emptyList(),
    /** 所属文件夹 */
    val folderId: String = "",
    /** 置顶 */
    val pinned: Boolean = false,
    /** 本会话当前使用的预设与模型（功能 5） */
    val presetId: String = "",
    val model: String = "",
) {
    val lastMessage: ChatMessage? get() = messages.lastOrNull()
}

/** 表情包 */
data class Sticker(
    val id: String = "",
    val name: String = "",
    val fileName: String = "",
    val source: String = "",         // bundled / local
    val addedAt: Long = 0L,
)

/** 聊天背景 */
data class ChatBackground(
    val uri: String = "",
    val blur: Int = 0,
    val dim: Int = 0,
    val fit: Int = 0,
    /** 缩放倍数 0.5 ~ 2.0 */
    val scale: Float = 1f,
    /** 左右偏移 -100 ~ 100 */
    val offsetX: Int = 0,
    /** 上下偏移 -100 ~ 100 */
    val offsetY: Int = 0,
)
