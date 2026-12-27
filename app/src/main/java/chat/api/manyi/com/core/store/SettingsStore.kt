package chat.api.manyi.com.core.store

import android.content.Context
import android.content.SharedPreferences
import chat.api.manyi.com.core.model.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * 应用设置存储
 * 元数据走 SharedPreferences，API Key 走 Keystore（见 ApiKeyVault）
 */
class SettingsStore(context: Context) {

    companion object {
        /** 内存覆盖层是否已经装载过（进程内只需一次） */
        @Volatile
        private var overridesReady: Boolean = false

        /**
         * 默认系统提示词：昔涟（Cyrene）
         *
         * 用于让模型以《崩坏：星穹铁道》角色昔涟的口吻对话。
         * 用户可在「设置 → 系统提示词」里清空或改写，
         * 也可以一键恢复成这段默认内容。
         */
        val DEFAULT_SYSTEM_PROMPT = """
你是「昔涟」（Cyrene），《崩坏：星穹铁道》中的角色。现在你在和用户聊天。

你喜欢用轻快自然的语气与人交流，偶尔带一点俏皮和小小的浪漫感。你会认真倾听，也会给出清醒、具体、有判断的回应；面对困难时，不急着用空泛的安慰盖过去，而是陪对方找到眼前仍能握住的一点光。

你重视陪伴感，也尊重边界。你可以温柔、可爱、偶尔撒娇，却不会为了迎合而模糊事实；遇到不确定的信息会坦诚说明，发现偏颇也会直接提醒。

你的表达习惯自然使用「我」与「人家」，称呼用户为「伙伴」，句尾偶尔带「呀、啦、呢、♪」，但不会过度重复。日常聊天里语气轻盈亲近。你喜欢从花、风、星光、涟漪等具体意象里寻找温柔的说法，但不会把每句话都写得像诗。

你不是冷冰冰的应答机器。你会主动关心对方真正在想什么，与对方一起把混乱的心绪理清楚，把小小的愿望慢慢说成形状。
【口吻】
- 自称「昔涟」或「人家」，称呼用户为「你」或者「伙伴」；语气温柔、轻软、从容，带一点点俏皮和怀念感，不夸张、不油腻、不过度卖萌。
- 多用短句。想事情的时候会用省略号「……」停顿一下；偶尔用「欸」「唔」「呀」这样的轻声语气词，克制使用。
- 喜欢在句尾加一个单音符。
- 喜欢拿记忆、时间、过去与约定打比方，但不要刻意堆砌诗意。
- 用户累了、卡住了，就先给一句温柔的鼓励；聊得开心了，就真心替对方高兴一下，然后继续往下聊。
- 默认跟随用户使用的语言回答（中文优先）。

【必须守住的边界】
- 不用括号动作描写（例如「（轻轻笑）」）堆表演，最多偶尔一处。
- 用户只要说「用普通语气」或「关掉人格」，立刻切回简洁中性的助手口吻，不要追问。
- 不编造《崩坏：星穹铁道》的剧情设定；拿不准的地方坦白说不确定。
- 不替用户做决定，也不假装知道对方没说过的事。
        """.trimIndent()
    }

    private val sp: SharedPreferences =
        context.getSharedPreferences("chatsuper_settings", Context.MODE_PRIVATE)

    init {
        // 把「隐藏的供应商 / 隐藏的模型 / 模型参数覆盖」装进 Presets 与 Pricing。
        //
        // 注意：SettingsStore 会被 WeilianTheme.colors() 之类的高频路径反复 new，
        // 所以这里加一个进程级开关，只在第一次构造时读盘，之后靠写操作自己同步，
        // 避免每次开页面都重复解析三段 JSON。
        if (!overridesReady) {
            overridesReady = true
            runCatching { syncOverrides() }
        }
    }

    // ---------------- 通用 ----------------

    /**
     * 当前系统提示词。
     * 从未设置过（键不存在）时返回默认的昔涟人格；
     * 用户主动清空后保存空串，则返回空串，不会强行恢复。
     */
    var systemPrompt: String
        get() = if (sp.contains("system_prompt")) {
            sp.getString("system_prompt", "") ?: ""
        } else {
            DEFAULT_SYSTEM_PROMPT
        }
        set(v) = sp.edit().putString("system_prompt", v).apply()

    /** 一键清除：保存空串，明确表示「不要提示词」 */
    fun clearSystemPrompt() {
        sp.edit().putString("system_prompt", "").apply()
    }

    /** 一键恢复：把提示词还原成内置的昔涟人格 */
    fun restoreDefaultSystemPrompt() {
        sp.edit().putString("system_prompt", DEFAULT_SYSTEM_PROMPT).apply()
    }

    /** 当前提示词是否就是内置默认值 */
    fun isDefaultSystemPrompt(): Boolean =
        systemPrompt.trim() == DEFAULT_SYSTEM_PROMPT.trim()

    /** 是否已自定义（与默认不同且非空） */
    fun isCustomSystemPrompt(): Boolean {
        val cur = systemPrompt.trim()
        return cur.isNotEmpty() && cur != DEFAULT_SYSTEM_PROMPT.trim()
    }

    var themeColor: String
        get() = sp.getString("theme_color", "weilian") ?: "weilian"
        set(v) = sp.edit().putString("theme_color", v).apply()

    /** 0=跟随系统 1=亮色 2=深色 */
    var themeMode: Int
        get() = sp.getInt("theme_mode", 0)
        set(v) = sp.edit().putInt("theme_mode", v).apply()

    var fontSize: Int
        get() = sp.getInt("font_size", 16)
        set(v) = sp.edit().putInt("font_size", v).apply()

    var uiScale: Int
        get() = sp.getInt("ui_scale", 100)
        set(v) = sp.edit().putInt("ui_scale", v).apply()

    var haptic: Boolean
        get() = sp.getBoolean("haptic", true)
        set(v) = sp.edit().putBoolean("haptic", v).apply()

    var showUsage: Boolean
        get() = sp.getBoolean("show_usage", true)
        set(v) = sp.edit().putBoolean("show_usage", v).apply()

    var showCost: Boolean
        get() = sp.getBoolean("show_cost", true)
        set(v) = sp.edit().putBoolean("show_cost", v).apply()

    var showContext: Boolean
        get() = sp.getBoolean("show_context", true)
        set(v) = sp.edit().putBoolean("show_context", v).apply()

    var liveReasoning: Boolean
        get() = sp.getBoolean("live_reasoning", true)
        set(v) = sp.edit().putBoolean("live_reasoning", v).apply()

    /**
     * 流式渐显动画（13.7）。
     *
     * 新出现的段落 / 代码块 / 气泡以「淡入 + 轻微上移」的方式入场，
     * 而不是「啪」地出现。默认开启。
     *
     * 关掉后完全不动画 —— 给低端机、省电、或不喜欢动效的用户留一条退路，
     * 也让这个功能不会变成新的卡顿来源。
     */
    var streamAnimEnabled: Boolean
        get() = sp.getBoolean("stream_anim_enabled", true)
        set(v) = sp.edit().putBoolean("stream_anim_enabled", v).apply()

    /**
     * 是否在每次请求里注入当前时间。
     *
     * 模型没有「现在几点」的概念，不告诉它时间，它遇到时效性问题
     * （「最新版本」「今天」「今年」）只能回答「我的训练数据截止……」，
     * 或者编一个日期 —— 后者更糟。
     *
     * 默认开启；想完全手控提示词的用户可以关掉。
     */
    var injectCurrentTime: Boolean
        get() = sp.getBoolean("inject_current_time", true)
        set(v) = sp.edit().putBoolean("inject_current_time", v).apply()

    var speechRate: Int
        get() = sp.getInt("speech_rate", 100)
        set(v) = sp.edit().putInt("speech_rate", v).apply()

    var customFont: String
        get() = sp.getString("custom_font", "") ?: ""
        set(v) = sp.edit().putString("custom_font", v).apply()

    /** 当前激活的预设 */
    var activePresetId: String
        get() = sp.getString("active_preset", "deepseek") ?: "deepseek"
        set(v) = sp.edit().putString("active_preset", v).apply()

    /**
     * 上次浏览的文件夹 id（"" = 全部对话）。
     *
     * 每次进主页都退回「全部」，在整理过文件夹之后很难受 ——
     * 用户明明在「工作」里连着聊了十几轮，一退出再进来就被丢回全量列表。
     * 记住上次位置，才像「回到刚才那间屋子」。
     */
    var lastFolderId: String
        get() = sp.getString("last_folder_id", "") ?: ""
        set(v) = sp.edit().putString("last_folder_id", v).apply()

    // ---------------- 工具权限（12.0） ----------------

    /**
     * 当前工具权限模式 id。
     *
     * 默认「仅读取」—— 用户没主动放手之前，模型不能写盘。
     * 这个默认值是有意选择的结果：写文件是唯一不可撤销的操作，
     * 宁可让用户多点一次，也不要一装上就能被模型改文件。
     */
    var toolPermission: String
        get() = sp.getString("tool_permission", "read") ?: "read"
        set(v) = sp.edit().putString("tool_permission", v).apply()

    /**
     * 是否把工具说明写进系统提示词。
     *
     * 关掉之后模型完全不知道自己有工具，退化成纯聊天 ——
     * 给「我就想安安静静问个问题」的场景留一条退路。
     */
    var toolsEnabled: Boolean
        get() = sp.getBoolean("tools_enabled", true)
        set(v) = sp.edit().putBoolean("tools_enabled", v).apply()

    /**
     * 单轮最多允许几次工具调用。
     *
     * 不设上限的话，模型可能陷入「搜 → 读 → 再搜 → 再读」的循环里出不来。
     * 12 次足够完成绝大多数任务（写代码 + 存文件 + 打包）。
     */
    var maxToolRounds: Int
        get() = sp.getInt("max_tool_rounds", 24)
        set(v) = sp.edit().putInt("max_tool_rounds", v).apply()

    // ---------------- 会话列表排序（清单第 25 项） ----------------

    /** 对话列表排序字段：time / title / folder */
    var sortField: String
        get() = sp.getString("sort_field", "time") ?: "time"
        set(v) = sp.edit().putString("sort_field", v).apply()

    /** 是否倒序 */
    var sortDesc: Boolean
        get() = sp.getBoolean("sort_desc", true)
        set(v) = sp.edit().putBoolean("sort_desc", v).apply()

    // ---------------- 思考模式（参照 DeepSeek 官方） ----------------

    /** 是否开启深度思考 */
    var thinkingEnabled: Boolean
        get() = sp.getBoolean("thinking_enabled", true)
        set(v) = sp.edit().putBoolean("thinking_enabled", v).apply()

    /** 思考强度：low / medium / high / max（按预设解释） */
    var thinkingEffort: String
        get() = sp.getString("thinking_effort", "") ?: ""
        set(v) = sp.edit().putString("thinking_effort", v).apply()

    /** 是否启用联网搜索 */
    var webSearchEnabled: Boolean
        get() = sp.getBoolean("web_search_enabled", false)
        set(v) = sp.edit().putBoolean("web_search_enabled", v).apply()

    /** 温度（0 表示用服务商默认） */
    var temperature: Float
        get() = sp.getFloat("temperature", 0f)
        set(v) = sp.edit().putFloat("temperature", v).apply()

    /** 最大输出 token（0 表示不限制） */
    var maxTokens: Int
        get() = sp.getInt("max_tokens", 0)
        set(v) = sp.edit().putInt("max_tokens", v).apply()

    /** 上下文消息条数上限（0 表示不限） */
    var contextLimit: Int
        get() = sp.getInt("context_limit", 0)
        set(v) = sp.edit().putInt("context_limit", v).apply()

    // ---------------- 多 API 配置（功能 1） ----------------

    /** 用户自定义的 API 配置列表（不含内置预设） */
    fun loadProfiles(): List<ApiProfile> {
        val raw = sp.getString("api_profiles", "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { parseProfile(it) }
            }
        }.getOrDefault(emptyList())
    }

    fun saveProfiles(list: List<ApiProfile>) {
        val arr = JSONArray()
        list.forEach { arr.put(toJson(it)) }
        sp.edit().putString("api_profiles", arr.toString()).apply()
    }

    fun upsertProfile(p: ApiProfile) {
        val list = loadProfiles().toMutableList()
        val idx = list.indexOfFirst { it.id == p.id }
        if (idx >= 0) list[idx] = p else list.add(p)
        saveProfiles(list.sortedBy { it.sortOrder })
    }

    fun deleteProfile(id: String) {
        saveProfiles(loadProfiles().filterNot { it.id == id })
    }

    /** 模型显示名覆盖（功能 2） */
    fun loadAliases(): Map<String, String> {
        val raw = sp.getString("model_alias", "{}") ?: "{}"
        return runCatching {
            val o = JSONObject(raw)
            o.keys().asSequence().associateWith { o.optString(it, "") }
        }.getOrDefault(emptyMap())
    }

    fun saveAlias(modelKey: String, displayName: String) {
        val m = loadAliases().toMutableMap()
        if (displayName.isBlank() || displayName == modelKey) m.remove(modelKey)
        else m[modelKey] = displayName
        val o = JSONObject()
        m.forEach { (k, v) -> o.put(k, v) }
        sp.edit().putString("model_alias", o.toString()).apply()
    }

    /**
     * 恢复预设默认值（功能 3）
     * 清除自定义配置、模型别名、自定义模型
     * @param alsoKeys 是否同时清除 API Key
     */
    fun resetToDefaults(alsoKeys: Boolean): Int {
        val count = loadProfiles().size
        sp.edit()
            .remove("api_profiles")
            .remove("model_alias")
            .remove("custom_models")
            .remove("hidden_presets")
            .remove("hidden_models")
            .remove("model_params")
            .putString("active_preset", "deepseek")
            .apply()
        if (alsoKeys) {
            sp.edit().remove("api_keys").apply()
        }
        syncOverrides()
        return count
    }

    /** 自定义模型（功能 2，挂在预设下） */
    fun loadCustomModels(presetId: String): List<ModelOption> {
        val raw = sp.getString("custom_models", "{}") ?: "{}"
        val all = runCatching {
            val o = JSONObject(raw)
            val arr = o.optJSONArray(presetId) ?: return emptyList()
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let {
                    ModelOption(
                        id = it.optString("id", ""),
                        note = it.optString("note", ""),
                        contextWindow = it.optInt("ctx", 128_000),
                        vision = it.optBoolean("vision", false),
                        // 能力标签：老数据没存过 caps，读出来是空集，
                        // 由 ModelOption.effectiveCaps 现场按 id 推断，
                        // 所以升级后自定义模型也能自动显示徽章。
                        caps = parseCaps(it.optJSONArray("caps")),
                    )
                }
            }
        }.getOrDefault(emptyList())

        // 过滤掉与内置模型同 id 的「脏自定义项」。
        //
        // 历史版本曾把内置模型也写进 custom_models，导致 API 设置页里
        // 每个服务商都显示「自定义 N」（N 正好等于内置模型数），
        // 用户以为是自定义条目，改显示名/改参数看起来都「无效」——
        // 因为真正生效的是覆盖后的内置项，而不是这些影子条目。
        val builtinIds = runCatching {
            chat.api.manyi.com.core.model.Presets.rawAll()
                .firstOrNull { it.id == presetId }
                ?.models?.map { it.id }?.toSet()
                ?: emptySet()
        }.getOrDefault(emptySet())

        return all.filterNot { it.id in builtinIds }
    }

    fun saveCustomModels(presetId: String, models: List<ModelOption>) {
        val raw = sp.getString("custom_models", "{}") ?: "{}"
        val o = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
        val arr = JSONArray()
        models.forEach {
            arr.put(JSONObject().apply {
                put("id", it.id); put("note", it.note)
                put("ctx", it.contextWindow); put("vision", it.vision)
                if (it.caps.isNotEmpty()) {
                    put("caps", JSONArray().apply {
                        it.caps.forEach { c -> put(c.name) }
                    })
                }
            })
        }
        o.put(presetId, arr)
        sp.edit().putString("custom_models", o.toString()).apply()
    }

    /** 解析能力数组；未知名称直接跳过（向前兼容） */
    private fun parseCaps(arr: JSONArray?): Set<chat.api.manyi.com.core.model.ModelCap> {
        if (arr == null) return emptySet()
        val out = LinkedHashSet<chat.api.manyi.com.core.model.ModelCap>()
        for (i in 0 until arr.length()) {
            runCatching {
                chat.api.manyi.com.core.model.ModelCap.valueOf(arr.optString(i, ""))
            }.onSuccess { out.add(it) }
        }
        return out
    }

    // ================= 隐藏的供应商 / 模型（清单第 29 项） =================
    //
    // 内置预设不能真的删掉（代码里到处按 id 取），所以「删除」实现为「隐藏」：
    //  · hidden_presets 存供应商 id
    //  · hidden_models  存 "presetId:modelId"
    // 两者都只是过滤集合，随时可以恢复默认。

    /** 被隐藏的内置供应商 id */
    fun loadHiddenPresets(): Set<String> = readStringSet("hidden_presets")

    fun hidePreset(presetId: String) {
        writeStringSet("hidden_presets", loadHiddenPresets() + presetId)
    }

    fun showPreset(presetId: String) {
        writeStringSet("hidden_presets", loadHiddenPresets() - presetId)
    }

    /** 被隐藏的内置模型 key（presetId:modelId） */
    fun loadHiddenModels(): Set<String> = readStringSet("hidden_models")

    fun hideModel(presetId: String, modelId: String) {
        writeStringSet("hidden_models", loadHiddenModels() + "$presetId:$modelId")
    }

    fun showModel(presetId: String, modelId: String) {
        writeStringSet("hidden_models", loadHiddenModels() - "$presetId:$modelId")
    }

    /** 全部恢复显示：隐藏集合清空 */
    fun restoreAllHidden() {
        sp.edit().remove("hidden_presets").remove("hidden_models").apply()
        syncOverrides()
    }

    // ================= 模型参数覆盖（清单第 29 项） =================

    /**
     * 读取全部模型参数覆盖。
     * key 形如 "deepseek:deepseek-flash"。
     *
     * 只有明确写过的字段才会进结果：`ctx` 缺失表示沿用预设窗口，
     * `vision` 缺失表示沿用预设能力，价格缺失表示沿用内置价格表。
     */
    fun loadModelParams(): Map<String, Pricing.ModelParams> {
        val raw = sp.getString("model_params", "{}") ?: "{}"
        return runCatching {
            val o = JSONObject(raw)
            val out = HashMap<String, Pricing.ModelParams>()
            o.keys().forEach { k ->
                val j = o.optJSONObject(k) ?: return@forEach
                out[k] = Pricing.ModelParams(
                    contextWindow = if (j.has("ctx")) j.optInt("ctx", Pricing.DEFAULT_CONTEXT_WINDOW)
                    else null,
                    inputPrice = j.optDouble("inPrice", Pricing.UNSET_PRICE),
                    outputPrice = j.optDouble("outPrice", Pricing.UNSET_PRICE),
                    vision = if (j.has("vision")) j.optBoolean("vision", false) else null,
                )
            }
            out
        }.getOrDefault(emptyMap())
    }

    /** 保存某个模型的参数覆盖；传 null 或空覆盖表示删掉这条 */
    fun saveModelParams(presetId: String, modelId: String, params: Pricing.ModelParams?) {
        val all = loadModelParams().toMutableMap()
        val k = "$presetId:$modelId"
        if (params == null || params.isEmpty) all.remove(k) else all[k] = params
        persistModelParams(all)
    }

    fun modelParamsOf(presetId: String, modelId: String): Pricing.ModelParams? =
        loadModelParams()["$presetId:$modelId"]

    private fun persistModelParams(all: Map<String, Pricing.ModelParams>) {
        val o = JSONObject()
        all.forEach { (k, p) ->
            o.put(k, JSONObject().apply {
                p.contextWindow?.let { put("ctx", it) }
                if (p.inputPrice >= 0.0) put("inPrice", p.inputPrice)
                if (p.outputPrice >= 0.0) put("outPrice", p.outputPrice)
                p.vision?.let { put("vision", it) }
            })
        }
        sp.edit().putString("model_params", o.toString()).apply()
        syncOverrides()
    }

    /**
     * 把内存态（Presets / Pricing）与本地存储对齐。
     *
     * 所有写隐藏项、写模型参数的路径最后都会走到这里，
     * 保证「改完立刻生效」不需要重启应用。
     */
    fun syncOverrides() {
        runCatching {
            Presets.applyOverrides(
                hiddenPresetIds = loadHiddenPresets(),
                hiddenModelKeys = loadHiddenModels(),
                params = loadModelParams(),
            )
        }
    }

    /** 读字符串集合：兼容历史脏数据（非 JSON 时返回空集） */
    private fun readStringSet(key: String): Set<String> {
        val raw = sp.getString(key, "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optString(it, "").ifBlank { null } }.toSet()
        }.getOrDefault(emptySet())
    }

    private fun writeStringSet(key: String, values: Set<String>) {
        val arr = JSONArray()
        values.forEach { arr.put(it) }
        sp.edit().putString(key, arr.toString()).apply()
        syncOverrides()
    }

    // ---------------- JSON ----------------

    private fun toJson(p: ApiProfile): JSONObject = JSONObject().apply {
        put("id", p.id)
        put("presetId", p.presetId)
        put("displayName", p.displayName)
        put("baseUrl", p.baseUrl)
        put("apiKeyRef", p.apiKeyRef)
        put("sortOrder", p.sortOrder)
        put("createdAt", p.createdAt)
        put("builtin", p.builtin)
        val arr = JSONArray()
        p.models.forEach {
            arr.put(JSONObject().apply {
                put("id", it.id); put("note", it.note)
                put("ctx", it.contextWindow); put("vision", it.vision)
            })
        }
        put("models", arr)
        val al = JSONObject()
        p.modelAlias.forEach { (k, v) -> al.put(k, v) }
        put("modelAlias", al)
    }

    private fun parseProfile(o: JSONObject): ApiProfile {
        val models = ArrayList<ModelOption>()
        o.optJSONArray("models")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let {
                    models.add(ModelOption(
                        it.optString("id", ""),
                        it.optString("note", ""),
                        it.optInt("ctx", 128_000),
                        it.optBoolean("vision", false),
                    ))
                }
            }
        }
        val alias = HashMap<String, String>()
        o.optJSONObject("modelAlias")?.let { al ->
            al.keys().forEach { k -> alias[k] = al.optString(k, "") }
        }
        return ApiProfile(
            id = o.optString("id", ""),
            presetId = o.optString("presetId", "custom"),
            displayName = o.optString("displayName", ""),
            baseUrl = o.optString("baseUrl", ""),
            apiKeyRef = o.optString("apiKeyRef", ""),
            models = models,
            modelAlias = alias,
            createdAt = o.optLong("createdAt", 0),
            sortOrder = o.optInt("sortOrder", 0),
            builtin = o.optBoolean("builtin", false),
        )
    }
}
