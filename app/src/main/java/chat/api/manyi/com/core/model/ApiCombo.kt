package chat.api.manyi.com.core.model

/**
 * API 组合配置
 *
 * 允许把「对话 / 联网搜索 / 语音合成」三个角色拆到不同供应商：
 *
 *   对话    → 小米 MiMo · mimo-v2.6-flash
 *   联网搜索 → DeepSeek   · deepseek-flash（用它的 web_search 工具）
 *   语音合成 → 小米 MiMo  · mimo-v2.5-tts
 *
 * 搜索与 TTS 留空表示「沿用对话供应商自身」，
 * 这样只想简单用的人不用配，想混搭的人也能拆开。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
data class ApiCombo(
    /** 对话供应商。空表示跟随设置里当前选中的预设 */
    val chatPresetId: String = "",
    val chatModel: String = "",

    /** 联网搜索供应商。空表示用对话供应商自己的搜索 */
    val searchPresetId: String = "",
    val searchModel: String = "",

    /** 语音合成供应商。空表示用系统 TTS */
    val ttsPresetId: String = "",
    val ttsModel: String = "",
    /** TTS 音色名，各厂商不同 */
    val ttsVoice: String = "",
    /** 语速 0.5 ~ 2.0 */
    val ttsSpeed: Float = 1.0f,
) {
    /** 是否配置了独立的搜索供应商 */
    val hasSearchOverride: Boolean get() = searchPresetId.isNotBlank()

    /** 是否配置了 API 语音合成 */
    val hasTtsOverride: Boolean get() = ttsPresetId.isNotBlank()

    /** 是否为空组合（全都跟随默认） */
    val isBlank: Boolean
        get() = chatPresetId.isBlank() && searchPresetId.isBlank() && ttsPresetId.isBlank()

    companion object {
        val EMPTY = ApiCombo()
    }
}

/**
 * 模型主类别。
 *
 * 用来在模型选择器里区分「这个模型能做什么」，
 * 避免把对话模型误选成语音模型、或把生图模型塞进聊天。
 *
 * 与 [ModelCap] 的关系：这是「主类别」（一个模型只归一类），
 * 而 [ModelCap] 是可叠加的能力标签（一个模型可以同时是视觉 + 多模态）。
 */
enum class ModelKind {
    /** 对话 / 推理 */
    CHAT,
    /** 语音合成 */
    TTS,
    /** 语音识别 */
    ASR,
    /** 图像生成 */
    IMAGE_GEN,
    /** 向量 */
    EMBEDDING,
}
