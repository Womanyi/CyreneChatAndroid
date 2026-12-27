package chat.api.manyi.com.core.store

import android.content.Context
import chat.api.manyi.com.core.model.ApiCombo
import org.json.JSONObject

/**
 * API 组合存储
 *
 * 只有一套全局组合，所有对话共用。
 * 存储为单个 JSON，字段缺省时回落默认值，方便后续加字段。
 *
 * 作者：ManYi（LuLu） · womanyi2023@outlook.com
 */
class ComboStore(context: Context) {

    private val sp = context.getSharedPreferences("cyrene_combo", Context.MODE_PRIVATE)

    /** 读取当前组合 */
    fun load(): ApiCombo {
        val raw = sp.getString("combo", "") ?: ""
        if (raw.isBlank()) return ApiCombo.EMPTY
        return runCatching {
            val o = JSONObject(raw)
            ApiCombo(
                chatPresetId = o.optString("chat_preset", ""),
                chatModel = o.optString("chat_model", ""),
                searchPresetId = o.optString("search_preset", ""),
                searchModel = o.optString("search_model", ""),
                ttsPresetId = o.optString("tts_preset", ""),
                ttsModel = o.optString("tts_model", ""),
                ttsVoice = o.optString("tts_voice", ""),
                ttsSpeed = o.optDouble("tts_speed", 1.0).toFloat(),
            )
        }.getOrDefault(ApiCombo.EMPTY)
    }

    /** 保存组合 */
    fun save(combo: ApiCombo) {
        val o = JSONObject().apply {
            put("chat_preset", combo.chatPresetId)
            put("chat_model", combo.chatModel)
            put("search_preset", combo.searchPresetId)
            put("search_model", combo.searchModel)
            put("tts_preset", combo.ttsPresetId)
            put("tts_model", combo.ttsModel)
            put("tts_voice", combo.ttsVoice)
            put("tts_speed", combo.ttsSpeed.toDouble())
        }
        sp.edit().putString("combo", o.toString()).apply()
    }

    /** 恢复默认（全部跟随当前预设） */
    fun reset() {
        sp.edit().remove("combo").apply()
    }

    /**
     * 组合里是否真的存在跨供应商混搭。
     * 用于设置页显示「已启用组合」之类的副标题。
     */
    fun hasMix(): Boolean {
        val c = load()
        return c.hasSearchOverride || c.hasTtsOverride
    }
}
