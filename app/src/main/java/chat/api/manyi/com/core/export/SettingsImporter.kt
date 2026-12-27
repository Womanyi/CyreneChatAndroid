package chat.api.manyi.com.core.export

import android.content.Context
import chat.api.manyi.com.core.auth.ChannelManager
import chat.api.manyi.com.core.auth.ChannelVault
import chat.api.manyi.com.core.model.ChatMessage
import chat.api.manyi.com.core.model.Conversation
import chat.api.manyi.com.core.model.ModelOption
import chat.api.manyi.com.core.model.ModelKind
import chat.api.manyi.com.core.security.ApiKeyVault
import chat.api.manyi.com.core.store.ConversationStore
import chat.api.manyi.com.core.store.SettingsStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/**
 * 完整数据导入（对应 [SettingsExporter] 的 v2 格式）
 *
 * ## 两种导入模式
 *
 * | 模式 | 行为 |
 * |---|---|
 * | [Mode.MERGE]    | 只补缺、不删已有。同名条目按 [ConflictPolicy] 决定留谁 |
 * | [Mode.REPLACE]  | **先清空**本地对应数据，再整体铺回（换机场景） |
 *
 * 「清除数据后覆盖」是换机的正解：旧手机上的残留账号、旧会话
 * 如果只是合并，会和新数据混在一起，用户根本分不清哪条是新的。
 *
 * ## 冲突判断
 *
 * 逐项看 id 是否已存在：
 *   · 会话 → 按 `conversation.id`
 *   · 服务商 → 按 `profile.id`
 *   · 渠道账号 → 按 `channelId + 上游 userId`
 *   · 密钥 → 按 ref 名
 *   · 设置 → 只要本地不是默认值就算冲突（键级覆盖）
 *
 * 发现冲突时**不静默覆盖**，而是交给调用方弹窗询问 ——
 * 用户是唯一知道「哪个才是想要的」的人。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class SettingsImporter(private val context: Context) {

    /** 导入模式 */
    enum class Mode {
        /** 合并：保留现有数据，只补齐缺失项 */
        MERGE,

        /** 覆盖：先清空对应数据，再整体导入 */
        REPLACE,
    }

    /** 遇到冲突时的处理 */
    enum class ConflictPolicy {
        /** 本地优先：跳过备份里的同名项 */
        KEEP_LOCAL,

        /** 备份优先：用备份里的覆盖本地 */
        REPLACE_LOCAL,

        /** 两者都留：给备份项换个 id（仅会话/服务商支持） */
        KEEP_BOTH,
    }

    /**
     * 导入前扫描出的冲突摘要。
     *
     * 只有这里是「需要问用户」的依据 —— 没冲突就不打扰。
     */
    data class Conflicts(
        val conversations: Int = 0,
        val profiles: Int = 0,
        val apiKeys: Int = 0,
        val channelAccounts: Int = 0,
        val settings: Boolean = false,
    ) {
        val total: Int
            get() = conversations + profiles + apiKeys + channelAccounts +
                    (if (settings) 1 else 0)
        val hasAny: Boolean get() = total > 0

        /** 一句话描述，给确认框用 */
        fun describe(): String = buildList {
            if (conversations > 0) add("$conversations 个会话")
            if (profiles > 0) add("$profiles 个服务商")
            if (apiKeys > 0) add("$apiKeys 个 API 密钥")
            if (channelAccounts > 0) add("$channelAccounts 个渠道账号")
            if (settings) add("个性化设置")
        }.joinToString("、")
    }

    data class Result(
        val profiles: Int = 0,
        val conversations: Int = 0,
        val keys: Int = 0,
        val channelAccounts: Int = 0,
        val settings: Boolean = false,
        val error: String? = null,
    ) {
        val ok: Boolean get() = error == null
    }

    /** 备份包解出来的原始内容（明文，未解密 secrets） */
    private data class Bundle(
        val manifest: JSONObject?,
        val settings: JSONObject?,
        val providers: JSONArray?,
        val models: JSONObject?,
        val channels: JSONObject?,
        val apiKeys: JSONObject?,
        val channelCreds: JSONObject?,
        val conversations: List<JSONObject>,
        val encrypted: Boolean,
    )

    /**
     * 备份包摘要 —— 给界面展示「这份包里有什么」。
     */
    data class Summary(
        val version: String = "",
        val exportedAt: Long = 0L,
        val encrypted: Boolean = false,
        val conversations: Int = 0,
        val apiKeys: Int = 0,
        val channelAccounts: Int = 0,
        val profiles: Int = 0,
    )

    /**
     * 读取备份包摘要（不解密 secrets，只数条数）。
     */
    fun summarize(bytes: ByteArray): Summary = runCatching {
        val b = parse(bytes, "")
        Summary(
            version = b.manifest?.optString("version").orEmpty(),
            exportedAt = b.manifest?.optLong("exportedAt", 0L) ?: 0L,
            encrypted = b.encrypted,
            conversations = b.conversations.size,
            apiKeys = b.apiKeys?.length() ?: 0,
            channelAccounts = b.channels?.optJSONArray("accounts")?.length() ?: 0,
            profiles = b.providers?.length() ?: 0,
        )
    }.getOrDefault(Summary())

    /**
     * 扫描冲突。
     *
     * 单独一步而不是边导边问：用户需要在**任何改动发生之前**
     * 决定策略，否则「先删了一半才发现选错」无法回退。
     */
    fun scan(bytes: ByteArray, password: String): Conflicts {
        val b = runCatching { parse(bytes, password) }.getOrNull()
            ?: return Conflicts()
        val settings = SettingsStore(context)
        val vault = ApiKeyVault(context)
        val channelVault = ChannelVault(context)
        val store = ConversationStore(context)

        val existingConvIds = store.list().map { it.id }.toSet()
        val existingProfileIds = settings.loadProfiles().map { it.id }.toSet()
        val existingRefs = vault.refs().toSet()

        var conv = 0
        b.conversations.forEach { o ->
            if (o.optString("id") in existingConvIds) conv++
        }
        var prof = 0
        b.providers?.let { arr ->
            for (i in 0 until arr.length()) {
                val id = arr.optJSONObject(i)?.optString("id").orEmpty()
                if (id in existingProfileIds) prof++
            }
        }
        var keys = 0
        b.apiKeys?.let { o ->
            o.keys().forEach { ref -> if (ref in existingRefs) keys++ }
        }
        // 渠道账号：按 channelId + 昵称粗判（不读 token，避免泄露到日志）
        val existingAccounts = ChannelManager(context).allAccounts()
        var accts = 0
        b.channels?.optJSONArray("accounts")?.let { arr ->
            for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                val cid = a.optString("channelId")
                val nick = a.optString("nickname")
                if (existingAccounts.any { it.channelId == cid && it.nickname == nick }) accts++
            }
        }
        // 设置：本地只要动过就算冲突
        val settingsTouched = b.settings != null && (
                settings.themeColor.isNotBlank() ||
                        settings.systemPrompt.isNotBlank()
                )

        return Conflicts(conv, prof, keys, accts, settingsTouched)
    }

    /**
     * 执行导入。
     *
     * @param mode    合并 / 覆盖
     * @param policy  冲突策略（[Mode.REPLACE] 时忽略）
     */
    fun import(
        bytes: ByteArray,
        password: String = "",
        mode: Mode = Mode.MERGE,
        policy: ConflictPolicy = ConflictPolicy.KEEP_LOCAL,
    ): Result {
        return runCatching {
            val b = parse(bytes, password)
            val settings = SettingsStore(context)
            val vault = ApiKeyVault(context)
            val channelVault = ChannelVault(context)
            val store = ConversationStore(context)

            // ---- REPLACE：先清空 ----
            if (mode == Mode.REPLACE) {
                runCatching { store.deleteAll() }
                runCatching {
                    settings.saveProfiles(emptyList())
                }
                runCatching {
                    // 清掉所有 API 密钥（含渠道凭据，它们共用同一个 Vault）
                    vault.refs().forEach { vault.remove(it) }
                }
                runCatching { ChannelManager(context).resetAll() }
            }

            var settingsDone = false
            var profileCount = 0
            var convCount = 0
            var keyCount = 0
            var acctCount = 0

            // ---- 1. 设置 ----
            b.settings?.let { s ->
                fun apply() {
                    if (!s.isNull("systemPrompt")) settings.systemPrompt = s.optString("systemPrompt")
                    if (!s.isNull("temperature")) settings.temperature = s.optDouble("temperature", 1.0).toFloat()
                    if (!s.isNull("maxTokens")) settings.maxTokens = s.optInt("maxTokens", settings.maxTokens)
                    if (!s.isNull("thinkingEnabled")) settings.thinkingEnabled = s.optBoolean("thinkingEnabled", true)
                    if (!s.isNull("thinkingEffort")) settings.thinkingEffort = s.optString("thinkingEffort")
                    if (!s.isNull("themeColor")) settings.themeColor = s.optString("themeColor")
                    if (!s.isNull("themeMode")) settings.themeMode = s.optInt("themeMode", settings.themeMode)
                    if (!s.isNull("fontSize")) settings.fontSize = s.optInt("fontSize", settings.fontSize)
                    if (!s.isNull("uiScale")) settings.uiScale = s.optInt("uiScale", settings.uiScale)
                    if (!s.isNull("haptic")) settings.haptic = s.optBoolean("haptic", true)
                    if (!s.isNull("showUsage")) settings.showUsage = s.optBoolean("showUsage", true)
                    if (!s.isNull("showCost")) settings.showCost = s.optBoolean("showCost", true)
                    if (!s.isNull("showContext")) settings.showContext = s.optBoolean("showContext", true)
                    if (!s.isNull("liveReasoning")) settings.liveReasoning = s.optBoolean("liveReasoning", true)
                    if (!s.isNull("speechRate")) settings.speechRate = s.optInt("speechRate", 50)
                    if (!s.isNull("activePresetId")) settings.activePresetId = s.optString("activePresetId")
                }
                // 合并模式下只在「本地没动过」时应用；覆盖模式无条件
                val localTouched = settings.themeColor.isNotBlank() &&
                        settings.systemPrompt.isNotBlank()
                if (mode == Mode.REPLACE || !localTouched ||
                    policy == ConflictPolicy.REPLACE_LOCAL ||
                    policy == ConflictPolicy.KEEP_BOTH
                ) {
                    apply()
                    settingsDone = true
                }
            }

            // ---- 2. API 密钥 ----
            b.apiKeys?.let { o ->
                val existing = vault.refs().toSet()
                o.keys().forEach { ref ->
                    val exists = ref in existing
                    val write = when {
                        mode == Mode.REPLACE -> true
                        !exists -> true                                   // 无冲突
                        policy == ConflictPolicy.REPLACE_LOCAL -> true
                        policy == ConflictPolicy.KEEP_LOCAL -> false
                        policy == ConflictPolicy.KEEP_BOTH -> true        // 密钥无法换名，退化为覆盖
                        else -> false
                    }
                    if (write) {
                        val v = o.optString(ref, "")
                        if (v.isNotBlank()) {
                            vault.put(ref, v)
                            keyCount++
                        }
                    }
                }
            }

            // ---- 3. 渠道账号 ----
            b.channels?.optJSONArray("accounts")?.let { arr ->
                val mgr = ChannelManager(context)
                val existing = mgr.allAccounts()
                for (i in 0 until arr.length()) {
                    val a = arr.optJSONObject(i) ?: continue
                    val cid = a.optString("channelId")
                    val nick = a.optString("nickname")
                    val ref = a.optString("credentialRef")
                    // 凭据从 secrets 段取
                    val secret = b.channelCreds?.optString(a.optString("id"), "").orEmpty()
                    if (cid.isBlank() || secret.isBlank()) continue

                    val hit = existing.any { it.channelId == cid && it.nickname == nick }
                    val shouldWrite = when {
                        mode == Mode.REPLACE -> true
                        !hit -> true
                        policy == ConflictPolicy.REPLACE_LOCAL -> true
                        policy == ConflictPolicy.KEEP_BOTH -> true
                        else -> false
                    }
                    if (!shouldWrite) continue

                    if (hit && policy == ConflictPolicy.REPLACE_LOCAL) {
                        // 先删旧的同名账号，避免出现两条
                        existing.filter { it.channelId == cid && it.nickname == nick }
                            .forEach { runCatching { mgr.removeAccount(it.id) } }
                    }

                    // 用原 ref 写回凭据，保证账号记录里的 credentialRef 仍然有效
                    if (ref.isNotBlank()) channelVault.put(ref, secret)
                    runCatching {
                        mgr.registerAccount(
                            channelId = cid,
                            secret = secret,
                            nickname = nick,
                            expiresAt = a.optLong("expiresAt", 0L),
                            refreshable = a.optBoolean("refreshable", false),
                        )
                    }.getOrNull()?.let { acctCount++ }
                }
            }

            // ---- 4. 自定义服务商 ----
            b.providers?.let { arr ->
                val merged = if (mode == Mode.REPLACE) mutableListOf()
                else settings.loadProfiles().toMutableList()
                for (i in 0 until arr.length()) {
                    val p = arr.optJSONObject(i) ?: continue
                    val id = p.optString("id")
                    if (id.isBlank()) continue
                    val models = ArrayList<ModelOption>()
                    p.optJSONArray("models")?.let { ma ->
                        for (j in 0 until ma.length()) {
                            val m = ma.optJSONObject(j) ?: continue
                            models.add(ModelOption(
                                id = m.optString("id"),
                                note = m.optString("note"),
                                contextWindow = m.optInt("contextWindow", 128_000),
                                vision = m.optBoolean("vision", false),
                                kind = runCatching {
                                    ModelKind.valueOf(m.optString("kind", "CHAT"))
                                }.getOrDefault(ModelKind.CHAT),
                                displayName = m.optString("displayName"),
                                effortCount = m.optInt("effortCount", 0),
                            ))
                        }
                    }
                    val profile = chat.api.manyi.com.core.model.ApiProfile(
                        id = id,
                        presetId = p.optString("presetId", "custom"),
                        displayName = p.optString("displayName"),
                        baseUrl = p.optString("baseUrl"),
                        apiKeyRef = p.optString("apiKeyRef"),
                        models = models,
                        sortOrder = p.optInt("sortOrder", 0),
                    )
                    val idx = merged.indexOfFirst { it.id == id }
                    when {
                        idx < 0 -> { merged.add(profile); profileCount++ }
                        mode == Mode.REPLACE || policy == ConflictPolicy.REPLACE_LOCAL -> {
                            merged[idx] = profile; profileCount++
                        }
                        policy == ConflictPolicy.KEEP_BOTH -> {
                            // 换一个新 id 保留两份
                            val newId = "$id-imported-${System.currentTimeMillis() % 100000}"
                            merged.add(profile.copy(id = newId))
                            profileCount++
                        }
                        else -> Unit   // KEEP_LOCAL
                    }
                }
                settings.saveProfiles(merged)
            }

            // ---- 5. 会话 ----
            if (b.conversations.isNotEmpty()) {
                val existingIds = store.list().map { it.id }.toSet()
                b.conversations.forEach { o ->
                    val id = o.optString("id")
                    if (id.isBlank()) return@forEach
                    val exists = id in existingIds
                    val write = when {
                        mode == Mode.REPLACE -> true
                        !exists -> true
                        policy == ConflictPolicy.REPLACE_LOCAL -> true
                        policy == ConflictPolicy.KEEP_BOTH -> true
                        else -> false
                    }
                    if (!write) return@forEach

                    if (policy == ConflictPolicy.KEEP_BOTH && exists &&
                        mode != Mode.REPLACE
                    ) {
                        // 会话 id 撞了：改个 id 保留两份，用户自己挑
                        val newId = "$id-imported-${System.currentTimeMillis() % 100000}"
                        o.put("id", newId)
                    }
                    if (store.importRaw(o.toString())) convCount++
                }
            }

            Result(
                profiles = profileCount,
                conversations = convCount,
                keys = keyCount,
                channelAccounts = acctCount,
                settings = settingsDone,
            )
        }.getOrElse { t ->
            Result(error = t.message ?: "导入失败")
        }
    }

    // ================= 解析 =================

    /**
     * 解 zip 并读成 [Bundle]。
     *
     * secrets 段若加密则用口令解密；口令错会抛异常，
     * 由上层提示「口令不对」而不是静默吞掉。
     */
    private fun parse(bytes: ByteArray, password: String): Bundle {
        var manifest: JSONObject? = null
        var settingsObj: JSONObject? = null
        var providers: JSONArray? = null
        var models: JSONObject? = null
        var channels: JSONObject? = null
        var apiKeys: JSONObject? = null
        var channelCreds: JSONObject? = null
        val convs = ArrayList<JSONObject>()
        var encrypted = false

        ZipInputStream(bytes.inputStream()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name
                val text = readAll(zis).toString(Charsets.UTF_8)
                when {
                    name == "manifest.json" -> {
                        manifest = runCatching { JSONObject(text) }.getOrNull()
                        encrypted = manifest?.optBoolean("encrypted", false) == true
                    }
                    name == "settings.json" -> settingsObj = runCatching { JSONObject(text) }.getOrNull()
                    name == "providers.json" -> providers = runCatching { JSONArray(text) }.getOrNull()
                    name == "models.json" -> models = runCatching { JSONObject(text) }.getOrNull()
                    name == "channels.json" -> channels = runCatching { JSONObject(text) }.getOrNull()
                    name == "secrets/api-keys.json" || name == "secrets/api-keys.json.enc" -> {
                        val plain = if (name.endsWith(".enc")) {
                            if (password.isBlank()) throw IllegalArgumentException("备份已加密，请填入口令")
                            ExportCrypto.decrypt(text, password)
                        } else text
                        apiKeys = runCatching { JSONObject(plain) }.getOrNull()
                    }
                    name == "secrets/channel-credentials.json" ||
                            name == "secrets/channel-credentials.json.enc" -> {
                        val plain = if (name.endsWith(".enc")) {
                            if (password.isBlank()) throw IllegalArgumentException("备份已加密，请填入口令")
                            ExportCrypto.decrypt(text, password)
                        } else text
                        channelCreds = runCatching { JSONObject(plain) }.getOrNull()
                    }
                    name.startsWith("conversations/") && name.endsWith(".json") &&
                            !name.endsWith("_index.json") -> {
                        runCatching { JSONObject(text) }.getOrNull()?.let { convs.add(it) }
                    }
                }
            }
        }
        return Bundle(
            manifest, settingsObj, providers, models, channels,
            apiKeys, channelCreds, convs, encrypted
        )
    }

    private fun readAll(zis: ZipInputStream): ByteArray {
        val bos = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = zis.read(buf)
            if (n <= 0) break
            bos.write(buf, 0, n)
        }
        return bos.toByteArray()
    }
}
